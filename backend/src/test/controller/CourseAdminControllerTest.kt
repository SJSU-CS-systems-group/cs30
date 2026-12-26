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
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.time.LocalDate

/**
 * The admin endpoints the CLI calls: who gets in (the admin anywhere; a TA only to read their own
 * course), how a miss or a refusal is reported, and the result shape the CLI parses.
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

    // ==================== changes ====================

    @Test
    fun `only the admin token changes courses, students and TAs`() {
        val changes = listOf(
            mvc.put("/api/admin/courses") { contentType = MediaType("application", "yaml"); content = "sections: []" },
            mvc.delete("/api/admin/courses/CS30-F26-S1"),
            mvc.patch("/api/admin/courses/CS30-F26-S1/end-date?endDate=2026-12-20"),
            mvc.post("/api/admin/courses/CS30-F26-S1/students?email=amy@sjsu.edu"),
            mvc.delete("/api/admin/courses/CS30-F26-S1/students?email=amy@sjsu.edu"),
            mvc.post("/api/admin/courses/CS30-F26-S1/tas?email=ta2@sjsu.edu"),
            mvc.delete("/api/admin/courses/CS30-F26-S1/tas?email=ta2@sjsu.edu"),
        )
        // These requests were built without a token: each is 401.
        changes.forEach { it.andExpect { status { isUnauthorized() } } }

        // Even the course's own TA is refused.
        mvc.post("/api/admin/courses/CS30-F26-S1/students?email=amy@sjsu.edu") { header("Authorization", "Bearer ta") }
            .andExpect {
                status { isForbidden() }
                jsonPath("$.error") { value("Only the admin token can do this") }
            }
        mvc.put("/api/admin/courses") {
            header("Authorization", "Bearer ta")
            contentType = MediaType("application", "yaml")
            content = "sections: []"
        }.andExpect { status { isForbidden() } }
        verify(exactly = 0) { courseAdminService.addStudent(any(), any()) }
        verify(exactly = 0) { courseAdminService.applyCourseFile(any()) }
    }

    @Test
    fun `the admin adds a student, and adding them again is 200 with nothing changed`() {
        every { courseAdminService.addStudent("CS30-F26-S1", "amy@sjsu.edu") } returnsMany listOf(
            AdminOperationResult(messages = listOf("Added student amy@sjsu.edu to course CS30-F26-S1"), changed = true),
            AdminOperationResult(messages = listOf("Student amy@sjsu.edu is already enrolled in CS30-F26-S1")),
        )

        mvc.post("/api/admin/courses/CS30-F26-S1/students?email=amy@sjsu.edu") { header("Authorization", "Bearer admin") }
            .andExpect {
                status { isOk() }
                jsonPath("$.changed") { value(true) }
            }
        mvc.post("/api/admin/courses/CS30-F26-S1/students?email=amy@sjsu.edu") { header("Authorization", "Bearer admin") }
            .andExpect {
                status { isOk() }
                jsonPath("$.changed") { value(false) }
                jsonPath("$.messages[0]") { value("Student amy@sjsu.edu is already enrolled in CS30-F26-S1") }
            }
    }

    @Test
    fun `the course file is passed on as sent`() {
        val yaml = "startDate: 2026-09-01\nsections:\n  - code: CS30-F26-S1\n    number: 1\n"
        every { courseAdminService.applyCourseFile(yaml) } returns
            AdminOperationResult(messages = listOf("Added course: CS30-F26-S1 (Section 1)"), changed = true)

        mvc.put("/api/admin/courses") {
            header("Authorization", "Bearer admin")
            contentType = MediaType("application", "yaml")
            content = yaml
        }.andExpect {
            status { isOk() }
            jsonPath("$.messages[0]") { value("Added course: CS30-F26-S1 (Section 1)") }
        }
    }

    @Test
    fun `an empty course file, a bad date or an unparseable file is 400`() {
        every { courseAdminService.applyCourseFile("not: [yaml") } returns AdminOperationResult.invalid("Error parsing the course file: x")

        mvc.put("/api/admin/courses") {
            header("Authorization", "Bearer admin")
            contentType = MediaType("application", "yaml")
        }.andExpect {
            status { isBadRequest() }
            jsonPath("$.error") { value("The course file is empty") }
        }
        mvc.put("/api/admin/courses") {
            header("Authorization", "Bearer admin")
            contentType = MediaType("application", "yaml")
            content = "not: [yaml"
        }.andExpect { status { isBadRequest() } }
        mvc.patch("/api/admin/courses/CS30-F26-S1/end-date?endDate=12/20/2026") { header("Authorization", "Bearer admin") }
            .andExpect {
                status { isBadRequest() }
                jsonPath("$.error") { value("Invalid date: 12/20/2026 (expected yyyy-MM-dd)") }
            }
        verify(exactly = 0) { courseAdminService.changeEndDate(any(), any()) }
    }

    @Test
    fun `the end date reaches the service as a date`() {
        every { courseAdminService.changeEndDate("CS30-F26-S1", LocalDate.of(2026, 12, 20)) } returns
            AdminOperationResult(messages = listOf("Updated end date for CS30-F26-S1 to 2026-12-20"), changed = true)

        mvc.patch("/api/admin/courses/CS30-F26-S1/end-date?endDate=2026-12-20") { header("Authorization", "Bearer admin") }
            .andExpect { status { isOk() } }
    }

    @Test
    fun `removing a course that has not ended is 409`() {
        every { courseAdminService.removeCourse("CS30-F26-S1") } returns AdminOperationResult(
            errors = listOf("Cannot delete course CS30-F26-S1 because it has not ended yet"),
            outcome = AdminOutcome.REFUSED,
        )

        mvc.delete("/api/admin/courses/CS30-F26-S1") { header("Authorization", "Bearer admin") }.andExpect {
            status { isConflict() }
            jsonPath("$.error") { value("Cannot delete course CS30-F26-S1 because it has not ended yet") }
        }
    }
}
