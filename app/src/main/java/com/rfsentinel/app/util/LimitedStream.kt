package com.rfsentinel.app.util

import java.io.IOException
import java.io.InputStream

/** Reads [inner] but fails once more than [limit] bytes came through: a download can't fill the phone's memory. */
class LimitedStream(private val inner: InputStream, private val limit: Long) : InputStream() {
    private var n = 0L
    override fun read(): Int { val b = inner.read(); if (b >= 0 && ++n > limit) throw IOException("Too big"); return b }
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val r = inner.read(b, off, len); if (r > 0) { n += r; if (n > limit) throw IOException("Too big") }; return r
    }
    override fun close() = inner.close()
}
