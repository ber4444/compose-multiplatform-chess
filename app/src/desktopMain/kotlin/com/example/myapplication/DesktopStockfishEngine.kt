package com.example.myapplication

import java.io.File

/** Common absolute install locations, probed in order before falling back to a PATH lookup. */
internal val STOCKFISH_CANDIDATE_PATHS = listOf(
    "/opt/homebrew/bin/stockfish", // macOS Apple Silicon (Homebrew)
    "/usr/local/bin/stockfish",    // macOS Intel (Homebrew)
    "/usr/games/stockfish",        // Debian/Ubuntu
    "/usr/bin/stockfish",          // Fedora/Arch
)
internal const val STOCKFISH_PATH_FALLBACK = "stockfish"

/**
 * A Stockfish shipped inside the packaged app, ahead of any system install. The Mac App Store build
 * needs this: its sandbox lets the app execute only binaries in its own bundle, so a Homebrew
 * Stockfish fails with "Operation not permitted" even when installed. Builds that don't bundle one
 * (`./gradlew :app:run`, the Linux/DMG packages) have no such file and fall through to the system
 * locations. The file is staged by `syncDesktopFilamentBridgeResources` when `-Pmac.stockfishBinary`
 * is set; Compose then exposes its directory as `compose.application.resources.dir`.
 */
internal fun bundledStockfishCandidates(
    resourcesDir: String? = System.getProperty("compose.application.resources.dir"),
): List<String> = listOfNotNull(resourcesDir?.takeIf { it.isNotBlank() }?.let { File(it, "stockfish").path })

internal fun resolveStockfishPath(
    candidates: List<String> = bundledStockfishCandidates() + STOCKFISH_CANDIDATE_PATHS,
    isExecutableFile: (String) -> Boolean = { p -> File(p).let { it.isFile && it.canExecute() } },
): String = candidates.firstOrNull(isExecutableFile) ?: STOCKFISH_PATH_FALLBACK

class DesktopStockfishEngine : BaseStockfishEngine() {
    override fun resolveExecutablePath(): String = resolveStockfishPath()
}
