package com.xingheyuzhuan.kgit.pack

import java.util.zip.DataFormatException
import java.util.zip.Inflater

internal actual fun inflateZlib(input: ByteArray, inputOffset: Int, expectedSize: Int): Inflated {
    require(inputOffset in input.indices) { "inputOffset out of bounds: $inputOffset" }
    require(expectedSize >= 0 && expectedSize < Int.MAX_VALUE) {
        "expectedSize out of bounds: $expectedSize"
    }

    val inflater = Inflater()
    try {
        inflater.setInput(input, inputOffset, input.size - inputOffset)
        val out = ByteArray(expectedSize)
        val probe = ByteArray(1)
        var produced = 0

        while (true) {
            val n: Int
            if (produced < expectedSize) {
                n = inflater.inflate(out, produced, expectedSize - produced)
                produced += n
            } else {
                n = inflater.inflate(probe, 0, 1)
                if (n > 0) error("Inflated data exceeds declared size $expectedSize")
            }
            if (inflater.finished()) break
            if (inflater.needsDictionary()) error("zlib dictionary not supported")
            if (inflater.needsInput()) error("Truncated zlib stream at offset $inputOffset")
            if (n == 0) error("zlib made no progress at offset $inputOffset")
        }

        if (produced != expectedSize) {
            error("Inflated size mismatch: expected $expectedSize, got $produced")
        }
        val consumed = (input.size - inputOffset) - inflater.remaining
        return Inflated(out, consumed)
    } catch (e: DataFormatException) {
        error("Invalid zlib stream at offset $inputOffset: ${e.message}")
    } finally {
        inflater.end()
    }
}
