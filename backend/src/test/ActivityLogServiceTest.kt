import com.cs30.server.controller.ActivityController
import com.cs30.server.models.Course
import com.cs30.server.models.LoginSession
import com.cs30.server.service.ActivityLogService
import com.cs30.server.service.CourseAccessService
import com.cs30.server.service.GitService
import com.cs30.server.service.LogoutActivityLogHook
import com.cs30.server.service.LogoutEvent
import com.cs30.server.service.StudentIdentityService
import data.LockdownViolation
import data.ViolationKind
import io.mockk.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest

class ActivityLogServiceTest {

    private val email = "student@sjsu.edu"
    private val row = slot<String>()
    private val gitService = mockk<GitService>(relaxed = true) {
        every { appendActivityLog(any(), any(), any(), any(), capture(row)) } just Runs
    }
    private val courseAccess = mockk<CourseAccessService> {
        every { coursesFor(email) } returns listOf(mockk<Course>(relaxed = true))
    }
    private val service = ActivityLogService(gitService, courseAccess)

    @Test
    fun `an event is logged as TOKEN@IP using the address of the request`() {
        val identity = mockk<StudentIdentityService> {
            every { resolve(any()) } returns email
            every { platform(any()) } returns "web"
            every { token(any()) } returns "tok"
        }
        val request = MockHttpServletRequest().apply { remoteAddr = "10.0.0.9" }

        ActivityController(identity, service)
            .recordEvent("backwards", LockdownViolation(ViolationKind.FocusLoss, 1L), "Bearer tok", request)

        assertTrue(row.captured.startsWith("\"tok@10.0.0.9\","), row.captured)
        assertTrue(row.captured.endsWith(",web,\"backwards\",FocusLoss,\"\""), row.captured)
    }

    @Test
    fun `a logout is logged as TOKEN@IP using the address of the logout event`() {
        val session = LoginSession(token = "tok", studentEmail = email, ipAddress = "10.0.0.1", platform = "web")

        LogoutActivityLogHook(service).onLogout(LogoutEvent(session, "explicit logout", "2001:db8::1"))

        assertTrue(row.captured.startsWith("\"tok@2001:db8::1\","), row.captured)
    }
}
