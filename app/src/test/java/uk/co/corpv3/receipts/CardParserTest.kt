package uk.co.corpv3.receipts

import org.junit.Assert.assertEquals
import org.junit.Test

class CardParserTest {
    private fun line(t: String, top: Int, h: Int = 20, left: Int = 10) = OcrLine(t, 0, left, top, top + h)

    @Test fun typicalUkCard() {
        val g = CardParser.parse(listOf(
            line("NIMBUS TECH LTD", 0, 18),
            line("Priya Raman", 40, 34),
            line("Head of Cloud", 80),
            line("M: 07700 900123", 120),
            line("T: 020 7946 0958", 145),
            line("priya.raman@nimbus.co.uk", 170),
            line("www.nimbus.co.uk", 195),
            line("12 Finsbury Square, London EC2A 1AS", 220),
        ))
        assertEquals("Priya Raman", g.name)
        assertEquals("Head of Cloud", g.title)
        assertEquals("NIMBUS TECH LTD", g.company)
        assertEquals("07700 900123", g.mobile)
        assertEquals("020 7946 0958", g.phone)
        assertEquals("priya.raman@nimbus.co.uk", g.email)
        assertEquals("www.nimbus.co.uk", g.website)
        assertEquals("12 Finsbury Square, London EC2A 1AS", g.address)
    }

    @Test fun capsNameNoCompanyWordUsesWebsite() {
        val g = CardParser.parse(listOf(
            line("ARUN KUMAR", 0, 30),
            line("Chartered Accountant", 40),
            line("+44 7911 123456 | arun@kumarco.com", 70),
            line("kumarco.com", 95),
        ))
        assertEquals("Arun Kumar", g.name)
        assertEquals("Chartered Accountant", g.title)
        assertEquals("+44 7911 123456", g.mobile)
        assertEquals("arun@kumarco.com", g.email)
        assertEquals("kumarco.com", g.website)
        assertEquals("Kumarco", g.company)
    }

    @Test fun cardJsonRoundTrip() {
        val c = Card(43, "Client", "Priya Raman", "Head of Cloud", "Nimbus", "07700 900123", email = "p@n.co.uk")
        assertEquals(c, Card.fromJson(c.toJson()))
        assertEquals("CARD-0043", c.code)
        assertEquals('P', c.letter)
        assertEquals("PR", c.initials)
        assertEquals("Trades and Co", Card.cleanLabel("Trades & Co!").replace("&", "and"))
    }
}
