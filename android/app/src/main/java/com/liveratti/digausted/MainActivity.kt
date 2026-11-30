package com.liveratti.digausted

import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.liveratti.digausted.pendant.Mute
import com.liveratti.digausted.pendant.PendantBridge
import com.liveratti.digausted.pendant.PendantHost
import com.liveratti.digausted.pendant.PendantService
import com.liveratti.digausted.pendant.PendantSwitch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Phase 1's one screen: the pendant switch, the link's facts, and how much of each day
 * is on the phone. Transcription and export arrive in Phase 2 (ADR 0001).
 *
 * ⚠️ Bluetooth is asked for HERE, when the switch goes on, and nowhere else. The screen
 * can END a mute but never start one: only the hold on the pendant starts it.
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
    private val confirmingForget = mutableStateOf(false)

    private val permissions: List<String> =
        PendantSwitch.PERMISSIONS + if (Build.VERSION.SDK_INT >= 33) listOf("android.permission.POST_NOTIFICATIONS") else emptyList()

    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        if (PendantSwitch.PERMISSIONS.all { answers[it] == true }) {
            setEnabled(true)
        } else {
            message.value = "Sin permiso de Bluetooth el collar no se puede conectar a este celular."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        host = PendantHost.of(this)
        read()
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) { Screen() }
            }
        }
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

    @Composable
    private fun Screen() {
        Column(
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(stringResource(R.string.main_title), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Medium)

            SwitchRow("Usar el collar", enabled.value) { flip(it) }
            Text(
                "Si el collar está vinculado a la app de Omi, desvincúlalo primero: " +
                    "esa app vacía la memoria del collar.",
                style = MaterialTheme.typography.bodySmall,
            )
            message.value?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (enabled.value) Facts(status.value)
            if (lowSpace.value) {
                Text("Queda poco espacio en el celular para seguir grabando.", color = MaterialTheme.colorScheme.error)
            }

            HorizontalDivider()
            Text("Grabado en este celular", style = MaterialTheme.typography.titleMedium)
            if (days.value.isEmpty()) {
                Text("Todavía no hay audio.", style = MaterialTheme.typography.bodyMedium)
            }
            for ((day, ms) in days.value.take(14)) {
                Row(Modifier.fillMaxWidth()) {
                    Text(day)
                    Spacer(Modifier.weight(1f))
                    Text(duration(ms))
                }
            }
            if (dropped.value > 0) {
                Text("Fragmentos perdidos: ${dropped.value}", color = MaterialTheme.colorScheme.error)
            }

            HorizontalDivider()
            SwitchRow("Mantener presionado: Silenciar", holdMutes.value) {
                host.settings.holdMutes = it
                holdMutes.value = it
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Silenciar por")
                for (minutes in Mute.CAPS) {
                    Text(
                        if (minutes < 60) "$minutes min" else "${minutes / 60} h",
                        color = if (cap.value == minutes) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable {
                            host.settings.muteCapMinutes = minutes
                            cap.value = minutes
                        },
                    )
                }
            }

            pinned.value?.let { which ->
                Text("Collar: $which", style = MaterialTheme.typography.bodySmall)
                Text(
                    "Olvidar este collar",
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.clickable { confirmingForget.value = true }.padding(vertical = 4.dp),
                )
            }
            if (confirmingForget.value) {
                AlertDialog(
                    onDismissRequest = { confirmingForget.value = false },
                    title = { Text("¿Olvidar el collar?") },
                    text = {
                        Text(
                            "Go Ahead deja de conectarse a este collar y apaga «Usar el collar». " +
                                "Lo que ya se grabó se queda. La próxima vez buscará el collar que esté cerca."
                        )
                    },
                    confirmButton = { TextButton(onClick = { forget() }) { Text("Olvidar el collar") } },
                    dismissButton = { TextButton(onClick = { confirmingForget.value = false }) { Text("Cancelar") } },
                )
            }
        }
    }

    @Composable
    private fun Facts(s: PendantBridge.Status) {
        Text(PendantService.describe(s), style = MaterialTheme.typography.bodyLarge)
        s.codecRefusal?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        s.mutedUntil?.let { until ->
            val at = SimpleDateFormat("HH:mm", Locale.forLanguageTag("es-MX")).format(Date(until))
            Text("Silenciado hasta las $at")
            Text(
                "Volver a grabar",
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable { host.unmute() }.padding(vertical = 4.dp),
            )
        }
        if (s.link == PendantBridge.Link.CONNECTED && !s.ready) {
            when {
                s.discoveryGaveUp -> Text(
                    "El collar no contesta. Apaga y vuelve a encender «Usar el collar» para intentarlo otra vez.",
                    color = MaterialTheme.colorScheme.error,
                )
                s.discoveryAttempts > 1 -> Text("El collar todavía no contesta (intento ${s.discoveryAttempts}).")
            }
        }
        Text("Desconexiones esta semana: ${s.dropsThisWeek}", style = MaterialTheme.typography.bodySmall)
    }

    @Composable
    private fun SwitchRow(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.weight(1f))
            Switch(checked = on, onCheckedChange = onChange)
        }
    }

    private fun duration(ms: Long): String {
        val minutes = ms / 60_000
        return if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
    }
}
