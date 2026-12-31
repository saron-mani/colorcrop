package app.colorcrop.editor.engine.video

import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.JsonMap
import java.util.concurrent.atomic.AtomicReference

/**
 * Immutable snapshot of everything the GL thread needs for one video frame.
 *
 * The UI/ViewModel publishes a fresh snapshot on edits through
 * [VideoSnapshotHolder] (lock-free [AtomicReference]); the GL thread reads it
 * once per frame. The snapshot holds immutable layer/track lists so no
 * per-frame deep copies are required.
 */
data class VideoFrameSnapshot(
    val layers: List<EditLayer> = emptyList(),
    val keyframeTracks: List<KeyframeTrack> = emptyList(),
    /** Hold-to-compare original bypasses every layer. */
    val bypassOriginal: Boolean = false,
)

/** Thread-safe holder shared between the UI thread and Media3's GL thread. */
class VideoSnapshotHolder(initial: VideoFrameSnapshot = VideoFrameSnapshot()) {
    private val ref = AtomicReference(initial)

    fun get(): VideoFrameSnapshot = ref.get()

    fun set(snapshot: VideoFrameSnapshot) {
        ref.set(snapshot)
    }

    /** Builds a snapshot from the editor state and publishes it atomically. */
    fun publish(
        layers: List<EditLayer>,
        keyframeTracks: List<KeyframeTrack>,
        bypassOriginal: Boolean = false,
    ): VideoFrameSnapshot {
        val snapshot = VideoFrameSnapshot(layers, keyframeTracks, bypassOriginal)
        ref.set(snapshot)
        return snapshot
    }
}

/** One evaluated layer pass in the GL stack. */
data class VideoPassSpec(
    val layerId: String,
    val tool: String,
    val params: JsonMap,
    val timeMs: Long,
)

/**
 * Pure planning helpers used by tests and by the GL program's fast path:
 * which video layers are active and what their keyframe-evaluated params are
 * at a given timestamp.
 */
object VideoFramePlanner {
    val supportedTools: Set<String> get() = VideoShaderSource.SUPPORTED_TOOLS

    /** Enabled, video-supported layers in stack order (empty when bypassed). */
    fun activeLayers(snapshot: VideoFrameSnapshot): List<EditLayer> {
        if (snapshot.bypassOriginal || snapshot.layers.isEmpty()) return emptyList()
        return snapshot.layers.filter { it.enabled && VideoShaderSource.isSupported(it.tool) }
    }

    /** Fully evaluated passes at [timeMs] (keyframes applied to each layer). */
    fun passes(snapshot: VideoFrameSnapshot, timeMs: Long): List<VideoPassSpec> =
        activeLayers(snapshot).map { layer ->
            val evaluated = KeyframeEvaluator.evaluateLayer(layer, snapshot.keyframeTracks, timeMs)
            VideoPassSpec(layer.id, layer.tool, evaluated.params, timeMs)
        }
}
