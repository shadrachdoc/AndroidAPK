package uk.co.corpv3.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

class DuplicatesTest {
    private val d = LocalDate.of(2026, 12, 30)
    private fun r(rel: String, shop: String, amt: String, date: LocalDate = d, st: Stream = Stream.SCAN) =
        Receipt(null, rel, st, date, shop, BigDecimal(amt), true)

    @Test fun receipts() {
        val all = listOf(r("a", "Costco", "6.98"), r("b", "petrol", "10.19"), r("c", "Tesco", "6.98", d.minusDays(1)),
            r("d", "Costco Wholesale", "6.98", st = Stream.CLAIM))
        val hits = Duplicates.receipts(all, d, BigDecimal("6.980"), "Costco")
        assertEquals(setOf("a", "d"), hits.map { it.rel }.toSet())              // same date + amount, any type
        assertTrue(Duplicates.receipts(all, d, BigDecimal("6.99"), "Costco").isEmpty())
        assertTrue(Duplicates.receipts(all, d, BigDecimal("6.98"), "Costco", excludeRel = "a").none { it.rel == "a" })  // editing itself
        assertTrue(Duplicates.receipts(all, d, null, "x").isEmpty())
    }

    @Test fun cards() {
        fun e(c: Card) = CardEntry(c, null, null, null, true)
        val all = listOf(e(Card(1, "Client", "Priya Raman", company = "Nimbus", mobile = "07700 900123", email = "priya@nimbus.co.uk")),
            e(Card(2, "Supplier", "Arun Kumar", company = "Kumar & Co")))
        assertEquals(1, Duplicates.cards(all, Card(9, "Client", "P Raman", mobile = "+44 7700 900123")).single().card.number)
        assertEquals(1, Duplicates.cards(all, Card(9, "Client", "Someone", email = "PRIYA@nimbus.co.uk")).single().card.number)
        assertEquals(2, Duplicates.cards(all, Card(9, "Client", "arun kumar", company = "Kumar and Co".replace(" and ", " & "))).single().card.number)
        assertTrue(Duplicates.cards(all, Card(9, "Client", "New Person", mobile = "07911 123456")).isEmpty())
        assertTrue(Duplicates.cards(all, all[0].card, excludeJsonRel = all[0].jsonRel).isEmpty())
        assertEquals("7700900123", Duplicates.phoneKey("0044 7700 900123"))
    }

    @Test fun passwords() {
        val all = listOf(VaultEntry("1", "Gmail", "Gmail", "Shadrach@gmail.com", "x"),
            VaultEntry("2", "Wi-Fi", "Home Wi-Fi", "", "y"), VaultEntry("3", "Gmail", "Old", "old@gmail.com", "z", deleted = true))
        assertEquals("1", Duplicates.passwords(all, "gmail", "", " shadrach@GMAIL.com ").single().id)
        assertTrue(Duplicates.passwords(all, "Facebook", "", "shadrach@gmail.com").isEmpty())
        assertEquals("2", Duplicates.passwords(all, "Wi-Fi", "home wifi", "").single().id)
        assertTrue(Duplicates.passwords(all, "Gmail", "", "old@gmail.com").isEmpty())      // deleted one doesn't count
        assertTrue(Duplicates.passwords(all, "Gmail", "", "shadrach@gmail.com", excludeId = "1").isEmpty())
    }
}
