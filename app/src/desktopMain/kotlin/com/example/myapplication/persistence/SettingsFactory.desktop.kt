package com.example.myapplication.persistence

import co.touchlab.kermit.Logger
import com.russhwolf.settings.PreferencesSettings
import com.russhwolf.settings.PropertiesSettings
import com.russhwolf.settings.Settings
import java.io.IOException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.Properties
import java.util.prefs.BackingStoreException
import java.util.prefs.Preferences
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.moveTo
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText

private val logger = Logger.withTag("DesktopSettings")

actual fun createSettings(name: String): Settings {
    val dataDirectory = appDataDirectory(
        osName = System.getProperty("os.name"),
        // Inside the Mac App Sandbox the JDK sets user.home to the app's container.
        userHome = System.getProperty("user.home"),
        xdgDataHome = System.getenv("XDG_DATA_HOME"),
    )
    return fileSettings(dataDirectory.resolve(name), legacyNode = "chess/$name")
}

internal fun appDataDirectory(osName: String, userHome: String, xdgDataHome: String?): Path {
    val parent = when {
        osName.startsWith("Mac") -> Path(userHome, "Library", "Application Support")
        // The XDG spec says to ignore a relative path.
        xdgDataHome != null && Path(xdgDataHome).isAbsolute -> Path(xdgDataHome)
        else -> Path(userHome, ".local", "share")
    }
    return parent.resolve("io.github.ber4444.chess")
}

/**
 * Settings kept in [directory], one file per key. `java.util.prefs`, used until #276, refuses values
 * over 8,192 characters, which the autosave passes around move 20 and the history at a game or two.
 *
 * One file per key, not one for everything, because the autosave runs on the UI thread and the
 * history can reach megabytes. Keys are used as file names, so they can't contain a path separator.
 *
 * The first run copies the preferences under [legacyNode] over and leaves them in place. If the
 * directory can't be read or created, the old store serves this run and the copy is retried next time.
 */
internal fun fileSettings(directory: Path, legacyNode: String): Settings = try {
    if (!directory.exists()) importPreferences(legacyNode, directory)
    val stored = directory.listDirectoryEntries()
        .filterNot { it.name.endsWith(TEMP_SUFFIX) }
        .associate { it.name to it.readText() }
    val files = SettingsFiles(directory, stored)
    PropertiesSettings(Properties().apply { putAll(stored) }, onModify = files::sync)
} catch (e: IOException) {
    logger.e(e) { "Can't use $directory; keeping settings in java.util.prefs for this run" }
    PreferencesSettings(Preferences.userRoot().node(legacyNode))
}

private const val TEMP_SUFFIX = ".tmp"

/** Writes what changed since the last [sync]; [onDisk] is what the files hold now. */
private class SettingsFiles(private val directory: Path, onDisk: Map<String, String>) {
    private val onDisk = onDisk.toMutableMap()

    /**
     * Synchronized because the autosave, the backfiller and the Settings screen write from different
     * threads. A failed write is logged, not thrown, as `java.util.prefs` did, and stays out of
     * [onDisk] so the next change tries it again.
     */
    @Synchronized
    fun sync(properties: Properties) {
        val current = properties.stringPropertyNames().associateWith(properties::getProperty)
        for (key in onDisk.keys + current.keys) {
            val value = current[key]
            if (value == onDisk[key]) continue
            try {
                if (value == null) {
                    directory.resolve(key).deleteIfExists()
                    onDisk.remove(key)
                } else {
                    directory.writeAtomically(key, value)
                    onDisk[key] = value
                }
            } catch (e: IOException) {
                logger.e(e) { "Saving $key to $directory failed" }
            }
        }
    }
}

/** Via a temporary file, so a crash halfway leaves the previous value rather than half of this one. */
private fun Path.writeAtomically(name: String, text: String) {
    val temp = resolve(name + TEMP_SUFFIX)
    temp.writeText(text)
    temp.moveTo(resolve(name), REPLACE_EXISTING, ATOMIC_MOVE)
}

/**
 * Fills a staging directory and renames it to [directory], so an interrupted import starts over
 * instead of passing for a finished one.
 */
private fun importPreferences(legacyNode: String, directory: Path) {
    val staging = directory.resolveSibling(directory.name + TEMP_SUFFIX)
    staging.toFile().deleteRecursively()
    staging.createDirectories()
    try {
        // nodeExists first: node() would create the old store on a fresh install.
        val root = Preferences.userRoot()
        if (root.nodeExists(legacyNode)) {
            val legacy = root.node(legacyNode)
            for (key in legacy.keys()) staging.resolve(key).writeText(legacy.get(key, ""))
        }
    } catch (e: BackingStoreException) {
        logger.e(e) { "Couldn't read the old preferences; starting without them" }
    }
    staging.moveTo(directory, ATOMIC_MOVE)
}
