package app.colorcrop.editor.engine.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaUriClassifierTest {

    @Test
    fun videoMime_isDetectedCaseInsensitively() {
        assertTrue(MediaUriClassifier.isVideoMime("video/mp4"))
        assertTrue(MediaUriClassifier.isVideoMime("VIDEO/MP4"))
        assertTrue(MediaUriClassifier.isVideoMime("video/quicktime"))
        assertFalse(MediaUriClassifier.isVideoMime(null))
        assertFalse(MediaUriClassifier.isVideoMime("image/jpeg"))
        assertFalse(MediaUriClassifier.isVideoMime("application/octet-stream"))
    }

    @Test
    fun nullMime_fallsBackToVideoExtension() {
        // ColorOS Photo Picker URIs can return a null MIME; the display name
        // still tells the classifier that this is a clip.
        assertTrue(MediaUriClassifier.isVideoFileName("VID_20260101.mp4"))
        assertTrue(MediaUriClassifier.isVideoFileName("clip.MOV"))
        assertTrue(MediaUriClassifier.isVideoFileName("holiday.mkv"))
        assertTrue(MediaUriClassifier.isVideoFileName("clip.webm"))
        assertTrue(MediaUriClassifier.isVideoFileName("clip.3gp"))
    }

    @Test
    fun imageOrUnknownNames_areNotTreatedAsVideo() {
        assertFalse(MediaUriClassifier.isVideoFileName("photo.jpg"))
        assertFalse(MediaUriClassifier.isVideoFileName("photo.PNG"))
        assertFalse(MediaUriClassifier.isVideoFileName("photo.heic"))
        assertFalse(MediaUriClassifier.isVideoFileName("noextension"))
        assertFalse(MediaUriClassifier.isVideoFileName(""))
        assertFalse(MediaUriClassifier.isVideoFileName(null))
        assertFalse(MediaUriClassifier.isVideoFileName("mp4"))
        assertFalse(MediaUriClassifier.isVideoFileName(".mp4"))
    }

    @Test
    fun extensionOf_handlesPickerPathQueryAndFragments() {
        assertEquals("mp4", MediaUriClassifier.extensionOf("content://media/picker/0/com.android.providers.media.photopicker/media/1000000034.mp4"))
        assertEquals("mov", MediaUriClassifier.extensionOf("/storage/emulated/0/DCIM/clip.MOV?foo=1"))
        assertEquals("mp4", MediaUriClassifier.extensionOf("https://example.test/v.mp4#t=10"))
        assertEquals(null, MediaUriClassifier.extensionOf("content://media/picker/0/video"))
        assertEquals(null, MediaUriClassifier.extensionOf(null))
    }

    @Test
    fun imageMime_isClassifiedAsPhoto() {
        assertTrue(MediaUriClassifier.isImageMime("image/jpeg"))
        assertTrue(MediaUriClassifier.isImageMime("IMAGE/PNG"))
        assertFalse(MediaUriClassifier.isImageMime("video/mp4"))
        assertFalse(MediaUriClassifier.isImageMime(null))
    }
}
