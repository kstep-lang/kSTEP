package dev.kstep.cli

import java.io.PrintStream

// CLI output ends lines with '\n' on every platform, never with the platform's separator: the JSON reports are
// machine-readable and the text reports are pinned by golden files.

/** One `print`, so a line is written atomically. */
internal fun PrintStream.printLine(text: Any? = "") {
    print("$text\n")
}

internal fun outLine(text: Any? = "") = System.out.printLine(text)

internal fun errLine(text: Any? = "") = System.err.printLine(text)
