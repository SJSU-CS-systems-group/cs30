import com.cs30.server.dto.AdminOutcome
import com.cs30.server.models.Course
import com.cs30.server.models.Problem
import com.cs30.server.models.ScheduledLab
import com.cs30.server.repository.CourseRepository
import com.cs30.server.service.CourseAdminService
import com.cs30.server.service.CourseService
import com.cs30.server.service.CourseYamlService
import com.cs30.server.service.GitService
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

/** What each read-only admin operation answers, found or not. Who may ask is CourseAdminControllerTest's job. */
class CourseAdminServiceTest {

    private lateinit var courseRepository: CourseRepository
    private lateinit var courseService: CourseService
    private lateinit var courseYamlService: CourseYamlService
    private lateinit var gitService: GitService
    private lateinit var service: CourseAdminService

    @BeforeEach
    fun setUp() {
        courseRepository = mockk(relaxed = true)
        courseService = mockk { every { currentOrFutureCoursesSuffix() } returns "" }
        courseYamlService = mockk()
        gitService = mockk()
        service = CourseAdminService(courseRepository, courseService, courseYamlService, gitService)
    }

    private fun course(code: String, section: Int = 1, vararg problems: String) = Course(
        code = code,
        section = section,
        startDate = LocalDateTime.of(2026, 9, 1, 0, 0),
        endDate = LocalDateTime.of(2026, 12, 15, 0, 0),
        problemGitRepo = "/repos/problems",
        studentGitRepo = "/repos/students",
    ).apply {
        if (problems.isNotEmpty()) {
            addLab(ScheduledLab(labNumber = 1).apply { problems.forEach { addProblem(Problem(name = it)) } })
        }
    }

    @Test
    fun `findCourse lists the course's settings and roster`() {
        val course = course("CS30-F26-S1").apply { students.add("amy@sjsu.edu") }
        every { courseRepository.findByCode("CS30-F26-S1") } returns course

        val result = service.findCourse("CS30-F26-S1")

        assertEquals(AdminOutcome.DONE, result.outcome)
        assertEquals("Course: CS30-F26-S1 (Section 1)", result.messages.first())
        assertTrue(result.messages.contains("    - amy@sjsu.edu"), result.messages.toString())
        assertTrue(result.errors.isEmpty())
    }

    @Test
    fun `findCourse of an unknown code is not found`() {
        every { courseRepository.findByCode("CS99") } returns null

        val result = service.findCourse("CS99")

        assertEquals(AdminOutcome.NOT_FOUND, result.outcome)
        assertEquals(listOf("Course not found: CS99"), result.errors)
    }

    @Test
    fun `findStudent lists every course for the admin, only the TA's own for a TA`() {
        val s1 = course("CS30-F26-S1")
        val s2 = course("CS30-F26-S2", 2)
        every { courseRepository.findByStudentEmail("amy@sjsu.edu") } returns listOf(s2, s1)
        every { courseRepository.findByTaEmail("ta@sjsu.edu") } returns listOf(s2)

        val forAdmin = service.findStudent("amy@sjsu.edu")
        assertEquals(
            listOf("Student: amy@sjsu.edu", "Enrolled in 2 course(s):", "  - CS30-F26-S1 (Section 1)", "  - CS30-F26-S2 (Section 2)"),
            forAdmin.messages,
        )

        val forTa = service.findStudent("amy@sjsu.edu", taEmail = "ta@sjsu.edu")
        assertEquals(listOf("Student: amy@sjsu.edu", "Enrolled in 1 course(s):", "  - CS30-F26-S2 (Section 2)"), forTa.messages)
    }

    @Test
    fun `findStudent with no visible course is not found`() {
        every { courseRepository.findByStudentEmail("amy@sjsu.edu") } returns listOf(course("CS30-F26-S1"))
        every { courseRepository.findByTaEmail("ta@sjsu.edu") } returns emptyList()

        val result = service.findStudent("amy@sjsu.edu", taEmail = "ta@sjsu.edu")

        assertEquals(AdminOutcome.NOT_FOUND, result.outcome)
        assertEquals(listOf("No courses found for student: amy@sjsu.edu"), result.errors)
    }

    @Test
    fun `exportCourse renders every course in the course's student repo`() {
        val s1 = course("CS30-F26-S1")
        val s2 = course("CS30-F26-S2", 2)
        every { courseRepository.findByCode("CS30-F26-S2") } returns s2
        every { courseYamlService.findCoursesInRepo("/repos/students") } returns listOf(s1, s2)
        every { courseYamlService.render(listOf(s1, s2)) } returns "sections: [...]\n"

        assertEquals("sections: [...]\n", service.exportCourse("CS30-F26-S2"))
        every { courseRepository.findByCode("CS99") } returns null
        assertNull(service.exportCourse("CS99"))
    }

    @Test
    fun `validateCourse passes when every problem is in the pool`() {
        every { courseRepository.findByCode("CS30-F26-S1") } returns course("CS30-F26-S1", 1, "babyshark", "tenkinds")
        every { gitService.problemExistsInRepo("/repos/problems", any()) } returns true

        val result = service.validateCourse("CS30-F26-S1")

        assertTrue(result.errors.isEmpty())
        assertTrue(result.messages.containsAll(listOf("  ✓ babyshark", "  ✓ tenkinds", "All problems exist in the git repo.")))
    }

    @Test
    fun `validateCourse reports missing problems as an error, but the check itself is done`() {
        every { courseRepository.findByCode("CS30-F26-S1") } returns course("CS30-F26-S1", 1, "babyshark", "gone")
        every { gitService.problemExistsInRepo("/repos/problems", "babyshark") } returns true
        every { gitService.problemExistsInRepo("/repos/problems", "gone") } returns false

        val result = service.validateCourse("CS30-F26-S1")

        assertEquals(AdminOutcome.DONE, result.outcome)
        assertTrue(result.messages.contains("  ✗ gone (MISSING)"), result.messages.toString())
        assertEquals(listOf("Missing problems (1): gone"), result.errors)
    }

    @Test
    fun `validateCourse refuses a course without a problem repo`() {
        every { courseRepository.findByCode("CS30-F26-S1") } returns course("CS30-F26-S1").copy(problemGitRepo = "")

        val result = service.validateCourse("CS30-F26-S1")

        assertEquals(AdminOutcome.REFUSED, result.outcome)
        assertEquals(listOf("CS30-F26-S1 does not have a problem git repository configured"), result.errors)
    }
}
