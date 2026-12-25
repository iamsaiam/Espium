package com.aroet.espium.browser

import java.io.InputStream
import java.io.FilterInputStream
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

internal object HlsAes128 {
    fun decryptingStream(encrypted: InputStream, key: ByteArray, iv: ByteArray): InputStream {
        require(key.size == 16) { "HLS AES-128 key must contain 16 bytes" }
        require(iv.size == 16) { "HLS AES-128 IV must contain 16 bytes" }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return CipherInputStream(encrypted, cipher)
    }
}

/** Limits a media response to the selected resource range before parsing or decryption. */
internal class BoundedMediaInputStream(
    input: InputStream,
    byteLimit: Long,
) : FilterInputStream(input) {
    var bytesRemaining: Long = byteLimit
        private set

    init {
        require(byteLimit > 0L) { "Media byte range is empty." }
    }

    override fun read(): Int {
        if (bytesRemaining == 0L) return -1
        val value = super.read()
        if (value >= 0) bytesRemaining--
        return value
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return -1
        val count = super.read(buffer, offset, minOf(length.toLong(), bytesRemaining).toInt())
        if (count > 0) bytesRemaining -= count
        return count
    }
}
