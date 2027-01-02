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
import app.colorcrop.editor.engine.video.VideoSessionMeta
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files

class ProjectStoreTest {

  private val root: File = Files.createTempDirectory("colorcrop-projects-test").toFile()
  private var now = 1_000L
  private val store = ProjectStore(rootDir = root, clock = { now })

  @After
  fun tearDown() {
    root.deleteRecursively()
  }

  private fun sampleStroke(eraser: Boolean = false) = BrushStroke(
    points = listOf(Point2D(0.1, 0.2), Point2D(0.4, 0.6)),
    size = 0.12,
    flow = 0.8,
    hardness = 0.3,
    eraser = eraser,
  )

  private fun sampleMask() = LayerMask(
    type = "brush",
    strokes = listOf(sampleStroke()),
    inverted = true,
    showOverlay = false,
    offsetX = 0.05,
    offsetY = -0.02,
    secondaryStrokes = listOf(sampleStroke(eraser = true)),
    secondaryOffsetX = -0.04,
    secondaryOffsetY = 0.07,
    secondaryInverted = true,
    blendT = 0.35f,
  )

  private fun samplePhotoLayers(): List<EditLayer> = listOf(
    EditLayer(
      id = "layer-tune",
      tool = "tuneImage",
      params = linkedMapOf(
        "brightness" to 12.0,
        "contrast" to -8.0,
        "saturation" to 3.5,
        "structure" to 0.0,
        "highlights" to 0.0,
        "shadows" to 0.0,
        "ambiance" to 0.0,
        "enabledFlag" to true,
        "note" to "keep me",
      ),
      enabled = true,
    ),
    EditLayer(
      id = "layer-selective",
      tool = "selective",
      params = linkedMapOf(
        "points" to listOf(
          linkedMapOf(
            "id" to "pt-1",
            "x" to 0.25,
            "y" to 0.75,
            "radius" to 0.3,
            "brightness" to 15.0,
            "contrast" to 2.0,
            "saturation" to -5.0,
            "structure" to 4.0,
            "temperature" to 10.0,
            "tint" to -3.0,
            "sampleR" to 0.5,
            "sampleG" to 0.4,
            "sampleB" to 0.3,
          ),
        ),
        "activePoint" to 0.0,
        "addMode" to true,
      ),
      mask = sampleMask(),
      enabled = true,
    ),
    EditLayer(
      id = "layer-curves",
      tool = "curves",
      params = linkedMapOf(
        "rgbPoints" to listOf(
          linkedMapOf("x" to 0.0, "y" to 0.0),
          linkedMapOf("x" to 0.4, "y" to 0.55),
          linkedMapOf("x" to 1.0, "y" to 1.0),
        ),
        "rPoints" to listOf(linkedMapOf("x" to 0.0, "y" to 0.0)),
      ),
      enabled = true,
    ),
    EditLayer(
      id = "layer-brush",
      tool = "brush",
      params = linkedMapOf(
        "strokes" to listOf(
          linkedMapOf(
            "points" to listOf(linkedMapOf("x" to 0.2, "y" to 0.3), linkedMapOf("x" to 0.5, "y" to 0.6)),
            "size" to 0.1,
            "flow" to 0.9,
            "hardness" to 0.4,
            "eraser" to false,
          ),
        ),
      ),
      enabled = false,
    ),
    EditLayer(
      id = "layer-crop",
      tool = "crop",
      params = linkedMapOf(
        "left" to 0.05,
        "top" to 0.1,
        "right" to 0.95,
        "bottom" to 0.9,
        "straighten" to 7.5,
        "aspect" to "free",
      ),
      enabled = true,
    ),
    EditLayer(
      id = "layer-lut",
      tool = "lut",
      params = linkedMapOf("lutId" to "custom_abc123", "intensity" to 80.0),
      enabled = true,
    ),
    EditLayer(
      id = "layer-overlay",
      tool = "overlay",
      params = linkedMapOf(
        "imagePath" to "/data/user/0/app.colorcrop.editor/files/overlays/xyz.png",
        "blendMode" to "screen",
        "opacity" to 0.65,
        "tx" to 0.1,
        "ty" to -0.2,
        "scale" to 1.2,
        "rotation" to 15.0,
      ),
      enabled = true,
    ),
    EditLayer(
      id = "layer-text",
      tool = "text",
      params = linkedMapOf(
        "text" to "ColorCrop",
        "color" to "#FFFFFF",
        "scale" to 100.0,
        "x" to 0.5,
        "y" to 0.8,
        "startMs" to 500.0,
        "endMs" to 3200.0,
        "style" to "pill",
      ),
      enabled = true,
    ),
  )

  private fun samplePhotoDoc(id: String = "proj-photo") = ProjectDocument(
    projectId = id,
    mediaType = ProjectMediaType.PHOTO,
    displayName = "portrait.jpg",
    createdAtMs = 0L,
    updatedAtMs = 0L,
    layers = samplePhotoLayers(),
    photoSource = ProjectPhotoSource(ProjectPhotoSource.ASSET, "samples/portrait.jpg"),
    activeLookId = "quick:golden",
    activeLookLayerIds = setOf("look-a", "look-b"),
  )

  private fun sampleVideoDoc(id: String = "proj-video"): ProjectDocument {
    val audioDir = File(root, id).apply { mkdirs() }
    val audioFile = File(audioDir, "audio.m4a").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
    return ProjectDocument(
      projectId = id,
      mediaType = ProjectMediaType.VIDEO,
      displayName = "clip.mp4",
      createdAtMs = 0L,
      updatedAtMs = 0L,
      layers = listOf(
        EditLayer(
          id = "layer-vig",
          tool = "vignette",
          params = linkedMapOf("outerBrightness" to -30.0, "centerX" to 0.4, "centerY" to 0.6),
          mask = sampleMask(),
          enabled = true,
        ),
      ),
      video = VideoSessionMeta(
        uri = "content://media/picker/0/video/1",
        durationMs = 24_500L,
        fps = 29.97f,
        width = 1080,
        height = 1920,
        rotation = 90,
        selectedFrameMs = 1_250L,
        keyframes = listOf(
          KeyframeTrack(
            layerId = "layer-vig",
            paramKey = "centerX",
            keyframes = listOf(
              Keyframe(0L, 0.2, EasingType.LINEAR),
              Keyframe(2_000L, 0.8, EasingType.EASE_IN_OUT),
            ),
          ),
          KeyframeTrack(
            layerId = "layer-sel",
            paramKey = "point.0.brightness",
            keyframes = listOf(Keyframe(500L, 10.0, EasingType.EASE_IN)),
          ),
        ),
        maskKeyframes = mapOf(
          "layer-vig" to listOf(
            MaskStrokeKeyframe(
              timeMs = 400L,
              strokes = listOf(sampleStroke()),
              offsetX = 0.1,
              offsetY = -0.1,
              inverted = false,
            ),
            MaskStrokeKeyframe(
              timeMs = 1_800L,
              strokes = listOf(sampleStroke(eraser = true)),
              offsetX = -0.2,
              offsetY = 0.2,
              inverted = true,
            ),
          ),
        ),
        audioTrack = VideoAudioTrack(
          cachedFilePath = audioFile.absolutePath,
          displayName = "song.m4a",
          sourceDurationMs = 30_000L,
          trimStartMs = 1_000L,
          trimEndMs = 8_000L,
          musicVolume = 0.75f,
          originalVideoVolume = 0.25f,
          fadeOutMs = 1_000,
          mimeType = "audio/mp4a-latm",
        ),
        displayName = "clip.mp4",
      ),
      videoSourceAvailable = true,
      videoSourceFile = "source.mp4",
      videoSourceUri = "content://media/picker/0/video/1",
      refFrameFile = "ref_frame.jpg",
    )
  }

  @Test
  fun photoProject_roundTripPreservesEveryLayerParamAndMaskField() {
    val doc = samplePhotoDoc()
    val saved = store.saveProject(doc)
    assertEquals(1_000L, saved.createdAtMs)
    assertEquals(1_000L, saved.updatedAtMs)

    val loaded = store.loadProject(doc.projectId)
    assertNotNull(loaded)
    loaded!!
    assertEquals(ProjectMediaType.PHOTO, loaded.mediaType)
    assertEquals("portrait.jpg", loaded.displayName)
    assertEquals(ProjectPhotoSource(ProjectPhotoSource.ASSET, "samples/portrait.jpg"), loaded.photoSource)
    assertEquals("quick:golden", loaded.activeLookId)
    assertEquals(setOf("look-a", "look-b"), loaded.activeLookLayerIds)
    assertNull(loaded.video)
    assertTrue(loaded.videoSourceAvailable)
    assertEquals(doc.layers, loaded.layers)
    // Layer ids and masks survive verbatim (keyframe layer references stay valid).
    assertEquals(doc.layers.map { it.id }, loaded.layers.map { it.id })
    assertEquals(sampleMask(), loaded.layers[1].mask)
    assertEquals(
      "/data/user/0/app.colorcrop.editor/files/overlays/xyz.png",
      loaded.layers[6].params["imagePath"],
    )
    assertEquals(3_200.0, (loaded.layers[7].params["endMs"] as Number).toDouble(), 0.0)
  }

  @Test
  fun videoProject_roundTripPreservesKeyframesMaskKeyframesAndAudioTrack() {
    val doc = sampleVideoDoc()
    store.saveProject(doc)
    val loaded = store.loadProject(doc.projectId)
    assertNotNull(loaded)
    loaded!!
    assertEquals(ProjectMediaType.VIDEO, loaded.mediaType)
    assertEquals(doc.layers, loaded.layers)
    val video = loaded.video
    assertNotNull(video)
    video!!
    assertEquals("content://media/picker/0/video/1", video.uri)
    assertEquals(24_500L, video.durationMs)
    assertEquals(29.97f, video.fps, 0.0f)
    assertEquals(1080, video.width)
    assertEquals(1920, video.height)
    assertEquals(90, video.rotation)
    assertEquals(1_250L, video.selectedFrameMs)
    assertEquals("clip.mp4", video.displayName)
    assertEquals(doc.video!!.keyframes, video.keyframes)
    assertEquals(doc.video.maskKeyframes, video.maskKeyframes)
    assertEquals(doc.video.audioTrack, video.audioTrack)
    assertEquals(EasingType.LINEAR, video.keyframes[0].keyframes[0].easing)
    assertEquals(EasingType.EASE_IN, video.keyframes[1].keyframes[0].easing)
    assertEquals("source.mp4", loaded.videoSourceFile)
    assertEquals("ref_frame.jpg", loaded.refFrameFile)
  }

  @Test
  fun atomicWriteRecovery_promotesValidTempFileOverCorruptProjectJson() {
    val doc = samplePhotoDoc("proj-recover")
    store.saveProject(doc)
    val dir = store.projectDir("proj-recover")
    assertTrue(File(dir, ProjectStore.PROJECT_FILE).isFile)
    assertFalse(File(dir, ProjectStore.TMP_FILE).exists())

    // Simulate a crash right before the atomic rename: valid tmp + corrupt main.
    File(dir, ProjectStore.TMP_FILE).writeText(ProjectJson.encode(doc.copy(displayName = "recovered.jpg")))
    File(dir, ProjectStore.PROJECT_FILE).writeText("{not valid json")

    val recovered = store.loadProject("proj-recover")
    assertNotNull(recovered)
    assertEquals("recovered.jpg", recovered!!.displayName)
    assertEquals(doc.layers, recovered.layers)
    assertFalse(File(dir, ProjectStore.TMP_FILE).exists())
    // The promoted main file is valid from now on.
    assertEquals("recovered.jpg", store.loadProject("proj-recover")?.displayName)
    assertEquals(1, store.listProjects().size)
  }

  @Test
  fun corruptProjectWithoutTemp_isIgnoredByListAndLoad() {
    val dir = store.projectDir("proj-broken").apply { mkdirs() }
    File(dir, ProjectStore.PROJECT_FILE).writeText("{\"projectId\": ")
    assertNull(store.loadProject("proj-broken"))
    assertTrue(store.listProjects().isEmpty())
  }

  @Test
  fun saveProject_keepsCreatedAtAndStampsUpdatedAt() {
    now = 1_000L
    val created = store.saveProject(samplePhotoDoc("proj-ts"))
    assertEquals(1_000L, created.createdAtMs)
    assertEquals(1_000L, created.updatedAtMs)
    now = 4_000L
    val updated = store.saveProject(created.copy(displayName = "renamed.jpg"))
    assertEquals(1_000L, updated.createdAtMs)
    assertEquals(4_000L, updated.updatedAtMs)
    val loaded = store.loadProject("proj-ts")!!
    assertEquals("renamed.jpg", loaded.displayName)
    assertEquals(1_000L, loaded.createdAtMs)
    assertEquals(4_000L, loaded.updatedAtMs)
  }

  @Test
  fun listProjects_returnsSummariesNewestFirstWithBadgeMetadata() {
    now = 100L
    val photo = samplePhotoDoc("proj-a")
    store.saveProject(photo.copy(updatedAtMs = 100L))
    store.saveThumbnailBytes("proj-a", byteArrayOf(1, 2, 3))
    now = 300L
    store.saveProject(sampleVideoDoc("proj-b"))
    now = 200L
    store.saveProject(photo.copy(projectId = "proj-c", displayName = "third.jpg"))

    val list = store.listProjects()
    assertEquals(listOf("proj-b", "proj-c", "proj-a"), list.map { it.projectId })
    val videoSummary = list.first { it.projectId == "proj-b" }
    assertEquals(ProjectMediaType.VIDEO, videoSummary.mediaType)
    assertEquals(24_500L, videoSummary.videoDurationMs)
    assertEquals(1, videoSummary.editCount)
    assertTrue(videoSummary.hasAudioTrack)
    assertFalse(videoSummary.hasThumbnail)
    val photoSummary = list.first { it.projectId == "proj-a" }
    assertEquals(ProjectMediaType.PHOTO, photoSummary.mediaType)
    assertEquals(8, photoSummary.editCount)
    assertTrue(photoSummary.hasThumbnail)
    assertEquals(0L, photoSummary.videoDurationMs)
    assertTrue(store.thumbnailFile("proj-a") != null)
    assertNull(store.thumbnailFile("proj-c"))
  }

  @Test
  fun saveVideoSource_enforcesSizeCapAndFreeSpaceGuardWithoutPartialFiles() {
    val tooBig = store.saveVideoSource("proj-cap", ByteArrayInputStream(ByteArray(200)), maxBytes = 100L)
    assertNull(tooBig)
    val capDir = store.projectDir("proj-cap")
    assertFalse(File(capDir, ProjectStore.VIDEO_SOURCE_FILE).exists())
    assertFalse(File(capDir, ProjectStore.VIDEO_SOURCE_FILE + ".tmp").exists())

    val lowSpace = store.saveVideoSource(
      "proj-space",
      ByteArrayInputStream(ByteArray(50)),
      maxBytes = 1_000L,
      minFreeBytes = Long.MAX_VALUE,
    )
    assertNull(lowSpace)
    assertFalse(File(store.projectDir("proj-space"), ProjectStore.VIDEO_SOURCE_FILE).exists())

    val payload = ByteArray(4_096) { (it % 251).toByte() }
    val name = store.saveVideoSource(
      "proj-ok",
      ByteArrayInputStream(payload),
      maxBytes = 1_000_000L,
      minFreeBytes = 0L,
    )
    assertEquals("source.mp4", name)
    val stored = File(store.projectDir("proj-ok"), "source.mp4")
    assertTrue(stored.isFile)
    assertTrue(payload.contentEquals(stored.readBytes()))

    val empty = store.saveVideoSource("proj-empty", ByteArrayInputStream(ByteArray(0)), minFreeBytes = 0L)
    assertNull(empty)

    assertEquals("ref_frame.jpg", store.saveRefFrame("proj-ok", byteArrayOf(9, 8, 7)))
    assertNull(store.saveRefFrame("proj-ok", null))
    assertNull(store.saveRefFrame("proj-ok", ByteArray(0)))
  }

  @Test
  fun savePhotoSourceAndAudioCopy_storeInsideProjectFolder() {
    val photoBytes = "fake-photo-bytes".toByteArray()
    val stored = store.savePhotoSource("proj-src", ByteArrayInputStream(photoBytes), "PNG")
    assertEquals("source.png", stored)
    val photoFile = store.fileIn("proj-src", "source.png")!!
    assertTrue(photoFile.isFile)
    assertTrue(photoBytes.contentEquals(photoFile.readBytes()))
    // Replacing with a new extension removes the previous copied photo.
    assertEquals("source.jpg", store.savePhotoSource("proj-src", ByteArrayInputStream(photoBytes), "jpg"))
    assertFalse(photoFile.exists())

    val external = File(root, "external-audio.m4a").apply { writeBytes(ByteArray(32) { 7 }) }
    val audioPath = store.saveAudioCopy("proj-src", external.absolutePath)
    assertNotNull(audioPath)
    assertTrue(audioPath!!.startsWith(store.projectDir("proj-src").absolutePath))
    assertTrue(File(audioPath).isFile)
    assertTrue(ByteArray(32) { 7 }.contentEquals(File(audioPath).readBytes()))
    // Same-path copy is a no-op; missing source returns null.
    assertEquals(audioPath, store.saveAudioCopy("proj-src", audioPath))
    assertNull(store.saveAudioCopy("proj-src", File(root, "missing.m4a").absolutePath))
  }

  @Test
  fun duplicateProject_copiesFolderAndRewritesAudioPathAndId() {
    val doc = sampleVideoDoc("proj-orig")
    store.saveProject(doc)
    store.saveThumbnailBytes("proj-orig", byteArrayOf(5, 5, 5))
    File(store.projectDir("proj-orig"), "source.mp4").writeBytes(ByteArray(16) { 3 })
    now = 7_000L

    val copy = store.duplicateProject("proj-orig")
    assertNotNull(copy)
    copy!!
    assertNotEquals("proj-orig", copy.projectId)
    assertEquals("clip.mp4 copy", copy.displayName)
    assertEquals(7_000L, copy.createdAtMs)
    val copyDir = store.projectDir(copy.projectId)
    assertTrue(File(copyDir, "thumb.jpg").isFile)
    assertTrue(File(copyDir, "source.mp4").isFile)
    val originalVideo = doc.video!!
    val originalAudio = originalVideo.audioTrack!!
    val copiedAudio = copy.video!!.audioTrack!!
    assertTrue(copiedAudio.cachedFilePath.startsWith(copyDir.absolutePath))
    assertTrue(File(copiedAudio.cachedFilePath).isFile)
    assertTrue(copiedAudio.cachedFilePath != originalAudio.cachedFilePath)
    assertEquals(0.75f, copiedAudio.musicVolume, 0.0f)

    // The duplicate loads independently with identical edit data.
    val loadedCopy = store.loadProject(copy.projectId)!!
    val loadedVideo = loadedCopy.video!!
    assertEquals(doc.layers, loadedCopy.layers)
    assertEquals(originalVideo.keyframes, loadedVideo.keyframes)
    assertEquals(originalVideo.maskKeyframes, loadedVideo.maskKeyframes)
    assertEquals(originalAudio.displayName, loadedVideo.audioTrack!!.displayName)
    // The original folder is untouched.
    assertTrue(File(store.projectDir("proj-orig"), "thumb.jpg").isFile)
    assertEquals(2, store.listProjects().size)
    assertNull(store.duplicateProject("does-not-exist"))
  }

  @Test
  fun deleteProjects_recursivelyRemovesFoldersAndRejectsUnsafeIds() {
    store.saveProject(samplePhotoDoc("proj-del-1"))
    store.saveProject(samplePhotoDoc("proj-del-2"))
    File(store.projectDir("proj-del-1"), "source.jpg").writeBytes(ByteArray(64))
    File(store.projectDir("proj-del-2"), "thumb.jpg").writeBytes(ByteArray(64))
    val outside = File(root, "keep-me.txt").apply { writeText("safe") }

    assertEquals(0, store.deleteProjects(listOf("../..", "bad/id", "..\\x", "missing")))
    assertTrue(outside.isFile)

    assertEquals(1, store.deleteProjects(listOf("proj-del-1")))
    assertFalse(store.projectDir("proj-del-1").exists())
    assertEquals(listOf("proj-del-2"), store.listProjects().map { it.projectId })

    assertEquals(1, store.deleteProjects(listOf("proj-del-2", "proj-del-2")))
    assertTrue(store.listProjects().isEmpty())
    assertTrue(root.exists())
    assertNull(store.fileIn("proj-del-1", "../escape"))
    assertNull(store.fileIn("proj-del-1", "sub/file"))
  }

  @Test
  fun saveThumbnailBytes_writesAtomicallyAndRejectsEmptyPayloads() {
    assertFalse(store.saveThumbnailBytes("proj-thumb", null))
    assertFalse(store.saveThumbnailBytes("proj-thumb", ByteArray(0)))
    assertTrue(store.saveThumbnailBytes("proj-thumb", byteArrayOf(1, 2, 3, 4)))
    val thumb = store.thumbnailFile("proj-thumb")!!
    assertEquals(4L, thumb.length())
    assertFalse(File(store.projectDir("proj-thumb"), ProjectStore.THUMB_FILE + ".tmp").exists())
  }
}
