package com.williamsfyi.powerhub

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.BluetoothSearching
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ElectricBolt
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Power
import androidx.compose.material.icons.filled.PowerOff
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay

private val Green = Color(0xFF2E9E4F)
private val Yellow = Color(0xFFF2A600)
private val Red = Color(0xFFD93025)

fun batteryColor(b: Int) = when { b >= 60 -> Green; b >= 30 -> Yellow; else -> Red }

fun ago(at: Long): String {
    val m = (System.currentTimeMillis() - at) / 60_000
    return when {
        m < 1 -> "just now"
        m < 60 -> "$m min ago"
        m < 48 * 60 -> "${m / 60} h ago"
        else -> "${m / 1440} days ago"
    }
}

// ───────────────────────────── Home ─────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onSettings: () -> Unit, needPerms: () -> Unit) {
    val ctx = LocalContext.current
    val store = Store.get(ctx)
    val link = Link.get(ctx)
    val starter by store.starter.collectAsStateWithLifecycle()
    val settings by store.settings.collectAsStateWithLifecycle()
    val live by link.live.collectAsStateWithLifecycle()
    val last by store.last.collectAsStateWithLifecycle()
    val state by link.state.collectAsStateWithLifecycle()
    val problem by link.problem.collectAsStateWithLifecycle()
    val seenAt by link.seenAt.collectAsStateWithLifecycle()
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); tick++ } }
    val hasPerms = remember(tick, state) { Ble.hasPermissions(ctx) }
    val btOn = remember(tick, state) { Ble.isOn(ctx) }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(starter?.name ?: "PowerHub") },
            actions = { IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, "Settings") } },
        )
    }) { pad ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding() + 8.dp, bottom = pad.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!hasPerms) item {
                Notice(Icons.Default.Bluetooth, "PowerHub needs Bluetooth permission to reach your jump starter.", "Allow", needPerms)
            } else if (!btOn) item {
                Notice(Icons.Default.BluetoothDisabled, "Bluetooth is off. Turn it on to see your jump starter.", null) {}
            }

            item { Gauge(live ?: last, live != null) }
            item { ConnectionLine(state, live, last, problem, seenAt) }
            item { ClampsCard(live) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Tile(Modifier.weight(1f), Icons.Default.Thermostat, "Temperature",
                        live?.takeIf { it.tempC != Int.MIN_VALUE }?.let {
                            if (settings.fahrenheit) "${cToF(it.tempC)}°F" else "${it.tempC}°C"
                        } ?: "—")
                    Tile(Modifier.weight(1f), Icons.Default.Info, "Model",
                        starter?.model?.ifBlank { null } ?: "—",
                        starter?.firmware?.ifBlank { null }?.let { "Firmware $it" })
                }
            }
            item { JumpSteps() }
        }
    }
}

@Composable
private fun Notice(icon: ImageVector, text: String, action: String?, onAction: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null)
            Text(text, Modifier.weight(1f).padding(horizontal = 12.dp))
            if (action != null) FilledTonalButton(onClick = onAction) { Text(action) }
        }
    }
}

@Composable
private fun Gauge(r: Reading?, live: Boolean) {
    val pct = r?.battery ?: 0
    val sweep by animateFloatAsState(if (r == null) 0f else pct / 100f, tween(900), label = "sweep")
    val color by animateColorAsState(if (r == null) MaterialTheme.colorScheme.outline else batteryColor(pct), label = "color")
    val track = MaterialTheme.colorScheme.surfaceVariant
    Box(Modifier.fillMaxWidth().height(260.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(240.dp)) {
            val w = 26.dp.toPx()
            val inset = w / 2
            val sz = Size(size.width - w, size.height - w)
            drawArc(track, 135f, 270f, false, Offset(inset, inset), sz, style = Stroke(w, cap = StrokeCap.Round))
            if (sweep > 0f) drawArc(color, 135f, 270f * sweep, false, Offset(inset, inset), sz, style = Stroke(w, cap = StrokeCap.Round))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Default.ElectricBolt, null, tint = color, modifier = Modifier.size(32.dp))
            Text(if (r == null) "—" else "$pct%", fontSize = 64.sp, fontWeight = FontWeight.Black)
            Text(if (r == null) "No reading yet" else if (live) "Battery" else "Battery · ${ago(r.at)}",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ConnectionLine(state: Link.State, live: Reading?, last: Reading?, problem: String?, seenAt: Long) {
    val heardRecently = System.currentTimeMillis() - seenAt < 120_000
    val (icon, text) = when {
        live != null -> Icons.Default.Bluetooth to "Connected · live"
        state == Link.State.SEARCHING -> Icons.Default.BluetoothSearching to "Looking for it…"
        state == Link.State.CONNECTING -> Icons.Default.BluetoothSearching to "Connecting…"
        state == Link.State.CONNECTED -> Icons.Default.Bluetooth to "Connected · waiting for status…"
        state == Link.State.LOST && heardRecently -> Icons.Default.BluetoothSearching to "Nearby, but not connected yet"
        state == Link.State.LOST -> Icons.Default.BluetoothSearching to "Out of range — still looking" + (last?.let { " · last seen ${ago(it.at)}" } ?: "")
        else -> Icons.Default.BluetoothDisabled to "Not connected"
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (state == Link.State.CONNECTING || state == Link.State.SEARCHING) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            else Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
        if (live == null && problem != null) Text(problem, Modifier.padding(top = 4.dp, start = 16.dp, end = 16.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
private fun ClampsCard(r: Reading?) {
    val danger = r?.isDanger() == true
    val ok = r != null && r.plugged && r.clamps == Clamps.CONNECTED
    val bg = when {
        danger -> MaterialTheme.colorScheme.errorContainer
        ok -> Color(0xFFD7F5DD)
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val fg = when {
        danger -> MaterialTheme.colorScheme.onErrorContainer
        ok -> Color(0xFF0B3D19)
        else -> MaterialTheme.colorScheme.onSurface
    }
    val icon = when {
        r == null -> Icons.Default.Power
        danger -> Icons.Default.Warning
        ok -> Icons.Default.CheckCircle
        !r.plugged -> Icons.Default.PowerOff
        else -> Icons.Default.Power
    }
    Card(colors = CardDefaults.cardColors(containerColor = bg, contentColor = fg), shape = RoundedCornerShape(28.dp)) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(40.dp))
            Column(Modifier.padding(start = 16.dp)) {
                Text(r?.headline() ?: "Clamps", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(r?.detail() ?: "Clamp status shows here while PowerHub is connected.", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun Tile(modifier: Modifier, icon: ImageVector, label: String, value: String, sub: String? = null) {
    Card(modifier, shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(16.dp)) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(8.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

val JUMP_STEPS = listOf(
    "Turn the vehicle off, along with lights and accessories.",
    "Plug the clamp cable into the jump starter.",
    "Clamp red (+) to the battery's positive terminal.",
    "Clamp black (−) to the negative terminal or bare metal on the engine.",
    "Wait for PowerHub to say “Ready to jump”.",
    "Start the vehicle. If it doesn't start, wait a minute before trying again.",
    "Once it's running, take off black first, then red, and unplug the cable.",
)

@Composable
private fun JumpSteps() {
    var open by remember { mutableStateOf(false) }
    Card(shape = RoundedCornerShape(24.dp), onClick = { open = !open }) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.ElectricBolt, null, tint = MaterialTheme.colorScheme.primary)
                Text("How to jump-start", Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.titleMedium)
                Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
            }
            if (open) {
                Spacer(Modifier.height(8.dp))
                JUMP_STEPS.forEachIndexed { i, s ->
                    Row(Modifier.padding(vertical = 4.dp)) {
                        Text("${i + 1}", Modifier.width(24.dp), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        Text(s)
                    }
                }
                Text("Always follow the safety instructions that came with your jump starter.",
                    Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

// ───────────────────────────── Add ─────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddScreen(
    canGoBack: Boolean,
    onBack: () -> Unit,
    needPerms: () -> Unit,
    permsDenied: Boolean,
    openAppSettings: () -> Unit,
    onAdded: () -> Unit,
) {
    val ctx = LocalContext.current
    val found = remember { mutableStateListOf<Ble.Found>() }
    var scanning by remember { mutableStateOf(false) }
    var round by remember { mutableStateOf(0) }
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(1_000); tick++ } }
    val hasPerms = remember(tick) { Ble.hasPermissions(ctx) }
    val btOn = remember(tick) { Ble.isOn(ctx) }

    LaunchedEffect(hasPerms, btOn, round) {
        if (!hasPerms || !btOn) return@LaunchedEffect
        scanning = true
        Ble.scan(ctx, 15_000) { f ->
            val i = found.indexOfFirst { it.address == f.address }
            if (i < 0) found.add(f) else if (found[i] != f) found[i] = f
        }
        scanning = false
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(if (canGoBack) "Change jump starter" else "PowerHub") },
            navigationIcon = { if (canGoBack) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
        )
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).padding(horizontal = 24.dp).verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(24.dp))
            Icon(Icons.Default.ElectricBolt, null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
            Text("Add your jump starter", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
            Text("Hold the Bluetooth button on the jump starter for 3 seconds until the blue light blinks, and keep it near your phone.",
                Modifier.padding(top = 8.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(24.dp))
            when {
                !hasPerms -> {
                    Text("PowerHub uses Bluetooth to find and read your jump starter. It doesn't use your location.", textAlign = TextAlign.Center)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = needPerms) { Text("Allow Bluetooth") }
                    if (permsDenied) TextButton(onClick = openAppSettings) { Text("Open app settings") }
                }
                !btOn -> Text("Turn on Bluetooth to search.", textAlign = TextAlign.Center)
                else -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (scanning) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(if (scanning) "  Searching…" else if (found.isEmpty()) "Nothing found yet." else "Tap yours to add it.")
                        if (!scanning) TextButton(onClick = { round++ }) { Text("Search again") }
                    }
                    Spacer(Modifier.height(8.dp))
                    found.forEach { f ->
                        Card(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), shape = RoundedCornerShape(20.dp), onClick = {
                            Store.get(ctx).apply {
                                saveStarter(Starter(f.address, f.name))
                                alertBand = 100
                                f.battery?.let { recordBattery(it) }
                            }
                            Link.get(ctx).disconnect()
                            onAdded()
                        }) {
                            ListItem(
                                headlineContent = { Text(f.name) },
                                supportingContent = { Text(f.address) },
                                leadingContent = { Icon(Icons.Default.ElectricBolt, null) },
                                trailingContent = { f.battery?.let { Text("$it%", color = batteryColor(it), fontWeight = FontWeight.Bold) } },
                            )
                        }
                    }
                }
            }
        }
    }
}

// ───────────────────────────── Settings ─────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = Store.get(ctx)
    val s by store.settings.collectAsStateWithLifecycle()
    val starter by store.starter.collectAsStateWithLifecycle()
    var renaming by remember { mutableStateOf(false) }
    var forgetting by remember { mutableStateOf(false) }

    Scaffold(topBar = {
        TopAppBar(title = { Text("Settings") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())) {
            Heading("Jump starter")
            ListItem(
                headlineContent = { Text(starter?.name ?: "") },
                supportingContent = { Text(listOfNotNull(starter?.model?.ifBlank { null }, starter?.address).joinToString(" · ")) },
                trailingContent = { TextButton(onClick = { renaming = true }) { Text("Rename") } },
            )
            ListItem(
                headlineContent = { Text("Forget this jump starter") },
                supportingContent = { Text("To add a different one") },
                modifier = Modifier.padding(0.dp),
                trailingContent = { TextButton(onClick = { forgetting = true }) { Text("Forget") } },
            )
            HorizontalDivider()

            Heading("Display")
            ListItem(headlineContent = { Text("Temperature") }, trailingContent = {
                SingleChoiceSegmentedButtonRow {
                    SegmentedButton(s.fahrenheit, { store.update { it.copy(fahrenheit = true) } }, SegmentedButtonDefaults.itemShape(0, 2)) { Text("°F") }
                    SegmentedButton(!s.fahrenheit, { store.update { it.copy(fahrenheit = false) } }, SegmentedButtonDefaults.itemShape(1, 2)) { Text("°C") }
                }
            })
            HorizontalDivider()

            Heading("Alerts")
            Toggle("Safety warnings", "Reversed clamps, short circuit, too hot or low voltage while jumping", s.safetyAlerts) { v ->
                store.update { it.copy(safetyAlerts = v) }
            }
            Toggle("Battery alerts", "When it drops below 60% and 30%, and when it's full (10 am – 8 pm)", s.batteryAlerts) { v ->
                store.update { it.copy(batteryAlerts = v) }
            }
            ListItem(headlineContent = { Text("Recharge reminder") },
                supportingContent = { Text("If it hasn't been full for this long") })
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                val opts = listOf(0 to "Off", 1 to "1 mo", 3 to "3 mo", 6 to "6 mo")
                opts.forEachIndexed { i, (m, label) ->
                    SegmentedButton(s.reminderMonths == m, { store.update { it.copy(reminderMonths = m) } },
                        SegmentedButtonDefaults.itemShape(i, opts.size)) { Text(label) }
                }
            }
            Spacer(Modifier.height(8.dp))
            HorizontalDivider()

            Heading("Pebble")
            Toggle("Watch link", "Keeps PowerHub ready in the background so the PowerHub watchapp can check your jump starter. " +
                "Shows a silent notification, which you can hide in Android settings.", s.watchLink, icon = Icons.Default.Watch) { v ->
                store.update { it.copy(watchLink = v) }
                if (v) LinkService.ensure(ctx) else LinkService.send(ctx, LinkService.ACTION_STOP_IF_IDLE)
            }
            Text("The first time the watchapp asks, the Pebble app may ask you to allow PowerHub under Watch app permissions.",
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            HorizontalDivider(Modifier.padding(top = 8.dp))

            Heading("About")
            val version = remember { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }
            ListItem(headlineContent = { Text("PowerHub $version") },
                supportingContent = { Text("Reads Duracell PowerHub jump starters over Bluetooth. Not affiliated with Duracell.") })
            Spacer(Modifier.height(24.dp))
        }
    }

    if (renaming) {
        var name by remember { mutableStateOf(starter?.name ?: "") }
        AlertDialog(onDismissRequest = { renaming = false },
            title = { Text("Rename") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = {
                starter?.let { store.saveStarter(it.copy(name = name.trim().ifBlank { it.name })) }
                renaming = false
            }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } })
    }
    if (forgetting) {
        AlertDialog(onDismissRequest = { forgetting = false },
            title = { Text("Forget ${starter?.name}?") },
            text = { Text("PowerHub will stop watching it. You can add it again any time.") },
            confirmButton = { TextButton(onClick = {
                Link.get(ctx).disconnect()
                store.saveStarter(null)
                forgetting = false
                onBack()
            }) { Text("Forget") } },
            dismissButton = { TextButton(onClick = { forgetting = false }) { Text("Cancel") } })
    }
}

@Composable
private fun Heading(t: String) = Text(t, Modifier.padding(start = 16.dp, top = 20.dp, bottom = 4.dp),
    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)

@Composable
private fun Toggle(title: String, sub: String, on: Boolean, icon: ImageVector? = null, set: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(sub) },
        leadingContent = icon?.let { { Icon(it, null) } },
        trailingContent = { Switch(on, set) },
        modifier = Modifier.padding(0.dp),
    )
}
