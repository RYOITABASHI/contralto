package dev.contralto.app.chatgpt

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dev.contralto.core.chatgpt.PlanVault
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * One encrypted file (AES-256-GCM). The key is made inside the phone's Keystore and cannot leave it, so the file is worth
 * nothing elsewhere. Kept in noBackupFilesDir and not part of the settings transfer (SettingsBundle). Replaced as a whole.
 * Errors name the step only.
 */
class SecretFile(private val file: File, private val keys: Keys) : PlanVault {
    interface Keys {
        /** The existing key, or null. */
        fun find(): SecretKey?
        fun create(): SecretKey
        fun delete()
    }

    private val tmp = File(file.path + ".new")

    @Synchronized
    override fun read(): String? {
        if (!file.exists()) return null
        val bytes = try { file.readBytes() } catch (_: IOException) { throw IOException("secret store: read") }
        return open(bytes, guarded("key") { keys.find() } ?: throw IOException("secret store: no key"))
    }

    @Synchronized
    override fun write(text: String) {
        // With a file but no key the old content is lost for good; only clear() may decide that.
        val key = guarded("key") { keys.find() ?: if (file.exists()) null else keys.create() } ?: throw IOException("secret store: no key")
        val bytes = seal(text, key)
        // Written beside it and moved over it: after a crash there is the old file or the new one, never half of one.
        try {
            FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) { tmp.delete(); throw IOException("secret store: write") }
    }

    @Synchronized
    override fun clear() {
        file.delete(); tmp.delete()
        runCatching { keys.delete() }
    }

    companion object {
        private const val ALIAS = "contralto.chatgpt.v1"
        private val AAD = ALIAS.toByteArray()
        private const val IV = 12

        fun of(context: android.content.Context) = SecretFile(File(context.applicationContext.noBackupFilesDir, "chatgpt.bin"), AndroidKeys)

        internal fun seal(text: String, key: SecretKey): ByteArray = guarded("encrypt") {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key) // the Keystore makes the IV itself, a new one each time
            c.updateAAD(AAD)
            c.iv.also { check(it.size == IV) } + c.doFinal(text.toByteArray())
        }

        internal fun open(bytes: ByteArray, key: SecretKey): String = guarded("decrypt") {
            if (bytes.size <= IV) throw IOException("secret store: short")
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, IV))
            c.updateAAD(AAD)
            String(c.doFinal(bytes, IV, bytes.size - IV))
        }

        /** Keystore trouble comes as checked and unchecked exceptions alike. */
        private inline fun <T> guarded(step: String, block: () -> T): T = try { block() }
            catch (e: GeneralSecurityException) { throw IOException("secret store: $step ${e.javaClass.simpleName}") }
            catch (e: RuntimeException) { throw IOException("secret store: $step ${e.javaClass.simpleName}") }
    }

    private object AndroidKeys : Keys {
        private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        override fun find(): SecretKey? = store().getKey(ALIAS, null) as SecretKey?
        override fun create(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            generateKey()
        }
        override fun delete() = store().deleteEntry(ALIAS)
    }
}
