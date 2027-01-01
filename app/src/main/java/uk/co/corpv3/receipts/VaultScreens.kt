package uk.co.corpv3.receipts

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

val VaultInk = Color(0xFF1B1F3B)
val VaultGold = Color(0xFFC99A2E)

private sealed class VPage {
    object Loading : VPage()
    object Setup : VPage()
    data class Codes(val family: String, val recovery: String) : VPage()
    object Pair : VPage()
    object Profiles : VPage()
    object AddProfile : VPage()
    data class Unlock(val p: VaultProfile) : VPage()
    object Entries : VPage()
    data class Edit(val e: VaultEntry?) : VPage()
    data class View(val e: VaultEntry) : VPage()
    object Admin : VPage()
    object ChangePin : VPage()
    object RecoverAdmin : VPage()
}

/** Whole vault, shown from the home screen. Screenshots are blocked and it locks when the app is left. */
@Composable
fun VaultRoot(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val activity = ctx as FragmentActivity
    val scope = rememberCoroutineScope()
    val repo = remember { VaultRepo(ctx) }
    var meta by remember { mutableStateOf(repo.meta()) }
    var page by remember { mutableStateOf<VPage>(VPage.Loading) }
    var session by remember { mutableStateOf<Pair<VaultProfile, ByteArray>?>(null) }
    var lastTouch by remember { mutableStateOf(System.currentTimeMillis()) }

    fun route() {
        meta = repo.meta()
        page = when {
            meta == null -> VPage.Setup
            !repo.paired -> VPage.Pair
            else -> VPage.Profiles
        }
    }
    fun lock() { session = null; if (page !is VPage.Setup && page !is VPage.Pair && page !is VPage.Codes) route() }
    fun syncNow(after: () -> Unit = {}) = scope.launch {
        withContext(Dispatchers.IO) { repo.sync(session) }
        meta = repo.meta(); after()
    }

    // No screenshots / no preview in recent apps while the vault is open
    DisposableEffect(Unit) {
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    // Lock when the app goes to the background
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) lock() }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    // Lock after 3 minutes without a tap
    LaunchedEffect(session) {
        while (session != null) {
            delay(15_000)
            if (System.currentTimeMillis() - lastTouch > 180_000) { lock(); toast(ctx, "Vault locked") }
        }
    }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { repo.sync() }; route() }

    BackHandler {
        lastTouch = System.currentTimeMillis()
        page = when (page) {
            is VPage.Edit, is VPage.View, VPage.Admin, VPage.ChangePin -> VPage.Entries
            VPage.Entries -> { session = null; VPage.Profiles }
            is VPage.Unlock, VPage.AddProfile, VPage.RecoverAdmin -> VPage.Profiles
            else -> { onBack(); page }
        }
    }

    Box(Modifier.fillMaxSize()) {
        when (val p = page) {
            VPage.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            VPage.Setup -> SetupPage(onBack) { name, pin ->
                scope.launch {
                    val c = withContext(Dispatchers.Default) { repo.create(name, pin) }
                    meta = repo.meta(); session = c.admin to c.vk
                    page = VPage.Codes(c.familyCode, c.recoveryCode)
                    withContext(Dispatchers.IO) { repo.sync(session) }
                }
            }
            is VPage.Codes -> CodesPage(p.family, p.recovery) { page = VPage.Entries }
            VPage.Pair -> PairPage(meta!!, onBack) { code -> repo.setFamilyCode(code); route() }
            VPage.Profiles -> ProfilesPage(meta!!, onBack,
                onOpen = { page = VPage.Unlock(it) }, onAdd = { page = VPage.AddProfile },
                onRefresh = { syncNow { route() } })
            VPage.AddProfile -> AddProfilePage(onCancel = { page = VPage.Profiles }) { name, pin ->
                scope.launch {
                    val res = withContext(Dispatchers.Default) { repo.addProfile(name, pin) }
                    session = res; meta = repo.meta(); page = VPage.Entries
                    toast(ctx, "Profile ${res.first.name} created")
                    withContext(Dispatchers.IO) { repo.sync(session) }
                }
            }
            is VPage.Unlock -> UnlockPage(p.p, repo, activity,
                onCancel = { page = VPage.Profiles },
                onForgot = { if (p.p.admin) page = VPage.RecoverAdmin },
                onUnlocked = { vk ->
                    session = p.p to vk; lastTouch = System.currentTimeMillis(); page = VPage.Entries; syncNow()
                })
            VPage.RecoverAdmin -> RecoverAdminPage(meta!!, repo, onCancel = { page = VPage.Profiles }) { vk, profile ->
                session = profile to vk; meta = repo.meta(); page = VPage.Entries; syncNow()
                toast(ctx, "New passcode set")
            }
            VPage.Entries -> session?.let { s ->
                EntriesPage(s, repo, activity, onTouch = { lastTouch = System.currentTimeMillis() },
                    onLock = { lock() }, onAdd = { page = VPage.Edit(null) }, onOpen = { page = VPage.View(it) },
                    onAdmin = { page = VPage.Admin }, onChangePin = { page = VPage.ChangePin },
                    onSync = { syncNow() })
            } ?: run { route() }
            is VPage.View -> session?.let { s ->
                ViewEntryPage(p.e, onBack = { page = VPage.Entries }, onEdit = { page = VPage.Edit(p.e) },
                    onDelete = { repo.remove(s.first.id, s.second, p.e); page = VPage.Entries; syncNow() })
            } ?: run { route() }
            is VPage.Edit -> session?.let { s ->
                EditEntryPage(p.e, repo.entries(s.first.id, s.second).filter { !it.deleted },
                    onOpenExisting = { page = VPage.View(it) },
                    onCancel = { page = if (p.e == null) VPage.Entries else VPage.View(p.e) }) { e ->
                    repo.upsert(s.first.id, s.second, e); page = VPage.View(e); syncNow()
                }
            } ?: run { route() }
            VPage.ChangePin -> session?.let { s ->
                SetPinPage("New passcode for ${s.first.name}", onCancel = { page = VPage.Entries }) { pin ->
                    scope.launch {
                        val m = repo.meta()!!
                        val np = withContext(Dispatchers.Default) { m.setPin(s.first, s.second, pin, repo.familyCode()!!) }
                        repo.updateProfile(np); session = np to s.second; meta = repo.meta()
                        page = VPage.Entries; toast(ctx, "Passcode changed"); syncNow()
                    }
                }
            } ?: run { route() }
            VPage.Admin -> session?.let { s ->
                AdminPage(meta!!, s, repo, onBack = { page = VPage.Entries }, onChanged = { meta = repo.meta(); syncNow() },
                    onNoLongerAdmin = { me -> session = me to s.second; meta = repo.meta(); page = VPage.Entries; syncNow() })
            } ?: run { route() }
        }
    }
}

// ------------------------------------------------------------------ building blocks

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VaultScaffold(title: String, onBack: (() -> Unit)?, actions: @Composable RowScope.() -> Unit = {},
                          fab: @Composable () -> Unit = {}, content: @Composable (PaddingValues) -> Unit) {
    Scaffold(topBar = {
        TopAppBar(title = { Text(title, fontWeight = FontWeight.Bold) },
            navigationIcon = { if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") } },
            actions = actions,
            colors = TopAppBarDefaults.topAppBarColors(containerColor = VaultInk, titleContentColor = Color.White,
                navigationIconContentColor = Color.White, actionIconContentColor = Color.White))
    }, floatingActionButton = fab, content = content)
}

/** 6-digit passcode pad. */
@Composable
private fun PinPad(title: String, subtitle: String?, error: String?, enabled: Boolean = true,
                   showBio: Boolean = false, onBio: () -> Unit = {}, onDone: (String) -> Unit) {
    var pin by remember(title) { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        subtitle?.let { Text(it, color = Color.Gray, textAlign = TextAlign.Center) }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            repeat(6) { i ->
                Box(Modifier.size(16.dp).clip(CircleShape).background(if (i < pin.length) VaultInk else Color(0xFFD7D9E0)))
            }
        }
        Text(error ?: " ", color = Color(0xFFC62828), fontSize = 14.sp, textAlign = TextAlign.Center)
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", if (showBio) "👆" else "", "0", "⌫")
        keys.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                row.forEach { k ->
                    Box(Modifier.size(74.dp).clip(CircleShape)
                        .background(if (k.isEmpty()) Color.Transparent else Color(0xFFF0F1F6))
                        .clickable(enabled = enabled && k.isNotEmpty()) {
                            when (k) {
                                "⌫" -> pin = pin.dropLast(1)
                                "👆" -> onBio()
                                else -> if (pin.length < 6) {
                                    pin += k
                                    if (pin.length == 6) { val done = pin; pin = ""; onDone(done) }
                                }
                            }
                        }, contentAlignment = Alignment.Center) {
                        Text(k, fontSize = if (k.length == 1 && k[0].isDigit()) 28.sp else 24.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}

/** Enter a new 6-digit passcode twice. */
@Composable
private fun SetPinPage(title: String, onCancel: () -> Unit, onDone: (String) -> Unit) {
    var first by remember { mutableStateOf<String?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    VaultScaffold(title, onCancel) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState())) {
            PinPad(if (first == null) "Choose a 6-digit passcode" else "Enter it again to confirm",
                if (first == null) "Avoid 123456, birthdays or repeating digits" else null, err) { pin ->
                when {
                    first == null && (pin.toSet().size == 1 || pin in listOf("123456", "654321", "012345", "123123")) ->
                        err = "Too easy to guess – pick another"
                    first == null -> { first = pin; err = null }
                    pin == first -> onDone(pin)
                    else -> { first = null; err = "They didn't match – start again" }
                }
            }
        }
    }
}

@Composable
private fun InfoBox(text: String, color: Color = VaultInk) {
    Text(text, fontSize = 14.sp, color = color, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
        .background(color.copy(alpha = 0.08f)).padding(12.dp))
}

// ------------------------------------------------------------------ setup & pairing

@Composable
private fun SetupPage(onBack: () -> Unit, onCreate: (String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var choosingPin by remember { mutableStateOf(false) }
    if (choosingPin) { SetPinPage("Your passcode", onCancel = { choosingPin = false }) { onCreate(name, it) }; return }
    VaultScaffold("Set up the vault", onBack) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("🔐", fontSize = 48.sp)
            Text("You'll be the admin", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            InfoBox("• Each person gets their own profile and passcode – they can't see each other's passwords.\n" +
                "• As admin you can reset a forgotten passcode for another profile, and their passwords are kept.\n" +
                "• Everything is encrypted on the phone before it's saved or synced to Google Drive.")
            OutlinedTextField(name, { name = it }, label = { Text("Your profile name") }, singleLine = true,
                modifier = Modifier.fillMaxWidth(), placeholder = { Text("e.g. Shadrach") })
            Button(onClick = { choosingPin = true }, enabled = name.isNotBlank(), modifier = Modifier.fillMaxWidth().height(54.dp),
                shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = VaultInk)) {
                Text("Next: choose passcode", fontSize = 16.sp)
            }
        }
    }
}

@Composable
private fun CodeCard(title: String, code: String, note: String) {
    Card(colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, fontWeight = FontWeight.Bold)
            Text(code, fontFamily = FontFamily.Monospace, fontSize = 19.sp, fontWeight = FontWeight.Bold, color = VaultInk)
            Text(note, fontSize = 13.sp, color = Color.DarkGray)
        }
    }
}

@Composable
private fun CodesPage(family: String, recovery: String, onDone: () -> Unit) {
    var ok by remember { mutableStateOf(false) }
    VaultScaffold("Write these down", null) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            InfoBox("Write both codes on paper and keep them somewhere safe at home. They are shown only now " +
                "(the pairing code can be shown again in Admin tools). Don't save them in a note or photo on your phone.", WarnFg)
            CodeCard("Pairing code", family, "Type this once on Doris's phone (Vault → Pair this phone). It never goes to Google Drive – " +
                "without it, the vault copy in Drive can't be opened even with a passcode.")
            CodeCard("Admin recovery code", recovery, "Only if YOU forget your own passcode: Vault → your profile → Forgot passcode.")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(ok, { ok = it }); Text("I've written both codes down")
            }
            Button(onClick = onDone, enabled = ok, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = VaultInk)) { Text("Open my vault", fontSize = 16.sp) }
        }
    }
}

@Composable
private fun PairPage(meta: VaultMeta, onBack: () -> Unit, onPaired: (String) -> Unit) {
    var code by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    VaultScaffold("Pair this phone", onBack) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("🔗", fontSize = 44.sp)
            Text("Enter the pairing code", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            InfoBox("The admin wrote down a 24-letter pairing code when the vault was set up (it's also in Admin tools). " +
                "You only need to type it once on this phone.")
            OutlinedTextField(code, { code = it.uppercase(); err = null }, label = { Text("Pairing code") }, singleLine = true,
                placeholder = { Text("XXXX-XXXX-XXXX-XXXX-XXXX-XXXX") }, isError = err != null,
                supportingText = { err?.let { Text(it) } }, modifier = Modifier.fillMaxWidth(),
                textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace))
            Button(onClick = {
                checking = true
                scope.launch {
                    val good = withContext(Dispatchers.Default) { meta.checkFamilyCode(code) }
                    checking = false
                    if (good) onPaired(code) else err = "That code isn't right – check each letter"
                }
            }, enabled = VaultCrypto.normalizeCode(code).length == 24 && !checking, modifier = Modifier.fillMaxWidth().height(54.dp),
                shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = VaultInk)) {
                Text(if (checking) "Checking…" else "Pair", fontSize = 16.sp)
            }
        }
    }
}

// ------------------------------------------------------------------ profiles & unlock

@Composable
private fun ProfilesPage(meta: VaultMeta, onBack: () -> Unit, onOpen: (VaultProfile) -> Unit, onAdd: () -> Unit, onRefresh: () -> Unit) {
    VaultScaffold("🔐 Vault", onBack, actions = { TextButton(onClick = onRefresh) { Text("⟳", color = Color.White, fontSize = 22.sp) } }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Choose your profile", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            meta.live.sortedWith(compareBy({ !it.admin }, { it.name.lowercase() })).forEach { p ->
                Card(Modifier.fillMaxWidth().clickable { onOpen(p) }, colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(48.dp).clip(CircleShape).background(if (p.admin) VaultGold else VaultInk), contentAlignment = Alignment.Center) {
                            Text(p.name.take(1).uppercase(), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                            Text(if (p.admin) "Admin" else "Profile", color = Color.Gray, fontSize = 13.sp)
                        }
                        Icon(Icons.Default.Lock, null, tint = Color.Gray)
                    }
                }
            }
            OutlinedButton(onClick = onAdd, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(14.dp)) {
                Text("➕  Add a profile")
            }
            InfoBox("Each profile has its own passcode. Nobody else can see a profile's passwords – the admin can only reset a " +
                "forgotten passcode.")
        }
    }
}

@Composable
private fun AddProfilePage(onCancel: () -> Unit, onCreate: (String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var pinStep by remember { mutableStateOf(false) }
    if (pinStep) { SetPinPage("Passcode for $name", onCancel = { pinStep = false }) { onCreate(name, it) }; return }
    VaultScaffold("New profile", onCancel) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("e.g. Doris") })
            InfoBox("The person this profile is for should choose the passcode themselves on the next screen.")
            Button(onClick = { pinStep = true }, enabled = name.isNotBlank(), modifier = Modifier.fillMaxWidth().height(54.dp),
                shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = VaultInk)) { Text("Next") }
        }
    }
}

@Composable
private fun UnlockPage(p: VaultProfile, repo: VaultRepo, activity: FragmentActivity, onCancel: () -> Unit,
                       onForgot: () -> Unit, onUnlocked: (ByteArray) -> Unit) {
    val scope = rememberCoroutineScope()
    var err by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var lockMs by remember { mutableStateOf(repo.lockedForMs(p.id)) }
    var forgotInfo by remember { mutableStateOf(false) }
    val bio = VaultBio.enabled(activity, p.id)
    fun tryBio() = VaultBio.unlock(activity, p.id) { vk ->
        if (vk != null) { repo.recordSuccess(p.id); onUnlocked(vk) }
    }
    LaunchedEffect(Unit) { if (bio && lockMs == 0L) tryBio() }
    LaunchedEffect(lockMs) { while (lockMs > 0) { delay(1000); lockMs = repo.lockedForMs(p.id) } }

    VaultScaffold(p.name, onCancel) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            PinPad("Enter passcode", if (busy) "Checking…" else null,
                if (lockMs > 0) "Too many tries – wait ${lockMs / 1000 + 1} s" else err,
                enabled = !busy && lockMs == 0L, showBio = bio, onBio = { tryBio() }) { pin ->
                busy = true
                scope.launch {
                    val m = repo.meta()
                    val vk = withContext(Dispatchers.Default) { m?.unlock(m.live.first { it.id == p.id }, pin, repo.familyCode() ?: "") }
                    busy = false
                    if (vk != null) { repo.recordSuccess(p.id); onUnlocked(vk) }
                    else {
                        repo.recordFail(p.id); lockMs = repo.lockedForMs(p.id)
                        err = "Wrong passcode" + (repo.triesLeft(p.id).takeIf { it in 1..4 }?.let { " – $it tries before a wait" } ?: "")
                    }
                }
            }
            TextButton(onClick = { if (p.admin) onForgot() else forgotInfo = true }) { Text("Forgot passcode?") }
        }
    }
    if (forgotInfo) AlertDialog(onDismissRequest = { forgotInfo = false }, title = { Text("Forgot passcode") },
        text = { Text("Ask the admin to open their own profile → ⋮ → Admin tools → Reset passcode for ${p.name}. Your passwords are kept.") },
        confirmButton = { TextButton(onClick = { forgotInfo = false }) { Text("OK") } })
}

@Composable
private fun RecoverAdminPage(meta: VaultMeta, repo: VaultRepo, onCancel: () -> Unit, onDone: (ByteArray, VaultProfile) -> Unit) {
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var vk by remember { mutableStateOf<ByteArray?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    val admin = meta.live.first { it.admin }
    vk?.let { key ->
        SetPinPage("New passcode for ${admin.name}", onCancel) { pin ->
            scope.launch {
                val np = withContext(Dispatchers.Default) { meta.setPin(admin, key, pin, repo.familyCode()!!) }
                repo.updateProfile(np); repo.recordSuccess(np.id); onDone(key, np)
            }
        }
        return
    }
    VaultScaffold("Admin recovery", onCancel) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            InfoBox("Type the admin recovery code you wrote down when you set up the vault.")
            OutlinedTextField(code, { code = it.uppercase(); err = null }, label = { Text("Recovery code") }, singleLine = true,
                isError = err != null, supportingText = { err?.let { Text(it) } }, modifier = Modifier.fillMaxWidth(),
                textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace))
            Button(onClick = {
                scope.launch {
                    val k = withContext(Dispatchers.Default) { meta.recoverAdmin(code) }
                    if (k == null) err = "That recovery code isn't right" else vk = k
                }
            }, enabled = VaultCrypto.normalizeCode(code).length == 24, modifier = Modifier.fillMaxWidth().height(54.dp),
                shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = VaultInk)) { Text("Continue") }
        }
    }
}

// ------------------------------------------------------------------ passwords

@Composable
private fun EntriesPage(s: Pair<VaultProfile, ByteArray>, repo: VaultRepo, activity: FragmentActivity, onTouch: () -> Unit,
                        onLock: () -> Unit, onAdd: () -> Unit, onOpen: (VaultEntry) -> Unit, onAdmin: () -> Unit,
                        onChangePin: () -> Unit, onSync: () -> Unit) {
    val ctx = LocalContext.current
    val (p, vk) = s
    var all by remember { mutableStateOf(repo.entries(p.id, vk).filter { !it.deleted }) }
    LaunchedEffect(Unit) { while (true) { delay(2000); all = repo.entries(p.id, vk).filter { !it.deleted } } }
    var query by remember { mutableStateOf("") }
    var label by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var bioOn by remember { mutableStateOf(VaultBio.enabled(ctx, p.id)) }
    val q = query.trim().lowercase()
    val shown = all.filter { e ->
        (label == null || e.label == label) &&
            (q.isEmpty() || listOf(e.title, e.username, e.label, e.website, e.note).any { it.lowercase().contains(q) })
    }.sortedWith(compareBy({ it.label.lowercase() }, { it.title.lowercase() }))
    val labels = all.map { it.label }.distinct().sorted()

    VaultScaffold(p.name + if (p.admin) " · Admin" else "", null, actions = {
        IconButton(onClick = onLock) { Icon(Icons.Default.Lock, "Lock") }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("⟳  Sync now") }, onClick = { menu = false; onSync(); toast(ctx, "Syncing…") })
                DropdownMenuItem(text = { Text("🔢  Change passcode") }, onClick = { menu = false; onChangePin() })
                if (VaultBio.available(ctx)) DropdownMenuItem(
                    text = { Text(if (bioOn) "👆  Turn off fingerprint" else "👆  Turn on fingerprint") },
                    onClick = {
                        menu = false
                        if (bioOn) { VaultBio.disable(ctx, p.id); bioOn = false; toast(ctx, "Fingerprint unlock off") }
                        else VaultBio.enable(activity, p.id, vk) { ok -> bioOn = ok; toast(ctx, if (ok) "Fingerprint unlock on" else "Not turned on") }
                    })
                if (p.admin) DropdownMenuItem(text = { Text("🛡️  Admin tools") }, onClick = { menu = false; onAdmin() })
                DropdownMenuItem(text = { Text("🔒  Lock") }, onClick = { menu = false; onLock() })
            }
        }
    }, fab = {
        ExtendedFloatingActionButton(onClick = { onTouch(); onAdd() }, containerColor = VaultInk, contentColor = Color.White) {
            Text("➕  Add password", fontWeight = FontWeight.Bold)
        }
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            OutlinedTextField(query, { query = it; onTouch() }, singleLine = true, placeholder = { Text("🔍 Search") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), shape = RoundedCornerShape(24.dp))
            if (labels.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterPill("All (${all.size})", VaultInk, label == null) { label = null }
                labels.forEach { l -> FilterPill("${VaultEntry.icon(l)} $l", VaultInk, label == l) { label = l } }
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 10.dp, 16.dp, 90.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (all.isEmpty()) item {
                    Text("No passwords yet. Tap ➕ Add password – choose a label like Gmail or Facebook so you can find it later.",
                        color = Color.Gray)
                }
                items(shown, key = { it.id }) { e ->
                    Card(Modifier.fillMaxWidth().clickable { onTouch(); onOpen(e) },
                        colors = CardDefaults.cardColors(containerColor = Color.White)) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFFF0F1F6)), contentAlignment = Alignment.Center) {
                                Text(VaultEntry.icon(e.label), fontSize = 22.sp)
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(e.title.ifBlank { e.label }, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(e.username.ifBlank { e.label }, fontSize = 13.sp, color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            TextButton(onClick = { onTouch(); copySecret(ctx, "Password", e.password) }) { Text("Copy") }
                        }
                    }
                }
            }
        }
    }
}

/** Copies, marks it sensitive (hidden in the clipboard preview) and clears it after 30 seconds. */
fun copySecret(ctx: Context, what: String, value: String) {
    if (value.isEmpty()) return
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText(what, value)
    if (Build.VERSION.SDK_INT >= 24) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true)
        }
    }
    cm.setPrimaryClip(clip)
    toast(ctx, "$what copied – cleared in 30 s")
    Handler(Looper.getMainLooper()).postDelayed({
        try {
            if (cm.primaryClip?.getItemAt(0)?.text?.toString() == value) {
                if (Build.VERSION.SDK_INT >= 28) cm.clearPrimaryClip() else cm.setPrimaryClip(ClipData.newPlainText("", ""))
            }
        } catch (_: Exception) { }
    }, 30_000)
}

@Composable
private fun ViewEntryPage(e: VaultEntry, onBack: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    val ctx = LocalContext.current
    var show by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    VaultScaffold(e.title.ifBlank { e.label }, onBack) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(VaultEntry.icon(e.label), fontSize = 40.sp); Spacer(Modifier.width(12.dp))
                Column { Text(e.title.ifBlank { e.label }, fontSize = 22.sp, fontWeight = FontWeight.Bold); Text(e.label, color = Color.Gray) }
            }
            SecretRow("Username / email", e.username, false, {}) { copySecret(ctx, "Username", e.username) }
            SecretRow("Password", e.password, !show, { show = !show }) { copySecret(ctx, "Password", e.password) }
            if (e.website.isNotBlank()) Card(Modifier.fillMaxWidth().clickable {
                val u = if (e.website.startsWith("http")) e.website else "https://" + e.website
                try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } catch (_: Exception) { }
            }, colors = CardDefaults.cardColors(containerColor = Color.White)) {
                Column(Modifier.padding(14.dp)) { Text("Website", fontSize = 12.sp, color = Color.Gray); Text("🌐 " + e.website, color = ScanBlue) }
            }
            if (e.note.isNotBlank()) Card(colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) { Text("Note", fontSize = 12.sp, color = Color.Gray); Text(e.note) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onEdit, Modifier.weight(1f).height(50.dp)) { Text("✏️ Edit") }
                OutlinedButton(onClick = { confirm = true }, Modifier.weight(1f).height(50.dp)) { Text("🗑️ Delete", color = Color.Red) }
            }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Delete this password?") },
        text = { Text(e.title.ifBlank { e.label }) },
        confirmButton = { TextButton(onClick = { confirm = false; onDelete() }) { Text("Delete", color = Color.Red) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}

@Composable
private fun SecretRow(label: String, value: String, hidden: Boolean, onToggle: () -> Unit, onCopy: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, fontSize = 12.sp, color = Color.Gray)
                Text(if (hidden) "•".repeat(value.length.coerceIn(8, 16)) else value.ifBlank { "—" },
                    fontSize = 17.sp, fontFamily = if (label == "Password") FontFamily.Monospace else FontFamily.Default)
            }
            if (label == "Password") TextButton(onClick = onToggle) { Text(if (hidden) "Show" else "Hide") }
            TextButton(onClick = onCopy, enabled = value.isNotBlank()) { Text("Copy") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditEntryPage(e: VaultEntry?, existing: List<VaultEntry>, onOpenExisting: (VaultEntry) -> Unit,
                          onCancel: () -> Unit, onSave: (VaultEntry) -> Unit) {
    val usedLabels = existing.map { it.label }
    var label by remember { mutableStateOf(e?.label ?: "Gmail") }
    var title by remember { mutableStateOf(e?.title ?: "") }
    var username by remember { mutableStateOf(e?.username ?: "") }
    var password by remember { mutableStateOf(e?.password ?: "") }
    var website by remember { mutableStateOf(e?.website ?: "") }
    var note by remember { mutableStateOf(e?.note ?: "") }
    var show by remember { mutableStateOf(e == null) }
    var custom by remember { mutableStateOf(false) }
    var customText by remember { mutableStateOf("") }
    val labels = (VaultEntry.LABELS.map { it.first } + usedLabels).distinct()
    VaultScaffold(if (e == null) "Add password" else "Edit password", onCancel) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("App / label – tap one", fontSize = 13.sp, color = Color.Gray)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                labels.forEach { l -> FilterPill("${VaultEntry.icon(l)} $l", VaultInk, l == label) { label = l } }
                FilterPill("+ Other app", OkGreen, false) { custom = true }
            }
            OutlinedTextField(title, { title = it }, label = { Text("Name (optional)") }, singleLine = true,
                placeholder = { Text("e.g. $label – personal") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(username, { username = it }, label = { Text("Username / email") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(password, { password = it }, label = { Text("Password") }, singleLine = true,
                visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                trailingIcon = { TextButton(onClick = { show = !show }) { Text(if (show) "Hide" else "Show") } },
                modifier = Modifier.fillMaxWidth(), textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace))
            TextButton(onClick = { password = VaultBlob.generate(16); show = true }) { Text("🎲  Make a strong password") }
            OutlinedTextField(website, { website = it }, label = { Text("Website (optional)") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(note, { note = it }, label = { Text("Note (optional)") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
            val dupes = Duplicates.passwords(existing, label, title.ifBlank { label }, username, e?.id)
            if (dupes.isNotEmpty()) DuplicateBox("Already saved",
                dupes.take(3).map { x -> "${VaultEntry.icon(x.label)} ${x.title} · ${x.username.ifBlank { "no username" }}" },
                "Open it to change the password, or save this as a second entry anyway.") {
                OutlinedButton(onClick = { onOpenExisting(dupes.first()) }, modifier = Modifier.fillMaxWidth()) { Text("Open existing") }
            }
            Button(onClick = {
                onSave(VaultEntry(e?.id ?: VaultCrypto.newId(), label, title.trim().ifBlank { label }, username.trim(), password,
                    website.trim(), note.trim()))
            }, enabled = password.isNotEmpty() || username.isNotBlank(), modifier = Modifier.fillMaxWidth().height(56.dp),
                shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = VaultInk)) {
                Text(if (dupes.isNotEmpty()) "Save anyway" else "✔  Save", fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
    if (custom) AlertDialog(onDismissRequest = { custom = false }, title = { Text("Other app / label") },
        text = { OutlinedTextField(customText, { customText = it }, singleLine = true, placeholder = { Text("e.g. Tesco, EE, HMRC") }) },
        confirmButton = { TextButton(onClick = { label = customText.trim(); custom = false; customText = "" },
            enabled = customText.isNotBlank()) { Text("Use") } },
        dismissButton = { TextButton(onClick = { custom = false }) { Text("Cancel") } })
}

// ------------------------------------------------------------------ admin

@Composable
private fun AdminPage(meta: VaultMeta, s: Pair<VaultProfile, ByteArray>, repo: VaultRepo, onBack: () -> Unit, onChanged: () -> Unit,
                      onNoLongerAdmin: (VaultProfile) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var resetFor by remember { mutableStateOf<VaultProfile?>(null) }
    var deleteFor by remember { mutableStateOf<VaultProfile?>(null) }
    var showCode by remember { mutableStateOf(false) }
    var makeAdmin by remember { mutableStateOf<VaultProfile?>(null) }
    var handedOver by remember { mutableStateOf<Pair<VaultProfile, String>?>(null) }
    handedOver?.let { (target, code) ->
        VaultScaffold("${target.name} is now admin", null) { pad ->
            Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                InfoBox("${target.name} should write this new admin recovery code on paper now. It's shown only once. " +
                    "The old recovery code no longer works.", WarnFg)
                CodeCard("${target.name}'s admin recovery code", code, "Only needed if ${target.name} forgets their own passcode.")
                Button(onClick = { onNoLongerAdmin(repo.meta()!!.live.first { it.id == s.first.id }) }, modifier = Modifier.fillMaxWidth().height(54.dp),
                    shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = VaultInk)) {
                    Text("Written down – done", fontSize = 16.sp)
                }
            }
        }
        return
    }
    resetFor?.let { target ->
        SetPinPage("New passcode for ${target.name}", onCancel = { resetFor = null }) { pin ->
            scope.launch {
                val res = withContext(Dispatchers.Default) {
                    runCatching {
                        val vk = meta.adminRecover(s.second, target)
                        meta.setPin(target, vk, pin, repo.familyCode()!!)
                    }
                }
                res.onSuccess { repo.updateProfile(it); repo.recordSuccess(it.id); onChanged(); toast(ctx, "${target.name}'s passcode was reset – passwords kept") }
                    .onFailure { toast(ctx, "Couldn't reset: ${it.message}") }
                resetFor = null
            }
        }
        return
    }
    VaultScaffold("Admin tools", onBack) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Profiles", fontWeight = FontWeight.Bold)
            meta.live.filter { !it.admin }.forEach { p ->
                Card(colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(p.name, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton(onClick = { resetFor = p }, Modifier.weight(1f)) { Text("Reset passcode") }
                            OutlinedButton(onClick = { deleteFor = p }, Modifier.weight(1f)) { Text("Delete", color = Color.Red) }
                        }
                        OutlinedButton(onClick = { makeAdmin = p }, Modifier.fillMaxWidth()) { Text("👑  Make ${p.name} the admin") }
                    }
                }
            }
            if (meta.live.none { !it.admin }) Text("No other profiles yet.", color = Color.Gray)
            InfoBox("Resetting gives the profile a new passcode; their saved passwords stay. The person can then change it " +
                "themselves (⋮ → Change passcode).")
            Text("Pairing code", fontWeight = FontWeight.Bold)
            if (showCode) CodeCard("Pairing code", formatCode(repo.familyCode() ?: ""), "Type this once on a new phone: Vault → Pair this phone.")
            else OutlinedButton(onClick = { showCode = true }, Modifier.fillMaxWidth()) { Text("Show pairing code") }
        }
    }
    makeAdmin?.let { p ->
        AlertDialog(onDismissRequest = { makeAdmin = null }, title = { Text("Make ${p.name} the admin?") },
            text = { Text("${p.name} will be able to reset passcodes and will get a new recovery code. " +
                "You become a normal profile (${p.name} can reset your passcode). Nobody's passwords change.") },
            confirmButton = { TextButton(onClick = {
                makeAdmin = null
                scope.launch {
                    val res = withContext(Dispatchers.Default) { runCatching { meta.transferAdmin(s.second, p) } }
                    res.onSuccess { t -> repo.saveMeta(t.meta); handedOver = p to t.recoveryCode }
                        .onFailure { toast(ctx, "Couldn't change admin: ${it.message}") }
                }
            }) { Text("Make admin") } },
            dismissButton = { TextButton(onClick = { makeAdmin = null }) { Text("Cancel") } })
    }
    deleteFor?.let { p ->
        AlertDialog(onDismissRequest = { deleteFor = null }, title = { Text("Delete ${p.name}'s profile?") },
            text = { Text("All passwords saved in this profile are deleted on both phones. This can't be undone.") },
            confirmButton = { TextButton(onClick = { repo.deleteProfile(p); deleteFor = null; onChanged(); toast(ctx, "Deleted") }) {
                Text("Delete", color = Color.Red) } },
            dismissButton = { TextButton(onClick = { deleteFor = null }) { Text("Cancel") } })
    }
}

private fun formatCode(c: String) = c.chunked(4).joinToString("-")
