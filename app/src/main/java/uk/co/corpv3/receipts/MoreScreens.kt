package uk.co.corpv3.receipts

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.YearMonth

fun sizeText(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "%.1f GB".format(bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> "%.0f MB".format(bytes / (1024.0 * 1024))
    bytes >= 1024 -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

// ------------------------------------------------------------------ Free up space

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CleanupScreen(store: Store, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var local by remember { mutableStateOf(store.localReceipts()) }
    var inDrive by remember { mutableStateOf(store.remote().map { it.path }.toSet()) }
    var year by remember { mutableStateOf<Int?>(null) }
    var month by remember { mutableStateOf<YearMonth?>(null) }
    var type by remember { mutableStateOf<Stream?>(null) }
    var yearMenu by remember { mutableStateOf(false) }
    var monthMenu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var cache by remember { mutableStateOf(store.viewCacheBytes()) }

    fun reload() { local = store.localReceipts(); inDrive = store.remote().map { it.path }.toSet(); cache = store.viewCacheBytes() }

    // Make sure the Drive list is fresh, so only files really in Drive count as safe to delete.
    LaunchedEffect(Unit) {
        if (store.driveConfigured) {
            checking = true
            withContext(Dispatchers.IO) { runCatching { store.refreshRemote(DriveClient(store.driveUrl, store.driveKey)) } }
            checking = false
            reload()
        }
    }

    val years = local.map { it.date.year }.distinct().sortedDescending()
    val months = local.filter { year == null || it.date.year == year }.map { YearMonth.from(it.date) }.distinct().sortedDescending()
    val picked = local.filter {
        (year == null || it.date.year == year) && (month == null || YearMonth.from(it.date) == month) && (type == null || it.stream == type)
    }
    val safe = picked.filter { it.uploaded && it.rel in inDrive }
    val kept = picked.size - safe.size
    val safeBytes = safe.sumOf { it.size }
    val allBytes = local.sumOf { it.size }

    Scaffold(topBar = {
        TopAppBar(title = { Text("Free up space") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Receipts on this phone: ${local.size} · ${sizeText(allBytes)}", fontWeight = FontWeight.SemiBold)
            Text("Deleting only removes this phone's copy. Everything stays in Google Drive, still shows in the list, " +
                "and downloads when you tap it.", color = Color.DarkGray, fontSize = 14.sp)
            if (!store.driveConfigured) Text("Connect Google Drive first – nothing can be deleted until receipts are safely in Drive.",
                color = WarnFg, modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(WarnBg).padding(10.dp))

            Text("Choose what to clear", fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) {
                    OutlinedButton(onClick = { yearMenu = true }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                        Text("📅 " + (year?.toString() ?: "All years") + " ▾")
                    }
                    DropdownMenu(expanded = yearMenu, onDismissRequest = { yearMenu = false }) {
                        DropdownMenuItem(text = { Text("All years") }, onClick = { year = null; month = null; yearMenu = false })
                        years.forEach { y -> DropdownMenuItem(text = { Text(y.toString()) }, onClick = { year = y; month = null; yearMenu = false }) }
                    }
                }
                Box(Modifier.weight(1f)) {
                    OutlinedButton(onClick = { monthMenu = true }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                        Text((month?.let { ReportBuilder.monthLabel(it) } ?: "All months") + " ▾", maxLines = 1)
                    }
                    DropdownMenu(expanded = monthMenu, onDismissRequest = { monthMenu = false }) {
                        DropdownMenuItem(text = { Text("All months") }, onClick = { month = null; monthMenu = false })
                        months.forEach { m -> DropdownMenuItem(text = { Text(ReportBuilder.monthLabel(m)) }, onClick = { month = m; monthMenu = false }) }
                    }
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterPill("All types", Color(0xFF14203C), type == null) { type = null }
                Stream.entries.forEach { st -> FilterPill(st.title, st.color(), type == st) { type = st } }
            }

            Card(colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (checking) Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp))
                        Text("Checking Google Drive…", fontSize = 13.sp)
                    }
                    Text(listOfNotNull(year?.toString(), month?.let { ReportBuilder.monthLabel(it) }, type?.title)
                        .ifEmpty { listOf("Everything") }.joinToString(" · "), color = Color.Gray)
                    Text("${safe.size} receipt${if (safe.size == 1) "" else "s"} · ${sizeText(safeBytes)}",
                        fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text("can be removed from this phone", color = Color.DarkGray)
                    if (kept > 0) Text("$kept not yet confirmed in Drive – kept", color = WarnFg, fontSize = 13.sp)
                }
            }
            Button(onClick = { confirm = true }, enabled = safe.isNotEmpty() && !checking,
                modifier = Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828))) {
                Text("Delete phone copies (${sizeText(safeBytes)})", fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(6.dp))
            Text("Downloaded for viewing: ${sizeText(cache)}", fontWeight = FontWeight.SemiBold)
            Text("Receipts and cards you opened from Drive are kept for a while (up to 50 MB) so they open faster.",
                fontSize = 13.sp, color = Color.DarkGray)
            OutlinedButton(onClick = { store.clearViewCache(); cache = 0; toast(ctx, "Cleared") }, enabled = cache > 0,
                modifier = Modifier.fillMaxWidth()) { Text("Clear downloaded copies") }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Delete ${safe.size} phone copies?") },
        text = { Text("This frees ${sizeText(safeBytes)}. The receipts stay in Google Drive and in your list.") },
        confirmButton = { TextButton(onClick = {
            confirm = false
            scope.launch {
                val (n, b) = withContext(Dispatchers.IO) { store.freeUp(safe) }
                reload(); toast(ctx, "Removed $n phone copies · freed ${sizeText(b)}")
            }
        }) { Text("Delete", color = Color.Red) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}

// ------------------------------------------------------------------ App update (in Settings)

@Composable
fun UpdateSection(store: Store) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf<DriveClient.AppInfo?>(null) }
    var progress by remember { mutableStateOf<Float?>(null) }
    val apk = remember { File(ctx.cacheDir, "update/CorpV3-Receipts-update.apk") }

    fun install() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ctx.packageManager.canRequestPackageInstalls()) {
            toast(ctx, "Allow CorpV3 Receipts to install updates, then tap Install again.")
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName)))
            return
        }
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uriFor(ctx, apk), "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try { ctx.startActivity(i) } catch (e: Exception) { toast(ctx, "Couldn't start the installer: ${e.message}") }
    }

    Spacer(Modifier.height(8.dp))
    Text("App update", fontWeight = FontWeight.Bold)
    Text("Installed: v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", color = Color.DarkGray)
    val newer = info?.takeIf { it.code > BuildConfig.VERSION_CODE }
    when {
        progress != null -> {
            LinearProgressIndicator(progress = { progress ?: 0f }, modifier = Modifier.fillMaxWidth())
            Text("Downloading… ${((progress ?: 0f) * 100).toInt()}%", fontSize = 13.sp)
        }
        newer != null -> Button(onClick = {
            progress = 0f
            scope.launch {
                val err = withContext(Dispatchers.IO) {
                    runCatching { DriveClient.downloadShared(newer.id, apk, newer.size) { p -> scope.launch { progress = p } } }
                        .exceptionOrNull()?.message
                }
                progress = null
                if (err == null) install()
                else status = "❌ $err. You can also open Google Drive › CorpV3 Receipts › App and tap the file."
            }
        }, modifier = Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = OkGreen)) {
            Text("⬇️  Upgrade to v${newer.version} (${sizeText(newer.size)})", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        else -> OutlinedButton(onClick = {
            if (!store.driveConfigured) { toast(ctx, "Connect Google Drive first"); return@OutlinedButton }
            status = "Checking…"
            scope.launch {
                val res = withContext(Dispatchers.IO) { runCatching { DriveClient(store.driveUrl, store.driveKey).appInfo() } }
                res.onSuccess { i ->
                    info = i
                    status = when {
                        i == null -> "No app file in Drive › CorpV3 Receipts › App yet."
                        i.code > BuildConfig.VERSION_CODE -> "New version v${i.version} is ready."
                        else -> "✅ You have the latest version."
                    }
                }.onFailure { status = "❌ ${it.message}" }
            }
        }, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(14.dp)) {
            Text("🔄  Check for upgrade", fontSize = 16.sp)
        }
    }
    if (apk.exists() && newer != null && progress == null && apk.length() == newer.size) {
        TextButton(onClick = { install() }) { Text("Install the downloaded update") }
    }
    status?.let { Text(it, fontSize = 14.sp) }
}
