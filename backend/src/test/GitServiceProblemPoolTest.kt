import com.cs30.server.repository.LoginSessionRepository
import com.cs30.server.service.GitService
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Problem uploads into a pool: with the real `git`, and a stand-in for the statement formatter's
 * docker run that writes the two files it would. The property under test is that an upload lands
 * whole or not at all.
 */
class GitServiceProblemPoolTest {

    @TempDir
    lateinit var tempDir: File

    private lateinit var gitService: GitService
    private lateinit var pool: String

    @BeforeEach
    fun setUp() {
        // Called as `docker run ... -v <dir>:/problem/<name> ...`: write the statement into <dir>.
        val docker = File(tempDir, "docker").apply {
            writeText(
                """
                #!/bin/bash
                while [ $# -gt 0 ]; do
                  if [ "$1" = "-v" ]; then dir="${'$'}{2%%:*}"; fi
                  shift
                done
                echo "<html></html>" > "${'$'}dir/index.html"
                echo "body {}" > "${'$'}dir/problem.css"
                """.trimIndent()
            )
            setExecutable(true)
        }
        gitService = GitService(docker.absolutePath, "test@cs30.edu", "CS30 Test", mockk<LoginSessionRepository>(relaxed = true))
        pool = File(tempDir, "problems").absolutePath
        gitService.initGitRepo(pool)
    }

    private fun git(vararg args: String): String {
        val process = ProcessBuilder(listOf("git", "-C", pool) + args).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        process.waitFor()
        return output.trim()
    }

    private fun commitCount(): Int = git("rev-list", "--count", "HEAD").toIntOrNull() ?: 0

    /** A folder of problem folders to upload, each with a problem.yaml saying [version]. */
    private fun upload(version: String, vararg names: String): String {
        val dir = File(tempDir, "upload-${System.nanoTime()}")
        names.forEach { File(dir, "$it/data").mkdirs(); File(dir, "$it/problem.yaml").writeText("version: $version\n") }
        return dir.absolutePath
    }

    @Test
    fun `an upload commits every problem in it at once`() {
        gitService.addProblemsToRepo(pool, upload("1", "alpha", "beta"))

        assertEquals(1, commitCount())
        assertTrue(File(pool, "alpha/index.html").isFile)
        assertEquals("version: 1\n", File(pool, "beta/problem.yaml").readText())
    }

    @Test
    fun `uploading the same problems again makes no commit`() {
        gitService.addProblemsToRepo(pool, upload("1", "alpha"))
        gitService.addProblemsToRepo(pool, upload("1", "alpha"))

        assertEquals(1, commitCount())
    }

    @Test
    fun `an upload that fails part way leaves the pool as it was committed`() {
        gitService.addProblemsToRepo(pool, upload("1", "alpha"))
        // From here every commit fails, after the problems have been moved into the pool.
        File(pool, ".git/hooks/pre-commit").apply { writeText("#!/bin/sh\nexit 1\n"); setExecutable(true) }

        assertThrows(RuntimeException::class.java) { gitService.addProblemsToRepo(pool, upload("2", "alpha", "gamma")) }

        assertEquals("version: 1\n", File(pool, "alpha/problem.yaml").readText(), "the committed problem is back")
        assertFalse(File(pool, "gamma").exists(), "the new problem is gone")
        assertEquals("", git("status", "--porcelain"), "nothing is left staged or lying around")
        assertEquals(1, commitCount())
    }

    @Test
    fun `removing a problem commits its removal, and removing it again changes nothing`() {
        gitService.addProblemsToRepo(pool, upload("1", "alpha", "beta"))

        assertTrue(gitService.removeProblemFromRepo(pool, "alpha"))
        assertFalse(gitService.removeProblemFromRepo(pool, "alpha"))

        assertFalse(File(pool, "alpha").exists())
        assertEquals(2, commitCount())
    }
}
