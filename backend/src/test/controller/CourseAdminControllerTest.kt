package com.cs30.server.controller

import com.cs30.server.dto.AdminOperationResult
import com.cs30.server.dto.AdminOutcome
import com.cs30.server.models.CliToken
import com.cs30.server.models.CliTokenRole
import com.cs30.server.models.Course
import com.cs30.server.repository.CourseRepository
import com.cs30.server.service.CliTokenAuthorizer
import com.cs30.server.service.CliTokenService
import com.cs30.server.service.CourseAdminService
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.test.context.ContextConfiguration
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get

/**
 * The read-only admin endpoints the CLI calls: who gets in (the admin anywhere, a TA only on their
 * own course), how a miss is reported, and the result shape the CLI parses.
 */
@WebMvcTest
@ContextConfiguration(classes = [CourseAdminController::class, CliTokenAuthorizer::class, CourseAdminControllerTest.Mocks::class])
@AutoConfigureMockMvc(addFilters = false)
class CourseAdminControllerTest {

    @TestConfiguration
    class Mocks {
        @Bean fun cliTokenService(): CliTokenService = mockk()
        @Bean fun courseRepository(): CourseRepository = mockk()
        @Bean fun courseAdminService(): CourseAdminService = mockk()
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var cliTokenService: CliTokenService
    @Autowired lateinit var courseRepository: CourseRepository
    @Autowired lateinit var courseAdminService: CourseAdminService

    private val admin = CliToken(email = "admin@sjsu.edu", role = CliTokenRole.ADMIN)
    private val ta = CliToken(email = "ta@sjsu.edu", role = CliTokenRole.TA)

    @BeforeEach
    fun reset() {
        clearMocks(cliTokenService, courseRepository, courseAdminService)
        every { cliTokenService.resolveAuthorization(any()) } returns null
        every { cliTokenService.resolveAuthorization("Bearer admin") } returns admin
        every { cliTokenService.resolveAuthorization("Bearer ta") } returns ta
        every { courseRepository.findByTaEmail("ta@sjsu.edu") } returns listOf(Course(code = "CS30-F26-S1", section = 1))
    }

    @Test
    fun `no token is 401 and nothing is read`() {
        mvc.get("/api/admin/courses/CS30-F26-S1").andExpect {
            status { isUnauthorized() }
            jsonPath("$.error") { value("Valid CLI token required") }
        }
        verify(exactly = 0) { courseAdminService.findCourse(any()) }
    }

    @Test
    fun `the admin reads a course as a result the CLI parses`() {
        every { courseAdminService.findCourse("CS30-F26-S1") } returns
            AdminOperationResult(messages = listOf("Course: CS30-F26-S1 (Section 1)"))

        mvc.get("/api/admin/courses/CS30-F26-S1") {
            header("Authorization", "Bearer admin")
            header("X-Request-Id", "req-1")
        }.andExpect {
            status { isOk() }
            jsonPath("$.messages[0]") { value("Course: CS30-F26-S1 (Section 1)") }
            jsonPath("$.errors.length()") { value(0) }
            jsonPath("$.changed") { value(false) }
            jsonPath("$.outcome") { doesNotExist() }
        }
    }

    @Test
    fun `an unknown course is 404 with the reason in both errors and error`() {
        every { courseAdminService.findCourse("NOPE") } returns AdminOperationResult.notFound("Course not found: NOPE")

        mvc.get("/api/admin/courses/NOPE") { header("Authorization", "Bearer admin") }.andExpect {
            status { isNotFound() }
            jsonPath("$.errors[0]") { value("Course not found: NOPE") }
            jsonPath("$.error") { value("Course not found: NOPE") }
        }
    }

    @Test
    fun `a TA reaches their own course but not another, nor a missing one`() {
        every { courseAdminService.findCourse("CS30-F26-S1") } returns AdminOperationResult(messages = listOf("ok"))
        mvc.get("/api/admin/courses/CS30-F26-S1") { header("Authorization", "Bearer ta") }.andExpect {
            status { isOk() }
        }

        for (code in listOf("CS30-F26-S2", "NOPE")) {
            mvc.get("/api/admin/courses/$code/validation") { header("Authorization", "Bearer ta") }.andExpect {
                status { isForbidden() }
                jsonPath("$.error") { value("This token is not the TA for $code") }
            }
        }
        verify(exactly = 0) { courseAdminService.validateCourse(any()) }
    }

    @Test
    fun `a TA's student lookup is narrowed to the TA's own courses`() {
        every { courseAdminService.findStudent("amy@sjsu.edu", "ta@sjsu.edu") } returns
            AdminOperationResult(messages = listOf("Student: amy@sjsu.edu"))
        every { courseAdminService.findStudent("amy@sjsu.edu", null) } returns
            AdminOperationResult(messages = listOf("Student: amy@sjsu.edu (all)"))

        mvc.get("/api/admin/students?email=amy@sjsu.edu") { header("Authorization", "Bearer ta") }.andExpect {
            jsonPath("$.messages[0]") { value("Student: amy@sjsu.edu") }
        }
        mvc.get("/api/admin/students?email=amy@sjsu.edu") { header("Authorization", "Bearer admin") }.andExpect {
            jsonPath("$.messages[0]") { value("Student: amy@sjsu.edu (all)") }
        }
    }

    @Test
    fun `export answers with the course yml as text, and a miss as a 404 result`() {
        every { courseAdminService.exportCourse("CS30-F26-S1") } returns "sections:\n- code: \"CS30-F26-S1\"\n"
        mvc.get("/api/admin/courses/CS30-F26-S1/export") {
            header("Authorization", "Bearer admin")
            header("Accept", "text/yaml")
        }.andExpect {
            status { isOk() }
            content { contentTypeCompatibleWith("text/yaml") }
            content { string("sections:\n- code: \"CS30-F26-S1\"\n") }
        }

        every { courseAdminService.exportCourse("NOPE") } returns null
        mvc.get("/api/admin/courses/NOPE/export") { header("Authorization", "Bearer admin") }.andExpect {
            status { isNotFound() }
            jsonPath("$.error") { value("Course not found: NOPE") }
        }
    }

    @Test
    fun `an export refused or missed still answers with the JSON error, as the CLI asks for both`() {
        every { courseAdminService.exportCourse("NOPE") } returns null
        val accept = "text/yaml, application/json"

        mvc.get("/api/admin/courses/CS30-F26-S2/export") {
            header("Authorization", "Bearer ta")
            header("Accept", accept)
        }.andExpect {
            status { isForbidden() }
            jsonPath("$.error") { value("This token is not the TA for CS30-F26-S2") }
        }
        mvc.get("/api/admin/courses/NOPE/export") {
            header("Authorization", "Bearer admin")
            header("Accept", accept)
        }.andExpect {
            status { isNotFound() }
            jsonPath("$.error") { value("Course not found: NOPE") }
        }
    }

    @Test
    fun `a validation that finds missing problems is still 200, with the finding as an error`() {
        every { courseAdminService.validateCourse("CS30-F26-S1") } returns AdminOperationResult(
            messages = listOf("  ✗ gone (MISSING)"),
            errors = listOf("Missing problems (1): gone"),
            outcome = AdminOutcome.DONE,
        )

        mvc.get("/api/admin/courses/CS30-F26-S1/validation") { header("Authorization", "Bearer admin") }.andExpect {
            status { isOk() }
            jsonPath("$.errors[0]") { value("Missing problems (1): gone") }
        }
    }

    @Test
    fun `a refused operation is 409`() {
        every { courseAdminService.validateCourse("CS30-F26-S1") } returns
            AdminOperationResult(errors = listOf("CS30-F26-S1 does not have a problem git repository configured"))

        mvc.get("/api/admin/courses/CS30-F26-S1/validation") { header("Authorization", "Bearer admin") }.andExpect {
            status { isConflict() }
        }
    }
}
