package dev.ghosticus.vectorlayers.desktop

import dev.ghosticus.vectorlayers.core.project.*
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Assume.assumeTrue

class AndroidCompatibilityTest {
    @Test fun editAndroidProject() {
        val root = File(System.getProperty("imgtosvg.androidProjects"))
        val inputs = root.resolve("exchange-iia").listFiles().orEmpty()
            .filter { it.resolve("project.json").isFile }
        assumeTrue(inputs.isNotEmpty())
        val temp = Files.createTempDirectory("android-import")
        try {
            val store = ProjectStore(temp)
            for (input in inputs) {
                val project = ProjectPackage.importFolder(store, input.toPath()).project
                val layer = project.state.layers.last()
                assertEquals(0x00ff00, layer.rgb)
                val edits = EditHistory(project.state)
                edits.apply(LayerEdit.Recolor(layer.id, 0x123456))
                store.save(project.copy(state = edits.current))
                val target = temp.resolve("exchange-return").resolve(project.id)
                Files.createDirectories(target.parent)
                ProjectPackage.writeFolder(store, project.id, target)
                assertEquals(0x123456, ProjectStore(target.parent).load(project.id).project.state.layers.last().rgb)
                target.toFile().copyRecursively(root.resolve("exchange-return/${project.id}"), overwrite = true)
            }
        } finally {
            temp.toFile().deleteRecursively()
        }
    }
}
