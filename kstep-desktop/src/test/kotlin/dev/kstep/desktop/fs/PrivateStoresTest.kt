package dev.kstep.desktop.fs

import dev.kstep.core.io.OwnerOnlyAcl
import dev.kstep.desktop.TestPlatform
import dev.kstep.desktop.convert.ConvertPreferences
import dev.kstep.desktop.convert.ConvertPreferencesStore
import dev.kstep.desktop.export.ExportPreferences
import dev.kstep.desktop.export.ExportPreferencesStore
import dev.kstep.desktop.mcp.McpPreferencesStore
import dev.kstep.desktop.mcp.McpSettings
import dev.kstep.desktop.okf.BlockSessionFile
import dev.kstep.desktop.recent.PromptHistory
import dev.kstep.desktop.recent.PromptHistoryStore
import dev.kstep.desktop.recent.RecentFilesStore
import dev.kstep.desktop.recent.RecentList
import dev.kstep.desktop.run.LiveRunController
import dev.kstep.desktop.settings.LayoutPreferences
import dev.kstep.desktop.settings.LayoutPreferencesStore
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

/** Every store of the desktop writes through the shared owner-only helper (ADR-0246). */
class PrivateStoresTest :
    StringSpec({
        val stores: Map<String, Pair<String, (Path) -> Unit>> =
            mapOf(
                "layout" to
                    (
                        LayoutPreferencesStore.FILE_NAME to
                            { dir -> LayoutPreferencesStore(dir).save(LayoutPreferences()) }
                    ),
                "recent files" to
                    (RecentFilesStore.FILE_NAME to { dir -> RecentFilesStore(dir).save(RecentList.empty()) }),
                "prompt history" to
                    (
                        PromptHistoryStore.FILE_NAME to
                            { dir -> PromptHistoryStore(dir).save(PromptHistory.of(listOf("a"))) }
                    ),
                "export" to
                    (
                        ExportPreferencesStore.FILE_NAME to
                            { dir -> ExportPreferencesStore(dir).save(ExportPreferences()) }
                    ),
                "convert" to
                    (
                        ConvertPreferencesStore.FILE_NAME to
                            { dir -> ConvertPreferencesStore(dir).save(ConvertPreferences()) }
                    ),
                "mcp preferences" to
                    (McpPreferencesStore.FILE_NAME to { dir -> McpPreferencesStore(dir).save(McpSettings()) }),
            )

        stores.forEach { (name, store) ->
            val (fileName, save) = store

            "the $name file is private after every save" {
                val base =
                    if (TestPlatform.ownerOnlyAcl) {
                        AclTestSupport.inheritedBase()
                    } else {
                        Files.createTempDirectory("kstep-store").toRealPath()
                    }
                try {
                    val dir = base.resolve("config")
                    val file = dir.resolve(fileName)
                    save(dir)
                    if (TestPlatform.ownerOnlyAcl) {
                        val owner = OwnerOnlyAcl.ownerOf(file)
                        OwnerOnlyAcl.isOwnerOnly(file, owner) shouldBe true
                        AclTestSupport.addForeignEntry(file, owner)
                        save(dir)
                        OwnerOnlyAcl.isOwnerOnly(file, owner) shouldBe true
                        AclTestSupport.entries(file) shouldBe 1
                    } else {
                        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-rw-rw-"))
                        save(dir)
                        PosixFilePermissions.toString(Files.getPosixFilePermissions(file)) shouldBe "rw-------"
                    }
                    AclTestSupport.names(dir) shouldBe listOf(fileName)
                } finally {
                    base.toFile().deleteRecursively()
                }
            }
        }

        "the block script and its folder are private while it is used" {
            val base = Files.createTempDirectory("kstep-block").toRealPath()
            try {
                val dir = LiveRunController.createSessionDir(base)
                BlockSessionFile.withBlockFile(dir, 1, "val x = 1\n") { file ->
                    Files.readString(file) shouldBe "val x = 1\n"
                    if (TestPlatform.ownerOnlyAcl) {
                        OwnerOnlyAcl.isOwnerOnly(file, OwnerOnlyAcl.ownerOf(file)) shouldBe true
                        AclTestSupport.entries(file) shouldBe 1
                    } else {
                        PosixFilePermissions.toString(Files.getPosixFilePermissions(file)) shouldBe "rw-------"
                    }
                }
                AclTestSupport.names(dir) shouldBe emptyList()
            } finally {
                base.toFile().deleteRecursively()
            }
        }
    })
