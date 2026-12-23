package com.xingheyuzhuan.kgit.pack

import com.xingheyuzhuan.kgit.logging.ProgressMonitor
import com.xingheyuzhuan.kgit.model.*
import okio.ByteString.Companion.toByteString

class PackParser(
    private val packBytes: ByteArray,
    private val progressMonitor: ProgressMonitor? = null
) {

    private class RawObject(
        val type: ObjectType,
        val data: ByteArray,
        val offset: Int,
        var baseOffset: Int? = null,
        var baseSha1: String? = null
    )

    private class PackReader(private val data: ByteArray) {
        var position: Int = 0

        fun readInt(): Int {
            if (position + 4 > data.size) {
                error("Unexpected end of packfile at offset $position")
            }
            val value = ((data[position].toInt() and 0xFF) shl 24) or
                ((data[position + 1].toInt() and 0xFF) shl 16) or
                ((data[position + 2].toInt() and 0xFF) shl 8) or
                (data[position + 3].toInt() and 0xFF)
            position += 4
            return value
        }

        private fun readUnsignedByte(): Int {
            if (position >= data.size) {
                error("Unexpected end of packfile at offset $position")
            }
            return data[position++].toInt() and 0xFF
        }

        fun readObjectTypeAndSize(): Pair<Int, Long> {
            var b = readUnsignedByte()
            val type = (b shr 4) and 0x07
            var size = (b and 0x0F).toLong()
            var shift = 4

            while ((b and 0x80) != 0) {
                b = readUnsignedByte()
                size = size or ((b and 0x7F).toLong() shl shift)
                shift += 7
            }
            return Pair(type, size)
        }

        fun readOffsetVarint(): Int {
            var b = readUnsignedByte()
            var offset = b and 0x7F
            while ((b and 0x80) != 0) {
                b = readUnsignedByte()
                offset = ((offset + 1) shl 7) or (b and 0x7F)
            }
            return offset
        }

        fun readBaseSha1Hex(): String {
            if (position + 20 > data.size) {
                error("Unexpected end of packfile at offset $position")
            }
            val value = data.copyOfRange(position, position + 20).toHexString()
            position += 20
            return value
        }
    }

    fun parse(): List<GitObject> {
        if (packBytes.size < 12) {
            error("Invalid Packfile length: ${packBytes.size}")
        }

        // 1. 校验魔数 "PACK"
        val packMagic = packBytes.decodeToString(0, 4)
        if (packMagic != "PACK") {
            error("Invalid Packfile header: $packMagic")
        }

        val reader = PackReader(packBytes)
        reader.position = 4

        // 2. 读取版本号 (4 字节) 和对象总数 (4 字节)
        val version = reader.readInt()
        if (version != 2) {
            error("Unsupported Packfile version: $version")
        }
        val objectCount = reader.readInt()

        val rawObjects = mutableListOf<RawObject>()

        // 3. 逐个流式解析原始二进制对象
        progressMonitor?.beginTask("Parsing packfile", objectCount)
        val checksumSize = 20
        var parsedCount = 0
        while (parsedCount < objectCount) {
            if (packBytes.size - reader.position <= checksumSize) {
                break
            }

            val objectOffset = reader.position
            val (typeInt, objectSize) = reader.readObjectTypeAndSize()

            when (typeInt) {
                1, 2, 3, 4 -> { // COMMIT, TREE, BLOB, TAG
                    val type = ObjectType.fromValue(typeInt)!!
                    val decompressed = readObjectData(reader, objectSize)
                    rawObjects.add(RawObject(type, decompressed, objectOffset))
                }
                6 -> { // OFS_DELTA
                    val baseOffsetDelta = reader.readOffsetVarint()
                    val baseOffset = objectOffset - baseOffsetDelta
                    val decompressed = readObjectData(reader, objectSize)
                    rawObjects.add(
                        RawObject(
                            type = ObjectType.OFS_DELTA,
                            data = decompressed,
                            offset = objectOffset,
                            baseOffset = baseOffset
                        )
                    )
                }
                7 -> { // REF_DELTA
                    val baseSha1 = reader.readBaseSha1Hex()
                    val decompressed = readObjectData(reader, objectSize)
                    rawObjects.add(
                        RawObject(
                            type = ObjectType.REF_DELTA,
                            data = decompressed,
                            offset = objectOffset,
                            baseSha1 = baseSha1
                        )
                    )
                }
                else -> error("Unknown Git object type: $typeInt")
            }
            progressMonitor?.update(1)
            parsedCount++
        }
        progressMonitor?.endTask()

        // 4. 校验 Packfile 文件尾部 20 字节 SHA-1 校验和
        if (packBytes.size >= 20) {
            val expectedChecksum = packBytes.copyOfRange(packBytes.size - 20, packBytes.size).toHexString()
            val actualChecksum = packBytes.toByteString(0, packBytes.size - 20).sha1().hex()
            if (expectedChecksum != actualChecksum) {
                error("Packfile integrity check failed! Expected: $expectedChecksum, Actual: $actualChecksum")
            }
        } else {
            error("Invalid Packfile length: missing 20-byte checksum trailer")
        }

        // 5. 还原 Delta 对象并构建 SHA-1 动态索引池
        val resolvedByOffset = mutableMapOf<Int, GitObject>()

        val deltaCount = rawObjects.count { it.type == ObjectType.OFS_DELTA || it.type == ObjectType.REF_DELTA }
        if (deltaCount > 0) {
            progressMonitor?.beginTask("Resolving deltas", deltaCount)
        }

        // OFS_DELTA 按基对象偏移索引，REF_DELTA 按基对象 SHA-1 索引
        val ofsDependents = mutableMapOf<Int, MutableList<RawObject>>()
        val refDependents = mutableMapOf<String, MutableList<RawObject>>()
        val queue = ArrayDeque<RawObject>()

        for (raw in rawObjects) {
            when (raw.type) {
                ObjectType.OFS_DELTA -> ofsDependents.getOrPut(raw.baseOffset!!) { mutableListOf() }.add(raw)
                ObjectType.REF_DELTA -> refDependents.getOrPut(raw.baseSha1!!) { mutableListOf() }.add(raw)
                else -> {
                    val resolved = createGitObject(raw.type, raw.data)
                    resolvedByOffset[raw.offset] = resolved
                    queue.add(raw)
                }
            }
        }

        fun resolveDependents(dependents: List<RawObject>?, baseObject: GitObject) {
            if (dependents == null) return
            for (delta in dependents) {
                if (delta.offset in resolvedByOffset) continue
                val restoredBytes = Delta.applyDelta(baseObject.rawData, delta.data)
                val resolved = createGitObject(baseObject.type, restoredBytes)
                resolvedByOffset[delta.offset] = resolved
                queue.add(delta)
                progressMonitor?.update(1)
            }
        }

        while (queue.isNotEmpty()) {
            val base = queue.removeFirst()
            val baseObject = resolvedByOffset.getValue(base.offset)
            resolveDependents(ofsDependents.remove(base.offset), baseObject)
            resolveDependents(refDependents.remove(baseObject.sha1), baseObject)
        }

        if (resolvedByOffset.size != rawObjects.size) {
            val unresolved = rawObjects.firstOrNull { it.offset !in resolvedByOffset }
            error(
                "Failed to resolve delta object at offset ${unresolved?.offset} " +
                    "(base: ${unresolved?.baseOffset ?: unresolved?.baseSha1})"
            )
        }

        if (deltaCount > 0) {
            progressMonitor?.endTask()
        }

        return rawObjects.map { resolvedByOffset.getValue(it.offset) }
    }

    /**
     * 解压当前游标处的一条 zlib 流，并按实际消费的输入字节数推进游标。
     */
    private fun readObjectData(
        reader: PackReader,
        expectedSize: Long,
    ): ByteArray {
        require(expectedSize in 0 until Int.MAX_VALUE.toLong()) {
            "Object size out of range: $expectedSize"
        }
        val inflated = inflateZlib(packBytes, reader.position, expectedSize.toInt())
        reader.position += inflated.consumed
        return inflated.bytes
    }

    private fun createGitObject(type: ObjectType, rawData: ByteArray): GitObject {
        val sha1 = calculateGitSha1(type.typeStr, rawData)
        return when (type) {
            ObjectType.COMMIT -> parseCommitObject(sha1, rawData)
            ObjectType.TREE -> parseTreeObject(sha1, rawData)
            ObjectType.BLOB, ObjectType.TAG -> BlobObject(sha1, rawData)
            else -> error("Cannot construct GitObject of type $type")
        }
    }

    private fun parseCommitObject(sha1: String, rawData: ByteArray): CommitObject {
        val content = rawData.decodeToString()
        val lines = content.lines()
        var treeHash = ""
        val parentHashes = mutableListOf<String>()
        var author = ""
        val messageBuilder = StringBuilder()
        var isMessageHeader = false

        for (line in lines) {
            if (isMessageHeader) {
                messageBuilder.append(line).append("\n")
                continue
            }
            if (line.isEmpty()) {
                isMessageHeader = true
                continue
            }
            when {
                line.startsWith("tree ") -> treeHash = line.removePrefix("tree ").trim()
                line.startsWith("parent ") -> parentHashes.add(line.removePrefix("parent ").trim())
                line.startsWith("author ") -> author = line.removePrefix("author ").trim()
            }
        }

        return CommitObject(
            sha1 = sha1,
            rawData = rawData,
            treeHash = treeHash,
            parentHashes = parentHashes,
            author = author,
            message = messageBuilder.toString().trim()
        )
    }

    private fun parseTreeObject(sha1: String, rawData: ByteArray): TreeObject {
        val entries = mutableListOf<TreeEntry>()
        var cursor = 0

        while (cursor < rawData.size) {
            var nullIndex = cursor
            while (nullIndex < rawData.size && rawData[nullIndex] != 0.toByte()) {
                nullIndex++
            }
            if (nullIndex >= rawData.size) break

            val modeAndName = rawData.copyOfRange(cursor, nullIndex).decodeToString()
            val parts = modeAndName.split(' ', limit = 2)
            val mode = parts[0]
            val name = parts[1]

            cursor = nullIndex + 1
            val entrySha1Bytes = rawData.copyOfRange(cursor, cursor + 20)
            val entrySha1 = entrySha1Bytes.toHexString()
            cursor += 20

            entries.add(TreeEntry(mode, name, entrySha1))
        }

        return TreeObject(sha1, rawData, entries)
    }
}

private fun ByteArray.toHexString(): String {
    val hexChars = "0123456789abcdef"
    val result = StringBuilder(size * 2)
    for (byte in this) {
        val i = byte.toInt() and 0xFF
        result.append(hexChars[i shr 4])
        result.append(hexChars[i and 0x0F])
    }
    return result.toString()
}
