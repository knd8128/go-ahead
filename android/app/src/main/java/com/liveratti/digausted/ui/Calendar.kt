package com.liveratti.digausted.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.liveratti.digausted.R
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale

/**
 * The record by month, so a day months back is one tap away instead of a scroll (asked for on
 * 2026-12-01). A day with audio carries how much; a tap opens it, a hold selects it for export,
 * which is the same pair of gestures a conversation row answers to.
 */
@Composable
fun CalendarScreen(
    recorded: Map<String, Long>,
    duration: (Long) -> String,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    onSelect: (String) -> Unit,
) {
    val today = remember { LocalDate.now() }
    var month by remember { mutableStateOf(YearMonth.from(today)) }
    val locale = Locale.getDefault()
    val first = remember(locale) { WeekFields.of(locale).firstDayOfWeek }
    Column(
        Modifier
            .fillMaxSize()
            .background(Palette.Paper)
            .statusBarsPadding(),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.back), tint = Palette.Ink, modifier = Modifier.size(24.dp))
            }
            Text(
                monthName(month, locale),
                style = MaterialTheme.typography.titleLarge,
                color = Palette.Ink,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { month = month.minusMonths(1) }) {
                Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.month_previous), tint = Palette.AccentDark, modifier = Modifier.size(22.dp))
            }
            IconButton(
                onClick = { if (month < YearMonth.from(today)) month = month.plusMonths(1) },
                enabled = month < YearMonth.from(today),
            ) {
                Icon(
                    painterResource(R.drawable.ic_back),
                    contentDescription = stringResource(R.string.month_next),
                    tint = if (month < YearMonth.from(today)) Palette.AccentDark else Palette.Track,
                    modifier = Modifier.size(22.dp).mirrored(),
                )
            }
        }
        Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth()) {
                for (i in 0..6) {
                    val day = first.plus(i.toLong())
                    Text(
                        day.getDisplayName(TextStyle.NARROW, locale).uppercase(locale),
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.Meta,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            for (week in weeks(month, first)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (date in week) {
                        Box(Modifier.weight(1f)) {
                            when {
                                date == null || YearMonth.from(date) != month ->
                                    Box(Modifier.fillMaxWidth().aspectRatio(0.95f))
                                // A month is read as a whole: the days still to come keep their
                                // number, dim and silent, so the grid is a calendar and not a gap.
                                date.isAfter(today) -> AheadCell(date)
                                else -> DayCell(date, recorded[date.toString()], duration, onOpen, onSelect)
                            }
                        }
                    }
                }
            }
            Text(
                stringResource(R.string.calendar_hint),
                style = MaterialTheme.typography.bodySmall,
                color = Palette.Meta,
                modifier = Modifier.padding(top = 10.dp).navigationBarsPadding(),
            )
        }
    }
}

/** A day that has not happened: the number, dimmed, with nothing to open. */
@Composable
private fun AheadCell(date: LocalDate) {
    Column(
        Modifier.fillMaxWidth().aspectRatio(0.95f),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            date.dayOfMonth.toString(),
            style = MaterialTheme.typography.titleSmall,
            color = Palette.Meta.copy(alpha = 0.5f),
        )
    }
}

@Composable
private fun DayCell(
    date: LocalDate,
    recordedMs: Long?,
    duration: (Long) -> String,
    onOpen: (String) -> Unit,
    onSelect: (String) -> Unit,
) {
    val has = recordedMs != null && recordedMs > 0
    Column(
        Modifier
            .fillMaxWidth()
            .aspectRatio(0.95f)
            .background(if (has) Palette.AccentSoft else Palette.Card, RoundedCornerShape(12.dp))
            .combinedClickable(
                enabled = has,
                onClick = { onOpen(date.toString()) },
                onLongClick = { onSelect(date.toString()) },
            )
            .padding(4.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            date.dayOfMonth.toString(),
            style = MaterialTheme.typography.titleSmall,
            color = if (has) Palette.AccentDark else Palette.Meta,
        )
        if (recordedMs != null && recordedMs > 0) {
            Text(
                duration(recordedMs),
                style = MaterialTheme.typography.labelMedium,
                color = Palette.AccentDark,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** The month as rows of seven, starting on the locale's first day of the week; nulls pad the ends. */
fun weeks(month: YearMonth, firstDayOfWeek: DayOfWeek): List<List<LocalDate?>> {
    val first = month.atDay(1)
    val lead = ((first.dayOfWeek.value - firstDayOfWeek.value) + 7) % 7
    val cells = mutableListOf<LocalDate?>()
    repeat(lead) { cells += null }
    for (d in 1..month.lengthOfMonth()) cells += month.atDay(d)
    while (cells.size % 7 != 0) cells += null
    return cells.chunked(7)
}

private fun monthName(month: YearMonth, locale: Locale): String {
    val name = month.month.getDisplayName(TextStyle.FULL, locale)
    val shown = if (locale.language == "en") name else name.lowercase(locale)
    return "$shown ${month.year}"
}

/** Mirrors the icon horizontally, so the back arrow serves as «next» too. */
private fun Modifier.mirrored(): Modifier = this.scale(scaleX = -1f, scaleY = 1f)
