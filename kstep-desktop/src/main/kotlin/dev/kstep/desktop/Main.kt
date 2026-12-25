package dev.kstep.desktop

import dev.kstep.desktop.ai.AiLogging
import dev.kstep.desktop.mcp.McpHttpDefaults
import dev.kstep.desktop.mcp.McpShutdown
import dev.kstep.desktop.ui.runDesktopApp

/**
 * Entry point of kSTEP Desktop (ADR-0051): a live preview of a `*.kstep.kts` script. Start with
 * `./gradlew :kstep-desktop:run --args="<script>"`; the optional first argument is a script, a Markdown note or a folder to open (judged like a dropped path, ADR-0083). All UI code
 * lives in the `ui` package.
 */
fun main(args: Array<String>) {
    // Before the first logger exists: slf4j-simple reads its levels once (ADR-0056, ADR-0195).
    AiLogging.quiet()
    // The JDK HTTP server reads its limits once, when its class loads (ADR-0095).
    McpHttpDefaults.apply()
    try {
        runDesktopApp(args)
    } finally {
        // the JDK's dispatcher thread is not a daemon: a server left running would keep the JVM alive
        McpShutdown.stopAll()
    }
}
