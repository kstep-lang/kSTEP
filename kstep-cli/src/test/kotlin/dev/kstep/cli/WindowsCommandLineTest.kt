package dev.kstep.cli

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.string.shouldContain

class WindowsCommandLineTest :
    StringSpec({
        val isWindows = System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)

        "the java.lang.foreign classes and methods resolve by reflection on this JDK" {
            WindowsCommandLine.ForeignApi()
        }

        if (isWindows) {
            "GetCommandLineW gives the command line of this process" {
                val line = WindowsCommandLine.read()
                line.shouldNotBeNull()
                line.lowercase() shouldContain "java"
            }
        }
    })
