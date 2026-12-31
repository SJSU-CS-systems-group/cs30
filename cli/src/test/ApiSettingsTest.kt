package cli

import com.cs30.cli.GlobalOptions
import com.cs30.cli.LONG_REQUEST_TIMEOUT_KEY
import com.cs30.cli.ApiClients
import com.cs30.cli.ApiSettings
import com.cs30.cli.COMMANDS
import com.cs30.cli.readConfigFiles
import com.cs30.cli.apiSettings
import com.cs30.cli.resolvePlaceholders
import com.cs30.cli.topLevelCommandLine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import picocli.CommandLine.Command
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Duration

/**
 * How the Canvas commands find their settings without the Spring application: the same places,
 * in the same order of precedence, as the commands that still have one.
 */
class ApiSettingsTest {

    @TempDir
    lateinit var dir: File

    private fun env(vararg pairs: Pair<String, String>): (String) -> String? = { name -> mapOf(*pairs)[name] }

    private val file = mapOf(
        "cs30.backend.url" to "https://file",
        "cs30.cli.token" to "file-token",
        "canvas.url" to "https://canvas-file",
        "canvas.token" to "canvas-file-token",
    )

    private val environment = env(
        "CS30_BACKEND_URL" to "https://env",
        "CS30_ADMIN_TOKEN" to "env-token",
        "CANVAS_URL" to "https://canvas-env",
        "CANVAS_TOKEN" to "canvas-env-token",
    )

    @Test
    fun `the command line wins over the environment, which wins over the file`() {
        val flags = GlobalOptions().apply { server = "https://flag"; token = "flag-token" }
        assertEquals(
            ApiSettings("https://flag", "flag-token", "https://canvas-env", "canvas-env-token"),
            apiSettings(flags, environment, file),
        )
        assertEquals(
            ApiSettings("https://env", "env-token", "https://canvas-env", "canvas-env-token"),
            apiSettings(GlobalOptions(), environment, file),
        )
        assertEquals(
            ApiSettings("https://file", "file-token", "https://canvas-file", "canvas-file-token"),
            apiSettings(GlobalOptions(), { null }, file),
        )
        assertEquals(
            ApiSettings("", "", "", ""),
            apiSettings(GlobalOptions(), { null }, emptyMap()),
            "nothing configured is empty strings, which the clients report when first used",
        )
    }

    @Test
    fun `a blank value does not shadow the next source`() {
        val blank = env("CS30_BACKEND_URL" to "", "CS30_ADMIN_TOKEN" to " ")
        val settings = apiSettings(GlobalOptions().apply { server = "" }, blank, file)
        assertEquals("https://file", settings.serverUrl)
        assertEquals("file-token", settings.token)
    }

    @Test
    fun `placeholders in the file resolve against the environment, as they would under Spring`() {
        val withPlaceholders = mapOf(
            "canvas.token" to "\${CANVAS_TOKEN:}",
            "canvas.url" to "\${CANVAS_URL:https://sjsu.instructure.com}",
            "cs30.backend.url" to "\${MISSING}",
            "cs30.cli.token" to "plain",
        )
        val settings = apiSettings(GlobalOptions(), env("CANVAS_TOKEN" to "12~abc"), withPlaceholders)
        assertEquals("12~abc", settings.canvasToken)
        assertEquals("https://sjsu.instructure.com", settings.canvasUrl, "the default applies when the variable is unset")
        assertEquals("", settings.serverUrl, "no default and no variable is empty")
        assertEquals("plain", settings.token)
    }

    @Test
    fun `resolvePlaceholders leaves ordinary text alone and handles several in one value`() {
        val lookup = env("A" to "1", "B" to "2")
        assertEquals("plain value", resolvePlaceholders("plain value", lookup))
        assertEquals("1-2", resolvePlaceholders("\${A}-\${B}", lookup))
        assertEquals("x-y", resolvePlaceholders("x-\${C:y}", lookup))
        assertEquals("x-", resolvePlaceholders("x-\${C}", lookup))
        assertEquals("jdbc:h2:mem:db", resolvePlaceholders("\${DB_URL:jdbc:h2:mem:db}", lookup), "a default may itself contain colons")
    }

    @Test
    fun `readConfigFiles merges the files in order, later ones winning, and skips what is not there`() {
        val one = File(dir, "one.properties").apply {
            writeText("cs30.backend.url=https://one\ncs30.cli.token=t1\n")
        }
        val two = File(dir, "two.properties").apply {
            writeText("# only the url\ncs30.backend.url=https://two\n")
        }

        val merged = readConfigFiles("${one.path}, ${two.path}")
        assertEquals("https://two", merged["cs30.backend.url"])
        assertEquals("t1", merged["cs30.cli.token"])

        assertEquals("https://one", readConfigFiles(one.path)["cs30.backend.url"])
        assertFalse(readConfigFiles(File(dir, "missing.properties").path).containsKey("cs30.backend.url"))
        assertFalse(readConfigFiles(null).containsKey("cs30.backend.url"))
    }

    @Test
    fun `every command but serve and doctor is in the registry, and builds the right command`() {
        assertEquals(
            setOf(
                "addcourse", "changeenddate", "removecourse", "findcourse", "exportcourse", "validatecourse",
                "addstudent", "removestudent", "findstudent", "addta", "setta", "removeta",
                "addlab", "cancellab", "updateproblemlanguage", "addproblem", "addproblems", "removeproblem",
                "course2canvas", "submissions2canvas", "addoverride", "removeoverride", "listoverrides",
            ),
            COMMANDS.keys,
        )

        val clients = ApiClients(ApiSettings("", "", "", ""))
        // Each name builds a command whose own @Command answers to that name (setta as AddTA's alias).
        COMMANDS.forEach { (name, build) ->
            val command = build(clients)
            val annotation = command::class.java.getAnnotation(Command::class.java)
            assertTrue(name == annotation.name || name in annotation.aliases, "$name built ${command::class.simpleName}")
        }
    }

    @Test
    fun `the help lists every command once, with serve and doctor`() {
        val listed = topLevelCommandLine().subcommands.keys

        assertTrue(listed.containsAll(COMMANDS.keys), listed.toString())
        assertTrue(listed.containsAll(setOf("serve", "doctor")), listed.toString())
    }

    @Test
    fun `the long request timeout comes from the config, and falls back to ten minutes`() {
        fun timeout(value: String?) =
            apiSettings(GlobalOptions(), { null }, listOfNotNull(value?.let { LONG_REQUEST_TIMEOUT_KEY to it }).toMap())
                .longRequestTimeout

        assertEquals(Duration.ofSeconds(900), timeout("900"))
        assertEquals(Duration.ofSeconds(600), timeout("soon"))
        assertEquals(Duration.ofSeconds(600), timeout(null))
    }
}
