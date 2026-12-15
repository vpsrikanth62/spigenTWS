package app.spud.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.spud.*
import kotlinx.coroutines.delay
import kotlin.math.abs

/** Shows a short message with an optional action: text, action label, what the action does. */
typealias Notify = (String, String?, () -> Unit) -> Unit

private val quiet @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant

/** A screen opened from another one. */
@Composable
fun SubScreen(title: String, back: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = back)
    Scaffold(topBar = {
        TopAppBar({ Text(title) }, navigationIcon = { IconButton(back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } }, colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
    }) { inner ->
        Box(Modifier.padding(inner).fillMaxSize().verticalScroll(rememberScrollState()), Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 600.dp).padding(16.dp), Arrangement.spacedBy(14.dp), content = content)
        }
    }
}

@Composable
private fun Warning(text: String, button: String? = null, onClick: () -> Unit = {}) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = if (button != null) 4.dp else 12.dp)) {
            Text(text, color = MaterialTheme.colorScheme.onSecondaryContainer)
            if (button != null) TextButton(onClick, Modifier.align(Alignment.End)) { Text(button) }
        }
    }
}

@Composable
private fun SwitchRow(title: String, note: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).toggleable(on, role = Role.Switch, onValueChange = onChange).heightIn(min = 56.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) { Text(title); Text(note, color = quiet, style = MaterialTheme.typography.bodyMedium) }
        Switch(on, null)
    }
}

// MARK: Scenes

@Composable
fun ScenesSection(s: BudsState, buds: Buds, notify: Notify) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    fun problem(name: String, except: String? = null) = if (s.scenes.any { it.id != except && it.name.equals(name.trim(), true) }) "That name is already used." else null

    Section("Scenes", trailing = { if (s.scenes.isNotEmpty()) TextButton({ editing = true }) { Text("Edit") } }) {
        Row(Modifier.horizontalScroll(rememberScrollState()).height(IntrinsicSize.Max), Arrangement.spacedBy(10.dp)) {
            s.scenes.forEach { scene ->
                SceneCard(scene, scene.matches(s)) {
                    val before = buds.apply(scene)
                    notify("${scene.name} is on", "Undo") { before?.let(buds::apply) }
                }
            }
            OutlinedCard({ naming = true }, Modifier.width(132.dp).fillMaxHeight(), shape = MaterialTheme.shapes.medium) {
                Column(Modifier.fillMaxSize().padding(14.dp), Arrangement.Center) {
                    Icon(Icons.Rounded.Add, null, tint = quiet)
                    Text("Save current settings", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }

    if (naming) NameDialog("Save scene", "", "Save", { naming = false }, { problem(it) }) { name ->
        buds.currentAsScene(name.trim())?.let { buds.setScenes(s.scenes + it) }
        notify("Saved ${name.trim()}", null) {}
    }
    renaming?.let { id ->
        val scene = s.scenes.firstOrNull { it.id == id } ?: return@let
        NameDialog("Rename scene", scene.name, "Rename", { renaming = null }, { problem(it, id) }) { name ->
            buds.setScenes(s.scenes.map { if (it.id == id) it.copy(name = name.trim()) else it })
        }
    }
    if (editing) ModalBottomSheet({ editing = false }, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Text("Edit scenes", Modifier.padding(horizontal = 24.dp, vertical = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            s.scenes.forEach { scene ->
                SceneRow(
                    scene, rename = { renaming = scene.id },
                    update = { buds.currentAsScene(scene.name)?.let { now -> buds.setScenes(s.scenes.map { if (it.id == scene.id) now.copy(id = scene.id) else it }) } },
                    delete = { val before = s.scenes; buds.setScenes(before - scene); editing = false; notify("Deleted ${scene.name}", "Undo") { buds.setScenes(before) } },
                )
            }
            val missing = BudScene.defaults.filter { d -> s.scenes.none { it.id == d.id } }
            if (missing.isNotEmpty()) TextButton({ buds.setScenes(s.scenes + missing) }, Modifier.padding(horizontal = 12.dp)) { Text("Bring back deleted default scenes") }
        }
    }
}

@Composable
private fun SceneCard(scene: BudScene, active: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val container by animateColorAsState(if (active) colors.primary else colors.surfaceContainerHigh, label = "scene")
    Column(
        Modifier.width(144.dp).fillMaxHeight().clip(MaterialTheme.shapes.medium).background(container)
            .selectable(active, role = Role.Button) { if (!active) { haptics.performHapticFeedback(HapticFeedbackType.ContextClick); onClick() } }.padding(14.dp),
        Arrangement.spacedBy(4.dp),
    ) {
        Text(scene.name, color = if (active) colors.onPrimary else colors.onSurface, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(scene.summary, color = if (active) colors.onPrimary else colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, minLines = 2, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SceneRow(scene: BudScene, rename: () -> Unit, update: () -> Unit, delete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(scene.name); Text(scene.summary, color = quiet, style = MaterialTheme.typography.bodyMedium) }
        Box {
            IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "Options for ${scene.name}") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("Rename") }, { menu = false; rename() })
                DropdownMenuItem({ Text("Update to current settings") }, { menu = false; update() })
                DropdownMenuItem({ Text("Delete") }, { menu = false; delete() })
            }
        }
    }
}

// MARK: Find my EQ

@Composable
fun FindEqBanner(open: () -> Unit) {
    Surface(open, Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(Modifier.padding(18.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            Icon(Icons.Rounded.Hearing, null, Modifier.size(28.dp), MaterialTheme.colorScheme.onSecondaryContainer)
            Column(Modifier.weight(1f)) {
                Text("Find my EQ", style = MaterialTheme.typography.titleMedium)
                Text("Compare sounds with your own music. About 3 minutes.", style = MaterialTheme.typography.bodyMedium)
            }
            Icon(Icons.Rounded.ChevronRight, null)
        }
    }
}

@Composable
fun EqTestScreen(s: BudsState, buds: Buds, close: () -> Unit, notify: Notify) {
    val test = s.eqTest
    var leaving by rememberSaveable { mutableStateOf(false) }
    fun leave() { buds.endEqTest(null); close() }
    val back = { if (test != null && test.finder.round > 0) leaving = true else leave() }
    BackHandler(onBack = back)

    Scaffold(topBar = {
        TopAppBar({ Text("Find my EQ") }, navigationIcon = { IconButton(back) { Icon(Icons.Rounded.Close, "Stop") } }, colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
    }) { inner ->
        BoxWithConstraints(Modifier.padding(inner).fillMaxSize(), Alignment.TopCenter) {
            // In landscape there is no room to pin the buttons, so the whole page scrolls instead.
            val short = maxHeight < 560.dp
            Column(Modifier.widthIn(max = 520.dp).then(if (short) Modifier.fillMaxWidth().verticalScroll(rememberScrollState()) else Modifier.fillMaxSize()).padding(horizontal = 24.dp, vertical = 12.dp)) {
                when {
                    s.link != Link.Ready -> Column(if (short) Modifier.fillMaxWidth() else Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Text("Reconnecting to your earbuds", Modifier.padding(top = 24.dp), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                        Text("Your answers are kept.", color = quiet)
                    }
                    test == null -> EqIntro(short, s.audioHere == false, buds::startEqTest)
                    !test.finder.isDone -> EqRound(short, test, buds)
                    else -> EqResult(short, s, test, buds, ::leave) { name -> buds.endEqTest(name); close(); notify("$name is on", null) {} }
                }
            }
        }
    }
    if (leaving) AlertDialog(
        { leaving = false }, title = { Text("Stop the test?") }, text = { Text("Your answers are lost and your old equalizer comes back.") },
        confirmButton = { TextButton({ leaving = false; leave() }) { Text("Stop") } }, dismissButton = { TextButton({ leaving = false }) { Text("Keep going") } },
    )
}

/** The part between the title and the buttons. */
@Composable
private fun ColumnScope.body(short: Boolean) = if (short) Modifier.fillMaxWidth().padding(vertical = 20.dp) else Modifier.weight(1f).verticalScroll(rememberScrollState())

@Composable
private fun ColumnScope.EqIntro(short: Boolean, audioElsewhere: Boolean, start: () -> Unit) {
    val audio = LocalContext.current.getSystemService(android.media.AudioManager::class.java)
    var music by remember { mutableStateOf(audio.isMusicActive) }
    LaunchedEffect(Unit) { while (true) { music = audio.isMusicActive; delay(700) } }
    Column(body(short), Arrangement.spacedBy(20.dp, Alignment.CenterVertically)) {
        Text("Let your ears decide", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
        listOf(
            Icons.Rounded.MusicNote to "Play a song you know well in your music app, then come back here.",
            Icons.AutoMirrored.Rounded.VolumeUp to "Set a comfortable volume and leave it alone.",
            Icons.AutoMirrored.Rounded.CompareArrows to "Compare A and B eight times. There are no wrong answers.",
        ).forEach { (icon, text) -> Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { Icon(icon, null, tint = MaterialTheme.colorScheme.primary); Text(text) } }
    }
    Text(if (music) "Music is playing. Ready when you are." else if (audioElsewhere) "Start a song on the device your earbuds are connected to." else "No music yet. Start a song first.", Modifier.fillMaxWidth().padding(bottom = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = quiet, textAlign = TextAlign.Center)
    Button(start, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = music || audioElsewhere || BuildConfig.DEBUG) { Text("Start") }
}

@Composable
private fun ColumnScope.EqRound(short: Boolean, test: EqTest, buds: Buds) {
    val progress by animateFloatAsState(test.finder.round / EqFinder.ROUNDS.toFloat(), label = "progress")
    Text("Round ${test.finder.round + 1} of ${EqFinder.ROUNDS}", color = quiet)
    LinearProgressIndicator({ progress }, Modifier.fillMaxWidth().padding(top = 8.dp).clearAndSetSemantics {})
    Column(body(short), Arrangement.spacedBy(20.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Text("Which sounds better to you?", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Row(Modifier.selectableGroup(), Arrangement.spacedBy(12.dp)) {
            ListenButton("A", test.playing == 0, Modifier.weight(1f)) { buds.listen(0) }
            ListenButton("B", test.playing == 1, Modifier.weight(1f)) { buds.listen(1) }
        }
        Text(if (test.heard.size < 2) "Tap B to hear the other one." else "Switch as often as you like, then choose.", color = quiet, textAlign = TextAlign.Center)
    }
    val ready = test.heard.size == 2
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button({ buds.answerEqTest(EqFinder.Answer.A) }, Modifier.weight(1f).heightIn(min = 56.dp), ready) { Text("A is better") }
        Button({ buds.answerEqTest(EqFinder.Answer.B) }, Modifier.weight(1f).heightIn(min = 56.dp), ready) { Text("B is better") }
    }
    FilledTonalButton({ buds.answerEqTest(EqFinder.Answer.Same) }, Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp), ready) { Text("About the same") }
    TextButton(buds::backEqTest, Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp), test.finder.round > 0) { Text("Previous round") }
}

@Composable
private fun ListenButton(label: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val container by animateColorAsState(if (on) colors.secondaryContainer else colors.surfaceContainer, label = "listen")
    Column(
        modifier.heightIn(min = 132.dp).clip(MaterialTheme.shapes.large).background(container)
            .border(2.dp, if (on) colors.secondary else colors.outlineVariant, MaterialTheme.shapes.large)
            .selectable(on, role = Role.RadioButton) { haptics.performHapticFeedback(HapticFeedbackType.ContextClick); onClick() }.padding(12.dp),
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        Text(label, style = if (label.length == 1) MaterialTheme.typography.displayMedium else MaterialTheme.typography.titleLarge)
        Row(Modifier.padding(top = 6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            Icon(if (on) Icons.AutoMirrored.Rounded.VolumeUp else Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
            Text(if (on) "Playing" else "Listen", style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun ColumnScope.EqResult(short: Boolean, s: BudsState, test: EqTest, buds: Buds, discard: () -> Unit, save: (String) -> Unit) {
    val taken = (s.saved.map { it.name } + Preset.tuned.map { it.name } + Preset.builtIn.map { it.name }).map { it.lowercase() }
    var name by rememberSaveable { mutableStateOf((sequenceOf("My EQ") + generateSequence(2) { it + 1 }.map { "My EQ $it" }).first { it.lowercase() !in taken }) }
    val used = name.trim().lowercase() in taken
    Column(body(short), Arrangement.spacedBy(18.dp, Alignment.CenterVertically)) {
        Text("Here’s your EQ", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
        Text(
            if (test.finder.answers.all { it == EqFinder.Answer.Same }) "You didn’t have a clear preference, so this is the neutral Reference curve." else "Compare it with what you had. Both play at about the same loudness.",
            color = quiet,
        )
        EqCurve(test.finder.result, Modifier.fillMaxWidth().height(90.dp))
        Row(Modifier.selectableGroup(), Arrangement.spacedBy(12.dp)) {
            ListenButton("Before", test.playing == 0, Modifier.weight(1f)) { buds.listen(0) }
            ListenButton("New", test.playing == 1, Modifier.weight(1f)) { buds.listen(1) }
        }
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true, isError = used, supportingText = { if (used) Text("That name is already used.") })
    }
    Button({ save(name.trim()) }, Modifier.fillMaxWidth().heightIn(min = 56.dp), name.isNotBlank() && !used) { Text("Save and use") }
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
        TextButton(buds::backEqTest, Modifier.heightIn(min = 48.dp)) { Text("Previous round") }
        TextButton(discard, Modifier.heightIn(min = 48.dp)) { Text("Discard") }
    }
}

// MARK: Mic guard

/**
 * Android does not let an app choose the microphone for other apps. The earbuds' own "Phone
 * calls" setting does the job for good, so this explains it and shows whether it worked.
 */
@Composable
fun MicSection(micInUse: Boolean?, openBluetooth: () -> Unit) = Section("Mic guard") {
    val on = micInUse == false
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Icon(if (on) Icons.Rounded.CheckCircle else Icons.Rounded.Mic, null, tint = if (on) MaterialTheme.colorScheme.primary else quiet)
        Column(Modifier.weight(1f)) {
            Text(when (micInUse) { true -> "Apps can use your earbuds’ microphone"; false -> "On: your earbuds are for listening only"; null -> "Not known yet" })
            Text(
                if (on) "Calls use the phone’s own microphone and speaker. Turn “Phone calls” back on in Bluetooth settings to take calls with your earbuds."
                else "When one does, music drops to call quality. To prevent it, open Bluetooth settings, tap the gear next to your earbuds and turn off “Phone calls”. Calls then use the phone itself.",
                color = quiet, style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    FilledTonalButton(openBluetooth, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Open Bluetooth settings") }
}

// MARK: Battery

@Composable
fun BatteryScreen(p: PowerState, connected: Boolean, power: Power, back: () -> Unit) = SubScreen("Battery", back) {
    val context = LocalContext.current
    var days by rememberSaveable { mutableIntStateOf(1) }
    var readings by rememberSaveable { mutableStateOf(false) }
    var erasing by rememberSaveable { mutableStateOf(false) }
    var allowed by remember { mutableStateOf(power.canNotify()) }
    LifecycleResumeEffect(Unit) { allowed = power.canNotify(); power.refresh(); onPauseOrDispose {} }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = power.canNotify() }
    val sum = p.summary
    val left = sum.hoursLeft.takeIf { connected }

    Column(Modifier.padding(horizontal = 4.dp, vertical = 6.dp)) {
        Text(
            when { left != null -> "About ${BatteryHistory.duration(left)} left"; sum.fullCharge != null -> "Lasts about ${BatteryHistory.duration(sum.fullCharge)}"; else -> "Learning your battery" },
            style = MaterialTheme.typography.headlineMedium,
        )
        Text(
            buildList {
                when {
                    sum.fullCharge != null && left != null -> add("A full charge lasts about ${BatteryHistory.duration(sum.fullCharge)}.")
                    sum.fullCharge != null -> add("On a full charge, from the last 30 days.")
                    left != null -> add("Based on this session. Estimates improve as you listen.")
                    else -> add("Keep listening. An estimate appears after about 20 to 30 minutes.")
                }
                if (sum.faster != null) add("The ${sum.faster.title.lowercase()} earbud drains ${sum.fasterBy}% faster.")
                sum.fullChargeBefore?.let { add("Earlier it lasted about ${BatteryHistory.duration(it)}.") }
            }.joinToString(" "),
            Modifier.padding(top = 6.dp), color = quiet,
        )
    }
    Section("History") {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf(1 to "24 hours", 7 to "7 days", 30 to "30 days").forEachIndexed { i, (d, label) ->
                SegmentedButton(days == d, { days = d }, SegmentedButtonDefaults.itemShape(i, 3), Modifier.heightIn(min = 48.dp), icon = {}) { Text(label, maxLines = 1) }
            }
        }
        BatteryChart(p.samples, days, if (p.alertsOn) p.threshold else null)
        if (p.samples.isNotEmpty()) Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            TextButton({ readings = !readings }) { Text(if (readings) "Hide readings" else "Show readings") }
            TextButton({ erasing = true }) { Text("Erase history") }
        }
        if (readings) Readings(p.samples.filter { it.time >= System.currentTimeMillis() / 1000 - days * 86_400L }.takeLast(60).reversed())
    }
    Section("Alerts") {
        SwitchRow("Low battery alert", "Also tells you when one earbud runs down much faster.", p.alertsOn) { on ->
            power.setAlerts(on)
            if (on && !allowed && Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (p.alertsOn) {
            Text("Warn at", style = MaterialTheme.typography.labelLarge, color = quiet)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                BatteryAlerts.THRESHOLDS.forEachIndexed { i, t ->
                    SegmentedButton(p.threshold == t, { power.setThreshold(t) }, SegmentedButtonDefaults.itemShape(i, 3), Modifier.heightIn(min = 48.dp), icon = {}) { Text("$t%") }
                }
            }
            if (!allowed) Warning("Notifications for Spud are off, so alerts can’t appear.", "Open settings") {
                context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
            }
            Text("Checks about every 15 minutes while your earbuds are connected to this phone. Battery saver can delay it.", color = quiet, style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (erasing) AlertDialog(
        { erasing = false }, title = { Text("Erase battery history?") }, text = { Text("Estimates start over. Your earbuds’ settings stay the same.") },
        confirmButton = { TextButton({ erasing = false; power.erase() }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Erase") } },
        dismissButton = { TextButton({ erasing = false }) { Text("Cancel") } },
    )
}

@Composable
private fun timeText(seconds: Long, withDate: Boolean): String =
    DateUtils.formatDateTime(LocalContext.current, seconds * 1000, DateUtils.FORMAT_SHOW_TIME or if (withDate) DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_NO_YEAR else 0)

private fun levelText(v: Int?, charging: Boolean) = if (v == null) "–" else "$v%" + if (charging) ", charging" else ""

@Composable
private fun Readings(samples: List<BatterySample>) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Row { Text("Time", Modifier.weight(1.4f), color = quiet); Text("Left", Modifier.weight(1f), color = quiet); Text("Right", Modifier.weight(1f), color = quiet) }
    samples.forEach { s ->
        Row(Modifier.semantics(mergeDescendants = true) {}) {
            Text(timeText(s.time, true), Modifier.weight(1.4f)); Text(levelText(s.left, s.leftCharging), Modifier.weight(1f)); Text(levelText(s.right, s.rightCharging), Modifier.weight(1f))
        }
    }
}

/** Drag across the chart to read any moment. The reading sits above, where a finger can't hide it. */
@Composable
private fun BatteryChart(samples: List<BatterySample>, days: Int, threshold: Int?) {
    val now = System.currentTimeMillis() / 1000
    val since = now - days * 86_400L
    val shown = remember(samples, days) { samples.filter { it.time >= since } }
    if (shown.isEmpty()) {
        Text(if (samples.isEmpty()) "Battery levels appear here as you use your earbuds." else "No readings in this period.", Modifier.fillMaxWidth().padding(vertical = 48.dp), color = quiet, textAlign = TextAlign.Center)
        return
    }
    var picked by remember(shown) { mutableStateOf<BatterySample?>(null) }
    val reading = picked ?: shown.last()
    val colors = MaterialTheme.colorScheme
    val brand = LocalBudColors.current
    val measurer = rememberTextMeasurer()
    val small = MaterialTheme.typography.labelSmall.copy(color = colors.onSurfaceVariant)
    val ticks = (0..2).map { since + (now - since) * it / 2 }
    val tickText = ticks.mapIndexed { i, t -> if (i == 2) "Now" else if (days == 1) timeText(t, false) else DateUtils.formatDateTime(LocalContext.current, t * 1000, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_NO_YEAR) }

    Column {
        Text(if (picked == null) "Latest, ${timeText(reading.time, days > 1)}" else timeText(reading.time, days > 1), color = quiet, style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.padding(top = 4.dp, bottom = 10.dp), Arrangement.spacedBy(22.dp)) {
            Side.entries.forEach { side ->
                Row(Modifier.semantics(mergeDescendants = true) {}, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    Box(Modifier.size(16.dp, 4.dp).clip(CircleShapeSmall).background(if (side == Side.Left) brand.leftLine else brand.rightLine))
                    Text(levelText(reading.level(side), reading.charging(side)), style = MaterialTheme.typography.titleMedium)
                    Text(side.title, color = quiet)
                }
            }
        }
        val description = "Battery over the last " + (if (days == 1) "24 hours" else "$days days") + ". Latest: left ${levelText(shown.last().left, false)}, right ${levelText(shown.last().right, false)}. Use Show readings for every value."
        Canvas(
            Modifier.fillMaxWidth().height(200.dp).semantics { contentDescription = description }.pointerInput(shown) {
                fun pick(x: Float) { val w = size.width - 40.dp.toPx(); val t = since + (x / w).coerceIn(0f, 1f) * (now - since); picked = shown.minBy { abs(it.time - t) } }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    // Sideways drags read the chart; vertical ones still scroll the page.
                    val start = awaitHorizontalTouchSlopOrCancellation(down.id) { c, _ -> c.consume(); pick(c.position.x) }
                    if (start != null) { horizontalDrag(start.id) { it.consume(); pick(it.position.x) }; picked = null }
                }
            },
        ) {
            val w = size.width - 40.dp.toPx(); val h = size.height - 22.dp.toPx(); val top = 6.dp.toPx()
            fun x(t: Long) = (t - since).toFloat() / (now - since) * w
            fun y(v: Int) = top + (1 - v / 100f) * (h - top)
            listOf(0, 25, 50, 75, 100).forEach { v ->
                drawLine(colors.outlineVariant, Offset(0f, y(v)), Offset(w, y(v)), 1.dp.toPx())
                val label = measurer.measure("$v%", small); drawText(label, topLeft = Offset(size.width - label.size.width, y(v) - label.size.height / 2))
            }
            tickText.forEachIndexed { i, text ->
                val label = measurer.measure(text, small)
                drawText(label, topLeft = Offset((x(ticks[i]) - label.size.width * i / 2f).coerceAtLeast(0f), size.height - label.size.height))
            }
            if (threshold != null) drawLine(colors.onSurfaceVariant, Offset(0f, y(threshold)), Offset(w, y(threshold)), 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())))
            Side.entries.forEach { side ->
                val color = if (side == Side.Left) brand.leftLine else brand.rightLine
                BatteryHistory.segments(shown, side, since).forEach { points ->
                    if (points.size == 1) drawCircle(color, 4.dp.toPx(), Offset(x(points[0].first), y(points[0].second)))
                    else drawPath(Path().apply { points.forEachIndexed { i, (t, v) -> if (i == 0) moveTo(x(t), y(v)) else lineTo(x(t), y(v)) } }, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
                picked?.let { p -> p.level(side)?.let { v ->
                    drawCircle(colors.surfaceContainer, 7.dp.toPx(), Offset(x(p.time), y(v))); drawCircle(color, 5.dp.toPx(), Offset(x(p.time), y(v)))
                } }
            }
            picked?.let { drawLine(colors.onSurfaceVariant, Offset(x(it.time), top), Offset(x(it.time), h), 1.dp.toPx()) }
        }
        if (threshold != null) Text("Dashed line: alert at $threshold%", Modifier.padding(top = 8.dp), color = quiet, style = MaterialTheme.typography.bodySmall)
    }
}

private val CircleShapeSmall = androidx.compose.foundation.shape.CircleShape

// MARK: Find my buds

@Composable
fun FindScreen(s: BudsState, buds: Buds, f: FinderState, finder: Finder, back: () -> Unit) = SubScreen("Find my buds", back) {
    val context = LocalContext.current
    var ear by rememberSaveable { mutableStateOf(Ear.Both) }
    var confirming by rememberSaveable { mutableStateOf(false) }
    var located by remember { mutableStateOf(finder.canLocate()) }
    LifecycleResumeEffect(Unit) { located = finder.canLocate(); buds.trackSignal(true); onPauseOrDispose { buds.trackSignal(false); finder.stop() } }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { located = finder.canLocate(); if (s.link == Link.Ready) finder.saw(locate = true) }

    Section("How close") {
        val signal = s.signal
        val near = signal?.let(Proximity::of)
        val strength by animateFloatAsState(signal?.let { Proximity.strength(it).toFloat() } ?: 0f, label = "signal")
        Text(near?.title ?: if (s.link == Link.Ready) "Measuring…" else "Out of range", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.headlineMedium)
        LinearProgressIndicator({ strength }, Modifier.fillMaxWidth().height(10.dp).clearAndSetSemantics {})
        Text(if (s.link == Link.Ready) "Walk around slowly. The bar fills as you get closer; walls and furniture weaken it." else "They may be in a closed case, out of battery or too far away. Spud keeps looking for a while.", color = quiet)
        if (s.link == Link.NotFound) FilledTonalButton(buds::start, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Search again") }
    }
    Section("Play a sound") {
        val canPlay = s.audioHere == true
        Text(
            when { f.playing != null -> "Playing. It starts quiet and gets loud."; canPlay -> "Take the earbuds out of your ears first. The sound gets loud."; else -> "This needs the earbuds’ audio connected to this phone." },
            color = quiet,
        )
        f.problem?.let { Warning(it) }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            Ear.entries.forEachIndexed { i, e ->
                SegmentedButton(ear == e, { ear = e; if (f.playing != null) finder.play(e) }, SegmentedButtonDefaults.itemShape(i, 3), Modifier.heightIn(min = 48.dp), icon = {}) { Text(e.title) }
            }
        }
        if (f.playing != null) Button(finder::stop, Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Stop") }
        else Button({ confirming = true }, Modifier.fillMaxWidth().heightIn(min = 56.dp), canPlay) { Text("Play sound") }
    }
    Section("Last seen") {
        Text(
            if (s.link == Link.Ready) "Connected now"
            else f.time?.let { DateUtils.getRelativeDateTimeString(context, it, DateUtils.MINUTE_IN_MILLIS, DateUtils.WEEK_IN_MILLIS, 0).toString() } ?: "Not seen yet by this phone",
        )
        if (f.latitude != null && f.longitude != null) OutlinedButton({
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:${f.latitude},${f.longitude}?q=${f.latitude},${f.longitude}(Earbuds)"))) }
        }, Modifier.heightIn(min = 48.dp)) { Icon(Icons.Rounded.Place, null); Spacer(Modifier.width(8.dp)); Text("Open in Maps") }
        SwitchRow("Remember where they were", "Saves this phone’s location when you open Spud with the earbuds connected. It stays on this phone.", f.remembers) { on ->
            finder.setRemembers(on)
            if (on && !located) ask.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            else if (on && s.link == Link.Ready) finder.saw(locate = true)
        }
        if (f.remembers && !located) Warning("Location access is off for Spud.", "Open settings") {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        }
    }
    if (confirming) AlertDialog(
        { confirming = false }, icon = { Icon(Icons.Rounded.Hearing, null) }, title = { Text("Are the earbuds out of your ears?") },
        text = { Text("The sound gets loud enough to hear across a room and could hurt your hearing.") },
        confirmButton = { TextButton({ confirming = false; finder.play(ear) }) { Text("Yes, play it") } }, dismissButton = { TextButton({ confirming = false }) { Text("Cancel") } },
    )
}
