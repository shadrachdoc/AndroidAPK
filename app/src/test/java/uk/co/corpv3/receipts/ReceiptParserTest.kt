package uk.co.corpv3.receipts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

class ReceiptParserTest {
    private val today = LocalDate.of(2026, 12, 14)
    private fun lines(vararg rows: String) = rows.mapIndexed { i, t -> OcrLine(t, 0, 10, i * 30, i * 30 + 20) }

    @Test fun tescoStyle() {
        val g = ReceiptParser.parse(lines(
            "TESCO EXPRESS", "Romford", "Tel 0345 677 9000", "MILK 1.25", "BREAD 1.40",
            "SUBTOTAL 2.65", "TOTAL £10.65", "VISA CONTACTLESS £10.65", "CHANGE 0.00",
            "15/01/26 12:31", "VAT NO 220430231"), today)
        assertEquals(LocalDate.of(2026, 1, 15), g.date)
        assertEquals("Tesco Express", g.shop)
        assertEquals(BigDecimal("10.65"), g.amount)
    }

    @Test fun twoColumnTotal() {
        val l = listOf(
            OcrLine("Costa Coffee", 0, 10, 0, 20),
            OcrLine("Date: 3 Feb 2026", 0, 10, 30, 50),
            OcrLine("Total", 0, 10, 100, 120),
            OcrLine("£7.80", 0, 300, 102, 122),
            OcrLine("Cash tendered £20.00", 0, 10, 130, 150),
        )
        val g = ReceiptParser.parse(l, today)
        assertEquals(LocalDate.of(2026, 2, 3), g.date)
        assertEquals(BigDecimal("7.80"), g.amount)
        assertEquals("Costa Coffee", g.shop)
    }

    @Test fun noDate() {
        val g = ReceiptParser.parse(lines("Joe's Cafe", "Tea 2.50", "Total 2.50"), today)
        assertNull(g.date)
        assertEquals(BigDecimal("2.50"), g.amount)
    }

    @Test fun otherDateFormats() {
        assertEquals(LocalDate.of(2026, 3, 9), ReceiptParser.datesIn("2026-03-09 10:00").first())
        assertEquals(LocalDate.of(2026, 3, 9), ReceiptParser.datesIn("09-Mar-2026").first())
        assertEquals(LocalDate.of(2026, 3, 9), ReceiptParser.datesIn("Mar 9, 2026").first())
        assertEquals(LocalDate.of(2026, 11, 28), ReceiptParser.datesIn("28.11.2026").first())
    }

    @Test fun fileNames() {
        val b = ReceiptName.base(LocalDate.of(2026, 1, 15), "Tesco Express", BigDecimal("10.6"))
        assertEquals("2026-01-15_Tesco-Express_10.60", b)
        val p = ReceiptName.parse("${b}_2.pdf")!!
        assertEquals(BigDecimal("10.60"), p.amount)
        assertEquals("Tesco Express", p.shop)
        assertEquals("M-and-S", ReceiptName.cleanShop("M&S"))
    }

    @Test fun streamsAndReportNames() {
        assertEquals(Stream.HOME, Stream.fromFolder("Home"))
        assertEquals(Stream.SELF, Stream.fromFolder("SelfAssessment"))
        val jan = ReportBuilder.month(java.time.YearMonth.of(2026, 1))
        assertEquals("Home_2026-01_January_Report.pdf", ReportBuilder.reportName(Stream.HOME, jan))
        assertEquals("CorpV3_2026-01_January_Scan_Report.pdf", ReportBuilder.reportName(Stream.SCAN, jan))
        assertEquals("CorpV3_2026-01_January_Claim_Report.pdf", ReportBuilder.reportName(Stream.CLAIM, jan))
    }

    @Test fun taxYears() {
        val ty = ReportBuilder.taxYear(2025)
        assertEquals("SelfAssessment_TaxYear_2025-26_Report.pdf", ReportBuilder.reportName(Stream.SELF, ty))
        assertEquals(LocalDate.of(2025, 4, 6), ty.start)
        assertEquals(LocalDate.of(2026, 4, 5), ty.end)
        assertEquals(13, ty.months.size)   // April 2025 .. April 2026 folders
        assertEquals("TaxYear_2008-09", ReportBuilder.taxYear(2008).tag)
        assertEquals(2025, ReportBuilder.currentTaxYearStart(LocalDate.of(2026, 4, 5)))
        assertEquals(2026, ReportBuilder.currentTaxYearStart(LocalDate.of(2026, 4, 6)))
        assertEquals(2026, ReportBuilder.currentTaxYearStart(LocalDate.of(2026, 12, 14)))
    }
}
