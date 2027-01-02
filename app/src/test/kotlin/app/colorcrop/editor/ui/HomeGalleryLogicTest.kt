package app.colorcrop.editor.ui

import app.colorcrop.editor.engine.project.ProjectMediaType
import app.colorcrop.editor.engine.project.ProjectSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeGalleryLogicTest {

  private fun summary(
    id: String,
    type: ProjectMediaType,
    updatedAtMs: Long,
    createdAtMs: Long = updatedAtMs,
  ) = ProjectSummary(
    projectId = id,
    mediaType = type,
    displayName = "$id.jpg",
    createdAtMs = createdAtMs,
    updatedAtMs = updatedAtMs,
    editCount = 1,
    videoDurationMs = if (type == ProjectMediaType.VIDEO) 24_500L else 0L,
    videoSourceAvailable = true,
    hasThumbnail = false,
  )

  private val projects = listOf(
    summary("video-new", ProjectMediaType.VIDEO, updatedAtMs = 300L, createdAtMs = 100L),
    summary("photo-old", ProjectMediaType.PHOTO, updatedAtMs = 100L, createdAtMs = 50L),
    summary("photo-new", ProjectMediaType.PHOTO, updatedAtMs = 400L, createdAtMs = 200L),
    summary("video-old", ProjectMediaType.VIDEO, updatedAtMs = 200L, createdAtMs = 150L),
  )

  @Test
  fun filter_splitsAllPhotosAndVideos() {
    assertEquals(listOf("video-new", "photo-old", "photo-new", "video-old"), HomeGalleryLogic.filter(projects, ProjectFilter.ALL).map { it.projectId })
    assertEquals(listOf("photo-old", "photo-new"), HomeGalleryLogic.filter(projects, ProjectFilter.PHOTOS).map { it.projectId })
    assertEquals(listOf("video-new", "video-old"), HomeGalleryLogic.filter(projects, ProjectFilter.VIDEOS).map { it.projectId })
    assertTrue(HomeGalleryLogic.filter(emptyList(), ProjectFilter.VIDEOS).isEmpty())
  }

  @Test
  fun sort_ordersByUpdatedAtNewestAndOldest() {
    assertEquals(
      listOf("photo-new", "video-new", "video-old", "photo-old"),
      HomeGalleryLogic.sort(projects, ProjectSortOrder.NEWEST).map { it.projectId },
    )
    assertEquals(
      listOf("photo-old", "video-old", "video-new", "photo-new"),
      HomeGalleryLogic.sort(projects, ProjectSortOrder.OLDEST).map { it.projectId },
    )
  }

  @Test
  fun apply_combinesFilterThenSort() {
    assertEquals(
      listOf("video-new", "video-old"),
      HomeGalleryLogic.apply(projects, ProjectFilter.VIDEOS, ProjectSortOrder.NEWEST).map { it.projectId },
    )
    assertEquals(
      listOf("video-old", "video-new"),
      HomeGalleryLogic.apply(projects, ProjectFilter.VIDEOS, ProjectSortOrder.OLDEST).map { it.projectId },
    )
    assertEquals(
      listOf("photo-old", "photo-new"),
      HomeGalleryLogic.apply(projects, ProjectFilter.PHOTOS, ProjectSortOrder.OLDEST).map { it.projectId },
    )
    assertEquals(4, HomeGalleryLogic.apply(projects, ProjectFilter.ALL, ProjectSortOrder.NEWEST).size)
  }

  @Test
  fun toggleSelection_addsRemovesAndLeavesOtherIdsAlone() {
    var selected = emptySet<String>()
    selected = HomeGalleryLogic.toggleSelection(selected, "a")
    selected = HomeGalleryLogic.toggleSelection(selected, "b")
    assertEquals(setOf("a", "b"), selected)
    selected = HomeGalleryLogic.toggleSelection(selected, "a")
    assertEquals(setOf("b"), selected)
    selected = HomeGalleryLogic.toggleSelection(selected, "b")
    assertTrue(selected.isEmpty())
  }

  @Test
  fun formatDuration_matchesVideoBadgePattern() {
    assertEquals("0:00", HomeGalleryLogic.formatDuration(0L))
    assertEquals("0:00", HomeGalleryLogic.formatDuration(-500L))
    assertEquals("0:24", HomeGalleryLogic.formatDuration(24_500L))
    assertEquals("0:05", HomeGalleryLogic.formatDuration(5_999L))
    assertEquals("1:01", HomeGalleryLogic.formatDuration(61_000L))
    assertEquals("10:00", HomeGalleryLogic.formatDuration(600_000L))
  }

  @Test
  fun backAction_exitsSelectModeBeforeLeavingTheApp() {
    assertEquals(GalleryBackAction.EXIT_SELECTION, HomeGalleryLogic.backAction(selectMode = true))
    assertEquals(GalleryBackAction.EXIT_APP, HomeGalleryLogic.backAction(selectMode = false))
    assertFalse(HomeGalleryLogic.backAction(selectMode = false) == GalleryBackAction.EXIT_SELECTION)
  }
}
