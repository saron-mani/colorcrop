package app.colorcrop.editor.ui.video

import android.media.MediaPlayer
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.colorcrop.editor.engine.video.VideoAudioMath
import app.colorcrop.editor.engine.video.VideoAudioTrack
import app.colorcrop.editor.engine.video.VideoModeSupport
import app.colorcrop.editor.ui.EditorUiState
import app.colorcrop.editor.ui.EditorViewModel
import app.colorcrop.editor.ui.StageInteractions
import app.colorcrop.editor.ui.theme.SsTheme
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * Video Music / Audio bottom sheet: import an audio file, extract audio from
 * another video, trim start/end (auto-clamped to video duration), set music and
 * original video audio volumes, pick fade-out (`Off` / `1s` / `2s`), preview
 * trimmed playback via `MediaPlayer`, or remove the audio track.
 */
@Composable
fun VideoAudioSheet(
  state: EditorUiState,
  viewModel: EditorViewModel,
  onImportAudio: () -> Unit,
  onExtractAudioFromVideo: () -> Unit,
  compact: Boolean = false,
) {
  val session = state.videoSession ?: return
  val track = session.audioTrack
  val videoDurationMs = session.durationMs.coerceAtLeast(1L)
  val busy = state.videoAudioBusy

  var isPlaying by remember { mutableStateOf(false) }
  var previewPosMs by remember(track?.cachedFilePath, track?.trimStartMs) {
    mutableLongStateOf(track?.trimStartMs ?: 0L)
  }
  val playerHolder = remember { arrayOfNulls<MediaPlayer>(1) }

  fun stopAndReleasePlayer() {
    isPlaying = false
    val mp = playerHolder[0]
    playerHolder[0] = null
    if (mp != null) {
      runCatching { if (mp.isPlaying) mp.stop() }
      runCatching { mp.release() }
    }
  }

  // Stop & release preview audio on sheet dismissal, track change, or ON_STOP.
  DisposableEffect(track?.cachedFilePath) {
    onDispose { stopAndReleasePlayer() }
  }
  LaunchedEffect(state.videoAudioStopToken) {
    if (state.videoAudioStopToken > 0L) stopAndReleasePlayer()
  }
  // Keep MediaPlayer volume synced in real time while adjusting slider.
  LaunchedEffect(track?.musicVolume, isPlaying) {
    playerHolder[0]?.let { mp ->
      val v = (track?.musicVolume ?: 1f).coerceIn(0f, 1f)
      runCatching { mp.setVolume(v, v) }
    }
  }
  // Poll playhead during preview playback and auto-stop at trimEndMs.
  LaunchedEffect(isPlaying, track?.trimStartMs, track?.trimEndMs) {
    val activeTrack = track ?: return@LaunchedEffect
    while (isPlaying) {
      val mp = playerHolder[0] ?: break
      val pos = runCatching { mp.currentPosition.toLong() }.getOrDefault(activeTrack.trimStartMs)
      previewPosMs = pos.coerceIn(activeTrack.trimStartMs, activeTrack.trimEndMs.coerceAtLeast(activeTrack.trimStartMs))
      if (pos >= activeTrack.trimEndMs) {
        stopAndReleasePlayer()
        previewPosMs = activeTrack.trimStartMs
        break
      }
      delay(60L)
    }
  }

  fun togglePreview(activeTrack: VideoAudioTrack) {
    if (isPlaying) {
      stopAndReleasePlayer()
      return
    }
    stopAndReleasePlayer()
    val mp = MediaPlayer()
    try {
      mp.setDataSource(activeTrack.cachedFilePath)
      mp.prepare()
      val vol = activeTrack.musicVolume.coerceIn(0f, 1f)
      mp.setVolume(vol, vol)
      mp.seekTo(activeTrack.trimStartMs.toInt().coerceAtLeast(0))
      mp.setOnCompletionListener {
        stopAndReleasePlayer()
        previewPosMs = activeTrack.trimStartMs
      }
      mp.start()
      playerHolder[0] = mp
      previewPosMs = activeTrack.trimStartMs
      isPlaying = true
    } catch (_: Throwable) {
      runCatching { mp.release() }
      viewModel.showVideoAudioError("Could not preview audio track")
    }
  }

  val scrimInteraction = remember { MutableInteractionSource() }
  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(SsTheme.scrimTools)
      .clickable(
        interactionSource = scrimInteraction,
        indication = null,
        onClick = {
          stopAndReleasePlayer()
          viewModel.closeSheet()
        },
      ),
    contentAlignment = Alignment.BottomCenter,
  ) {
    val innerInteraction = remember { MutableInteractionSource() }
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
        .background(SsTheme.panel)
        .border(1.dp, SsTheme.divider, RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
        .clickable(interactionSource = innerInteraction, indication = null) {}
        .navigationBarsPadding()
        .verticalScroll(rememberScrollState())
        .padding(bottom = if (compact) 14.dp else 20.dp),
    ) {
      // Header
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .height(56.dp)
          .padding(start = 18.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(
          imageVector = Icons.Outlined.MusicNote,
          contentDescription = null,
          tint = SsTheme.accent,
          modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = "Music / Audio",
          color = SsTheme.textPrimary,
          fontSize = 17.sp,
          fontWeight = FontWeight.Medium,
          modifier = Modifier.weight(1f),
        )
        Box(
          modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button) {
              stopAndReleasePlayer()
              viewModel.closeSheet()
            },
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Outlined.Close,
            contentDescription = "Close",
            tint = SsTheme.iconInactive,
            modifier = Modifier.size(22.dp),
          )
        }
      }

      // Source actions
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        AudioSourceButton(
          icon = Icons.Outlined.AudioFile,
          label = "Import Audio",
          enabled = !busy,
          onClick = {
            stopAndReleasePlayer()
            onImportAudio()
          },
          modifier = Modifier.weight(1f),
        )
        AudioSourceButton(
          icon = Icons.Outlined.Movie,
          label = "From Video",
          enabled = !busy,
          onClick = {
            stopAndReleasePlayer()
            onExtractAudioFromVideo()
          },
          modifier = Modifier.weight(1f),
        )
      }

      if (busy) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 14.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          CircularProgressIndicator(
            modifier = Modifier.size(18.dp),
            color = SsTheme.accent,
            strokeWidth = 2.dp,
          )
          Text("Loading audio track…", color = SsTheme.textSecondary, fontSize = 13.sp)
        }
      }

      if (state.videoAudioError != null) {
        Text(
          text = state.videoAudioError,
          color = SsTheme.danger,
          fontSize = 12.sp,
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 10.dp),
        )
      }

      if (track != null) {
        Spacer(modifier = Modifier.height(14.dp))
        // Loaded track card
        val cardShape = RoundedCornerShape(14.dp)
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .clip(cardShape)
            .background(SsTheme.surfaceCard)
            .border(1.dp, SsTheme.border, cardShape)
            .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Box(
            modifier = Modifier
              .size(48.dp)
              .clip(CircleShape)
              .background(if (isPlaying) SsTheme.accent else SsTheme.surfaceRaised)
              .clickable(role = Role.Button) { togglePreview(track) },
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector = if (isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
              contentDescription = if (isPlaying) "Pause preview" else "Play preview",
              tint = if (isPlaying) SsTheme.accentContent else SsTheme.textPrimary,
              modifier = Modifier.size(22.dp),
            )
          }
          Spacer(modifier = Modifier.width(10.dp))
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = track.displayName,
              color = SsTheme.textPrimary,
              fontSize = 13.sp,
              fontWeight = FontWeight.Medium,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
            val effMs = VideoAudioMath.effectiveDurationMs(track, videoDurationMs)
            Text(
              text = "${VideoModeSupport.formatVideoTimecode(previewPosMs)} / ${VideoModeSupport.formatVideoTimecode(effMs)} clip-synced",
              color = SsTheme.textSecondary,
              fontSize = 11.sp,
              maxLines = 1,
            )
          }
          Box(
            modifier = Modifier
              .size(48.dp)
              .clip(RoundedCornerShape(12.dp))
              .clickable(role = Role.Button) {
                stopAndReleasePlayer()
                viewModel.removeVideoAudio()
              },
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector = Icons.Outlined.Delete,
              contentDescription = "Remove audio",
              tint = SsTheme.danger,
              modifier = Modifier.size(20.dp),
            )
          }
        }

        Spacer(modifier = Modifier.height(14.dp))
        // Audio Trim Scrubber (edge-safe 20.dp horizontal margin, clamped to video duration)
        val srcMax = track.sourceDurationMs.coerceAtLeast(1L).toFloat()
        Text(
          text = "Trim (${VideoModeSupport.formatVideoTimecode(track.trimStartMs)} – ${VideoModeSupport.formatVideoTimecode(track.trimEndMs)} · video ${VideoModeSupport.formatVideoTimecode(videoDurationMs)})",
          color = SsTheme.textSecondary,
          fontSize = 12.sp,
          modifier = Modifier.padding(horizontal = StageInteractions.SLIDER_SAFE_MARGIN_DP.dp),
        )
        Spacer(modifier = Modifier.height(4.dp))
        LabeledAudioSlider(
          label = "Start",
          value = track.trimStartMs.toFloat().coerceIn(0f, srcMax),
          range = 0f..srcMax,
          valueText = VideoModeSupport.formatVideoTimecode(track.trimStartMs),
          onValueChange = { v ->
            stopAndReleasePlayer()
            val nextStart = v.toLong().coerceIn(0L, track.sourceDurationMs)
            val desiredEnd = maxOf(track.trimEndMs, nextStart)
            viewModel.updateVideoAudioTrack {
              VideoAudioMath.clampToVideoDuration(
                it.copy(trimStartMs = nextStart, trimEndMs = desiredEnd),
                videoDurationMs,
              )
            }
          },
        )
        LabeledAudioSlider(
          label = "End",
          value = track.trimEndMs.toFloat().coerceIn(0f, srcMax),
          range = 0f..srcMax,
          valueText = VideoModeSupport.formatVideoTimecode(track.trimEndMs),
          onValueChange = { v ->
            stopAndReleasePlayer()
            val rawEnd = v.toLong().coerceIn(track.trimStartMs, track.sourceDurationMs)
            viewModel.updateVideoAudioTrack {
              VideoAudioMath.clampToVideoDuration(
                it.copy(trimEndMs = rawEnd),
                videoDurationMs,
              )
            }
          },
        )

        Spacer(modifier = Modifier.height(10.dp))
        // Volume controls
        LabeledAudioSlider(
          label = "Music",
          value = track.musicVolume * 100f,
          range = 0f..100f,
          valueText = "${(track.musicVolume * 100f).roundToInt()}%",
          onValueChange = { v ->
            viewModel.updateVideoAudioTrack { it.copy(musicVolume = (v / 100f).coerceIn(0f, 1f)) }
          },
        )
        LabeledAudioSlider(
          label = "Original",
          value = track.originalVideoVolume * 100f,
          range = 0f..100f,
          valueText = "${(track.originalVideoVolume * 100f).roundToInt()}%",
          onValueChange = { v ->
            viewModel.updateVideoAudioTrack { it.copy(originalVideoVolume = (v / 100f).coerceIn(0f, 1f)) }
          },
        )

        Spacer(modifier = Modifier.height(12.dp))
        // Fade Out toggle chips
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = StageInteractions.SLIDER_SAFE_MARGIN_DP.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text(
            text = "Fade Out",
            color = SsTheme.textSecondary,
            fontSize = 12.sp,
            modifier = Modifier.width(64.dp),
          )
          VideoAudioMath.FADE_OPTIONS_MS.forEach { fadeMs ->
            val selected = track.fadeOutMs == fadeMs
            val label = if (fadeMs == 0) "Off" else "${fadeMs / 1000}s"
            Box(
              modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(if (selected) SsTheme.accent else SsTheme.surfaceCard)
                .border(1.dp, if (selected) SsTheme.accent else SsTheme.border, RoundedCornerShape(18.dp))
                .clickable(role = Role.Button) {
                  viewModel.updateVideoAudioTrack { it.copy(fadeOutMs = fadeMs) }
                },
              contentAlignment = Alignment.Center,
            ) {
              Text(
                text = label,
                color = if (selected) SsTheme.accentContent else SsTheme.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
              )
            }
          }
        }
      } else if (!busy) {
        Text(
          text = "Add music or extract sound from any clip. Ends auto-trim to match your video length.",
          color = SsTheme.textMuted,
          fontSize = 12.sp,
          modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
        )
      }
    }
  }
}

@Composable
private fun AudioSourceButton(
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  label: String,
  enabled: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val shape = RoundedCornerShape(14.dp)
  Row(
    modifier = modifier
      .heightIn(min = 48.dp)
      .clip(shape)
      .background(SsTheme.surfaceCard)
      .border(1.dp, SsTheme.border, shape)
      .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
      .padding(horizontal = 12.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.Center,
  ) {
    Icon(imageVector = icon, contentDescription = null, tint = SsTheme.accent, modifier = Modifier.size(18.dp))
    Spacer(modifier = Modifier.width(6.dp))
    Text(
      text = label,
      color = if (enabled) SsTheme.textPrimary else SsTheme.textMuted,
      fontSize = 13.sp,
      fontWeight = FontWeight.Medium,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
private fun LabeledAudioSlider(
  label: String,
  value: Float,
  range: ClosedFloatingPointRange<Float>,
  valueText: String,
  onValueChange: (Float) -> Unit,
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = 44.dp)
      .padding(horizontal = StageInteractions.SLIDER_SAFE_MARGIN_DP.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Text(
      text = label,
      color = SsTheme.textSecondary,
      fontSize = 12.sp,
      modifier = Modifier.width(56.dp),
      maxLines = 1,
    )
    Slider(
      value = value.coerceIn(range.start, range.endInclusive),
      onValueChange = onValueChange,
      valueRange = range,
      modifier = Modifier.weight(1f),
    )
    Text(
      text = valueText,
      color = SsTheme.textPrimary,
      fontSize = 12.sp,
      fontWeight = FontWeight.Medium,
      maxLines = 1,
    )
  }
}
