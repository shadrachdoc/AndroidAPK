package uk.co.corpv3.receipts

import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/**
 * Vault encryption (pure Kotlin - no Android - so it is unit tested on the computer).
 *
 * - Every profile has its own random 256-bit vault key (VK). Its passwords are sealed with AES-256-GCM under VK.
 * - VK is stored wrapped by a key derived (PBKDF2-SHA256) from the profile passcode + the family pairing code.
 *   The pairing code never goes to Drive, so a copy of the Drive files can't be brute-forced from the passcode.
 * - For non-admin profiles VK is also wrapped with the admin's RSA public key (admin can reset / recover).
 * - The admin's VK is also wrapped by a one-time recovery code (in case the admin forgets their passcode).
 */
object VaultCrypto {
    private val rnd = SecureRandom()
    private val b64e = Base64.getEncoder()
    private val b64d = Base64.getDecoder()
    const val ITERATIONS = 120_000

    fun random(n: Int) = ByteArray(n).also { rnd.nextBytes(it) }
    fun b64(b: ByteArray): String = b64e.encodeToString(b)
    fun unb64(s: String): ByteArray = b64d.decode(s)

    /** 24 easy-to-type characters (no 0/O/1/I), shown as XXXX-XXXX-XXXX-XXXX-XXXX-XXXX (~120 bits). */
    fun newCode(): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        return (0 until 24).map { alphabet[rnd.nextInt(alphabet.length)] }.chunked(4).joinToString("-") { it.joinToString("") }
    }

    /** Ignores dashes, spaces and case; 0 and 1 typed by mistake count as O and I. */
    fun normalizeCode(s: String) = s.uppercase().filter { it.isLetterOrDigit() }.replace('0', 'O').replace('1', 'I')

    fun derive(secret: String, salt: ByteArray, iterations: Int = ITERATIONS): ByteArray {
        val spec = PBEKeySpec(secret.toCharArray(), salt, iterations, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    fun pinKey(pin: String, familyCode: String, salt: ByteArray, iterations: Int = ITERATIONS) =
        derive(pin + "|" + normalizeCode(familyCode), salt, iterations)

    /** AES-256-GCM. Output = base64(iv || ciphertext+tag). Wrong key -> exception. */
    fun seal(key: ByteArray, plain: ByteArray): String {
        val iv = random(12)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return b64(iv + c.doFinal(plain))
    }

    fun open(key: ByteArray, sealed: String): ByteArray {
        val all = unb64(sealed)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, all, 0, 12))
        return c.doFinal(all, 12, all.size - 12)
    }

    data class RsaPair(val publicB64: String, val privatePkcs8: ByteArray)

    fun rsaPair(): RsaPair {
        val g = KeyPairGenerator.getInstance("RSA"); g.initialize(2048)
        val kp = g.generateKeyPair()
        return RsaPair(b64(kp.public.encoded), kp.private.encoded)
    }

    private val oaep = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)

    fun rsaWrap(publicB64: String, data: ByteArray): String {
        val pub = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(unb64(publicB64)))
        val c = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
        c.init(Cipher.ENCRYPT_MODE, pub, oaep)
        return b64(c.doFinal(data))
    }

    fun rsaUnwrap(privatePkcs8: ByteArray, wrapped: String): ByteArray {
        val priv = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(privatePkcs8))
        val c = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
        c.init(Cipher.DECRYPT_MODE, priv, oaep)
        return c.doFinal(unb64(wrapped))
    }

    fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(12)
}

/** One vault profile (e.g. Shadrach, Doris). No secrets in here except wrapped keys. */
data class VaultProfile(
    val id: String,
    val name: String,
    val admin: Boolean,
    val salt: String,
    val iterations: Int,
    val wrapped: String,          // VK sealed with passcode+pairing key
    val escrow: String?,          // VK wrapped for the admin (null for the admin profile)
    val updated: Long,
    val deleted: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("admin", admin).put("salt", salt)
        .put("iter", iterations).put("wrapped", wrapped).put("escrow", escrow ?: JSONObject.NULL)
        .put("updated", updated).put("deleted", deleted)

    companion object {
        fun from(o: JSONObject) = VaultProfile(o.getString("id"), o.getString("name"), o.optBoolean("admin"),
            o.getString("salt"), o.optInt("iter", VaultCrypto.ITERATIONS), o.getString("wrapped"),
            if (o.isNull("escrow")) null else o.optString("escrow"), o.optLong("updated"), o.optBoolean("deleted"))
    }
}

/** The shared vault description kept in Drive › CorpV3 Receipts › Vault › meta.json. */
data class VaultMeta(
    val adminId: String,
    val adminPublic: String,
    val adminPrivate: String,     // admin RSA private key sealed with the admin VK
    val recoverySalt: String,
    val recoveryWrapped: String,  // admin VK sealed with the recovery code
    val familySalt: String,
    val familyCheck: String,      // proves a typed pairing code is right
    val profiles: List<VaultProfile>,
    val rev: Long = 0,            // bumps when the admin changes, so the newest choice wins on sync
) {
    val live get() = profiles.filter { !it.deleted }

    fun toJson(): String = JSONObject().put("v", 1).put("adminId", adminId).put("adminPublic", adminPublic)
        .put("adminPrivate", adminPrivate).put("recoverySalt", recoverySalt).put("recoveryWrapped", recoveryWrapped)
        .put("familySalt", familySalt).put("familyCheck", familyCheck).put("rev", rev)
        .put("profiles", JSONArray().apply { profiles.forEach { put(it.toJson()) } }).toString()

    fun withProfile(p: VaultProfile) = copy(profiles = profiles.filter { it.id != p.id } + p)

    /** Combine two copies (this phone / Drive): newest admin settings and newest version of each profile win. */
    fun merge(other: VaultMeta): VaultMeta {
        val map = LinkedHashMap<String, VaultProfile>()
        (profiles + other.profiles).forEach { p -> val cur = map[p.id]; if (cur == null || p.updated > cur.updated) map[p.id] = p }
        val base = if (other.rev > rev) other else this
        return base.copy(profiles = map.values.toList())
    }

    /** Same vault (same pairing code)? */
    fun sameVault(other: VaultMeta) = familySalt == other.familySalt

    data class Transfer(val meta: VaultMeta, val newAdminVk: ByteArray, val recoveryCode: String)

    /**
     * The current admin hands the admin role to another profile. Nobody's passwords change; the old admin
     * becomes a normal profile (recoverable by the new admin) and the new admin gets a fresh recovery code.
     */
    fun transferAdmin(oldAdminVk: ByteArray, target: VaultProfile): Transfer {
        val old = live.first { it.id == adminId }
        require(target.id != old.id && !target.deleted)
        val newVk = adminRecover(oldAdminVk, target)
        val priv = VaultCrypto.open(oldAdminVk, adminPrivate)
        val recovery = VaultCrypto.newCode()
        val rSalt = VaultCrypto.random(16)
        val now = System.currentTimeMillis()
        val oldNow = old.copy(admin = false, escrow = VaultCrypto.rsaWrap(adminPublic, oldAdminVk), updated = now)
        val newNow = target.copy(admin = true, escrow = null, updated = now)
        val m = copy(adminId = target.id, adminPrivate = VaultCrypto.seal(newVk, priv),
            recoverySalt = VaultCrypto.b64(rSalt),
            recoveryWrapped = VaultCrypto.seal(VaultCrypto.derive(VaultCrypto.normalizeCode(recovery), rSalt), newVk),
            rev = maxOf(rev + 1, now)).withProfile(oldNow).withProfile(newNow)
        return Transfer(m, newVk, recovery)
    }

    fun checkFamilyCode(code: String): Boolean = try {
        String(VaultCrypto.open(VaultCrypto.derive(VaultCrypto.normalizeCode(code), VaultCrypto.unb64(familySalt), 60_000), familyCheck)) == CHECK
    } catch (_: Exception) { false }

    companion object {
        private const val CHECK = "corpv3-vault-ok"

        fun from(text: String): VaultMeta {
            val o = JSONObject(text)
            val arr = o.getJSONArray("profiles")
            return VaultMeta(o.getString("adminId"), o.getString("adminPublic"), o.getString("adminPrivate"),
                o.getString("recoverySalt"), o.getString("recoveryWrapped"), o.getString("familySalt"),
                o.getString("familyCheck"), (0 until arr.length()).map { VaultProfile.from(arr.getJSONObject(it)) },
                o.optLong("rev", 0))
        }

        data class Created(val meta: VaultMeta, val admin: VaultProfile, val vk: ByteArray, val familyCode: String, val recoveryCode: String)

        /** First-time setup by the admin. */
        fun create(adminName: String, pin: String): Created {
            val family = VaultCrypto.newCode()
            val recovery = VaultCrypto.newCode()
            val vk = VaultCrypto.random(32)
            val rsa = VaultCrypto.rsaPair()
            val salt = VaultCrypto.random(16)
            val admin = VaultProfile(VaultCrypto.newId(), adminName.trim(), true, VaultCrypto.b64(salt), VaultCrypto.ITERATIONS,
                VaultCrypto.seal(VaultCrypto.pinKey(pin, family, salt), vk), null, System.currentTimeMillis())
            val rSalt = VaultCrypto.random(16)
            val fSalt = VaultCrypto.random(16)
            val meta = VaultMeta(
                admin.id, rsa.publicB64, VaultCrypto.seal(vk, rsa.privatePkcs8),
                VaultCrypto.b64(rSalt), VaultCrypto.seal(VaultCrypto.derive(VaultCrypto.normalizeCode(recovery), rSalt), vk),
                VaultCrypto.b64(fSalt), VaultCrypto.seal(VaultCrypto.derive(VaultCrypto.normalizeCode(family), fSalt, 60_000), CHECK.toByteArray()),
                listOf(admin),
            )
            return Created(meta, admin, vk, family, recovery)
        }
    }

    /** New (non-admin) profile: its key is also wrapped for the admin. */
    fun newProfile(name: String, pin: String, familyCode: String): Pair<VaultProfile, ByteArray> {
        val vk = VaultCrypto.random(32)
        val salt = VaultCrypto.random(16)
        val p = VaultProfile(VaultCrypto.newId(), name.trim(), false, VaultCrypto.b64(salt), VaultCrypto.ITERATIONS,
            VaultCrypto.seal(VaultCrypto.pinKey(pin, familyCode, salt), vk), VaultCrypto.rsaWrap(adminPublic, vk),
            System.currentTimeMillis())
        return p to vk
    }

    /** Passcode check. Returns the profile key, or null if the passcode is wrong. */
    fun unlock(p: VaultProfile, pin: String, familyCode: String): ByteArray? = try {
        VaultCrypto.open(VaultCrypto.pinKey(pin, familyCode, VaultCrypto.unb64(p.salt), p.iterations), p.wrapped)
    } catch (_: Exception) { null }

    /** Give a profile a new passcode (its passwords stay exactly as they are). */
    fun setPin(p: VaultProfile, vk: ByteArray, newPin: String, familyCode: String): VaultProfile {
        val salt = VaultCrypto.random(16)
        return p.copy(salt = VaultCrypto.b64(salt), iterations = VaultCrypto.ITERATIONS,
            wrapped = VaultCrypto.seal(VaultCrypto.pinKey(newPin, familyCode, salt), vk), updated = System.currentTimeMillis())
    }

    /** Admin only: open another profile's key with the admin key. */
    fun adminRecover(adminVk: ByteArray, p: VaultProfile): ByteArray {
        val priv = VaultCrypto.open(adminVk, adminPrivate)
        return VaultCrypto.rsaUnwrap(priv, p.escrow ?: error("This profile has no admin copy"))
    }

    /** Admin forgot their passcode: the recovery code opens the admin key. */
    fun recoverAdmin(recoveryCode: String): ByteArray? = try {
        VaultCrypto.open(VaultCrypto.derive(VaultCrypto.normalizeCode(recoveryCode), VaultCrypto.unb64(recoverySalt)), recoveryWrapped)
    } catch (_: Exception) { null }
}

/** One saved login. [label] is the app/site group, e.g. Gmail, Facebook, Bank. */
data class VaultEntry(
    val id: String,
    val label: String,
    val title: String,
    val username: String,
    val password: String,
    val website: String = "",
    val note: String = "",
    val updated: Long = System.currentTimeMillis(),
    val deleted: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("label", label).put("title", title)
        .put("username", username).put("password", password).put("website", website).put("note", note)
        .put("updated", updated).put("deleted", deleted)

    companion object {
        fun from(o: JSONObject) = VaultEntry(o.getString("id"), o.optString("label", "Other"), o.optString("title"),
            o.optString("username"), o.optString("password"), o.optString("website"), o.optString("note"),
            o.optLong("updated"), o.optBoolean("deleted"))

        val LABELS = listOf(
            "Gmail" to "📧", "Google" to "🔎", "Facebook" to "📘", "Instagram" to "📸", "WhatsApp" to "💬",
            "Microsoft" to "🪟", "Apple" to "🍎", "Amazon" to "📦", "Netflix" to "🎬", "Bank" to "🏦",
            "Work" to "💼", "Shopping" to "🛒", "Utilities" to "💡", "Government" to "🏛️", "Wi-Fi" to "📶", "Other" to "🔑",
        )

        fun icon(label: String) = LABELS.firstOrNull { it.first.equals(label, true) }?.second ?: "🔑"
    }
}

/** A profile's encrypted password list (Drive › … › Vault › <profileId>.json). */
object VaultBlob {
    fun seal(profileId: String, vk: ByteArray, entries: List<VaultEntry>): String {
        val arr = JSONArray().apply { entries.forEach { put(it.toJson()) } }
        return JSONObject().put("profile", profileId).put("data", VaultCrypto.seal(vk, arr.toString().toByteArray()))
            .put("updated", System.currentTimeMillis()).toString()
    }

    fun open(vk: ByteArray, text: String): List<VaultEntry> {
        val arr = JSONArray(String(VaultCrypto.open(vk, JSONObject(text).getString("data"))))
        return (0 until arr.length()).map { VaultEntry.from(arr.getJSONObject(it)) }
    }

    /** Newest version of each entry wins; deletions are kept as markers so they sync too. */
    fun merge(a: List<VaultEntry>, b: List<VaultEntry>): List<VaultEntry> {
        val map = LinkedHashMap<String, VaultEntry>()
        (a + b).forEach { e -> val cur = map[e.id]; if (cur == null || e.updated > cur.updated) map[e.id] = e }
        return map.values.toList()
    }

    /** Strong random password for the 🎲 button. */
    fun generate(length: Int = 16): String {
        val lower = "abcdefghijkmnpqrstuvwxyz"; val upper = "ABCDEFGHJKLMNPQRSTUVWXYZ"; val digits = "23456789"; val sym = "!@#\$%&*?-_"
        val all = lower + upper + digits + sym
        val r = SecureRandom()
        val chars = mutableListOf(lower[r.nextInt(lower.length)], upper[r.nextInt(upper.length)],
            digits[r.nextInt(digits.length)], sym[r.nextInt(sym.length)])
        while (chars.size < length) chars += all[r.nextInt(all.length)]
        chars.shuffle(r)
        return chars.joinToString("")
    }
}
