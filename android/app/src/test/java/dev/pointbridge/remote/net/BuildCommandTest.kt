package dev.pointbridge.remote.net

import org.junit.Assert.assertEquals
import org.junit.Test

class BuildCommandTest {
    private fun run(input: String, prefix: String? = "./gradlew") = BuildCommand.resolve(input, prefix)

    @Test
    fun gradleTasksGetTheWrapper() {
        assertEquals("./gradlew clean build --info", run("clean build --info").first)
        assertEquals("./gradlew test", run("test").first)
        assertEquals("./gradlew deploy", run("gradlew deploy").first)
        assertEquals("gradle build", run("build", "gradle").first)
    }

    @Test
    fun programsAndShellLinesRunAsTyped() {
        assertEquals("echo hi", run("echo hi").first)
        assertEquals("build | tee log", run("build | tee log").first)
        assertEquals("scripts/release.sh", run("scripts/release.sh").first)
        assertEquals("clean build", run("clean build", null).first)
    }

    @Test
    fun refusals() {
        assertEquals("Unclosed quote", run("runClient --args=\"--username").second)
        assertEquals(null, run("   ").first)
    }
}
