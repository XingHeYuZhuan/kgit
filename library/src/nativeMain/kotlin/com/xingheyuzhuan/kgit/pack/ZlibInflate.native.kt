package com.xingheyuzhuan.kgit.pack

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.free
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import platform.zlib.Z_BUF_ERROR
import platform.zlib.Z_DATA_ERROR
import platform.zlib.Z_NO_FLUSH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.inflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit2
import platform.zlib.z_stream_s

/**
 * 基于 zlib 的解压实现，处理内存中的字节数组。
 */
@OptIn(ExperimentalForeignApi::class)
internal actual fun inflateZlib(input: ByteArray, inputOffset: Int, expectedSize: Int): Inflated {
    require(inputOffset in input.indices) { "inputOffset out of bounds: $inputOffset" }
    require(expectedSize >= 0 && expectedSize < Int.MAX_VALUE) {
        "expectedSize out of bounds: $expectedSize"
    }

    // 将 ByteArray 转为 UByte 视图以匹配 zlib 的指针类型。
    val inputBytes = input.asUByteArray()
    // expectedSize 为 0 时仍保留一个可固定的缓冲，实际不会写入。
    val out = if (expectedSize == 0) ByteArray(1) else ByteArray(expectedSize)
    val outBytes = out.asUByteArray()
    val probe = ByteArray(1)
    val probeBytes = probe.asUByteArray()
    val stream = nativeHeap.alloc<z_stream_s> {
        zalloc = null
        zfree = null
        opaque = null
    }
    try {
        check(inflateInit2(strm = stream.ptr, windowBits = 15) == Z_OK) { "inflateInit2 failed" }
        var produced = 0
        inputBytes.usePinned { inputPin ->
            outBytes.usePinned { outputPin ->
                probeBytes.usePinned { probePin ->
                    stream.next_in = inputPin.addressOf(inputOffset)
                    stream.avail_in = (input.size - inputOffset).toUInt()

                    while (true) {
                        val lastAvailIn = stream.avail_in
                        val lastProduced = produced
                        val capacity: Int
                        if (produced < expectedSize) {
                            capacity = expectedSize - produced
                            stream.next_out = outputPin.addressOf(produced)
                        } else {
                            capacity = 1
                            stream.next_out = probePin.addressOf(0)
                        }
                        stream.avail_out = capacity.toUInt()

                        val status = inflate(stream.ptr, Z_NO_FLUSH)
                        val written = capacity - stream.avail_out.toInt()
                        if (produced < expectedSize) {
                            produced += written
                        } else if (written > 0) {
                            error("Inflated data exceeds declared size $expectedSize")
                        }

                        if (status == Z_STREAM_END) break
                        if (status != Z_OK && status != Z_BUF_ERROR) {
                            if (status == Z_DATA_ERROR) error("Invalid zlib stream at offset $inputOffset")
                            error("Unexpected inflate result $status at offset $inputOffset")
                        }
                        if (stream.avail_in == 0u) error("Truncated zlib stream at offset $inputOffset")
                        if (stream.avail_in == lastAvailIn && produced == lastProduced) {
                            error("zlib made no progress at offset $inputOffset")
                        }
                    }
                }
            }
        }

        if (produced != expectedSize) {
            error("Inflated size mismatch: expected $expectedSize, got $produced")
        }
        val consumed = (input.size - inputOffset) - stream.avail_in.toInt()
        return Inflated(if (expectedSize == 0) ByteArray(0) else out, consumed)
    } finally {
        inflateEnd(stream.ptr)
        nativeHeap.free(stream)
    }
}
