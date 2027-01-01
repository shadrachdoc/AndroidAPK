package uk.co.corpv3.receipts

import java.math.BigDecimal
import java.time.LocalDate

/** "Already added?" checks, used before saving a receipt, a business card or a password. */
object Duplicates {

    /** Same receipt = same date and same amount (any type, either phone). Closest shop name first. */
    fun receipts(all: List<Receipt>, date: LocalDate, amount: BigDecimal?, shop: String, excludeRel: String? = null): List<Receipt> {
        if (amount == null || amount.signum() == 0) return emptyList()
        val s = simplify(shop)
        return all.filter { it.rel != excludeRel && it.date == date && it.amount.compareTo(amount) == 0 }
            .sortedByDescending { if (s.isNotEmpty() && simplify(it.shop).let { o -> o.contains(s) || s.contains(o) }) 1 else 0 }
    }

    /** Same person = same email, same phone number, or same name at the same company. */
    fun cards(all: List<CardEntry>, c: Card, excludeJsonRel: String? = null): List<CardEntry> {
        val email = c.email.trim().lowercase()
        val phones = listOf(c.mobile, c.phone).map(::phoneKey).filter { it.length >= 9 }.toSet()
        val name = simplify(c.name); val company = simplify(c.company)
        return all.filter { e ->
            if (e.jsonRel == excludeJsonRel) return@filter false
            val o = e.card
            (email.isNotEmpty() && o.email.trim().lowercase() == email) ||
                listOf(o.mobile, o.phone).map(::phoneKey).any { it.length >= 9 && it in phones } ||
                (name.isNotEmpty() && simplify(o.name) == name && simplify(o.company) == company)
        }
    }

    /** Same login = same app/label and same username (or, with no username, the same name). */
    fun passwords(all: List<VaultEntry>, label: String, title: String, username: String, excludeId: String? = null): List<VaultEntry> {
        val u = username.trim().lowercase(); val t = simplify(title)
        return all.filter { e ->
            !e.deleted && e.id != excludeId && e.label.equals(label.trim(), true) &&
                (if (u.isNotEmpty()) e.username.trim().lowercase() == u else t.isNotEmpty() && simplify(e.title) == t)
        }
    }

    /** UK numbers written as 07700 900123, +44 7700 900123 or 0044… all compare the same. */
    fun phoneKey(p: String): String {
        val d = p.filter { it.isDigit() }
        val national = when {
            d.startsWith("0044") -> d.drop(4)
            d.startsWith("44") && d.length >= 11 -> d.drop(2)
            d.startsWith("0") -> d.drop(1)
            else -> d
        }
        return national.takeLast(10)
    }

    private fun simplify(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
}
