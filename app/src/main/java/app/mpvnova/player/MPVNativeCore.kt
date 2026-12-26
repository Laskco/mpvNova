package app.mpvnova.player

import android.content.Context
import android.graphics.Bitmap
import android.view.Surface

internal fun ensureNativeLibrariesLoaded() {
    MPVLib.ensureLoaded()
}

fun mpvCreate(appctx: Context) {
    ensureNativeLibrariesLoaded()
    MPVLib.create(appctx.applicationContext)
}

fun mpvInit() {
    ensureNativeLibrariesLoaded()
    MPVLib.init()
}

fun mpvDestroy() {
    ensureNativeLibrariesLoaded()
    MPVLib.destroy()
}

fun mpvAttachSurface(surface: Surface) {
    ensureNativeLibrariesLoaded()
    MPVLib.attachSurface(surface)
}

fun mpvDetachSurface() {
    ensureNativeLibrariesLoaded()
    MPVLib.detachSurface()
}

fun mpvCommand(cmd: Array<out String>) {
    ensureNativeLibrariesLoaded()
    MPVLib.command(cmd)
}

internal const val MPV_FIRE_AND_FORGET_COMMAND_ID = Long.MAX_VALUE
internal const val MPV_FIRE_AND_FORGET_RESULT_PROPERTY = "command-result/$MPV_FIRE_AND_FORGET_COMMAND_ID"

internal fun mpvCommandAsync(requestId: Long, cmd: Array<out String>): Int {
    ensureNativeLibrariesLoaded()
    return MPVLib.commandAsync(requestId, cmd)
}

internal fun mpvCommandFireAndForget(vararg cmd: String) {
    mpvCommandAsync(MPV_FIRE_AND_FORGET_COMMAND_ID, cmd)
}

internal fun mpvSetPropertyAsync(name: String, value: String) {
    mpvCommandFireAndForget("no-osd", "set", name, value)
}

internal fun mpvSetPropertyAsync(name: String, value: Int) {
    mpvCommandFireAndForget("no-osd", "set", name, value.toString())
}

internal fun mpvSetPropertyAsync(name: String, value: Double) {
    mpvCommandFireAndForget("no-osd", "set", name, value.toString())
}

internal fun mpvSetPropertyAsync(name: String, value: Boolean) {
    mpvCommandFireAndForget("no-osd", "set", name, if (value) "yes" else "no")
}

internal fun mpvLoadReplacementFile(filepath: String): Long {
    ensureNativeLibrariesLoaded()
    return MPVLib.loadFile(filepath)
}

fun mpvSetOptionString(name: String, value: String): Int {
    ensureNativeLibrariesLoaded()
    return MPVLib.setOptionString(name, value)
}

fun mpvGrabThumbnail(dimension: Int): Bitmap? {
    ensureNativeLibrariesLoaded()
    return MPVLib.grabThumbnail(dimension)
}
