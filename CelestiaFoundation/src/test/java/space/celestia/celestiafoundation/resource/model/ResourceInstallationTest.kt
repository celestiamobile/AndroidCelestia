package space.celestia.celestiafoundation.resource.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class ResourceInstallationTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun respectsOptionalApiVersionBoundsFromItemMetadata() {
        fun item(bounds: String = "") = Json.decodeFromString<ResourceItem>(
            """{"id":"A","name":"Hook","item":"unused"$bounds}"""
        )

        assertTrue(item().supportsApiVersion(261200))
        assertFalse(item(""","minVersion":261201""").supportsApiVersion(261200))
        assertFalse(item(""","maxVersion":261199""").supportsApiVersion(261200))
        val bounded = item(""","minVersion":261103,"maxVersion":261200""")
        assertTrue(bounded.supportsApiVersion(261103))
        assertTrue(bounded.supportsApiVersion(261200))
        assertFalse(bounded.supportsApiVersion(261201))
    }

    private fun writeHook(parent: File, id: String, mainScriptName: String = "main.lua"): File {
        val folder = File(parent, id).apply { mkdir() }
        File(folder, "description.json").writeText(
            """{"id":"$id","name":"Hook $id","type":"hook","item":"unused","mainScriptName":"$mainScriptName"}"""
        )
        return folder
    }

    @Test
    fun loadsLegacyHooksFromBothAddonDirectories() {
        val hooks = temporaryFolder.newFolder("hooks")
        val first = temporaryFolder.newFolder("extras-first")
        val second = temporaryFolder.newFolder("extras-second")
        val later = writeHook(first, "B")
        val earlier = writeHook(second, "A", "modules/hook.lua")
        val manager = ResourceManager().apply {
            addonDirectory = first.path
            hookDirectories = listOf(hooks.path)
            legacyHookDirectories = listOf(first.path, second.path)
        }
        val item = ResourceItem("A", "Hook", "hook", "unused")

        assertEquals(
            listOf(File(earlier, "modules/hook.lua").absolutePath, File(later, "main.lua").absolutePath),
            manager.installedLuaHooks()
        )
        assertEquals(earlier, manager.contextDirectory(item))
        assertTrue(manager.isInstalled(item))
    }

    @Test
    fun invalidPrimaryCopyDoesNotShadowValidatedSecondaryHook() {
        val first = temporaryFolder.newFolder("hooks-first")
        val second = temporaryFolder.newFolder("hooks-second")
        val invalid = File(first, "A").apply { mkdir() }
        File(invalid, "description.json").writeText(
            """{"id":"wrong","name":"Wrong item","type":"hook","item":"unused","mainScriptName":"wrong.lua"}"""
        )
        val valid = writeHook(second, "A")
        val manager = ResourceManager().apply { hookDirectories = listOf(first.path, second.path) }
        val item = ResourceItem("A", "Hook", "hook", "unused")

        assertEquals(listOf(File(valid, "main.lua").absolutePath), manager.installedLuaHooks())
        assertEquals(valid, manager.contextDirectory(item))
        assertTrue(manager.uninstall(item))
        assertFalse(valid.exists())
        assertTrue(invalid.exists())
        assertFalse(manager.isInstalled(item))
    }

    @Test
    fun prefersNewHookCopyAndUninstallsBothRecognizedCopies() {
        val hooks = temporaryFolder.newFolder("hooks")
        val extras = temporaryFolder.newFolder("extras")
        val current = writeHook(hooks, "A", "current.lua")
        val legacy = writeHook(extras, "A", "legacy.lua")
        val manager = ResourceManager().apply {
            addonDirectory = extras.path
            hookDirectories = listOf(hooks.path)
        }
        val item = ResourceItem("A", "Hook", "hook", "unused")

        assertEquals(listOf(File(current, "current.lua").absolutePath), manager.installedLuaHooks())
        assertEquals(current, manager.contextDirectory(item))
        assertTrue(manager.uninstall(item))
        assertFalse(current.exists())
        assertFalse(legacy.exists())
        assertEquals(emptyList<String>(), manager.installedLuaHooks())
    }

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
