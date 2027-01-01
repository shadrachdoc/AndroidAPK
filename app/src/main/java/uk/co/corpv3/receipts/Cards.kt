package uk.co.corpv3.receipts

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A scanned business (visiting) card. */
data class Card(
    val number: Int,
    val label: String,
    val name: String,
    val title: String = "",
    val company: String = "",
    val mobile: String = "",
    val phone: String = "",
    val email: String = "",
    val website: String = "",
    val address: String = "",
    val note: String = "",
    val added: LocalDate = LocalDate.now(),
) {
    val code get() = "CARD-%04d".format(number)
    val sortName get() = name.ifBlank { company }.trim()
    val letter: Char get() = sortName.firstOrNull()?.uppercaseChar()?.takeIf { it in 'A'..'Z' } ?: '#'
    val initials get() = sortName.split(Regex("\\s+")).filter { it.isNotEmpty() }.take(2)
        .joinToString("") { it.first().uppercase() }.ifEmpty { "?" }

    fun toJson(): String = JSONObject()
        .put("number", number).put("label", label).put("name", name).put("title", title)
        .put("company", company).put("mobile", mobile).put("phone", phone).put("email", email)
        .put("website", website).put("address", address).put("note", note).put("added", added.toString())
        .toString(2)

    companion object {
        fun fromJson(text: String): Card? = try {
            val o = JSONObject(text)
            Card(
                o.getInt("number"), o.optString("label", "Other"), o.optString("name"), o.optString("title"),
                o.optString("company"), o.optString("mobile"), o.optString("phone"), o.optString("email"),
                o.optString("website"), o.optString("address"), o.optString("note"),
                runCatching { LocalDate.parse(o.optString("added")) }.getOrDefault(LocalDate.now()),
            )
        } catch (_: Exception) { null }

        fun cleanLabel(s: String) = s.replace(Regex("[^A-Za-z0-9 &-]"), " ").replace(Regex("\\s+"), " ").trim()
            .take(24).ifEmpty { "Other" }

        val DEFAULT_LABELS = listOf("Client", "Supplier", "Recruiter", "Accountant", "Investor", "Trades", "Personal")
    }
}

/** Where a card lives: files on this phone and/or in Drive under "Cards/<label>/CARD-0001.json|.pdf". */
data class CardEntry(
    val card: Card,
    val json: File?,          // local details file
    val pdf: File?,           // local card picture
    val pdfRemoteId: String?, // card picture in Drive
    val uploaded: Boolean,
) {
    val folderRel get() = "Cards/${card.label}"
    val jsonRel get() = "$folderRel/${card.code}.json"
    val pdfRel get() = "$folderRel/${card.code}.pdf"
}

class CardStore(context: Context) {
    private val ctx = context.applicationContext
    private val store = Store(ctx)
    private val cardsRoot = File(store.root, "Cards")
    private val prefs = ctx.getSharedPreferences("corpv3", Context.MODE_PRIVATE)

    fun all(): List<CardEntry> {
        val trash = store.pendingTrash()
        val remote = store.remote().filter { it.path.startsWith("Cards/") && it.path !in trash }
        val remotePdf = remote.filter { it.path.endsWith(".pdf") }.associateBy { it.path }
        val map = LinkedHashMap<String, CardEntry>()   // key: jsonRel
        for (e in remote) {
            if (!e.path.endsWith(".json")) continue
            val c = e.text?.let { Card.fromJson(it) } ?: continue
            val pdfRel = e.path.removeSuffix(".json") + ".pdf"
            map[e.path] = CardEntry(c, null, null, remotePdf[pdfRel]?.id, true)
        }
        cardsRoot.walkTopDown().filter { it.isFile && it.name.endsWith(".json") }.forEach { j ->
            val rel = store.relPath(j)
            if (rel in trash) return@forEach
            val c = Card.fromJson(j.readText()) ?: return@forEach
            val pdf = File(j.parentFile, j.nameWithoutExtension + ".pdf").takeIf { it.exists() }
            val remoteId = map[rel]?.pdfRemoteId
            map[rel] = CardEntry(c, j, pdf, remoteId, store.isUploaded(j) && (pdf == null || store.isUploaded(pdf)))
        }
        return map.values.sortedWith(compareBy({ it.card.letter }, { it.card.sortName.lowercase() }))
    }

    fun nextNumber(): Int = (all().maxOfOrNull { it.card.number } ?: 0) + 1

    fun labels(): List<String> {
        val custom = prefs.getStringSet("card_labels", emptySet()) ?: emptySet()
        val used = all().map { it.card.label }
        return (Card.DEFAULT_LABELS + custom.sorted() + used).distinct()
    }

    fun addLabel(l: String) {
        val s = HashSet(prefs.getStringSet("card_labels", emptySet()) ?: emptySet()); s.add(Card.cleanLabel(l))
        prefs.edit().putStringSet("card_labels", s).apply()
    }

    /**
     * Save a new or edited card. [newPdf] is the scanned picture (new cards). For an edit, [old] is the
     * previous entry - its picture must be on the phone (see [bringHome]) if the label or number changed.
     */
    fun save(card: Card, newPdf: File?, old: CardEntry?): CardEntry {
        val c = card.copy(label = Card.cleanLabel(card.label))
        val dir = File(cardsRoot, c.label).apply { mkdirs() }
        val json = File(dir, "${c.code}.json")
        val pdf = File(dir, "${c.code}.pdf")
        var oldPdf: File? = null
        if (old != null) {
            val moved = old.jsonRel != "Cards/${c.label}/${c.code}.json"
            if (moved) {
                // Remove the old copies here and in Drive; the new ones upload under the new name/folder.
                old.json?.let { store.markUploaded(it, false); it.delete() }
                old.pdf?.let { p ->
                    val tmp = File(ctx.cacheDir, "card_move_${c.code}.pdf"); p.copyTo(tmp, true)
                    store.markUploaded(p, false); p.delete(); oldPdf = tmp
                }
                store.queueTrash(old.jsonRel)
                if (old.pdf != null || old.pdfRemoteId != null) store.queueTrash(old.pdfRel)
            }
        }
        json.writeText(c.toJson())
        store.markUploaded(json, false)
        val src = newPdf ?: oldPdf
        if (src != null) { src.copyTo(pdf, overwrite = true); store.markUploaded(pdf, false) }
        oldPdf?.delete()
        return CardEntry(c, json, pdf.takeIf { it.exists() }, null, false)
    }

    /** Fetch a Drive-only card's picture (and details) onto the phone, so it can be edited. */
    fun bringHome(e: CardEntry, client: DriveClient): CardEntry {
        val dir = File(cardsRoot, e.card.label).apply { mkdirs() }
        val json = e.json ?: File(dir, "${e.card.code}.json").also { it.writeText(e.card.toJson()); store.markUploaded(it, true) }
        val pdf = e.pdf ?: e.pdfRemoteId?.let { id -> store.bringHome(e.pdfRel, id, client) }
        return e.copy(json = json, pdf = pdf)
    }

    fun delete(e: CardEntry) {
        e.json?.let { if (store.isUploaded(it)) store.queueTrash(e.jsonRel); store.markUploaded(it, false); it.delete() }
            ?: store.queueTrash(e.jsonRel)
        e.pdf?.let { if (store.isUploaded(it)) store.queueTrash(e.pdfRel); store.markUploaded(it, false); it.delete() }
            ?: e.pdfRemoteId?.let { store.queueTrash(e.pdfRel) }
    }

    /** The card picture for viewing - phone copy or a download from Drive. */
    fun pdfForViewing(e: CardEntry, client: DriveClient?): File? {
        e.pdf?.let { return it }
        val id = e.pdfRemoteId ?: return null
        val v = store.viewFile(e.pdfRel)
        if (v.exists() && v.length() > 0) return v
        (client ?: return null).download(id, v)
        store.trimViewCache()
        return v
    }

    // ---------------- Export ----------------

    fun exportVcf(cards: List<Card>): File {
        fun esc(s: String) = s.replace("\\", "\\\\").replace(",", "\\,").replace(";", "\\;").replace("\n", "\\n")
        val sb = StringBuilder()
        for (c in cards) {
            val parts = c.name.trim().split(Regex("\\s+"))
            val last = if (parts.size > 1) parts.last() else ""
            val first = if (parts.size > 1) parts.dropLast(1).joinToString(" ") else parts.firstOrNull() ?: ""
            sb.append("BEGIN:VCARD\r\nVERSION:3.0\r\n")
            sb.append("N:${esc(last)};${esc(first)};;;\r\nFN:${esc(c.name.ifBlank { c.company })}\r\n")
            if (c.company.isNotBlank()) sb.append("ORG:${esc(c.company)}\r\n")
            if (c.title.isNotBlank()) sb.append("TITLE:${esc(c.title)}\r\n")
            if (c.mobile.isNotBlank()) sb.append("TEL;TYPE=CELL:${c.mobile}\r\n")
            if (c.phone.isNotBlank()) sb.append("TEL;TYPE=WORK:${c.phone}\r\n")
            if (c.email.isNotBlank()) sb.append("EMAIL;TYPE=WORK:${c.email}\r\n")
            if (c.website.isNotBlank()) sb.append("URL:${c.website}\r\n")
            if (c.address.isNotBlank()) sb.append("ADR;TYPE=WORK:;;${esc(c.address)};;;;\r\n")
            sb.append("CATEGORIES:${esc(c.label)}\r\n")
            sb.append("NOTE:${esc(listOf(c.code, c.note).filter { it.isNotBlank() }.joinToString(" · "))}\r\n")
            sb.append("END:VCARD\r\n")
        }
        val f = File(ctx.cacheDir, "exports/CorpV3_Business_Cards.vcf")
        f.parentFile?.mkdirs(); f.writeText(sb.toString())
        return f
    }

    /** Contents pages (A–Z) followed by every card picture. */
    fun exportIndexPdf(entries: List<CardEntry>, client: DriveClient?, progress: (String) -> Unit): File {
        val outDir = File(ctx.cacheDir, "exports").apply { mkdirs() }
        val contents = File(outDir, "cards_contents.pdf")
        writeContents(contents, entries.map { it.card })
        val pictures = entries.mapIndexedNotNull { i, e ->
            progress("Getting card ${i + 1} of ${entries.size}…")
            try { pdfForViewing(e, client) } catch (_: Exception) { null }
        }
        val out = File(outDir, "CorpV3_Business_Cards_Index.pdf")
        PDFBoxResourceLoader.init(ctx)
        val m = PDFMergerUtility()
        m.addSource(contents)
        pictures.forEach { m.addSource(it) }
        m.destinationFileName = out.absolutePath
        m.mergeDocuments(MemoryUsageSetting.setupTempFileOnly())
        contents.delete()
        return out
    }

    private fun writeContents(dest: File, cards: List<Card>) {
        val doc = PdfDocument()
        val w = 595; val h = 842; val margin = 40f; val rowH = 19f
        val title = Paint().apply { color = Color.rgb(15, 61, 87); textSize = 20f; typeface = Typeface.DEFAULT_BOLD; isAntiAlias = true }
        val sub = Paint().apply { color = Color.DKGRAY; textSize = 10.5f; isAntiAlias = true }
        val head = Paint().apply { color = Color.WHITE; textSize = 10f; typeface = Typeface.DEFAULT_BOLD; isAntiAlias = true }
        val cell = Paint().apply { color = Color.BLACK; textSize = 10f; isAntiAlias = true }
        val letterP = Paint().apply { color = Color.rgb(15, 61, 87); textSize = 13f; typeface = Typeface.DEFAULT_BOLD; isAntiAlias = true }
        val band = Paint().apply { color = Color.rgb(15, 61, 87) }
        val cols = floatArrayOf(margin + 4, margin + 70, margin + 210, margin + 350, margin + 430)
        var page: PdfDocument.Page? = null; var y = 0f; var n = 0
        fun clip(s: String, max: Float): String { var t = s; while (t.isNotEmpty() && cell.measureText(t) > max) t = t.dropLast(1); return if (t == s) s else "$t…" }
        fun newPage() {
            page?.let { doc.finishPage(it) }; n++
            page = doc.startPage(PdfDocument.PageInfo.Builder(w, h, n).create())
            val c = page!!.canvas; y = margin
            if (n == 1) {
                c.drawText("Business cards – index", margin, y + 14, title); y += 30
                c.drawText("${cards.size} cards · made ${LocalDate.now().format(DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.UK))} · cards follow in this order",
                    margin, y, sub); y += 14
            }
            c.drawRect(margin, y, w - margin, y + rowH, band)
            listOf("No.", "Name", "Company", "Label", "Mobile / phone").forEachIndexed { i, t -> c.drawText(t, cols[i], y + 13, head) }
            y += rowH
        }
        newPage()
        var lastLetter = ' '
        for (card in cards) {
            if (card.letter != lastLetter) {
                if (y + rowH * 2 > h - margin) newPage()
                page!!.canvas.drawText(card.letter.toString(), margin + 2, y + 15, letterP); y += rowH
                lastLetter = card.letter
            }
            if (y + rowH > h - margin) newPage()
            val c = page!!.canvas
            c.drawText(card.code.removePrefix("CARD-"), cols[0], y + 13, cell)
            c.drawText(clip(card.name, 132f), cols[1], y + 13, cell)
            c.drawText(clip(card.company, 132f), cols[2], y + 13, cell)
            c.drawText(clip(card.label, 75f), cols[3], y + 13, cell)
            c.drawText(clip(card.mobile.ifBlank { card.phone }, 95f), cols[4], y + 13, cell)
            y += rowH
        }
        doc.finishPage(page)
        dest.outputStream().use { doc.writeTo(it) }
        doc.close()
    }
}

/** Reads name, job title, company, phones, email, website and address from a card's text. */
object CardParser {
    data class Guess(
        val name: String = "", val title: String = "", val company: String = "",
        val mobile: String = "", val phone: String = "", val email: String = "",
        val website: String = "", val address: String = "",
    )

    private val EMAIL = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val WEB = Regex("""(?i)\b(?:https?://)?(?:www\.)?[a-z0-9-]+(?:\.[a-z0-9-]+)*\.(?:co\.uk|org\.uk|com|uk|org|net|io|co|in|biz|info|ai|tech)\b(?:/\S*)?""")
    private val PHONE = Regex("""(?:\+|\b)\(?\d[\d\s().-]{8,}\d""")
    private val POSTCODE = Regex("""(?i)\b[A-Z]{1,2}\d[A-Z\d]?\s*\d[A-Z]{2}\b""")
    private val ADDRESS_WORD = Regex("""(?i)\b(road|rd|street|st|lane|ln|avenue|ave|way|close|drive|court|house|floor|suite|unit|park|square|place|building|estate|london|essex|kent|surrey|uk|united kingdom)\b""")
    private val TITLE_WORD = Regex("""(?i)\b(director|manager|head|engineer|consultant|ceo|cto|cfo|coo|founder|co-founder|owner|officer|partner|lead|specialist|accountant|recruiter|advisor|adviser|analyst|architect|developer|executive|president|vice|vp|associate|sales|marketing|surveyor|solicitor|agent|broker|designer|principal|chief|administrator|coordinator|secretary|treasurer)\b""")
    private val COMPANY_WORD = Regex("""(?i)\b(ltd|limited|llp|plc|inc|group|solutions|technologies|technology|tech|consulting|consultancy|services|partners|associates|holdings|systems|digital|agency|studio|bank|insurance|properties|estates|recruitment|&\s*co)\b\.?""")
    private val MOBILE_LABEL = Regex("""(?i)^\s*(m|mob|mobile|cell|c)\b[\s.:]*""")
    private val PHONE_LABEL = Regex("""(?i)^\s*(t|tel|telephone|phone|office|direct|d|dd|p|w|work)\b[\s.:]*""")

    fun parse(lines: List<OcrLine>): Guess {
        val sorted = lines.sortedWith(compareBy({ it.page }, { it.top }, { it.left }))
        var email = ""; var website = ""; var mobile = ""; var phone = ""
        val addressParts = mutableListOf<String>()
        val rest = mutableListOf<OcrLine>()
        for (l in sorted) {
            var t = l.text.trim()
            var used = false
            EMAIL.find(t)?.let { m -> if (email.isEmpty()) email = m.value; t = t.replace(m.value, " "); used = true }
            PHONE.findAll(t).toList().forEach { m ->
                val digits = m.value.filter { it.isDigit() }
                if (digits.length in 10..13) {
                    val clean = m.value.trim().replace(Regex("\\s+"), " ")
                    val isMobile = MOBILE_LABEL.containsMatchIn(t) ||
                        (!PHONE_LABEL.containsMatchIn(t) && (digits.startsWith("07") || digits.startsWith("447")))
                    if (isMobile && mobile.isEmpty()) mobile = clean else if (phone.isEmpty()) phone = clean
                    else if (mobile.isEmpty()) mobile = clean
                    t = t.replace(m.value, " "); used = true
                }
            }
            if (website.isEmpty()) WEB.find(t)?.let { m -> website = m.value.removePrefix("https://").removePrefix("http://"); t = t.replace(m.value, " "); used = true }
            t = t.replace(MOBILE_LABEL, "").replace(PHONE_LABEL, "").trim(' ', '|', '·', ',', '-', ':')
            if (t.isEmpty()) continue
            if (POSTCODE.containsMatchIn(t) || (ADDRESS_WORD.containsMatchIn(t) && t.any { it.isDigit() })) {
                addressParts += t; continue
            }
            if (used && t.count { it.isLetter() } < 3) continue
            rest += l.copy(text = t)
        }
        val title = rest.firstOrNull { TITLE_WORD.containsMatchIn(it.text) && it.text.none { c -> c.isDigit() } }
        var companyLine = rest.firstOrNull { it !== title && COMPANY_WORD.containsMatchIn(it.text) }
        val candidates = rest.filter {
            it !== title && it !== companyLine && looksLikeName(it.text)
        }
        // The name is usually the biggest text; if there's a job title, prefer the line just above it.
        val name = title?.let { t -> candidates.filter { it.page == t.page && it.bottom <= t.top + 5 }.maxByOrNull { it.bottom } }
            ?: candidates.maxByOrNull { it.bottom - it.top }
        if (companyLine == null) {
            companyLine = rest.filter { it !== title && it !== name && it.text.count { c -> c.isLetter() } >= 3 }
                .maxByOrNull { it.bottom - it.top }
        }
        var company = companyLine?.text ?: ""
        if (company.isEmpty() && website.isNotEmpty()) {
            company = website.removePrefix("www.").substringBefore('.').replaceFirstChar { it.uppercase() }
        }
        return Guess(
            name = name?.text?.let(::tidyName) ?: "",
            title = title?.text ?: "",
            company = company,
            mobile = mobile, phone = phone, email = email, website = website,
            address = addressParts.joinToString(", "),
        )
    }

    private fun looksLikeName(t: String): Boolean {
        if (t.any { it.isDigit() } || t.contains('@')) return false
        val words = t.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.size !in 2..4) return false
        return words.all { w -> w.first().isUpperCase() && w.all { it.isLetter() || it in "'-." } }
    }

    private fun tidyName(t: String) = if (t == t.uppercase())
        t.lowercase().split(" ").joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } } else t
}
