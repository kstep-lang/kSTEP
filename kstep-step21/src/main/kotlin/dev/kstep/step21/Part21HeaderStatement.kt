package dev.kstep.step21

/**
 * An additional `HEADER;` statement beyond the three mandatory ones, e.g. `FILE_POPULATION`,
 * `SECTION_LANGUAGE` or `SECTION_CONTEXT`: its (UPPERCASE) [name] and parsed [args]. Kept in file order
 * in [Part21Header.extraStatements] and written back verbatim after `FILE_SCHEMA`.
 */
data class Part21HeaderStatement(
    val name: String,
    val args: List<Part21Value>,
)
