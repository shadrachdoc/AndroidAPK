package uk.co.corpv3.receipts

import android.content.Context
import android.net.Uri
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth

/** Scan = company card. Claim = personal card, to claim back. Home = household expenses. Self Assessment = personal tax return documents. */
enum class Stream(val folder: String, val title: String, val subtitle: String) {
    SCAN("Scan", "Scan", "Company card"),
    CLAIM("Claim", "Claim", "Personal card"),
    HOME("Home", "Home", "Home expenses"),
    SELF("SelfAssessment", "Self Assessment", "Tax return docs");

    companion object {
        fun fromFolder(f: String): Stream? = entries.firstOrNull { it.folder.equals(f, true) }
    }
}

data class Receipt(
    val file: File,
    val stream: Stream,
    val date: LocalDate,
    val shop: String,
    val amount: BigDecimal,
    val uploaded: Boolean,
)

/** File names look like 2026-01-15_Tesco-Express_10.65.pdf (optionally _2, _3 for duplicates). */
object ReceiptName {
    fun cleanShop(raw: String): String {
        val c = raw.replace("&", " and ")
            .replace(Regex("[^A-Za-z0-9 ]"), " ")
            .trim()
            .replace(Regex("\\s+"), "-")
            .take(30)
            .trim('-')
        return c.ifEmpty { "Receipt" }
    }

    fun amountText(a: BigDecimal): String = a.setScale(2, RoundingMode.HALF_UP).toPlainString()

    fun base(date: LocalDate, shop: String, amount: BigDecimal) =
        "${date}_${cleanShop(shop)}_${amountText(amount)}"

    data class Parts(val date: LocalDate, val shop: String, val amount: BigDecimal)

    fun parse(fileName: String): Parts? {
        val parts = fileName.removeSuffix(".pdf").split('_')
        if (parts.size < 3) return null
        val date = runCatching { LocalDate.parse(parts[0]) }.getOrNull() ?: return null
        val amount = parts[2].toBigDecimalOrNull() ?: return null
        return Parts(date, parts[1].replace('-', ' '), amount)
    }
}

class Store(context: Context) {
    private val ctx = context.applicationContext
    val root = File(ctx.filesDir, "receipts")
    private val prefs = ctx.getSharedPreferences("corpv3", Context.MODE_PRIVATE)

    var driveUrl: String
        get() = prefs.getString("url", "") ?: ""
        set(v) { prefs.edit().putString("url", v.trim()).apply() }
    var driveKey: String
        get() = prefs.getString("key", "") ?: ""
        set(v) { prefs.edit().putString("key", v.trim()).apply() }
    val driveConfigured get() = driveUrl.startsWith("https://") && driveKey.isNotBlank()

    fun monthDir(stream: Stream, ym: YearMonth) = File(root, "${stream.folder}/$ym").apply { mkdirs() }

    fun saveReceipt(stream: Stream, date: LocalDate, shop: String, amount: BigDecimal, src: File): File {
        val dir = monthDir(stream, YearMonth.from(date))
        val base = ReceiptName.base(date, shop, amount)
        var f = File(dir, "$base.pdf")
        var n = 2
        while (f.exists()) { f = File(dir, "${base}_$n.pdf"); n++ }
        src.copyTo(f)
        return f
    }

    fun copyUriTo(uri: Uri, dest: File): File {
        dest.parentFile?.mkdirs()
        ctx.contentResolver.openInputStream(uri)!!.use { i -> dest.outputStream().use { i.copyTo(it) } }
        return dest
    }

    fun relPath(f: File): String = f.relativeTo(root).invariantSeparatorsPath

    private fun uploadedSet(): Set<String> = prefs.getStringSet("uploaded", emptySet()) ?: emptySet()
    fun isUploaded(f: File) = uploadedSet().contains(relPath(f))

    fun markUploaded(f: File, uploaded: Boolean) = synchronized(LOCK) {
        val s = HashSet(uploadedSet())
        if (uploaded) s.add(relPath(f)) else s.remove(relPath(f))
        prefs.edit().putStringSet("uploaded", s).commit()
    }

    fun allFiles(): List<File> =
        root.walkTopDown().filter { it.isFile && it.extension.equals("pdf", true) }.toList()

    fun pending(): List<File> { val s = uploadedSet(); return allFiles().filter { relPath(it) !in s } }

    fun toReceipt(f: File, uploadedSet: Set<String> = uploadedSet()): Receipt? {
        val stream = Stream.fromFolder(relPath(f).substringBefore('/')) ?: return null
        val p = ReceiptName.parse(f.name) ?: return null
        return Receipt(f, stream, p.date, p.shop, p.amount, relPath(f) in uploadedSet)
    }

    fun recent(limit: Int = 50): List<Receipt> {
        val s = uploadedSet()
        return allFiles().sortedByDescending { it.lastModified() }.take(limit).mapNotNull { toReceipt(it, s) }
    }

    fun localMonth(stream: Stream, ym: YearMonth): List<File> =
        File(root, "${stream.folder}/$ym").listFiles { f -> f.isFile && f.name.endsWith(".pdf") }
            ?.toList() ?: emptyList()

    // ---- Drive files to remove (after an edit or delete). Done by UploadWorker, so it also works offline.
    fun pendingTrash(): Set<String> = prefs.getStringSet("trash", emptySet()) ?: emptySet()
    private fun setTrash(rel: String, add: Boolean) = synchronized(LOCK) {
        val s = HashSet(pendingTrash()); if (add) s.add(rel) else s.remove(rel)
        prefs.edit().putStringSet("trash", s).commit()
    }
    fun trashDone(rel: String) = setTrash(rel, false)

    /** Change type / date / shop / amount: renames the file (and moves it to the right month folder). */
    fun update(r: Receipt, stream: Stream, date: LocalDate, shop: String, amount: BigDecimal): File {
        val old = r.file
        val dir = monthDir(stream, YearMonth.from(date))
        val base = ReceiptName.base(date, shop, amount)
        var target = File(dir, "$base.pdf")
        if (target.absolutePath == old.absolutePath) return old
        var n = 2
        while (target.exists()) {
            target = File(dir, "${base}_$n.pdf"); n++
            if (target.absolutePath == old.absolutePath) return old
        }
        val wasUploaded = isUploaded(old)
        val oldRel = relPath(old)
        if (!old.renameTo(target)) { old.copyTo(target); old.delete() }
        markUploaded(old, false)
        if (wasUploaded) setTrash(oldRel, true)
        return target
    }

    fun delete(r: Receipt) {
        if (isUploaded(r.file)) setTrash(relPath(r.file), true)
        markUploaded(r.file, false)
        r.file.delete()
    }

    fun all(): List<Receipt> {
        val s = uploadedSet()
        return allFiles().mapNotNull { toReceipt(it, s) }
            .sortedWith(compareByDescending<Receipt> { it.date }.thenByDescending { it.file.lastModified() })
    }

    companion object { private val LOCK = Any() }
}
