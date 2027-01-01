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

/**
 * One receipt. [file] is the copy on this phone (null when it only lives in Drive),
 * [rel] is its path inside the shared folder, e.g. "Scan/2026-01/2026-01-15_Tesco_10.65.pdf".
 */
data class Receipt(
    val file: File?,
    val rel: String,
    val stream: Stream,
    val date: LocalDate,
    val shop: String,
    val amount: BigDecimal,
    val uploaded: Boolean,
    val remoteId: String? = null,
    val size: Long = 0,
) {
    val name get() = rel.substringAfterLast('/')
    val driveOnly get() = file == null
}

/** One file in Drive, from the light-sync list. [text] is filled for small .json files (business cards). */
data class RemoteEntry(val path: String, val id: String, val size: Long, val text: String?)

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

    /** Every file on this phone that belongs in Drive (receipt / card PDFs and card details). */
    fun allFiles(): List<File> =
        root.walkTopDown().filter {
            it.isFile && (it.extension.equals("pdf", true) || it.extension.equals("json", true))
        }.toList()

    fun pending(): List<File> { val s = uploadedSet(); return allFiles().filter { relPath(it) !in s } }

    fun toReceipt(f: File, uploadedSet: Set<String> = uploadedSet()): Receipt? {
        val stream = Stream.fromFolder(relPath(f).substringBefore('/')) ?: return null
        val p = ReceiptName.parse(f.name) ?: return null
        if (!f.name.endsWith(".pdf")) return null
        val rel = relPath(f)
        return Receipt(f, rel, stream, p.date, p.shop, p.amount, rel in uploadedSet, size = f.length())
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

    /** Change type / date / shop / amount: renames the file (and moves it to the right month folder).
     *  A Drive-only receipt must be fetched with [bringHome] first. */
    fun update(r: Receipt, stream: Stream, date: LocalDate, shop: String, amount: BigDecimal): File {
        val old = r.file ?: error("Receipt is not on this phone")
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
        val f = r.file
        if (f == null) { setTrash(r.rel, true); return }          // Drive only: remove it there
        if (isUploaded(f)) setTrash(relPath(f), true)
        markUploaded(f, false)
        f.delete()
    }

    /** Queue a Drive file for removal by its path (used by business cards too). */
    fun queueTrash(rel: String) = setTrash(rel, true)

    /** Download a Drive-only file back to its place on this phone (so it can be edited like any other). */
    fun bringHome(rel: String, remoteId: String, client: DriveClient): File {
        val dest = File(root, rel)
        dest.parentFile?.mkdirs()
        val cached = viewFile(rel)
        if (cached.exists() && cached.length() > 0) cached.copyTo(dest, overwrite = true)
        else client.download(remoteId, dest)
        markUploaded(dest, true)
        return dest
    }

    // ---- Light sync: the Drive file list, cached so it also shows offline
    private val remoteFile = File(ctx.filesDir, "drive_list.json")

    fun remote(): List<RemoteEntry> = try {
        val arr = org.json.JSONArray(remoteFile.readText())
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            RemoteEntry(o.getString("p"), o.getString("id"), o.optLong("size"),
                if (o.has("text")) o.getString("text") else null)
        }
    } catch (_: Exception) { emptyList() }

    val remoteRefreshedAt: Long get() = prefs.getLong("remote_at", 0)

    /** Fetch the Drive list. Local copies that were removed or changed in Drive by the other phone are tidied up. */
    fun refreshRemote(client: DriveClient): List<RemoteEntry> = synchronized(LOCK) {
        val list = client.tree()
        val before = remote().map { it.path }.toHashSet()
        val arr = org.json.JSONArray()
        list.forEach { e ->
            arr.put(org.json.JSONObject().put("p", e.path).put("id", e.id).put("size", e.size)
                .apply { e.text?.let { put("text", it) } })
        }
        remoteFile.writeText(arr.toString())
        prefs.edit().putLong("remote_at", System.currentTimeMillis()).apply()
        val inDrive = list.map { it.path }.toHashSet()
        val trash = pendingTrash()
        val up = uploadedSet()
        for (f in allFiles()) {
            val rel = relPath(f)
            // Was in Drive last time, isn't now -> the other phone deleted or edited it.
            if (rel in up && rel in before && rel !in inDrive && rel !in trash) { f.delete(); markUploaded(f, false) }
        }
        return list
    }

    /** Receipts from both phones: this phone's files plus the Drive list (text only - no downloads). */
    fun all(): List<Receipt> {
        val up = uploadedSet()
        val trash = pendingTrash()
        val map = LinkedHashMap<String, Receipt>()
        for (e in remote()) {
            val parts = e.path.split('/')
            if (parts.size != 3 || !parts[2].endsWith(".pdf")) continue
            val st = Stream.fromFolder(parts[0]) ?: continue
            val p = ReceiptName.parse(parts[2]) ?: continue
            map[e.path] = Receipt(null, e.path, st, p.date, p.shop, p.amount, true, e.id, e.size)
        }
        for (f in allFiles()) {
            val r = toReceipt(f, up) ?: continue
            map[r.rel] = r.copy(remoteId = map[r.rel]?.remoteId)
        }
        return map.values.filter { it.rel !in trash }
            .sortedWith(compareByDescending<Receipt> { it.date }.thenBy { it.rel })
    }

    // ---- Copies downloaded just for viewing (kept small, oldest removed first)
    private val viewDir get() = File(ctx.cacheDir, "view")
    fun viewFile(rel: String) = File(viewDir, rel)

    fun viewCacheBytes(): Long = viewDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun clearViewCache() { viewDir.deleteRecursively() }

    fun trimViewCache(maxBytes: Long = 50L * 1024 * 1024) {
        val files = viewDir.walkTopDown().filter { it.isFile }.sortedBy { it.lastModified() }.toMutableList()
        var total = files.sumOf { it.length() }
        while (total > maxBytes && files.isNotEmpty()) { val f = files.removeAt(0); total -= f.length(); f.delete() }
    }

    /** Local file for viewing: this phone's copy, or a download from Drive. */
    fun fileForViewing(r: Receipt, client: DriveClient?): File {
        r.file?.let { return it }
        val v = viewFile(r.rel)
        if (v.exists() && v.length() > 0) { v.setLastModified(System.currentTimeMillis()); return v }
        val id = r.remoteId ?: error("Not found in Drive")
        (client ?: error("Connect Google Drive in Settings first")).download(id, v)
        trimViewCache()
        return v
    }

    // ---- Free up space: this phone's copies of receipts that are safely in Drive
    fun localReceipts(): List<Receipt> { val up = uploadedSet(); return allFiles().mapNotNull { toReceipt(it, up) } }

    /** Deletes the phone copies of [items] that are already in Drive. Returns (deleted count, bytes freed). */
    fun freeUp(items: List<Receipt>): Pair<Int, Long> {
        var n = 0; var bytes = 0L
        val up = uploadedSet()
        val inDrive = remote().map { it.path }.toHashSet()
        for (r in items) {
            val f = r.file ?: continue
            val rel = relPath(f)
            if (rel !in up || rel !in inDrive) continue   // never delete what isn't confirmed in Drive
            val len = f.length()
            if (f.delete()) { n++; bytes += len }
        }
        return n to bytes
    }

    companion object { private val LOCK = Any() }
}
