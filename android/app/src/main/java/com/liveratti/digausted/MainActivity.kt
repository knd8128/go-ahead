package com.liveratti.digausted

import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.liveratti.digausted.pendant.Mute
import com.liveratti.digausted.pendant.Omi
import com.liveratti.digausted.pendant.PendantBridge
import com.liveratti.digausted.pendant.PendantHost
import com.liveratti.digausted.pendant.PendantService
import com.liveratti.digausted.pendant.PendantSwitch
import com.liveratti.digausted.ui.GoAheadTheme
import com.liveratti.digausted.ui.Palette
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * The app's three tabs, in the look of design proposal A: Today (the pendant's state and what
 * is recorded on the phone), Search, and Pendant (its settings). Transcription, the conversation
 * view and real search arrive in Phase 2–3 (ADR 0001); until then those places show their empty
 * state, never sample data.
 *
 * ⚠️ Bluetooth is asked for HERE, when the pendant is turned on, and nowhere else. The screen
 * can END a mute but never start one: only the hold on the pendant starts it. «Pause» turns the
 * pendant off (the ledger records it as stopped on the phone), which is not a mute.
 */
class MainActivity : ComponentActivity() {
    private lateinit var host: PendantHost
    private val main = Handler(Looper.getMainLooper())

    private val enabled = mutableStateOf(false)
    private val holdMutes = mutableStateOf(true)
    private val cap = mutableStateOf(Mute.DEFAULT_CAP)
    private val status = mutableStateOf(PendantBridge.Status())
    private val days = mutableStateOf(listOf<Pair<String, Long>>())
    private val dropped = mutableStateOf(0)
    private val lowSpace = mutableStateOf(false)
    private val message = mutableStateOf<String?>(null)
    private val pinned = mutableStateOf<String?>(null)
    private val pendantName = mutableStateOf(DEFAULT_PENDANT_NAME)
    private val confirmingForget = mutableStateOf(false)

    private val permissions: List<String> =
        PendantSwitch.PERMISSIONS + if (Build.VERSION.SDK_INT >= 33) listOf("android.permission.POST_NOTIFICATIONS") else emptyList()

    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        if (PendantSwitch.PERMISSIONS.all { answers[it] == true }) {
            setEnabled(true)
        } else {
            message.value = getString(R.string.bluetooth_denied)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        title = getString(R.string.main_title)
        host = PendantHost.of(this)
        read()
        setContent { GoAheadTheme { App() } }
    }

    override fun onResume() {
        super.onResume()
        host.onStatus = { s -> main.post { status.value = s; counts() } }
        read()
        PendantService.sync(this)
    }

    override fun onPause() {
        host.onStatus = null
        super.onPause()
    }

    private fun read() {
        enabled.value = host.settings.enabled
        holdMutes.value = host.settings.holdMutes
        cap.value = host.settings.muteCapMinutes
        status.value = host.status
        counts()
    }

    private fun counts() {
        val store = host.store
        synchronized(store) {
            days.value = store.days().map { it to store.recordedMs(it) }
            dropped.value = store.dropped
        }
        lowSpace.value = store.lowOnSpace()
        pendantName.value = host.settings.deviceName ?: DEFAULT_PENDANT_NAME
        pinned.value = host.settings.address?.let { address ->
            host.settings.deviceName?.let { "$it · $address" } ?: address
        }
    }

    private fun flip(on: Boolean) {
        message.value = null
        if (on && !host.settings.granted()) {
            ask.launch(permissions.toTypedArray())
            return
        }
        setEnabled(on)
    }

    private fun setEnabled(on: Boolean) {
        host.settings.enabled = on
        enabled.value = on
        PendantService.sync(this)
    }

    private fun forget() {
        confirmingForget.value = false
        host.forget()
        enabled.value = false
        pinned.value = null
        PendantService.sync(this)
    }

    // -- shell ---------------------------------------------------------------------------

    private enum class Tab(val label: Int, val icon: Int) {
        TODAY(R.string.tab_today, R.drawable.ic_home),
        SEARCH(R.string.tab_search, R.drawable.ic_search),
        PENDANT(R.string.tab_pendant, R.drawable.ic_pendant),
    }

    @Composable
    private fun App() {
        var tab by rememberSaveable { mutableStateOf(Tab.TODAY) }
        Scaffold(
            containerColor = Palette.Paper,
            bottomBar = {
                NavigationBar(containerColor = Palette.NavBar) {
                    for (t in Tab.entries) {
                        NavigationBarItem(
                            selected = tab == t,
                            onClick = { tab = t },
                            icon = { Icon(painterResource(t.icon), contentDescription = null, modifier = Modifier.size(22.dp)) },
                            label = { Text(stringResource(t.label), style = MaterialTheme.typography.labelMedium) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Palette.AccentDark,
                                selectedTextColor = Palette.Ink,
                                indicatorColor = Palette.AccentSoft,
                                unselectedIconColor = Palette.Muted,
                                unselectedTextColor = Palette.Muted,
                            ),
                        )
                    }
                }
            },
        ) { padding ->
            when (tab) {
                Tab.TODAY -> Page(padding) { Today() }
                Tab.SEARCH -> Page(padding) { Search() }
                Tab.PENDANT -> Page(padding) { Pendant() }
            }
        }
        if (confirmingForget.value) ForgetDialog()
    }

    @Composable
    private fun Page(padding: PaddingValues, content: @Composable ColumnScope.() -> Unit) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = content,
        )
    }

    // -- Today ---------------------------------------------------------------------------

    @Composable
    private fun Today() {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.tab_today), style = MaterialTheme.typography.headlineLarge)
            Text(longDate(System.currentTimeMillis()), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
        }
        StatusCard(status.value)
        message.value?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.Error) }
        status.value.codecRefusal?.let {
            Text(stringResource(it.message, it.codec, Omi.OPUS_20MS), style = MaterialTheme.typography.bodyMedium, color = Palette.Error)
        }
        if (lowSpace.value) Text(stringResource(R.string.low_space), style = MaterialTheme.typography.bodyMedium, color = Palette.Error)

        SectionLabel(stringResource(R.string.recorded_on_phone))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (days.value.isEmpty()) {
                Card { Text(stringResource(R.string.no_audio_yet), style = MaterialTheme.typography.bodyLarge, color = Palette.Meta) }
            }
            for ((day, ms) in days.value.take(14)) {
                Card {
                    Text("${dayLabel(day)} · ${duration(ms)}", style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
                    Text(stringResource(R.string.waiting_transcription), style = MaterialTheme.typography.bodyLarge, color = Palette.Meta)
                }
            }
        }
        if (dropped.value > 0) {
            Text(stringResource(R.string.dropped_fragments, dropped.value), style = MaterialTheme.typography.bodySmall, color = Palette.Error)
        }
    }

    /** Green while it listens, white otherwise; one action that always fits the state. */
    @Composable
    private fun StatusCard(s: PendantBridge.Status) {
        val on = enabled.value
        val listening = on && s.mutedUntil == null && s.link == PendantBridge.Link.CONNECTED && s.ready
        val title: String
        val detail: String?
        when {
            !on -> { title = stringResource(R.string.card_off); detail = null }
            s.mutedUntil != null -> {
                title = stringResource(R.string.status_muted)
                detail = stringResource(R.string.muted_until, SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(s.mutedUntil)))
            }
            listening -> {
                title = stringResource(R.string.card_listening)
                detail = s.battery?.let { stringResource(R.string.card_connected_battery, pendantName.value, it) }
                    ?: stringResource(R.string.card_connected, pendantName.value)
            }
            else -> {
                title = stringResource(PendantService.statusText(s))
                detail = when {
                    s.link == PendantBridge.Link.CONNECTED && s.discoveryGaveUp -> stringResource(R.string.pendant_gave_up, stringResource(R.string.use_pendant))
                    s.link == PendantBridge.Link.CONNECTED && s.discoveryAttempts > 1 -> stringResource(R.string.pendant_still_trying, s.discoveryAttempts)
                    else -> s.battery?.let { stringResource(R.string.card_connected_battery, pendantName.value, it) }
                }
            }
        }
        val fill = if (listening) Palette.Accent else Palette.Card
        val ink = if (listening) Color.White else Palette.Ink
        val meta = if (listening) Palette.OnAccentMeta else Palette.Meta
        Row(
            Modifier
                .fillMaxWidth()
                .background(fill, RoundedCornerShape(20.dp))
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(painterResource(R.drawable.ic_mic), contentDescription = null, tint = if (listening) Color.White else Palette.Accent, modifier = Modifier.size(28.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = ink)
                detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = meta) }
            }
            when {
                !on -> Button(
                    onClick = { flip(true) },
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.Accent),
                    modifier = Modifier.height(40.dp),
                ) { Text(stringResource(R.string.action_turn_on), style = MaterialTheme.typography.labelLarge) }
                s.mutedUntil != null -> Button(
                    onClick = { host.unmute() },
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.Accent),
                    modifier = Modifier.height(40.dp),
                ) { Text(stringResource(R.string.resume_recording), style = MaterialTheme.typography.labelLarge) }
                else -> OutlinedButton(
                    onClick = { flip(false) },
                    border = androidx.compose.foundation.BorderStroke(1.dp, if (listening) Color.White else Palette.Accent),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = if (listening) Color.White else Palette.AccentDark),
                    modifier = Modifier.height(40.dp),
                ) { Text(stringResource(R.string.action_pause), style = MaterialTheme.typography.labelLarge) }
            }
        }
    }

    // -- Search --------------------------------------------------------------------------

    @Composable
    private fun Search() {
        var query by rememberSaveable { mutableStateOf("") }
        var range by rememberSaveable { mutableIntStateOf(0) }
        Text(stringResource(R.string.tab_search), style = MaterialTheme.typography.headlineLarge)
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text(stringResource(R.string.search_hint), style = MaterialTheme.typography.bodyLarge) },
            leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null, tint = Palette.Ink, modifier = Modifier.size(20.dp)) },
            textStyle = MaterialTheme.typography.bodyLarge,
            shape = RoundedCornerShape(28.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = Palette.Card,
                unfocusedContainerColor = Palette.Card,
                unfocusedBorderColor = Palette.Track,
                focusedBorderColor = Palette.Accent,
            ),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(R.string.range_week, R.string.range_month, R.string.range_all).forEachIndexed { i, label ->
                FilterChip(
                    selected = range == i,
                    onClick = { range = i },
                    label = { Text(stringResource(label), style = MaterialTheme.typography.bodyLarge) },
                    shape = RoundedCornerShape(20.dp),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = Palette.Card,
                        selectedContainerColor = Palette.AccentSoft,
                        labelColor = Palette.Ink,
                        selectedLabelColor = Palette.Ink,
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true, selected = range == i,
                        borderColor = Palette.Track, selectedBorderColor = Palette.AccentSoft,
                    ),
                )
            }
        }
        Text(stringResource(R.string.search_empty), style = MaterialTheme.typography.bodyMedium, color = Palette.Meta)
    }

    // -- Pendant -------------------------------------------------------------------------

    @Composable
    private fun Pendant() {
        Text(stringResource(R.string.tab_pendant), style = MaterialTheme.typography.headlineLarge)
        Card {
            SwitchRow(stringResource(R.string.use_pendant), enabled.value) { flip(it) }
            Text(stringResource(R.string.omi_app_warning), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
            message.value?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.Error) }
        }

        SectionLabel(stringResource(R.string.mute_section))
        Card {
            SwitchRow(stringResource(R.string.hold_to_mute), holdMutes.value) {
                host.settings.holdMutes = it
                holdMutes.value = it
            }
            HorizontalDivider(color = Palette.Track)
            Text(stringResource(R.string.mute_for), style = MaterialTheme.typography.bodyLarge, color = Palette.Ink)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (minutes in Mute.CAPS) {
                    FilterChip(
                        selected = cap.value == minutes,
                        onClick = {
                            host.settings.muteCapMinutes = minutes
                            cap.value = minutes
                        },
                        label = {
                            Text(
                                if (minutes < 60) stringResource(R.string.duration_minutes, minutes) else stringResource(R.string.cap_hours, minutes / 60),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        },
                        shape = RoundedCornerShape(20.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = Palette.Card,
                            selectedContainerColor = Palette.AccentSoft,
                            labelColor = Palette.Ink,
                            selectedLabelColor = Palette.Ink,
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true, selected = cap.value == minutes,
                            borderColor = Palette.Track, selectedBorderColor = Palette.AccentSoft,
                        ),
                    )
                }
            }
        }

        pinned.value?.let { which ->
            Card {
                Text(stringResource(R.string.pendant_label, which), style = MaterialTheme.typography.bodyMedium, color = Palette.Ink)
                if (enabled.value) {
                    Text(stringResource(R.string.drops_this_week, status.value.dropsThisWeek), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
                }
                TextButton(onClick = { confirmingForget.value = true }, contentPadding = PaddingValues(0.dp)) {
                    Text(stringResource(R.string.forget_pendant), style = MaterialTheme.typography.labelLarge, color = Palette.Error)
                }
            }
        }
    }

    @Composable
    private fun ForgetDialog() {
        AlertDialog(
            onDismissRequest = { confirmingForget.value = false },
            containerColor = Palette.Card,
            title = { Text(stringResource(R.string.forget_title), style = MaterialTheme.typography.titleMedium) },
            text = {
                Text(
                    stringResource(R.string.forget_body, stringResource(R.string.app_name), stringResource(R.string.use_pendant)),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = { TextButton(onClick = { forget() }) { Text(stringResource(R.string.forget_confirm), color = Palette.Error) } },
            dismissButton = { TextButton(onClick = { confirmingForget.value = false }) { Text(stringResource(R.string.cancel), color = Palette.AccentDark) } },
        )
    }

    // -- parts ---------------------------------------------------------------------------

    @Composable
    private fun Card(content: @Composable ColumnScope.() -> Unit) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(Palette.Card, RoundedCornerShape(14.dp))
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }

    @Composable
    private fun SectionLabel(text: String) {
        Text(text.uppercase(Locale.getDefault()), style = MaterialTheme.typography.labelSmall, color = Palette.Meta, modifier = Modifier.padding(top = 4.dp))
    }

    @Composable
    private fun SwitchRow(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyLarge, color = Palette.Ink, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = on,
                onCheckedChange = onChange,
                colors = SwitchDefaults.colors(
                    checkedTrackColor = Palette.Accent,
                    checkedThumbColor = Color.White,
                    uncheckedTrackColor = Palette.Track,
                    uncheckedThumbColor = Palette.Meta,
                    uncheckedBorderColor = Palette.Track,
                ),
            )
        }
    }

    // -- formatting ----------------------------------------------------------------------

    /** «sábado 29 de noviembre» / «Saturday, November 29», in the phone's language. */
    private fun longDate(ms: Long): String {
        val locale = Locale.getDefault()
        val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM")
        return SimpleDateFormat(pattern, locale).format(Date(ms)).replace(",", "").let {
            if (locale.language == "en") it else it.lowercase(locale)
        }
    }

    /** A store day (yyyy-MM-dd) as «Today», «Yesterday» or its long date. */
    @Composable
    private fun dayLabel(day: String): String {
        val parsed = remember(day) { runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(day) }.getOrNull() }
            ?: return day
        val key = { c: Calendar -> c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR) }
        val today = Calendar.getInstance()
        val that = Calendar.getInstance().apply { time = parsed }
        val yesterday = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
        return when (key(that)) {
            key(today) -> stringResource(R.string.tab_today)
            key(yesterday) -> stringResource(R.string.yesterday)
            else -> longDate(parsed.time)
        }
    }

    private fun duration(ms: Long): String {
        val minutes = ms / 60_000
        return if (minutes < 60) getString(R.string.duration_minutes, minutes) else getString(R.string.duration_hours_minutes, minutes / 60, minutes % 60)
    }

    private companion object {
        /** The pendant's advertised name when it has not told us its own yet. */
        const val DEFAULT_PENDANT_NAME = "Omi"
    }
}
