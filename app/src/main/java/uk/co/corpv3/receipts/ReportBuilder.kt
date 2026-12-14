package uk.co.corpv3.receipts

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

class ReportBuilder(context: Context) {
    private val ctx = context.applicationContext
    private val store = Store(ctx)

    data class Item(val date: LocalDate, val shop: String, val amount: BigDecimal, val name: String, val file: File)

    data class Report(
        val file: File,
        val stream: Stream,
        val period: Period,
        val count: Int,
        val total: BigDecimal,
        val offline: Boolean,
    )

    /** A calendar month, or a UK tax year (6 April - 5 April) for Self Assessment. */
    data class Period(val label: String, val months: List<YearMonth>, val start: LocalDate, val end: LocalDate, val tag: String)

    companion object {
        fun monthLabel(ym: YearMonth) = ym.month.getDisplayName(TextStyle.FULL, Locale.UK) + " " + ym.year

        fun month(ym: YearMonth) = Period(monthLabel(ym), listOf(ym), ym.atDay(1), ym.atEndOfMonth(),
            "${ym}_${ym.month.getDisplayName(TextStyle.FULL, Locale.UK)}")

        fun taxYear(startYear: Int): Period {
            val short = "$startYear-${(startYear + 1) % 100}".let { if ((startYear + 1) % 100 < 10) "$startYear-0${(startYear + 1) % 100}" else it }
            return Period(
                "Tax year $short (6 Apr $startYear – 5 Apr ${startYear + 1})",
                (0..12).map { YearMonth.of(startYear, 4).plusMonths(it.toLong()) },
                LocalDate.of(startYear, 4, 6), LocalDate.of(startYear + 1, 4, 5), "TaxYear_$short",
            )
        }

        fun currentTaxYearStart(today: LocalDate = LocalDate.now()) =
            if (today.isBefore(LocalDate.of(today.year, 4, 6))) today.year - 1 else today.year

        fun reportName(stream: Stream, p: Period) = when (stream) {
            Stream.HOME -> "Home_${p.tag}_Report.pdf"
            Stream.SELF -> "SelfAssessment_${p.tag}_Report.pdf"
            else -> "CorpV3_${p.tag}_${stream.folder}_Report.pdf"
        }
    }

    /** Collects the period's receipts (from Drive when connected, so both phones are included), merges them, adds the summary page. */
    fun build(stream: Stream, period: Period, progress: (String) -> Unit): Report {
        val items = LinkedHashMap<String, File>()   // "yyyy-MM/file name" -> local file
        var offline = false

        val local = period.months.flatMap { ym -> store.localMonth(stream, ym).map { "$ym/${it.name}" to it } }.toMap()

        if (store.driveConfigured) {
            try {
                progress("Checking Google Drive…")
                val client = DriveClient(store.driveUrl, store.driveKey)
                for (ym in period.months) {
                    val remote = client.list(listOf(stream.folder, ym.toString()))
                        .filter { it.name.endsWith(".pdf", true) }
                    val cacheDir = File(ctx.cacheDir, "drive/${stream.folder}/$ym")
                    remote.forEachIndexed { i, r ->
                        val key = "$ym/${r.name}"
                        val mine = local[key]
                        if (mine != null && store.isUploaded(mine)) {
                            items[key] = mine
                        } else {
                            val cached = File(cacheDir, r.name)
                            if (!cached.exists() || cached.length() == 0L) {
                                progress("Downloading ${monthLabel(ym)}: ${i + 1} of ${remote.size}…")
                                client.download(r.id, cached)
                            }
                            items[key] = cached
                        }
                    }
                }
            } catch (e: IOException) {
                offline = true
                items.clear()
            }
        }
        // Receipts on this phone that haven't reached Drive yet (or no Drive / offline)
        local.forEach { (key, f) -> if (key !in items) items[key] = f }

        val list = items.mapNotNull { (key, f) ->
            val name = key.substringAfter('/')
            ReceiptName.parse(name)?.let { Item(it.date, it.shop, it.amount, name, f) }
        }.filter { !it.date.isBefore(period.start) && !it.date.isAfter(period.end) }
            .sortedWith(compareBy({ it.date }, { it.name }))

        if (list.isEmpty()) {
            throw IOException("No ${stream.title} receipts found for ${period.label}.")
        }

        progress("Building the PDF…")
        val total = list.fold(BigDecimal.ZERO) { a, it -> a + it.amount }
        val outDir = File(ctx.cacheDir, "reports").apply { mkdirs() }
        val summary = File(outDir, "summary.pdf")
        writeSummary(summary, stream, period, list, total)

        val out = File(outDir, reportName(stream, period))
        PDFBoxResourceLoader.init(ctx)
        val merger = PDFMergerUtility()
        list.forEach { merger.addSource(it.file) }
        merger.addSource(summary)
        merger.destinationFileName = out.absolutePath
        merger.mergeDocuments(MemoryUsageSetting.setupTempFileOnly())
        summary.delete()

        return Report(out, stream, period, list.size, total, offline)
    }

    private fun writeSummary(dest: File, stream: Stream, period: Period, items: List<Item>, total: BigDecimal) {
        val doc = PdfDocument()
        val w = 595; val h = 842; val margin = 48f
        val title = Paint().apply { color = Color.rgb(20, 30, 60); textSize = 20f; typeface = Typeface.DEFAULT_BOLD; isAntiAlias = true }
        val sub = Paint().apply { color = Color.DKGRAY; textSize = 11f; isAntiAlias = true }
        val head = Paint().apply { color = Color.WHITE; textSize = 11f; typeface = Typeface.DEFAULT_BOLD; isAntiAlias = true }
        val cell = Paint().apply { color = Color.BLACK; textSize = 11f; isAntiAlias = true }
        val bold = Paint(cell).apply { typeface = Typeface.DEFAULT_BOLD; textSize = 13f }
        val band = Paint().apply { color = when (stream) {
            Stream.SCAN -> Color.rgb(30, 79, 216)
            Stream.CLAIM -> Color.rgb(230, 120, 0)
            Stream.HOME -> Color.rgb(123, 63, 196)
            Stream.SELF -> Color.rgb(0, 137, 123)
        } }
        val zebra = Paint().apply { color = Color.rgb(242, 244, 248) }
        val line = Paint().apply { color = Color.GRAY; strokeWidth = 1f }
        val dmy = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.UK)
        val colNo = margin + 6; val colDate = margin + 34; val colShop = margin + 140; val colAmt = w - margin - 6
        val rowH = 20f

        var pageNo = 0
        var page: PdfDocument.Page? = null
        var y = 0f

        fun newPage() {
            page?.let { doc.finishPage(it) }
            pageNo++
            page = doc.startPage(PdfDocument.PageInfo.Builder(w, h, pageNo).create())
            val c = page!!.canvas
            y = margin
            if (pageNo == 1) {
                val heading = when (stream) {
                    Stream.HOME -> "Home expenses summary"
                    Stream.SELF -> "Self Assessment documents summary"
                    else -> "CorpV3 Ltd – ${stream.title} summary (${stream.subtitle.lowercase()})"
                }
                c.drawText(heading, margin, y + 14, title)
                y += 34
                c.drawText("${period.label}    Items: ${items.size}    " +
                    "Generated: ${LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm", Locale.UK))}",
                    margin, y, sub)
                y += 18
            }
            c.drawRect(margin, y, w - margin, y + rowH, band)
            c.drawText("#", colNo, y + 14, head)
            c.drawText("Date", colDate, y + 14, head)
            c.drawText(if (stream == Stream.SELF) "Document / from" else "Shop / supplier", colShop, y + 14, head)
            head.textAlign = Paint.Align.RIGHT
            c.drawText("Amount", colAmt, y + 14, head)
            head.textAlign = Paint.Align.LEFT
            y += rowH
        }

        newPage()
        items.forEachIndexed { i, it ->
            if (y + rowH > h - margin - 60) newPage()
            val c = page!!.canvas
            if (i % 2 == 1) c.drawRect(margin, y, w - margin, y + rowH, zebra)
            c.drawText("${i + 1}", colNo, y + 14, cell)
            c.drawText(it.date.format(dmy), colDate, y + 14, cell)
            c.drawText(ellipsize(it.shop, cell, colAmt - colShop - 80), colShop, y + 14, cell)
            cell.textAlign = Paint.Align.RIGHT
            c.drawText("£" + ReceiptName.amountText(it.amount), colAmt, y + 14, cell)
            cell.textAlign = Paint.Align.LEFT
            y += rowH
        }
        if (y + 50 > h - margin) newPage()
        val c = page!!.canvas
        c.drawLine(margin, y + 4, w - margin, y + 4, line)
        c.drawText("TOTAL (${items.size} receipts)", colShop, y + 24, bold)
        bold.textAlign = Paint.Align.RIGHT
        c.drawText("£" + ReceiptName.amountText(total), colAmt, y + 24, bold)
        bold.textAlign = Paint.Align.LEFT
        doc.finishPage(page)
        dest.outputStream().use { doc.writeTo(it) }
        doc.close()
    }

    private fun ellipsize(s: String, p: Paint, max: Float): String {
        if (p.measureText(s) <= max) return s
        var t = s
        while (t.isNotEmpty() && p.measureText("$t…") > max) t = t.dropLast(1)
        return "$t…"
    }
}
