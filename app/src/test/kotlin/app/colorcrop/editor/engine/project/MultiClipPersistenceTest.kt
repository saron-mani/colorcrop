package app.colorcrop.editor.engine.project

import app.colorcrop.editor.engine.model.BrushStroke
import app.colorcrop.editor.engine.model.EditLayer
import app.colorcrop.editor.engine.model.LayerMask
import app.colorcrop.editor.engine.model.Point2D
import app.colorcrop.editor.engine.video.EasingType
import app.colorcrop.editor.engine.video.Keyframe
import app.colorcrop.editor.engine.video.KeyframeTrack
import app.colorcrop.editor.engine.video.MaskStrokeKeyframe
import app.colorcrop.editor.engine.video.VideoAudioTrack
import app.colorcrop.editor.engine.video.VideoClip
import app.colorcrop.editor.engine.video.VideoSessionMeta
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files

class MultiClipPersistenceTest {

  private val root: File = Files.createTempDirectory("colorcrop-multiclip-store").toFile()
  private val store = ProjectStore(rootDir = root, clock = { 5_000L }, idGenerator = { "proj-multi" })

  private fun sampleStroke(): BrushStroke = BrushStroke(
    points = listOf(Point2D(0.2, 0.3), Point2D(0.6, 0.7)),
    size = 0.12,
    flow = 0.85,
    hardness = 0.3,
    eraser = false,
  )

  private fun clipOne(): VideoClip = VideoClip(
    clipId = "clip_1",
    uri = "content://media/picker/0/video/1",
    displayName = "beach.mp4",
    sourceDurationMs = 8_000L,
    trimStartMs = 1_000L,
    trimEndMs = 5_500L,
    fps = 29.97f,
    width = 1080,
    height = 1920,
    rotation = 90,
    selectedFrameMs = 1_800L,
    layers = listOf(
      EditLayer(
        id = "layer-tune",
        tool = "tuneImage",
        params = linkedMapOf("brightness" to 22.0, "contrast" to 8.0),
        mask = LayerMask(
          type = "brush",
          strokes = listOf(sampleStroke()),
          inverted = true,
          offsetX = 0.1,
          offsetY = -0.1,
        ),
        enabled = true,
      ),
    ),
    keyframes = listOf(
      KeyframeTrack(
        layerId = "layer-tune",
        paramKey = "brightness",
        keyframes = listOf(
          Keyframe(0L, 10.0, EasingType.LINEAR),
          Keyframe(1_500L, 30.0, EasingType.EASE_IN_OUT),
        ),
      ),
    ),
    maskKeyframes = mapOf(
      "layer-tune" to listOf(
        MaskStrokeKeyframe(
          timeMs = 800L,
          strokes = listOf(sampleStroke()),
          offsetX = 0.25,
          offsetY = 0.15,
          inverted = false,
        ),
      ),
    ),
    thumbPath = "clip_clip_1.jpg",
  )

  private fun clipTwo(): VideoClip = VideoClip(
    clipId = "clip_2",
    uri = "content://media/picker/0/video/2",
    displayName = "street.mp4",
    sourceDurationMs = 4_000L,
    trimStartMs = 0L,
    trimEndMs = 4_000L,
    fps = 30f,
    width = 1920,
    height = 1080,
    rotation = 0,
    selectedFrameMs = 500L,
    layers = emptyList(),
  )

  private fun multiDoc(id: String = "proj-multi"): ProjectDocument = ProjectDocument(
    projectId = id,
    mediaType = ProjectMediaType.VIDEO,
    displayName = "beach.mp4 +1",
    createdAtMs = 0L,
    updatedAtMs = 0L,
    video = VideoSessionMeta(
      uri = "content://media/picker/0/video/2",
      durationMs = 8_500L,
      fps = 30f,
      width = 1920,
      height = 1080,
      rotation = 0,
      selectedFrameMs = 500L,
      keyframes = emptyList(),
      maskKeyframes = emptyMap(),
      audioTrack = VideoAudioTrack(
        cachedFilePath = File(root, "proj-multi/audio.m4a").apply {
          parentFile?.mkdirs()
          writeBytes(byteArrayOf(1, 2, 3))
        }.absolutePath,
        displayName = "song.m4a",
        sourceDurationMs = 20_000L,
        trimStartMs = 0L,
        trimEndMs = 9_000L,
        musicVolume = 0.8f,
        originalVideoVolume = 0.2f,
        fadeOutMs = 1_000,
        mimeType = "audio/mp4a-latm",
      ),
      displayName = "beach.mp4",
      clips = listOf(clipOne(), clipTwo()),
      activeClipId = "clip_1",
    ),
    videoSourceAvailable = true,
    videoSourceUri = "content://media/picker/0/video/2",
  )

  @Test
  fun multiClipProject_roundTripPreservesEveryClipField() {
    val doc = multiDoc()
    store.saveProject(doc)
    val loaded = store.loadProject(doc.projectId)
    assertNotNull(loaded)
    loaded!!
    val sourceVideo = doc.video!!
    val video = loaded.video!!
    assertEquals(2, video.clips.size)
    assertEquals("clip_1", video.activeClipId)
    assertEquals(sourceVideo.clips, video.clips)
    val first = video.clips[0]
    assertEquals(1_000L, first.trimStartMs)
    assertEquals(5_500L, first.trimEndMs)
    assertEquals(1_800L, first.selectedFrameMs)
    assertEquals("clip_clip_1.jpg", first.thumbPath)
    assertEquals(sourceVideo.clips[0].layers, first.layers)
    assertEquals(sourceVideo.clips[0].layers[0].mask, first.layers[0].mask)
    assertEquals(sourceVideo.clips[0].keyframes, first.keyframes)
    assertEquals(sourceVideo.clips[0].maskKeyframes, first.maskKeyframes)
    assertEquals("street.mp4", video.clips[1].displayName)
    assertTrue(video.clips[1].layers.isEmpty())
    assertEquals(sourceVideo.audioTrack, video.audioTrack)
  }

  @Test
  fun legacySingleVideoJson_withoutClipsKey_decodesBackwardCompatible() {
    val legacyJson = JSONObject()
      .put("schema", 1)
      .put("projectId", "legacy-video")
      .put("mediaType", "VIDEO")
      .put("displayName", "old.mp4")
      .put("createdAtMs", 10L)
      .put("updatedAtMs", 20L)
      .put("videoSourceAvailable", true)
      .put("videoSourceFile", "source.mp4")
      .put(
        "video",
        JSONObject()
          .put("uri", "content://media/picker/0/video/old")
          .put("displayName", "old.mp4")
          .put("durationMs", 12_000L)
          .put("fps", 30.0)
          .put("width", 1080)
          .put("height", 1920)
          .put("rotation", 0)
          .put("selectedFrameMs", 500L)
          .put("keyframes", org.json.JSONArray())
          .put("maskKeyframes", JSONObject()),
      )
      .toString()
    val dir = store.projectDir("legacy-video").apply { mkdirs() }
    File(dir, ProjectStore.PROJECT_FILE).writeText(legacyJson)

    val loaded = store.loadProject("legacy-video")
    assertNotNull(loaded)
    loaded!!
    val video = loaded.video!!
    assertTrue(video.clips.isEmpty())
    assertNull(video.activeClipId)
    assertEquals(12_000L, video.durationMs)
    assertEquals("content://media/picker/0/video/old", video.uri)
    assertEquals("source.mp4", loaded.videoSourceFile)
  }

  @Test
  fun summary_countsEditLayersAcrossAllClips() {
    val doc = multiDoc()
    store.saveProject(doc)
    val summary = ProjectJson.decodeSummary(File(store.projectDir(doc.projectId), ProjectStore.PROJECT_FILE).readText(), false)
    assertNotNull(summary)
    // 1 layer in clip_1 + 0 in clip_2 + 0 top-level layers.
    assertEquals(1, summary!!.editCount)
    assertEquals(8_500L, summary.videoDurationMs)
    assertEquals(ProjectMediaType.VIDEO, summary.mediaType)
    assertTrue(summary.hasAudioTrack)
  }

  @Test
  fun saveClipSource_storesClipFile_andDuplicateCopiesIt() {
    val doc = multiDoc()
    store.saveProject(doc)
    val fileName = store.saveClipSource("proj-multi", "clip_2", ByteArrayInputStream(byteArrayOf(9, 8, 7, 6)), minFreeBytes = 0L)
    assertEquals("clip_clip_2.mp4", fileName)
    assertTrue(File(store.projectDir("proj-multi"), "clip_clip_2.mp4").isFile)

    val copy = ProjectStore(rootDir = root).duplicateProject("proj-multi")
    assertNotNull(copy)
    copy!!
    assertEquals(2, copy.video!!.clips.size)
    assertTrue(File(store.projectDir(copy.projectId), "clip_clip_2.mp4").isFile)
  }
}
