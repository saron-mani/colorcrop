package app.colorcrop.editor.engine.model

/** Tiny layer factory shared by engine tests (keeps test files concise). */
object CompactFixtures {
    fun layer(
        tool: String,
        params: JsonMap = emptyMap(),
        id: String = createLayerId(),
        enabled: Boolean = true,
    ): EditLayer = EditLayer(id = id, tool = tool, params = params, enabled = enabled)
}
