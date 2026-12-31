package app.colorcrop.editor.engine.export

import org.junit.Assert.assertEquals
import org.junit.Test

class ExportBrandingTest {

    @Test
    fun shareCaptionUsesColorCrop() {
        assertEquals(
            "Edited with colorCrop (IMG_1234.jpg)",
            ExportShare.message("IMG_1234.jpg"),
        )
    }

    @Test
    fun galleryAlbumUsesColorCrop() {
        assertEquals("Pictures/colorCrop", ExportSaver.ALBUM_PATH)
    }
}
