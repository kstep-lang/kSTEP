package dev.kstep.desktop.menu

import dev.kstep.desktop.pick.SectionMode
import dev.kstep.desktop.pick.SectionViewExport
import dev.kstep.desktop.recent.RecentEntry
import dev.kstep.desktop.recent.RecentList
import dev.kstep.desktop.recent.RecentMessages
import java.util.Locale

/** The operating system as far as the menu bar cares: where the primary key is Cmd and where Quit lives (ADR-0072). */
enum class MenuOs {
    MAC,
    WINDOWS,
    LINUX,
    ;

    companion object {
        fun current(osName: String = System.getProperty("os.name").orEmpty()): MenuOs {
            val name = osName.lowercase(Locale.ROOT)
            return when {
                name.contains("mac") -> MAC
                name.contains("win") -> WINDOWS
                else -> LINUX
            }
        }
    }
}

/** The key of a menu shortcut: a letter or one of the arrow keys. */
sealed interface ShortcutKey {
    data class Letter(
        val c: Char,
    ) : ShortcutKey {
        init {
            require(c in 'A'..'Z') { "a shortcut letter is A-Z" }
        }
    }

    data object Up : ShortcutKey

    data object Down : ShortcutKey
}

/** A key with the primary key (Cmd on macOS, Ctrl elsewhere) and optionally Shift and Alt (Option on macOS). */
data class Shortcut(
    val key: ShortcutKey,
    val shift: Boolean = false,
    val alt: Boolean = false,
) {
    fun display(os: MenuOs): String {
        val name =
            when (key) {
                is ShortcutKey.Letter -> key.c.toString()
                ShortcutKey.Up -> if (os == MenuOs.MAC) "↑" else "Up"
                ShortcutKey.Down -> if (os == MenuOs.MAC) "↓" else "Down"
            }
        return if (os == MenuOs.MAC) {
            (if (shift) "⇧" else "") + (if (alt) "⌥" else "") + "⌘" + name
        } else {
            "Ctrl+" + (if (shift) "Shift+" else "") + (if (alt) "Alt+" else "") + name
        }
    }
}

private fun letter(c: Char) = ShortcutKey.Letter(c)

/** The entries of the File menu. */
enum class FileAction(
    val label: String,
    val shortcut: Shortcut?,
) {
    NEW("New…", Shortcut(letter('N'))),
    OPEN("Open…", Shortcut(letter('O'))),
    OPEN_FOLDER("Open Folder…", Shortcut(letter('O'), shift = true)),
    CLOSE_WORKSPACE("Close Workspace", null),
    SAVE("Save", Shortcut(letter('S'))),
    SAVE_AS("Save As…", Shortcut(letter('S'), shift = true)),
    EXPORT("Export…", Shortcut(letter('E'))),
    EXPORT_SECTION_VIEW("Export Section View (STEP AP242)…", null),
    CONVERT("Convert…", null),
    QUIT("Quit", null),
    OPEN_FEATURE_HISTORY("Open Feature History…", null),
}

/** The entries of the AI menu that are not a View entry (ADR-0153). */
enum class AiAction(
    val label: String,
) {
    PROVIDER_SETTINGS("AI Provider Settings…"),
    CLEAR_HISTORY("Clear Prompt History"),
}

/** The entries of the Edit menu (ADR-0074, ADR-0075). */
enum class EditAction(
    val label: String,
) {
    UNDO("Undo"),
    REDO("Redo"),
    CUT("Cut"),
    COPY("Copy"),
    PASTE("Paste"),
    SELECT_ALL("Select All"),
    FIND("Find…"),
    REPLACE("Replace…"),
    GO_TO_LINE("Go to Line…"),
}

/** The single key a View entry answers to while the viewer has the focus; shown in the menu text, never registered. */
data class KeyHint(
    val letter: Char,
    val shift: Boolean,
) {
    fun hintText(os: MenuOs): String =
        if (shift) {
            (if (os == MenuOs.MAC) "⇧" else "Shift+") + letter
        } else {
            letter.toString()
        }
}

/** The entries of the View menu (ADR-0074). */
enum class ViewAction(
    val label: String,
    val keyHint: KeyHint?,
) {
    RUN("Run Script", null),

    /** Previews the editor text that is not saved yet, once (ADR-0086). */
    RUN_UNSAVED("Run Unsaved", null),
    HOME("Home", KeyHint('H', false)),

    /** The standard views (ADR-0189 D4): the pose changes, zoom and pan stay. Single keys 0 to 3, never registered. */
    VIEW_ISO("Isometric View", KeyHint('0', false)),
    VIEW_FRONT("Front View", KeyHint('1', false)),
    VIEW_TOP("Top View", KeyHint('2', false)),
    VIEW_RIGHT("Right View", KeyHint('3', false)),
    PREVIOUS_BLOCK("Previous Block", null),
    NEXT_BLOCK("Next Block", null),
    TRANSPARENT("Toggle Transparent", KeyHint('T', false)),
    HIDE("Toggle Hidden", KeyHint('V', false)),
    ISOLATE("Isolate", KeyHint('I', false)),
    SHOW_ALL("Show All", KeyHint('V', true)),
    RESET_MOTION("Reset Motion", null),

    /** The section view (ADR-0155): one check item per mode, no key. */
    SECTION_OFF("Section Off", null),
    SECTION_X("Cut X", null),
    SECTION_Y("Cut Y", null),
    SECTION_Z("Cut Z", null),
    SECTION_BOX("Section Box", null),
    SECTION_CONTOUR("Section Contour", null),

    /** Keeps the other side of the cutting plane. */
    SECTION_FLIP("Flip Section Side", null),

    /** A check item: the panel on the right. It needs a window of at least [AI_MIN_WINDOW_DP]. */
    AI_PANEL("AI Panel", null),

    /** Opens the dialog of the built-in MCP server (ADR-0095). Always available, no key. */
    MCP_SERVER("MCP Server…", null),

    /** A check item (ADR-0085): long lines wrap at the editor edge. Always available, no key. */
    SOFT_WRAP("Soft Wrap", null),

    /** A check item (ADR-0087): previews the unsaved editor text automatically while typing. No key, off by default. */
    PREVIEW_UNSAVED("Preview Unsaved Changes", null),

    /** Moves the keyboard focus to the buttons of the banner above the text (ADR-0086). */
    FOCUS_BANNER("Banner Actions", null),

    /** Opens the dialog with the declared configuration data (ADR-0240). Always available, no key. */
    CONFIGURATION_DATA("Configuration Data…", null),
    ;

    /** The menu text, with the single-key hint in brackets (two blanks before the bracket). */
    fun menuText(os: MenuOs): String = MenuText.safe(keyHint?.let { "$label  (${it.hintText(os)})" } ?: label)
}

private fun sc(
    c: Char,
    shift: Boolean = false,
    alt: Boolean = false,
) = Shortcut(letter(c), shift, alt)

/** The shortcut the menu registers for an Edit entry on [os], or null. */
fun shortcutOf(
    action: EditAction,
    os: MenuOs,
): Shortcut? {
    val m = os == MenuOs.MAC
    return when (action) {
        EditAction.UNDO -> sc('Z')
        EditAction.REDO -> if (m) sc('Z', shift = true) else sc('Y')
        EditAction.CUT -> sc('X')
        EditAction.COPY -> sc('C')
        EditAction.PASTE -> sc('V')
        EditAction.SELECT_ALL -> sc('A')
        EditAction.FIND -> sc('F')
        EditAction.REPLACE -> if (m) sc('F', alt = true) else sc('H')
        EditAction.GO_TO_LINE -> sc('L')
    }
}

/** The hint on the banner for [ViewAction.FOCUS_BANNER] on [os], derived from the registered shortcut. */
fun bannerShortcutHint(os: MenuOs): String = checkNotNull(shortcutOf(ViewAction.FOCUS_BANNER, os)).display(os)

/** The shortcut the menu registers for a View entry on [os]; the single-key entries have none. */
@Suppress("UNUSED_PARAMETER")
fun shortcutOf(
    action: ViewAction,
    os: MenuOs,
): Shortcut? =
    when (action) {
        ViewAction.RUN -> sc('R')
        ViewAction.RUN_UNSAVED -> sc('R', shift = true)
        ViewAction.AI_PANEL -> sc('K')
        ViewAction.FOCUS_BANNER -> sc('B', shift = true)
        ViewAction.PREVIOUS_BLOCK -> Shortcut(ShortcutKey.Up, alt = true)
        ViewAction.NEXT_BLOCK -> Shortcut(ShortcutKey.Down, alt = true)
        ViewAction.MCP_SERVER,
        ViewAction.HOME,
        ViewAction.VIEW_ISO,
        ViewAction.VIEW_FRONT,
        ViewAction.VIEW_TOP,
        ViewAction.VIEW_RIGHT,
        ViewAction.TRANSPARENT,
        ViewAction.HIDE,
        ViewAction.ISOLATE,
        ViewAction.SHOW_ALL,
        ViewAction.RESET_MOTION,
        ViewAction.SECTION_OFF,
        ViewAction.SECTION_X,
        ViewAction.SECTION_Y,
        ViewAction.SECTION_Z,
        ViewAction.SECTION_BOX,
        ViewAction.SECTION_CONTOUR,
        ViewAction.SECTION_FLIP,
        ViewAction.SOFT_WRAP,
        ViewAction.PREVIEW_UNSAVED,
        ViewAction.CONFIGURATION_DATA,
        -> null
    }

/** Enabled, or disabled with the reason (the reason is shown in the status line when the shortcut is pressed). */
data class ActionState(
    val enabled: Boolean,
    val reason: String?,
) {
    init {
        require(enabled == (reason == null)) { "an action is enabled exactly when it has no reason" }
    }
}

/** Below this window width the AI panel is not drawn. */
const val AI_MIN_WINDOW_DP = 900

fun isAiWindowWideEnough(widthDp: Float): Boolean = widthDp >= AI_MIN_WINDOW_DP

/** Whether the AI panel is on screen: the one rule for the window, the menu check mark and the toolbar. */
fun isAiPanelShown(
    aiVisible: Boolean,
    knowledgeOpen: Boolean,
    wideEnough: Boolean,
): Boolean = aiVisible && !knowledgeOpen && wideEnough

data class MenuContext(
    val scriptOpen: Boolean,
    val knowledgeOpen: Boolean,
    val exportEnabled: Boolean,
    /** An editor buffer is open (a script or a note). */
    val editorOpen: Boolean = false,
    val editorFocused: Boolean = false,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    /** A file is open, so Run has something to run. */
    val fileOpen: Boolean = false,
    /** A model is shown, so the visibility actions can work. */
    val visibilityAvailable: Boolean = false,
    val hasSelection: Boolean = false,
    /** Nothing is hidden or transparent, so Show All has nothing to do. */
    val nothingChanged: Boolean = false,
    /** The editor selection is not empty (not [hasSelection], which belongs to the part selection). */
    val textSelected: Boolean = false,
    /** The system clipboard holds text. */
    val clipboardHasText: Boolean = false,
    /** The editor is the focus target (see [FocusTarget]): it had the focus last, or the window is not focused. */
    val editorFocusTarget: Boolean = false,
    /** A conversion is running (File > Convert, ADR-0078). */
    val convertRunning: Boolean = false,
    /** The export dialog is open, so the convert dialog does not open on top of it. */
    val exportDialogVisible: Boolean = false,
    /** The convert dialog is open (in any state), so the export dialog does not open on top of it. */
    val convertDialogVisible: Boolean = false,
    /** Soft wrap is on (ADR-0085): the View menu shows the check mark. */
    val softWrap: Boolean = false,
    /** "Preview Unsaved Changes" is on (ADR-0087): the View menu shows the check mark of the saved setting. */
    val previewUnsaved: Boolean = false,
    /** A banner with at least one usable button is shown (ADR-0086). */
    val bannerHasActions: Boolean = false,
    /** The open editor text is a script (not a knowledge-workspace note, ADR-0086). */
    val editorIsScript: Boolean = true,
    /** The editor has changes that are not saved. */
    val editorDirty: Boolean = false,
    /** A crash-draft offer waits for Restore or Discard (ADR-0084). */
    val draftOfferOpen: Boolean = false,
    /** The AI panel is on screen (see [isAiPanelShown]). */
    val aiPanelShown: Boolean = false,
    /** The window is wide enough for the AI panel (see [isAiWindowWideEnough]). */
    val aiWindowWideEnough: Boolean = true,
    /** An export is running, by the dialog or by an agent. */
    val exportRunning: Boolean = false,
    /** The viewer shows geometry, so Home has something to fit. */
    val geometryShown: Boolean = false,
    /** The AI prompt history holds at least one entry. */
    val hasPromptHistory: Boolean = false,
    /** The mode of the section view (ADR-0155). */
    val sectionMode: SectionMode = SectionMode.Off,
    /** There is geometry with a finite size, so it can be cut. */
    val sectionAvailable: Boolean = false,
    /** Why the section on screen cannot be saved as a STEP view (ADR-0156), or `null` if it can. */
    val sectionExportRefusal: String? = SectionViewExport.NO_SECTION,
    /** The shown model has a mechanism that can be moved (ADR-0225). */
    val motionPresent: Boolean = false,
    /** A value away from the start position is chosen. */
    val motionSet: Boolean = false,
)

object MenuReasons {
    const val KNOWLEDGE_UNAVAILABLE = "Not available in a knowledge workspace yet (planned)"
    const val OPEN_SCRIPT_FIRST = "Open a script first"
    const val NO_FOLDER_OPEN = "No folder is open"
    const val NO_RECENT = "No Recent Items"
    const val RECENT_HINT = "Recent scripts appear here"
    const val CLEAR_RECENT = "Clear Recent"
    const val NOTHING_TO_UNDO = "Nothing to undo"
    const val NOTHING_TO_REDO = "Nothing to redo"
    const val SELECT_PART_FIRST = "Select a part first"
    const val NOTHING_CHANGED = "Nothing is hidden or transparent"
    const val SELECT_TEXT_FIRST = "Select text first"
    const val CLIPBOARD_EMPTY = "Clipboard is empty"
    const val CLICK_INTO_EDITOR = "Click into the editor first"
    const val CONVERSION_RUNNING = "A conversion is running"
    const val CLOSE_EXPORT_FIRST = "Close the export dialog first"
    const val CLOSE_CONVERT_FIRST = "Close the convert dialog first"
    const val NOTES_SAVED_ONLY = "Notes preview only the saved file"
    const val RESOLVE_DRAFT_OFFER_FIRST = "Resolve the draft offer first"
    const val NO_UNSAVED_CHANGES = "No unsaved changes"
    const val NO_BANNER_ACTIONS = "No banner with actions is shown"
    const val NO_TRANSPARENT_PARTS = "No transparent parts"
    const val NO_PART_LIST = "No part list for this preview"
    const val SINGLE_PART = "Needs an assembly with at least two parts"
    const val NO_SPREAD = "All parts share one centre"
    const val NO_GEOMETRY_SHOWN = "No geometry shown"
    const val SECTION_OFF_FIRST = "Choose a cutting plane first"
    const val SECTION_BOX_HAS_NO_SIDE = "A section box keeps its inside"
    const val AI_NEEDS_WIDTH = "Widen the window to at least $AI_MIN_WINDOW_DP pixels"
    const val EXPORT_RUNNING = "An export is running"
    const val NO_GEOMETRY = "No geometry to show"
    const val NO_MOTION_SET = "The mechanism is at its start position"
    const val NO_PROMPT_HISTORY = "No prompt history yet"
    const val NO_SECTION = "No section active"
    const val NO_GEOMETRY_TO_CUT = "No geometry"
    const val CONTOUR_SECTION = "Contour sections cannot be saved as a STEP view yet."
}

private val ENABLED = ActionState(true, null)

private fun disabled(reason: String) = ActionState(false, reason)

/** The one source for the state of [FileAction.EXPORT] and for the guard of the window before it opens the dialog. */
fun exportActionState(
    knowledgeOpen: Boolean,
    exportEnabled: Boolean,
    exportRunning: Boolean,
    convertDialogVisible: Boolean,
): ActionState =
    when {
        knowledgeOpen -> disabled(MenuReasons.KNOWLEDGE_UNAVAILABLE)
        !exportEnabled -> disabled(MenuReasons.OPEN_SCRIPT_FIRST)
        exportRunning -> disabled(MenuReasons.EXPORT_RUNNING)
        convertDialogVisible -> disabled(MenuReasons.CLOSE_CONVERT_FIRST)
        else -> ENABLED
    }

/** The check mark of a View entry, or null for a plain entry. */
fun checkedOf(
    action: ViewAction,
    ctx: MenuContext,
): Boolean? =
    when (action) {
        ViewAction.AI_PANEL -> ctx.aiPanelShown
        ViewAction.SOFT_WRAP -> ctx.softWrap
        ViewAction.PREVIEW_UNSAVED -> ctx.previewUnsaved
        ViewAction.SECTION_OFF -> ctx.sectionMode == SectionMode.Off
        ViewAction.SECTION_X -> ctx.sectionMode == SectionMode.X
        ViewAction.SECTION_Y -> ctx.sectionMode == SectionMode.Y
        ViewAction.SECTION_Z -> ctx.sectionMode == SectionMode.Z
        ViewAction.SECTION_BOX -> ctx.sectionMode == SectionMode.Box
        ViewAction.SECTION_CONTOUR -> ctx.sectionMode == SectionMode.Contour
        else -> null
    }

fun stateOf(
    action: FileAction,
    ctx: MenuContext,
): ActionState =
    when (action) {
        FileAction.NEW, FileAction.OPEN, FileAction.OPEN_FOLDER, FileAction.QUIT, FileAction.OPEN_FEATURE_HISTORY ->
            ENABLED
        FileAction.SAVE_AS ->
            when {
                !ctx.scriptOpen -> disabled(MenuReasons.OPEN_SCRIPT_FIRST)
                ctx.knowledgeOpen -> disabled(MenuReasons.KNOWLEDGE_UNAVAILABLE)
                ctx.draftOfferOpen -> disabled(MenuReasons.RESOLVE_DRAFT_OFFER_FIRST)
                else -> ENABLED
            }
        FileAction.CLOSE_WORKSPACE -> if (ctx.knowledgeOpen) ENABLED else disabled(MenuReasons.NO_FOLDER_OPEN)
        FileAction.SAVE -> if (ctx.scriptOpen) ENABLED else disabled(MenuReasons.OPEN_SCRIPT_FIRST)
        FileAction.EXPORT ->
            exportActionState(ctx.knowledgeOpen, ctx.exportEnabled, ctx.exportRunning, ctx.convertDialogVisible)
        FileAction.EXPORT_SECTION_VIEW -> {
            val export =
                exportActionState(ctx.knowledgeOpen, ctx.exportEnabled, ctx.exportRunning, ctx.convertDialogVisible)
            val refusal = ctx.sectionExportRefusal
            if (export.enabled && refusal != null) disabled(sectionReason(refusal)) else export
        }
        FileAction.CONVERT ->
            when {
                ctx.convertRunning -> disabled(MenuReasons.CONVERSION_RUNNING)
                ctx.exportDialogVisible -> disabled(MenuReasons.CLOSE_EXPORT_FIRST)
                else -> ENABLED
            }
    }

/** The menu's wording of a [SectionViewExport] refusal; the other refusals are sentences already. */
private fun sectionReason(refusal: String): String =
    when (refusal) {
        SectionViewExport.NO_SECTION -> MenuReasons.NO_SECTION
        SectionViewExport.NO_GEOMETRY -> MenuReasons.NO_GEOMETRY_TO_CUT
        SectionViewExport.CONTOUR -> MenuReasons.CONTOUR_SECTION
        else -> refusal
    }

fun stateOf(
    action: AiAction,
    ctx: MenuContext,
): ActionState =
    when (action) {
        AiAction.PROVIDER_SETTINGS -> ENABLED
        AiAction.CLEAR_HISTORY -> if (ctx.hasPromptHistory) ENABLED else disabled(MenuReasons.NO_PROMPT_HISTORY)
    }

/** The Edit entries that act on the focused editor: without the editor as focus target they are disabled. */
val CLIPBOARD_ACTIONS: Set<EditAction> =
    setOf(EditAction.CUT, EditAction.COPY, EditAction.PASTE, EditAction.SELECT_ALL)

/** The Edit entries whose shortcut is registered and routed only while the editor really has the focus. */
val FOCUS_OWNED: Set<EditAction> = setOf(EditAction.UNDO, EditAction.REDO) + CLIPBOARD_ACTIONS

fun stateOf(
    action: EditAction,
    ctx: MenuContext,
): ActionState =
    when {
        !ctx.editorOpen -> disabled(MenuReasons.OPEN_SCRIPT_FIRST)
        action in CLIPBOARD_ACTIONS && !ctx.editorFocusTarget -> disabled(MenuReasons.CLICK_INTO_EDITOR)
        (action == EditAction.CUT || action == EditAction.COPY) && !ctx.textSelected ->
            disabled(MenuReasons.SELECT_TEXT_FIRST)
        action == EditAction.PASTE && !ctx.clipboardHasText -> disabled(MenuReasons.CLIPBOARD_EMPTY)
        action == EditAction.UNDO && !ctx.canUndo -> disabled(MenuReasons.NOTHING_TO_UNDO)
        action == EditAction.REDO && !ctx.canRedo -> disabled(MenuReasons.NOTHING_TO_REDO)
        else -> ENABLED
    }

fun stateOf(
    action: ViewAction,
    ctx: MenuContext,
): ActionState =
    when (action) {
        ViewAction.RUN -> if (ctx.fileOpen) ENABLED else disabled(MenuReasons.OPEN_SCRIPT_FIRST)
        ViewAction.RUN_UNSAVED ->
            when {
                !ctx.fileOpen -> disabled(MenuReasons.OPEN_SCRIPT_FIRST)
                !ctx.editorIsScript -> disabled(MenuReasons.NOTES_SAVED_ONLY)
                ctx.draftOfferOpen -> disabled(MenuReasons.RESOLVE_DRAFT_OFFER_FIRST)
                !ctx.editorDirty -> disabled(MenuReasons.NO_UNSAVED_CHANGES)
                else -> ENABLED
            }
        ViewAction.HOME, ViewAction.VIEW_ISO, ViewAction.VIEW_FRONT, ViewAction.VIEW_TOP, ViewAction.VIEW_RIGHT ->
            when {
                !ctx.fileOpen -> disabled(MenuReasons.OPEN_SCRIPT_FIRST)
                !ctx.geometryShown -> disabled(MenuReasons.NO_GEOMETRY)
                else -> ENABLED
            }
        ViewAction.PREVIOUS_BLOCK, ViewAction.NEXT_BLOCK ->
            if (ctx.knowledgeOpen) ENABLED else disabled(MenuReasons.NO_FOLDER_OPEN)
        ViewAction.TRANSPARENT, ViewAction.HIDE, ViewAction.ISOLATE ->
            visibilityBlocker(ctx)
                ?: if (ctx.hasSelection) ENABLED else disabled(MenuReasons.SELECT_PART_FIRST)
        ViewAction.SHOW_ALL ->
            visibilityBlocker(ctx)
                ?: if (ctx.nothingChanged) disabled(MenuReasons.NOTHING_CHANGED) else ENABLED
        ViewAction.SECTION_OFF, ViewAction.SECTION_X, ViewAction.SECTION_Y, ViewAction.SECTION_Z,
        ViewAction.SECTION_BOX, ViewAction.SECTION_CONTOUR,
        -> if (ctx.sectionAvailable) ENABLED else disabled(MenuReasons.NO_GEOMETRY_SHOWN)
        ViewAction.SECTION_FLIP ->
            when {
                !ctx.sectionAvailable -> disabled(MenuReasons.NO_GEOMETRY_SHOWN)
                ctx.sectionMode == SectionMode.Off -> disabled(MenuReasons.SECTION_OFF_FIRST)
                ctx.sectionMode == SectionMode.Box -> disabled(MenuReasons.SECTION_BOX_HAS_NO_SIDE)
                else -> ENABLED
            }
        // ADR-0225: listed only while the model has a mechanism that can be moved.
        ViewAction.RESET_MOTION -> if (ctx.motionSet) ENABLED else disabled(MenuReasons.NO_MOTION_SET)
        ViewAction.AI_PANEL ->
            when {
                ctx.knowledgeOpen -> disabled(MenuReasons.KNOWLEDGE_UNAVAILABLE)
                !ctx.aiWindowWideEnough -> disabled(MenuReasons.AI_NEEDS_WIDTH)
                else -> ENABLED
            }
        ViewAction.MCP_SERVER -> ENABLED
        ViewAction.CONFIGURATION_DATA -> ENABLED
        ViewAction.SOFT_WRAP -> ENABLED
        ViewAction.PREVIEW_UNSAVED ->
            if (ctx.knowledgeOpen || !ctx.editorIsScript) disabled(MenuReasons.NOTES_SAVED_ONLY) else ENABLED
        ViewAction.FOCUS_BANNER -> if (ctx.bannerHasActions) ENABLED else disabled(MenuReasons.NO_BANNER_ACTIONS)
    }

/** Why no visibility action can work at all, or null when there is a part list to act on. */
private fun visibilityBlocker(ctx: MenuContext): ActionState? =
    when {
        !ctx.fileOpen -> disabled(MenuReasons.OPEN_SCRIPT_FIRST)
        !ctx.geometryShown -> disabled(MenuReasons.NO_GEOMETRY)
        !ctx.visibilityAvailable -> disabled(MenuReasons.NO_PART_LIST)
        else -> null
    }

/**
 * The shortcut the native menu registers for an entry: only while the entry is enabled. A disabled entry registers
 * none, so the native menu cannot swallow the key press; it reaches the window's key handler, which shows the reason
 * ([ShortcutRouting], ADR-0072). Without this a disabled shortcut could fail silently. Undo and Redo register only
 * while the editor has the focus, so a focused text field keeps its own undo.
 */
fun registeredShortcut(
    action: FileAction,
    ctx: MenuContext,
    @Suppress("UNUSED_PARAMETER") os: MenuOs,
): Shortcut? = if (stateOf(action, ctx).enabled) action.shortcut else null

fun registeredShortcut(
    action: EditAction,
    ctx: MenuContext,
    os: MenuOs,
): Shortcut? {
    if (!stateOf(action, ctx).enabled) return null
    if (action in FOCUS_OWNED && !ctx.editorFocused) return null
    return shortcutOf(action, os)
}

fun registeredShortcut(
    action: ViewAction,
    ctx: MenuContext,
    os: MenuOs,
): Shortcut? = if (stateOf(action, ctx).enabled) shortcutOf(action, os) else null

/** Keeps Swing from reading a menu text as HTML (`<html>...`): a leading `<` (after blanks) becomes `‹`. */
object MenuText {
    fun safe(s: String): String {
        val first = s.indexOfFirst { !it.isWhitespace() && !it.isISOControl() }
        if (first < 0) return s
        // Every '<' directly at the start (after blanks) is replaced, not just the first one.
        val sb = StringBuilder(s)
        var i = first
        while (i < sb.length && sb[i] == '<') {
            sb[i] = '‹'
            i++
        }
        return sb.toString()
    }
}

data class RecentItem(
    val entry: RecentEntry,
    val text: String,
)

data class RecentSubmenu(
    val items: List<RecentItem>,
    val emptyPlaceholder: String?,
    /** A greyed line while the list is short; see [itemCount]. */
    val hint: String?,
    val clearEnabled: Boolean,
) {
    /**
     * The entries the submenu shows (without the separator). On macOS with JDK 21 and 25 a menu with fewer than three
     * items does not open, so there are always at least three; this holds on every system, so Linux CI catches it.
     */
    val itemCount: Int get() = items.size + listOfNotNull(emptyPlaceholder, hint).size + 1 // Clear Recent
}

object RecentSubmenuModel {
    fun of(list: RecentList): RecentSubmenu {
        val items =
            list.entries.map { entry ->
                val label = RecentMessages.label(entry)
                val text = if (label.parent.isEmpty()) label.name else "${label.name}  —  ${label.parent}"
                RecentItem(entry, MenuText.safe(text))
            }
        return RecentSubmenu(
            items = items,
            emptyPlaceholder = if (items.isEmpty()) MenuReasons.NO_RECENT else null,
            hint = if (items.size < 2) MenuReasons.RECENT_HINT else null,
            clearEnabled = items.isNotEmpty(),
        )
    }
}

sealed interface MenuEntry {
    data class Action(
        val action: FileAction,
    ) : MenuEntry

    data class Recent(
        val submenu: RecentSubmenu,
    ) : MenuEntry

    data class EditItem(
        val action: EditAction,
    ) : MenuEntry

    data class ViewItem(
        val action: ViewAction,
    ) : MenuEntry

    data class AiItem(
        val action: AiAction,
    ) : MenuEntry

    data object Separator : MenuEntry
}

fun editMenu(): List<MenuEntry> =
    listOf(
        MenuEntry.EditItem(EditAction.UNDO),
        MenuEntry.EditItem(EditAction.REDO),
        MenuEntry.Separator,
        MenuEntry.EditItem(EditAction.CUT),
        MenuEntry.EditItem(EditAction.COPY),
        MenuEntry.EditItem(EditAction.PASTE),
        MenuEntry.EditItem(EditAction.SELECT_ALL),
        MenuEntry.Separator,
        MenuEntry.EditItem(EditAction.FIND),
        MenuEntry.EditItem(EditAction.REPLACE),
        MenuEntry.EditItem(EditAction.GO_TO_LINE),
    )

fun viewMenu(motionPresent: Boolean = false): List<MenuEntry> =
    listOfNotNull(
        MenuEntry.ViewItem(ViewAction.RUN),
        MenuEntry.ViewItem(ViewAction.RUN_UNSAVED),
        MenuEntry.Separator,
        MenuEntry.ViewItem(ViewAction.HOME),
        MenuEntry.ViewItem(ViewAction.VIEW_ISO),
        MenuEntry.ViewItem(ViewAction.VIEW_FRONT),
        MenuEntry.ViewItem(ViewAction.VIEW_TOP),
        MenuEntry.ViewItem(ViewAction.VIEW_RIGHT),
        MenuEntry.Separator,
        MenuEntry.ViewItem(ViewAction.PREVIOUS_BLOCK),
        MenuEntry.ViewItem(ViewAction.NEXT_BLOCK),
        MenuEntry.Separator,
        MenuEntry.ViewItem(ViewAction.TRANSPARENT),
        MenuEntry.ViewItem(ViewAction.HIDE),
        MenuEntry.ViewItem(ViewAction.ISOLATE),
        MenuEntry.ViewItem(ViewAction.SHOW_ALL),
        MenuEntry.ViewItem(ViewAction.RESET_MOTION).takeIf { motionPresent },
        MenuEntry.Separator,
        MenuEntry.ViewItem(ViewAction.SECTION_OFF),
        MenuEntry.ViewItem(ViewAction.SECTION_X),
        MenuEntry.ViewItem(ViewAction.SECTION_Y),
        MenuEntry.ViewItem(ViewAction.SECTION_Z),
        MenuEntry.ViewItem(ViewAction.SECTION_BOX),
        MenuEntry.ViewItem(ViewAction.SECTION_CONTOUR),
        MenuEntry.ViewItem(ViewAction.SECTION_FLIP),
        MenuEntry.Separator,
        MenuEntry.ViewItem(ViewAction.SOFT_WRAP),
        MenuEntry.ViewItem(ViewAction.PREVIEW_UNSAVED),
        MenuEntry.Separator,
        MenuEntry.ViewItem(ViewAction.FOCUS_BANNER),
        MenuEntry.Separator,
        MenuEntry.ViewItem(ViewAction.CONFIGURATION_DATA),
    )

/** The AI menu (ADR-0153). */
fun aiMenu(): List<MenuEntry> =
    listOf(
        MenuEntry.AiItem(AiAction.PROVIDER_SETTINGS),
        MenuEntry.Separator,
        MenuEntry.ViewItem(ViewAction.AI_PANEL),
        MenuEntry.AiItem(AiAction.CLEAR_HISTORY),
    )

/** The Tools menu (ADR-0153). */
fun toolsMenu(): List<MenuEntry> =
    listOf(
        MenuEntry.Action(FileAction.CONVERT),
        MenuEntry.Action(FileAction.OPEN_FEATURE_HISTORY),
        MenuEntry.Separator,
        MenuEntry.ViewItem(ViewAction.MCP_SERVER),
    )

fun fileMenu(
    os: MenuOs,
    recent: RecentList,
): List<MenuEntry> =
    buildList {
        add(MenuEntry.Action(FileAction.NEW))
        add(MenuEntry.Action(FileAction.OPEN))
        add(MenuEntry.Action(FileAction.OPEN_FOLDER))
        add(MenuEntry.Recent(RecentSubmenuModel.of(recent)))
        add(MenuEntry.Separator)
        add(MenuEntry.Action(FileAction.CLOSE_WORKSPACE))
        add(MenuEntry.Separator)
        add(MenuEntry.Action(FileAction.SAVE))
        add(MenuEntry.Action(FileAction.SAVE_AS))
        add(MenuEntry.Separator)
        add(MenuEntry.Action(FileAction.EXPORT))
        add(MenuEntry.Action(FileAction.EXPORT_SECTION_VIEW))
        // On macOS Quit lives in the application menu (Cmd+Q, handled by the quit handler).
        if (os != MenuOs.MAC) {
            add(MenuEntry.Separator)
            add(MenuEntry.Action(FileAction.QUIT))
        }
    }

/**
 * The clipboard focus target (ADR-0075). The menu state is measured at the target, not at the real focus: opening a
 * menu may take the focus from the editor, and the entries must not turn grey just because of that. The editor having
 * the focus makes it the target; a focused window whose editor has no focus clears it (another field has it); a
 * window without focus keeps the previous value.
 */
object FocusTarget {
    fun next(
        current: Boolean,
        editorFocused: Boolean,
        windowFocused: Boolean,
    ): Boolean =
        when {
            editorFocused -> true
            windowFocused -> false
            else -> current
        }
}

/** The text that may be pasted into the editor (ADR-0075): line ends normalised, size capped. */
object PasteText {
    const val MAX_CHARS = 4_194_304

    /** The text with CRLF and lone CR turned into LF, or null when it is longer than [MAX_CHARS]. */
    fun normalize(s: String): String? {
        // The result is never longer than the raw text: checking first avoids copying a huge string.
        if (s.length > MAX_CHARS * 2) return null
        if (s.indexOf('\r') < 0) return if (s.length > MAX_CHARS) null else s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\r') {
                sb.append('\n')
                if (i + 1 < s.length && s[i + 1] == '\n') i++
            } else {
                sb.append(c)
            }
            i++
        }
        return if (sb.length > MAX_CHARS) null else sb.toString()
    }
}
