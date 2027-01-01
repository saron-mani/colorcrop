package app.colorcrop.editor.engine.lut

import android.graphics.Bitmap
import app.colorcrop.editor.engine.gpu.PreviewEngine
import app.colorcrop.editor.engine.gpu.PreviewFrame
import app.colorcrop.editor.engine.gpu.PreviewRequest
import app.colorcrop.editor.engine.gpu.ToolRenderContext
import app.colorcrop.editor.engine.gpu.ToolShaderRegistry
import app.colorcrop.editor.engine.gpu.UniformSink
import app.colorcrop.editor.engine.io.ImageSource
import app.colorcrop.editor.engine.io.SamplePhoto
import app.colorcrop.editor.engine.model.LayerMaskSupport
import app.colorcrop.editor.engine.model.TestFixtures
import app.colorcrop.editor.engine.model.str
import app.colorcrop.editor.ui.EditorViewModel
import app.colorcrop.editor.ui.LiveToolSupport
import app.colorcrop.editor.ui.LoadedPhoto
import app.colorcrop.editor.ui.LoadedPhotoData
import app.colorcrop.editor.ui.PhotoLoader
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LutLibraryTest {

    private class FakeLoader : PhotoLoader {
        override suspend fun load(source: ImageSource, sample: SamplePhoto?): LoadedPhotoData =
            LoadedPhotoData(
                photo = LoadedPhoto(
                    source = source,
                    displayName = "photo.jpg",
                    sourceWidth = 1920,
                    sourceHeight = 1080,
                    previewWidth = 1280,
                    previewHeight = 720,
                    sampleId = sample?.id,
                ),
                bitmap = null,
            )
    }

    private class RecordingPreview : PreviewEngine {
        val requests = mutableListOf<PreviewRequest>()
        override fun render(request: PreviewRequest, source: Bitmap?): PreviewFrame {
            requests += request
            return PreviewFrame(null, request.sourceWidth, request.sourceHeight, request.scrubbing)
        }
    }

    private class RecordingUniforms : UniformSink {
        val floats = mutableMapOf<String, Float>()
        val vec3s = mutableMapOf<String, FloatArray>()
        override fun float(name: String, value: Float) { floats[name] = value }
        override fun vec2(name: String, x: Float, y: Float) = Unit
        override fun vec3(name: String, x: Float, y: Float, z: Float) { vec3s[name] = floatArrayOf(x, y, z) }
        override fun vec4(name: String, x: Float, y: Float, z: Float, w: Float) = Unit
        override fun int(name: String, value: Int) = Unit
        override fun floats(name: String, values: FloatArray) = Unit
        override fun input(name: String, input: android.graphics.Shader) = Unit
    }

    @Test
    fun builtInPresetsHaveNonePlus8DistinctLooks() {
        assertEquals(9, BuiltInLuts.PRESETS.size)
        assertEquals(BuiltInLuts.NONE_ID, BuiltInLuts.PRESETS.first().id)
        val identity = BuiltInLuts.generate(BuiltInLuts.NONE_ID, size = 17)
        for (preset in BuiltInLuts.PRESETS.drop(1)) {
            val lut = BuiltInLuts.generate(preset.id, size = 17)
            assertEquals(preset.name, lut.title)
            assertNotEquals("Preset ${preset.id} must alter pixels", identity, lut)
        }
    }

    @Test
    fun customLutImportPersistReloadDeleteAndIdentityFallback() {
        val tempDir = Files.createTempDirectory("colorcrop_lut_test").toFile()
        try {
            val store1 = LutCatalogStore(tempDir)
            val customLut = BuiltInLuts.generate("teal_orange", size = 5).copy(title = "My Cinema")
            val cubeBytes = CubeLutParser.toCubeString(customLut).toByteArray(Charsets.UTF_8)

            val imported = store1.importCube(cubeBytes.inputStream(), "my_cinema.cube")
            assertTrue(imported.id.startsWith("custom_"))
            assertTrue(imported.isCustom)
            assertEquals("My Cinema", imported.name)
            assertEquals(5, imported.size)

            // Re-open store from disk to verify persistence across restarts.
            val store2 = LutCatalogStore(tempDir)
            val reloaded = store2.listCustomPresets()
            assertEquals(1, reloaded.size)
            assertEquals(imported.id, reloaded[0].id)

            val loadedLut = store2.loadLutOrIdentity(imported.id)
            assertEquals(5, loadedLut.size)
            assertEquals("My Cinema", loadedLut.title)

            // Delete removes index entry & file; referencing deleted id falls back to identity.
            assertFalse(store2.deleteCustomLut("teal_orange"))
            assertTrue(store2.deleteCustomLut(imported.id))
            assertTrue(store2.listCustomPresets().isEmpty())

            val fallback = store2.loadLutOrIdentity(imported.id)
            val identity = BuiltInLuts.generate(BuiltInLuts.NONE_ID, size = fallback.size)
            assertEquals(identity.data.toList(), fallback.data.toList())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun lutToolBindingsIntensityAndViewModelIntegration() = runTest {
        val sink0 = RecordingUniforms()
        val sink100 = RecordingUniforms()
        val ctx = ToolRenderContext.full(800, 600)
        ToolShaderRegistry.bind("lut", sink0, mapOf("intensity" to 0.0, "lutId" to "teal_orange"), ctx)
        ToolShaderRegistry.bind("lut", sink100, mapOf("intensity" to 100.0, "lutId" to "teal_orange"), ctx)
        assertEquals(0f, sink0.floats["uLutIntensity"]!!, 1e-6f)
        assertEquals(1f, sink100.floats["uLutIntensity"]!!, 1e-6f)
        assertEquals(0f, sink0.floats["uHasLut3d"]!!, 1e-6f)

        assertTrue(LayerMaskSupport.isMaskableTool("lut"))
        assertTrue(LiveToolSupport.isLiveTool("lut"))

        val tempDir = Files.createTempDirectory("colorcrop_lut_vm").toFile()
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val store = LutCatalogStore(tempDir)
            val custom = store.importCube(
                CubeLutParser.toCubeString(BuiltInLuts.generate("warm_film", size = 3)).byteInputStream(),
                "warm.cube",
            )
            val preview = RecordingPreview()
            val vm = EditorViewModel(
                photoLoader = FakeLoader(),
                catalog = TestFixtures.catalog(),
                previewEngine = preview,
                ioDispatcher = dispatcher,
                renderDispatcher = dispatcher,
                lutStore = store,
            )
            vm.loadPhoto(ImageSource.Asset("samples/landscape.jpg"))
            advanceUntilIdle()

            assertTrue(vm.openTool("lut"))
            advanceUntilIdle()
            assertTrue(LiveToolSupport.isLiveActive(vm.uiState.value))
            assertEquals("none", vm.uiState.value.activeTool!!.params.str("lutId"))
            assertEquals(100.0, vm.uiState.value.activeTool!!.params["intensity"])

            // Select custom LUT and confirm zero redundant offscreen renders while live.
            val beforeSelect = preview.requests.size
            vm.setLutPreset(custom.id)
            advanceUntilIdle()
            assertEquals(custom.id, vm.uiState.value.activeTool!!.params.str("lutId"))
            assertEquals(beforeSelect, preview.requests.size)

            // Deleting active custom LUT falls back cleanly to "none".
            assertTrue(vm.deleteCustomLut(custom.id))
            advanceUntilIdle()
            assertEquals("none", vm.uiState.value.activeTool!!.params.str("lutId"))

            vm.setLutPreset("emerald_night")
            vm.updateDraftParam("intensity", 65.0)
            assertTrue(vm.applyActiveTool())
            advanceUntilIdle()
            assertEquals(1, vm.uiState.value.layers.size)
            assertEquals("lut", vm.uiState.value.layers[0].tool)
            assertEquals("emerald_night", vm.uiState.value.layers[0].params.str("lutId"))
            assertEquals(65.0, vm.uiState.value.layers[0].params["intensity"])

            vm.onCleared()
            advanceUntilIdle()
        } finally {
            Dispatchers.resetMain()
            tempDir.deleteRecursively()
        }
    }
}
