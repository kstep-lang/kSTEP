package dev.kstep.desktop.menu

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

private val logger = KotlinLogging.logger {}

/** The entries of the Help menu (ADR-0076). */
enum class HelpAction(
    val label: String,
) {
    DOCUMENTATION("Documentation…"),
    SHORTCUTS("Keyboard Shortcuts"),
    ABOUT("About kSTEP Desktop"),
}

/**
 * The entries of the Help menu in order. About stands here on every system, as the last entry; on macOS the system
 * application menu offers a second entry that opens the same dialog (D3d-3, ADR-0076 update).
 */
@Suppress("UNUSED_PARAMETER")
fun helpMenuEntries(os: MenuOs): List<HelpAction> = HelpAction.entries

/** The fixed address of the user documentation; never built from user input. */
const val DOCUMENTATION_URL = "https://github.com/kstep-lang/kSTEP/blob/master/docs/usage.adoc"

/** Opens an address in the browser; false if that is not possible. May block, so never call it on the UI thread. */
fun interface UrlOpener {
    fun open(url: String): Boolean
}

/** The notice after "Documentation…", or null if the browser opened. */
fun documentationFeedback(
    opened: Boolean,
    copied: Boolean,
): String? {
    if (opened) return null
    val suffix = if (copied) " (copied to clipboard)" else ""
    return "Could not open a browser. Documentation: $DOCUMENTATION_URL$suffix"
}

/**
 * Opens the documentation. [opener] runs on [io] (Desktop.browse can hang on Linux); [copy] puts the address on the
 * clipboard only if the browser did not open, in the caller's context. Returns the notice to show, or null.
 */
suspend fun openDocumentation(
    opener: UrlOpener,
    copy: suspend (String) -> Boolean,
    io: CoroutineContext = Dispatchers.IO,
): String? {
    val opened =
        withContext(io) {
            try {
                opener.open(DOCUMENTATION_URL)
            } catch (
                @Suppress("TooGenericExceptionCaught") e: Exception,
            ) {
                logger.warn(e) { "Could not open the documentation in the browser." }
                false
            }
        }
    return documentationFeedback(opened, copied = !opened && copy(DOCUMENTATION_URL))
}

/** The Help entries are always available. */
@Suppress("UNUSED_PARAMETER")
fun stateOf(
    action: HelpAction,
    ctx: MenuContext,
): ActionState = ActionState(true, null)

/** The fixed links of the About dialog (ADR-0076); never built from user input. */
enum class AboutLink(
    val label: String,
    val url: String,
) {
    WEBSITE("kstep.dev", "https://kstep.dev"),
    LICENSE("Apache License 2.0", "https://www.apache.org/licenses/LICENSE-2.0"),
}

/** One "label: value" line of the About dialog. */
data class AboutRow(
    val label: String,
    val value: String,
)

/** What the About dialog shows. There is no build date: the build does not record one (ADR-0076). */
data class AboutInfo(
    val name: String,
    val description: String,
    val note: String,
    val copyright: String,
    val rows: List<AboutRow>,
    val links: List<AboutLink> = AboutLink.entries,
) {
    companion object {
        fun of(
            version: String,
            javaVersion: String? = System.getProperty("java.version"),
            javaVendor: String? = System.getProperty("java.vendor"),
        ): AboutInfo =
            AboutInfo(
                name = "kSTEP Desktop",
                description = "Type-safe Kotlin DSL for the STEP standard (ISO 10303).",
                note = "Unpublished development tool",
                copyright = "© 2026 Irakli Betchvaia",
                rows =
                    listOf(
                        AboutRow("Version", version),
                        AboutRow("Java", javaDescription(javaVersion, javaVendor) ?: "unknown"),
                    ),
            )

        /** "21.0.5 (Eclipse Adoptium)", only the version without a vendor, null without a version. */
        fun javaDescription(
            version: String?,
            vendor: String?,
        ): String? {
            if (version.isNullOrBlank()) return null
            return if (vendor.isNullOrBlank()) version else "$version ($vendor)"
        }

        /** The text of "Copy version info": the name, then one "Label: value" line per row. */
        fun clipboardText(
            name: String,
            rows: List<AboutRow>,
        ): String = (listOf(name) + rows.map { "${it.label}: ${it.value}" }).joinToString("\n")
    }
}

private const val SHORTCUTS_MIN_HEIGHT_DP = 160f
private const val SHORTCUTS_MAX_HEIGHT_DP = 480f
private const val SHORTCUTS_WINDOW_MARGIN_DP = 200f

/** The maximum height of the shortcut list for a window of [windowHeightDp]: window height minus 200, within 160..480. */
fun shortcutsMaxHeightDp(windowHeightDp: Float): Float =
    (windowHeightDp - SHORTCUTS_WINDOW_MARGIN_DP).coerceIn(SHORTCUTS_MIN_HEIGHT_DP, SHORTCUTS_MAX_HEIGHT_DP)

/** The keys of one row as the dialog shows them: alternatives are separated by " / ". */
fun keysText(row: ShortcutRow): String = row.keys.joinToString(" / ")

/** One line of the shortcut overview: the label as in the menu, and the keys (more than one if there is an alias). */
data class ShortcutRow(
    val group: String,
    val label: String,
    val keys: List<String>,
)

data class ShortcutGroup(
    val title: String,
    val rows: List<ShortcutRow>,
    val footnote: String?,
)

private const val SINGLE_KEY_NOTE =
    "Single keys work only when no text field (script editor, search, AI prompt, dialog fields) has focus. " +
        "The keys 0 to 3 turn the model only; zoom and pan stay."

/**
 * The shortcut overview, built from the menu model so it can never drift from the real keys (ADR-0076). Entries without
 * a key and without a single-key hint (Quit, Close Workspace) have no row.
 */
fun shortcutOverview(os: MenuOs): List<ShortcutGroup> {
    val file =
        FileAction.entries.mapNotNull { a ->
            a.shortcut?.let { ShortcutRow("File", a.label, listOf(it.display(os))) }
        }
    val edit =
        EditAction.entries.mapNotNull { a ->
            shortcutOf(a, os)?.let { sc ->
                val keys =
                    if (a == EditAction.REDO) {
                        listOf(sc.display(os), shortcutOf(EditorShortcut.REDO_ALTERNATE, os).display(os))
                    } else {
                        listOf(sc.display(os))
                    }
                ShortcutRow("Edit", a.label, keys)
            }
        }
    // The AI Panel entry lives in the AI menu (ADR-0153), so its row does too.
    val view =
        ViewAction.entries.filter { it != ViewAction.AI_PANEL }.mapNotNull { a ->
            val key = shortcutOf(a, os)?.display(os) ?: a.keyHint?.hintText(os)
            key?.let { ShortcutRow("View", a.label, listOf(it)) }
        }
    val ai =
        listOfNotNull(
            shortcutOf(ViewAction.AI_PANEL, os)?.let {
                ShortcutRow("AI", ViewAction.AI_PANEL.label, listOf(it.display(os)))
            },
        )
    val editor =
        listOf(EditorShortcut.FIND_NEXT, EditorShortcut.FIND_PREVIOUS).map {
            ShortcutRow("Editor", it.label, listOf(shortcutOf(it, os).display(os)))
        }
    return listOf(
        ShortcutGroup("File", file, null),
        ShortcutGroup("Edit", edit, null),
        ShortcutGroup("View", view, SINGLE_KEY_NOTE),
        ShortcutGroup("AI", ai, null),
        ShortcutGroup("Editor", editor, null),
    )
}

/** A key without the primary key and without Alt: only then is it a plain single-key command (not a mnemonic). */
fun isPlainKey(
    command: Boolean,
    alt: Boolean,
): Boolean = !command && !alt
