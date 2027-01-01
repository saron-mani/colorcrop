package app.colorcrop.editor.engine.video

import android.graphics.Bitmap
import app.colorcrop.editor.engine.gpu.PreviewEngine
import app.colorcrop.editor.engine.gpu.PreviewFrame
import app.colorcrop.editor.engine.gpu.PreviewRequest
import app.colorcrop.editor.engine.io.ImageSource
import app.colorcrop.editor.engine.model.TestFixtures
import app.colorcrop.editor.ui.EditorSheet
import app.colorcrop.editor.ui.EditorViewModel
import app.colorcrop.editor.ui.LoadedPhoto
import app.colorcrop.editor.ui.LoadedPhotoData
import app.colorcrop.editor.ui.PhotoLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VideoAudioTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun clampToVideoDuration_preventsOverflowPastVideoLength() {
        val longTrack = VideoAudioTrack(
            cachedFilePath = "/cache/audio/song.m4a",
            displayName = "song.m4a",
            sourceDurationMs = 30_000L,
            trimStartMs = 5_000L,
            trimEndMs = 25_000L,
            musicVolume = 1.4f,
            originalVideoVolume = -0.2f,
            fadeOutMs = 1000,
        )
        val clamped = VideoAudioMath.clampToVideoDuration(longTrack, videoDurationMs = 8_000L)
        assertEquals(5_000L, clamped.trimStartMs)
        assertEquals(13_000L, clamped.trimEndMs)
        assertEquals(8_000L, clamped.trimmedDurationMs)
        assertEquals(8_000L, VideoAudioMath.effectiveDurationMs(longTrack, videoDurationMs = 8_000L))
        assertEquals(1f, clamped.musicVolume, 1e-6f)
        assertEquals(0f, clamped.originalVideoVolume, 1e-6f)
        assertEquals(1000, clamped.fadeOutMs)

        // Start near end clamps end cleanly.
        val invalidFade = longTrack.copy(trimStartMs = 28_000L, trimEndMs = 29_000L, fadeOutMs = 999)
        val c2 = VideoAudioMath.clampToVideoDuration(invalidFade, videoDurationMs = 8_000L)
        assertEquals(28_000L, c2.trimStartMs)
        assertEquals(29_000L, c2.trimEndMs)
        assertEquals(0, c2.fadeOutMs)
    }

    @Test
    fun rebasePtsAndFastLosslessEligibility() {
        assertEquals(0L, VideoAudioMath.rebasePtsUs(500_000L, 1_000_000L))
        assertEquals(0L, VideoAudioMath.rebasePtsUs(1_000_000L, 1_000_000L))
        assertEquals(2_500_000L, VideoAudioMath.rebasePtsUs(3_500_000L, 1_000_000L))

        val cleanAac = VideoAudioTrack(
            cachedFilePath = "/cache/a.m4a",
            displayName = "a.m4a",
            sourceDurationMs = 5_000L,
            musicVolume = 1f,
            originalVideoVolume = 0f,
            fadeOutMs = 0,
            mimeType = VideoAudioMath.AAC_MIME,
        )
        assertTrue(VideoAudioMath.canUseFastLosslessCopy(cleanAac, VideoAudioMath.AAC_MIME))
        assertFalse(VideoAudioMath.canUseFastLosslessCopy(cleanAac.copy(originalVideoVolume = 0.3f), VideoAudioMath.AAC_MIME))
        assertFalse(VideoAudioMath.canUseFastLosslessCopy(cleanAac.copy(fadeOutMs = 1000), VideoAudioMath.AAC_MIME))
        assertFalse(VideoAudioMath.canUseFastLosslessCopy(cleanAac.copy(musicVolume = 0.7f), VideoAudioMath.AAC_MIME))
        assertFalse(VideoAudioMath.canUseFastLosslessCopy(cleanAac.copy(mimeType = "audio/mpeg"), "audio/mpeg"))
    }

    @Test
    fun fadeOutGainAndPcm16MixingAndResampling() {
        assertEquals(1f, VideoAudioMath.gainForFadeOut(0L, 5000L, 0), 1e-6f)
        assertEquals(1f, VideoAudioMath.gainForFadeOut(3000L, 5000L, 1000), 1e-6f)
        assertEquals(1f, VideoAudioMath.gainForFadeOut(4000L, 5000L, 1000), 1e-6f)
        assertEquals(0.5f, VideoAudioMath.gainForFadeOut(4500L, 5000L, 1000), 1e-4f)
        assertEquals(0f, VideoAudioMath.gainForFadeOut(5000L, 5000L, 1000), 1e-6f)

        // Mono -> stereo duplication at matching rate.
        val mono = shortArrayOf(1000, -1000, 2000)
        val stereo = VideoAudioMath.resampleToStereo(mono, srcChannels = 1, srcRate = 44100, dstRate = 44100)
        assertEquals(6, stereo.size)
        assertEquals(1000.toShort(), stereo[0])
        assertEquals(1000.toShort(), stereo[1])
        assertEquals((-1000).toShort(), stereo[2])
        assertEquals((-1000).toShort(), stereo[3])

        // 2x upsample doubles frame count.
        val upsampled = VideoAudioMath.resampleToStereo(mono, srcChannels = 1, srcRate = 22050, dstRate = 44100)
        assertEquals(12, upsampled.size)

        // Mixing + saturation + fade-out.
        val music = shortArrayOf(10000, 20000, 30000, 30000)
        val orig = shortArrayOf(10000, 10000, 20000, 20000)
        val mixed = VideoAudioMath.mixPcm16Stereo(
            music = music,
            original = orig,
            frameCount = 2,
            musicVol = 0.5f,
            origVol = 1f,
            sampleRate = 1000,
            startFrameIndex = 0L,
            totalDurationMs = 100L,
            fadeOutMs = 0,
        )
        assertEquals(15000.toShort(), mixed[0])
        assertEquals(20000.toShort(), mixed[1])
        assertEquals(Short.MAX_VALUE, mixed[2]) // clamped at 32767
        assertEquals(Short.MAX_VALUE, mixed[3])
    }

    @Test
    fun viewModel_audioSheetLifecycleAndCleanup() {
        val deletedPaths = mutableListOf<String>()
        val fakeImporter = object : VideoAudioImporter(null) {
            override fun deleteFileSafely(path: String?) {
                if (path != null) deletedPaths.add(path)
            }
        }
        val fakeLoader = PhotoLoader { source, sample ->
            LoadedPhotoData(
                photo = LoadedPhoto(
                    source = source,
                    displayName = "clip.mp4",
                    sourceWidth = 1920,
                    sourceHeight = 1080,
                    previewWidth = 1920,
                    previewHeight = 1080,
                    sampleId = sample?.id,
                ),
                bitmap = null,
            )
        }
        val fakeEngine = object : PreviewEngine {
            override fun render(request: PreviewRequest, source: Bitmap?): PreviewFrame =
                PreviewFrame(bitmap = null, width = request.sourceWidth, height = request.sourceHeight, scrubbing = request.scrubbing)
        }
        val vm = EditorViewModel(
            photoLoader = fakeLoader,
            catalog = TestFixtures.catalog(),
            previewEngine = fakeEngine,
            ioDispatcher = testDispatcher,
            renderDispatcher = testDispatcher,
            audioImporter = fakeImporter,
        )
        val info = VideoMediaInfo(
            uri = "content://media/video/1",
            displayName = "clip.mp4",
            durationMs = 10_000L,
            width = 1920,
            height = 1080,
            frameRate = 30f,
            rotationDegrees = 0,
        )
        val track = VideoAudioTrack(
            cachedFilePath = "/cache/audio/aud_test.m4a",
            displayName = "beat.m4a",
            sourceDurationMs = 25_000L,
            trimStartMs = 0L,
            trimEndMs = 25_000L,
        )
        // Not in video mode -> opening audio sheet is ignored.
        vm.openVideoAudioSheet()
        assertNull(vm.uiState.value.sheet)

        // Seed video session state via public confirmVideoFrame path.
        vm.confirmVideoFrame(info, 0L, null, ImageSource.Asset("samples/landscape.jpg"))
        vm.openVideoAudioSheet()
        assertEquals(EditorSheet.VideoAudio, vm.uiState.value.sheet)

        // Verify ON_STOP bumps videoAudioStopToken and closeVideo clears session cleanly.
        val tokenBeforeStop = vm.uiState.value.videoAudioStopToken
        vm.onAppStop()
        assertTrue(vm.uiState.value.videoAudioStopToken > tokenBeforeStop)

        vm.showVideoAudioError("No audio track")
        assertEquals("No audio track", vm.uiState.value.videoAudioError)

        vm.closeVideo()
        assertNull(vm.uiState.value.videoSession)
        assertNull(vm.uiState.value.videoAudioError)
        assertNotNull(track)
        assertTrue(deletedPaths.isEmpty())
    }
}
