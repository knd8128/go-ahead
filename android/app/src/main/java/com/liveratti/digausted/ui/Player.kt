package com.liveratti.digausted.ui

import android.media.AudioAttributes
import android.media.MediaPlayer
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.liveratti.digausted.R
import kotlinx.coroutines.delay
import java.io.File

/**
 * Plays one conversation from a local Ogg built by `Export.joinOgg` (nothing leaves the phone).
 * The file starts at its first chunk, which may begin before the conversation does, so the
 * player works in the conversation's own clock: 0 is [fromMs] in the file and it stops at
 * [lengthMs].
 */
class ConversationPlayer(private val file: File, private val fromMs: Long, val lengthMs: Long) {
    private val mp = MediaPlayer().apply {
        setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        setDataSource(file.path)
        prepare()
        seekTo(fromMs, MediaPlayer.SEEK_CLOSEST)
    }

    var playing by mutableStateOf(false)
        private set

    /** Where playback is, from the conversation's start. */
    var positionMs by mutableLongStateOf(0L)
        private set

    init {
        mp.setOnCompletionListener { playing = false; positionMs = lengthMs }
    }

    fun toggle() = if (playing) pause() else play()

    fun play() {
        if (positionMs >= lengthMs) seek(0)
        mp.start()
        playing = true
    }

    fun pause() {
        if (mp.isPlaying) mp.pause()
        playing = false
    }

    fun seek(ms: Long) {
        positionMs = ms.coerceIn(0, lengthMs)
        mp.seekTo(fromMs + positionMs, MediaPlayer.SEEK_CLOSEST)
    }

    /** Called while playing: reads the position and stops at the conversation's end. */
    fun tick() {
        positionMs = (mp.currentPosition - fromMs).coerceIn(0, lengthMs)
        if (positionMs >= lengthMs) pause()
    }

    fun release() {
        playing = false
        mp.release()
        file.delete()
    }
}

/** Play/pause, a scrubber and «elapsed / total», in the conversation's own clock. */
@Composable
fun PlayerBar(player: ConversationPlayer?, format: (Long) -> String, modifier: Modifier = Modifier) {
    LaunchedEffect(player, player?.playing) {
        while (player != null && player.playing) {
            player.tick()
            delay(200)
        }
    }
    var dragging by remember(player) { mutableStateOf(false) }
    var dragValue by remember(player) { mutableFloatStateOf(0f) }
    val length = player?.lengthMs ?: 1L
    val position = player?.positionMs ?: 0L
    val shown = if (dragging) (dragValue * length).toLong() else position
    val latest by rememberUpdatedState(player)
    val playLabel = stringResource(if (player?.playing == true) R.string.pause else R.string.play)
    val positionLabel = stringResource(R.string.audio_position)
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        IconButton(
            onClick = { player?.toggle() },
            enabled = player != null,
            modifier = Modifier.size(48.dp).clip(CircleShape).background(if (player != null) Palette.Accent else Palette.Track),
        ) {
            Icon(
                painterResource(if (player?.playing == true) R.drawable.ic_pause else R.drawable.ic_play),
                contentDescription = playLabel,
                tint = Color.White,
                modifier = Modifier.size(22.dp),
            )
        }
        Slider(
            value = if (dragging) dragValue else position.toFloat() / length,
            onValueChange = { dragging = true; dragValue = it },
            // The Slider keeps its first callback, built while the player was still loading.
            onValueChangeFinished = { latest?.let { it.seek((dragValue * it.lengthMs).toLong()) }; dragging = false },
            enabled = player != null,
            colors = SliderDefaults.colors(thumbColor = Palette.AccentLine, activeTrackColor = Palette.AccentLine, inactiveTrackColor = Palette.Track),
            modifier = Modifier.weight(1f).semantics { contentDescription = positionLabel },
        )
        Text(
            "${format(shown)} / ${format(length)}",
            style = MaterialTheme.typography.bodySmall,
            color = Palette.Meta,
            modifier = Modifier.padding(end = 4.dp),
        )
    }
}
