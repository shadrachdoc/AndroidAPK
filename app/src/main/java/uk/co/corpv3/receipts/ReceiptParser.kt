package uk.co.corpv3.receipts

import java.math.BigDecimal
import java.time.LocalDate

/** One line of text read from the receipt, with its position on the page. */
data class OcrLine(val text: String, val page: Int, val left: Int, val top: Int, val bottom: Int) {
    val centerY get() = (top + bottom) / 2
}

data class Guess(val date: LocalDate?, val shop: String?, val amount: BigDecimal?)

/** Reads date, shop name and total from UK-style receipts. Anything unsure is left null for the user to fill. */
object ReceiptParser {

    fun parse(lines: List<OcrLine>, today: LocalDate = LocalDate.now()): Guess {
        val sorted = lines.sortedWith(compareBy({ it.page }, { it.top }, { it.left }))
        return Guess(findDate(sorted, today), findShop(sorted), findTotal(sorted))
    }

    // ---------------- Date ----------------

    private val MONTHS = mapOf(
        "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4, "may" to 5, "jun" to 6,
        "jul" to 7, "aug" to 8, "sep" to 9, "oct" to 10, "nov" to 11, "dec" to 12,
    )
    private val ISO = Regex("""(?<!\d)(20\d{2})[/.\-](\d{1,2})[/.\-](\d{1,2})(?!\d)""")
    private val NUMERIC = Regex("""(?<!\d)(\d{1,2})\s?[/.\-]\s?(\d{1,2})\s?[/.\-]\s?(\d{4}|\d{2})(?!\d)""")
    private val DAY_MONTH = Regex("""(?<!\d)(\d{1,2})(?:st|nd|rd|th)?[\s\-/.]*([A-Za-z]{3,9})[\s\-/.,']*(\d{4}|\d{2})(?!\d)""")
    private val MONTH_DAY = Regex("""\b([A-Za-z]{3,9})[\s\-.]*(\d{1,2})(?:st|nd|rd|th)?,?[\s\-]*(\d{4})(?!\d)""")

    private fun mk(y: Int, m: Int, d: Int): LocalDate? {
        val yy = if (y < 100) 2000 + y else y
        return runCatching { LocalDate.of(yy, m, d) }.getOrNull()
    }

    private fun month(word: String): Int? {
        val w = word.lowercase()
        if (w.length < 3) return null
        val m = MONTHS[w.take(3)] ?: return null
        // accept "jan", "january", "sept" - reject random words that only start like a month
        val full = listOf("january", "february", "march", "april", "may", "june", "july",
            "august", "september", "october", "november", "december")[m - 1]
        return if (full.startsWith(w) || w == "sept") m else null
    }

    fun datesIn(line: String): List<LocalDate> {
        val out = mutableListOf<LocalDate>()
        ISO.findAll(line).forEach { r ->
            val (y, m, d) = r.destructured
            mk(y.toInt(), m.toInt(), d.toInt())?.let { out += it }
        }
        NUMERIC.findAll(line).forEach { r ->
            val (a, b, y) = r.destructured
            // UK first (day/month); fall back to US (month/day) only if UK is impossible
            (mk(y.toInt(), b.toInt(), a.toInt()) ?: mk(y.toInt(), a.toInt(), b.toInt()))?.let { out += it }
        }
        DAY_MONTH.findAll(line).forEach { r ->
            val (d, mon, y) = r.destructured
            month(mon)?.let { m -> mk(y.toInt(), m, d.toInt())?.let { out += it } }
        }
        MONTH_DAY.findAll(line).forEach { r ->
            val (mon, d, y) = r.destructured
            month(mon)?.let { m -> mk(y.toInt(), m, d.toInt())?.let { out += it } }
        }
        return out
    }

    private fun findDate(lines: List<OcrLine>, today: LocalDate): LocalDate? {
        fun ok(d: LocalDate) = !d.isAfter(today.plusDays(1)) && d.isAfter(today.minusYears(3))
        // Prefer a line that says "date"; skip "expiry"/"valid until"/"return by" lines.
        val skip = Regex("(?i)exp|valid|until|return|best before|use by")
        val labelled = lines.filter { it.text.contains("date", true) && !skip.containsMatchIn(it.text) }
        for (l in labelled + lines) {
            if (skip.containsMatchIn(l.text)) continue
            datesIn(l.text).firstOrNull(::ok)?.let { return it }
        }
        return null
    }

    // ---------------- Total ----------------

    private val MONEY = Regex("""(?<![\d.,])(?:£|GBP)?\s?(\d{1,5})[.,](\d{2})(?![\d%])""")

    fun amountsIn(text: String): List<BigDecimal> {
        return MONEY.findAll(text).mapNotNull { m ->
            "${m.groupValues[1]}.${m.groupValues[2]}".toBigDecimalOrNull()
        }.filter { it > BigDecimal.ZERO && it < BigDecimal("100000") }.toList()
    }

    private val EXCLUDE = Regex(
        "(?i)sub\\s*-?\\s*total|saving|discount|\\bvat\\b|\\btax\\b|items?\\b|change|tendered|cash\\s*back|cashback|points|\\btip\\b|gratuity|net\\b|before|excl"
    )
    private val STRONG = listOf(
        "total to pay", "amount due", "balance due", "total due", "grand total", "amount to pay",
        "to pay", "total paid", "amount paid", "total", "balance",
    )
    private val WEAK = listOf(
        "contactless", "visa", "mastercard", "debit", "credit", "amex", "card", "payment", "paid",
        "sale", "amount",
    )

    /** Money values on the same printed row as [line] (receipts are often read as two columns). */
    private fun rowAmounts(line: OcrLine, lines: List<OcrLine>): List<BigDecimal> {
        val own = amountsIn(line.text)
        if (own.isNotEmpty()) return own
        val h = (line.bottom - line.top).coerceAtLeast(10)
        val mates = lines.filter {
            it !== line && it.page == line.page && it.left > line.left &&
                kotlin.math.abs(it.centerY - line.centerY) <= h * 0.7
        }.sortedBy { it.left }
        return mates.flatMap { amountsIn(it.text) }
    }

    private fun findTotal(lines: List<OcrLine>): BigDecimal? {
        for (group in listOf(STRONG, WEAK)) {
            for (kw in group) {
                val hits = lines.filter {
                    val t = it.text.lowercase()
                    t.contains(kw) && !EXCLUDE.containsMatchIn(t)
                }
                val values = hits.flatMap { rowAmounts(it, lines) }
                if (values.isNotEmpty()) return values.max()
            }
        }
        // Fallback: biggest amount on the receipt, ignoring cash/change/VAT rows
        return lines.filter { !EXCLUDE.containsMatchIn(it.text) }
            .flatMap { amountsIn(it.text) }.maxOrNull()
    }

    // ---------------- Shop ----------------

    private val SHOP_SKIP = Regex(
        "(?i)receipt|invoice|\\btel\\b|phone|vat|www|http|\\.co|\\.com|@|date|time|welcome|order|table|till|customer|copy|thank|reg\\b|no\\.|street|road|\\bst\\b|\\brd\\b|lane|[A-Z]{1,2}\\d{1,2}[A-Z]?\\s?\\d[A-Z]{2}"
    )

    private fun findShop(lines: List<OcrLine>): String? {
        val firstPage = lines.filter { it.page == 0 }.take(8)
        for (l in firstPage) {
            val t = l.text.trim()
            val letters = t.count { it.isLetter() }
            val digits = t.count { it.isDigit() }
            if (letters < 3 || digits > letters || SHOP_SKIP.containsMatchIn(t)) continue
            if (amountsIn(t).isNotEmpty() || datesIn(t).isNotEmpty()) continue
            return titleCase(t).take(30).trim()
        }
        return null
    }

    private fun titleCase(s: String) = s.lowercase().split(Regex("\\s+")).joinToString(" ") { w ->
        w.replaceFirstChar { it.uppercase() }
    }
}
