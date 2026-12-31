package app.colorcrop.editor.engine.model

import java.io.File

object TestFixtures {
    fun toolsJsonText(): String {
        val candidates = listOf(
            File("src/main/assets/tools.json"),
            File("app/src/main/assets/tools.json"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("tools.json not found from ${File(".").absolutePath}")
        return file.readText()
    }

    fun catalog(): ToolCatalog = ToolCatalog.parse(toolsJsonText())
}
