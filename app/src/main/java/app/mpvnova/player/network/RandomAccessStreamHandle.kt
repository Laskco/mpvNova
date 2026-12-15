package app.mpvnova.player.network

import java.io.Closeable
import java.io.IOException

internal interface RandomAccessStreamHandle : Closeable {
    @Throws(IOException::class)
    fun fileLength(): Long

    @Throws(IOException::class)
    fun readAt(offset: Long, buffer: ByteArray, maxBytes: Int): Int
}
