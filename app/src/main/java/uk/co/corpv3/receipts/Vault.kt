package uk.co.corpv3.receipts

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Vault storage on this phone + encrypted sync through Drive › CorpV3 Receipts › Vault.
 * Only encrypted data is ever written to disk or Drive.
 */
class VaultRepo(context: Context) {
    private val ctx = context.applicationContext
    private val store = Store(ctx)
    private val dir = File(ctx.filesDir, "vault").apply { mkdirs() }
    private val prefs = ctx.getSharedPreferences("corpv3_vault", Context.MODE_PRIVATE)
    private val metaFile = File(dir, "meta.json")

    fun meta(): VaultMeta? = try { VaultMeta.from(metaFile.readText()) } catch (_: Exception) { null }

    private fun saveMetaLocal(m: VaultMeta) { metaFile.writeText(m.toJson()); prefs.edit().putBoolean("meta_dirty", true).apply() }

    // ---- Pairing code: kept on this phone only, encrypted with a key held by Android's secure key store
    fun familyCode(): String? = prefs.getString("family", null)?.let { DeviceKey.decrypt(it) }
    fun setFamilyCode(code: String) { prefs.edit().putString("family", DeviceKey.encrypt(VaultCrypto.normalizeCode(code))).apply() }
    val paired get() = familyCode() != null

    // ---- Setup / profiles
    fun create(adminName: String, pin: String): VaultMeta.Companion.Created {
        val c = VaultMeta.create(adminName, pin)
        setFamilyCode(c.familyCode)
        saveMetaLocal(c.meta)
        saveEntries(c.admin.id, c.vk, emptyList())
        return c
    }

    fun addProfile(name: String, pin: String): Pair<VaultProfile, ByteArray> {
        val m = meta() ?: error("Vault not set up")
        val (p, vk) = m.newProfile(name, pin, familyCode() ?: error("Not paired"))
        saveMetaLocal(m.withProfile(p))
        saveEntries(p.id, vk, emptyList())
        return p to vk
    }

    fun updateProfile(p: VaultProfile) { val m = meta() ?: return; saveMetaLocal(m.withProfile(p)) }

    fun saveMeta(m: VaultMeta) = saveMetaLocal(m)

    fun deleteProfile(p: VaultProfile) {
        updateProfile(p.copy(deleted = true, updated = System.currentTimeMillis()))
        File(dir, "${p.id}.json").delete()
        store.queueTrash("Vault/${p.id}.json")
        UploadWorker.kick(ctx)
        VaultBio.disable(ctx, p.id)
    }

    // ---- Wrong-passcode lock-out: 5 tries, then 30 s, 1 min, 5 min, 15 min…
    fun lockedForMs(id: String): Long = (prefs.getLong("lock_$id", 0) - System.currentTimeMillis()).coerceAtLeast(0)

    fun recordFail(id: String) {
        val n = prefs.getInt("fails_$id", 0) + 1
        val wait = when { n < 5 -> 0L; n == 5 -> 30_000L; n == 6 -> 60_000L; n == 7 -> 300_000L; else -> 900_000L }
        prefs.edit().putInt("fails_$id", n).putLong("lock_$id", System.currentTimeMillis() + wait).apply()
    }

    fun triesLeft(id: String) = (5 - prefs.getInt("fails_$id", 0)).coerceAtLeast(0)
    fun recordSuccess(id: String) { prefs.edit().remove("fails_$id").remove("lock_$id").apply() }

    // ---- Passwords of one profile
    private fun blobFile(id: String) = File(dir, "$id.json")

    fun entries(id: String, vk: ByteArray): List<VaultEntry> =
        try { VaultBlob.open(vk, blobFile(id).readText()) } catch (_: Exception) { emptyList() }

    fun saveEntries(id: String, vk: ByteArray, list: List<VaultEntry>) {
        blobFile(id).writeText(VaultBlob.seal(id, vk, list))
        prefs.edit().putBoolean("dirty_$id", true).apply()
    }

    fun upsert(id: String, vk: ByteArray, e: VaultEntry) =
        saveEntries(id, vk, entries(id, vk).filter { it.id != e.id } + e.copy(updated = System.currentTimeMillis()))

    fun remove(id: String, vk: ByteArray, e: VaultEntry) =
        upsert(id, vk, e.copy(deleted = true, password = "", username = "", note = ""))

    // ---- Sync with Drive (meta always; a profile's passwords only while it is unlocked)
    private fun remoteText(client: DriveClient, list: List<RemoteEntry>, path: String): String? {
        val e = list.firstOrNull { it.path == path } ?: return null
        e.text?.let { return it }
        val tmp = File(ctx.cacheDir, "vault_dl.json")
        client.download(e.id, tmp)
        return tmp.readText().also { tmp.delete() }
    }

    private fun upload(client: DriveClient, name: String, text: String) {
        val tmp = File(ctx.cacheDir, "vault_up_$name")
        tmp.writeText(text)
        try { client.upload(listOf("Vault"), name, tmp, overwrite = true) } finally { tmp.delete() }
    }

    /** Returns true if Drive was reached. */
    fun sync(unlocked: Pair<VaultProfile, ByteArray>? = null): Boolean {
        if (!store.driveConfigured) return false
        return try {
            val client = DriveClient(store.driveUrl, store.driveKey)
            val list = client.tree().filter { it.path.startsWith("Vault/") }
            val remoteMeta = remoteText(client, list, "Vault/meta.json")?.let { VaultMeta.from(it) }
            val local = meta()
            val merged = when {
                local == null -> remoteMeta
                remoteMeta == null -> local
                !remoteMeta.sameVault(local) -> remoteMeta          // a different vault: Drive's is the real one
                else -> local.merge(remoteMeta)
            }
            if (merged != null) {
                metaFile.writeText(merged.toJson())
                if (remoteMeta == null || merged.toJson() != remoteMeta.toJson()) upload(client, "meta.json", merged.toJson())
                prefs.edit().putBoolean("meta_dirty", false).apply()
            }
            unlocked?.let { (p, vk) ->
                val path = "Vault/${p.id}.json"
                val remote = remoteText(client, list, path)?.let { runCatching { VaultBlob.open(vk, it) }.getOrNull() }
                val mine = entries(p.id, vk)
                val all = if (remote == null) mine else VaultBlob.merge(mine, remote)
                val changed = remote == null || all.toSet() != remote.toSet()
                blobFile(p.id).writeText(VaultBlob.seal(p.id, vk, all))
                if (changed || prefs.getBoolean("dirty_${p.id}", false)) upload(client, "${p.id}.json", VaultBlob.seal(p.id, vk, all))
                prefs.edit().putBoolean("dirty_${p.id}", false).apply()
            }
            true
        } catch (_: Exception) { false }
    }
}

/** A key inside Android's secure key store (never leaves the phone) used to protect the pairing code. */
object DeviceKey {
    private const val ALIAS = "corpv3_vault_device"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return g.generateKey()
    }

    fun encrypt(s: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key())
        return VaultCrypto.b64(c.iv + c.doFinal(s.toByteArray()))
    }

    fun decrypt(s: String): String? = try {
        val all = VaultCrypto.unb64(s)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, all, 0, 12))
        String(c.doFinal(all, 12, all.size - 12))
    } catch (_: Exception) { null }
}

/** Fingerprint / face unlock: the profile key is stored encrypted by a key that only opens after a biometric check. */
object VaultBio {
    private fun alias(id: String) = "corpv3_vault_bio_$id"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("corpv3_vault", Context.MODE_PRIVATE)

    fun available(ctx: Context) =
        BiometricManager.from(ctx).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    fun enabled(ctx: Context, id: String) = prefs(ctx).contains("bio_$id")

    private fun key(id: String, create: Boolean): SecretKey? {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias(id), null) as? SecretKey)?.let { return it }
        if (!create) return null
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(alias(id), KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true).build())
        return g.generateKey()
    }

    fun disable(ctx: Context, id: String) {
        prefs(ctx).edit().remove("bio_$id").apply()
        try { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias(id)) } catch (_: Exception) { }
    }

    private fun prompt(a: FragmentActivity, title: String, cipher: Cipher, done: (Cipher?) -> Unit) {
        val info = BiometricPrompt.PromptInfo.Builder().setTitle(title).setSubtitle("CorpV3 Vault")
            .setNegativeButtonText("Use passcode").setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG).build()
        BiometricPrompt(a, ContextCompat.getMainExecutor(a), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) { done(r.cryptoObject?.cipher) }
            override fun onAuthenticationError(code: Int, msg: CharSequence) { done(null) }
        }).authenticate(info, BiometricPrompt.CryptoObject(cipher))
    }

    fun enable(a: FragmentActivity, id: String, vk: ByteArray, done: (Boolean) -> Unit) {
        try {
            disable(a, id)
            val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key(id, true))
            prompt(a, "Turn on fingerprint unlock", c) { ok ->
                if (ok == null) { done(false); return@prompt }
                val sealed = VaultCrypto.b64(ok.iv + ok.doFinal(vk))
                prefs(a).edit().putString("bio_$id", sealed).apply(); done(true)
            }
        } catch (_: Exception) { done(false) }
    }

    /** Calls back with the profile key, or null (cancelled / not set up / fingerprints changed). */
    fun unlock(a: FragmentActivity, id: String, done: (ByteArray?) -> Unit) {
        val sealed = prefs(a).getString("bio_$id", null) ?: return done(null)
        try {
            val all = VaultCrypto.unb64(sealed)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(id, false) ?: return done(null), GCMParameterSpec(128, all, 0, 12))
            prompt(a, "Unlock vault", c) { ok -> done(ok?.let { runCatching { it.doFinal(all, 12, all.size - 12) }.getOrNull() }) }
        } catch (_: KeyPermanentlyInvalidatedException) {
            disable(a, id); done(null)   // fingerprints were changed on the phone: passcode needed once
        } catch (_: Exception) { done(null) }
    }
}
