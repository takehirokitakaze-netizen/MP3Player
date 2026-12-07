package jp.kitakaze.player

import java.io.ByteArrayOutputStream

/**
 * MP3 のタグ（ID3v2）の文字情報を書き換える。
 * 変更する項目の枠だけを差し替え、ジャケット画像など他の情報はそのまま残す。
 * タグが無いファイルには新しく ID3v2.3 のタグを付ける。
 */
object Id3Writer {

    class Unsupported(message: String) : Exception(message)

    /** 書き換えられる項目 */
    enum class Field { TITLE, TRACK, ARTIST, ALBUM, ALBUM_ARTIST, GENRE, YEAR }

    private class Frame(val id: String, val flags: ByteArray, val data: ByteArray)

    private fun frameIds(field: Field, version: Int): Pair<List<String>, String> = when (field) {
        Field.TITLE -> listOf("TIT2") to "TIT2"
        Field.TRACK -> listOf("TRCK") to "TRCK"
        Field.ARTIST -> listOf("TPE1") to "TPE1"
        Field.ALBUM -> listOf("TALB") to "TALB"
        Field.ALBUM_ARTIST -> listOf("TPE2") to "TPE2"
        Field.GENRE -> listOf("TCON") to "TCON"
        // 年は v2.3 が TYER、v2.4 が TDRC。古い方の枠も消しておく
        Field.YEAR -> listOf("TYER", "TDRC") to (if (version == 4) "TDRC" else "TYER")
    }

    private fun syncsafe(b: ByteArray, at: Int): Int =
        ((b[at].toInt() and 0x7f) shl 21) or ((b[at + 1].toInt() and 0x7f) shl 14) or
            ((b[at + 2].toInt() and 0x7f) shl 7) or (b[at + 3].toInt() and 0x7f)

    private fun int32(b: ByteArray, at: Int): Int =
        ((b[at].toInt() and 0xff) shl 24) or ((b[at + 1].toInt() and 0xff) shl 16) or
            ((b[at + 2].toInt() and 0xff) shl 8) or (b[at + 3].toInt() and 0xff)

    private fun syncsafeBytes(v: Int) = byteArrayOf(
        ((v shr 21) and 0x7f).toByte(), ((v shr 14) and 0x7f).toByte(),
        ((v shr 7) and 0x7f).toByte(), (v and 0x7f).toByte()
    )

    private fun int32Bytes(v: Int) = byteArrayOf(
        ((v shr 24) and 0xff).toByte(), ((v shr 16) and 0xff).toByte(),
        ((v shr 8) and 0xff).toByte(), (v and 0xff).toByte()
    )

    /** 文字の枠の中身。v2.4 は UTF-8、v2.3 は UTF-16（日本語のため） */
    private fun textData(text: String, version: Int): ByteArray =
        if (version == 4) {
            byteArrayOf(3) + text.toByteArray(Charsets.UTF_8)
        } else {
            byteArrayOf(1, 0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)
        }

    /**
     * file：MP3ファイルの中身全部。changes：変える項目と新しい値（空文字ならその項目を消す）。
     * 書き換えた後のファイルの中身を返す。
     */
    fun rewrite(file: ByteArray, changes: Map<Field, String>): ByteArray {
        var version = 3
        val frames = mutableListOf<Frame>()
        var audioStart = 0

        if (file.size >= 10 && file[0] == 'I'.code.toByte() && file[1] == 'D'.code.toByte() &&
            file[2] == '3'.code.toByte()
        ) {
            val major = file[3].toInt() and 0xff
            val flags = file[5].toInt() and 0xff
            if (major !in 3..4) throw Unsupported("古い形式のタグ（ID3v2.$major）")
            if (flags and 0x80 != 0) throw Unsupported("特殊な形式のタグ（非同期化）")
            val size = syncsafe(file, 6)
            val end = 10 + size
            audioStart = end + (if (major == 4 && flags and 0x10 != 0) 10 else 0)
            if (audioStart > file.size) throw Unsupported("タグが壊れています")
            version = major

            var pos = 10
            if (flags and 0x40 != 0) { // 拡張ヘッダーは読み飛ばす
                pos += if (major == 4) syncsafe(file, pos) else int32(file, pos) + 4
            }
            while (pos + 10 <= end) {
                if (file[pos].toInt() == 0) break // ここから先は詰め物
                val id = String(file, pos, 4, Charsets.ISO_8859_1)
                if (!id.all { it in 'A'..'Z' || it in '0'..'9' }) break
                val frameSize = if (major == 4) syncsafe(file, pos + 4) else int32(file, pos + 4)
                if (frameSize < 0 || pos + 10 + frameSize > end) break
                frames += Frame(id, file.copyOfRange(pos + 8, pos + 10), file.copyOfRange(pos + 10, pos + 10 + frameSize))
                pos += 10 + frameSize
            }
        }

        for ((field, value) in changes) {
            val (remove, write) = frameIds(field, version)
            frames.removeAll { it.id in remove }
            val v = value.trim()
            if (v.isNotEmpty()) frames += Frame(write, byteArrayOf(0, 0), textData(v, version))
        }

        val body = ByteArrayOutputStream()
        for (f in frames) {
            body.write(f.id.toByteArray(Charsets.ISO_8859_1))
            body.write(if (version == 4) syncsafeBytes(f.data.size) else int32Bytes(f.data.size))
            body.write(f.flags)
            body.write(f.data)
        }
        val padding = 1024
        val tagSize = body.size() + padding

        val out = ByteArrayOutputStream(file.size - audioStart + tagSize + 10)
        out.write(byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), version.toByte(), 0, 0))
        out.write(syncsafeBytes(tagSize))
        body.writeTo(out)
        out.write(ByteArray(padding))
        out.write(file, audioStart, file.size - audioStart)
        return out.toByteArray()
    }
}
