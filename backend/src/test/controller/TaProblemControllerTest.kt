package com.cs30.server.controller

import com.cs30.server.models.CliToken
import com.cs30.server.models.CliTokenRole
import com.cs30.server.models.Course
import com.cs30.server.repository.CourseRepository
import com.cs30.server.service.CliTokenAuthorizer
import com.cs30.server.service.CliTokenService
import com.cs30.server.service.GitService
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.verify
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.context.ContextConfiguration
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.multipart
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Who may upload problems: before #292 any valid token could upload to any course. */
@WebMvcTest
@ContextConfiguration(classes = [TaProblemController::class, CliTokenAuthorizer::class, TaProblemControllerTest.Mocks::class])
@AutoConfigureMockMvc(addFilters = false)
class TaProblemControllerTest {

    @TestConfiguration
    class Mocks {
        @Bean fun cliTokenService(): CliTokenService = mockk()
        @Bean fun courseRepository(): CourseRepository = mockk()
        @Bean fun gitService(): GitService = mockk()
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var cliTokenService: CliTokenService
    @Autowired lateinit var courseRepository: CourseRepository
    @Autowired lateinit var gitService: GitService

    private val s1 = Course(code = "CS30-F26-S1", section = 1, problemGitRepo = "/repos/problems")
    private val s2 = Course(code = "CS30-F26-S2", section = 2, problemGitRepo = "/repos/problems")

    @BeforeEach
    fun reset() {
        clearMocks(cliTokenService, courseRepository, gitService)
        every { cliTokenService.resolveAuthorization(any()) } returns null
        every { cliTokenService.resolveAuthorization("Bearer admin") } returns
            CliToken(email = "admin@sjsu.edu", role = CliTokenRole.ADMIN)
        every { cliTokenService.resolveAuthorization("Bearer ta") } returns
            CliToken(email = "ta@sjsu.edu", role = CliTokenRole.TA)
        every { courseRepository.findByTaEmail("ta@sjsu.edu") } returns listOf(s1)
        every { courseRepository.findByCode("CS30-F26-S1") } returns s1
        every { courseRepository.findByCode("CS30-F26-S2") } returns s2
        every { gitService.addProblemToRepo(any(), any()) } just runs
    }

    private fun problemZip(): MockMultipartFile {
        val bytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("babyshark/problem.yaml"))
                zip.write("name: babyshark\n".toByteArray())
                zip.closeEntry()
            }
        }.toByteArray()
        return MockMultipartFile("file", "babyshark.zip", "application/zip", bytes)
    }

    private fun upload(code: String, token: String?) = mvc.multipart("/api/ta/problems/upload") {
        file(problemZip())
        param("courseCode", code)
        token?.let { header("Authorization", "Bearer $it") }
    }

    @Test
    fun `a TA uploads to their own course`() {
        upload("CS30-F26-S1", "ta").andExpect {
            status { isOk() }
            jsonPath("$.problemName") { value("babyshark") }
        }
        verify(exactly = 1) { gitService.addProblemToRepo("/repos/problems", any()) }
    }

    @Test
    fun `a TA cannot upload to another course`() {
        upload("CS30-F26-S2", "ta").andExpect {
            status { isForbidden() }
            jsonPath("$.error") { value("This token is not the TA for CS30-F26-S2") }
        }
        verify(exactly = 0) { gitService.addProblemToRepo(any(), any()) }
    }

    @Test
    fun `the admin uploads anywhere, and no token is 401`() {
        upload("CS30-F26-S2", "admin").andExpect { status { isOk() } }
        upload("CS30-F26-S2", null).andExpect { status { isUnauthorized() } }
    }
}
