// Test progress log for the Windows probe (ADR-0217). Use: gradlew -I scripts/ci/test-progress.init.gradle.kts
// -Pkstep.test.progressLog=<absolute path> ...  Without the property this script does nothing.
// One tab separated line per event, flushed at once, so a killed run still names the test case that never ended:
//   <instant> START|END <task path> <class> <name> <result> <milliseconds>
// plus "<instant> DAEMON <pid>" lines, which run-with-watchdog.py uses to touch only processes of this build (and
// which itself appends "<instant> LIMIT" before it kills the test workers).
// Nothing is printed to the console.

import java.io.File
import java.io.FileOutputStream
import java.time.Instant

val progressLog: String? = gradle.startParameter.projectProperties["kstep.test.progressLog"]

if (!progressLog.isNullOrBlank()) {
    val logFile = File(progressLog).absoluteFile
    logFile.parentFile.mkdirs()
    val lock = Any()

    fun append(vararg fields: String) {
        val line = fields.joinToString("\t") { it.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ') } + "\n"
        synchronized(lock) {
            FileOutputStream(logFile, true).use { it.write(line.toByteArray(Charsets.UTF_8)) }
        }
    }

    append(Instant.now().toString(), "DAEMON", ProcessHandle.current().pid().toString())

    allprojects {
        tasks.withType(Test::class.java).configureEach {
            val taskPath = path
            addTestListener(
                object : TestListener {
                    override fun beforeSuite(suite: TestDescriptor) = Unit

                    override fun afterSuite(
                        suite: TestDescriptor,
                        result: TestResult,
                    ) = Unit

                    override fun beforeTest(testDescriptor: TestDescriptor) {
                        append(
                            Instant.now().toString(),
                            "START",
                            taskPath,
                            testDescriptor.className.orEmpty(),
                            testDescriptor.name,
                            "",
                            "",
                        )
                    }

                    override fun afterTest(
                        testDescriptor: TestDescriptor,
                        result: TestResult,
                    ) {
                        append(
                            Instant.now().toString(),
                            "END",
                            taskPath,
                            testDescriptor.className.orEmpty(),
                            testDescriptor.name,
                            result.resultType.name,
                            (result.endTime - result.startTime).toString(),
                        )
                    }
                },
            )
        }
    }
}
