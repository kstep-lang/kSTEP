package dev.kstep.desktop.menu

/**
 * The icons of the menus (ADR-0073) and of the toolbar (ADR-0079). A pure identifier; the drawing lives in the ui
 * package. [TREE] is toolbar-only: no menu action maps to it.
 */
enum class MenuIconId {
    OPEN,
    OPEN_FOLDER,
    OPEN_RECENT,
    CLEAR_RECENT,
    CLOSE_WORKSPACE,
    SAVE,
    EXPORT,
    CONVERT,
    QUIT,
    UNDO,
    REDO,
    CUT,
    COPY,
    PASTE,
    SELECT_ALL,
    FIND,
    REPLACE,
    GO_TO_LINE,
    RUN,
    RUN_UNSAVED,
    PREVIEW_UNSAVED,
    HOME,
    VIEW_ISO,
    VIEW_FRONT,
    VIEW_TOP,
    VIEW_RIGHT,
    PREVIOUS_BLOCK,
    NEXT_BLOCK,
    TRANSPARENT,
    HIDE,
    ISOLATE,
    SHOW_ALL,
    AI_PANEL,
    MCP_SERVER,
    SOFT_WRAP,
    BANNER,
    KEYBOARD,
    INFO,
    DOCUMENTATION,
    TREE,
    OPEN_FEATURE_HISTORY,
    EXPLODE,
    NEW,
    SAVE_AS,
    PROVIDER_SETTINGS,
    CLEAR_HISTORY,
    SECTION,
    SECTION_OFF,
    SECTION_X,
    SECTION_Y,
    SECTION_Z,
    SECTION_BOX,
    SECTION_CONTOUR,
    SECTION_FLIP,
    EXPORT_SECTION,
    RESET_MOTION,
    CONFIGURATION_DATA,
}

/** The icon of a File action. Exhaustive: a new [FileAction] does not compile without an icon. */
fun iconOf(action: FileAction): MenuIconId =
    when (action) {
        FileAction.NEW -> MenuIconId.NEW
        FileAction.OPEN -> MenuIconId.OPEN
        FileAction.OPEN_FOLDER -> MenuIconId.OPEN_FOLDER
        FileAction.CLOSE_WORKSPACE -> MenuIconId.CLOSE_WORKSPACE
        FileAction.SAVE -> MenuIconId.SAVE
        FileAction.SAVE_AS -> MenuIconId.SAVE_AS
        FileAction.EXPORT -> MenuIconId.EXPORT
        FileAction.EXPORT_SECTION_VIEW -> MenuIconId.EXPORT_SECTION
        FileAction.CONVERT -> MenuIconId.CONVERT
        FileAction.QUIT -> MenuIconId.QUIT
        FileAction.OPEN_FEATURE_HISTORY -> MenuIconId.OPEN_FEATURE_HISTORY
    }

/** The icon of an AI action. Exhaustive. */
fun iconOf(action: AiAction): MenuIconId =
    when (action) {
        AiAction.PROVIDER_SETTINGS -> MenuIconId.PROVIDER_SETTINGS
        AiAction.CLEAR_HISTORY -> MenuIconId.CLEAR_HISTORY
    }

/** The icon of an Edit action. Exhaustive. */
fun iconOf(action: EditAction): MenuIconId =
    when (action) {
        EditAction.UNDO -> MenuIconId.UNDO
        EditAction.REDO -> MenuIconId.REDO
        EditAction.CUT -> MenuIconId.CUT
        EditAction.COPY -> MenuIconId.COPY
        EditAction.PASTE -> MenuIconId.PASTE
        EditAction.SELECT_ALL -> MenuIconId.SELECT_ALL
        EditAction.FIND -> MenuIconId.FIND
        EditAction.REPLACE -> MenuIconId.REPLACE
        EditAction.GO_TO_LINE -> MenuIconId.GO_TO_LINE
    }

/** The icon of a View action. Exhaustive. */
fun iconOf(action: ViewAction): MenuIconId =
    when (action) {
        ViewAction.RUN -> MenuIconId.RUN
        ViewAction.RUN_UNSAVED -> MenuIconId.RUN_UNSAVED
        ViewAction.HOME -> MenuIconId.HOME
        ViewAction.VIEW_ISO -> MenuIconId.VIEW_ISO
        ViewAction.VIEW_FRONT -> MenuIconId.VIEW_FRONT
        ViewAction.VIEW_TOP -> MenuIconId.VIEW_TOP
        ViewAction.VIEW_RIGHT -> MenuIconId.VIEW_RIGHT
        ViewAction.PREVIOUS_BLOCK -> MenuIconId.PREVIOUS_BLOCK
        ViewAction.NEXT_BLOCK -> MenuIconId.NEXT_BLOCK
        ViewAction.TRANSPARENT -> MenuIconId.TRANSPARENT
        ViewAction.HIDE -> MenuIconId.HIDE
        ViewAction.ISOLATE -> MenuIconId.ISOLATE
        ViewAction.SHOW_ALL -> MenuIconId.SHOW_ALL
        ViewAction.RESET_MOTION -> MenuIconId.RESET_MOTION
        ViewAction.SECTION_OFF -> MenuIconId.SECTION_OFF
        ViewAction.SECTION_X -> MenuIconId.SECTION_X
        ViewAction.SECTION_Y -> MenuIconId.SECTION_Y
        ViewAction.SECTION_Z -> MenuIconId.SECTION_Z
        ViewAction.SECTION_BOX -> MenuIconId.SECTION_BOX
        ViewAction.SECTION_CONTOUR -> MenuIconId.SECTION_CONTOUR
        ViewAction.SECTION_FLIP -> MenuIconId.SECTION_FLIP
        ViewAction.AI_PANEL -> MenuIconId.AI_PANEL
        ViewAction.MCP_SERVER -> MenuIconId.MCP_SERVER
        ViewAction.SOFT_WRAP -> MenuIconId.SOFT_WRAP
        ViewAction.PREVIEW_UNSAVED -> MenuIconId.PREVIEW_UNSAVED
        ViewAction.FOCUS_BANNER -> MenuIconId.BANNER
        ViewAction.CONFIGURATION_DATA -> MenuIconId.CONFIGURATION_DATA
    }

/** The icon of a Help action. Exhaustive. */
fun iconOf(action: HelpAction): MenuIconId =
    when (action) {
        HelpAction.DOCUMENTATION -> MenuIconId.DOCUMENTATION
        HelpAction.SHORTCUTS -> MenuIconId.KEYBOARD
        HelpAction.ABOUT -> MenuIconId.INFO
    }

/** The icons of the entries that are not a [FileAction]. */
object MenuIcons {
    val OPEN_RECENT_SUBMENU: MenuIconId = MenuIconId.OPEN_RECENT
    val CLEAR_RECENT_ITEM: MenuIconId = MenuIconId.CLEAR_RECENT

    /** The icon beside the exploded view slider of the toolbar; there is no menu entry for it (ADR-0152). */
    val EXPLODE_CONTROL: MenuIconId = MenuIconId.EXPLODE

    /** The icon of the section control of the toolbar (ADR-0155). */
    val SECTION_CONTROL: MenuIconId = MenuIconId.SECTION

    /** Dynamic recent entries and the "No Recent Items" placeholder deliberately have no icon (ADR-0073). */
    val RECENT_ITEM: MenuIconId? = null
    val EMPTY_PLACEHOLDER: MenuIconId? = null
}

/** The texts the Swing workaround for the submenu icon looks a menu up by; one source for the menu and the lookup. */
object MenuTitles {
    const val FILE = "File"
    const val EDIT = "Edit"
    const val VIEW = "View"
    const val AI = "AI"
    const val TOOLS = "Tools"
    const val HELP = "Help"

    /** The mnemonic (Alt+letter on Windows and Linux) of every menu; all different. */
    val MNEMONICS: Map<String, Char> =
        mapOf(FILE to 'F', EDIT to 'E', VIEW to 'V', AI to 'A', TOOLS to 'T', HELP to 'H')
    const val OPEN_RECENT = "Open Recent"
}
