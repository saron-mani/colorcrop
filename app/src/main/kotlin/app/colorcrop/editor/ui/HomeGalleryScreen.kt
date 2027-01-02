package app.colorcrop.editor.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.colorcrop.editor.R
import app.colorcrop.editor.engine.io.ImageLoader
import app.colorcrop.editor.engine.io.SamplePhoto
import app.colorcrop.editor.engine.io.SamplePhotos
import app.colorcrop.editor.engine.project.ProjectMediaType
import app.colorcrop.editor.engine.project.ProjectSummary
import app.colorcrop.editor.ui.theme.SsDimens
import app.colorcrop.editor.ui.theme.SsTheme
import app.colorcrop.editor.ui.theme.SsType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Media filter chips above the project grid. */
enum class ProjectFilter(val label: String) { ALL("All"), PHOTOS("Photos"), VIDEOS("Videos") }

/** Sort order for the project grid. */
enum class ProjectSortOrder(val label: String) { NEWEST("Newest"), OLDEST("Oldest") }

/** What a system Back press does on the Home Gallery. */
enum class GalleryBackAction { EXIT_SELECTION, EXIT_APP }

/** Pure Home Gallery list logic (unit-tested on the JVM). */
object HomeGalleryLogic {
  fun filter(projects: List<ProjectSummary>, filter: ProjectFilter): List<ProjectSummary> = when (filter) {
    ProjectFilter.ALL -> projects
    ProjectFilter.PHOTOS -> projects.filter { it.mediaType == ProjectMediaType.PHOTO }
    ProjectFilter.VIDEOS -> projects.filter { it.mediaType == ProjectMediaType.VIDEO }
  }

  fun sort(projects: List<ProjectSummary>, order: ProjectSortOrder): List<ProjectSummary> = when (order) {
    ProjectSortOrder.NEWEST -> projects.sortedWith(
      compareByDescending<ProjectSummary> { it.updatedAtMs }.thenByDescending { it.createdAtMs },
    )
    ProjectSortOrder.OLDEST -> projects.sortedWith(
      compareBy<ProjectSummary> { it.updatedAtMs }.thenBy { it.createdAtMs },
    )
  }

  fun apply(
    projects: List<ProjectSummary>,
    filter: ProjectFilter,
    order: ProjectSortOrder,
  ): List<ProjectSummary> = sort(filter(projects, filter), order)

  fun toggleSelection(selected: Set<String>, projectId: String): Set<String> =
    if (projectId in selected) selected - projectId else selected + projectId

  /** Formats a clip duration as `M:SS` (for example `0:24`). */
  fun formatDuration(durationMs: Long): String {
    val totalSeconds = durationMs.coerceAtLeast(0L) / 1000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "$minutes:${seconds.toString().padStart(2, '0')}"
  }

  fun backAction(selectMode: Boolean): GalleryBackAction =
    if (selectMode) GalleryBackAction.EXIT_SELECTION else GalleryBackAction.EXIT_APP
}

/**
 * Recent Edits / Projects Home Gallery: graded project thumbnails with clear
 * video badges (`play icon + duration`), edit-stack counts, Select mode with
 * multi-delete, long-press actions (Open / Duplicate / Delete), filter and sort
 * controls, and the floating "Open Photo or Video" action.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeGalleryScreen(
  projects: List<ProjectSummary>,
  viewModel: EditorViewModel,
  onOpenProject: (String) -> Unit,
  onOpenPhoto: () -> Unit,
  onOpenMultiClipVideos: () -> Unit = {},
  onOpenSample: (SamplePhoto) -> Unit,
  dark: Boolean,
  onToggleTheme: () -> Unit,
  errorMessage: String? = null,
  onDismissError: () -> Unit = {},
  loading: Boolean = false,
  modifier: Modifier = Modifier,
) {
  var filter by remember { mutableStateOf(ProjectFilter.ALL) }
  var sortOrder by remember { mutableStateOf(ProjectSortOrder.NEWEST) }
  var gridColumns by remember { mutableStateOf(2) }
  var selectMode by remember { mutableStateOf(false) }
  var selected by remember { mutableStateOf(emptySet<String>()) }
  var actionProject by remember { mutableStateOf<ProjectSummary?>(null) }
  var showSamples by remember { mutableStateOf(false) }
  var overflowOpen by remember { mutableStateOf(false) }

  val visible = remember(projects, filter, sortOrder) {
    HomeGalleryLogic.apply(projects, filter, sortOrder)
  }

  BackHandler(enabled = selectMode) {
    selectMode = false
    selected = emptySet()
  }

  Box(modifier = modifier.fillMaxSize().background(SsTheme.bg)) {
    Column(modifier = Modifier.fillMaxSize()) {
      // -- Top bar: logo mark + title, Select pill, overflow --
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .statusBarsPadding()
          .height(64.dp)
          .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Image(
          painter = painterResource(id = R.drawable.colorcrop_intro_mark),
          contentDescription = "colorCrop",
          contentScale = ContentScale.Fit,
          modifier = Modifier.size(34.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = "colorCrop",
          style = TextStyle(
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.5).sp,
          ),
          color = SsTheme.textPrimary,
          maxLines = 1,
          modifier = Modifier.weight(1f),
        )
        if (selectMode && selected.isNotEmpty()) {
          Row(
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .clip(RoundedCornerShape(SsDimens.RadiusPill))
              .background(SsTheme.surfaceClose)
              .border(1.dp, SsTheme.borderClose, RoundedCornerShape(SsDimens.RadiusPill))
              .clickable(role = Role.Button) {
                viewModel.deleteProjects(selected)
                selected = emptySet()
                selectMode = false
              }
              .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Icon(
              imageVector = Icons.Outlined.Delete,
              contentDescription = null,
              tint = SsTheme.danger,
              modifier = Modifier.size(18.dp),
            )
            Text(
              text = "Delete (${selected.size})",
              style = SsType.BodyStrong,
              color = SsTheme.danger,
            )
          }
          Spacer(modifier = Modifier.width(6.dp))
        }
        Box(
          modifier = Modifier
            .defaultMinSize(minWidth = 64.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(if (selectMode) SsTheme.accentDim else SsTheme.surfaceChip)
            .border(
              1.dp,
              if (selectMode) SsTheme.accent else SsTheme.border,
              RoundedCornerShape(SsDimens.RadiusPill),
            )
            .clickable(role = Role.Button) {
              selectMode = !selectMode
              selected = emptySet()
            }
            .padding(horizontal = 14.dp),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            text = if (selectMode) "Done" else "Select",
            style = SsType.BodyStrong,
            color = if (selectMode) SsTheme.accent else SsTheme.textLabel,
          )
        }
        Box {
          Box(
            modifier = Modifier
              .size(48.dp)
              .clip(RoundedCornerShape(12.dp))
              .clickable(role = Role.Button) { overflowOpen = true },
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector = Icons.Outlined.MoreHoriz,
              contentDescription = "More options",
              tint = SsTheme.iconInactive,
              modifier = Modifier.size(24.dp),
            )
          }
          DropdownMenu(
            expanded = overflowOpen,
            onDismissRequest = { overflowOpen = false },
            containerColor = SsTheme.panel,
          ) {
            DropdownMenuItem(
              text = { Text(if (dark) "Light theme" else "Dark theme", color = SsTheme.textPrimary) },
              leadingIcon = {
                Icon(Icons.Outlined.Palette, contentDescription = null, tint = SsTheme.iconInactive)
              },
              onClick = {
                overflowOpen = false
                onToggleTheme()
              },
            )
            DropdownMenuItem(
              text = { Text("New Multi-Clip Video", color = SsTheme.textPrimary) },
              leadingIcon = {
                Icon(Icons.Outlined.Movie, contentDescription = null, tint = SsTheme.iconInactive)
              },
              onClick = {
                overflowOpen = false
                onOpenMultiClipVideos()
              },
            )
            DropdownMenuItem(
              text = { Text("Try a Sample", color = SsTheme.textPrimary) },
              leadingIcon = {
                Icon(Icons.Outlined.AutoAwesome, contentDescription = null, tint = SsTheme.iconInactive)
              },
              onClick = {
                overflowOpen = false
                showSamples = true
              },
            )
          }
        }
      }

      // -- Filter & sort bar --
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 12.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        ProjectFilter.entries.forEach { option ->
          val isSelected = filter == option
          Box(
            modifier = Modifier
              .defaultMinSize(minHeight = 48.dp)
              .clip(RoundedCornerShape(SsDimens.RadiusPill))
              .background(if (isSelected) SsTheme.accentDim else SsTheme.surfaceChip)
              .border(
                1.dp,
                if (isSelected) SsTheme.accent else SsTheme.border,
                RoundedCornerShape(SsDimens.RadiusPill),
              )
              .clickable(role = Role.Button) { filter = option }
              .padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
          ) {
            Text(
              text = option.label,
              style = SsType.BodyStrong,
              color = if (isSelected) SsTheme.accent else SsTheme.textTab,
            )
          }
        }
        Spacer(modifier = Modifier.weight(1f))
        Row(
          modifier = Modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .clickable(role = Role.Button) {
              sortOrder = if (sortOrder == ProjectSortOrder.NEWEST) {
                ProjectSortOrder.OLDEST
              } else {
                ProjectSortOrder.NEWEST
              }
            }
            .padding(horizontal = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          Icon(
            imageVector = Icons.Outlined.SwapVert,
            contentDescription = "Sort order",
            tint = SsTheme.iconInactive,
            modifier = Modifier.size(18.dp),
          )
          Text(
            text = sortOrder.label,
            style = SsType.Body,
            color = SsTheme.textTab,
            maxLines = 1,
          )
        }
        Box(
          modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button) {
              gridColumns = if (gridColumns == 2) 3 else 2
            },
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Outlined.GridView,
            contentDescription = if (gridColumns == 2) "Use 3 columns" else "Use 2 columns",
            tint = SsTheme.iconInactive,
            modifier = Modifier.size(20.dp),
          )
        }
      }

      if (errorMessage != null) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(SsTheme.hudBg)
            .border(1.dp, SsTheme.borderHud, RoundedCornerShape(SsDimens.RadiusPill))
            .clickable(role = Role.Button, onClick = onDismissError)
            .padding(horizontal = 14.dp, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = errorMessage,
            style = SsType.Body,
            color = SsTheme.danger,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
          )
          Icon(
            imageVector = Icons.Outlined.Close,
            contentDescription = "Dismiss",
            tint = SsTheme.textMuted,
            modifier = Modifier.size(18.dp),
          )
        }
      }

      // -- Content --
      if (projects.isEmpty()) {
        EmptyGalleryContent(
          onOpenSample = onOpenSample,
          modifier = Modifier.weight(1f),
        )
      } else if (visible.isEmpty()) {
        Box(
          modifier = Modifier.fillMaxWidth().weight(1f),
          contentAlignment = Alignment.Center,
        ) {
          Text(
            text = if (filter == ProjectFilter.VIDEOS) "No video projects yet" else "No photo projects yet",
            style = SsType.Body,
            color = SsTheme.textMuted,
          )
        }
      } else {
        LazyVerticalGrid(
          columns = GridCells.Fixed(gridColumns),
          modifier = Modifier.fillMaxWidth().weight(1f),
          contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 112.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          items(items = visible, key = { it.projectId }) { project ->
            ProjectCard(
              project = project,
              thumbFile = viewModel.projectThumbnailFile(project.projectId),
              selected = project.projectId in selected,
              selectMode = selectMode,
              onClick = {
                if (selectMode) {
                  selected = HomeGalleryLogic.toggleSelection(selected, project.projectId)
                } else {
                  onOpenProject(project.projectId)
                }
              },
              onLongClick = { actionProject = project },
            )
          }
        }
      }
    }

    if (loading) {
      Box(
        modifier = Modifier.fillMaxSize().background(Color(0x66000000)),
        contentAlignment = Alignment.Center,
      ) {
        CircularProgressIndicator(color = SsTheme.accent)
      }
    }

    // -- Floating bottom action bar --
    Box(
      modifier = Modifier
        .align(Alignment.BottomCenter)
        .fillMaxWidth()
        .navigationBarsPadding()
        .padding(horizontal = 20.dp, vertical = 14.dp),
      contentAlignment = Alignment.Center,
    ) {
      Row(
        modifier = Modifier
          .defaultMinSize(minHeight = 54.dp)
          .clip(RoundedCornerShape(SsDimens.RadiusPill))
          .background(SsTheme.accent)
          .clickable(role = Role.Button, onClick = onOpenPhoto)
          .padding(horizontal = 24.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(
          imageVector = Icons.Outlined.Add,
          contentDescription = null,
          tint = SsTheme.accentContent,
          modifier = Modifier.size(22.dp),
        )
        Text(text = "Open Photo or Video", style = SsType.HeroLabel, color = SsTheme.accentContent)
      }
    }

    actionProject?.let { project ->
      ProjectActionSheet(
        project = project,
        onDismiss = { actionProject = null },
        onOpen = {
          actionProject = null
          onOpenProject(project.projectId)
        },
        onDuplicate = {
          actionProject = null
          viewModel.duplicateProject(project.projectId)
        },
        onDelete = {
          actionProject = null
          viewModel.deleteProjects(listOf(project.projectId))
        },
      )
    }

    if (showSamples) {
      SampleChooserSheet(
        onDismiss = { showSamples = false },
        onPick = { sample ->
          showSamples = false
          onOpenSample(sample)
        },
      )
    }
  }
}

// ---------------------------------------------------------------------------
// Project grid card
// ---------------------------------------------------------------------------

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ProjectCard(
  project: ProjectSummary,
  thumbFile: File?,
  selected: Boolean,
  selectMode: Boolean,
  onClick: () -> Unit,
  onLongClick: () -> Unit,
) {
  val key = "${project.projectId}@${project.updatedAtMs}"
  val bitmap by produceState<ImageBitmap?>(
    initialValue = ProjectThumbnailCache.peek(key),
    key,
    thumbFile?.absolutePath,
  ) {
    value = if (thumbFile != null) ProjectThumbnailCache.load(key, thumbFile) else null
  }
  val shape = RoundedCornerShape(SsDimens.Radius12)
  Box(
    modifier = Modifier
      .aspectRatio(1f)
      .clip(shape)
      .background(SsTheme.surfaceCard)
      .border(1.dp, if (selected) SsTheme.accent else SsTheme.border, shape)
      .combinedClickable(
        role = Role.Button,
        onClick = onClick,
        onLongClick = onLongClick,
      ),
  ) {
    val thumb = bitmap
    if (thumb != null) {
      Image(
        bitmap = thumb,
        contentDescription = project.displayName,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize(),
      )
    } else {
      Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Icon(
          imageVector = if (project.mediaType == ProjectMediaType.VIDEO) {
            Icons.Outlined.Movie
          } else {
            Icons.Outlined.Image
          },
          contentDescription = null,
          tint = SsTheme.textDisabled,
          modifier = Modifier.size(36.dp),
        )
      }
    }

    // Clear video indicator: dark translucent pill with play icon + duration.
    if (project.mediaType == ProjectMediaType.VIDEO) {
      Row(
        modifier = Modifier
          .align(Alignment.BottomStart)
          .padding(8.dp)
          .clip(RoundedCornerShape(SsDimens.RadiusPill))
          .background(Color(0xB30C0D0F))
          .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
      ) {
        Icon(
          imageVector = Icons.Outlined.PlayArrow,
          contentDescription = "Video",
          tint = Color.White,
          modifier = Modifier.size(15.dp),
        )
        Text(
          text = HomeGalleryLogic.formatDuration(project.videoDurationMs),
          style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
          color = Color.White,
        )
      }
      if (!project.videoSourceAvailable) {
        Text(
          text = "Video source unavailable",
          style = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
          color = SsTheme.accent,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(8.dp)
            .clip(RoundedCornerShape(SsDimens.RadiusPill))
            .background(Color(0xCC0C0D0F))
            .padding(horizontal = 7.dp, vertical = 3.dp),
        )
      }
    }

    // Subtle edit-stack badge: layer icon + count.
    if (project.editCount > 0) {
      Row(
        modifier = Modifier
          .align(Alignment.TopEnd)
          .padding(8.dp)
          .clip(RoundedCornerShape(SsDimens.RadiusPill))
          .background(Color(0xB30C0D0F))
          .padding(horizontal = 7.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
      ) {
        Icon(
          imageVector = Icons.Outlined.Layers,
          contentDescription = "Edit stack",
          tint = SsTheme.accent,
          modifier = Modifier.size(13.dp),
        )
        Text(
          text = project.editCount.toString(),
          style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
          color = Color.White,
        )
      }
    }

    if (selectMode) {
      Box(
        modifier = Modifier
          .align(Alignment.TopStart)
          .padding(8.dp)
          .size(26.dp)
          .clip(CircleShape)
          .background(if (selected) SsTheme.accent else Color(0x800C0D0F))
          .border(
            1.5.dp,
            if (selected) SsTheme.accent else Color.White.copy(alpha = 0.85f),
            CircleShape,
          ),
        contentAlignment = Alignment.Center,
      ) {
        if (selected) {
          Icon(
            imageVector = Icons.Outlined.Check,
            contentDescription = "Selected",
            tint = SsTheme.accentContent,
            modifier = Modifier.size(17.dp),
          )
        }
      }
    }
  }
}

// ---------------------------------------------------------------------------
// Empty gallery (studio welcome)
// ---------------------------------------------------------------------------

@Composable
private fun EmptyGalleryContent(
  onOpenSample: (SamplePhoto) -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier = modifier
      .fillMaxWidth()
      .verticalScroll(rememberScrollState())
      .padding(horizontal = 20.dp)
      .padding(top = 24.dp, bottom = 120.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
  ) {
    Image(
      painter = painterResource(id = R.drawable.colorcrop_intro_mark),
      contentDescription = "colorCrop",
      contentScale = ContentScale.Fit,
      modifier = Modifier.size(72.dp),
    )
    Spacer(modifier = Modifier.height(14.dp))
    Text(
      text = "colorCrop",
      style = TextStyle(
        fontSize = 26.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.5).sp,
      ),
      color = SsTheme.textPrimary,
    )
    Spacer(modifier = Modifier.height(6.dp))
    Text(
      text = "Your edits will appear here. Open a photo or video to start.",
      style = SsType.Body,
      color = SsTheme.textMuted,
      textAlign = TextAlign.Center,
    )
    Spacer(modifier = Modifier.height(26.dp))
    Text(
      text = "TRY A SAMPLE",
      style = TextStyle(
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.2.sp,
      ),
      color = SsTheme.textSub,
    )
    Spacer(modifier = Modifier.height(10.dp))
    Row(
      modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
    ) {
      SamplePhotos.ALL.forEach { sample ->
        SampleThumbCard(sample = sample, onClick = { onOpenSample(sample) })
      }
    }
  }
}

@Composable
private fun SampleThumbCard(
  sample: SamplePhoto,
  onClick: () -> Unit,
) {
  val context = androidx.compose.ui.platform.LocalContext.current
  val thumbnail by produceState<ImageBitmap?>(initialValue = null, sample.assetPath) {
    value = try {
      withContext(Dispatchers.IO) {
        ImageLoader.decodeSample(
          context = context.applicationContext,
          sample = sample,
          maxLongEdge = SsDimens.SampleThumbLongEdge,
        ).bitmap.asImageBitmap()
      }
    } catch (_: Throwable) {
      null
    }
  }
  val shape = RoundedCornerShape(SsDimens.Radius12)
  Column(
    modifier = Modifier
      .width(104.dp)
      .clip(shape)
      .background(SsTheme.surfaceCard)
      .border(1.dp, SsTheme.border, shape)
      .clickable(role = Role.Button, onClick = onClick),
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .height(72.dp)
        .background(SsTheme.panel),
      contentAlignment = Alignment.Center,
    ) {
      val bitmap = thumbnail
      if (bitmap != null) {
        Image(
          bitmap = bitmap,
          contentDescription = sample.label,
          contentScale = ContentScale.Crop,
          modifier = Modifier.fillMaxSize(),
        )
      } else {
        CircularProgressIndicator(
          modifier = Modifier.size(20.dp),
          color = SsTheme.accent,
          strokeWidth = 2.dp,
        )
      }
    }
    Text(
      text = sample.label,
      style = SsType.SampleLabel,
      color = SsTheme.textLabel,
      textAlign = TextAlign.Center,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier
        .fillMaxWidth()
        .padding(SsDimens.SampleLabelPadding),
    )
  }
}

// ---------------------------------------------------------------------------
// Long-press action sheet (Open / Duplicate / Delete)
// ---------------------------------------------------------------------------

@Composable
private fun ProjectActionSheet(
  project: ProjectSummary,
  onDismiss: () -> Unit,
  onOpen: () -> Unit,
  onDuplicate: () -> Unit,
  onDelete: () -> Unit,
) {
  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(SsTheme.scrimTools)
      .clickable(onClick = onDismiss),
    contentAlignment = Alignment.BottomCenter,
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(topStart = SsDimens.RadiusSheet, topEnd = SsDimens.RadiusSheet))
        .background(SsTheme.panel)
        .border(
          1.dp,
          SsTheme.border,
          RoundedCornerShape(topStart = SsDimens.RadiusSheet, topEnd = SsDimens.RadiusSheet),
        )
        .clickable(onClick = {})
        .navigationBarsPadding()
        .padding(top = 14.dp, bottom = 16.dp),
    ) {
      Text(
        text = project.displayName,
        style = SsType.BodyStrong,
        color = SsTheme.textPrimary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
      )
      ActionSheetRow(icon = Icons.Outlined.FolderOpen, label = "Open", tint = SsTheme.textPrimary, onClick = onOpen)
      ActionSheetRow(icon = Icons.Outlined.ContentCopy, label = "Duplicate", tint = SsTheme.textPrimary, onClick = onDuplicate)
      ActionSheetRow(icon = Icons.Outlined.Delete, label = "Delete", tint = SsTheme.danger, onClick = onDelete)
    }
  }
}

@Composable
private fun ActionSheetRow(
  icon: ImageVector,
  label: String,
  tint: Color,
  onClick: () -> Unit,
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .defaultMinSize(minHeight = 52.dp)
      .clickable(role = Role.Button, onClick = onClick)
      .padding(horizontal = 20.dp, vertical = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
    Text(text = label, style = SsType.BodyStrong, color = tint)
  }
}

// ---------------------------------------------------------------------------
// Sample chooser (overflow "Try a Sample")
// ---------------------------------------------------------------------------

@Composable
private fun SampleChooserSheet(
  onDismiss: () -> Unit,
  onPick: (SamplePhoto) -> Unit,
) {
  Box(
    modifier = Modifier
      .fillMaxSize()
      .background(SsTheme.scrimTools)
      .clickable(onClick = onDismiss),
    contentAlignment = Alignment.BottomCenter,
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(topStart = SsDimens.RadiusSheet, topEnd = SsDimens.RadiusSheet))
        .background(SsTheme.panel)
        .border(
          1.dp,
          SsTheme.border,
          RoundedCornerShape(topStart = SsDimens.RadiusSheet, topEnd = SsDimens.RadiusSheet),
        )
        .clickable(onClick = {})
        .navigationBarsPadding()
        .padding(top = 16.dp, bottom = 20.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "Try a Sample",
          style = SsType.BodyStrong,
          color = SsTheme.textPrimary,
          modifier = Modifier.weight(1f),
        )
        Box(
          modifier = Modifier
            .size(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onDismiss),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Outlined.Close,
            contentDescription = "Close",
            tint = SsTheme.iconInactive,
            modifier = Modifier.size(22.dp),
          )
        }
      }
      Spacer(modifier = Modifier.height(8.dp))
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState())
          .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        SamplePhotos.ALL.forEach { sample ->
          SampleThumbCard(sample = sample, onClick = { onPick(sample) })
        }
      }
    }
  }
}
