package space.celestia.celestiafoundation.resource.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class ResourceInstallationTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun discoversHookEntryPointsInIdOrderAcrossDirectories() {
        val first = temporaryFolder.newFolder("hooks-first")
        val second = temporaryFolder.newFolder("hooks-second")
        val later = File(first, "B").apply { mkdir() }
        val earlier = File(second, "A").apply { mkdir() }
        File(later, "description.json").writeText(
            """{"id":"B","name":"First by name","type":"hook","item":"unused","mainScriptName":"main.lua"}"""
        )
        File(earlier, "description.json").writeText(
            """{"id":"A","name":"Last by name","type":"hook","item":"unused","mainScriptName":"modules/hook.lua"}"""
        )
        val manager = ResourceManager().apply { hookDirectories = listOf(first.path, second.path) }

        assertEquals(
            listOf(File(earlier, "modules/hook.lua").absolutePath, File(later, "main.lua").absolutePath),
            manager.installedLuaHooks()
        )
        assertEquals(earlier, manager.contextDirectory(ResourceItem("A", "Hook", "hook", "unused")))
    }

    @Test
    fun ignoresOtherTypesAndMismatchedHookMetadata() {
        val root = temporaryFolder.newFolder("hooks")
        val script = File(root, "script").apply { mkdir() }
        val mismatched = File(root, "mismatched").apply { mkdir() }
        File(script, "description.json").writeText(
            """{"id":"script","name":"Script","type":"script","item":"unused","mainScriptName":"main.lua"}"""
        )
        File(mismatched, "description.json").writeText(
            """{"id":"other","name":"Hook","type":"hook","item":"unused","mainScriptName":"main.lua"}"""
        )
        val manager = ResourceManager().apply { hookDirectories = listOf(root.path) }

        assertEquals(emptyList<String>(), manager.installedLuaHooks())
    }

    @Test
    fun installsStagedFiles() {
        val staging = temporaryFolder.newFolder("staging")
        File(staging, "description.json").writeText("metadata")
        val destination = File(temporaryFolder.root, "addon")

        commitResourceInstallation(staging, destination)

        assertEquals("metadata", File(destination, "description.json").readText())
        assertFalse(staging.exists())
    }

    @Test
    fun replacesOldFilesWithoutLeavingObsoleteContent() {
        val destination = temporaryFolder.newFolder("addon")
        File(destination, "old.txt").writeText("old")
        val staging = temporaryFolder.newFolder("staging")
        File(staging, "new.txt").writeText("new")

        commitResourceInstallation(staging, destination)

        assertEquals("new", File(destination, "new.txt").readText())
        assertFalse(File(destination, "old.txt").exists())
        assertEquals(listOf("addon"), temporaryFolder.root.list()?.toList())
    }

    @Test
    fun restoresExistingInstallationWhenCommitFails() {
        val destination = temporaryFolder.newFolder("addon")
        File(destination, "old.txt").writeText("old")
        val missingStaging = File(temporaryFolder.root, "missing")

        assertThrows(IOException::class.java) {
            commitResourceInstallation(missingStaging, destination)
        }

        assertEquals("old", File(destination, "old.txt").readText())
        assertEquals(listOf("addon"), temporaryFolder.root.list()?.toList())
    }
}
