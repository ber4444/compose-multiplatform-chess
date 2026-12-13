package com.example.myapplication.explorer

import android.content.Context
import com.example.myapplication.persistence.appContext
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

/** Stage the pinned resource atomically so LiteRT maps it instead of retaining a heap copy. */
internal object BundledMaiaTflite {
    const val RESOURCE = "/maia/${MaiaModelFiles.TFLITE_NAME}"
    fun isPresent(): Boolean = javaClass.getResource(RESOURCE) != null

    @Synchronized
    fun stage(context: Context): File {
        val version = MaiaModelFiles.TFLITE_SHA256.take(12)
        val model = File(context.noBackupFilesDir, "$version-${MaiaModelFiles.TFLITE_NAME}")
        if (model.isFile && model.length() == MaiaModelFiles.TFLITE_BYTES) return model
        val temporary = File("${model.path}.tmp")
        try {
            val input = javaClass.getResourceAsStream(RESOURCE)
                ?: throw IOException("Maia model resource $RESOURCE is missing")
            input.use { source -> temporary.outputStream().use { source.copyTo(it) } }
            check(temporary.length() == MaiaModelFiles.TFLITE_BYTES) { "Bad Maia model size" }
            check(temporary.renameTo(model)) { "Could not stage Maia model" }
            context.noBackupFilesDir.listFiles()?.filter {
                it != model && it.name.endsWith("-${MaiaModelFiles.TFLITE_NAME}")
            }?.forEach { it.delete() }
            return model
        } finally {
            temporary.delete()
        }
    }
}

internal actual fun maiaRuntimeFactory(): (suspend () -> MaiaRuntime)? =
    if (BundledMaiaTflite.isPresent()) ({ LiteRtMaiaRuntime.open(appContext) }) else null

// One environment per process; the bundled runtime keeps Maia available offline without GMS.
private val maiaEnvironment by lazy { Environment.create() }

/** All native work, including warm-up and teardown, belongs to this instance's single thread. */
internal class LiteRtMaiaRuntime private constructor(
    modelFile: File,
    private val dispatcher: ExecutorCoroutineDispatcher,
) : MaiaRuntime {
    private val closed = AtomicBoolean(false)
    private val inputs = mutableListOf<TensorBuffer>()
    private val outputs = mutableListOf<TensorBuffer>()
    private val model = CompiledModel.create(
        modelFile.absolutePath,
        CompiledModel.Options(Accelerator.CPU).apply {
            cpuOptions = CompiledModel.CpuOptions(numThreads = 2, xnnPackFlags = 0x23)
        },
        maiaEnvironment,
    )

    init {
        try {
            inputs += model.createInputBuffers()
            outputs += model.createOutputBuffers()
            check(inputs.size == 3 && outputs.size == 1) { "Unexpected Maia tensor contract" }
            infer(FloatArray(MaiaEncoder.SQUARES * MaiaEncoder.WIDTH), 1500)
        } catch (failure: Throwable) {
            runCatching { closeNative() }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
    }

    override suspend fun moveLogits(tokens: FloatArray, rating: Int): FloatArray = withContext(dispatcher) {
        check(!closed.get()) { "Maia runtime is closed" }
        require(tokens.size == MaiaEncoder.SQUARES * MaiaEncoder.WIDTH) { "Bad token tensor: ${tokens.size}" }
        infer(tokens, rating)
    }

    private fun infer(tokens: FloatArray, rating: Int): FloatArray {
        inputs[0].writeFloat(tokens)
        inputs[1].writeInt(intArrayOf(rating))
        inputs[2].writeInt(intArrayOf(rating))
        model.run(inputs, outputs)
        return outputs[0].readFloat()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        // Queue behind any in-flight inference; never block Compose disposal on native teardown.
        dispatcher.executor.execute {
            try {
                closeNative()
            } finally {
                dispatcher.close()
            }
        }
    }

    private fun closeNative() {
        var failure: Throwable? = null
        for (resource in inputs + outputs + model) {
            try {
                resource.close()
            } catch (cause: Throwable) {
                if (failure == null) failure = cause else failure.addSuppressed(cause)
            }
        }
        failure?.let { throw it }
    }

    companion object {
        suspend fun open(context: Context): LiteRtMaiaRuntime {
            val dispatcher = Executors.newSingleThreadExecutor { task -> Thread(task, "Maia-LiteRT") }
                .asCoroutineDispatcher()
            var created: LiteRtMaiaRuntime? = null
            try {
                return withContext(dispatcher) {
                    LiteRtMaiaRuntime(BundledMaiaTflite.stage(context), dispatcher).also { created = it }
                }
            } catch (failure: Throwable) {
                // withContext can be cancelled after construction but before delivering its result.
                withContext(NonCancellable + dispatcher) {
                    runCatching { created?.closeNative() }.exceptionOrNull()?.let(failure::addSuppressed)
                }
                dispatcher.close()
                throw failure
            }
        }
    }
}
