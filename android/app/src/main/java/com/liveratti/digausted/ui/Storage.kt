package com.liveratti.digausted.ui

import android.app.DatePickerDialog
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.liveratti.digausted.R
import com.liveratti.digausted.recording.Purge
import java.time.LocalDate

/**
 * What the record weighs on the phone and how the user lets go of part of it (asked for on
 * 2026-12-01). ADR 0003 still holds: nothing here runs on its own, and the app never deletes
 * a day to make room — only these buttons delete, and only after the dialog.
 */
@Composable
fun StorageCard(
    onDisk: Purge.OnDisk,
    date: (String) -> String,
    onOlderThan: (Int) -> Unit,
    onRange: (LocalDate, LocalDate) -> Unit,
    message: String?,
) {
    val context = LocalContext.current
    Card {
        if (onDisk.days == 0 || onDisk.oldest == null || onDisk.newest == null) {
            Text(stringResource(R.string.storage_empty), style = MaterialTheme.typography.bodyLarge, color = Palette.Meta)
        } else {
            Text(
                if (onDisk.days == 1) stringResource(R.string.storage_what_one, Purge.size(onDisk.bytes))
                else stringResource(R.string.storage_what, Purge.size(onDisk.bytes), onDisk.days),
                style = MaterialTheme.typography.titleMedium,
                color = Palette.Ink,
            )
            Text(
                span(onDisk.oldest, onDisk.newest, date),
                style = MaterialTheme.typography.bodySmall,
                color = Palette.Meta,
            )
            HorizontalDivider(color = Palette.Track)
            for (months in listOf(1, 3, 6)) {
                TextButton(onClick = { onOlderThan(months) }, contentPadding = PaddingValues(0.dp)) {
                    Text(
                        if (months == 1) stringResource(R.string.storage_delete_month)
                        else stringResource(R.string.storage_delete_months, months),
                        style = MaterialTheme.typography.labelLarge,
                        color = Palette.AccentDark,
                    )
                }
            }
            TextButton(onClick = { pickRange(context, onDisk.oldest, onRange) }, contentPadding = PaddingValues(0.dp)) {
                Text(stringResource(R.string.storage_delete_range), style = MaterialTheme.typography.labelLarge, color = Palette.AccentDark)
            }
        }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.Meta) }
    }
}

/** The one dialog that stands between a tap and audio that cannot come back. */
@Composable
fun PurgeDialog(
    taken: Purge.Taken,
    /** Of [taken], the days not all in Drive; null when the copy is off and there is nothing to compare. */
    missing: List<String>?,
    date: (String) -> String,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onDeleteSafe: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = Palette.Card,
        title = { Text(stringResource(R.string.storage_confirm_title), style = MaterialTheme.typography.titleMedium, color = Palette.Ink) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (taken.days.size == 1) stringResource(R.string.storage_confirm_body_one, Purge.size(taken.bytes))
                    else stringResource(R.string.storage_confirm_body, taken.days.size, Purge.size(taken.bytes)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Palette.Ink,
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        span(taken.days.first(), taken.days.last(), date),
                        style = MaterialTheme.typography.bodySmall,
                        color = Palette.Meta,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }
                if (missing != null) {
                    Text(
                        when {
                            missing.isEmpty() -> stringResource(R.string.storage_all_in_drive)
                            missing.size == 1 -> stringResource(R.string.storage_not_in_drive_one, date(missing.first()))
                            else -> stringResource(R.string.storage_not_in_drive, missing.size, date(missing.first()), date(missing.last()))
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (missing.isEmpty()) Palette.Meta else Palette.Error,
                    )
                    if (missing.isNotEmpty() && missing.size < taken.days.size) {
                        TextButton(onClick = onDeleteSafe, contentPadding = PaddingValues(0.dp)) {
                            Text(stringResource(R.string.storage_delete_safe), style = MaterialTheme.typography.labelLarge, color = Palette.AccentDark)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDelete) { Text(stringResource(R.string.delete), color = Palette.Error) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel), color = Palette.AccentDark) } },
    )
}

/** «From the 2nd to the 2nd» is one day: say so. */
@Composable
private fun span(oldest: String, newest: String, date: (String) -> String): String =
    if (oldest == newest) stringResource(R.string.storage_span_one, date(oldest))
    else stringResource(R.string.storage_span, date(oldest), date(newest))

/**
 * Two of the phone's own date pickers, «from» then «to». «From» opens on the oldest day there
 * is, which is the far end of what the user can let go of.
 */
private fun pickRange(context: Context, oldest: String?, onRange: (LocalDate, LocalDate) -> Unit) {
    val today = LocalDate.now()
    val first = oldest?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: today.minusMonths(1)
    show(context, first) { from ->
        show(context, today) { to -> onRange(from, to) }
    }
}

private fun show(context: Context, initial: LocalDate, onPick: (LocalDate) -> Unit) {
    DatePickerDialog(
        context,
        { _, year, month, day -> onPick(LocalDate.of(year, month + 1, day)) },
        initial.year,
        initial.monthValue - 1,
        initial.dayOfMonth,
    ).apply {
        datePicker.maxDate = System.currentTimeMillis()
    }.show()
}
