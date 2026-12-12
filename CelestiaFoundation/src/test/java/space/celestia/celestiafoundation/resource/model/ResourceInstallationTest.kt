package space.celestia.celestiafoundation.resource.model

import android.content.SharedPreferences
import kotlinx.coroutines.CancellationException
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
import java.nio.file.Files

class ResourceInstallationTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()
    private val preferences = HookPreferences()
    private val sameFile: (File, File) -> Boolean = { first, second ->
        Files.isSameFile(first.toPath(), second.toPath())
    }

    @Test
    fun updatesPreserveGeneratedPathsButUninstallRemovesThem() {
        for (type in listOf("script", "hook")) {
            val parent = temporaryFolder.newFolder(type)
            val destination = writeHook(parent, "A")
            File(destination, "settings.json").writeText("user settings")
            File(destination, "generated/cache").apply { parentFile!!.mkdirs() }.writeText("cache")
            File(destination, "obsolete.lua").writeText("old")
            val staging = temporaryFolder.newFolder("$type-staging")
            File(staging, "main.lua").writeText("new")
            val item = Json.decodeFromString<ResourceItem>(
                """{"id":"A","name":"Script","type":"$type","item":"unused","preservedPaths":["generated/cache","settings.json","generated","missing"]}"""
            )
            File(staging, "description.json").writeText(Json.encodeToString(item))
            val manager = ResourceManager(preferences).apply {
                scriptDirectory = parent.path
                hookDirectories = listOf(parent.path)
            }

            manager.commitInstallation(item, staging, destination, sameFile)

            assertEquals("user settings", File(destination, "settings.json").readText())
            assertEquals("cache", File(destination, "generated/cache").readText())
            assertEquals("new", File(destination, "main.lua").readText())
            assertFalse(File(destination, "obsolete.lua").exists())
            assertFalse(File(destination, "missing").exists())
            assertTrue(Json.decodeFromString<ResourceItem>(
                File(destination, "description.json").readText()
            ).preservedPaths!!.contains("settings.json"))
            assertTrue(manager.uninstall(item))
            assertFalse(destination.exists())
        }
    }

    @Test
    fun invalidOrConflictingPreservedPathsLeaveInstalledDataUntouched() {
        val destination = temporaryFolder.newFolder("installed")
        val staging = temporaryFolder.newFolder("staged")
        File(destination, "settings.json").writeText("user settings")
        File(staging, "settings.json").writeText("packaged")
        for (path in listOf(
            "", ".", "..", "../outside", "/absolute", "generated/../settings.json",
            "generated//cache", "generated/", "generated\\cache", "C:/file",
            "generated./cache", "generated /cache", "settings.json"
        )) {
            assertThrows(IOException::class.java) {
                preserveResourcePaths(listOf(path), destination, staging, sameFile)
            }
            assertEquals("user settings", File(destination, "settings.json").readText())
            assertEquals("packaged", File(staging, "settings.json").readText())
        }
    }

    @Test
    fun omittedPreservedPathsStillRemoveOldFilesDuringUpdates() {
        val parent = temporaryFolder.newFolder("scripts")
        val destination = File(parent, "A").apply { mkdir() }
        File(destination, "settings.json").writeText("old")
        val staging = temporaryFolder.newFolder("staging")
        File(staging, "main.lua").writeText("new")
        ResourceManager(preferences).commitInstallation(
            ResourceItem("A", "Script", "script", "unused"), staging, destination
        )
        assertFalse(File(destination, "settings.json").exists())
        assertTrue(File(destination, "main.lua").exists())
    }

    @Test
    fun cancellingPreservationInterruptsCopyAndLeavesInstalledFilesUntouched() {
        val installed = temporaryFolder.newFolder("installed")
        val staging = temporaryFolder.newFolder("staged")
        val contents = ByteArray(64 * 1024) { 42 }
        File(installed, "cache").writeBytes(contents)
        val item = ResourceItem("A", "Script", "script", "unused", preservedPaths = listOf("cache"))
        var checks = 0

        assertThrows(CancellationException::class.java) {
            ResourceManager(preferences).commitInstallation(item, staging, installed, sameFile) {
                if (++checks == 4) throw CancellationException("Cancelled during preservation")
            }
        }

        assertTrue(File(installed, "cache").readBytes().contentEquals(contents))
        assertTrue(File(staging, "cache").length() < contents.size)
        assertTrue(staging.isDirectory)
    }

    @Test
    fun preservesCaseAliasesWithoutDroppingDistinctCaseSensitivePaths() {
        val installed = temporaryFolder.newFolder("installed")
        val staging = temporaryFolder.newFolder("staged")
        File(installed, "Settings.json").writeText("upper")
        File(installed, "settings.json").writeText("lower")
        File(installed, "Generated/cache").apply { parentFile!!.mkdirs() }.writeText("upper cache")
        File(installed, "generated/cache").apply { parentFile!!.mkdirs() }.writeText("lower cache")
        val paths = listOf("Generated", "generated/cache", "Settings.json", "settings.json")

        preserveResourcePaths(paths, installed, staging, sameFile)

        for (path in listOf("Generated/cache", "generated/cache", "Settings.json", "settings.json")) {
            assertEquals(File(installed, path).readText(), File(staging, path).readText())
        }
    }

    @Test
    fun destinationAliasesCannotDiscardDistinctSourceFiles() {
        val installed = temporaryFolder.newFolder("installed")
        val staging = temporaryFolder.newFolder("staged")
        File(installed, "first").writeText("first")
        File(installed, "second").writeText("second")
        File(staging, "second").writeText("existing")

        assertThrows(IOException::class.java) {
            preserveResourcePaths(listOf("first", "second"), installed, staging, sameFile = { first, second ->
                if (first.parentFile == staging && second.parentFile == staging) true
                else Files.isSameFile(first.toPath(), second.toPath())
            })
        }

        assertEquals("first", File(installed, "first").readText())
        assertEquals("second", File(installed, "second").readText())
    }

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
        val manager = ResourceManager(preferences).apply {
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
        val manager = ResourceManager(preferences).apply { hookDirectories = listOf(first.path, second.path) }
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
        val manager = ResourceManager(preferences).apply {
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
        val manager = ResourceManager(preferences).apply { hookDirectories = listOf(first.path, second.path) }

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
        val manager = ResourceManager(preferences).apply { hookDirectories = listOf(root.path) }

        assertEquals(emptyList<String>(), manager.installedLuaHooks())
    }

    @Test
    fun disablingHookPersistsWithoutUninstallingOrFallingBackToLegacyCopy() {
        val hooks = temporaryFolder.newFolder("hooks")
        val extras = temporaryFolder.newFolder("extras")
        val current = writeHook(hooks, "A")
        writeHook(extras, "A", "legacy.lua")
        val other = writeHook(hooks, "B")
        fun manager() = ResourceManager(preferences).apply {
            hookDirectories = listOf(hooks.path)
            addonDirectory = extras.path
        }
        val manager = manager()
        val item = ResourceItem("A", "Hook", "hook", "unused")

        assertTrue(manager.isHookEnabled("A"))
        manager.setHookEnabled("A", false)

        assertEquals(listOf(File(other, "main.lua").absolutePath), manager.installedLuaHooks())
        assertTrue(manager.isInstalled(item))
        assertEquals(current, manager.contextDirectory(item))
        val relaunched = manager()
        assertFalse(relaunched.isHookEnabled("A"))
        assertEquals(manager.installedLuaHooks(), relaunched.installedLuaHooks())
        relaunched.setHookEnabled("A", true)
        assertEquals(
            listOf(File(current, "main.lua").absolutePath, File(other, "main.lua").absolutePath),
            relaunched.installedLuaHooks()
        )
    }

    @Test
    fun freshHookInstallationDefaultsOffAndUpdatesPreserveChoice() {
        val hooks = temporaryFolder.newFolder("hooks")
        val staging = temporaryFolder.newFolder("staging")
        val manager = ResourceManager(preferences).apply { hookDirectories = listOf(hooks.path) }
        val item = ResourceItem("A", "Hook", "hook", "unused")
        val destination = File(hooks, item.id)

        manager.commitInstallation(item, writeHook(staging, "A"), destination)

        assertTrue(manager.isInstalled(item))
        assertFalse(manager.isHookEnabled("A"))
        assertEquals(emptyList<String>(), manager.installedLuaHooks())
        manager.commitInstallation(item, writeHook(staging, "A", "updated.lua"), destination)
        assertFalse(manager.isHookEnabled("A"))
        manager.setHookEnabled("A", true)
        manager.commitInstallation(item, writeHook(staging, "A", "enabled-update.lua"), destination)
        assertTrue(manager.isHookEnabled("A"))
        assertEquals(listOf(File(destination, "enabled-update.lua").absolutePath), manager.installedLuaHooks())
    }

    @Test
    fun updatingExistingHookWithoutPreferenceKeepsItEnabled() {
        val extras = temporaryFolder.newFolder("extras")
        val staging = temporaryFolder.newFolder("staging")
        val destination = writeHook(extras, "A")
        val manager = ResourceManager(preferences).apply { addonDirectory = extras.path }

        manager.commitInstallation(
            ResourceItem("A", "Hook", "hook", "unused"),
            writeHook(staging, "A", "updated.lua"),
            destination
        )

        assertTrue(manager.isHookEnabled("A"))
        assertEquals(listOf(File(destination, "updated.lua").absolutePath), manager.installedLuaHooks())
    }

    @Test
    fun failedHookUpdatePreservesEnabledAndDisabledSettings() {
        val hooks = temporaryFolder.newFolder("hooks")
        val destination = writeHook(hooks, "A")
        val manager = ResourceManager(preferences).apply { hookDirectories = listOf(hooks.path) }
        val item = ResourceItem("A", "Hook", "hook", "unused")
        val originalDescription = File(destination, "description.json").readText()

        for (enabled in listOf(false, true)) {
            manager.setHookEnabled("A", enabled)
            assertThrows(IOException::class.java) {
                manager.commitInstallation(item, File(temporaryFolder.root, "missing-staging"), destination)
            }
            assertEquals(enabled, manager.isHookEnabled("A"))
            assertTrue(manager.isInstalled(item))
            assertEquals(originalDescription, File(destination, "description.json").readText())
        }
    }

    @Test
    fun togglingHookPreservesOtherHooksAndAdditionalConfiguration() {
        preferences.edit().putString(
            "installedHooks",
            """{"A":{"enabled":true,"futureSetting":{"value":42}},"B":{"enabled":false}}"""
        ).apply()
        val manager = ResourceManager(preferences)

        manager.setHookEnabled("A", false)

        assertEquals(
            Json.parseToJsonElement("""{"A":{"enabled":false,"futureSetting":{"value":42}},"B":{"enabled":false}}"""),
            Json.parseToJsonElement(preferences.getString("installedHooks", null)!!)
        )
        manager.setHookEnabled("A", true)
        assertTrue(manager.isHookEnabled("A"))
        assertFalse(manager.isHookEnabled("B"))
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

    private class HookPreferences : SharedPreferences {
        private val values = mutableMapOf<String, String?>()

        override fun getAll(): Map<String, *> = values.toMap()
        override fun contains(key: String) = values.containsKey(key)
        override fun getBoolean(key: String, defValue: Boolean): Boolean = error("Not used")
        override fun getString(key: String?, defValue: String?): String? = values[key] ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = error("Not used")
        override fun getInt(key: String?, defValue: Int): Int = error("Not used")
        override fun getLong(key: String?, defValue: Long): Long = error("Not used")
        override fun getFloat(key: String?, defValue: Float): Float = error("Not used")
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, String?>()
            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = error("Not used")
            override fun apply() { values.putAll(pending) }
            override fun commit(): Boolean { apply(); return true }
            override fun putString(key: String, value: String?): SharedPreferences.Editor = apply { pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = error("Not used")
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = error("Not used")
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = error("Not used")
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = error("Not used")
            override fun remove(key: String?): SharedPreferences.Editor = error("Not used")
            override fun clear(): SharedPreferences.Editor = error("Not used")
        }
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
