package app.colorcrop.editor.ui.video

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.colorcrop.editor.engine.gpu.PreviewResolution
import app.colorcrop.editor.engine.video.VideoMediaInfo
import app.colorcrop.editor.engine.video.VideoModeSupport
import app.colorcrop.editor.engine.video.setVideoDataSource
import app.colorcrop.editor.ui.theme.SsDimens
import app.colorcrop.editor.ui.theme.SsTheme
import app.colorcrop.editor.ui.theme.SsType
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "ColorCropVideo"
private const val SCRUB_MAX_LONG_EDGE = 960

private data class FrameSeekRequest(val timeMs: Long, val exact: Boolean)

private class DecodedPickerFrame(
  val bitmap: Bitmap,
  val imageBitmap: ImageBitmap,
  val timeMs: Long,
  val exact: Boolean,
)

/**
 * Single-threaded [MediaMetadataRetriever] owner for [VideoFramePickerScreen].
 * Serializes every decode and queues `release()` behind any in-flight call so
 * the retriever is never touched concurrently or on the main thread.
 */
private class FramePickerDecoder(
  private val context: Context,
  private val video: VideoMediaInfo,
) {
  private val executor = Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "colorcrop-frame-picker").apply { isDaemon = true }
  }
  private val dispatcher = executor.asCoroutineDispatcher()
  private var retriever: MediaMetadataRetriever? = null
  private var closed = false
  private var sourceBound = false

  private fun ensureRetriever(): MediaMetadataRetriever? {
    if (closed) return null
    retriever?.let { return it }
    val created = MediaMetadataRetriever()
    return try {
      created.setVideoDataSource(context.applicationContext, Uri.parse(video.uri))
      retriever = created
      sourceBound = true
      created
    } catch (t: Throwable) {
      runCatching { created.release() }
      Log.e(TAG, "Frame picker failed to bind data source for ${video.uri}", t)
      throw t
    }
  }

  suspend fun decode(timeMs: Long, exact: Boolean): Bitmap? {
    val maxLongEdge = if (exact) PreviewResolution.IDLE_LONG_EDGE else SCRUB_MAX_LONG_EDGE
    val option = if (exact) {
      MediaMetadataRetriever.OPTION_CLOSEST
    } else {
      MediaMetadataRetriever.OPTION_CLOSEST_SYNC
    }
    val timeUs = (timeMs.coerceAtLeast(0L) * 1000L)
    return try {
      withContext(dispatcher) {
        val r = ensureRetriever() ?: return@withContext null
        val raw = runCatching {
          r.getScaledFrameAtTime(timeUs, option, maxLongEdge, maxLongEdge)
        }.getOrNull() ?: r.getFrameAtTime(timeUs, option) ?: return@withContext null
        normalizeFrame(
          raw = raw,
          displayWidth = video.displayWidth,
          displayHeight = video.displayHeight,
          rotationDegrees = video.rotationDegrees,
          maxLongEdge = maxLongEdge,
        )
      }
    } catch (c: CancellationException) {
      throw c
    } catch (_: RejectedExecutionException) {
      null
    } catch (t: Throwable) {
      Log.e(TAG, "Frame decode failed at ${timeMs}ms (exact=$exact)", t)
      null
    }
  }

  fun close() {
    runCatching {
      executor.execute {
        closed = true
        if (sourceBound || retriever != null) {
          runCatching { retriever?.release() }
          retriever = null
          sourceBound = false
        }
      }
    }
    executor.shutdown()
  }

  private fun normalizeFrame(
    raw: Bitmap,
    displayWidth: Int,
    displayHeight: Int,
    rotationDegrees: Int,
    maxLongEdge: Int,
  ): Bitmap {
    var current = raw
    val rotation = ((rotationDegrees % 360) + 360) % 360
    if ((rotation == 90 || rotation == 270) && displayWidth > 0 && displayHeight > 0) {
      val expectPortrait = displayHeight > displayWidth
      val expectLandscape = displayWidth > displayHeight
      val gotPortrait = current.height > current.width
      val gotLandscape = current.width > current.height
      if ((expectPortrait && gotLandscape) || (expectLandscape && gotPortrait)) {
        val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
        val rotated = Bitmap.createBitmap(current, 0, 0, current.width, current.height, matrix, true)
        if (rotated !== current) {
          if (!current.isRecycled) current.recycle()
          current = rotated
        }
      }
    }
    val longEdge = max(current.width, current.height)
    if (maxLongEdge > 0 && longEdge > maxLongEdge) {
      val scale = maxLongEdge.toFloat() / longEdge.toFloat()
      val dstW = (current.width * scale).roundToInt().coerceAtLeast(1)
      val dstH = (current.height * scale).roundToInt().coerceAtLeast(1)
      val scaled = Bitmap.createScaledBitmap(current, dstW, dstH, true)
      if (scaled !== current) {
        if (!current.isRecycled) current.recycle()
        current = scaled
      }
    }
    if (current.config != Bitmap.Config.ARGB_8888) {
      val converted = current.copy(Bitmap.Config.ARGB_8888, false)
      if (converted != null) {
        if (!current.isRecycled) current.recycle()
        current = converted
      }
    }
    return current
  }
}

/**
 * Full-screen frame chooser shown when the user imports a video (or taps
 * "Change Frame" inside the editor top bar). Scrubs with `OPTION_CLOSEST_SYNC`
 * while dragging and refines with `OPTION_CLOSEST` on finger lift, then hands
 * the exact upright ARGB_8888 frame bitmap to the existing photo editor.
 */
@Composable
fun VideoFramePickerScreen(
  video: VideoMediaInfo,
  initialFrameMs: Long = 0L,
  onCancel: () -> Unit,
  onConfirmFrame: (frameMs: Long, frameBitmap: Bitmap) -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val duration = video.durationMs.coerceAtLeast(1L)
  val startMs = initialFrameMs.coerceIn(0L, duration)
  var selectedMs by remember(video.uri, startMs) { mutableLongStateOf(startMs) }
  var isDragging by remember(video.uri) { mutableStateOf(false) }
  var displayedFrame by remember(video.uri) { mutableStateOf<DecodedPickerFrame?>(null) }
  var isDecoding by remember(video.uri) { mutableStateOf(true) }
  var isConfirming by remember(video.uri) { mutableStateOf(false) }
  var decodeError by remember(video.uri) { mutableStateOf<String?>(null) }
  val scope = rememberCoroutineScope()

  val decoder = remember(video.uri) { FramePickerDecoder(context, video) }
  val seekChannel = remember(video.uri) { Channel<FrameSeekRequest>(Channel.CONFLATED) }
  // Keep a small delay window before recycling superseded scrub bitmaps so
  // Compose never renders a recycled bitmap mid-frame.
  val retiredFrames = remember(video.uri) { ArrayDeque<Bitmap>() }

  DisposableEffect(decoder) {
    onDispose {
      seekChannel.close()
      decoder.close()
      retiredFrames.clear()
    }
  }

  LaunchedEffect(decoder, seekChannel) {
    seekChannel.trySend(FrameSeekRequest(startMs, exact = true))
    for (req in seekChannel) {
      isDecoding = true
      val bmp = decoder.decode(req.timeMs, req.exact)
      if (bmp != null) {
        val prev = displayedFrame?.bitmap
        displayedFrame = DecodedPickerFrame(
          bitmap = bmp,
          imageBitmap = bmp.asImageBitmap(),
          timeMs = req.timeMs,
          exact = req.exact,
        )
        decodeError = null
        if (prev != null && prev !== bmp) {
          retiredFrames.addLast(prev)
          while (retiredFrames.size > 3) {
            val old = retiredFrames.removeFirst()
            if (!old.isRecycled) runCatching { old.recycle() }
          }
        }
      } else if (displayedFrame == null) {
        decodeError = "Could not decode frame from this video"
      }
      isDecoding = false
    }
  }

  val metadataText = remember(video.displayWidth, video.displayHeight, video.frameRate) {
    VideoModeSupport.formatResolutionFps(video.displayWidth, video.displayHeight, video.frameRate)
  }

  val aspect = remember(video.displayWidth, video.displayHeight, displayedFrame) {
    val frame = displayedFrame?.bitmap
    val w = (frame?.width ?: video.displayWidth).coerceAtLeast(1)
    val h = (frame?.height ?: video.displayHeight).coerceAtLeast(1)
    w.toFloat() / h.toFloat()
  }

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(SsTheme.bg)
      .statusBarsPadding()
      .navigationBarsPadding(),
  ) {
    // Top bar
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .height(56.dp)
        .padding(horizontal = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(
        modifier = Modifier
          .size(48.dp)
          .clip(RoundedCornerShape(12.dp))
          .clickable(enabled = !isConfirming, role = Role.Button, onClick = onCancel),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = Icons.Outlined.Close,
          contentDescription = "Cancel",
          tint = SsTheme.iconInactive,
          modifier = Modifier.size(24.dp),
        )
      }
      Column(
        modifier = Modifier
          .weight(1f)
          .padding(horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        Text(
          text = "Choose Frame",
          style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Medium),
          color = SsTheme.textPrimary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = video.displayName,
          style = TextStyle(fontSize = 11.sp),
          color = SsTheme.textSecondary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Spacer(modifier = Modifier.size(48.dp))
    }

    // Video frame preview stage
    BoxWithConstraints(
      modifier = Modifier
        .fillMaxWidth()
        .weight(1f)
        .background(SsTheme.bgCanvas)
        .padding(horizontal = 12.dp, vertical = 8.dp),
      contentAlignment = Alignment.Center,
    ) {
      val maxW = maxWidth
      val maxH = maxHeight
      val candidateH = if (aspect > 0f) maxW / aspect else maxH
      val fitW = if (candidateH <= maxH) maxW else maxH * aspect
      val fitH = if (candidateH <= maxH) candidateH else maxH

      val frame = displayedFrame
      if (frame != null) {
        Image(
          bitmap = frame.imageBitmap,
          contentDescription = "Selected video frame",
          contentScale = ContentScale.Fit,
          modifier = Modifier
            .size(fitW, fitH)
            .clip(RoundedCornerShape(6.dp)),
        )
      } else if (decodeError != null) {
        Column(
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.padding(24.dp),
        ) {
          Icon(
            imageVector = Icons.Outlined.Movie,
            contentDescription = null,
            tint = SsTheme.textMuted,
            modifier = Modifier.size(36.dp),
          )
          Text(
            text = decodeError ?: "Could not decode frame",
            style = SsType.Body,
            color = SsTheme.danger,
            textAlign = TextAlign.Center,
          )
        }
      } else {
        CircularProgressIndicator(
          modifier = Modifier.size(28.dp),
          color = SsTheme.accent,
          strokeWidth = 2.5.dp,
        )
      }

      if ((isDecoding && frame != null) || isConfirming) {
        Box(
          modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = 8.dp)
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(SsTheme.hudBg)
            .border(1.dp, SsTheme.borderHud, RoundedCornerShape(SsDimens.RadiusPill))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            CircularProgressIndicator(
              modifier = Modifier.size(12.dp),
              color = SsTheme.accent,
              strokeWidth = 1.8.dp,
            )
            Text(
              text = when {
                isConfirming -> "Loading exact frame…"
                isDragging -> "Scrubbing…"
                else -> "Refining frame…"
              },
              style = SsType.HudLabel,
              color = SsTheme.textLabel,
            )
          }
        }
      }
    }

    // Bottom scrubber & action controls
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .background(SsTheme.panel)
        .padding(bottom = 12.dp),
    ) {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .height(1.dp)
          .background(SsTheme.divider.copy(alpha = 0.6f)),
      )
      Spacer(modifier = Modifier.height(12.dp))

      // Timecode + resolution / FPS
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "${VideoModeSupport.formatVideoTimecode(selectedMs)} / ${VideoModeSupport.formatVideoTimecode(duration)}",
          style = TextStyle(
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = FontFamily.Monospace,
            fontFeatureSettings = "tnum",
          ),
          color = SsTheme.textPrimary,
          maxLines = 1,
          softWrap = false,
        )
        Spacer(modifier = Modifier.weight(1f))
        if (metadataText.isNotEmpty()) {
          Text(
            text = metadataText,
            style = TextStyle(
              fontSize = 11.sp,
              fontFeatureSettings = "tnum",
            ),
            color = SsTheme.textSecondary,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }

      // Scrubber track: OPTION_CLOSEST_SYNC while dragging, OPTION_CLOSEST on release
      val accent = SsTheme.accent
      val trackBg = SsTheme.surfaceCard
      val bg = SsTheme.panel
      Canvas(
        modifier = Modifier
          .fillMaxWidth()
          .height(48.dp)
          .padding(horizontal = 16.dp)
          .pointerInput(duration, isConfirming) {
            if (isConfirming) return@pointerInput
            val inset = 10.dp.toPx()
            awaitEachGesture {
              val down = awaitFirstDown(requireUnconsumed = false)
              val usableW = (size.width.toFloat() - inset * 2f).coerceAtLeast(1f)
              fun msAt(x: Float): Long =
                (((x - inset) / usableW).coerceIn(0f, 1f) * duration).roundToLong().coerceIn(0L, duration)
              isDragging = true
              var currentMs = msAt(down.position.x)
              selectedMs = currentMs
              seekChannel.trySend(FrameSeekRequest(currentMs, exact = false))
              down.consume()
              while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) {
                  currentMs = msAt(change.position.x)
                  change.consume()
                  break
                }
                val nextMs = msAt(change.position.x)
                if (nextMs != currentMs) {
                  currentMs = nextMs
                  selectedMs = nextMs
                  seekChannel.trySend(FrameSeekRequest(nextMs, exact = false))
                }
                change.consume()
              }
              isDragging = false
              selectedMs = currentMs
              seekChannel.trySend(FrameSeekRequest(currentMs, exact = true))
            }
          },
      ) {
        val inset = 10.dp.toPx()
        val trackW = (size.width - inset * 2f).coerceAtLeast(1f)
        val midY = size.height / 2f
        val trackH = 4.dp.toPx()
        val progress = (selectedMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
        drawRoundRect(
          color = trackBg,
          topLeft = Offset(inset, midY - trackH / 2f),
          size = Size(trackW, trackH),
          cornerRadius = CornerRadius(trackH / 2f),
        )
        drawRoundRect(
          color = accent,
          topLeft = Offset(inset, midY - trackH / 2f),
          size = Size(trackW * progress, trackH),
          cornerRadius = CornerRadius(trackH / 2f),
        )
        val thumbX = inset + trackW * progress
        val outerR = if (isDragging) 10.dp.toPx() else 8.5.dp.toPx()
        drawCircle(color = bg, center = Offset(thumbX, midY), radius = outerR)
        drawCircle(color = accent, center = Offset(thumbX, midY), radius = outerR * 0.78f)
        drawCircle(color = bg, center = Offset(thumbX, midY), radius = outerR * 0.28f)
      }

      Spacer(modifier = Modifier.height(6.dp))

      // Actions: Cancel + Grade This Frame
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Box(
          modifier = Modifier
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(SsTheme.surfaceCard)
            .border(1.dp, SsTheme.border, RoundedCornerShape(SsDimens.RadiusPill))
            .clickable(enabled = !isConfirming, role = Role.Button, onClick = onCancel)
            .padding(horizontal = 22.dp, vertical = 13.dp),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            text = "Cancel",
            style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
            color = SsTheme.textPrimary,
            maxLines = 1,
          )
        }

        val canConfirm = displayedFrame != null && !isConfirming && !isDragging
        Box(
          modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(if (canConfirm) SsTheme.accent else SsTheme.surfaceCard)
            .clickable(enabled = canConfirm, role = Role.Button) {
              val current = displayedFrame
              val targetMs = selectedMs
              if (current != null && current.exact && current.timeMs == targetMs && !current.bitmap.isRecycled) {
                // Ownership transfers to EditorViewModel; drop local reference so
                // dispose/retirement never recycles the active editor bitmap.
                retiredFrames.remove(current.bitmap)
                onConfirmFrame(targetMs, current.bitmap)
              } else {
                isConfirming = true
                scope.launch {
                  val exact = decoder.decode(targetMs, exact = true)
                    ?: current?.bitmap?.takeIf { !it.isRecycled }
                  if (exact != null) {
                    retiredFrames.remove(exact)
                    onConfirmFrame(targetMs, exact)
                  } else {
                    decodeError = "Could not decode selected frame"
                    isConfirming = false
                  }
                }
              }
            }
            .padding(horizontal = 20.dp, vertical = 13.dp),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            text = "Grade This Frame",
            style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
            color = if (canConfirm) SsTheme.accentContent else SsTheme.textMuted,
            maxLines = 1,
          )
        }
      }
    }
  }
}
