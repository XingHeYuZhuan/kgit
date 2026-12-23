package com.xingheyuzhuan.kgit.pack

/**
 * 单条 zlib 流的解压结果。
 */
internal class Inflated(
    /** 解压后的数据，长度等于 pack 对象头中声明的 size。 */
    val bytes: ByteArray,
    /** 本次解压实际消耗的输入字节数（zlib 头 + DEFLATE 数据 + Adler-32）。 */
    val consumed: Int,
)

/**
 * 从 [input] 的 [inputOffset] 处开始解压一条 zlib 流，期望解压出 [expectedSize] 字节。
 *
 * pack 中每条 zlib 流没有显式的长度前缀，因此调用方必须用 [Inflated.consumed] 而不是
 * [Inflated.bytes] 的大小来推进游标。
 *
 * 仅支持 zlib 封装格式（RFC 1950），不支持 raw DEFLATE 或 gzip 封装。
 *
 * @throws IllegalStateException 流损坏、被截断或与 [expectedSize] 不一致时抛出。
 */
internal expect fun inflateZlib(
    input: ByteArray,
    inputOffset: Int,
    expectedSize: Int,
): Inflated
