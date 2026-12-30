package com.chargesentinel.data.local

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.chargesentinel.data.remote.ChargingException
import com.chargesentinel.data.remote.ChargingRequest
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source

internal class CredentialStorageException : Exception("无法访问本机加密授权。")

internal class CredentialStore(context: Context, private val keyAlias: String = "charge_sentinel_request_v1") {
    private val file = AtomicFile(File(context.noBackupFilesDir, "$keyAlias.enc"))

    suspend fun read(): ChargingRequest? = onDisk {
        val input = try {
            file.openRead()
        } catch (error: FileNotFoundException) {
            if (file.baseFile.exists()) throw error
            return@onDisk null
        }
        val encoded = input.source().buffer().use {
            if (it.request(MAX_BLOB + 1)) throw IOException()
            it.readByteArray()
        }
        if (encoded.size < 1 + IV_BYTES + TAG_BITS / 8 || encoded[0] != VERSION) throw IOException()
        val key = storedKey(keyStore()) ?: throw GeneralSecurityException()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, encoded, 1, IV_BYTES))
        cipher.updateAAD(AAD)
        val plain = cipher.doFinal(encoded, 1 + IV_BYTES, encoded.size - 1 - IV_BYTES)
        try {
            ChargingRequest.fromCurl(plain.decodeToString(throwOnInvalidSequence = true))
        } finally {
            plain.fill(0)
        }
    }

    suspend fun write(request: ChargingRequest) = onDisk {
        val key = storedKey(keyStore()) ?: generateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(AAD)
        val plain = request.normalizedText().encodeToByteArray()
        val encrypted = try {
            cipher.doFinal(plain)
        } finally {
            plain.fill(0)
        }
        val iv = cipher.iv
        if (iv.size != IV_BYTES || 1L + iv.size + encrypted.size > MAX_BLOB) throw IOException()
        val blob = byteArrayOf(VERSION) + iv + encrypted
        val output = file.startWrite()
        try {
            output.write(blob)
            file.finishWrite(output)
        } catch (error: IOException) {
            file.failWrite(output)
            throw error
        }
        file.openRead().source().buffer().use {
            if (it.request(blob.size + 1L) || !it.readByteArray().contentEquals(blob)) throw IOException()
        }
    }

    suspend fun delete() = onDisk {
        file.delete()
        if (file.baseFile.exists() || File("${file.baseFile.path}.bak").exists() || File("${file.baseFile.path}.new").exists()) {
            throw IOException()
        }
        // Removing the encryption key is best-effort once the on-disk credential is gone.
        try {
            keyStore().deleteEntry(keyAlias)
        } catch (_: GeneralSecurityException) {
            Unit
        } catch (_: IOException) {
            Unit
        } catch (_: ProviderException) {
            Unit
        } catch (_: SecurityException) {
            Unit
        }
    }

    private fun keyStore() = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun storedKey(store: KeyStore) = store.getKey(keyAlias, null) as? SecretKey

    private fun generateKey(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
        init(KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build())
        generateKey()
    }

    private suspend fun <T> onDisk(block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (_: IOException) {
            throw CredentialStorageException()
        } catch (_: GeneralSecurityException) {
            throw CredentialStorageException()
        } catch (_: ProviderException) {
            throw CredentialStorageException()
        } catch (_: SecurityException) {
            throw CredentialStorageException()
        } catch (_: ChargingException) {
            throw CredentialStorageException()
        }
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val VERSION: Byte = 1
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        const val MAX_BLOB = 2L * 1024 * 1024
        val AAD = "ChargeSentinel/credential/v1".encodeToByteArray()
    }
}
