package app.colorcrop.editor.ui

import android.graphics.Bitmap
import app.colorcrop.editor.engine.gpu.PreviewEngine
import app.colorcrop.editor.engine.gpu.PreviewFrame
import app.colorcrop.editor.engine.gpu.PreviewRequest
import app.colorcrop.editor.engine.io.ImageSource
import app.colorcrop.editor.engine.io.SamplePhoto
import app.colorcrop.editor.engine.io.SamplePhotos
import app.colorcrop.editor.engine.model.BrushStroke
import app.colorcrop.editor.engine.model.Point2D
import app.colorcrop.editor.engine.model.TestFixtures
import app.colorcrop.editor.engine.model.num
import app.colorcrop.editor.engine.project.ProjectMediaType
import app.colorcrop.editor.engine.project.ProjectPhotoSource
import app.colorcrop.editor.engine.project.ProjectSourceProvider
import app.colorcrop.editor.engine.project.ProjectStore
import app.colorcrop.editor.engine.video.VideoAudioTrack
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
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class ProjectPersistenceViewModelTest {

  private class FakeLoader : PhotoLoader {
    val loads = mutableListOf<Pair<ImageSource, SamplePhoto?>>()

    override suspend fun load(source: ImageSource, sample: SamplePhoto?): LoadedPhotoData {
      loads += source to sample
      val name = when (source) {
        is ImageSource.Asset -> sample?.displayName ?: source.assetPath.substringAfterLast('/')
        is ImageSource.ContentUri -> "picked.jpg"
      }
      return LoadedPhotoData(
        photo = LoadedPhoto(
          source = source,
          displayName = name,
          sourceWidth = 4000,
          sourceHeight = 3000,
          previewWidth = 1280,
          previewHeight = 960,
          sampleId = sample?.id,
        ),
        bitmap = null,
      )
    }
  }

  private class NullPreviewEngine : PreviewEngine {
    override fun render(request: PreviewRequest, source: Bitmap?): PreviewFrame =
      PreviewFrame(bitmap = null, width = 640, height = 480, scrubbing = request.scrubbing)

    override fun close() = Unit
  }

  private class FakeVideoLoader : VideoMediaLoader {
    var loadFailures = 0
    override suspend fun load(uri: String): VideoMediaInfo {
      if (loadFailures > 0) {
        loadFailures--
        throw IllegalStateException("source unreadable")
      }
      return VideoMediaInfo(
        uri = uri,
        displayName = "holiday.mp4",
        durationMs = 5000L,
        width = 1080,
        height = 1920,
        frameRate = 30f,
        rotationDegrees = 0,
      )
    }
  }

  private class FakeScrubber : VideoFrameScrubber {
    override suspend fun getFrame(timeMs: Long, exact: Boolean): Bitmap? = null
    override fun evictAll() = Unit
    override fun close() = Unit
  }

  private class FakeSourceProvider(
    private val persistGranted: Boolean = false,
    private val streams: Map<String, ByteArray> = emptyMap(),
  ) : ProjectSourceProvider {
    val openedUris = mutableListOf<String>()
    var persistAttempts = 0

    override fun tryPersistUriPermission(uri: String): Boolean {
      persistAttempts++
      return persistGranted
    }

    override fun openUri(uri: String): InputStream? {
      openedUris += uri
      val bytes = streams[uri] ?: return null
      return ByteArrayInputStream(bytes)
    }
  }

  private class Env(
    val vm: EditorViewModel,
    val store: ProjectStore,
    val root: File,
    val loader: FakeLoader,
    val videoLoader: FakeVideoLoader,
  )

  private fun runProjectTest(
    provider: ProjectSourceProvider? = null,
    block: suspend TestScope.(Env) -> Unit,
  ) = runTest {
    Dispatchers.setMain(StandardTestDispatcher(testScheduler))
    val root = Files.createTempDirectory("colorcrop-persist-test").toFile()
    val store = ProjectStore(rootDir = root)
    val loader = FakeLoader()
    val videoLoader = FakeVideoLoader()
    val vm = EditorViewModel(
      photoLoader = loader,
      catalog = TestFixtures.catalog(),
      previewEngine = NullPreviewEngine(),
      ioDispatcher = StandardTestDispatcher(testScheduler),
      renderDispatcher = StandardTestDispatcher(testScheduler),
      videoMediaLoader = videoLoader,
      videoScrubberFactory = { FakeScrubber() },
      projectStore = store,
      projectSourceProvider = provider,
    )
    try {
      block(Env(vm, store, root, loader, videoLoader))
    } finally {
      vm.onCleared()
      advanceUntilIdle()
      Dispatchers.resetMain()
      root.deleteRecursively()
    }
  }

  private fun commitTool(vm: EditorViewModel, toolId: String) {
    assertTrue(vm.openTool(toolId))
    assertTrue(vm.applyActiveTool())
  }

  @Test
  fun photoProject_autoSaves_reopensRestoresStack_andPastLayerCanBeEditedAndDeleted() =
    runProjectTest { env ->
      val vm = env.vm
      vm.loadSample(SamplePhotos.PORTRAIT)
      advanceUntilIdle()
      // A clean photo without edits is not persisted.
      assertTrue(vm.recentProjects.value.isEmpty())
      assertNull(vm.uiState.value.currentProjectId)

      assertTrue(vm.openTool("tuneImage"))
      vm.updateDraftParam("brightness", 22.0)
      assertTrue(vm.applyActiveTool())
      commitTool(vm, "details")
      // Debounced background auto-save runs on virtual time.
      advanceUntilIdle()

      val state = vm.uiState.value
      val projectId = state.currentProjectId
      assertNotNull(projectId)
      assertEquals(1, vm.recentProjects.value.size)
      val saved = env.store.loadProject(projectId!!)!!
      assertEquals(ProjectMediaType.PHOTO, saved.mediaType)
      assertEquals("portrait.jpg", saved.displayName)
      assertEquals(2, saved.layers.size)
      assertEquals(
        ProjectPhotoSource(ProjectPhotoSource.ASSET, "samples/portrait.jpg"),
        saved.photoSource,
      )
      val layerIds = saved.layers.map { it.id }
      assertEquals(22.0, saved.layers[0].params.num("brightness"), 0.0)

      // Returning to the Home Gallery flush-saves and clears the editor.
      assertTrue(vm.handleBack())
      advanceUntilIdle()
      assertNull(vm.uiState.value.photo)
      assertNull(vm.uiState.value.currentProjectId)
      assertEquals(1, vm.recentProjects.value.size)

      // Reopen restores the entire edit stack with identical layer ids.
      vm.openProject(projectId)
      advanceUntilIdle()
      val reopened = vm.uiState.value
      assertNotNull(reopened.photo)
      assertNull(reopened.photoError)
      assertEquals(projectId, reopened.currentProjectId)
      assertEquals("portrait.jpg", reopened.photo!!.displayName)
      assertEquals(layerIds, reopened.layers.map { it.id })

      // Edit a past layer from the reopened stack.
      assertTrue(vm.reopenLayer(0))
      assertEquals("tuneImage", vm.uiState.value.activeTool?.tool)
      assertEquals(22.0, vm.uiState.value.activeTool!!.params.num("brightness"), 0.0)
      vm.updateDraftParam("brightness", 45.0)
      assertTrue(vm.applyActiveTool())
      advanceUntilIdle()
      vm.deleteLayer(1)
      advanceUntilIdle()

      val updated = env.store.loadProject(projectId)!!
      assertEquals(1, updated.layers.size)
      assertEquals(layerIds[0], updated.layers.single().id)
      assertEquals(45.0, updated.layers.single().params.num("brightness"), 0.0)
      assertEquals(1, vm.recentProjects.value.single().editCount)
      assertEquals(projectId, vm.recentProjects.value.single().projectId)
    }

  @Test
  fun videoProject_roundTripRestoresKeyframesMaskKeyframesAndAudioTrack() = runProjectTest { env ->
    val vm = env.vm
    val info = VideoMediaInfo(
      uri = "content://v/project",
      displayName = "holiday.mp4",
      durationMs = 5000L,
      width = 1080,
      height = 1920,
      frameRate = 30f,
      rotationDegrees = 0,
    )
    vm.confirmVideoFrame(info, 1200L, null, ImageSource.Asset("samples/landscape.jpg"))
    advanceUntilIdle()

    // Attach a music track living in the cache folder (must be copied on save).
    val cacheAudio = File(env.root, "cache-audio.m4a").apply { writeBytes(ByteArray(64) { 5 }) }
    vm.setVideoAudioTrack(
      VideoAudioTrack(
        cachedFilePath = cacheAudio.absolutePath,
        displayName = "song.m4a",
        sourceDurationMs = 4000L,
        trimStartMs = 0L,
        trimEndMs = 4000L,
        musicVolume = 0.7f,
        originalVideoVolume = 0.15f,
        fadeOutMs = 1000,
        mimeType = "audio/mp4a-latm",
      ),
    )

    // Vignette layer with auto-created keyframes at 1200 ms and 2000 ms.
    assertTrue(vm.openTool("vignette"))
    vm.moveFocusRingTo(0.2f, 0.3f)
    vm.updateDraftParam("outerBrightness", -20.0)
    vm.setVideoPlayhead(2000L, exact = true)
    advanceUntilIdle()
    vm.moveFocusRingTo(0.8f, 0.7f)
    vm.updateDraftParam("outerBrightness", -80.0)
    assertTrue(vm.applyActiveTool())
    advanceUntilIdle()
    val layerId = vm.uiState.value.layers.single().id
    assertTrue(vm.uiState.value.videoSession!!.keyframes.isNotEmpty())

    // Layer mask stroke at 1000 ms records a mask keyframe.
    assertTrue(vm.openLayerMask(0))
    vm.setVideoPlayhead(1000L, exact = true)
    advanceUntilIdle()
    vm.addMaskStroke(
      BrushStroke(
        points = listOf(Point2D(0.2, 0.2), Point2D(0.6, 0.6)),
        size = 0.1,
        flow = 1.0,
        hardness = 0.25,
        eraser = false,
      ),
    )
    assertTrue(vm.applyLayerMask())
    advanceUntilIdle()
    assertTrue(vm.uiState.value.videoSession!!.maskKeyframes[layerId]?.isNotEmpty() == true)

    val projectId = vm.uiState.value.currentProjectId
    assertNotNull(projectId)
    val saved = env.store.loadProject(projectId!!)!!
    assertEquals(ProjectMediaType.VIDEO, saved.mediaType)
    assertEquals("holiday.mp4", saved.displayName)
    assertTrue(saved.videoSourceAvailable)
    assertEquals("content://v/project", saved.videoSourceUri)
    val savedVideo = saved.video!!
    assertTrue(savedVideo.keyframes.isNotEmpty())
    assertTrue(savedVideo.keyframes.all { it.layerId == layerId })
    assertTrue(savedVideo.maskKeyframes[layerId]?.isNotEmpty() == true)
    assertNotNull(saved.layers.single().mask)
    val savedAudio = savedVideo.audioTrack!!
    assertEquals("song.m4a", savedAudio.displayName)
    assertEquals(0.7f, savedAudio.musicVolume, 0.0f)
    assertEquals(0.15f, savedAudio.originalVideoVolume, 0.0f)
    assertEquals(1000, savedAudio.fadeOutMs)
    assertEquals(4000L, savedAudio.sourceDurationMs)
    assertTrue(savedAudio.cachedFilePath.startsWith(env.store.projectDir(projectId).absolutePath))
    assertTrue(File(savedAudio.cachedFilePath).isFile)

    // Return to gallery, then reopen the video project.
    assertTrue(vm.handleBack())
    advanceUntilIdle()
    assertNull(vm.uiState.value.photo)
    vm.openProject(projectId)
    advanceUntilIdle()
    val opened = vm.uiState.value
    assertNull(opened.photoError)
    assertNotNull(opened.photo)
    val session = opened.videoSession
    assertNotNull(session)
    session!!
    assertEquals(projectId, opened.currentProjectId)
    assertEquals(listOf(layerId), opened.layers.map { it.id })
    assertEquals("content://v/project", session.uri)
    assertEquals(1200L, session.selectedFrameMs)
    assertEquals(savedVideo.keyframes, session.keyframes)
    assertEquals(savedVideo.maskKeyframes, session.maskKeyframes)
    assertEquals(savedVideo.audioTrack, session.audioTrack)
    assertEquals("song.m4a", session.audioTrack!!.displayName)
    assertTrue(opened.videoSourceAvailable)
    assertNull(opened.projectNotice)
    assertTrue(opened.layers.single().mask != null)

    // Edit the past layer, then delete it: its keyframes and mask keyframes go too.
    assertTrue(vm.reopenLayer(0))
    assertEquals("vignette", vm.uiState.value.activeTool?.tool)
    assertTrue(vm.applyActiveTool())
    advanceUntilIdle()
    vm.deleteLayer(0)
    advanceUntilIdle()
    val afterDelete = env.store.loadProject(projectId)!!
    val afterVideo = afterDelete.video!!
    assertTrue(afterDelete.layers.isEmpty())
    assertTrue(afterVideo.keyframes.isEmpty())
    assertTrue(afterVideo.maskKeyframes.isEmpty())
  }

  @Test
  fun duplicateAndDeleteProjects_updateGalleryFlowAndDisk() = runProjectTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.LANDSCAPE)
    advanceUntilIdle()
    commitTool(vm, "tuneImage")
    advanceUntilIdle()
    val originalId = vm.uiState.value.currentProjectId!!
    assertTrue(vm.handleBack())
    advanceUntilIdle()

    vm.duplicateProject(originalId)
    advanceUntilIdle()
    assertEquals(2, vm.recentProjects.value.size)
    val copy = vm.recentProjects.value.first { it.projectId != originalId }
    assertEquals("landscape.jpg copy", copy.displayName)
    assertNotNull(env.store.loadProject(copy.projectId))
    assertTrue(env.store.projectDir(copy.projectId).isDirectory)

    vm.deleteProjects(listOf(originalId))
    advanceUntilIdle()
    assertEquals(1, vm.recentProjects.value.size)
    assertEquals(copy.projectId, vm.recentProjects.value.single().projectId)
    assertFalse(env.store.projectDir(originalId).exists())
    assertTrue(env.store.loadProject(copy.projectId) != null)
  }

  @Test
  fun videoSource_persistableGrantSkipsCopy() = runProjectTest(
    provider = FakeSourceProvider(persistGranted = true),
  ) { env ->
    val vm = env.vm
    vm.confirmVideoFrame(
      VideoMediaInfo("content://v/granted", "clip.mp4", 5000L, 1080, 1920, 30f, 0),
      0L,
      null,
      ImageSource.Asset("samples/landscape.jpg"),
    )
    advanceUntilIdle()
    commitTool(vm, "tuneImage")
    advanceUntilIdle()
    val projectId = vm.uiState.value.currentProjectId!!
    val saved = env.store.loadProject(projectId)!!
    assertTrue(saved.videoSourceAvailable)
    assertNull(saved.videoSourceFile)
    assertEquals("content://v/granted", saved.videoSourceUri)
    assertFalse(File(env.store.projectDir(projectId), ProjectStore.VIDEO_SOURCE_FILE).exists())
  }

  @Test
  fun videoSource_copyFallbackStoresSourceMp4AndReopens() = runProjectTest(
    provider = FakeSourceProvider(
      persistGranted = false,
      streams = mapOf("content://v/copy" to ByteArray(2048) { (it % 127).toByte() }),
    ),
  ) { env ->
    val vm = env.vm
    vm.confirmVideoFrame(
      VideoMediaInfo("content://v/copy", "copy.mp4", 5000L, 1080, 1920, 30f, 0),
      500L,
      null,
      ImageSource.Asset("samples/landscape.jpg"),
    )
    advanceUntilIdle()
    commitTool(vm, "tuneImage")
    advanceUntilIdle()
    val projectId = vm.uiState.value.currentProjectId!!
    val saved = env.store.loadProject(projectId)!!
    assertTrue(saved.videoSourceAvailable)
    assertEquals("source.mp4", saved.videoSourceFile)
    assertEquals("content://v/copy", saved.videoSourceUri)
    val copied = File(env.store.projectDir(projectId), "source.mp4")
    assertTrue(copied.isFile)
    assertEquals(2048L, copied.length())

    assertTrue(vm.handleBack())
    advanceUntilIdle()
    vm.openProject(projectId)
    advanceUntilIdle()
    val state = vm.uiState.value
    assertNull(state.photoError)
    assertNotNull(state.videoSession)
    assertTrue(state.videoSourceAvailable)
    val uri = state.videoSession!!.uri
    assertTrue(uri.startsWith("file://"))
    assertTrue(uri.endsWith("/source.mp4"))
    assertEquals(1, state.layers.size)
  }

  @Test
  fun videoSource_copyFailureMarksUnavailable_andReopenShowsClearError() = runProjectTest(
    provider = FakeSourceProvider(persistGranted = false, streams = emptyMap()),
  ) { env ->
    val vm = env.vm
    vm.confirmVideoFrame(
      VideoMediaInfo("content://v/missing", "missing.mp4", 5000L, 1080, 1920, 30f, 0),
      0L,
      null,
      ImageSource.Asset("samples/landscape.jpg"),
    )
    advanceUntilIdle()
    commitTool(vm, "tuneImage")
    advanceUntilIdle()
    val projectId = vm.uiState.value.currentProjectId!!
    val saved = env.store.loadProject(projectId)!!
    assertFalse(saved.videoSourceAvailable)
    assertNull(saved.videoSourceFile)
    assertEquals("content://v/missing", saved.videoSourceUri)
    assertEquals(1, vm.recentProjects.value.single().let { if (it.videoSourceAvailable) 0 else 1 })

    assertTrue(vm.handleBack())
    advanceUntilIdle()
    vm.openProject(projectId)
    advanceUntilIdle()
    val state = vm.uiState.value
    assertNull(state.photo)
    assertEquals("Video source unavailable", state.photoError)
  }

  @Test
  fun closingRightAfterEditing_stillSavesLatestStack() = runProjectTest { env ->
    val vm = env.vm
    vm.loadSample(SamplePhotos.SKY)
    advanceUntilIdle()
    // The debounced save is still pending when the user returns to the gallery.
    commitTool(vm, "tuneImage")
    assertTrue(vm.handleBack())
    advanceUntilIdle()
    val list = vm.recentProjects.value
    assertEquals(1, list.size)
    assertEquals(1, env.store.loadProject(list.single().projectId)!!.layers.size)
    assertEquals(1, list.single().editCount)
    assertNull(vm.uiState.value.photo)
  }
}
