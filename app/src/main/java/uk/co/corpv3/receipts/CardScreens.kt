package uk.co.corpv3.receipts

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.ContactsContract
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File

/** A card being checked after scanning ([old] == null) or edited ([old] = the saved entry). */
data class CardDraft(val card: Card, val pdf: File?, val preview: Bitmap?, val old: CardEntry?)

suspend fun readCard(ctx: Context, store: Store, cards: CardStore, pdfUri: Uri, pages: List<Uri>): CardDraft {
    val tmp = store.copyUriTo(pdfUri, File(ctx.cacheDir, "card_${System.currentTimeMillis()}.pdf"))
    val lines = mutableListOf<OcrLine>()
    val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    pages.forEachIndexed { i, uri ->
        try {
            val text = recognizer.process(InputImage.fromFilePath(ctx, uri)).await()
            for (b in text.textBlocks) for (l in b.lines) {
                val box = l.boundingBox ?: continue
                lines += OcrLine(l.text, i, box.left, box.top, box.bottom)
            }
        } catch (_: Exception) { }
    }
    recognizer.close()
    val g = CardParser.parse(lines)
    val card = Card(cards.nextNumber(), "Client", g.name, g.title, g.company, g.mobile, g.phone, g.email, g.website, g.address)
    return CardDraft(card, tmp, pages.firstOrNull()?.let { loadPreview(ctx, it) }, null)
}

fun addToContacts(ctx: Context, c: Card) {
    val i = Intent(ContactsContract.Intents.Insert.ACTION).apply {
        type = ContactsContract.RawContacts.CONTENT_TYPE
        putExtra(ContactsContract.Intents.Insert.NAME, c.name)
        if (c.company.isNotBlank()) putExtra(ContactsContract.Intents.Insert.COMPANY, c.company)
        if (c.title.isNotBlank()) putExtra(ContactsContract.Intents.Insert.JOB_TITLE, c.title)
        if (c.mobile.isNotBlank()) {
            putExtra(ContactsContract.Intents.Insert.PHONE, c.mobile)
            putExtra(ContactsContract.Intents.Insert.PHONE_TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
        }
        if (c.phone.isNotBlank()) {
            putExtra(ContactsContract.Intents.Insert.SECONDARY_PHONE, c.phone)
            putExtra(ContactsContract.Intents.Insert.SECONDARY_PHONE_TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_WORK)
        }
        if (c.email.isNotBlank()) {
            putExtra(ContactsContract.Intents.Insert.EMAIL, c.email)
            putExtra(ContactsContract.Intents.Insert.EMAIL_TYPE, ContactsContract.CommonDataKinds.Email.TYPE_WORK)
        }
        if (c.address.isNotBlank()) putExtra(ContactsContract.Intents.Insert.POSTAL, c.address)
        putExtra(ContactsContract.Intents.Insert.NOTES,
            listOf("${c.code} · ${c.label}", c.note).filter { it.isNotBlank() }.joinToString("\n"))
        if (c.website.isNotBlank()) {
            putParcelableArrayListExtra(ContactsContract.Intents.Insert.DATA, arrayListOf(ContentValues().apply {
                put(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Website.CONTENT_ITEM_TYPE)
                put(ContactsContract.CommonDataKinds.Website.URL, c.website)
                put(ContactsContract.CommonDataKinds.Website.TYPE, ContactsContract.CommonDataKinds.Website.TYPE_WORK)
            }))
        }
    }
    try { ctx.startActivity(i) } catch (e: Exception) { toast(ctx, "Couldn't open Contacts on this phone.") }
}

private fun start(ctx: Context, i: Intent, fail: String) =
    try { ctx.startActivity(i) } catch (e: Exception) { toast(ctx, fail) }

/** UK numbers for WhatsApp: 07700 900123 -> 447700900123. */
fun whatsappNumber(n: String): String {
    val d = n.filter { it.isDigit() }
    return when {
        d.startsWith("00") -> d.drop(2)
        d.startsWith("0") -> "44" + d.drop(1)
        else -> d
    }
}

@Composable
fun Avatar(c: Card, size: Int = 40) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(if (c.number % 2 == 0) CardSlate else CardNavy),
        contentAlignment = Alignment.Center) {
        Text(c.initials, color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size * 0.38).sp)
    }
}

// ------------------------------------------------------------------ My cards (A–Z)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CardsScreen(cards: CardStore, store: Store, onBack: () -> Unit, onScan: () -> Unit, onOpen: (CardEntry) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var all by remember { mutableStateOf(cards.all()) }
    var query by remember { mutableStateOf("") }
    var label by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()

    LaunchedEffect(Unit) {
        if (store.driveConfigured) withContext(Dispatchers.IO) {
            runCatching { store.refreshRemote(DriveClient(store.driveUrl, store.driveKey)) }
        }
        all = cards.all()
    }

    val q = query.trim().lowercase()
    val shown = all.filter { e ->
        val c = e.card
        (label == null || c.label == label) && (q.isEmpty() ||
            listOf(c.name, c.company, c.title, c.mobile, c.phone, c.email, c.label, c.code, c.note)
                .any { it.lowercase().contains(q) })
    }
    val labels = all.map { it.card.label }.distinct().sorted()
    // List rows: a letter header before each new letter
    val rows = buildList {
        var last: Char? = null
        shown.forEach { e -> if (e.card.letter != last) { add(e.card.letter); last = e.card.letter }; add(e) }
    }
    val letterIndex = rows.withIndex().filter { it.value is Char }.associate { (it.value as Char) to it.index }

    fun export(vcf: Boolean) {
        if (shown.isEmpty()) { toast(ctx, "No cards to export"); return }
        busy = "Preparing…"
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    if (vcf) cards.exportVcf(shown.map { it.card })
                    else cards.exportIndexPdf(shown,
                        if (store.driveConfigured) DriveClient(store.driveUrl, store.driveKey) else null) { m -> scope.launch { busy = m } }
                }
            }
            busy = null
            res.onSuccess { f ->
                val i = Intent(Intent.ACTION_SEND).setType(if (vcf) "text/x-vcard" else "application/pdf")
                    .putExtra(Intent.EXTRA_STREAM, uriFor(ctx, f))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                ctx.startActivity(Intent.createChooser(i, if (vcf) "Share contacts file" else "Share card index"))
            }.onFailure { toast(ctx, "Couldn't export: ${it.message}") }
        }
    }

    Scaffold(topBar = {
        TopAppBar(title = { Text("My cards (${all.size})") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") } },
            actions = {
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Export") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("📄 Card index PDF (${shown.size})") }, onClick = { menu = false; export(false) })
                        DropdownMenuItem(text = { Text("👥 Contacts file .vcf (${shown.size})") }, onClick = { menu = false; export(true) })
                    }
                }
            })
    }, floatingActionButton = {
        ExtendedFloatingActionButton(onClick = onScan, containerColor = CardNavy, contentColor = Color.White) {
            Text("📇  Scan card", fontWeight = FontWeight.Bold)
        }
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                placeholder = { Text("🔍 Search name, company, phone…") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), shape = RoundedCornerShape(24.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterPill("All", CardNavy, label == null) { label = null }
                labels.forEach { l -> FilterPill(l, CardNavy, label == l) { label = l } }
            }
            busy?.let { Row(Modifier.padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)); Text(it) } }
            Box(Modifier.fillMaxSize()) {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 34.dp, top = 8.dp, bottom = 90.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (all.isEmpty()) item {
                        Text("No cards yet. Tap Scan card to photograph a visiting card.", color = Color.Gray)
                    } else if (shown.isEmpty()) item { Text("No cards match.", color = Color.Gray) }
                    items(rows, key = { r -> if (r is Char) "h$r" else (r as CardEntry).jsonRel }) { r ->
                        if (r is Char) Text(r.toString(), fontWeight = FontWeight.Bold, color = CardNavy, fontSize = 16.sp,
                            modifier = Modifier.padding(top = 4.dp))
                        else {
                            val e = r as CardEntry
                            Card(Modifier.fillMaxWidth().clickable { onOpen(e) },
                                colors = CardDefaults.cardColors(containerColor = Color.White)) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Avatar(e.card)
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(e.card.sortName.ifBlank { e.card.code }, fontWeight = FontWeight.SemiBold,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(listOf(e.card.label, e.card.company).filter { it.isNotBlank() }.joinToString(" · "),
                                            fontSize = 13.sp, color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    val num = e.card.mobile.ifBlank { e.card.phone }
                                    if (num.isNotBlank()) IconButton(onClick = {
                                        start(ctx, Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + num.filter { it.isDigit() || it == '+' })), "Can't make calls")
                                    }) { Text("📞", fontSize = 20.sp) }
                                }
                            }
                        }
                    }
                }
                // A–Z index down the right edge
                if (shown.isNotEmpty()) Column(Modifier.align(Alignment.CenterEnd).padding(end = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    (('A'..'Z') + '#').forEach { ch ->
                        val has = ch in letterIndex
                        Text(ch.toString(), fontSize = 11.sp, fontWeight = FontWeight.Bold,
                            color = if (has) CardNavy else Color(0xFFBBBBBB),
                            modifier = Modifier.clickable(enabled = has) {
                                scope.launch { listState.scrollToItem(letterIndex[ch] ?: 0) }
                            }.padding(horizontal = 6.dp, vertical = 1.dp))
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------ Card detail

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CardDetailScreen(e: CardEntry, cards: CardStore, store: Store, onBack: () -> Unit,
                     onEdit: (CardEntry) -> Unit, onDeleted: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val c = e.card
    var preview by remember(e) { mutableStateOf<Bitmap?>(null) }
    var pdfFile by remember(e) { mutableStateOf<File?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    LaunchedEffect(e) {
        withContext(Dispatchers.IO) {
            runCatching {
                cards.pdfForViewing(e, if (store.driveConfigured) DriveClient(store.driveUrl, store.driveKey) else null)
            }.getOrNull()?.let { f -> pdfFile = f; preview = pdfPreview(f) }
        }
    }

    Scaffold(topBar = {
        TopAppBar(title = { Text(c.code) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.fillMaxWidth().heightIn(min = 120.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFFEDEFF3))
                .clickable(enabled = pdfFile != null) { pdfFile?.let { openPdf(ctx, it) } }, contentAlignment = Alignment.Center) {
                preview?.let { Image(it.asImageBitmap(), "Card", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth()) }
                    ?: Text(if (e.pdf == null && e.pdfRemoteId == null) "No card picture" else "Loading card…", color = Color.Gray)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(c, 54)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(c.name.ifBlank { c.company }, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    if (c.title.isNotBlank()) Text(c.title, color = Color.DarkGray)
                    if (c.company.isNotBlank() && c.name.isNotBlank()) Text(c.company, color = Color.DarkGray)
                }
                Text(c.label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(CardNavy).padding(horizontal = 10.dp, vertical = 4.dp))
            }
            // Quick actions
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val num = c.mobile.ifBlank { c.phone }
                ActionTile("📞", "Call", num.isNotBlank(), Modifier.weight(1f)) {
                    start(ctx, Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + num.filter { it.isDigit() || it == '+' })), "Can't make calls")
                }
                ActionTile("💬", "WhatsApp", c.mobile.isNotBlank(), Modifier.weight(1f)) {
                    start(ctx, Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/" + whatsappNumber(c.mobile))), "WhatsApp isn't installed")
                }
                ActionTile("✉️", "Email", c.email.isNotBlank(), Modifier.weight(1f)) {
                    start(ctx, Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + c.email)), "No email app")
                }
                ActionTile("🌐", "Website", c.website.isNotBlank(), Modifier.weight(1f)) {
                    val u = if (c.website.startsWith("http")) c.website else "https://" + c.website
                    start(ctx, Intent(Intent.ACTION_VIEW, Uri.parse(u)), "No browser")
                }
            }
            Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Detail("Mobile", c.mobile); Detail("Phone", c.phone); Detail("Email", c.email)
                    Detail("Website", c.website); Detail("Address", c.address); Detail("Note", c.note)
                    Detail("Added", c.added.toString())
                }
            }
            Button(onClick = { addToContacts(ctx, c) }, Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = OkGreen)) { Text("👤  Add to phone contacts", fontSize = 16.sp) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = { onEdit(e) }, Modifier.weight(1f).height(50.dp)) { Text("✏️ Edit") }
                OutlinedButton(onClick = { confirmDelete = true }, Modifier.weight(1f).height(50.dp)) { Text("🗑️ Delete", color = Color.Red) }
            }
        }
    }
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false },
        title = { Text("Delete ${c.code}?") },
        text = { Text("${c.sortName}\n\nIt will be removed from Google Drive and from both phones. Your phone contact (if saved) stays.") },
        confirmButton = { TextButton(onClick = {
            confirmDelete = false
            scope.launch {
                withContext(Dispatchers.IO) { cards.delete(e) }
                UploadWorker.kick(ctx); toast(ctx, "Deleted"); onDeleted()
            }
        }) { Text("Delete", color = Color.Red) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } })
}

@Composable
private fun Detail(label: String, value: String) {
    if (value.isBlank()) return
    Row { Text(label, color = Color.Gray, fontSize = 13.sp, modifier = Modifier.width(74.dp)); Text(value, fontSize = 15.sp) }
}

@Composable
private fun ActionTile(emoji: String, label: String, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.height(70.dp).clip(RoundedCornerShape(14.dp)).background(if (enabled) Color.White else Color(0xFFF0F0F0))
        .border(1.dp, if (enabled) CardNavy.copy(alpha = 0.4f) else Color.Transparent, RoundedCornerShape(14.dp))
        .clickable(enabled = enabled, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(emoji, fontSize = 22.sp, color = if (enabled) Color.Unspecified else Color.LightGray)
        Text(label, fontSize = 12.sp, color = if (enabled) CardNavy else Color.LightGray, fontWeight = FontWeight.SemiBold)
    }
}

// ------------------------------------------------------------------ Check / edit card

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CardEditScreen(d: CardDraft, cards: CardStore, onCancel: () -> Unit, onSave: (Card, Boolean) -> Unit,
                   onOpenExisting: (CardEntry) -> Unit = {}) {
    val existing = remember { cards.all() }
    val c0 = d.card
    var number by remember { mutableStateOf(c0.number.toString()) }
    var label by remember { mutableStateOf(c0.label) }
    var name by remember { mutableStateOf(c0.name) }
    var title by remember { mutableStateOf(c0.title) }
    var company by remember { mutableStateOf(c0.company) }
    var mobile by remember { mutableStateOf(c0.mobile) }
    var phone by remember { mutableStateOf(c0.phone) }
    var email by remember { mutableStateOf(c0.email) }
    var website by remember { mutableStateOf(c0.website) }
    var address by remember { mutableStateOf(c0.address) }
    var note by remember { mutableStateOf(c0.note) }
    var labels by remember { mutableStateOf(cards.labels()) }
    var newLabelOpen by remember { mutableStateOf(false) }
    var newLabel by remember { mutableStateOf("") }
    val isNew = d.old == null

    val num = number.toIntOrNull()
    val clash = num != null && existing.any { it.card.number == num && it.jsonRel != d.old?.jsonRel }
    val canSave = num != null && num > 0 && !clash && (name.isNotBlank() || company.isNotBlank())
    fun build() = c0.copy(number = num ?: c0.number, label = label, name = name.trim(), title = title.trim(),
        company = company.trim(), mobile = mobile.trim(), phone = phone.trim(), email = email.trim(),
        website = website.trim(), address = address.trim(), note = note.trim())

    Scaffold(topBar = {
        TopAppBar(title = { Text(if (isNew) "Check card" else "Edit card") },
            navigationIcon = { IconButton(onClick = onCancel) { Icon(Icons.Default.ArrowBack, "Back") } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            d.preview?.let {
                Image(it.asImageBitmap(), "Card", contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 200.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFFEDEFF3)))
            }
            OutlinedTextField(value = number, onValueChange = { v -> number = v.filter { it.isDigit() }.take(5) },
                label = { Text("Card number") }, prefix = { Text("CARD-") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(),
                isError = clash, supportingText = { if (clash) Text("That number is already used") })
            Text("Label – tap one", fontSize = 13.sp, color = Color.Gray)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                labels.forEach { l -> FilterPill(l, CardNavy, l == label) { label = l } }
                FilterPill("+ New label", OkGreen, false) { newLabelOpen = true }
            }
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(title, { title = it }, label = { Text("Job title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(company, { company = it }, label = { Text("Company") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(mobile, { mobile = it }, label = { Text("Mobile") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
            OutlinedTextField(phone, { phone = it }, label = { Text("Office phone") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
            OutlinedTextField(email, { email = it }, label = { Text("Email") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
            OutlinedTextField(website, { website = it }, label = { Text("Website") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            OutlinedTextField(address, { address = it }, label = { Text("Address") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
            OutlinedTextField(note, { note = it }, label = { Text("Note (where you met, what about)") }, modifier = Modifier.fillMaxWidth())
            val dupes = Duplicates.cards(existing, build(), d.old?.jsonRel)
            if (dupes.isNotEmpty()) DuplicateBox("This person may already be in your cards",
                dupes.take(3).map { e -> "${e.card.code} · ${e.card.sortName}" + (e.card.company.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "") },
                "Open the existing card to update it, or save this as a new card anyway.") {
                OutlinedButton(onClick = { onOpenExisting(dupes.first()) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Open ${dupes.first().card.code}")
                }
            }
            if (isNew) {
                Button(onClick = { onSave(build(), true) }, enabled = canSave, modifier = Modifier.fillMaxWidth().height(56.dp),
                    shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = CardNavy)) {
                    Text(if (dupes.isNotEmpty()) "Save as new card anyway + add to contacts" else "✔  Save card + add to phone contacts",
                        fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(onClick = { onSave(build(), false) }, enabled = canSave, modifier = Modifier.fillMaxWidth().height(50.dp),
                    shape = RoundedCornerShape(14.dp)) { Text("Save card only") }
            } else {
                Button(onClick = { onSave(build(), false) }, enabled = canSave, modifier = Modifier.fillMaxWidth().height(56.dp),
                    shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = CardNavy)) {
                    Text("✔  Save changes", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                }
            }
            TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text(if (isNew) "Discard" else "Cancel", color = Color.Gray) }
        }
    }
    if (newLabelOpen) AlertDialog(onDismissRequest = { newLabelOpen = false },
        title = { Text("New label") },
        text = { OutlinedTextField(newLabel, { newLabel = it }, singleLine = true, placeholder = { Text("e.g. Landlord") }) },
        confirmButton = { TextButton(onClick = {
            val l = Card.cleanLabel(newLabel)
            cards.addLabel(l); labels = cards.labels(); label = l; newLabel = ""; newLabelOpen = false
        }, enabled = newLabel.isNotBlank()) { Text("Add") } },
        dismissButton = { TextButton(onClick = { newLabelOpen = false }) { Text("Cancel") } })
}
