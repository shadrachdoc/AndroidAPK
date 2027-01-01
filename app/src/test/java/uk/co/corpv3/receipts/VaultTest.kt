package uk.co.corpv3.receipts

import org.junit.Assert.*
import org.junit.Test

class VaultTest {
    private val created = VaultMeta.create("Shadrach", "123456")
    private val meta0 = created.meta
    private val fam = created.familyCode

    @Test fun adminUnlocksOnlyWithRightPasscodeAndPairingCode() {
        val admin = meta0.live.single()
        assertTrue(admin.admin)
        assertArrayEquals(created.vk, meta0.unlock(admin, "123456", fam))
        assertNull(meta0.unlock(admin, "123457", fam))
        assertNull(meta0.unlock(admin, "123456", VaultCrypto.newCode()))
        // typing the pairing code in lower case without dashes still works
        assertArrayEquals(created.vk, meta0.unlock(admin, "123456", fam.lowercase().replace("-", "")))
    }

    @Test fun pairingCodeCheck() {
        assertTrue(meta0.checkFamilyCode(fam))
        assertTrue(meta0.checkFamilyCode(" " + fam.lowercase().replace("-", " ")))
        assertFalse(meta0.checkFamilyCode(VaultCrypto.newCode()))
        assertEquals(29, fam.length)
    }

    @Test fun profilesArePrivateButAdminCanResetWithoutLosingPasswords() {
        val (doris, dVk) = meta0.newProfile("Doris", "654321", fam)
        val meta = meta0.withProfile(doris)
        // Doris's passwords
        val blob = VaultBlob.seal(doris.id, dVk, listOf(VaultEntry("e1", "Gmail", "Gmail", "doris@gmail.com", "s3cret!")))
        // Admin key does not open Doris's list directly
        assertThrows(Exception::class.java) { VaultBlob.open(created.vk, blob) }
        // Doris forgot her passcode: admin recovers her key and sets a new passcode
        val recovered = meta.adminRecover(created.vk, doris)
        assertArrayEquals(dVk, recovered)
        val reset = meta.setPin(doris, recovered, "111222", fam)
        val meta2 = meta.withProfile(reset)
        assertNull(meta2.unlock(reset, "654321", fam))
        val newVk = meta2.unlock(reset, "111222", fam)!!
        assertEquals("s3cret!", VaultBlob.open(newVk, blob).single().password)
    }

    @Test fun adminRecoveryCode() {
        assertArrayEquals(created.vk, meta0.recoverAdmin(created.recoveryCode))
        assertNull(meta0.recoverAdmin(VaultCrypto.newCode()))
    }

    @Test fun metaJsonRoundTripAndMerge() {
        val (doris, _) = meta0.newProfile("Doris", "654321", fam)
        val phoneA = VaultMeta.from(meta0.withProfile(doris).toJson())
        val renamed = doris.copy(name = "Doris J", updated = doris.updated + 10)
        val phoneB = meta0.withProfile(renamed)
        val merged = phoneA.merge(phoneB)
        assertEquals(setOf("Shadrach", "Doris J"), merged.live.map { it.name }.toSet())
        val deleted = merged.withProfile(renamed.copy(deleted = true, updated = renamed.updated + 10))
        assertEquals(listOf("Shadrach"), deleted.merge(phoneA).live.map { it.name })
    }

    @Test fun entryMergeNewestWinsAndDeletesSync() {
        val a = listOf(VaultEntry("1", "Bank", "Barclays", "u", "old", updated = 1), VaultEntry("2", "Gmail", "G", "u", "p", updated = 1))
        val b = listOf(VaultEntry("1", "Bank", "Barclays", "u", "new", updated = 2), VaultEntry("2", "Gmail", "G", "u", "p", updated = 3, deleted = true))
        val m = VaultBlob.merge(a, b).associateBy { it.id }
        assertEquals("new", m["1"]!!.password)
        assertTrue(m["2"]!!.deleted)
    }

    @Test fun generatedPasswordsAreStrong() {
        val p = VaultBlob.generate(16)
        assertEquals(16, p.length)
        assertTrue(p.any { it.isLowerCase() } && p.any { it.isUpperCase() } && p.any { it.isDigit() } && p.any { !it.isLetterOrDigit() })
        assertNotEquals(p, VaultBlob.generate(16))
    }

    @Test fun adminCanBeHandedOverWithoutLosingAnything() {
        // Doris set it up (admin); Shadrach added his profile afterwards
        val c = VaultMeta.create("Doris", "246810")
        val (shad, sVk) = c.meta.newProfile("Shadrach", "135790", c.familyCode)
        val before = c.meta.withProfile(shad)
        val dorisBlob = VaultBlob.seal(c.admin.id, c.vk, listOf(VaultEntry("d", "Bank", "HSBC", "doris", "hsbc1")))
        val t = before.transferAdmin(c.vk, shad)
        val after = t.meta
        assertEquals(shad.id, after.adminId)
        assertTrue(after.live.first { it.id == shad.id }.admin)
        assertFalse(after.live.first { it.id == c.admin.id }.admin)
        // both still unlock with their own passcodes
        assertArrayEquals(sVk, after.unlock(after.live.first { it.id == shad.id }, "135790", c.familyCode))
        assertArrayEquals(c.vk, after.unlock(after.live.first { it.id == c.admin.id }, "246810", c.familyCode))
        // new admin can reset Doris and her passwords survive
        val dVk = after.adminRecover(sVk, after.live.first { it.id == c.admin.id })
        assertEquals("hsbc1", VaultBlob.open(dVk, dorisBlob).single().password)
        // old admin key no longer opens the admin key; new recovery code works, old one doesn't
        assertThrows(Exception::class.java) { after.adminRecover(c.vk, after.live.first { it.id == shad.id }) }
        assertArrayEquals(sVk, after.recoverAdmin(t.recoveryCode))
        assertNull(after.recoverAdmin(c.recoveryCode))
        // a phone still holding the old copy syncs: the handover wins, and it survives a JSON round trip
        val merged = VaultMeta.from(before.toJson()).merge(VaultMeta.from(after.toJson()))
        assertEquals(shad.id, merged.adminId)
        assertEquals(shad.id, after.merge(before).adminId)
        assertTrue(merged.live.first { it.id == shad.id }.admin)
    }
}
