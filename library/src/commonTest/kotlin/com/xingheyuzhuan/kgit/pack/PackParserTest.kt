package com.xingheyuzhuan.kgit.pack

import com.xingheyuzhuan.kgit.model.ObjectType
import com.xingheyuzhuan.kgit.model.calculateGitSha1
import okio.Buffer
import okio.ByteString.Companion.toByteString
import okio.deflate
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class PackParserTest {
    @Test
    fun parsesConsecutiveObjectsInPackOrder() {
        val first = "hello".encodeToByteArray()
        val second = ByteArray(70_000) { (it % 251).toByte() }
        val third = ByteArray(0)
        val pack = buildPack(
            listOf(
                ObjectType.BLOB to first,
                ObjectType.BLOB to second,
                ObjectType.BLOB to third,
            )
        )

        val objects = PackParser(pack).parse()

        assertEquals(3, objects.size)
        assertContentEquals(first, objects[0].rawData)
        assertContentEquals(second, objects[1].rawData)
        assertContentEquals(third, objects[2].rawData)
        assertEquals(calculateGitSha1("blob", first), objects[0].sha1)
        assertEquals(calculateGitSha1("blob", second), objects[1].sha1)
        assertEquals(calculateGitSha1("blob", third), objects[2].sha1)
    }

    @Test
    fun resolvesOfsAndRefDeltaChain() {
        val baseData = "hello".encodeToByteArray()
        val ofsTarget = "hello world".encodeToByteArray()
        val refTarget = "hello world!".encodeToByteArray()
        val baseSha = calculateGitSha1("blob", baseData)
        val ofsTargetSha = calculateGitSha1("blob", ofsTarget)
        val refTargetSha = calculateGitSha1("blob", refTarget)
        val ofsDelta = deltaForAppend(baseData, " world")
        val refDelta = deltaForAppend(ofsTarget, "!")

        val body = Buffer()
        body.writeUtf8("PACK")
        body.writeInt(2)
        body.writeInt(3)

        val baseOffset = body.size.toInt()
        writeObjectHeader(body, ObjectType.BLOB.value, baseData.size)
        body.write(compress(baseData))

        val ofsOffset = body.size.toInt()
        writeObjectHeader(body, ObjectType.OFS_DELTA.value, ofsDelta.size)
        writeOffsetVarint(body, ofsOffset - baseOffset)
        body.write(compress(ofsDelta))

        writeObjectHeader(body, ObjectType.REF_DELTA.value, refDelta.size)
        body.write(hexToBytes(ofsTargetSha))
        body.write(compress(refDelta))

        val bodyBytes = body.readByteArray()
        val pack = Buffer().apply {
            write(bodyBytes)
            write(bodyBytes.toByteString().sha1())
        }.readByteArray()

        val objects = PackParser(pack).parse()

        assertEquals(3, objects.size)
        assertContentEquals(baseData, objects[0].rawData)
        assertContentEquals(ofsTarget, objects[1].rawData)
        assertContentEquals(refTarget, objects[2].rawData)
        assertEquals(baseSha, objects[0].sha1)
        assertEquals(ofsTargetSha, objects[1].sha1)
        assertEquals(refTargetSha, objects[2].sha1)
    }

    private fun buildPack(objects: List<Pair<ObjectType, ByteArray>>): ByteArray {
        val body = Buffer()
        body.writeUtf8("PACK")
        body.writeInt(2)
        body.writeInt(objects.size)
        for ((type, data) in objects) {
            writeObjectHeader(body, type.value, data.size)
            body.write(compress(data))
        }
        val bodyBytes = body.readByteArray()
        return Buffer().apply {
            write(bodyBytes)
            write(bodyBytes.toByteString().sha1())
        }.readByteArray()
    }

    private fun writeObjectHeader(buffer: Buffer, type: Int, size: Int) {
        var remaining = size
        var byte = ((type and 0x07) shl 4) or (remaining and 0x0F)
        remaining = remaining ushr 4
        if (remaining != 0) byte = byte or 0x80
        buffer.writeByte(byte)
        while (remaining != 0) {
            byte = remaining and 0x7F
            remaining = remaining ushr 7
            if (remaining != 0) byte = byte or 0x80
            buffer.writeByte(byte)
        }
    }

    private fun writeOffsetVarint(buffer: Buffer, offset: Int) {
        val bytes = mutableListOf<Int>()
        var value = offset
        bytes.add(value and 0x7F)
        value = value ushr 7
        while (value != 0) {
            value -= 1
            bytes.add(0x80 or (value and 0x7F))
            value = value ushr 7
        }
        for (i in bytes.indices.reversed()) {
            buffer.writeByte(bytes[i])
        }
    }

    private fun writeDeltaVarint(buffer: Buffer, value: Int) {
        var remaining = value
        while (true) {
            var byte = remaining and 0x7F
            remaining = remaining ushr 7
            if (remaining != 0) byte = byte or 0x80
            buffer.writeByte(byte)
            if (remaining == 0) break
        }
    }

    private fun deltaForAppend(base: ByteArray, suffix: String): ByteArray {
        val suffixBytes = suffix.encodeToByteArray()
        require(base.size in 1..0xFF)
        require(suffixBytes.size in 1..0x7F)
        val out = Buffer()
        writeDeltaVarint(out, base.size)
        writeDeltaVarint(out, base.size + suffixBytes.size)
        out.writeByte(0x90) // copy: size byte present, offset omitted (0)
        out.writeByte(base.size)
        out.writeByte(suffixBytes.size)
        out.write(suffixBytes)
        return out.readByteArray()
    }

    private fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0)
        return ByteArray(hex.length / 2) { index ->
            val high = hex[index * 2].digitToInt(16)
            val low = hex[index * 2 + 1].digitToInt(16)
            ((high shl 4) or low).toByte()
        }
    }

    private fun compress(data: ByteArray): ByteArray {
        val source = Buffer().write(data)
        val target = Buffer()
        val sink = target.deflate()
        sink.write(source, source.size)
        sink.close()
        return target.readByteArray()
    }
}
