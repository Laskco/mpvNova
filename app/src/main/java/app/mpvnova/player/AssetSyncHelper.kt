package app.mpvnova.player

import android.content.Context
import android.content.res.AssetManager
import android.util.Log
import java.io.File
import java.io.IOException
import java.io.InputStream

private const val ASSET_TAG = "mpv"

internal object AssetCopier {
    fun copyFile(
        assetManager: AssetManager,
        filename: String,
        outFile: File,
        force: Boolean = false,
    ): Boolean {
        return try {
            assetManager.open(filename, AssetManager.ACCESS_STREAMING).use { input ->
                copyIfNeeded(input, outFile, filename, force)
            }
        } catch (e: IOException) {
            Log.e(ASSET_TAG, "Failed to copy asset file: $filename", e)
            false
        }
    }

    private fun copyIfNeeded(
        input: InputStream,
        outFile: File,
        filename: String,
        force: Boolean,
    ): Boolean {
        // Note that .available() will return the full file size for asset streams, and it even works
        // for compressed assets. Though none of this is documented...
        val avail = input.available().toLong()
        if (!force && outFile.isFile && outFile.length() == avail) {
            Log.v(ASSET_TAG, "Skipping copy of asset file (exists same size): $filename")
            return true
        }
        return copyStream(input, outFile, avail, filename)
    }

    private fun copyStream(input: InputStream, outFile: File, avail: Long, filename: String): Boolean {
        outFile.parentFile?.mkdirs()
        val temporaryFile = File(outFile.parentFile, ".${outFile.name}.tmp")
        try {
            temporaryFile.outputStream().use { output -> input.copyTo(output) }
            if (!temporaryFile.renameTo(outFile)) {
                if (outFile.exists() && !outFile.delete())
                    throw IOException("Could not replace ${outFile.path}")
                if (!temporaryFile.renameTo(outFile))
                    throw IOException("Could not move asset into ${outFile.path}")
            }
        } finally {
            temporaryFile.delete()
        }
        Log.w(ASSET_TAG, "Copied asset file ($avail bytes): $filename")
        return true
    }
}

/** Write the 'fonts.conf' for fontconfig. */
internal fun writeFontsConf(context: Context, configFile: File): Boolean {
    val parts = mutableListOf(
        "<fontconfig>",
        // Android system fonts reside here
        "<dir>/system/fonts/</dir>",
        "<dir>/product/fonts/</dir>",
        // Bundled + user-imported subtitle fonts (see copyAssets / importSubtitleFont)
        "<dir>${context.filesDir.path}/fonts</dir>",
        // Point fontconfig to the right cache path so that caching works
        "<cachedir>${context.cacheDir.path}</cachedir>",
        // Conveniently there is *no* Java API to query the system default fonts, but we can
        // manually specify the font families we know Android uses and provides by default.
        // (compare to 60-latin.conf shipped with fontconfig)
        "<alias><family>serif</family>",
        "<prefer><family>Noto Serif</family></prefer>",
        "</alias>",
        "<alias><family>sans-serif</family>",
        "<prefer>",
        "<family>Roboto</family>",
        "<family>Noto Sans</family>", // other languages
        "</prefer>",
        "</alias>",
        "<alias><family>monospace</family>",
        "<prefer><family>Droid Sans Mono</family></prefer>",
        "</alias>",
        "</fontconfig>",
    )
    val content = parts.joinToString("\n")
    try {
        if (configFile.isFile && runCatching { configFile.readText() }.getOrNull() == content) {
            return true
        }
        configFile.writeText(content)
        return true
    } catch (e: IOException) {
        Log.w(ASSET_TAG, "Failed to write fonts.conf", e)
        return false
    }
}
