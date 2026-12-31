package com.kite.proxy.data.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Android Keystore AES-256-GCM 加密（§5.6）。
 * 密文格式：Base64( 0x01 | 12字节 IV | 密文+16字节 tag )
 * 密钥保存在 TEE/StrongBox，不导出。
 *
 * 注意：AndroidKeyStore 密钥默认 randomizedEncryptionRequired=true，
 * 禁止在加密时传调用方 IV（会抛 "Caller-provided IV not permitted"）。
 * 加密：init(ENCRYPT_MODE, key) 由 Keystore 生成 IV，cipher.iv 读出前置到密文；
 * 解密：从密文前 12 字节取出 IV，用 GCMParameterSpec(128, iv) 显式传入。
 */
object KeystoreCipher {
    private const val ALIAS = "kite_master"
    private const val PROVIDER = "AndroidKeyStore"
    private const val VERSION = 1.toByte()
    private const val IV_LEN = 12
    private const val TAG_BITS = 128

    @Synchronized
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(false)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, key())
        }
        val iv = cipher.iv
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val packed = ByteArray(1 + iv.size + body.size)
        packed[0] = VERSION
        System.arraycopy(iv, 0, packed, 1, iv.size)
        System.arraycopy(body, 0, packed, 1 + iv.size, body.size)
        return Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    fun decrypt(encoded: String): String {
        val packed = Base64.decode(encoded, Base64.NO_WRAP)
        require(packed.size > 1 + IV_LEN + 16 && packed[0] == VERSION) { "密文格式不正确" }
        val iv = packed.copyOfRange(1, 1 + IV_LEN)
        val body = packed.copyOfRange(1 + IV_LEN, packed.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, iv))
        }
        return String(cipher.doFinal(body), Charsets.UTF_8)
    }
}
