package dev.myclient.app

import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.myclient.core.Module
import dev.myclient.core.Setting
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {

    /** Bumped whenever a key is made or removed so the owner's key list redraws. */
    private var keysRev by mutableStateOf(0)

    /** Bumped when the app comes back to the front (e.g. from the "All files access" screen) so the backup card updates. */
    private var backupRev by mutableStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UiTheme.init(this)
        applyScreenPrivacy()
        Host.init(this)
        Online.start(this)
        if (Host.account == null) {
            thread { SessionStore.load(this@MainActivity, Host.accountFile)?.let { acc -> runOnUiThread { Host.account = acc } } }
        }
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        setContent { AppRoot() }
    }

    override fun onResume() {
        super.onResume()
        applyScreenPrivacy()
        backupRev++
        // storage access may have just been granted: restore from / mirror to /sdcard/jcamptyz
        if (ConfigStore.hasAccess(this)) ConfigStore.schedule(this)
    }

    override fun onStop() {
        super.onStop()
        Host.save()
    }

    private fun applyScreenPrivacy() {
        if (UiTheme.hideScreenSharing) {
            window.setFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE, android.view.WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun startOverlay() {
        if (!Host.keyless && !License.isValid(this)) { Host.addLog("Enter a valid key first."); return }
        if (!Settings.canDrawOverlays(this)) {
            Host.addLog("Allow 'Display over other apps' for Onyx Client, then tap Show Onyx Client menu again.")
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        startForegroundService(Intent(this, OverlayService::class.java))
    }

    private fun stopOverlay() {
        stopService(Intent(this, OverlayService::class.java))
    }

    private fun signIn() {
        thread {
            try {
                val acc = SessionStore.login(this@MainActivity, Host.accountFile) { url, code ->
                    Host.addLog("Open $url and enter code $code")
                    runOnUiThread { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
                runOnUiThread { Host.account = acc }
                Host.addLog("Signed in as ${acc.mcChain.displayName}")
            } catch (t: Throwable) {
                Host.addLog("Sign-in failed: ${t.message}")
            }
        }
    }

    // ------------------------------------------------------------------ theme

    @Composable
    private fun AppRoot() {
        val ver = UiTheme.version   // read so the whole app recolors when the theme changes
        val accent = Color(UiTheme.accent)
        val bg = Color(UiTheme.panelBg or 0xFF000000.toInt())
        MaterialTheme(
            colorScheme = darkColorScheme(
                primary = accent,
                onPrimary = if (accent.luminance() > 0.5f) Color.Black else Color.White,
                secondary = accent,
                background = bg,
                surface = bg,
                onBackground = Color(UiTheme.textColor),
                onSurface = Color(UiTheme.textColor),
                surfaceVariant = Color(UiTheme.cardBg),
                onSurfaceVariant = Color(UiTheme.dimColor)
            )
        ) {
            Surface(Modifier.fillMaxSize(), color = bg) {
                Box(Modifier.fillMaxSize()) {
                    if (UiTheme.appFx) {
                        AndroidView(factory = { SnowView(it, SnowView.APP) }, modifier = Modifier.fillMaxSize())
                    }
                    var unlocked by remember { mutableStateOf(License.isValid(this@MainActivity)) }
                    LaunchedEffect(unlocked) {
                        while (unlocked) {
                            kotlinx.coroutines.delay(2000)
                            if (!Host.keyless && !License.isValid(this@MainActivity)) unlocked = false
                        }
                    }
                    if (unlocked) Screen(onRemoveKey = { License.clear(this@MainActivity); Host.keyless = false; unlocked = false })
                    else KeyScreen(onOfficial = { Host.keyless = true; Host.setOfficial(true); unlocked = true }) {
                        Host.keyless = false; Host.setOfficial(false); unlocked = true
                    }
                }
            }
        }
    }

    @Composable
    private fun cardColors() = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)

    // ------------------------------------------------------------------ main screen

    @Composable
    private fun Screen(onRemoveKey: () -> Unit = {}) {
        val ver = UiTheme.version
        var host by remember { mutableStateOf(UiTheme.serverHost()) }
        var port by remember { mutableStateOf(UiTheme.serverPort()) }
        var running by remember { mutableStateOf(Host.relay.running) }
        val account = Host.account
        val owner = License.isOwner(this@MainActivity)
        var page by remember { mutableStateOf(0) }
        val tabs = listOf("\\u25B6" to "Play", "\\u25D0" to "Look", "\\u25A6" to "Library") +
            (if (owner) listOf("\\u26BF" to "Keys") else emptyList())
        val dim = MaterialTheme.colorScheme.onSurfaceVariant
        val accent = MaterialTheme.colorScheme.primary
        val surface = MaterialTheme.colorScheme.surfaceVariant

        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            // ONYX header
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    Modifier.size(46.dp).background(accent.copy(alpha = 0.16f), RoundedCornerShape(16.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    androidx.compose.foundation.Image(
                        androidx.compose.ui.res.painterResource(R.drawable.ic_logo), null,
                        Modifier.size(34.dp)
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text("ONYX CLIENT", style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.ExtraBold, letterSpacing = androidx.compose.ui.unit.sp(1.2f),
                        color = if (UiTheme.animated) rgbColor() else MaterialTheme.colorScheme.onSurface)
                    Text("BEDROCK • MOBILE", style = MaterialTheme.typography.labelSmall,
                        color = dim, letterSpacing = androidx.compose.ui.unit.sp(1.4f))
                }
                Row(
                    Modifier.background(if (running) accent.copy(alpha = 0.16f) else surface,
                        RoundedCornerShape(50)).padding(horizontal = 13.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Box(Modifier.size(8.dp).background(if (running) accent else dim, RoundedCornerShape(50)))
                    Text(if (running) "RUNNING" else "STOPPED",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (running) accent else dim)
                }
            }

            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                when (page) {
                    0 -> {
                        item {
                            Card(
                                Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(26.dp),
                                colors = cardColors()
                            ) {
                                Column(
                                    Modifier.padding(20.dp),
                                    verticalArrangement = Arrangement.spacedBy(14.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text("RELAY CONTROL", style = MaterialTheme.typography.labelMedium,
                                                color = accent, fontWeight = FontWeight.Bold,
                                                letterSpacing = androidx.compose.ui.unit.sp(1.5f))
                                            Text("Connect to a server", style = MaterialTheme.typography.headlineSmall,
                                                fontWeight = FontWeight.Bold)
                                        }
                                        Text(if (running) "● LIVE" else "○ IDLE",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (running) accent else dim)
                                    }
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        OutlinedTextField(
                                            value = host, onValueChange = { host = it },
                                            label = { Text("Server address") },
                                            modifier = Modifier.weight(1f), singleLine = true,
                                            shape = RoundedCornerShape(16.dp)
                                        )
                                        OutlinedTextField(
                                            value = port, onValueChange = { port = it.filter(Char::isDigit).take(5) },
                                            label = { Text("Port") },
                                            modifier = Modifier.width(104.dp), singleLine = true,
                                            shape = RoundedCornerShape(16.dp)
                                        )
                                    }
                                    val doStart = { asOfficial: Boolean ->
                                        var h = host.trim()
                                        var pt = port
                                        if (h.count { it == ':' } == 1) {
                                            pt = h.substringAfter(':')
                                            h = h.substringBefore(':')
                                        }
                                        host = h
                                        port = pt
                                        UiTheme.saveServer(h, pt)
                                        UiTheme.rememberServer(h, pt)
                                        Host.setOfficial(asOfficial || Host.keyless)
                                        thread { Host.relay.start(19132, h, pt.trim().toIntOrNull() ?: 19132) }
                                        running = true
                                    }
                                    Button(
                                        modifier = Modifier.fillMaxWidth().height(58.dp),
                                        shape = RoundedCornerShape(18.dp),
                                        enabled = running || (account != null && host.isNotBlank()),
                                        onClick = {
                                            if (running) {
                                                Host.relay.stop()
                                                running = false
                                                return@Button
                                            }
                                            if (!Host.keyless && !License.isValid(this@MainActivity)) return@Button
                                            doStart(false)
                                        }
                                    ) {
                                        Text(if (running) "STOP RELAY" else if (Host.keyless) "CONNECT OFFICIAL" else "START RELAY",
                                            fontWeight = FontWeight.Bold, letterSpacing = androidx.compose.ui.unit.sp(1f))
                                    }
                                    if (!running && !Host.keyless) {
                                        OutlinedButton(
                                            modifier = Modifier.fillMaxWidth().height(50.dp),
                                            enabled = account != null && host.isNotBlank(),
                                            shape = RoundedCornerShape(16.dp),
                                            onClick = { if (License.isValid(this@MainActivity)) doStart(true) }
                                        ) { Text("Connect Official • FPS options only") }
                                    }
                                    Text("In Minecraft, add a server using this local address:",
                                        style = MaterialTheme.typography.bodySmall, color = dim)
                                    Row(
                                        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background,
                                            RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text("127.0.0.1", fontWeight = FontWeight.Bold)
                                            Text("Port 19132", style = MaterialTheme.typography.bodySmall, color = dim)
                                        }
                                        TextButton(onClick = { GenCopyLocal.copy(this@MainActivity, "127.0.0.1:19132") }) {
                                            Text("COPY")
                                        }
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        OutlinedButton(
                                            modifier = Modifier.weight(1f),
                                            shape = RoundedCornerShape(15.dp),
                                            onClick = { startOverlay() }
                                        ) { Text("SHOW MENU") }
                                        OutlinedButton(
                                            modifier = Modifier.weight(1f),
                                            shape = RoundedCornerShape(15.dp),
                                            onClick = { stopOverlay() }
                                        ) { Text("HIDE MENU") }
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Minecraft account", style = MaterialTheme.typography.bodySmall,
                                            color = dim, modifier = Modifier.weight(1f))
                                        Text(account?.mcChain?.displayName ?: "Not signed in",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold)
                                        Spacer(Modifier.width(8.dp))
                                        if (account == null) {
                                            TextButton(onClick = { signIn() }) { Text("SIGN IN") }
                                        } else {
                                            TextButton(onClick = {
                                                SessionStore.signOut(this@MainActivity, Host.accountFile)
                                                Host.account = null
                                            }) { Text("SIGN OUT") }
                                        }
                                    }
                                }
                            }
                        }
                        item { if (Host.official) OfficialCard() }
                        item { OverlayStatusCard() }
                        item {
                            val lic = remember { License.check(this@MainActivity, License.saved(this@MainActivity)) }
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("LICENSE", style = MaterialTheme.typography.labelSmall,
                                        color = accent, fontWeight = FontWeight.Bold)
                                    Text("${lic.name} • Expires: ${lic.expiry}",
                                        style = MaterialTheme.typography.bodySmall, color = dim)
                                }
                                TextButton(onClick = onRemoveKey) { Text("REMOVE KEY") }
                            }
                        }
                        item {
                            Text("ACTIVITY LOG", style = MaterialTheme.typography.labelLarge,
                                color = accent, fontWeight = FontWeight.Bold,
                                letterSpacing = androidx.compose.ui.unit.sp(1.2f))
                        }
                        items(Host.logLines) { line ->
                            Text(line, Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                                style = MaterialTheme.typography.bodySmall, color = dim)
                        }
                    }
                    1 -> {
                        item { PrivacyCard() }
                        item { CustomizeCard() }
                    }
                    2 -> {
                        item { ConfigsCard() }
                        item { BackupCard() }
                        item { PacksCard() }
                        item { SkinsCard() }
                    }
                    else -> if (owner) {
                        item { KeyMakerCard() }
                        item { KeysListCard() }
                    }
                }
            }

            NavigationBar(containerColor = surface) {
                tabs.forEachIndexed { i, tab ->
                    NavigationBarItem(
                        selected = page == i, onClick = { page = i },
                        icon = { Text(tab.first) }, label = { Text(tab.second) }
                    )
                }
            }
        }
    }

    @Composable
    private fun OverlayStatusCard() {
        var canDraw by remember { mutableStateOf(false) }
        var notif by remember { mutableStateOf(true) }
        var svc by remember { mutableStateOf(false) }
        var menu by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            while (true) {
                canDraw = Settings.canDrawOverlays(this@MainActivity)
                notif = (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).areNotificationsEnabled()
                svc = OverlayService.running
                menu = OverlayService.panelOpen
                kotlinx.coroutines.delay(600)
            }
        }
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), colors = cardColors()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Floating menu status", style = MaterialTheme.typography.titleSmall)
                Text((if (canDraw) "\u2714" else "\u2718") + "  Display over other apps", style = MaterialTheme.typography.bodySmall)
                Text((if (svc) "\u2714" else "\u2718") + "  Overlay service running" + if (svc && menu) " (menu open)" else "", style = MaterialTheme.typography.bodySmall)
                Text((if (notif) "\u2714" else "\u2718") + "  Notifications allowed (needed for the shade Toggle button)", style = MaterialTheme.typography.bodySmall)
                Text("If the round button won't react in Minecraft: add the \"Onyx Client menu\" tile to Quick Settings (swipe down, edit tiles) and use that, and set this app's battery to Unrestricted.", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                    OutlinedButton(onClick = {
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    }) { Text("App settings") }
                    OutlinedButton(onClick = {
                        runCatching {
                            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                        }
                    }) { Text("Allow background") }
                }
            }
        }
    }

    @Composable
    private fun PrivacyCard() {
        var enabled by remember { mutableStateOf(UiTheme.hideScreenSharing) }
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), colors = cardColors()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Privacy", style = MaterialTheme.typography.titleSmall)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Hide app in screen captures", fontWeight = FontWeight.SemiBold)
                        Text("Blocks screenshots and many screen-recording or casting methods while this app is visible.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = enabled, onCheckedChange = {
                        enabled = it
                        UiTheme.hideScreenSharing = it
                        applyScreenPrivacy()
                    })
                }
                Text("Android's secure-window setting cannot guarantee hiding the app in every screen-sharing method or external camera recording.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    // ------------------------------------------------------------------ customize

    @Composable
    private fun CustomizeCard() {
        val ver = UiTheme.version
        var open by remember { mutableStateOf(false) }
        Card(Modifier.fillMaxWidth().animateContentSize(tween(200)), shape = RoundedCornerShape(24.dp), colors = cardColors()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    Modifier.fillMaxWidth().clickable { open = !open },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Customize UI (app + floating menu)", style = MaterialTheme.typography.titleSmall)
                    Text(if (open) "\u25B4" else "\u25BE")
                }
                if (open) {
                    SectionTitle("Presets")
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (n in UiTheme.presetNames) {
                            if (UiTheme.preset == n) Button(onClick = { UiTheme.applyPreset(n) }) { Text(n) }
                            else OutlinedButton(onClick = { UiTheme.applyPreset(n) }) { Text(n) }
                        }
                    }

                    SectionTitle("Colors")
                    ColorEditor("Accent", { UiTheme.accent }, { UiTheme.accent = it })
                    ColorEditor("Menu / app background", { UiTheme.panelBg }, { UiTheme.panelBg = it })
                    ColorEditor("Cards", { UiTheme.cardBg }, { UiTheme.cardBg = it })
                    ColorEditor("Text", { UiTheme.textColor }, { UiTheme.textColor = it })
                    ColorEditor("Secondary text", { UiTheme.dimColor }, { UiTheme.dimColor = it })
                    ColorEditor("Round button", { UiTheme.bubbleColor }, { UiTheme.bubbleColor = it })

                    BoolRow("GUI RGB (rainbow button, title, outline)", { UiTheme.rgbMode }, { UiTheme.rgbMode = it })
                    IntSlider("RGB speed", 1, 10, { UiTheme.rgbSpeed }, { UiTheme.rgbSpeed = it })

                    SectionTitle("ESP look")
                    IntSlider("Line thickness", 1, 6, { UiTheme.espLine }, { UiTheme.espLine = it })
                    IntSlider("Label size", 8, 20, { UiTheme.espText }, { UiTheme.espText = it })
                    ColorEditor("Players", { UiTheme.espPlayer }, { UiTheme.espPlayer = it })
                    ColorEditor("Storage", { UiTheme.espStorage }, { UiTheme.espStorage = it })
                    ColorEditor("Spawners", { UiTheme.espSpawner }, { UiTheme.espSpawner = it })
                    ColorEditor("Shulkers", { UiTheme.espShulker }, { UiTheme.espShulker = it })
                    ColorEditor("Dropped items", { UiTheme.espDrop }, { UiTheme.espDrop = it })
                    ColorEditor("Mobs", { UiTheme.espMob }, { UiTheme.espMob = it })
                    ColorEditor("Sus chunks", { UiTheme.espChunk }, { UiTheme.espChunk = it })
                    ColorEditor("Anchors", { UiTheme.espAnchor }, { UiTheme.espAnchor = it })
                    ColorEditor("Waypoints", { UiTheme.espWaypoint }, { UiTheme.espWaypoint = it })

                    SectionTitle("Floating menu")
                    BoolRow("Auto-fit menu to my screen", { UiTheme.autoFit }, { UiTheme.autoFit = it })
                    IntSlider("Width", 240, 560, { UiTheme.panelW }, { UiTheme.panelW = it }, " dp")
                    IntSlider("List height", 140, 620, { UiTheme.panelH }, { UiTheme.panelH = it }, " dp")
                    IntSlider("Text size", 80, 160, { UiTheme.textPct }, { UiTheme.textPct = it }, "%")
                    IntSlider("Opacity", 30, 100, { UiTheme.panelOpacity }, { UiTheme.panelOpacity = it }, "%")
                    IntSlider("Corner roundness", 0, 32, { UiTheme.corner }, { UiTheme.corner = it })
                    IntSlider("Round button size", 36, 90, { UiTheme.bubbleSize }, { UiTheme.bubbleSize = it }, " dp")
                    IntSlider("Round button opacity", 30, 100, { UiTheme.bubbleOpacity }, { UiTheme.bubbleOpacity = it }, "%")
                    IntSlider("Auto click-through after (0 = never)", 0, 30, { UiTheme.idleSeconds }, { UiTheme.idleSeconds = it }, " s")

                    SectionTitle("Gold")
                    BoolRow("Animated gold (button, title, outline)", { UiTheme.goldMode }, { UiTheme.goldMode = it })
                    BoolRow("Shiny light sweep (menu + app)", { UiTheme.shimmer }, { UiTheme.shimmer = it })

                    SectionTitle("Round button symbol")
                    ChoiceRow(UiTheme.bubbleIconNames, UiTheme.bubbleIcon) { UiTheme.bubbleIcon = it }

                    SectionTitle("Particles")
                    ChoiceRow(UiTheme.particleNames, UiTheme.particleStyle) { UiTheme.particleStyle = it }

                    SectionTitle("Christmas")
                    BoolRow("Hanging baubles on the garland", { UiTheme.ornaments }, { UiTheme.ornaments = it })
                    BoolRow("Candy-cane stripe", { UiTheme.candyCane }, { UiTheme.candyCane = it })
                    BoolRow("Snow drift at the bottom", { UiTheme.snowPile }, { UiTheme.snowPile = it })
                    BoolRow("Particles in floating menu", { UiTheme.snowPanel }, { UiTheme.snowPanel = it })
                    BoolRow("Particles over the game screen", { UiTheme.snowScreen }, { UiTheme.snowScreen = it })
                    BoolRow("Particles in this app", { UiTheme.snowApp }, { UiTheme.snowApp = it })
                    BoolRow("Garland lights in menu + app", { UiTheme.lights }, { UiTheme.lights = it })
                    BoolRow("Garland lights over the game screen", { UiTheme.lightsScreen }, { UiTheme.lightsScreen = it })
                    IntSlider("Particle amount", 10, 200, { UiTheme.snowCount }, { UiTheme.snowCount = it })
                    IntSlider("Particle speed", 1, 10, { UiTheme.snowSpeed }, { UiTheme.snowSpeed = it })
                    IntSlider("Particle size", 1, 10, { UiTheme.snowSize }, { UiTheme.snowSize = it })
                    ColorEditor("Particle color", { UiTheme.snowColor }, { UiTheme.snowColor = it })

                    OutlinedButton(onClick = { UiTheme.reset() }, modifier = Modifier.fillMaxWidth()) { Text("Reset all style options") }
                }
            }
        }
    }

    @Composable
    private fun ChoiceRow(names: List<String>, selected: Int, onPick: (Int) -> Unit) {
        val ver = UiTheme.version
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            names.forEachIndexed { i, n ->
                if (i == selected) Button(onClick = { onPick(i) }) { Text(n) }
                else OutlinedButton(onClick = { onPick(i) }) { Text(n) }
            }
        }
    }

    @Composable
    private fun SectionTitle(text: String) {
        Text(text.uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 10.dp))
    }

    @Composable
    private fun IntSlider(name: String, lo: Int, hi: Int, get: () -> Int, set: (Int) -> Unit, unit: String = "") {
        val ver = UiTheme.version
        val v = get().coerceIn(lo, hi)
        Text("$name: $v$unit", style = MaterialTheme.typography.bodyMedium)
        Slider(v.toFloat(), { set(it.toInt()) }, valueRange = lo.toFloat()..hi.toFloat())
    }

    @Composable
    private fun BoolRow(name: String, get: () -> Boolean, set: (Boolean) -> Unit) {
        val ver = UiTheme.version
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(name, style = MaterialTheme.typography.bodyMedium)
            Switch(get(), { set(it) })
        }
    }

    @Composable
    private fun ColorEditor(name: String, get: () -> Int, set: (Int) -> Unit) {
        val ver = UiTheme.version
        var open by remember { mutableStateOf(false) }
        val c = get()
        Column {
            Row(
                Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(34.dp, 22.dp).background(Color(c or 0xFF000000.toInt()), RoundedCornerShape(6.dp)))
                Spacer(Modifier.width(10.dp))
                Text(name + if (open) "  \u25B4" else "  \u25BE", style = MaterialTheme.typography.bodyMedium)
            }
            if (open) {
                for ((chan, shift) in listOf("R" to 16, "G" to 8, "B" to 0)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(chan, Modifier.width(18.dp), style = MaterialTheme.typography.bodySmall)
                        Slider(
                            ((c shr shift) and 0xFF).toFloat(),
                            { p ->
                                val cur = get()
                                set(((cur and (0xFF shl shift).inv()) or (p.toInt() shl shift)) or 0xFF000000.toInt())
                            },
                            valueRange = 0f..255f
                        )
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ RGB, configs, skins

    @Composable
    private fun rgbColor(): Color {
        val c by produceState(Color(UiTheme.accent)) {
            while (true) {
                withFrameMillis { value = Color(UiTheme.rgbNow()) }
            }
        }
        return c
    }

    @Composable
    private fun BackupCard() {
        val rev = backupRev   // re-read when the app returns from the settings screen
        var open by remember { mutableStateOf(false) }
        var status by remember { mutableStateOf("") }
        val hasAccess = ConfigStore.hasAccess(this@MainActivity)

        val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            if (uri != null) {
                status = runCatching {
                    val text = ConfigStore.exportText(this@MainActivity)
                    contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
                    "Exported. Keep that file (e.g. in Downloads): Import brings everything back."
                }.getOrElse { "Export failed: ${it.message}" }
            }
        }
        val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                status = runCatching {
                    val text = contentResolver.openInputStream(uri)?.use { String(it.readBytes()) } ?: ""
                    ConfigStore.importText(this@MainActivity, text)
                }.getOrElse { "Import failed: ${it.message}" }
            }
        }

        Card(Modifier.fillMaxWidth().animateContentSize(tween(200)), shape = RoundedCornerShape(24.dp), colors = cardColors()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.fillMaxWidth().clickable { open = !open },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Config backup" + if (hasAccess) "  \u2714" else "  (not protected)", style = MaterialTheme.typography.titleSmall)
                    Text(if (open) "\u25B4" else "\u25BE")
                }
                if (open || !hasAccess) {
                    Text(ConfigStore.statusLine(this@MainActivity), style = MaterialTheme.typography.bodySmall)
                    Text(
                        "Android deletes an app's data when you uninstall it, and a new build usually has to be installed over a removed one. " +
                        "With storage access, Onyx Client keeps a copy of your configs, module settings, GUI look and floating buttons in " +
                        "${ConfigStore.dir().path} and restores it by itself the first time a new version starts.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (!hasAccess) {
                        Button(onClick = {
                            val i = ConfigStore.accessIntent(this@MainActivity)
                            if (i != null) runCatching { startActivity(i) }
                            else requestPermissions(arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE, android.Manifest.permission.READ_EXTERNAL_STORAGE), 77)
                        }, modifier = Modifier.fillMaxWidth()) { Text("Give storage access") }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                status = "Backing up..."
                                thread { ConfigStore.backupNow(this@MainActivity); runOnUiThread { status = ConfigStore.lastMessage; backupRev++ } }
                            }) { Text("Back up now") }
                            OutlinedButton(onClick = {
                                status = "Restoring..."
                                thread { ConfigStore.restoreNow(this@MainActivity); runOnUiThread { status = ConfigStore.lastMessage; backupRev++ } }
                            }) { Text("Restore") }
                        }
                    }
                    Text("No permission? Export everything to one file and import it after reinstalling:", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { exporter.launch("donutclient-backup.txt") }) { Text("Export file") }
                        OutlinedButton(onClick = { importer.launch(arrayOf("*/*")) }) { Text("Import file") }
                    }
                    if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    @Composable
    private fun ConfigsCard() {
        var names by remember { mutableStateOf(Host.manager.configNames()) }
        var newName by remember { mutableStateOf("") }
        var open by remember { mutableStateOf(false) }
        Card(Modifier.fillMaxWidth().animateContentSize(tween(200)), shape = RoundedCornerShape(24.dp), colors = cardColors()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.fillMaxWidth().clickable { open = !open },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Configs", style = MaterialTheme.typography.titleSmall)
                    Text(if (open) "\u25B4" else "\u25BE")
                }
                if (open) {
                    Text("A config stores every module switch and setting. In Minecraft chat you can also type .config save|load|delete <name>.", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(newName, { newName = it }, label = { Text("Config name") }, singleLine = true, modifier = Modifier.weight(1f))
                        Button(onClick = {
                            if (Host.manager.saveNamed(newName)) { names = Host.manager.configNames(); newName = ""; Host.save() }
                        }) { Text("Save") }
                    }
                    if (names.isEmpty()) Text("No saved configs yet.", style = MaterialTheme.typography.bodySmall)
                    for (n in names) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(n, Modifier.weight(1f))
                            Button(onClick = { Host.manager.loadNamed(n); Host.save(); Host.addLog("Loaded config $n") }) { Text("Load") }
                            OutlinedButton(onClick = { Host.manager.saveNamed(n); Host.save(); Host.addLog("Saved config $n") }) { Text("Save") }
                            OutlinedButton(onClick = { Host.manager.deleteNamed(n); names = Host.manager.configNames(); Host.save() }) { Text("\u2715") }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun PacksCard() {
        var open by remember { mutableStateOf(false) }
        var status by remember { mutableStateOf("") }
        Card(Modifier.fillMaxWidth().animateContentSize(tween(200)), shape = RoundedCornerShape(24.dp), colors = cardColors()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.fillMaxWidth().clickable { open = !open },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Texture packs (${TexturePacks.all.size} built in)", style = MaterialTheme.typography.titleSmall)
                    Text(if (open) "\u25B4" else "\u25BE")
                }
                if (open) {
                    Text("Tap Install: Minecraft imports the pack, then activate it in Settings > Global Resources. Packs only change how things look on YOUR screen.", style = MaterialTheme.typography.bodySmall)
                    for (p in TexturePacks.all) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(p.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                                Text(p.blurb, style = MaterialTheme.typography.bodySmall)
                            }
                            Button(onClick = {
                                status = if (TexturePacks.install(this@MainActivity, p)) "Sent \"${p.title}\" to Minecraft. Activate it in Settings > Global Resources."
                                else "Could not open ${p.title}."
                            }) { Text("Install") }
                        }
                    }
                    if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    @Composable
    private fun SkinsCard() {
        var open by remember { mutableStateOf(false) }
        var saved by remember { mutableStateOf(SkinPack.saved(this@MainActivity)) }
        var group by remember { mutableStateOf("Sword") }
        var material by remember { mutableStateOf("All") }
        var status by remember { mutableStateOf("") }

        // which texture file(s) the next picked image replaces
        fun targets(): List<String> {
            val suffix = SkinPack.materialTools[group]
            return if (suffix != null) {
                if (material == "All") SkinPack.materials.map { "${it}_$suffix" } else listOf("${material}_$suffix")
            } else listOf(SkinPack.singles[group] ?: return emptyList())
        }

        val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) {
                val ok = runCatching { SkinPack.save(this@MainActivity, uri, targets()) }.getOrDefault(false)
                saved = SkinPack.saved(this@MainActivity)
                status = if (ok) "Image saved for ${targets().joinToString(", ")}" else "Could not read that image."
            }
        }

        Card(Modifier.fillMaxWidth().animateContentSize(tween(200)), shape = RoundedCornerShape(24.dp), colors = cardColors()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.fillMaxWidth().clickable { open = !open },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Item skins (knife / sword / tool looks)", style = MaterialTheme.typography.titleSmall)
                    Text(if (open) "\u25B4" else "\u25BE")
                }
                if (open) {
                    Text("Pick which item to re-skin, choose an image, then build the pack and import it into Minecraft. It only changes how items look on YOUR screen, like any texture pack.", style = MaterialTheme.typography.bodySmall)
                    Text("Item", style = MaterialTheme.typography.labelMedium)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (g in SkinPack.materialTools.keys + SkinPack.singles.keys) {
                            if (g == group) Button(onClick = { group = g }) { Text(g) } else OutlinedButton(onClick = { group = g }) { Text(g) }
                        }
                    }
                    if (SkinPack.materialTools.containsKey(group)) {
                        Text("Material", style = MaterialTheme.typography.labelMedium)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (m in listOf("All") + SkinPack.materials) {
                                if (m == material) Button(onClick = { material = m }) { Text(m) } else OutlinedButton(onClick = { material = m }) { Text(m) }
                            }
                        }
                    }
                    Button(onClick = { picker.launch("image/*") }, modifier = Modifier.fillMaxWidth()) { Text("Choose image for ${if (material == "All" || !SkinPack.materialTools.containsKey(group)) group else "$material $group"}") }
                    if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
                    Text("Your skins (${saved.size})", style = MaterialTheme.typography.labelMedium)
                    if (saved.isEmpty()) Text("None yet.", style = MaterialTheme.typography.bodySmall)
                    for (t in saved) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(t.replace('_', ' '), style = MaterialTheme.typography.bodyMedium)
                            OutlinedButton(onClick = { SkinPack.remove(this@MainActivity, t); saved = SkinPack.saved(this@MainActivity) }) { Text("Remove") }
                        }
                    }
                    Button(
                        enabled = saved.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            val f = SkinPack.build(this@MainActivity)
                            if (f == null) status = "Add at least one skin first."
                            else { SkinPack.install(this@MainActivity, f); status = "Pack built. In Minecraft: Settings > Global Resources > activate \"Onyx Client skins\"." }
                        }
                    ) { Text("Build & install pack") }
                    Text("Tip: use a square image (it is cropped to a square and shrunk to 64x64). Some items may not change in every game version.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    @Composable
    private fun OfficialCard() {
        Card(colors = cardColors(), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Official mode", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("Your game is passed through untouched. Only FPS options can be switched on; no cheat module is available. " +
                    "Pick a boost level (it is applied when you connect or rejoin):", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    dev.myclient.core.Official.presetNames.forEachIndexed { i, n ->
                        if (Host.officialPreset == i) Button(onClick = { Host.pickPreset(i) }) { Text(n) }
                        else OutlinedButton(onClick = { Host.pickPreset(i) }) { Text(n) }
                    }
                }
                Text(dev.myclient.core.Official.presetInfo[Host.officialPreset.coerceIn(0, 3)], style = MaterialTheme.typography.bodySmall)
                Text("More options: Show menu > Perf (particles, weather, render-distance cap, far sounds). " +
                    "Texture packs > Smooth Blocks / Flat Lite also help.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    @Composable
    private fun KeyScreen(onOfficial: () -> Unit, onUnlocked: () -> Unit) {
        // a saved key that is not valid right now (expired, locked to another phone...) is shown again with the reason, not forgotten
        val savedKey = remember { License.saved(this@MainActivity) }
        // Never prefill or expose a saved owner/access key in the login field.
        // The user must enter a key manually when the login screen is shown.
        var key by remember { mutableStateOf("") }
        var msg by remember { mutableStateOf(if (savedKey.isEmpty() || savedKey.startsWith("ONYX-")) "" else License.check(this@MainActivity, savedKey).let { if (it.ok) "" else it.message }) }
        val device = remember { License.deviceId(this@MainActivity) }
        val dim = MaterialTheme.colorScheme.onSurfaceVariant
        val clip = { label: String, text: String ->
            (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                .setPrimaryClip(android.content.ClipData.newPlainText(label, text))
        }
        val unlock = {
            val candidate = key.trim()
            msg = ""
            thread {
                val r = if (candidate.startsWith("ONYX-")) {
                    Online.verifySupabase(this@MainActivity, candidate)
                } else {
                    // Keep support for previously issued signed keys.
                    val revoked = Online.heartbeat(this@MainActivity, candidate)
                    if (revoked == false) License.unrevokeLocal(this@MainActivity, candidate)
                    if (revoked == true) License.revokeLocal(this@MainActivity, candidate)
                    License.check(this@MainActivity, candidate)
                }
                runOnUiThread {
                    if (r.ok) { License.save(this@MainActivity, candidate); onUnlocked() } else msg = r.message
                }
            }
            Unit
        }
        // scrolls, so nothing is cut off in landscape or with the keyboard open
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()
                .verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(32.dp))
            androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.ic_logo), null,
                Modifier.size(88.dp))
            Spacer(Modifier.height(12.dp))
            Text("Onyx Client", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold,
                color = if (UiTheme.animated) rgbColor() else MaterialTheme.colorScheme.primary)
            Text("Enter your key to continue", style = MaterialTheme.typography.bodyMedium, color = dim)
            Spacer(Modifier.height(24.dp))
            Card(Modifier.widthIn(max = 440.dp).fillMaxWidth(), shape = RoundedCornerShape(24.dp), colors = cardColors()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(key, { key = it }, label = { Text("Access key") }, modifier = Modifier.fillMaxWidth(),
                        singleLine = true, shape = RoundedCornerShape(14.dp))
                    if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall,
                        color = if (msg.endsWith("copied.") || msg.startsWith("Key link copied")) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.error)
                    Button(modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(14.dp),
                        enabled = key.isNotBlank(), onClick = unlock) { Text("Unlock", fontWeight = FontWeight.Bold) }
                    OutlinedButton(modifier = Modifier.fillMaxWidth().height(48.dp), shape = RoundedCornerShape(14.dp),
                        onClick = { msg = openKeyLink(License.GET_KEY_URL) }) { Text("Get a key") }
                    TextButton(modifier = Modifier.align(Alignment.CenterHorizontally), onClick = {
                        // Plain link with no device ID, so it is safe to share. Each person types their own ID on the page.
                        clip("key link", License.GET_KEY_URL)
                        msg = "Key link copied. Enter your Device ID on the page."
                    }) { Text("Copy key link") }
                }
            }
            Spacer(Modifier.height(12.dp))
            Card(Modifier.widthIn(max = 440.dp).fillMaxWidth(), shape = RoundedCornerShape(18.dp), colors = cardColors()) {
                Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Device ID", style = MaterialTheme.typography.bodySmall, color = dim)
                        Text(device, style = MaterialTheme.typography.titleMedium)
                    }
                    TextButton(onClick = { clip("device id", device); msg = "Device ID copied." }) { Text("Copy") }
                }
            }
            Spacer(Modifier.height(16.dp))
            TextButton(onClick = onOfficial) { Text("Continue without a key (FPS options only)") }
        }
    }

    /**
     * Opens the key page on any phone. Tries Chrome (other browsers often block the Linkvertise page), then the default
     * browser, then an app chooser, and as a last resort copies the link so the person can paste it into any browser.
     * Returns "" on success, otherwise a message to show.
     */
    private fun openKeyLink(url: String): String {
        val uri = Uri.parse(url)
        fun view() = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { startActivity(view().setPackage("com.android.chrome")) }.isSuccess) return ""
        if (runCatching { startActivity(view()) }.isSuccess) return ""
        if (runCatching { startActivity(Intent.createChooser(view(), "Open the key page with").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return ""
        runCatching {
            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("key link", url))
        }
        return "No browser could be opened. The key link was copied: paste it into any browser. $url"
    }

    /** Owner only: every key (made on this phone or seen by the key server) with live status. */
    @Composable
    private fun KeysListCard() {
        if (!License.isOwner(this@MainActivity)) return
        val rev = keysRev
        LaunchedEffect(Unit) {
            while (true) {
                if (Online.enabled) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Online.fetch(this@MainActivity) }
                    keysRev++
                }
                kotlinx.coroutines.delay(10_000)
            }
        }
        val rows = remember(rev) {
            Online.rows(this@MainActivity).sortedWith(compareByDescending<KeyRow> { it.online() }.thenByDescending { it.good() })
        }
        var note by remember { mutableStateOf("") }
        val canManage = Online.enabled && KeyMaker.hasPrivateKey(this@MainActivity)
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), colors = cardColors()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Keys", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Online now: ${rows.count { it.online() }}    Active: ${rows.count { it.good() }}    " +
                        "Expired: ${rows.count { it.expired() }}    Revoked: ${rows.count { it.revoked() }}",
                    style = MaterialTheme.typography.bodyMedium
                )
                if (!Online.enabled) {
                    Text("Offline mode: keys are checked on this phone, no server is used. This list shows keys made on this phone.", style = MaterialTheme.typography.bodySmall)
                } else if (Online.error.isNotEmpty()) {
                    Text(Online.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                if (rows.isEmpty()) Text("No keys yet.", style = MaterialTheme.typography.bodySmall)
                for (r in rows) {
                    Column(
                        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background.copy(alpha = 0.35f), RoundedCornerShape(12.dp)).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(r.name, fontWeight = FontWeight.Bold)
                            Text(r.status(), style = MaterialTheme.typography.labelMedium, color = Color(r.statusColor()))
                        }
                        Text("${r.expiryText()}  \u00B7  ${r.deviceText()}", style = MaterialTheme.typography.bodySmall)
                        if (r.createdText != null) Text("made ${r.createdText}", style = MaterialTheme.typography.bodySmall)
                        Text("id ${r.id}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val live = r.live
                        if (Online.enabled && Online.error.isEmpty()) {
                            if (live == null) Text("never used", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            else {
                                Text("last seen ${Online.ago(live.lastSeen)}  \u00B7  ${live.devices.size} phone(s)", style = MaterialTheme.typography.bodySmall)
                                for (d in live.devices.take(3)) {
                                    Text(
                                        "  ${d.id.take(8)}  \u00B7  " + (if (d.online) "online" else Online.ago(d.lastSeen)) +
                                            (if (d.online && d.playing) "  \u00B7  playing" else "") + (if (d.version.isNotEmpty()) "  \u00B7  v${d.version}" else ""),
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState())) {
                            val key = r.key
                            if (key != null) {
                                Button(onClick = {
                                    val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                    cm.setPrimaryClip(android.content.ClipData.newPlainText("key", key))
                                }) { Text("Copy") }
                                OutlinedButton(onClick = {
                                    startActivity(Intent.createChooser(
                                        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, key), "Send key"))
                                }) { Text("Share") }
                            }
                            if (canManage && r.name != "owner") {
                                OutlinedButton(onClick = {
                                    Online.setRevoked(this@MainActivity, r.id, !r.revoked()) { err ->
                                        runOnUiThread { note = err ?: ""; keysRev++ }
                                    }
                                }) { Text(if (r.revoked()) "Restore" else "Revoke") }
                            }
                            if (key != null) OutlinedButton(onClick = { KeyMaker.forget(this@MainActivity, key); keysRev++ }) { Text("Forget") }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun KeyMakerCard() {
        var open by remember { mutableStateOf(false) }
        var hasKey by remember { mutableStateOf(KeyMaker.hasPrivateKey(this@MainActivity)) }
        var pem by remember { mutableStateOf("") }
        var name by remember { mutableStateOf("") }
        var days by remember { mutableStateOf("0") }
        var device by remember { mutableStateOf("") }
        var out by remember { mutableStateOf("") }
        var msg by remember { mutableStateOf("") }
        var oldKeys by remember { mutableStateOf("") }
        var importMsg by remember { mutableStateOf("") }
        Card(Modifier.fillMaxWidth().animateContentSize(tween(200)), shape = RoundedCornerShape(24.dp), colors = cardColors()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.fillMaxWidth().clickable { open = !open },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Make keys (owner)", style = MaterialTheme.typography.titleSmall)
                    Text(if (open) "\u25B4" else "\u25BE")
                }
                if (open && !hasKey) {
                    Text("One-time setup: open jc_private_key.txt on your phone, copy ALL the text, paste it here. It stays on this phone only.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(pem, { pem = it }, label = { Text("Private key text") }, modifier = Modifier.fillMaxWidth(), minLines = 3)
                    Button(onClick = {
                        val err = KeyMaker.importPrivateKey(this@MainActivity, pem)
                        if (err == null) { hasKey = true; pem = ""; msg = "" } else msg = err
                    }) { Text("Save private key") }
                    if (msg.isNotEmpty()) Text(msg, color = MaterialTheme.colorScheme.error)
                }
                if (open && hasKey) {
                    OutlinedTextField(name, { name = it }, label = { Text("Name of the person") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(days, { days = it.filter { c -> c.isDigit() }.take(4) }, label = { Text("Days valid (0 = never expires)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(device, { device = it }, label = { Text("Device ID (empty = any phone)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button(modifier = Modifier.fillMaxWidth(), onClick = {
                        val k = KeyMaker.make(this@MainActivity, name, days.toIntOrNull() ?: 0, device)
                        if (k == null) msg = "Type a name first." else { out = k; msg = ""; keysRev++ }
                    }) { Text("Make key") }
                    if (msg.isNotEmpty()) Text(msg, color = MaterialTheme.colorScheme.error)
                    if (out.isNotEmpty()) {
                        Text(out, style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("key", out))
                                msg = ""
                            }) { Text("Copy") }
                            OutlinedButton(onClick = {
                                startActivity(Intent.createChooser(
                                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, out), "Send key"))
                            }) { Text("Share") }
                        }
                    }
                    TextButton(onClick = { KeyMaker.removePrivateKey(this@MainActivity); hasKey = false; out = "" }) { Text("Remove private key from this phone") }
                }
                if (open) {
                    Text("Old keys", style = MaterialTheme.typography.titleSmall)
                    Text("Keys you made before (also by an older version) keep working in this app. To see them in the Keys list above, paste them here, one per line. " +
                        "Only genuine keys that have not expired are added.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(oldKeys, { oldKeys = it }, label = { Text("Old keys") }, modifier = Modifier.fillMaxWidth(), minLines = 3)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            val r = KeyMaker.importKeys(this@MainActivity, oldKeys)
                            importMsg = "Added ${r.added}" + (if (r.already > 0) ", ${r.already} already in the list" else "") +
                                (if (r.expired > 0) ", ${r.expired} expired (skipped)" else "") + (if (r.invalid > 0) ", ${r.invalid} not valid" else "") + "."
                            if (r.added > 0) { oldKeys = ""; keysRev++ }
                        }) { Text("Add old keys") }
                        OutlinedButton(onClick = {
                            val all = KeyMaker.exportActive(this@MainActivity)
                            if (all.isNotEmpty()) {
                                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("keys", all))
                            }
                            importMsg = if (all.isEmpty()) "No active keys on this phone yet." else "Copied ${all.lines().size} active keys."
                        }) { Text("Copy all active") }
                    }
                    if (importMsg.isNotEmpty()) Text(importMsg, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
