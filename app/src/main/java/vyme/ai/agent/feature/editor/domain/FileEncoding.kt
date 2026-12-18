package vyme.ai.agent.feature.editor.domain

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Character encoding detection for text files: Converging "byte → string" encoding ambiguities into a single implementation,
 * is used uniformly for editors to read files and Git diff to read workspace files.
 *
 * Detection rules (by priority):
 * 1. With UTF-8/UTF-16 BOM → Decode by BOM (and strip BOM);
 * 2. Otherwise strict UTF-8 decoding ([CodingErrorAction.REPORT]) succeeds → UTF-8;
 * 3. Still failed → Decode according to GBK (GBK is a common Chinese Windows traditional encoding, covering most garbled scenes).
 *
 * Write-side convention: remember the detected [FileEncoding.charset] when reading, and write back with the same encoding when saving.
 * Prevent "GBK files from being silently converted to UTF-8" from destroying the original files.
 */
enum class FileEncoding(val charset: Charset, val bom: ByteArray?) {
    UTF_8(Charsets.UTF_8, byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())),
    UTF_16_LE(Charsets.UTF_16LE, byteArrayOf(0xFF.toByte(), 0xFE.toByte())),
    UTF_16_BE(Charsets.UTF_16BE, byteArrayOf(0xFE.toByte(), 0xFF.toByte())),
    GBK(Charset.forName("GBK"), null);

    /** Display name for UI display such as status bar. */
    val displayName: String
        get() = when (this) {
            UTF_8 -> "UTF-8"
            UTF_16_LE -> "UTF-16 LE"
            UTF_16_BE -> "UTF-16 BE"
            GBK -> "GBK"
        }

    companion object {
        /**
         * Detect the byte stream encoding and decode it into a string. Empty input returns a UTF-8 empty string.
         */
        fun decode(bytes: ByteArray): DecodedText {
            if (bytes.isEmpty()) return DecodedText("", UTF_8)
            val withBom = bytes.mapBom()?.let { (enc, rest) -> enc to rest }
            val (enc, body) = withBom ?: (detectBomless(bytes) to bytes)
            val text = String(body, enc.charset)
            return DecodedText(text, enc)
        }

        private fun ByteArray.mapBom(): Pair<FileEncoding, ByteArray>? {
            for (enc in entries) {
                val bom = enc.bom ?: continue
                if (size >= bom.size && bom.indices.all { this[it] == bom[it] }) {
                    return enc to copyOfRange(bom.size, size)
                }
            }
            return null
        }

        /** When there is no BOM: Strict UTF-8 is UTF-8 if successful, otherwise GBK. */
        private fun detectBomless(bytes: ByteArray): FileEncoding {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            return try {
                decoder.decode(ByteBuffer.wrap(bytes))
                UTF_8
            } catch (e: CharacterCodingException) {
                GBK
            }
        }
    }
}

/** Decoding result: string + detected encoding (used when writing back). */
data class DecodedText(val text: String, val encoding: FileEncoding)
