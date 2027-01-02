package app.copilot.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.copilot.android.*
import app.copilot.core.*
import kotlinx.coroutines.delay

/** Finds out what this cluster really draws. Every frame is a documented one, and it only works at a standstill. */
@Composable fun LabScreen(c: Copilot, s: Settings, back: () -> Unit) {
    val link by c.link.state.collectAsStateWithLifecycle()
    val tel by c.link.telemetry.collectAsStateWithLifecycle()
    val live by c.live.collectAsStateWithLifecycle()
    val log by c.link.log.collectAsStateWithLifecycle()
    var icon by remember { mutableIntStateOf(1) }
    var countdown by remember { mutableStateOf(false) }
    var big by remember { mutableStateOf<TextSlot?>(null) }
    var bigAsk by remember { mutableStateOf<TextSlot?>(null) }
    var warn by remember { mutableStateOf(0) }
    var plain by remember { mutableStateOf(false) }
    var popText by remember { mutableStateOf("SIDE LANES") }
    var label by remember { mutableStateOf<Frames.CallLabel?>(null) }
    var labelAsk by remember { mutableStateOf<Frames.CallLabel?>(null) }
    var doing by remember { mutableStateOf<String?>(null) }
    val blocked = remember(link, tel, live.source) { c.labBlocked() }
    DisposableEffect(Unit) { onDispose { c.labShow(null) } }

    fun nav(i: Int, m: Double) = Frames.nav(i, m, Frames.eta(java.time.LocalTime.now()), 5_300.0)
    fun edit(f: (EngineConfig) -> EngineConfig) = c.store.edit { it.copy(engine = f(it.engine)) }
    LaunchedEffect(countdown) {
        if (!countdown) return@LaunchedEffect
        for (m in 200 downTo 0 step 5) { c.labShow(Frames.nav(4, m.toDouble(), "", 5_300.0, stepM = 5)); delay(400) }
        countdown = false
    }
    LaunchedEffect(big) {
        val how = big ?: return@LaunchedEffect
        val call = how == TextSlot.CALL_SCREEN
        if (how == TextSlot.POPUP && plain) {
            // Exactly what a warning sends when no directions are running.
            c.labShow(Frames.nav(Frames.NO_ICON, 0.0, Frames.eta(java.time.LocalTime.now()), 0.0))
            for (line in Engine.SIDE_LANES) { repeat(3) { c.labSend(Frames.message(line)); delay(200) }; delay(2_400) }
            delay(Engine.POPUP_MS - 3_000); c.labShow(null)
            big = null; plain = false
            return@LaunchedEffect
        }
        if (how == TextSlot.POPUP) {
            c.labShow(nav(4, 450.0)); delay(2_000)
            c.labShow(nav(Frames.NO_ICON, 450.0)); repeat(3) { c.labSend(Frames.message(popText)); delay(200) }
            delay(2_400); c.labShow(nav(4, 450.0))
            if (popText == Engine.SIDE_LANES[0]) repeat(3) { c.labSend(Frames.message(Engine.SIDE_LANES[1])); delay(200) }
            delay(Engine.POPUP_MS - 3_000)
            bigAsk = how; big = null
            return@LaunchedEffect
        }
        try {
            c.labShow(nav(4, 450.0)); delay(2_000)
            if (call) { c.labHold(); c.labSend(Frames.navEnd()); delay(300); repeat(3) { c.labSend(Frames.call("SIDE LANES", true, s.engine.callLabel)); delay(1_000) } }
            else {
                c.labShow(Frames.words(4, "SIDE", "LANES", "SLOW")); delay(3_000)
                c.labShow(Frames.words(Turn.ARRIVE.icon, "ITS", "DONE", "BRO")); delay(3_000)
            }
        } finally { if (call) c.labEndCall() }
        c.labShow(nav(4, 450.0))
        bigAsk = how; big = null
    }
    LaunchedEffect(warn) {
        if (warn == 0) return@LaunchedEffect
        fun bang(words: String) = Frames.nav(Frames.NO_ICON, 450.0, words.padEnd(6), 5_300.0)
        c.labShow(nav(4, 450.0)); delay(1_500)
        if (warn == 1) for (w in listOf("SIDE", "LANES", "SLOW")) { c.labShow(bang(w)); delay(1_250) }
        else { c.labShow(bang("SLOW")); c.labSend(Frames.message(Engine.INSIST)); delay(3_000); c.labShow(nav(4, 450.0)); delay(Engine.POPUP_MS) }
        c.labShow(null); warn = 0
    }
    LaunchedEffect(label) {
        val l = label ?: return@LaunchedEffect
        try {
            c.labShow(nav(4, 450.0)); delay(1_500)
            c.labHold(); c.labSend(Frames.navEnd()); delay(300)
            repeat(5) { c.labSend(Frames.call("SIDE LANES", true, l)); delay(1_000) }
        } finally { c.labSend(Frames.call("", false, l)); c.labEndCall() }
        c.labShow(nav(4, 450.0))
        labelAsk = l; label = null
    }
    fun verdict(ok: Boolean) {
        c.store.edit { val icons = it.icons + (icon to ok); it.copy(icons = icons, engine = it.engine.copy(badIcons = icons.filterValues { v -> !v }.keys)) }
        if (icon < 52) { icon++; c.labShow(nav(icon, icon.toDouble() * 10)) }
    }

    val ready = blocked == null
    Page("Parked test", back) {
        if (blocked != null) Group { Cell(blocked, "Then the tests below unlock.") { Dot(Amber) } }
        Group("1. Arrows", "The distance shows the icon number times ten, so photos label themselves: 270M is icon 27. Wrong ones: ${s.engine.badIcons.sorted().joinToString().ifEmpty { "none" }}.") {
            Column(Modifier.padding(18.dp), Arrangement.spacedBy(14.dp)) {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { Text("Icon $icon", style = T.head); Text("${s.icons.size} of 52 checked", style = T.small, color = muted) }
                Text(Icons.meanings[icon].orEmpty(), style = T.body, color = muted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Secondary("Previous", Modifier.weight(1f), icon > 1) { icon--; c.labShow(nav(icon, icon * 10.0)) }
                    Secondary("Next", Modifier.weight(1f), icon < 52) { icon++; c.labShow(nav(icon, icon * 10.0)) }
                }
                Primary("Show on cluster", enabled = ready) { c.labShow(nav(icon, icon * 10.0)) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Secondary("Looks right", Modifier.weight(1f), ready) { verdict(true) }
                    Secondary("Wrong", Modifier.weight(1f), ready) { verdict(false) }
                }
            }
        }
        Group("2. Countdown", "Falls from 200 m to 0. It should be smooth, and your speed should stay 0.") {
            Cell(if (countdown) "Counting down…" else "Start countdown", enabled = ready && !countdown, onClick = { countdown = true })
        }
        Group("3. Text", "Try each while watching the cluster. Other places for text, if none of test 4 reads well.") {
            listOf(TextSlot.BOTH, TextSlot.MESSAGE, TextSlot.MISSED_CALL, TextSlot.ETA_FIELD).forEachIndexed { i, slot ->
                if (i > 0) Line()
                Cell(slot.label, enabled = ready, onClick = {
                    doing = slot.name
                    when (slot) {
                        TextSlot.BOTH -> { c.labShow(Frames.nav(4, 450.0, "DONE", 5_300.0)); c.labSend(Frames.message(Engine.ARRIVED_TEXT)) }
                        TextSlot.ETA_FIELD -> c.labShow(Frames.nav(4, 450.0, "SLOW  ", 5_300.0))
                        else -> { c.labShow(nav(4, 450.0)); c.labSend(if (slot == TextSlot.MESSAGE) Frames.message(Engine.ARRIVED_TEXT) else Frames.missedCall(Engine.ARRIVED_TEXT, 1)) }
                    }
                }) { if (s.engine.textSlot == slot) Text("In use", style = T.label, color = Green) }
            }
        }
        doing?.let { d ->
            val slot = TextSlot.valueOf(d)
            Group("Did the cluster show ${when (slot) { TextSlot.ETA_FIELD -> "SLOW"; TextSlot.BOTH -> "DONE or ${Engine.ARRIVED_TEXT}"; else -> Engine.ARRIVED_TEXT }}?") {
                Cell("Yes, readable", onClick = { edit { it.copy(textSlot = slot, pauseArrowForText = false) }; doing = null }); Line()
                if (slot == TextSlot.MESSAGE || slot == TextSlot.MISSED_CALL) { Cell("Yes, but it vanished at once", onClick = { edit { it.copy(textSlot = slot, pauseArrowForText = true) }; doing = null }); Line() }
                Cell("No", onClick = { if (s.engine.textSlot == slot) edit { it.copy(textSlot = TextSlot.POPUP, pauseArrowForText = false) }; doing = null })
            }
        }
        if (s.engine.textSlot != TextSlot.NONE) Group { Cell("Turn cluster text off", onClick = { edit { it.copy(textSlot = TextSlot.NONE) } }) }
        Group("4. Reminders, streets and songs", "The first two are what a ride uses. The rest are messages, so the bike writes SMS and blinks its lamp.") {
            Cell(if (warn == 1) "Showing…" else "Warning", "“!” with SIDE, LANES, SLOW where the arrival time stands. No SMS, no lamp.", enabled = ready && big == null && label == null && warn == 0, onClick = { bigAsk = null; warn = 1 }); Line()
            Cell(if (warn == 2) "Showing…" else "Warning ignored twice", "SLOW DOWN with SMS above it. Count the blinks: the lamp should stop after about 3.", enabled = ready && big == null && label == null && warn == 0, onClick = { bigAsk = null; warn = 2 }); Line()
            for ((what, words) in listOf("Side lanes" to "SIDE LANES", "Street name" to "HARALUR MAIN", "Song name" to "KESARIYA")) {
                Cell(if (big == TextSlot.POPUP && popText == words) "Showing…" else "$what, under the arrow", if (what == "Side lanes") "SIDE LANES, then RIDE SLOW, should fill the bottom row, without CALLER. “!” replaces the arrow for 3 seconds." else null, enabled = ready && big == null && label == null,
                    onClick = { bigAsk = null; popText = words; big = TextSlot.POPUP }) { if (s.engine.textSlot == TextSlot.POPUP && what == "Side lanes") Text("In use", style = T.label, color = Green) }
                Line()
            }
            Cell(if (plain) "Showing…" else "Side lanes, without directions", "“!” with SIDE LANES, then RIDE SLOW, then the screen goes back to normal.", enabled = ready && big == null && label == null, onClick = { bigAsk = null; plain = true; big = TextSlot.POPUP })
            Line()
            Cell(if (big == TextSlot.BOTH) "Showing…" else "Words in place of the distances", enabled = ready && big == null, onClick = { bigAsk = null; big = TextSlot.BOTH }) { if (s.engine.takeover && (s.engine.textSlot == TextSlot.BOTH || s.engine.textSlot == TextSlot.MESSAGE)) Text("In use", style = T.label, color = Green) }
            Line()
            Cell(if (big == TextSlot.CALL_SCREEN) "Showing…" else "Incoming-call screen", "Writes CALLER above the words and flashes the call lamp.", enabled = ready && big == null, onClick = { bigAsk = null; big = TextSlot.CALL_SCREEN }) { if (s.engine.textSlot == TextSlot.CALL_SCREEN) Text("In use", style = T.label, color = Green) }
        }
        bigAsk?.let { how ->
            Group(if (how == TextSlot.POPUP) "Did the words show in one piece?" else "Were the words easy to read?") {
                Cell("Yes, use this", onClick = { edit { if (how == TextSlot.CALL_SCREEN || how == TextSlot.POPUP) it.copy(textSlot = how) else it.copy(textSlot = if (it.textSlot == TextSlot.MESSAGE) it.textSlot else TextSlot.BOTH, takeover = true) }; bigAsk = null }); Line()
                Cell("No", onClick = { edit { if (how == TextSlot.POPUP) (if (it.textSlot == how) it.copy(textSlot = TextSlot.CALL_SCREEN) else it) else if (how == TextSlot.CALL_SCREEN) (if (it.textSlot == how) it.copy(textSlot = TextSlot.POPUP) else it) else it.copy(takeover = false) }; bigAsk = null })
            }
        }
        Group("5. Word above the call screen", "Only for the incoming-call screen. The cluster chooses this word, so it can't be typed. Options 3 to 5 are unknown: look for a blank or a better word. Each shows for 5 seconds.") {
            Frames.CallLabel.entries.forEachIndexed { i, l ->
                if (i > 0) Line()
                Cell(if (label == l) "Showing…" else l.label, enabled = ready && label == null && big == null, onClick = { labelAsk = null; label = l }) { if (s.engine.callLabel == l) Text("In use", style = T.label, color = Green) }
            }
        }
        labelAsk?.let { l ->
            Group("Did SIDE LANES show, and go away again?") {
                Cell("Yes, use this one", onClick = { edit { it.copy(callLabel = l, textSlot = TextSlot.CALL_SCREEN) }; labelAsk = null }); Line()
                Cell("No, or I prefer another", onClick = { if (s.engine.callLabel == l) edit { it.copy(callLabel = Frames.CallLabel.CALLER) }; labelAsk = null })
            }
        }
        Group("6. Status and calls", "Turn callers on only if the test call appeared and went away again.") {
            Cell("Show rerouting", enabled = ready, onClick = { c.labShow(Frames.nav(4, 100.0, "", 100.0, Frames.Status.REROUTING)) }); Line()
            Cell("Show GPS lost", enabled = ready, onClick = { c.labShow(Frames.nav(4, 100.0, "", 100.0, Frames.Status.GPS_LOST)) }); Line()
            Cell("Start test call", enabled = ready, onClick = { c.labSend(Frames.call("TEST CALL", true)) }); Line()
            Cell("End test call", enabled = ready, onClick = { c.labSend(Frames.call("", false)) }); Line()
            Toggle("Show callers while riding", s.engine.calls) { on -> edit { it.copy(calls = on) } }
        }
        Secondary("Clear the cluster", enabled = ready) { countdown = false; c.labShow(null) }
        Group("Connection log") { Text(log.takeLast(15).joinToString("\n").ifEmpty { "Nothing yet." }, Modifier.padding(18.dp), style = T.small, color = muted) }
    }
}
