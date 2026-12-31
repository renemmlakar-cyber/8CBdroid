package net.vash.ft8cbdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.vash.ft8cbdroid.audio.*
import net.vash.ft8cbdroid.operate.*
import net.vash.ft8cbdroid.core.CbCallsign
import net.vash.ft8cbdroid.core.context.*
import net.vash.ft8cbdroid.core.message.ManualPeer
import net.vash.ft8cbdroid.core.message.ManualMessage
import net.vash.ft8cbdroid.core.message.manualPeer
import net.vash.ft8cbdroid.core.audio.*
import net.vash.ft8cbdroid.core.message.UnpackResult
import net.vash.ft8cbdroid.core.recording.RecordedDecodeFlag
import kotlin.math.roundToInt
import net.vash.ft8cbdroid.lan.LanUiState
import net.vash.ft8cbdroid.protocol.LanPhase
import net.vash.ft8cbdroid.settings.StationSettingsUiState
import net.vash.ft8cbdroid.time.TimeUiState
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private val utcTime = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT).withZone(ZoneOffset.UTC)

data class ActivityMessage(val time: String, val message: String, val signal: String, val offset: Int,
    val detail: String, val peer: ManualPeer? = null, val context: CbActivityContext = CbActivityContext(),
    val localDecode: LiveDecodeRow? = null, val dt: String = "—", val isTx: Boolean = false)

/** Display selection only; the decoder still searches its complete audio passband. */
fun isOnRxFrequency(offset: Int, rxHz: Int): Boolean = kotlin.math.abs(offset.toLong() - rxHz.toLong()) <= 25L

/** Local estimates and desktop reports keep their source and confidence labels. */
fun activityMessages(source: OperatingSource, capture: CaptureUiState, lan: LanUiState, ownCall: String = ""): List<ActivityMessage> =
    if (source == OperatingSource.LOCAL) capture.live.rows.map { row ->
        ActivityMessage(utcTime.format(row.decode.slotStartUtc), when (val text = row.decode.message) {
            is UnpackResult.Decoded -> text.message.text
            is UnpackResult.Unsupported -> "Unsupported: ${text.reason}"
        }, row.decode.frame.estimatedSnrDb?.let { String.format(Locale.ROOT, "%+.0f", it) } ?: "—",
            row.decode.frame.audioFrequencyHz.roundToInt(), buildList {
                add("Local audio · estimated SNR · DT ${String.format(Locale.ROOT, "%+.2f", row.decode.deltaTimeSeconds)} s")
                if (RecordedDecodeFlag.UNKNOWN_HASH in row.decode.flags) add("Unknown hash")
                if (RecordedDecodeFlag.AMBIGUOUS_HASH in row.decode.flags) add("Ambiguous hash")
            }.joinToString(" · "), manualPeer(row, ownCall),
            (row.decode.message as? UnpackResult.Decoded)?.message?.let(CbOperatingContext::fromMessage) ?: CbActivityContext(), row,
            String.format(Locale.ROOT, "%+.1f", row.decode.deltaTimeSeconds))
    } else lan.connection.decodes.asReversed().map { row ->
        val time = row.utcMillisOfDay?.let { String.format(Locale.ROOT, "%02d:%02d:%02d", it / 3_600_000, it / 60_000 % 60, it / 1000 % 60) } ?: "—"
        ActivityMessage(time, row.message.ifEmpty { "(empty message)" }, String.format(Locale.ROOT, "%+d", row.snr),
            row.deltaFrequencyHz.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt(),
            listOfNotNull(if (row.isNew) "Desktop · live · ${row.mode}" else "Desktop · replay · ${row.mode}", if (row.offAir) "Off air" else null,
                if (row.lowConfidence) "Low confidence" else null).joinToString(" · "),
            context = CbOperatingContext.fromDesktopText(row.message))
    }

@Composable
fun OperatePanel(station: StationSettingsUiState, source: OperatingSource, capture: CaptureUiState,
    lan: LanUiState, time: TimeUiState, onDestination: (AppDestination) -> Unit,
    onReceive: () -> Unit, onMonitor: () -> Unit, onStop: () -> Unit,
    onView: (SpectrumView) -> Unit, spectrum: @Composable () -> Unit,
    profileName: String? = null, referenceFrequencyHz: Long = 27_265_000L, profileReady: Boolean = true,
    manual: ManualOperatingState = ManualOperatingState(), manualActions: ManualActions = ManualActions(),
    workedCalls: Set<String> = emptySet(), workedAvailable: Boolean = false, pendingQsos: Int = 0,
    onStopTx: () -> Unit = {}) {
    var filterName by rememberSaveable { mutableStateOf(ActivityFilter.ALL.name) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var detail by remember { mutableStateOf<ActivityMessage?>(null) }
    LaunchedEffect(source) { detail = null }
    val local = source == OperatingSource.LOCAL
    val filter = ActivityFilter.entries.firstOrNull { it.name == filterName } ?: ActivityFilter.ALL
    val receiving = if (local) capture.phase != CapturePhase.IDLE || capture.awaitingPermission else lan.active || lan.busy
    val ownCall = station.saved?.callsign.orEmpty()
    val rows = remember(source, capture.live.rows, lan.connection.decodes, ownCall) { activityMessages(source, capture, lan, ownCall) }
    val bandRows = rows.filter { it.context.matches(filter, ownCall, if (workedAvailable) workedCalls else emptySet()) }
    val sentRows = if (local) manual.sent.map { entry ->
        ActivityMessage(utcTime.format(java.time.Instant.ofEpochMilli(entry.utcMillis)), entry.text, "Tx",
            entry.frequencyHz.roundToInt(), "${entry.route.label} · RF unconfirmed · reference dial ${entry.referenceDialHz} Hz", isTx = true)
    } else emptyList()
    // Messages near the RX marker, messages addressed to this station, and our own transmissions.
    val rxRows = (rows.filter { (local && isOnRxFrequency(it.offset, capture.spectrumView.rxHz)) ||
        it.context.matches(ActivityFilter.TO_ME, ownCall, emptySet()) } + sentRows).sortedBy { it.time }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { onDestination(AppDestination.PROFILES) }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(0.dp)) {
                    Text(if (profileReady) "Profile: ${profileName ?: "Default"}" else "Profiles need attention",
                        style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                TextButton(onClick = { onDestination(AppDestination.AUDIO) }) { Text("Audio") }
                TextButton(onClick = { onDestination(AppDestination.SETTINGS) }) { Text("Settings") }
            }
            Surface(shape = MaterialTheme.shapes.small, border = BorderStroke(1.dp, RadioColors.line)) {
                Box(Modifier.padding(4.dp)) {
                    if (local) spectrum() else Box(Modifier.fillMaxWidth().height(108.dp), contentAlignment = Alignment.Center) {
                        Text("LAN carries messages, not waterfall audio.", style = MaterialTheme.typography.bodySmall, color = RadioColors.muted)
                    }
                    TextButton(onClick = { onDestination(if (local) AppDestination.CAPTURE else AppDestination.LAN) },
                        modifier = Modifier.align(Alignment.TopEnd).background(RadioColors.background.copy(alpha = .9f), MaterialTheme.shapes.small),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                        Text(if (local) "Expand ↗" else "Connection ↗", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            DecodeWindow("Band Activity", bandRows, 230.dp, ownCall, { detail = it },
                manualActions.answerDecode, local && !manual.busy && !manual.autoSequence.active,
                action = "Show: ${filter.name.replace('_', ' ')}", onAction = {
                    val choices = ActivityFilter.entries.filter { it != ActivityFilter.WORKED || workedAvailable }
                    filterName = choices[(choices.indexOf(filter) + 1) % choices.size].name
                })
            DecodeWindow("Rx Frequency", rxRows, 150.dp, ownCall, { detail = it },
                manualActions.answerDecode, local && !manual.busy && !manual.autoSequence.active)

            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                WsjtButton("Log QSO", true, Modifier.weight(1f)) { onDestination(AppDestination.LOGBOOK) }
                WsjtButton("Stop", receiving || manual.busy || manual.armed, Modifier.weight(1f), onClick = onStop)
                WsjtButton("Monitor", receiving || (profileReady && if (local) capture.canStart else lan.canStart),
                    Modifier.weight(1f), if (receiving) Color(0xFF39D353) else null) { if (!receiving) onReceive() }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                WsjtButton("Enable Tx", local && !manual.busy && (manual.armed || manual.canArm), Modifier.weight(1f),
                    if (manual.armed) Color(0xFFFF5252) else null, manualActions.enable)
                WsjtButton("Halt Tx", local && manual.hasTxOperation, Modifier.weight(1f), onClick = onStopTx)
                WsjtButton("Tune", local && manual.route.acoustic && manual.available && !manual.busy && manual.outputId != null,
                    Modifier.weight(1f), if (manual.phase == ManualPhase.TONE) Color(0xFFFF5252) else null, manualActions.tone)
            }
            if (pendingQsos > 0) Text("Logbook · $pendingQsos pending", style = MaterialTheme.typography.labelSmall, color = RadioColors.gold)

            val dial = if (local) referenceFrequencyHz else lan.connection.status?.dialFrequencyHz
            Surface(color = Color.Black, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(dial?.let { String.format(Locale.ROOT, "%.3f MHz", it / 1_000_000.0) } ?: "— MHz",
                        fontSize = 30.sp, fontFamily = FontFamily.Monospace, color = Color(0xFFFFE600))
                    TextButton(onClick = { onDestination(AppDestination.STATION) }) {
                        Text(if (ownCall.isBlank()) "Set station" else "$ownCall  ${station.saved?.grid.orEmpty()}", color = Color.White)
                    }
                }
            }
            if (local && (time.refreshWarning != null || !time.periodCorrected)) {
                TextButton(onClick = { onDestination(AppDestination.TIME) }) {
                    Text(time.clockLabel(), color = MaterialTheme.colorScheme.error)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OffsetField("Rx Hz", capture.spectrumView.rxHz, local, Modifier.weight(1f)) {
                    onView(capture.spectrumView.copy(cursor = OffsetCursor.RX).select(it.toFloat()))
                }
                OutlinedTextField(value = if (local) manual.frequency else "—", onValueChange = manualActions.frequency,
                    label = { Text("Tx Hz") }, singleLine = true, enabled = local,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
            }
            if (local) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(manual.peer, manualActions.peer, label = { Text("DX Call") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(manual.report, manualActions.report, label = { Text("Report") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                if (CbCallsign.isValid(manual.peer)) {
                    val division = CbCountries.lookup(manual.peer)
                    Text("DX country: CB ${division?.prefix ?: "—"} · ${division?.countryName ?: "Country unknown"}",
                        style = MaterialTheme.typography.labelSmall, color = RadioColors.muted)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = manual.period == SlotPeriod.EVEN, onClick = { manualActions.period(SlotPeriod.EVEN) }, label = { Text("Tx even") })
                    FilterChip(selected = manual.period == SlotPeriod.ODD, onClick = { manualActions.period(SlotPeriod.ODD) }, label = { Text("Tx odd") })
                }
                // Same order as the Tx1-Tx6 standard messages on the desktop.
                listOf(ManualMessage.REPLY, ManualMessage.REPORT, ManualMessage.ROGER,
                    ManualMessage.RR73, ManualMessage.SIGNOFF, ManualMessage.CQ).forEachIndexed { index, choice ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = manual.choice == choice, onClick = { manualActions.choose(choice) })
                        Text("Tx${index + 1}", Modifier.width(34.dp), style = MaterialTheme.typography.labelMedium)
                        Text(manual.templates[choice] ?: choice.label, fontFamily = FontFamily.Monospace,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Button(onClick = manualActions.send, enabled = manual.armed && !manual.busy, modifier = Modifier.fillMaxWidth()) { Text("Send one slot") }
                manual.queuedUtcMillis?.let { Text("Queued UTC: ${java.time.Instant.ofEpochMilli(it)}", style = MaterialTheme.typography.bodySmall) }
                manual.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                manual.notice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                manual.validation?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = RadioColors.muted) }
                if (manual.route.cat) Text("CAT PTT · ${manual.referenceDialHz} Hz · Send and AutoSeq key the radio",
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                TextButton(onClick = { showSettings = !showSettings }) { Text(if (showSettings) "Hide Tx settings" else "Tx settings and AutoSeq") }
                if (showSettings) {
                    TextButton(onClick = onMonitor, enabled = profileReady && !receiving && capture.canStart) { Text("Listen without decoding") }
                    ManualOperatingPanel(manual, manualActions)
                }
            } else Text("Local audio TX is disabled in LAN mode.", style = MaterialTheme.typography.bodySmall)
            (if (local) capture.error else lan.error ?: lan.connection.error)?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            if (local) Text(routeSummary(source, capture, manual), style = MaterialTheme.typography.bodySmall, color = RadioColors.olive)
            Text(time.sourceDescription, style = MaterialTheme.typography.labelSmall, color = RadioColors.muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Ft8PeriodStrip(time)
    }
    detail?.let { row ->
        AlertDialog(onDismissRequest = { detail = null }, title = { Text("Message details") }, text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(row.message, fontFamily = FontFamily.Monospace)
                Text("UTC ${row.time} · ${row.signal} dB · ${row.offset} Hz")
                Text(row.detail)
                if (!row.isTx) countryLabel(row.context).takeIf { it.isNotEmpty() }?.let { Text(it) }
            }
        }, confirmButton = { TextButton(onClick = { detail = null }) { Text("Close") } }, dismissButton = {
            if (!row.isTx && local) Row {
                TextButton(onClick = {
                    onView(capture.spectrumView.copy(cursor = OffsetCursor.RX).select(row.offset.toFloat())); detail = null
                }) { Text("→ RX") }
                row.peer?.let { peer -> TextButton(onClick = { manualActions.selectPeer(peer); detail = null }) { Text("Use peer") } }
            }
        })
    }
}

@Composable
private fun OffsetField(label: String, value: Int, enabled: Boolean, modifier: Modifier, onValue: (Int) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    OutlinedTextField(value = if (enabled) text else "—", onValueChange = { next ->
        if (next.length <= 4 && next.all { it in '0'..'9' }) { text = next; audioOffset(next)?.let(onValue) }
    }, label = { Text(label) }, enabled = enabled, isError = enabled && audioOffset(text) == null, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = modifier,
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace))
}

@Composable
private fun WsjtButton(label: String, enabled: Boolean, modifier: Modifier, active: Color? = null, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = modifier, shape = MaterialTheme.shapes.small,
        contentPadding = PaddingValues(horizontal = 4.dp),
        colors = ButtonDefaults.buttonColors(containerColor = active ?: Color(0xFFE6E6E6), contentColor = Color.Black)) {
        Text(label, maxLines = 1)
    }
}

/** A white decode list in the style of the desktop: green CQ, red for this station, yellow Tx. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DecodeWindow(title: String, rows: List<ActivityMessage>, height: Dp, ownCall: String,
    onOpen: (ActivityMessage) -> Unit, onAnswer: (LiveDecodeRow) -> Unit, canAnswer: Boolean,
    action: String? = null, onAction: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            action?.let { TextButton(onClick = onAction) { Text(it, style = MaterialTheme.typography.labelMedium) } }
        }
        Surface(Modifier.fillMaxWidth().height(height), color = Color.White, contentColor = Color.Black,
            border = BorderStroke(1.dp, RadioColors.line)) {
            Column {
                Text("  UTC     dB   DT   Freq   Message", Modifier.fillMaxWidth().background(Color(0xFFDDDDDD)).padding(horizontal = 4.dp),
                    fontFamily = FontFamily.Monospace, fontSize = 11.sp, maxLines = 1)
                LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                    itemsIndexed(rows) { _, row ->
                        val color = when {
                            row.isTx -> Color(0xFFFFFF66)
                            row.context.matches(ActivityFilter.TO_ME, ownCall, emptySet()) -> Color(0xFFFF8080)
                            row.context.matches(ActivityFilter.CQ, ownCall, emptySet()) -> Color(0xFF80FF80)
                            else -> Color.White
                        }
                        val answer = row.localDecode?.takeIf { canAnswer && row.peer != null }
                        val line = String.format(Locale.ROOT, "%s %3s %4s %4d %s",
                            row.time.replace(":", ""), row.signal, row.dt, row.offset, row.message)
                        Text(line, Modifier.fillMaxWidth().background(color)
                            .combinedClickable(onClickLabel = "Open message details", onClick = { onOpen(row) },
                                onLongClickLabel = answer?.let { "Answer ${row.peer?.callsign} with AutoSeq" },
                                onLongClick = answer?.let { { onAnswer(it) } })
                            .padding(horizontal = 4.dp, vertical = 3.dp),
                            fontFamily = FontFamily.Monospace, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** Only explicit sender identities supply country labels; destination-only reports keep their sender unknown. */
fun countryLabel(context: CbActivityContext): String = context.sender?.let {
    "From $it · CB ${context.division?.prefix ?: "—"} · ${context.division?.countryName ?: "Country unknown"}"
} ?: ""
