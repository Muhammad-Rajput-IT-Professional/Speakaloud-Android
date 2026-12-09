package com.speakaloud.app.speech

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * Edge's current v2 GEC wire algorithm, independently expressed with wrapping Int arithmetic.
 * Protocol reference: rany2/edge-tts, src/edge_tts/drm.py (LGPL-3.0).
 * No user text or stable device identifier participates in this token.
 */
internal object EdgeToken {
    const val TRUSTED_CLIENT = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
    const val VERSION = "2-143.0.3650.75"

    fun generate(unixSeconds: Long): String {
        val windows = unixSeconds + 11644473600L
        val ticks = (windows - Math.floorMod(windows, 300)) * 10_000_000L
        val data = "$ticks$TRUSTED_CLIENT".toByteArray(Charsets.US_ASCII)
        val digest = digest(data)
        val keys = ByteBuffer.wrap(digest).order(ByteOrder.LITTLE_ENDIAN)
        val a = keys.int or 1
        val b = keys.int or 1
        val factors = intArrayOf(a * 0x82893933L.toInt(), b * 0x82893933L.toInt())
        val coefficients = words(
            "E82E91B1 B32700D0 44DE24C6 88DFF51D 3BEB65BC 29514038 C89C5933 B328CBDF " +
                "8D1EC211 D405B4D5 314EF5D5 26E55F3C E92491B1 607801C6 F0A5B9D5 82B2C1FB " +
                "06064CF3 FA51A3DA DA79FA60 207CC464 BED20560 3C3C74F3 89F9C9F8 D2D14B61 " +
                "35FA38C6 BB04A2C1 CB49E3C6 C5626167",
        )
        val terms = mutableListOf<Int>()
        val offsets = mutableListOf<Int>()
        for (i in 0 until 14) {
            terms += coefficients[2 * i] * factors[i % 2]
            offsets += coefficients[2 * i + 1]
        }
        val withZero = byteArrayOf(0) + data
        val paddedWords = ((withZero.size + 3) / 4 + 1) / 2 * 2
        val little = ByteBuffer.wrap(withZero.copyOf(paddedWords * 4)).order(ByteOrder.LITTLE_ENDIAN)
        repeat(paddedWords) { i ->
            val word = little.int
            var term = word * if (i % 2 == 0) a else b
            var offset = rol16(word) * if (i % 2 == 0) 0xEF0569FBL.toInt() else 0xC31713DBL.toInt()
            if (i == 0) {
                term += 0xF2F90B1AL.toInt() * factors[0]
                offset += 0x0B1A0000
            }
            terms += term
            offsets += offset
        }
        var swapAcc = 0
        var swapLast = 0
        var state = 0
        var acc = 0
        for (i in terms.indices step 2) {
            var q = rol16(offsets[i] + terms[i]) * 0x76F50F34
            swapAcc += rol16(q) * 0xC3EFEA97L.toInt() + q
            q = rol16(offsets[i + 1] + terms[i + 1]) * 0x1881CE3C
            swapLast = rol16(q) * 0x35BD1EC9 + q
            swapAcc += swapLast
            state = state * a + terms[i]
            for (factor in words("CF98B111 87085B9F 12CEB96D 257E1D83")) state = rol16(state) * factor
            acc += state
            state = state * b + terms[i + 1]
            for (factor in words("A27416F5 D38396FF 7C932B89 BFA49F69")) state = rol16(state) * factor
            acc += state
        }
        val cs64 = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(swapLast xor state).putInt(swapAcc xor acc).array()
        return (cs64.hex() + "-" + digest.hex()).uppercase(Locale.ROOT)
    }

    private fun digest(data: ByteArray): ByteArray {
        val w = IntArray(64)
        w[14] = (data[0].toInt() and 255 shl 16) or
            (data[1].toInt() and 255 shl 8) or (data[2].toInt() and 255)
        w[15] = ByteBuffer.wrap(data, 3, 4).int
        val seed = words(
            "EB24BF9E 1558691F A0C09EE2 0CFA32BA A622EE8C D1DD9491 C0DD25A0 F9E70AB6 " +
                "F0C31573 7058CE4E 7188E606 00E5AB33 D258B060 72766564",
        )
        for (i in 16..29) {
            var value = seed[i - 16]
            if (i - 2 >= 14) value += small1(w[i - 2]) xor if (i == 16) 0x000B92C0 else 0
            if (i - 7 >= 14) value += w[i - 7]
            if (i - 15 >= 14) value += small0(w[i - 15]) xor if (i == 29) 0x059C0B80 else 0
            w[i] = value
        }
        w[30] = small1(w[28]) + w[23] + small0(w[15]) + w[14] +
            0xC9DC06A7L.toInt() - constants[14]
        expand(w, 31)
        val prefixState = words("FD9FBEA2 91243CE7 BE499094 CD2E1E0A 6C006F49 04BD35AB FEB0A7E4 03EFFBD2")
        val working = rounds(prefixState, w, 14)
        var state = IntArray(8) { initial[it] + working[it] }
        val length = 57 + data.size
        val padding = Math.floorMod(55 - length, 64)
        val tail = ByteBuffer.allocate(data.size - 7 + 1 + padding + 8)
            .put(data, 7, data.size - 7).put(0x80.toByte()).put(ByteArray(padding))
            .putLong(length * 8L).array()
        for (offset in tail.indices step 64) {
            val block = ByteBuffer.wrap(tail, offset, 64)
            repeat(16) { w[it] = block.int }
            expand(w, 16)
            val next = rounds(state, w, 0)
            state = IntArray(8) { state[it] + next[it] }
        }
        return ByteBuffer.allocate(32).apply { state.forEach { putInt(it) } }.array()
    }

    private fun expand(w: IntArray, start: Int) {
        for (i in start..63) w[i] = small1(w[i - 2]) + w[i - 7] + small0(w[i - 15]) + w[i - 16]
    }

    private fun rounds(state: IntArray, w: IntArray, start: Int): IntArray {
        var a = state[0]; var b = state[1]; var c = state[2]; var d = state[3]
        var e = state[4]; var f = state[5]; var g = state[6]; var h = state[7]
        for (i in start..63) {
            val k = if (start == 14 && i == 14) 0xC9DC06A7L.toInt() else constants[i]
            val t1 = h + (ror(e, 6) xor ror(e, 11) xor ror(e, 25)) +
                (g xor (e and (f xor g))) + k + w[i]
            val t2 = (ror(a, 2) xor ror(a, 13) xor ror(a, 22)) +
                ((a and b) or (c and (a or b)))
            h = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2
        }
        return intArrayOf(a, b, c, d, e, f, g, h)
    }

    private fun small0(x: Int) = ror(x, 7) xor ror(x, 18) xor (x ushr 3)
    private fun small1(x: Int) = ror(x, 17) xor ror(x, 19) xor (x ushr 10)
    private fun ror(x: Int, n: Int) = Integer.rotateRight(x, n)
    private fun rol16(x: Int) = Integer.rotateLeft(x, 16)
    private fun words(s: String) = s.split(' ').map { it.toLong(16).toInt() }.toIntArray()
    private val initial = words("6A09E667 BB67AE85 3C6EF372 A54FF53A 510E527F 9B05688C 1F83D9AB 5BE0CD19")
    private val constants = words(
        "428A2F98 71374491 B5C0FBCF E9B5DBA5 3956C25B 59F111F1 923F82A4 AB1C5ED5 " +
            "D807AA98 12835B01 243185BE 550C7DC3 72BE5D74 80DEB1FE 9BDC06A7 C19BF174 " +
            "E49B69C1 EFBE4786 0FC19DC6 240CA1CC 2DE92C6F 4A7484AA 5CB0A9DC 76F988DA " +
            "983E5152 A831C66D B00327C8 BF597FC7 C6E00BF3 D5A79147 06CA6351 14292967 " +
            "27B70A85 2E1B2138 4D2C6DFC 53380D13 650A7354 766A0ABB 81C2C92E 92722C85 " +
            "A2BFE8A1 A81A664B C24B8B70 C76C51A3 D192E819 D6990624 F40E3585 106AA070 " +
            "19A4C116 1E376C08 2748774C 34B0BCB5 391C0CB3 4ED8AA4A 5B9CCA4F 682E6FF3 " +
            "748F82EE 78A5636F 84C87814 8CC70208 90BEFFFA A4506CEB BEF9A3F7 C67178F2",
    )
}
