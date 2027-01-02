package dev.kstep.desktop.ai.settings

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermissions

private val isWindows = System.getProperty("os.name").startsWith("Windows")

/** The settings file is owner-only after every save (ADR-0246). */
class SettingsStorePrivateTest :
    StringSpec({
        "a saved settings file is the only file and can be loaded again" {
            val base = Files.createTempDirectory("kstep-ai-settings").toRealPath()
            try {
                val dir = base.resolve("config")
                val store = SettingsStore(dir)
                store.save(AiSettings(modelId = "m"))
                store.load().modelId shouldBe "m"
                Files.list(dir).use { s -> s.map { it.fileName.toString() }.toList() } shouldBe
                    listOf(SettingsStore.FILE_NAME)
                if (!isWindows) {
                    val file = dir.resolve(SettingsStore.FILE_NAME)
                    PosixFilePermissions.toString(Files.getPosixFilePermissions(file)) shouldBe "rw-------"
                }
            } finally {
                base.toFile().deleteRecursively()
            }
        }

        if (isWindows) {
            "Windows: a foreign entry is gone after the next save" {
                val base = Files.createTempDirectory(Path.of(System.getProperty("user.home")), "kstep-ai-acl-")
                try {
                    val store = SettingsStore(base.resolve("config"))
                    store.save(AiSettings())
                    val file = base.resolve("config").resolve(SettingsStore.FILE_NAME)
                    val view = Files.getFileAttributeView(file, AclFileAttributeView::class.java)
                    view.acl =
                        view.acl +
                        AclEntry
                            .newBuilder()
                            .setType(AclEntryType.ALLOW)
                            .setPrincipal(
                                file.fileSystem.userPrincipalLookupService.lookupPrincipalByGroupName("Everyone"),
                            ).setPermissions(AclEntryPermission.READ_DATA)
                            .build()
                    store.save(AiSettings())
                    val entry = view.acl.single()
                    entry.type() shouldBe AclEntryType.ALLOW
                    entry.principal() shouldBe Files.getOwner(file)
                } finally {
                    base.toFile().deleteRecursively()
                }
            }
        }
    })
