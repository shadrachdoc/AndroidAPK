package uk.co.corpv3.receipts

import android.app.Activity
import android.app.DatePickerDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

val ScanBlue = Color(0xFF1E4FD8)
val ClaimOrange = Color(0xFFE67800)
val WarnBg = Color(0xFFFFF1DC)
val WarnFg = Color(0xFFB25A00)
val OkGreen = Color(0xFF1B8A3A)
val HomePurple = Color(0xFF7B3FC4)
val SelfTeal = Color(0xFF00897B)
val CardNavy = Color(0xFF0F3D57)
val CardSlate = Color(0xFF2B5876)

fun Stream.color() = when (this) {
    Stream.SCAN -> ScanBlue
    Stream.CLAIM -> ClaimOrange
    Stream.HOME -> HomePurple
    Stream.SELF -> SelfTeal
}

/** Two-by-two coloured picker for the four receipt types. */
@Composable
fun StreamPicker(selected: Stream, onSelect: (Stream) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Stream.entries.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { s ->
                    val sel = s == selected
                    Box(Modifier.weight(1f).height(58.dp).clip(RoundedCornerShape(12.dp))
                        .background(if (sel) s.color() else Color.White)
                        .border(2.dp, s.color(), RoundedCornerShape(12.dp))
                        .clickable { onSelect(s) }, contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(s.title, color = if (sel) Color.White else s.color(), fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1)
                            Text(s.subtitle, color = if (sel) Color.White else s.color(), fontSize = 11.sp, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ColorButton(emoji: String, title: String, subtitle: String, color: Color, modifier: Modifier, onClick: () -> Unit) {
    Row(modifier.height(84.dp).clip(RoundedCornerShape(20.dp)).background(color)
        .clickable(onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(emoji, fontSize = 30.sp)
        Spacer(Modifier.width(10.dp))
        Column {
            Text(title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, lineHeight = 20.sp)
            Text(subtitle, color = Color.White.copy(alpha = 0.9f), fontSize = 12.sp)
        }
    }
}

@Composable
fun WideButton(stream: Stream, emoji: String, modifier: Modifier, onClick: () -> Unit) {
    Row(modifier.height(84.dp).clip(RoundedCornerShape(20.dp)).background(stream.color())
        .clickable(onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(emoji, fontSize = 30.sp)
        Spacer(Modifier.width(10.dp))
        Column {
            Text(stream.title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, lineHeight = 20.sp)
            Text(stream.subtitle, color = Color.White.copy(alpha = 0.9f), fontSize = 12.sp)
        }
    }
}

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        UploadWorker.kick(this)
        setContent {
            MaterialTheme(
                colorScheme = lightColorScheme(
                    primary = ScanBlue, secondary = ClaimOrange,
                    background = Color(0xFFF6F7FB), surface = Color.White,
                )
            ) { App() }
        }
    }
}

enum class Screen { HOME, CONFIRM, EDIT, REPORT, SETTINGS, CARDS, CARD_EDIT, CARD_DETAIL, CLEANUP, VAULT }

data class Draft(
    val stream: Stream,
    val pdf: File,
    val preview: Bitmap?,
    val date: LocalDate,
    val dateFound: Boolean,
    val shop: String,
    val shopFound: Boolean,
    val amount: String,
    val amountFound: Boolean,
)

fun toast(ctx: Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()

fun uriFor(ctx: Context, f: File): Uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)

fun openPdf(ctx: Context, f: File) {
    val i = Intent(Intent.ACTION_VIEW).setDataAndType(uriFor(ctx, f), "application/pdf")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try { ctx.startActivity(i) } catch (e: Exception) { toast(ctx, "No PDF viewer found on this phone.") }
}

fun sharePdf(ctx: Context, f: File) {
    val i = Intent(Intent.ACTION_SEND).setType("application/pdf")
        .putExtra(Intent.EXTRA_STREAM, uriFor(ctx, f))
        .putExtra(Intent.EXTRA_SUBJECT, f.nameWithoutExtension.replace('_', ' '))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(i, "Share report"))
}

@Composable
fun App() {
    val ctx = LocalContext.current
    val activity = ctx as Activity
    val store = remember { Store(ctx) }
    val scope = rememberCoroutineScope()

    var screen by remember { mutableStateOf(if (store.driveConfigured) Screen.HOME else Screen.HOME) }
    var draft by remember { mutableStateOf<Draft?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var pendingStream by remember { mutableStateOf(Stream.SCAN) }
    var editing by remember { mutableStateOf<Receipt?>(null) }
    val cardStore = remember { CardStore(ctx) }
    var cardDraft by remember { mutableStateOf<CardDraft?>(null) }
    var cardOpen by remember { mutableStateOf<CardEntry?>(null) }
    var cardsBack by remember { mutableStateOf(Screen.HOME) }
    fun client() = if (store.driveConfigured) DriveClient(store.driveUrl, store.driveKey) else null

    val cardLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val result = GmsDocumentScanningResult.fromActivityResultIntent(res.data) ?: return@rememberLauncherForActivityResult
        val pdfUri = result.pdf?.uri ?: return@rememberLauncherForActivityResult
        val pages = result.pages?.map { it.imageUri } ?: emptyList()
        busy = "Reading the card…"
        scope.launch {
            val d = withContext(Dispatchers.IO) { readCard(ctx, store, cardStore, pdfUri, pages) }
            busy = null
            cardDraft = d
            screen = Screen.CARD_EDIT
        }
    }

    fun startCardScan() {
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setPageLimit(2)   // front + back
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG, GmsDocumentScannerOptions.RESULT_FORMAT_PDF)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()
        GmsDocumentScanning.getClient(options).getStartScanIntent(activity)
            .addOnSuccessListener { sender -> cardLauncher.launch(IntentSenderRequest.Builder(sender).build()) }
            .addOnFailureListener { toast(ctx, "Camera scanner isn't ready yet. Update Google Play services and try again.") }
    }

    fun openReceipt(r: Receipt) {
        if (r.file != null) { openPdf(ctx, r.file); return }
        busy = "Downloading from Drive…"
        scope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { store.fileForViewing(r, client()) } }
            busy = null
            res.onSuccess { openPdf(ctx, it) }.onFailure { toast(ctx, "Couldn't open it: ${it.message} (are you online?)") }
        }
    }

    val scanLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val result = GmsDocumentScanningResult.fromActivityResultIntent(res.data) ?: return@rememberLauncherForActivityResult
        val pdfUri = result.pdf?.uri
        if (pdfUri == null) { toast(ctx, "Scan failed, please try again."); return@rememberLauncherForActivityResult }
        val pages = result.pages?.map { it.imageUri } ?: emptyList()
        busy = "Reading the receipt…"
        scope.launch {
            val d = withContext(Dispatchers.IO) { readReceipt(ctx, store, pendingStream, pdfUri, pages) }
            busy = null
            draft = d
            screen = Screen.CONFIRM
        }
    }

    fun startScan(stream: Stream) {
        pendingStream = stream
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setPageLimit(8)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG, GmsDocumentScannerOptions.RESULT_FORMAT_PDF)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()
        GmsDocumentScanning.getClient(options).getStartScanIntent(activity)
            .addOnSuccessListener { sender -> scanLauncher.launch(IntentSenderRequest.Builder(sender).build()) }
            .addOnFailureListener {
                toast(ctx, "Camera scanner isn't ready yet. Make sure Google Play services is up to date, then try again.")
            }
    }

    BackHandler(enabled = screen != Screen.HOME && screen != Screen.VAULT) {
        screen = when (screen) {
            Screen.CARD_DETAIL -> Screen.CARDS
            Screen.CARD_EDIT -> if (cardOpen != null) Screen.CARD_DETAIL else cardsBack
            Screen.CLEANUP -> Screen.SETTINGS
            else -> Screen.HOME
        }
        draft = null; editing = null
    }

    Box(Modifier.fillMaxSize()) {
        when (screen) {
            Screen.HOME -> HomeScreen(store, onScan = ::startScan,
                onReport = { screen = Screen.REPORT }, onSettings = { screen = Screen.SETTINGS },
                onOpen = ::openReceipt,
                onScanCard = { cardsBack = Screen.HOME; cardOpen = null; startCardScan() },
                onCards = { screen = Screen.CARDS },
                onVault = { screen = Screen.VAULT },
                onEdit = { r0 ->
                    busy = if (r0.driveOnly) "Getting it from Drive…" else "Opening…"
                    scope.launch {
                        val res = withContext(Dispatchers.IO) {
                            runCatching {
                                val r = if (r0.driveOnly) {
                                    val c = client() ?: error("Connect Google Drive first")
                                    val f = store.bringHome(r0.rel, r0.remoteId ?: error("Not in Drive"), c)
                                    r0.copy(file = f)
                                } else r0
                                r to pdfPreview(r.file!!)
                            }
                        }
                        busy = null
                        res.onSuccess { (r, prev) ->
                            editing = r
                            draft = Draft(r.stream, r.file!!, prev, r.date, true, r.shop, true,
                                ReceiptName.amountText(r.amount), true)
                            screen = Screen.EDIT
                        }.onFailure { toast(ctx, "Couldn't open it for editing: ${it.message} (are you online?)") }
                    }
                })
            Screen.CARDS -> CardsScreen(cardStore, store,
                onBack = { screen = Screen.HOME },
                onScan = { cardsBack = Screen.CARDS; cardOpen = null; startCardScan() },
                onOpen = { cardOpen = it; screen = Screen.CARD_DETAIL })
            Screen.CARD_DETAIL -> cardOpen?.let { e ->
                CardDetailScreen(e, cardStore, store,
                    onBack = { screen = Screen.CARDS },
                    onEdit = { entry ->
                        busy = "Opening…"
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                runCatching {
                                    val home = if (entry.json == null || (entry.pdf == null && entry.pdfRemoteId != null)) {
                                        cardStore.bringHome(entry, client() ?: error("Connect Google Drive first"))
                                    } else entry
                                    CardDraft(home.card, home.pdf, home.pdf?.let { pdfPreview(it) }, home)
                                }
                            }
                            busy = null
                            res.onSuccess { cardDraft = it; screen = Screen.CARD_EDIT }
                                .onFailure { toast(ctx, "Couldn't open it for editing: ${it.message} (are you online?)") }
                        }
                    },
                    onDeleted = { cardOpen = null; screen = Screen.CARDS })
            } ?: run { screen = Screen.CARDS }
            Screen.CARD_EDIT -> cardDraft?.let { d ->
                CardEditScreen(d, cardStore,
                    onCancel = { cardDraft = null; screen = if (cardOpen != null) Screen.CARD_DETAIL else cardsBack },
                    onSave = { card, addToContacts ->
                        val saved = cardStore.save(card, if (d.old == null) d.pdf else null, d.old)
                        if (d.old == null) d.pdf?.delete()
                        UploadWorker.kick(ctx)
                        toast(ctx, "Saved ${saved.card.code} · ${saved.card.sortName}")
                        if (addToContacts) addToContacts(ctx, saved.card)
                        cardDraft = null
                        cardOpen = saved
                        screen = Screen.CARD_DETAIL
                    },
                    onOpenExisting = { e -> d.pdf?.takeIf { d.old == null }?.delete(); cardDraft = null; cardOpen = e; screen = Screen.CARD_DETAIL })
            } ?: run { screen = Screen.CARDS }
            Screen.CLEANUP -> CleanupScreen(store, onBack = { screen = Screen.SETTINGS })
            Screen.VAULT -> VaultRoot(onBack = { screen = Screen.HOME })
            Screen.EDIT -> {
                val d = draft; val r = editing
                if (d == null || r == null) screen = Screen.HOME
                else ConfirmScreen(d, editMode = true, excludeRel = r.rel,
                    onCancel = { draft = null; editing = null; screen = Screen.HOME },
                    onSave = { final, _ ->
                        val amount = final.amount.replace(',', '.').replace("£", "").trim().ifBlank { "0" }.toBigDecimal()
                        val f = store.update(r, final.stream, final.date, final.shop, amount)
                        UploadWorker.kick(ctx)
                        toast(ctx, "Updated: ${f.nameWithoutExtension}")
                        draft = null; editing = null; screen = Screen.HOME
                    })
            }
            Screen.CONFIRM -> draft?.let { d ->
                ConfirmScreen(d,
                    onCancel = { draft = null; screen = Screen.HOME },
                    onSave = { final, again ->
                        val amount = final.amount.replace(',', '.').replace("£", "").trim().ifBlank { "0" }.toBigDecimal()
                        val f = store.saveReceipt(final.stream, final.date, final.shop, amount, final.pdf)
                        final.pdf.delete()
                        UploadWorker.kick(ctx)
                        toast(ctx, "Saved: ${f.nameWithoutExtension}")
                        draft = null
                        screen = Screen.HOME
                        if (again) startScan(final.stream)
                    })
            } ?: run { screen = Screen.HOME }
            Screen.REPORT -> ReportScreen(store, onBack = { screen = Screen.HOME })
            Screen.SETTINGS -> SettingsScreen(store, onBack = { screen = Screen.HOME }, onCleanup = { screen = Screen.CLEANUP })
        }
        busy?.let { msg ->
            Box(Modifier.fillMaxSize().background(Color(0x88000000)), contentAlignment = Alignment.Center) {
                Card { Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(); Spacer(Modifier.width(16.dp)); Text(msg, fontSize = 18.sp)
                } }
            }
        }
    }
}

/** Copies the scanned PDF, reads the text and guesses date / shop / amount. */
suspend fun readReceipt(ctx: Context, store: Store, stream: Stream, pdfUri: Uri, pages: List<Uri>): Draft {
    val tmp = store.copyUriTo(pdfUri, File(ctx.cacheDir, "scan_${System.currentTimeMillis()}.pdf"))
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
    val g = ReceiptParser.parse(lines)
    val preview = pages.firstOrNull()?.let { loadPreview(ctx, it) }
    return Draft(
        stream = stream, pdf = tmp, preview = preview,
        date = g.date ?: LocalDate.now(), dateFound = g.date != null,
        shop = g.shop ?: "", shopFound = g.shop != null,
        amount = g.amount?.let { ReceiptName.amountText(it) } ?: "", amountFound = g.amount != null,
    )
}

/** First page of a saved receipt PDF, for the edit screen. */
fun pdfPreview(f: File): Bitmap? = try {
    android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        android.graphics.pdf.PdfRenderer(fd).use { r ->
            r.openPage(0).use { page ->
                val w = 1000
                val h = (w.toFloat() * page.height / page.width).toInt().coerceIn(1, 4000)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(android.graphics.Color.WHITE)
                page.render(bmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp
            }
        }
    }
} catch (_: Exception) { null }

fun loadPreview(ctx: Context, uri: Uri): Bitmap? = try {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (bounds.outWidth / sample > 1200) sample *= 2
    ctx.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    }
} catch (_: Exception) { null }

// ------------------------------------------------------------------ Home

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(store: Store, onScan: (Stream) -> Unit, onReport: () -> Unit, onSettings: () -> Unit,
               onEdit: (Receipt) -> Unit, onOpen: (Receipt) -> Unit, onScanCard: () -> Unit, onCards: () -> Unit,
               onVault: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var receipts by remember { mutableStateOf(store.all()) }
    var syncing by remember { mutableStateOf(false) }
    var cardCount by remember { mutableStateOf(0) }
    fun sync() {
        if (!store.driveConfigured || syncing) return
        syncing = true
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { store.refreshRemote(DriveClient(store.driveUrl, store.driveKey)) }.isSuccess
            }
            syncing = false
            receipts = store.all()
            if (!ok) toast(ctx, "Couldn't reach Google Drive – showing the last list.")
        }
    }
    // Light sync: refresh the Drive list now and every 2 minutes while the app is open.
    LaunchedEffect(Unit) {
        while (true) {
            if (store.driveConfigured) withContext(Dispatchers.IO) {
                runCatching { store.refreshRemote(DriveClient(store.driveUrl, store.driveKey)) }
            }
            delay(120_000)
        }
    }
    LaunchedEffect(Unit) { while (true) { cardCount = withContext(Dispatchers.IO) { CardStore(ctx).all().size }; delay(5000) } }
    var toDelete by remember { mutableStateOf<Receipt?>(null) }
    var typeFilter by rememberSaveable { mutableStateOf<String?>(null) }      // Stream name, null = all
    var monthFilter by rememberSaveable { mutableStateOf<String?>(null) }     // "2026-01", null = all
    var monthMenu by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { while (true) { receipts = withContext(Dispatchers.IO) { store.all() }; delay(3000) } }
    val waiting = receipts.count { !it.uploaded }
    val months = receipts.map { YearMonth.from(it.date) }.distinct().sortedDescending()
    val shown = receipts.filter {
        (typeFilter == null || it.stream.name == typeFilter) &&
            (monthFilter == null || YearMonth.from(it.date).toString() == monthFilter)
    }
    val shownTotal = shown.fold(BigDecimal.ZERO) { a, r -> a + r.amount }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("CorpV3 Receipts", fontWeight = FontWeight.Bold) },
                actions = { IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, "Settings") } })
        }
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    BigButton(Stream.SCAN, "📷", Modifier.weight(1f)) { onScan(Stream.SCAN) }
                    BigButton(Stream.CLAIM, "🧾", Modifier.weight(1f)) { onScan(Stream.CLAIM) }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    WideButton(Stream.HOME, "🏠", Modifier.weight(1f)) { onScan(Stream.HOME) }
                    WideButton(Stream.SELF, "📑", Modifier.weight(1f)) { onScan(Stream.SELF) }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ColorButton("📇", "Scan card", "Visiting card → contact", CardNavy, Modifier.weight(1f), onScanCard)
                    ColorButton("🔤", "My cards", "A–Z index · $cardCount card${if (cardCount == 1) "" else "s"}", CardSlate, Modifier.weight(1f), onCards)
                }
            }
            item {
                ColorButton("🔐", "Password vault", "Private profiles · passcode + fingerprint", VaultInk, Modifier.fillMaxWidth(), onVault)
            }
            item {
                Button(onClick = onReport, Modifier.fillMaxWidth().height(60.dp), shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF14203C))) {
                    Text("📄  Reports", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            item {
                val (bg, fg, msg) = when {
                    !store.driveConfigured -> Triple(WarnBg, WarnFg, "Google Drive not connected – receipts are only on this phone. Tap to connect.")
                    waiting > 0 -> Triple(WarnBg, WarnFg, "⏳ $waiting waiting to upload – will send automatically when online.")
                    else -> Triple(Color(0xFFE6F4EA), OkGreen, "☁️ All receipts are saved in Google Drive.")
                }
                Text(msg, color = fg, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(bg).clickable(enabled = !store.driveConfigured) { onSettings() }.padding(12.dp))
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("My receipts", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Spacer(Modifier.weight(1f))
                    if (store.driveConfigured) {
                        if (syncing) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        else IconButton(onClick = { sync() }) { Icon(Icons.Default.Refresh, "Sync with Drive") }
                    }
                }
            }
            item {
                // Type filter
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterPill("All", Color(0xFF14203C), typeFilter == null) { typeFilter = null }
                    Stream.entries.forEach { st ->
                        FilterPill(st.title, st.color(), typeFilter == st.name) { typeFilter = st.name }
                    }
                }
            }
            item {
                // Month filter + count/total
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box {
                        OutlinedButton(onClick = { monthMenu = true }, shape = RoundedCornerShape(12.dp)) {
                            Text("📅 " + (monthFilter?.let { ReportBuilder.monthLabel(YearMonth.parse(it)) } ?: "All months") + "  ▾")
                        }
                        DropdownMenu(expanded = monthMenu, onDismissRequest = { monthMenu = false }) {
                            DropdownMenuItem(text = { Text("All months") }, onClick = { monthFilter = null; monthMenu = false })
                            months.forEach { m ->
                                DropdownMenuItem(text = { Text(ReportBuilder.monthLabel(m)) },
                                    onClick = { monthFilter = m.toString(); monthMenu = false })
                            }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Column(horizontalAlignment = Alignment.End) {
                        Text("${shown.size} receipt${if (shown.size == 1) "" else "s"}", fontSize = 13.sp, color = Color.Gray)
                        Text("£" + ReceiptName.amountText(shownTotal), fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    }
                }
            }
            if (receipts.isEmpty()) item {
                Text("Nothing yet. Tap Scan (company card), Claim (personal card), Home (home expenses) or Self Assessment (tax documents) to photograph your first receipt.",
                    color = Color.Gray)
            } else if (shown.isEmpty()) item {
                Text("No receipts match these filters.", color = Color.Gray)
            }
            items(shown, key = { it.rel }) { r ->
                ReceiptRow(r, onOpen = { onOpen(r) }, onEdit = { onEdit(r) }, onDelete = { toDelete = r })
            }
        }
    }

    toDelete?.let { r ->
        AlertDialog(onDismissRequest = { toDelete = null },
            title = { Text("Delete this receipt?") },
            text = { Text("${r.name.removeSuffix(".pdf")}\n\nIt will be removed from Google Drive and from both phones.") },
            confirmButton = {
                TextButton(onClick = {
                    toDelete = null
                    store.delete(r)
                    UploadWorker.kick(ctx)
                    toast(ctx, "Deleted")
                    receipts = store.all()
                }) { Text("Delete", color = Color.Red) }
            },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Cancel") } })
    }
}

@Composable
fun BigButton(stream: Stream, emoji: String, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.height(170.dp).clip(RoundedCornerShape(20.dp)).background(stream.color())
        .clickable(onClick = onClick).padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(emoji, fontSize = 44.sp)
        Spacer(Modifier.height(6.dp))
        Text(stream.title, color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Text(stream.subtitle, color = Color.White.copy(alpha = 0.9f), fontSize = 14.sp)
    }
}

/** Orange "already added?" warning shown above the Save button. */
@Composable
fun DuplicateBox(title: String, lines: List<String>, hint: String, action: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(WarnBg)
        .border(2.dp, WarnFg, RoundedCornerShape(12.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("⚠️  $title", color = WarnFg, fontWeight = FontWeight.Bold)
        lines.forEach { Text("• $it", fontSize = 14.sp) }
        Text(hint, fontSize = 13.sp, color = Color.DarkGray)
        action?.invoke()
    }
}

@Composable
fun FilterPill(label: String, color: Color, selected: Boolean, onClick: () -> Unit) {
    Box(Modifier.height(38.dp).clip(RoundedCornerShape(19.dp))
        .background(if (selected) color else Color.White)
        .border(1.5.dp, color, RoundedCornerShape(19.dp))
        .clickable(onClick = onClick).padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
        Text(label, color = if (selected) Color.White else color, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
    }
}

@Composable
fun ReceiptRow(r: Receipt, onOpen: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    val dmy = remember { DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.UK) }
    Card(Modifier.fillMaxWidth().clickable(onClick = onOpen), colors = CardDefaults.cardColors(containerColor = Color.White)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp, 44.dp).clip(RoundedCornerShape(5.dp)).background(r.stream.color()))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(r.shop, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${r.date.format(dmy)} · ${r.stream.title} · " +
                    when { r.driveOnly -> "☁️ Drive only"; r.uploaded -> "☁️ in Drive"; else -> "⏳ waiting" },
                    fontSize = 13.sp, color = Color.Gray)
            }
            Text("£" + ReceiptName.amountText(r.amount), fontWeight = FontWeight.Bold, fontSize = 17.sp)
            IconButton(onClick = onEdit) { Icon(Icons.Default.Edit, "Edit", tint = ScanBlue) }
            IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, "Delete", tint = Color.Gray) }
        }
    }
}

// ------------------------------------------------------------------ Confirm

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfirmScreen(d: Draft, editMode: Boolean = false, excludeRel: String? = null,
                  onCancel: () -> Unit, onSave: (Draft, Boolean) -> Unit) {
    val ctx = LocalContext.current
    val existing = remember { Store(ctx).all() }
    var stream by remember { mutableStateOf(d.stream) }
    var date by remember { mutableStateOf(d.date) }
    var dateTouched by remember { mutableStateOf(false) }
    var shop by remember { mutableStateOf(d.shop) }
    var amount by remember { mutableStateOf(d.amount) }
    val dmy = remember { DateTimeFormatter.ofPattern("EEE dd MMM yyyy", Locale.UK) }

    val amountValue = amount.replace(',', '.').replace("£", "").trim().toBigDecimalOrNull()
    val isSelf = stream == Stream.SELF
    val amountOk = if (isSelf) amount.isBlank() || (amountValue != null && amountValue >= BigDecimal.ZERO)
        else amountValue != null && amountValue > BigDecimal.ZERO
    val shopOk = shop.isNotBlank()
    val fileName = "${ReceiptName.base(date, shop.ifBlank { "Receipt" }, amountValue ?: BigDecimal.ZERO)}.pdf"

    fun pickDate() {
        DatePickerDialog(ctx, { _, y, m, day -> date = LocalDate.of(y, m + 1, day); dateTouched = true },
            date.year, date.monthValue - 1, date.dayOfMonth).show()
    }

    Scaffold(topBar = {
        TopAppBar(title = { Text(if (editMode) "Edit receipt" else "Check & save") },
            navigationIcon = { IconButton(onClick = onCancel) { Icon(Icons.Default.ArrowBack, "Back") } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {

            d.preview?.let {
                Image(it.asImageBitmap(), "Receipt", contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp).clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFFEDEFF3)))
            }

            StreamPicker(stream) { stream = it }

            // Date - highlighted when it couldn't be read
            val dateWarn = !d.dateFound && !dateTouched
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .background(if (dateWarn) WarnBg else Color.White)
                .border(if (dateWarn) 2.dp else 1.dp, if (dateWarn) WarnFg else Color.LightGray, RoundedCornerShape(12.dp))
                .clickable { pickDate() }.padding(14.dp)) {
                Text("Receipt date", fontSize = 13.sp, color = Color.Gray)
                Text("📅  " + date.format(dmy), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                if (dateWarn) Text("Couldn't read the date – tap to pick the right one", color = WarnFg, fontSize = 13.sp)
            }

            OutlinedTextField(value = shop, onValueChange = { shop = it }, label = { Text(if (isSelf) "Document / from (e.g. P60 Employer)" else "Shop / supplier") },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
                isError = !shopOk,
                supportingText = { if (!d.shopFound && shop.isBlank()) Text("Couldn't read the shop name – please type it") })

            OutlinedTextField(value = amount, onValueChange = { amount = it }, label = { Text(if (isSelf) "Amount (£) – optional" else "Amount (£)") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), prefix = { Text("£ ") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                isError = !amountOk,
                supportingText = {
                    if (!amountOk) Text(if (!d.amountFound && amount.isBlank()) "Couldn't read the total – please type it" else "Enter an amount like 10.65")
                })

            Text("File name: $fileName", fontSize = 13.sp, color = Color.Gray)

            val dupes = Duplicates.receipts(existing, date, amountValue, shop, excludeRel)
            if (dupes.isNotEmpty()) DuplicateBox("Looks like this receipt is already added",
                dupes.take(3).map { r -> "${r.date.format(DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.UK))} · ${r.shop} · £${ReceiptName.amountText(r.amount)} · ${r.stream.title}" },
                if (editMode) "Check it isn't the same receipt, then save." else "If it's the same receipt, tap Discard. If it's a different one, save anyway.")

            val canSave = amountOk && shopOk
            Button(onClick = { onSave(d.copy(stream = stream, date = date, shop = shop.trim(), amount = amount), false) },
                enabled = canSave, modifier = Modifier.fillMaxWidth().height(58.dp), shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = stream.color())) {
                Text(if (dupes.isNotEmpty()) "Save anyway" else "✔  Save", fontSize = 19.sp, fontWeight = FontWeight.Bold)
            }
            if (!editMode) OutlinedButton(onClick = { onSave(d.copy(stream = stream, date = date, shop = shop.trim(), amount = amount), true) },
                enabled = canSave, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(14.dp)) {
                Text("Save & scan next receipt", fontSize = 16.sp)
            }
            TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                Text(if (editMode) "Cancel" else "Discard", color = Color.Gray)
            }
        }
    }
}

// ------------------------------------------------------------------ Report

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportScreen(store: Store, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val monthPeriods = remember { (0 until 24).map { ReportBuilder.month(YearMonth.now().minusMonths(it.toLong())) } }
    val taxYears = remember { (0 until 6).map { ReportBuilder.taxYear(ReportBuilder.currentTaxYearStart() - it) } }
    var stream by remember { mutableStateOf(Stream.SCAN) }
    val periods = if (stream == Stream.SELF) taxYears else monthPeriods
    var period by remember { mutableStateOf(monthPeriods.first()) }
    if (period !in periods) period = periods.first()
    var menuOpen by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf<ReportBuilder.Report?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    val saveToPhone = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val r = report ?: return@rememberLauncherForActivityResult
        if (uri != null) {
            try {
                ctx.contentResolver.openOutputStream(uri)?.use { out -> r.file.inputStream().use { it.copyTo(out) } }
                toast(ctx, "Saved to your phone")
            } catch (e: Exception) { toast(ctx, "Couldn't save: ${e.message}") }
        }
    }

    Scaffold(topBar = {
        TopAppBar(title = { Text("Reports") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {

            Text("1. Choose the type", fontWeight = FontWeight.Bold)
            StreamPicker(stream) { stream = it; report = null; error = null }

            Text(if (stream == Stream.SELF) "2. Choose the tax year" else "2. Choose the month", fontWeight = FontWeight.Bold)
            Box {
                OutlinedButton(onClick = { menuOpen = true }, Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    shape = RoundedCornerShape(12.dp)) {
                    Text("📅  " + period.label + "   ▾", fontSize = 17.sp, textAlign = TextAlign.Center)
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    periods.forEach { p ->
                        DropdownMenuItem(text = { Text(p.label, fontSize = 16.sp) },
                            onClick = { period = p; menuOpen = false; report = null; error = null })
                    }
                }
            }

            Button(onClick = {
                report = null; error = null; progress = "Starting…"
                scope.launch {
                    try {
                        report = withContext(Dispatchers.IO) {
                            ReportBuilder(ctx).build(stream, period) { msg -> scope.launch { progress = msg } }
                        }
                    } catch (e: Exception) { error = e.message ?: "Something went wrong" }
                    progress = null
                }
            }, enabled = progress == null, modifier = Modifier.fillMaxWidth().height(60.dp), shape = RoundedCornerShape(14.dp)) {
                Text("Generate report", fontSize = 19.sp, fontWeight = FontWeight.Bold)
            }

            progress?.let {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp)); Spacer(Modifier.width(12.dp)); Text(it)
                }
            }
            error?.let { Text(it, color = WarnFg, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(WarnBg).padding(12.dp)) }

            report?.let { r ->
                Card(colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("✅ Report ready", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text("${r.stream.title} · ${r.period.label}")
                        Text("${r.count} receipts · Total £${ReceiptName.amountText(r.total)}", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Text(r.file.name, fontSize = 12.sp, color = Color.Gray)
                        if (r.offline) Text("Couldn't reach Google Drive, so this only includes receipts on this phone.", color = WarnFg, fontSize = 13.sp)
                        else if (!store.driveConfigured) Text("Drive isn't connected, so this only includes receipts on this phone.", color = WarnFg, fontSize = 13.sp)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { sharePdf(ctx, r.file) }, Modifier.weight(1f).height(56.dp), shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = OkGreen)) { Text("Share", fontSize = 17.sp) }
                    Button(onClick = {
                        if (!store.driveConfigured) { toast(ctx, "Connect Google Drive in Settings first, or use 'Save to phone'."); return@Button }
                        progress = "Saving to Google Drive…"
                        scope.launch {
                            val err = withContext(Dispatchers.IO) {
                                try { DriveClient(store.driveUrl, store.driveKey).upload(listOf("Reports"), r.file.name, r.file, overwrite = true); null }
                                catch (e: Exception) { e.message }
                            }
                            progress = null
                            toast(ctx, err?.let { "Couldn't save to Drive: $it" } ?: "Saved in Drive › CorpV3 Receipts › Reports")
                        }
                    }, Modifier.weight(1f).height(56.dp), shape = RoundedCornerShape(14.dp)) { Text("Save to Drive", fontSize = 17.sp) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = { openPdf(ctx, r.file) }, Modifier.weight(1f).height(50.dp)) { Text("Open") }
                    OutlinedButton(onClick = { saveToPhone.launch(r.file.name) }, Modifier.weight(1f).height(50.dp)) { Text("Save to phone") }
                }
            }
        }
    }
}

// ------------------------------------------------------------------ Settings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(store: Store, onBack: () -> Unit, onCleanup: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf(store.driveUrl) }
    var key by remember { mutableStateOf(store.driveKey) }
    var status by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }

    Scaffold(topBar = {
        TopAppBar(title = { Text("Settings") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Both phones use the same Drive link and key, so all receipts go into one shared " +
                "\"CorpV3 Receipts\" folder in your company Google account.", color = Color.DarkGray)
            OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text("Drive link (Apps Script URL)") },
                modifier = Modifier.fillMaxWidth(), minLines = 2)
            OutlinedTextField(value = key, onValueChange = { key = it }, label = { Text("Secret key") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            Button(onClick = {
                store.driveUrl = url; store.driveKey = key
                testing = true; status = null
                scope.launch {
                    status = withContext(Dispatchers.IO) {
                        try { "✅ Connected to " + DriveClient(url.trim(), key.trim()).ping().ifBlank { "Google Drive" } }
                        catch (e: Exception) { "❌ " + (e.message ?: "Couldn't connect") }
                    }
                    testing = false
                    if (status?.startsWith("✅") == true) UploadWorker.kick(ctx)
                }
            }, enabled = !testing && url.isNotBlank() && key.isNotBlank(),
                modifier = Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(14.dp)) {
                Text(if (testing) "Testing…" else "Save & test connection", fontSize = 17.sp)
            }
            status?.let { Text(it, fontSize = 16.sp) }
            Spacer(Modifier.height(4.dp))
            OutlinedButton(onClick = onCleanup, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(14.dp)) {
                Text("🧹  Free up space on this phone", fontSize = 16.sp)
            }
            UpdateSection(store)
            Spacer(Modifier.height(8.dp))
            Text("One-time setup (on a computer)", fontWeight = FontWeight.Bold)
            Text(
                "1. Sign in to the company Google account and open script.google.com → New project.\n" +
                    "2. Paste in the CorpV3 Receipts script, and change the KEY line to your own secret.\n" +
                    "3. Deploy → New deployment → Web app. Execute as: Me. Who has access: Anyone.\n" +
                    "4. Copy the Web app URL into the box above, and type the same secret key.\n" +
                    "5. Do the same on your wife's phone with the same link and key.",
                fontSize = 14.sp, color = Color.DarkGray, textAlign = TextAlign.Start
            )
        }
    }
}
