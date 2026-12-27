package com.cs30.server.controller

import com.cs30.server.dto.AdminOperationResult
import com.cs30.server.dto.LabFileInput
import com.cs30.server.dto.LabHealthReport
import com.cs30.server.dto.LabRef
import com.cs30.server.models.CliToken
import com.cs30.server.models.CliTokenRole
import com.cs30.server.models.Course
import com.cs30.server.repository.CourseRepository
import com.cs30.server.service.CliTokenAuthorizer
import com.cs30.server.service.CliTokenService
import com.cs30.server.service.CourseAdminService
import com.cs30.server.service.CourseYamlService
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
import org.springframework.http.MediaType
import org.springframework.test.context.ContextConfiguration
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.put
import java.time.LocalDateTime

/**
 * The lab and problem-pool endpoints the CLI calls: the admin acts on any course, a TA on their
 * own (including a lab file naming another course), and the health check lists then checks labs.
 */
@WebMvcTest
@ContextConfiguration(
    classes = [LabAdminController::class, ProblemAdminController::class, CliTokenAuthorizer::class, LabAdminControllerTest.Mocks::class]
)
@AutoConfigureMockMvc(addFilters = false)
class LabAdminControllerTest {

    @TestConfiguration
    class Mocks {
        @Bean fun cliTokenService(): CliTokenService = mockk()
        @Bean fun courseRepository(): CourseRepository = mockk()
        @Bean fun courseAdminService(): CourseAdminService = mockk()
        @Bean fun courseYamlService(): CourseYamlService = mockk()
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var cliTokenService: CliTokenService
    @Autowired lateinit var courseRepository: CourseRepository
    @Autowired lateinit var courseAdminService: CourseAdminService
    @Autowired lateinit var courseYamlService: CourseYamlService

    private val admin = CliToken(email = "admin@sjsu.edu", role = CliTokenRole.ADMIN)
    private val ta = CliToken(email = "ta@sjsu.edu", role = CliTokenRole.TA)
    private val opens = LocalDateTime.of(2026, 10, 1, 17, 0)

    private fun labFile(code: String) = LabFileInput(code, 2, opens, opens.plusHours(1))

    @BeforeEach
    fun reset() {
        clearMocks(cliTokenService, courseRepository, courseAdminService, courseYamlService)
        every { cliTokenService.resolveAuthorization(any()) } returns null
        every { cliTokenService.resolveAuthorization("Bearer admin") } returns admin
        every { cliTokenService.resolveAuthorization("Bearer ta") } returns ta
        every { courseRepository.findByTaEmail("ta@sjsu.edu") } returns listOf(Course(code = "CS30-F26-S1", section = 1))
    }

    @Test
    fun `a TA sets a lab in their own course, but not in another named inside the file`() {
        every { courseYamlService.parseLabFile("own") } returns labFile("CS30-F26-S1")
        every { courseYamlService.parseLabFile("other") } returns labFile("CS30-F26-S2")
        every { courseAdminService.addLab(labFile("CS30-F26-S1")) } returns
            AdminOperationResult(messages = listOf("Added Lab 2 to CS30-F26-S1 with 0 problem(s)"), changed = true)

        mvc.put("/api/admin/labs") {
            header("Authorization", "Bearer ta"); contentType = MediaType("application", "yaml"); content = "own"
        }.andExpect {
            status { isOk() }
            jsonPath("$.messages[0]") { value("Added Lab 2 to CS30-F26-S1 with 0 problem(s)") }
        }
        mvc.put("/api/admin/labs") {
            header("Authorization", "Bearer ta"); contentType = MediaType("application", "yaml"); content = "other"
        }.andExpect {
            status { isForbidden() }
            jsonPath("$.error") { value("This token is not the TA for CS30-F26-S2") }
        }
        verify(exactly = 0) { courseAdminService.addLab(labFile("CS30-F26-S2")) }
    }

    @Test
    fun `a lab file is read only for a valid token, and one that does not parse is 400`() {
        every { courseYamlService.parseLabFile("bad") } throws IllegalArgumentException("no code")

        mvc.put("/api/admin/labs") { contentType = MediaType("application", "yaml"); content = "bad" }
            .andExpect { status { isUnauthorized() } }
        verify(exactly = 0) { courseYamlService.parseLabFile(any()) }

        mvc.put("/api/admin/labs") {
            header("Authorization", "Bearer admin"); contentType = MediaType("application", "yaml"); content = "bad"
        }.andExpect {
            status { isBadRequest() }
            jsonPath("$.error") { value("Error parsing the lab file: no code") }
        }
    }

    @Test
    fun `cancelling a lab and changing a problem's language need the course`() {
        every { courseAdminService.cancelLab("CS30-F26-S1", 2) } returns
            AdminOperationResult(messages = listOf("Removed Lab 2 from schedule"), changed = true)
        every { courseAdminService.updateProblemLanguage("CS30-F26-S1", 1, "hello", "Java") } returns
            AdminOperationResult.notFound("Problem 'hello' not found in Lab 1 of CS30-F26-S1")

        mvc.delete("/api/admin/courses/CS30-F26-S1/labs/2") { header("Authorization", "Bearer ta") }
            .andExpect { status { isOk() } }
        mvc.patch("/api/admin/courses/CS30-F26-S1/labs/1/problems/hello/language?language=Java") { header("Authorization", "Bearer ta") }
            .andExpect { status { isNotFound() } }
        mvc.delete("/api/admin/courses/CS30-F26-S2/labs/2") { header("Authorization", "Bearer ta") }
            .andExpect { status { isForbidden() } }
    }

    @Test
    fun `the labs to check are the TA's own unless a course is named`() {
        every { courseAdminService.labsToCheck(null, "ta@sjsu.edu", any()) } returns listOf(LabRef("CS30-F26-S1", 1, 2, opens))
        every { courseAdminService.labsToCheck(null, null, any()) } returns emptyList()

        mvc.get("/api/admin/labs") { header("Authorization", "Bearer ta") }.andExpect {
            status { isOk() }
            jsonPath("$[0].code") { value("CS30-F26-S1") }
            jsonPath("$[0].labNumber") { value(2) }
        }
        mvc.get("/api/admin/labs") { header("Authorization", "Bearer admin") }.andExpect {
            jsonPath("$.length()") { value(0) }
        }
        mvc.get("/api/admin/labs?code=CS30-F26-S2") { header("Authorization", "Bearer ta") }
            .andExpect { status { isForbidden() } }
    }

    @Test
    fun `a lab's health is the report LabHealthService gives`() {
        every { courseAdminService.checkLab("CS30-F26-S1", 2) } returns LabHealthReport(
            courseId = "id-1", labNumber = 2, ok = true, judgeReachable = true, judgeReady = true, problems = emptyList(),
        )

        mvc.get("/api/admin/courses/CS30-F26-S1/labs/2/health") { header("Authorization", "Bearer admin") }.andExpect {
            status { isOk() }
            jsonPath("$.ok") { value(true) }
        }
    }

    @Test
    fun `removing a problem goes to the course's pool, for the course's TA too`() {
        every { courseAdminService.removeProblem("CS30-F26-S1", "hello") } returns
            AdminOperationResult(messages = listOf("Removed problem 'hello' from /repos/problems"), changed = true)

        mvc.delete("/api/admin/courses/CS30-F26-S1/problems/hello") { header("Authorization", "Bearer ta") }.andExpect {
            status { isOk() }
            jsonPath("$.changed") { value(true) }
        }
        mvc.delete("/api/admin/courses/CS30-F26-S2/problems/hello") { header("Authorization", "Bearer ta") }
            .andExpect { status { isForbidden() } }
    }
}
