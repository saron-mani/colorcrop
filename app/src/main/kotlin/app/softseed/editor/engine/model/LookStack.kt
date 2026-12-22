package app.softseed.editor.engine.model

/** Result of selecting a Look card against the current committed stack. */
data class LookApplyResult(
    val layers: List<EditLayer>,
    val activeLookId: String?,
    val activeLookLayerIds: Set<String>,
)

/**
 * Look-card stacking rules:
 * - Selecting a different Look removes the previously active Look's layers and
 *   appends the new Look's cloned layers in one atomic history step.
 * - Selecting the already-active Look toggles it off (removes its own layers).
 * - Cloned layers always receive fresh ids so repeated application never
 *   collides with template or custom-look layer ids.
 */
object LookStack {
    fun quickLookId(name: String): String = "quick:$name"

    fun savedLookId(name: String): String = "saved:$name"

    fun select(
        currentLayers: List<EditLayer>,
        activeLookId: String?,
        activeLookLayerIds: Set<String>,
        targetLookId: String,
        templateLayers: List<EditLayer>,
    ): LookApplyResult {
        val isToggleOff = activeLookId == targetLookId
        val removeIds = if (activeLookId != null) activeLookLayerIds else emptySet()
        val kept = if (removeIds.isEmpty()) {
            cloneLayers(currentLayers)
        } else {
            cloneLayers(currentLayers.filterNot { it.id in removeIds })
        }
        if (isToggleOff || templateLayers.isEmpty()) {
            return LookApplyResult(
                layers = kept,
                activeLookId = null,
                activeLookLayerIds = emptySet(),
            )
        }
        val added = cloneLayers(templateLayers).map { it.copy(id = createLayerId()) }
        return LookApplyResult(
            layers = kept + added,
            activeLookId = targetLookId,
            activeLookLayerIds = added.mapTo(LinkedHashSet()) { it.id },
        )
    }
}
