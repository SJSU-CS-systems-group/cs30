package cli

import com.cs30.cli.CliApplication
import com.cs30.server.service.CliTokenService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.transaction.annotation.Transactional
import picocli.CommandLine.IFactory
import java.io.ByteArrayOutputStream
import java.io.PrintStream

@SpringBootTest(classes = [CliApplication::class])
@Transactional
class CliApplicationGatingTest {

    @Autowired
    lateinit var factory: IFactory

    @Autowired
    lateinit var cliTokenService: CliTokenService

    private fun captureStderr(block: () -> Unit): String {
        val original = System.err
        val buffer = ByteArrayOutputStream()
        System.setErr(PrintStream(buffer))
        try {
            block()
        } finally {
            System.setErr(original)
        }
        return buffer.toString()
    }

    // The commands still run in-process (addlab and the rest, until #292's last phase) need a
    // valid token of any role. Which role may do what is the server's call: CliTokenAuthorizer.

    @Test
    fun `no token rejects a real command`() {
        val app = CliApplication(factory, cliTokenService, "")
        val stderr = captureStderr { app.run("addlab", "--lab-file", "/nonexistent.yml") }
        assertEquals(1, app.getExitCode())
        assertTrue(stderr.contains("A valid CLI token is required"), "unexpected stderr: $stderr")
    }

    @Test
    fun `garbage token rejects a real command`() {
        val app = CliApplication(factory, cliTokenService, "not-a-real-token")
        val stderr = captureStderr { app.run("addlab", "--lab-file", "/nonexistent.yml") }
        assertEquals(1, app.getExitCode())
        assertTrue(stderr.contains("A valid CLI token is required"), "unexpected stderr: $stderr")
    }

    @Test
    fun `a TA token reaches the command itself`() {
        val ta = cliTokenService.getOrCreateTaToken("ta-gating-1@test.edu")
        val app = CliApplication(factory, cliTokenService, ta.rawToken!!)
        val stderr = captureStderr { app.run("addlab", "--lab-file", "/nonexistent.yml") }
        // It fails on the missing file, past the token check.
        assertTrue(stderr.contains("File not found"), "expected to reach the command's own file check: $stderr")
    }

    @Test
    fun `the admin token reaches the command itself`() {
        // reset, not getOrCreate: the context (and its database) is shared with other test classes,
        // and getOrCreate hands back the raw value only to whichever test creates the token first.
        val admin = cliTokenService.resetAdminToken("admin-gating-1@test.edu")
        val app = CliApplication(factory, cliTokenService, admin.rawToken!!)
        val stderr = captureStderr { app.run("addlab", "--lab-file", "/nonexistent.yml") }
        assertTrue(stderr.contains("File not found"), "expected to reach the command's own file check: $stderr")
    }

    @Test
    fun `--help bypasses the token gate entirely`() {
        val app = CliApplication(factory, cliTokenService, "")
        captureStderr { app.run("--help") }
        assertEquals(0, app.getExitCode())
    }
}
