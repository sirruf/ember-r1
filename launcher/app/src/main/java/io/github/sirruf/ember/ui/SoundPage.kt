package io.github.sirruf.ember.ui

import android.media.AudioManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.sirruf.ember.app.Cue
import io.github.sirruf.ember.app.speakAnswers
import io.github.sirruf.ember.app.toggleSpeakAnswers
import io.github.sirruf.ember.audio.Sfx
import io.github.sirruf.ember.audio.Sound
import kotlin.math.roundToInt

/** Set while a finger drags a slider, so the screen's swipe-back watcher leaves that gesture alone. */
object SliderDrag {
    @Volatile var active = false
}

/**
 * Settings → Sound. Row 0 toggles spoken answers; rows 1–3 are levels; rows 4–5 toggle interface sounds and
 * wheel clicks, row 6 is their level. The wheel picks a row; the button on a level hands the wheel to it (each
 * click is one step), the button again or back gives it back. A finger along a level sets it.
 */
@Composable
fun SoundPage(wheelIndex: Int, press: Int, editing: Boolean, nudge: Int, onEdit: (Boolean) -> Unit, onRows: (Int) -> Unit, modifier: Modifier = Modifier) {
    val c = LocalContext.current
    var speakOn by remember { mutableStateOf(speakAnswers(c)) }
    var media by remember { mutableIntStateOf(Sound.steps(c, AudioManager.STREAM_MUSIC).first) }
    val mediaMax = remember { Sound.steps(c, AudioManager.STREAM_MUSIC).second.coerceAtLeast(1) }
    var alarm by remember { mutableIntStateOf(Sound.steps(c, AudioManager.STREAM_ALARM).first) }
    val alarmMax = remember { Sound.steps(c, AudioManager.STREAM_ALARM).second.coerceAtLeast(1) }
    var voice by remember { mutableIntStateOf(Sound.voice(c)) }
    var sfxOn by remember { mutableStateOf(Sfx.enabled(c)) }
    var sfxWheel by remember { mutableStateOf(Sfx.wheel(c)) }
    var sfxLevel by remember { mutableIntStateOf(Sfx.level(c)) }
    var meshMode by remember { mutableIntStateOf(Sfx.mesh(c)) }
    fun nextMesh() { meshMode = Sfx.nextMesh(c); if (meshMode != 2) Sfx.play(Cue.Mesh, force = true) }

    fun setMedia(v: Int) { Sound.setStep(c, AudioManager.STREAM_MUSIC, v); media = Sound.steps(c, AudioManager.STREAM_MUSIC).first }
    fun setAlarm(v: Int) { Sound.setStep(c, AudioManager.STREAM_ALARM, v); alarm = Sound.steps(c, AudioManager.STREAM_ALARM).first }
    fun setVoice(v: Int) { Sound.setVoice(c, v); voice = Sound.voice(c) }
    fun setSfx(v: Int) { Sfx.setLevel(c, v); sfxLevel = Sfx.level(c); Sfx.play(Cue.Select) }
    fun toggleSfx() { sfxOn = Sfx.toggle(c); Sfx.play(Cue.Select) }
    fun toggleWheel() { sfxWheel = Sfx.toggleWheel(c); Sfx.play(Cue.Tick) }
    val span = Sound.VOICE_MAX - Sound.VOICE_MIN

    LaunchedEffect(Unit) { onRows(8) }
    val sel = wheelIndex.coerceIn(0, 7)
    var seenNudge by remember { mutableIntStateOf(nudge) }
    LaunchedEffect(nudge) {
        val d = nudge - seenNudge; seenNudge = nudge
        if (!editing || d == 0) return@LaunchedEffect
        when (sel) {
            1 -> setMedia(media + d)
            2 -> setVoice(voice + d * 10)
            3 -> setAlarm(alarm + d)
            6 -> setSfx(sfxLevel + d * 10)
        }
    }
    var handled by remember { mutableIntStateOf(press) }
    LaunchedEffect(press) {
        if (press == handled) return@LaunchedEffect
        handled = press
        when (sel) {
            0 -> speakOn = toggleSpeakAnswers(c)
            4 -> toggleSfx()
            5 -> toggleWheel()
            7 -> nextMesh()
            else -> onEdit(!editing)
        }
    }
    val on = t("common.on_2"); val off = t("common.off_3")
    val list = rememberLazyListState()
    LaunchedEffect(sel) { list.animateScrollToItem((sel - 1).coerceAtLeast(0)) }
    LazyColumn(modifier.fillMaxWidth(), state = list, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item { OsRow(t("common.spoken_answers"), sel == 0, value = if (speakOn) on else t("common.text")) { speakOn = toggleSpeakAnswers(c) } }
        item { OsLevel(t("sound.main"), media * 100 / mediaMax, sel == 1, editing && sel == 1) { setMedia((it * mediaMax / 100f).roundToInt()) } }
        item {
            val p = (voice - Sound.VOICE_MIN) * 100 / span
            OsLevel(t("sound.answer_voice"), p, sel == 2, editing && sel == 2, shown = "$voice%") { setVoice(Sound.VOICE_MIN + it * span / 100) }
        }
        item { OsLevel(t("common.alarm"), alarm * 100 / alarmMax, sel == 3, editing && sel == 3) { setAlarm((it * alarmMax / 100f).roundToInt()) } }
        item { OsRow(t("sound.interface_sounds"), sel == 4, value = if (sfxOn) on else off) { toggleSfx() } }
        item { OsRow(t("sound.wheel_clicks"), sel == 5, value = if (sfxWheel) on else off) { toggleWheel() } }
        item { OsLevel(t("sound.sounds"), sfxLevel, sel == 6, editing && sel == 6) { setSfx(it) } }
        item { OsRow(t("sound.mesh_signal"), sel == 7, value = when (meshMode) { 0 -> t("sound.personal"); 1 -> t("sound.all"); else -> off }) { nextMesh() } }
        item {
            OsText(
                t("sound.main_covers_the_radio"),
                OsType.Small, color = Os.Ash, lines = 6,
            )
        }
    }
}
