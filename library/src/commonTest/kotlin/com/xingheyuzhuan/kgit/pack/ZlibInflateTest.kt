package com.xingheyuzhuan.kgit.pack

import okio.Buffer
import okio.deflate
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ZlibInflateTest {
    @Test
    fun inflatesStreamAndReportsConsumedBytes() {
        val payload = ByteArray(200_000) { (it * 31 + 7).toByte() }
        val compressed = deflate(payload)
        val trailing = "NEXT-OBJECT-HEADER".encodeToByteArray()
        val input = compressed + trailing

        val result = inflateZlib(input, 0, payload.size)

        assertContentEquals(payload, result.bytes)
        assertEquals(compressed.size, result.consumed)
    }

    @Test
    fun inflatesStreamAtNonZeroOffset() {
        val payload = "hello zlib".encodeToByteArray()
        val prefix = ByteArray(13) { 0x7f }
        val compressed = deflate(payload)
        val input = prefix + compressed + byteArrayOf(1, 2, 3)

        val result = inflateZlib(input, prefix.size, payload.size)

        assertContentEquals(payload, result.bytes)
        assertEquals(compressed.size, result.consumed)
    }

    @Test
    fun inflatesEmptyPayload() {
        val compressed = deflate(ByteArray(0))

        val result = inflateZlib(compressed + byteArrayOf(9), 0, 0)

        assertContentEquals(ByteArray(0), result.bytes)
        assertEquals(compressed.size, result.consumed)
    }

    @Test
    fun rejectsTruncatedStream() {
        val payload = ByteArray(4_096) { it.toByte() }
        val compressed = deflate(payload)
        val truncated = compressed.copyOf(compressed.size - 3)

        assertFailsWith<IllegalStateException> {
            inflateZlib(truncated, 0, payload.size)
        }
    }

    @Test
    fun rejectsPayloadLargerThanDeclaredSize() {
        val payload = "0123456789".encodeToByteArray()
        val compressed = deflate(payload)

        assertFailsWith<IllegalStateException> {
            inflateZlib(compressed, 0, payload.size - 1)
        }
    }
}

private fun deflate(payload: ByteArray): ByteArray {
    val source = Buffer().write(payload)
    val target = Buffer()
    val sink = target.deflate()
    sink.write(source, source.size)
    sink.close()
    return target.readByteArray()
}
