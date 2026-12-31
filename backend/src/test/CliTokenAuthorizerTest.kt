import com.cs30.server.models.CliToken
import com.cs30.server.models.CliTokenRole
import com.cs30.server.models.Course
import com.cs30.server.repository.CourseRepository
import com.cs30.server.service.CliTokenAccess
import com.cs30.server.service.CliTokenAuthorizer
import com.cs30.server.service.CliTokenService
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus

/** Every role against every check: the rules the CLI used to enforce on itself now live here alone. */
class CliTokenAuthorizerTest {

    private val admin = CliToken(email = "admin@sjsu.edu", role = CliTokenRole.ADMIN)
    private val ta = CliToken(email = "ta@sjsu.edu", role = CliTokenRole.TA)
    private val professor = CliToken(email = "prof@sjsu.edu", role = CliTokenRole.PROFESSOR)

    private lateinit var authorizer: CliTokenAuthorizer

    @BeforeEach
    fun setUp() {
        val tokens = mockk<CliTokenService> {
            every { resolveAuthorization(any()) } returns null
            every { resolveAuthorization("Bearer admin") } returns admin
            every { resolveAuthorization("Bearer ta") } returns ta
            every { resolveAuthorization("Bearer prof") } returns professor
        }
        val courses = mockk<CourseRepository> {
            every { findByTaEmail("ta@sjsu.edu") } returns listOf(
                Course(code = "CS30-F26-S1", section = 1, students = mutableSetOf("amy@sjsu.edu")),
            )
        }
        authorizer = CliTokenAuthorizer(tokens, courses)
    }

    private fun CliTokenAccess.status(): HttpStatus? = (this as? CliTokenAccess.Denied)?.status

    @Test
    fun `a missing or unknown token is 401 for every check`() {
        for (header in listOf(null, "Bearer junk")) {
            assertEquals(HttpStatus.UNAUTHORIZED, authorizer.authorize(header).status())
            assertEquals(HttpStatus.UNAUTHORIZED, authorizer.authorizeAdmin(header).status())
            assertEquals(HttpStatus.UNAUTHORIZED, authorizer.authorizeCourse(header, "CS30-F26-S1").status())
            assertEquals(HttpStatus.UNAUTHORIZED, authorizer.authorizeStudentChange(header, "amy@sjsu.edu").status())
        }
    }

    @Test
    fun `a professor token is refused everywhere`() {
        assertEquals(HttpStatus.FORBIDDEN, authorizer.authorize("Bearer prof").status())
        assertEquals(HttpStatus.FORBIDDEN, authorizer.authorizeAdmin("Bearer prof").status())
        assertEquals(HttpStatus.FORBIDDEN, authorizer.authorizeCourse("Bearer prof", "CS30-F26-S1").status())
    }

    @Test
    fun `the admin passes every check, on any course`() {
        assertEquals(CliTokenAccess.Granted(admin), authorizer.authorize("Bearer admin"))
        assertEquals(CliTokenAccess.Granted(admin), authorizer.authorizeAdmin("Bearer admin"))
        assertEquals(CliTokenAccess.Granted(admin), authorizer.authorizeCourse("Bearer admin", "ANY-CODE"))
        assertEquals(CliTokenAccess.Granted(admin), authorizer.authorizeStudentChange("Bearer admin", "anyone@sjsu.edu"))
    }

    @Test
    fun `a TA passes the general check but not the admin-only one`() {
        assertEquals(CliTokenAccess.Granted(ta), authorizer.authorize("Bearer ta"))
        val denied = authorizer.authorizeAdmin("Bearer ta") as CliTokenAccess.Denied
        assertEquals(HttpStatus.FORBIDDEN, denied.status)
        assertEquals("Only the admin token can do this", denied.message)
    }

    @Test
    fun `a TA reaches only their own course, and a missing course looks the same as someone else's`() {
        assertEquals(CliTokenAccess.Granted(ta), authorizer.authorizeCourse("Bearer ta", "CS30-F26-S1"))

        for (code in listOf("CS30-F26-S2", "NO-SUCH-COURSE")) {
            val denied = authorizer.authorizeCourse("Bearer ta", code) as CliTokenAccess.Denied
            assertEquals(HttpStatus.FORBIDDEN, denied.status)
            assertEquals("This token is not the TA for $code", denied.message)
        }
    }

    @Test
    fun `a TA may change only what concerns a student in their own course`() {
        assertEquals(CliTokenAccess.Granted(ta), authorizer.authorizeStudentChange("Bearer ta", "AMY@sjsu.edu"))
        val denied = authorizer.authorizeStudentChange("Bearer ta", "zed@sjsu.edu") as CliTokenAccess.Denied
        assertEquals(HttpStatus.FORBIDDEN, denied.status)
        assertTrue(denied.message.endsWith("and zed@sjsu.edu is not"), denied.message)
    }

    @Test
    fun `a refusal becomes the error response the CLI prints`() {
        val response = (authorizer.authorizeCourse("Bearer ta", "CS30-F26-S2") as CliTokenAccess.Denied).response
        assertEquals(HttpStatus.FORBIDDEN, response.statusCode)
        assertEquals(mapOf("error" to "This token is not the TA for CS30-F26-S2"), response.body)
    }
}
