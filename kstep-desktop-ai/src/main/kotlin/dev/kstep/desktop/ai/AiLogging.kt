package dev.kstep.desktop.ai

/**
 * Log levels of the AI module (ADR-0056, ADR-0195). The module never logs a prompt, reply or key. slf4j-simple reads its
 * configuration once per JVM, so this must run before the first logger is created.
 */
object AiLogging {
    val QUIET_PROPERTIES: Map<String, String> =
        mapOf("org.slf4j.simpleLogger.log.dev.kstep.desktop.ai" to "info")

    fun quiet() {
        QUIET_PROPERTIES.forEach { (k, v) -> if (System.getProperty(k) == null) System.setProperty(k, v) }
    }
}
