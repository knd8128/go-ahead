package com.liveratti.digausted.ui

import android.app.TimePickerDialog
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.liveratti.digausted.R
import com.liveratti.digausted.transcription.TimeWindow

/**
 * The hours of the day the user keeps: a name and two times each, the same on every day. Asked
 * for on 2026-12-01 as a filter that is set once in Settings and then used from the day's list,
 * which is why the name is the user's to write and not ours.
 */
@Composable
fun WindowsCard(windows: List<TimeWindow>, onChange: (List<TimeWindow>) -> Unit) {
    val context = LocalContext.current
    Card {
        if (windows.isEmpty()) {
            Text(stringResource(R.string.windows_note), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
        }
        windows.forEachIndexed { i, window ->
            if (i > 0) HorizontalDivider(color = Palette.Track)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = window.name,
                    onValueChange = { name -> onChange(windows.replace(i, window.copy(name = name.take(24)))) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.window_name), style = MaterialTheme.typography.labelMedium) },
                    textStyle = MaterialTheme.typography.bodyLarge,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = Palette.Card,
                        unfocusedContainerColor = Palette.Card,
                        unfocusedBorderColor = Palette.Track,
                        focusedBorderColor = Palette.AccentLine,
                        focusedTextColor = Palette.Ink,
                        unfocusedTextColor = Palette.Ink,
                        focusedLabelColor = Palette.Meta,
                        unfocusedLabelColor = Palette.Meta,
                    ),
                )
                TextButton(onClick = { onChange(windows.filterIndexed { at, _ -> at != i }) }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text(stringResource(R.string.window_remove), style = MaterialTheme.typography.labelLarge, color = Palette.Error)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TimeButton(R.string.window_from, window.fromMinute) { minute -> onChange(windows.replace(i, window.copy(fromMinute = minute))) }
                Text("–", style = MaterialTheme.typography.bodyLarge, color = Palette.Meta, modifier = Modifier.padding(horizontal = 4.dp))
                TimeButton(R.string.window_to, window.toMinute) { minute -> onChange(windows.replace(i, window.copy(toMinute = minute))) }
            }
            if (window.wraps) {
                Text(
                    stringResource(R.string.window_crosses_midnight, clock(window.fromMinute), clock(window.toMinute)),
                    style = MaterialTheme.typography.bodySmall,
                    color = Palette.Meta,
                )
            }
        }
        if (windows.size < TimeWindow.MAX) {
            TextButton(onClick = { onChange(windows + TimeWindow(context.getString(R.string.window_custom_name), 9 * 60, 18 * 60)) }, contentPadding = PaddingValues(0.dp)) {
                Text(stringResource(R.string.window_add), style = MaterialTheme.typography.labelLarge, color = Palette.AccentDark)
            }
        }
        if (windows.isNotEmpty()) {
            Text(stringResource(R.string.windows_note), style = MaterialTheme.typography.bodySmall, color = Palette.Meta)
        }
    }
}

/** «Desde 08:00»: the label and the time, opening the phone's own time picker. */
@Composable
private fun TimeButton(label: Int, minute: Int, onPick: (Int) -> Unit) {
    val context = LocalContext.current
    TextButton(
        onClick = { pickTime(context, minute, onPick) },
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Column {
            Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = Palette.Meta)
            Text(clock(minute), style = MaterialTheme.typography.bodyLarge, color = Palette.AccentDark)
        }
    }
}

/** The one window the user sets straight from the day's list, for an hour that is not a habit. */
@Composable
fun CustomWindowDialog(start: TimeWindow, onDismiss: () -> Unit, onPick: (TimeWindow) -> Unit) {
    var from by remember { mutableIntStateOf(start.fromMinute) }
    var to by remember { mutableIntStateOf(start.toMinute) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Palette.Card,
        title = { Text(stringResource(R.string.window_custom_name), style = MaterialTheme.typography.titleMedium, color = Palette.Ink) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TimeButton(R.string.window_from, from) { from = it }
                    Text("–", style = MaterialTheme.typography.bodyLarge, color = Palette.Meta, modifier = Modifier.padding(horizontal = 4.dp))
                    TimeButton(R.string.window_to, to) { to = it }
                }
                if (to <= from) {
                    Text(
                        stringResource(R.string.window_crosses_midnight, clock(from), clock(to)),
                        style = MaterialTheme.typography.bodySmall,
                        color = Palette.Meta,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onPick(TimeWindow(start.name, from, to)) }) {
                Text(stringResource(R.string.select), color = Palette.AccentDark)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), color = Palette.AccentDark) } },
    )
}

private fun List<TimeWindow>.replace(index: Int, window: TimeWindow): List<TimeWindow> =
    mapIndexed { at, old -> if (at == index) window else old }

private fun pickTime(context: Context, minute: Int, onPick: (Int) -> Unit) {
    TimePickerDialog(
        context,
        { _, hour, minuteOfHour -> onPick(hour * 60 + minuteOfHour) },
        minute / 60,
        minute % 60,
        android.text.format.DateFormat.is24HourFormat(context),
    ).show()
}

fun clock(minute: Int): String = "%02d:%02d".format(minute / 60, minute % 60)
