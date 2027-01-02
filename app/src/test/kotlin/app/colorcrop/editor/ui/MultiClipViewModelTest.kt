package app.colorcrop.editor.ui

import android.graphics.Bitmap
import app.colorcrop.editor.engine.gpu.PreviewEngine
import app.colorcrop.editor.engine.gpu.PreviewFrame
import app.colorcrop.editor.engine.gpu.PreviewRequest
import app.colorcrop.editor.engine.io.ImageSource
import app.colorcrop.editor.engine.io.SamplePhoto
import app.colorcrop.editor.engine.model.TestFixtures
import app.colorcrop.editor.engine.model.num
import app.colorcrop.editor.engine.project.ProjectMediaType
import app.colorcrop.editor.engine.project.ProjectStore
import app.colorcrop.editor.engine.video.VideoFrameScrubber
import app.colorcrop.editor.engine.video.VideoMediaInfo
import app.colorcrop.editor.engine.video.VideoMediaLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class MultiClipViewModelTest {

  private class FakeLoader : PhotoLoader {
    override suspend fun load(source: ImageSource, sample: SamplePhoto?): LoadedPhotoData = LoadedPhotoData(
      photo = LoadedPhoto(
        source = source,
        displayName = "photo.jpg",
        sourceWidth = 4000,
        sourceHeight = 3000,
        previewWidth = 1280,
        previewHeight = 960,
        sampleId = sample?.id,
      ),
      bitmap = null,
    )
  }

  private class NullPreviewEngine : PreviewEngine {
    override fun render(request: PreviewRequest, source: Bitmap?): PreviewFrame =
      PreviewFrame(bitmap = null, width = 640, height = 480, scrubbing = request.scrubbing)

    override fun close() = Unit
  }

  private class FakeVideoLoader(
    private val durations: Map<String, Long> = emptyMap(),
  ) : VideoMediaLoader {
    var loadFailures = 0
    var frameCalls = 0

    override suspend fun load(uri: String): VideoMediaInfo {
      if (loadFailures > 0) {
        loadFailures--
        throw IllegalStateException("unreadable")
      }
      val name = uri.substringAfterLast('/').ifBlank { "clip" }
      val portrait = uri.endsWith("/1")
      return VideoMediaInfo(
        uri = uri,
        displayName = "$name.mp4",
        durationMs = durations[uri] ?: 5_000L,
        width = if (portrait) 1080 else 1920,
        height = if (portrait) 1920 else 1080,
        frameRate = 30f,
        rotationDegrees = 0,
      )
    }

    override suspend fun frameBitmap(uri: String, timeMs: Long, maxLongEdge: Int): Bitmap? {
      frameCalls++
      return null
    }
  }

  private class FakeScrubber : VideoFrameScrubber {
    override suspend fun getFrame(timeMs: Long, exact: Boolean): Bitmap? = null
    override fun evictAll() = Unit
    override fun close() = Unit
  }

  private class Env(
    val vm: EditorViewModel,
    val store: ProjectStore,
    val root: File,
    val loader: FakeVideoLoader,
  )

  private fun runClipTest(
    durations: Map<String, Long> = emptyMap(),
    withStore: Boolean = true,
    block: suspend TestScope.(Env) -> Unit,
  ) = runTest {
    Dispatchers.setMain(StandardTestDispatcher(testScheduler))
    val root = Files.createTempDirectory("colorcrop-multiclip-vm").toFile()
    val store = ProjectStore(rootDir = root)
    val loader = FakeVideoLoader(durations)
    val vm = EditorViewModel(
      photoLoader = FakeLoader(),
      catalog = TestFixtures.catalog(),
      previewEngine = NullPreviewEngine(),
      ioDispatcher = StandardTestDispatcher(testScheduler),
      renderDispatcher = StandardTestDispatcher(testScheduler),
      videoMediaLoader = loader,
      videoScrubberFactory = { FakeScrubber() },
      projectStore = if (withStore) store else null,
      projectSourceProvider = null,
    )
    try {
      block(Env(vm, store, root, loader))
    } finally {
      vm.onCleared()
      advanceUntilIdle()
      Dispatchers.resetMain()
      root.deleteRecursively()
    }
  }

  private fun info(uri: String, durationMs: Long = 5_000L, portrait: Boolean = true) = VideoMediaInfo(
    uri = uri,
    displayName = uri.substringAfterLast('/') + ".mp4",
    durationMs = durationMs,
    width = if (portrait) 1080 else 1920,
    height = if (portrait) 1920 else 1080,
    frameRate = 30f,
    rotationDegrees = 0,
  )

  private fun commitTool(vm: EditorViewModel, toolId: String, key: String? = null, value: Double = 0.0) {
    assertTrue(vm.openTool(toolId))
    if (key != null) vm.updateDraftParam(key, value)
    assertTrue(vm.applyActiveTool())
  }

  @Test
  fun openMultiClipUris_twoVideos_opensTimelineWithClips() = runClipTest { env ->
    val vm = env.vm
    vm.openMultiClipUris(listOf("content://v/1", "content://v/2"))
    advanceUntilIdle()

    val state = vm.uiState.value
    assertTrue(state.timelineVisible)
    assertNull(state.photo)
    assertEquals(2, state.clips.size)
    assertEquals(listOf("clip_1", "clip_2"), state.clips.map { it.clipId })
    assertEquals(listOf("1.mp4", "2.mp4"), state.clips.map { it.displayName })
    assertEquals("clip_1", state.activeClipId)
    // 5000 ms + 5000 ms source durations (timeline total 10 000 ms).
    assertEquals(10_000L, state.videoSession!!.durationMs)
    assertEquals(10_000L, state.timelineDurationMs)
    assertTrue(state.clips[0].layers.isEmpty())
    assertNotNull(state.currentProjectId)
    val saved = env.store.loadProject(state.currentProjectId!!)
    assertNotNull(saved)
    assertEquals(ProjectMediaType.VIDEO, saved!!.mediaType)
    assertEquals(2, saved.video!!.clips.size)
  }

  @Test
  fun openMultiClipUris_singleUri_keepsSingleVideoFlow() = runClipTest { env ->
    val vm = env.vm
    vm.openMultiClipUris(listOf("content://v/1"))
    advanceUntilIdle()
    val state = vm.uiState.value
    assertFalse(state.timelineVisible)
    assertNotNull(state.pendingVideoPicker)
    assertTrue(state.clips.isEmpty())
  }

  @Test
  fun addVideoClipStrings_promotesSingleVideo_andPreservesClipOneEdits() = runClipTest { env ->
    val vm = env.vm
    vm.openVideoString("content://v/1")
    advanceUntilIdle()
    vm.confirmVideoFrame(info("content://v/1"), 1_000L, null, ImageSource.Asset("frame.jpg"))
    advanceUntilIdle()
    assertTrue(vm.uiState.value.videoSession != null)
    assertTrue(vm.uiState.value.videoSession!!.clips.isEmpty())
    commitTool(vm, "tuneImage", "brightness", 22.0)
    assertEquals(1, vm.uiState.value.layers.size)

    vm.addVideoClipStrings(listOf("content://v/2"))
    advanceUntilIdle()

    val state = vm.uiState.value
    assertTrue(state.timelineVisible)
    assertNull(state.photo)
    assertEquals(2, state.clips.size)
    val clip1 = state.clips[0]
    val clip2 = state.clips[1]
    assertEquals("clip_1", clip1.clipId)
    assertEquals("content://v/1", clip1.uri)
    assertEquals(1, clip1.layers.size)
    assertEquals("tuneImage", clip1.layers[0].tool)
    assertEquals(22.0, clip1.layers[0].params.num("brightness"), 0.0)
    assertEquals(1_000L, clip1.selectedFrameMs)
    assertEquals("clip_2", clip2.clipId)
    assertEquals("content://v/2", clip2.uri)
    assertTrue(clip2.layers.isEmpty())
    // Newly added clip becomes the selected timeline clip.
    assertEquals("clip_2", state.activeClipId)
    assertEquals(10_000L, state.timelineDurationMs)
  }

  @Test
  fun gradeClip_switchesClipsWithIndependentStacks() = runClipTest { env ->
    val vm = env.vm
    vm.openMultiClipUris(listOf("content://v/1", "content://v/2"))
    advanceUntilIdle()

    vm.gradeClip("clip_1")
    advanceUntilIdle()
    var state = vm.uiState.value
    assertFalse(state.timelineVisible)
    assertNotNull(state.photo)
    assertEquals("clip_1", state.activeClipId)
    assertTrue(state.layers.isEmpty())
    commitTool(vm, "tuneImage", "brightness", 30.0)
    assertEquals(1, vm.uiState.value.layers.size)

    vm.openMultiClipTimeline()
    advanceUntilIdle()
    state = vm.uiState.value
    assertTrue(state.timelineVisible)
    assertEquals(1, state.clips[0].layers.size)
    assertEquals("tuneImage", state.clips[0].layers[0].tool)
    assertTrue(state.clips[1].layers.isEmpty())

    vm.gradeClip("clip_2")
    advanceUntilIdle()
    state = vm.uiState.value
    assertFalse(state.timelineVisible)
    assertEquals("clip_2", state.activeClipId)
    assertTrue(state.layers.isEmpty())
    commitTool(vm, "details", "structure", 15.0)
    assertEquals(1, vm.uiState.value.layers.size)

    vm.openMultiClipTimeline()
    advanceUntilIdle()
    state = vm.uiState.value
    assertEquals("details", state.clips[1].layers[0].tool)
    assertEquals("tuneImage", state.clips[0].layers[0].tool)

    // Grading clip 1 again restores only its own stack.
    vm.gradeClip("clip_1")
    advanceUntilIdle()
    state = vm.uiState.value
    assertEquals(1, state.layers.size)
    assertEquals("tuneImage", state.layers[0].tool)
    assertEquals(30.0, state.layers[0].params.num("brightness"), 0.0)
  }

  @Test
  fun gradeClip_keepsKeyframesIndependentPerClip() = runClipTest { env ->
    val vm = env.vm
    vm.openMultiClipUris(listOf("content://v/1", "content://v/2"))
    advanceUntilIdle()

    vm.gradeClip("clip_1")
    advanceUntilIdle()
    assertTrue(vm.openTool("selective"))
    vm.addSelectivePoint(0.3f, 0.4f)
    vm.updateDraftParam("brightness", 20.0)
    vm.setVideoPlayhead(500L)
    advanceUntilIdle()
    assertTrue(vm.toggleVideoKeyframeAtPlayhead())
    assertTrue(vm.applyActiveTool())
    val clip1Keyframes = vm.uiState.value.videoSession!!.keyframes
    assertTrue(clip1Keyframes.isNotEmpty())

    vm.openMultiClipTimeline()
    advanceUntilIdle()
    var state = vm.uiState.value
    assertTrue(state.clips[0].keyframes.isNotEmpty())
    assertTrue(state.clips[1].keyframes.isEmpty())

    vm.gradeClip("clip_2")
    advanceUntilIdle()
    assertTrue(vm.uiState.value.videoSession!!.keyframes.isEmpty())
    assertTrue(vm.openTool("selective"))
    vm.addSelectivePoint(0.6f, 0.7f)
    vm.updateDraftParam("brightness", 40.0)
    vm.setVideoPlayhead(700L)
    advanceUntilIdle()
    assertTrue(vm.toggleVideoKeyframeAtPlayhead())
    assertTrue(vm.applyActiveTool())

    vm.openMultiClipTimeline()
    advanceUntilIdle()
    state = vm.uiState.value
    assertTrue(state.clips[1].keyframes.isNotEmpty())
    assertEquals(clip1Keyframes, state.clips[0].keyframes)
  }

  @Test
  fun trimMoveDelete_updateTimelineClampsAndOrder() = runClipTest { env ->
    val vm = env.vm
    vm.openMultiClipUris(listOf("content://v/1", "content://v/2", "content://v/3"))
    advanceUntilIdle()
    assertEquals(15_000L, vm.uiState.value.timelineDurationMs)

    // Trim clip 1 from 1000 ms to 4000 ms.
    vm.trimClip("clip_1", 1_000L, 4_000L)
    var state = vm.uiState.value
    assertEquals(1_000L, state.clips[0].trimStartMs)
    assertEquals(4_000L, state.clips[0].trimEndMs)
    assertEquals(3_000L, state.clips[0].effectiveDurationMs)
    assertEquals(13_000L, state.timelineDurationMs)

    // Out-of-bounds trim stays clamped to at least 100 ms.
    vm.trimClip("clip_1", 9_999L, 9_999L)
    state = vm.uiState.value
    assertEquals(4_900L, state.clips[0].trimStartMs)
    assertEquals(5_000L, state.clips[0].trimEndMs)
    assertEquals(100L, state.clips[0].effectiveDurationMs)

    // Reorder: move clip 1 later by one position.
    vm.moveClip("clip_1", 1)
    state = vm.uiState.value
    assertEquals(listOf("clip_2", "clip_1", "clip_3"), state.clips.map { it.clipId })
    // Move at the edge is a no-op.
    vm.moveClip("clip_2", -1)
    assertEquals(listOf("clip_2", "clip_1", "clip_3"), vm.uiState.value.clips.map { it.clipId })

    // Delete removes a clip but keeps at least one.
    vm.deleteClip("clip_1")
    state = vm.uiState.value
    assertEquals(listOf("clip_2", "clip_3"), state.clips.map { it.clipId })
    assertEquals(10_000L, state.timelineDurationMs)
    vm.deleteClip("clip_2")
    vm.deleteClip("clip_3")
    assertEquals(listOf("clip_3"), vm.uiState.value.clips.map { it.clipId })
  }

  @Test
  fun multiClipProject_persistsAndReopensOnTimeline() = runClipTest { env ->
    val vm = env.vm
    vm.openMultiClipUris(listOf("content://v/1", "content://v/2"))
    advanceUntilIdle()
    val projectId = vm.uiState.value.currentProjectId
    assertNotNull(projectId)

    vm.gradeClip("clip_1")
    advanceUntilIdle()
    commitTool(vm, "tuneImage", "brightness", 18.0)
    vm.openMultiClipTimeline()
    advanceUntilIdle()
    vm.trimClip("clip_1", 500L, 3_500L)
    advanceUntilIdle()
    val saved = env.store.loadProject(projectId!!)
    assertNotNull(saved)
    val savedVideo = saved!!.video!!
    assertEquals(2, savedVideo.clips.size)
    assertEquals(1, savedVideo.clips[0].layers.size)
    assertEquals(500L, savedVideo.clips[0].trimStartMs)
    assertEquals(3_500L, savedVideo.clips[0].trimEndMs)
    assertEquals("clip_1", savedVideo.activeClipId)

    // Back from the timeline flush-saves and returns to the Home Gallery.
    assertTrue(vm.handleBack())
    advanceUntilIdle()
    assertNull(vm.uiState.value.videoSession)
    assertFalse(vm.uiState.value.timelineVisible)
    assertTrue(vm.recentProjects.value.any { it.projectId == projectId })

    // Reopening restores the timeline with both clips and clip 1's edits.
    vm.openProject(projectId)
    advanceUntilIdle()
    val reopened = vm.uiState.value
    assertTrue(reopened.timelineVisible)
    assertNull(reopened.photo)
    assertEquals(2, reopened.clips.size)
    assertEquals(projectId, reopened.currentProjectId)
    assertEquals(1, reopened.clips[0].layers.size)
    assertEquals(18.0, reopened.clips[0].layers[0].params.num("brightness"), 0.0)
    assertEquals(500L, reopened.clips[0].trimStartMs)
    assertEquals(3_500L, reopened.clips[0].trimEndMs)
    assertEquals("clip_1", reopened.activeClipId)
  }

  @Test
  fun backFromEditorInMultiClipMode_returnsToTimeline() = runClipTest { env ->
    val vm = env.vm
    vm.openMultiClipUris(listOf("content://v/1", "content://v/2"))
    advanceUntilIdle()
    vm.gradeClip("clip_1")
    advanceUntilIdle()
    commitTool(vm, "tuneImage", "brightness", 12.0)
    assertTrue(vm.handleBack())
    advanceUntilIdle()
    assertTrue(vm.uiState.value.timelineVisible)
    assertNull(vm.uiState.value.photo)
    assertEquals(1, vm.uiState.value.clips[0].layers.size)
  }

  @Test
  fun singleVideo_openMultiClipTimeline_promotesToSingleClipTimeline() = runClipTest { env ->
    val vm = env.vm
    vm.openVideoString("content://v/1")
    advanceUntilIdle()
    vm.confirmVideoFrame(info("content://v/1"), 700L, null, ImageSource.Asset("frame.jpg"))
    commitTool(vm, "tuneImage", "brightness", 9.0)
    vm.openMultiClipTimeline()
    advanceUntilIdle()
    val state = vm.uiState.value
    assertTrue(state.timelineVisible)
    assertEquals(1, state.clips.size)
    assertEquals(1, state.clips[0].layers.size)
    assertEquals(700L, state.clips[0].selectedFrameMs)
    assertEquals(5_000L, state.timelineDurationMs)
  }
}
