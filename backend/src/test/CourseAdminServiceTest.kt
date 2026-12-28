import com.cs30.server.dto.AdminOutcome
import com.cs30.server.dto.CourseInput
import com.cs30.server.dto.LabFileInput
import com.cs30.server.dto.LabInput
import com.cs30.server.dto.LabRef
import com.cs30.server.dto.ProblemInput
import com.cs30.server.dto.SectionInput
import com.cs30.server.models.Course
import com.cs30.server.models.Problem
import com.cs30.server.models.ScheduledLab
import com.cs30.server.repository.CourseRepository
import com.cs30.server.service.AppTimeZoneService
import com.cs30.server.service.CourseAdminService
import com.cs30.server.service.CourseChange
import com.cs30.server.service.CourseService
import com.cs30.server.service.CourseYamlService
import com.cs30.server.service.GitService
import com.cs30.server.service.LabHealthService
import com.cs30.server.service.LabService
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** What each admin operation answers, and that changes sharing a course.yml run one at a time. Who may ask is CourseAdminControllerTest's job. */
class CourseAdminServiceTest {

    private lateinit var courseRepository: CourseRepository
    private lateinit var courseService: CourseService
    private lateinit var courseYamlService: CourseYamlService
    private lateinit var gitService: GitService
    private lateinit var labService: LabService
    private lateinit var labHealthService: LabHealthService
    private lateinit var service: CourseAdminService

    @BeforeEach
    fun setUp() {
        courseRepository = mockk(relaxed = true)
        courseService = mockk { every { currentOrFutureCoursesSuffix() } returns "" }
        courseYamlService = mockk()
        gitService = mockk()
        val zone = AppTimeZoneService("America/Los_Angeles")
        labService = mockk()
        labHealthService = mockk()
        service = CourseAdminService(courseRepository, courseService, courseYamlService, gitService, zone, labService, labHealthService)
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
    fun `findCourse shows lab times where the course is taught, not in UTC`() {
        val course = course("CS30-F26-S1").apply {
            addLab(ScheduledLab(labNumber = 1, startDateTime = LocalDateTime.of(2026, 12, 27, 18, 0), endDateTime = LocalDateTime.of(2026, 12, 27, 20, 0)))
        }
        every { courseRepository.findByCode("CS30-F26-S1") } returns course

        val result = service.findCourse("CS30-F26-S1")

        // Los Angeles is eight hours behind UTC in December.
        assertTrue(
            result.messages.contains("    - Lab 1: 2026-12-27T10:00 to 2026-12-27T12:00 (America/Los_Angeles)"),
            result.messages.toString(),
        )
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

    // ==================== changes ====================

    private fun courseInput(problemGitRepo: String = "") = CourseInput(
        startDate = LocalDate.of(2026, 9, 1),
        endDate = LocalDate.of(2026, 12, 15),
        studentGitRepo = "/repos/students",
        problemGitRepo = problemGitRepo,
    )

    @Test
    fun `each kind of course change maps to its outcome`() {
        every { courseRepository.findByCode("CS30-F26-S1") } returns course("CS30-F26-S1")
        every { courseService.addStudentToCourse("CS30-F26-S1", "new@sjsu.edu") } returns CourseChange.Changed("Added")
        every { courseService.addStudentToCourse("CS30-F26-S1", "amy@sjsu.edu") } returns CourseChange.Unchanged("Already")
        every { courseService.removeCourse("CS30-F26-S1") } returns CourseChange.Refused("Not ended")

        val added = service.addStudent("CS30-F26-S1", "new@sjsu.edu")
        val again = service.addStudent("CS30-F26-S1", "amy@sjsu.edu")
        val refused = service.removeCourse("CS30-F26-S1")

        assertEquals(AdminOutcome.DONE, added.outcome)
        assertTrue(added.changed)
        assertEquals(listOf("Added"), added.messages)
        // Repeating a change is a success that changed nothing, so a re-run exits 0.
        assertEquals(AdminOutcome.DONE, again.outcome)
        assertFalse(again.changed)
        assertTrue(again.errors.isEmpty())
        assertEquals(AdminOutcome.REFUSED, refused.outcome)
        assertEquals(listOf("Not ended"), refused.errors)
    }

    @Test
    fun `a change to a course that does not exist is not found`() {
        every { courseRepository.findByCode("CS99") } returns null
        every { courseService.removeTA("CS99", "ta@sjsu.edu") } returns CourseChange.NotFound("Course not found: CS99")

        val result = service.removeTa("CS99", "ta@sjsu.edu")

        assertEquals(AdminOutcome.NOT_FOUND, result.outcome)
        assertEquals(listOf("Course not found: CS99"), result.errors)
    }

    @Test
    fun `changeEndDate takes a date where the course is taught to its start there, in UTC`() {
        every { courseRepository.findByCode("CS30-F26-S1") } returns course("CS30-F26-S1")
        every { courseService.changeEndDate(any(), any()) } returns CourseChange.Changed("Updated")

        service.changeEndDate("CS30-F26-S1", LocalDate.of(2026, 12, 20))

        // Midnight in Los Angeles in December is 08:00 UTC.
        verify { courseService.changeEndDate("CS30-F26-S1", LocalDateTime.of(2026, 12, 20, 8, 0)) }
    }

    @Test
    fun `applyCourseFile readies both repos and then applies the file`() {
        val input = courseInput(problemGitRepo = "/repos/problems")
        every { courseYamlService.parse("yaml") } returns input
        every { gitService.initGitRepo(any()) } just runs
        every { courseService.applyCourseFile(input) } returns CourseChange.Changed(listOf("Added course: CS30-F26-S1"))

        val result = service.applyCourseFile("yaml")

        assertEquals(AdminOutcome.DONE, result.outcome)
        assertEquals(
            listOf(
                "Student repository ready: /repos/students",
                "Problem repository ready: /repos/problems",
                "Added course: CS30-F26-S1",
            ),
            result.messages,
        )
        verify { gitService.initGitRepo("/repos/students") }
        verify { gitService.initGitRepo("/repos/problems") }
    }

    @Test
    fun `a course file that does not parse is invalid and changes nothing`() {
        every { courseYamlService.parse("bad") } throws IllegalArgumentException("this course file uses the old format")

        val result = service.applyCourseFile("bad")

        assertEquals(AdminOutcome.INVALID, result.outcome)
        assertEquals(listOf("Error parsing the course file: this course file uses the old format"), result.errors)
        verify(exactly = 0) { gitService.initGitRepo(any()) }
        verify(exactly = 0) { courseService.applyCourseFile(any()) }
    }

    @Test
    fun `a course file with an unsupported language is invalid and changes nothing`() {
        val input = courseInput().copy(
            language = "Python",
            sections = listOf(
                SectionInput(
                    code = "CS30-F26-S1", number = 1,
                    labs = listOf(
                        LabInput(
                            number = 1,
                            startDateTime = LocalDateTime.of(2026, 10, 1, 10, 0),
                            endDateTime = LocalDateTime.of(2026, 10, 1, 11, 0),
                            problems = listOf(ProblemInput("a"), ProblemInput("b", language = "Rust")),
                        )
                    ),
                )
            ),
        )
        every { courseYamlService.parse("yaml") } returns input

        val result = service.applyCourseFile("yaml")

        assertEquals(AdminOutcome.INVALID, result.outcome)
        assertEquals(listOf("Unknown language 'Rust'; use one of: java, python, c, cpp, javascript"), result.errors)
        verify(exactly = 0) { gitService.initGitRepo(any()) }
        verify(exactly = 0) { courseService.applyCourseFile(any()) }
    }

    @Test
    fun `a course file whose problems have no language anywhere is invalid`() {
        val input = courseInput().copy(
            sections = listOf(
                SectionInput(
                    code = "CS30-F26-S1", number = 1,
                    labs = listOf(LabInput(1, LocalDateTime.of(2026, 10, 1, 10, 0), LocalDateTime.of(2026, 10, 1, 11, 0), listOf(ProblemInput("a")))),
                )
            ),
        )
        every { courseYamlService.parse("yaml") } returns input

        val result = service.applyCourseFile("yaml")

        assertEquals(AdminOutcome.INVALID, result.outcome)
        assertTrue(result.errors.single().startsWith("No language given"), result.errors.toString())
    }

    @Test
    fun `a course file that does not check out is refused`() {
        val input = courseInput()
        every { courseYamlService.parse("yaml") } returns input
        every { gitService.initGitRepo(any()) } just runs
        every { courseService.applyCourseFile(input) } returns CourseChange.Refused(listOf("every section needs a code"))

        val result = service.applyCourseFile("yaml")

        assertEquals(AdminOutcome.REFUSED, result.outcome)
        assertEquals(listOf("every section needs a code"), result.errors)
    }

    @Test
    fun `changes to courses sharing a course yml run one at a time`() {
        // Two sections of one course: same student repo, so the same course.yml.
        every { courseRepository.findByCode("CS30-F26-S1") } returns course("CS30-F26-S1")
        every { courseRepository.findByCode("CS30-F26-S2") } returns course("CS30-F26-S2", 2)
        val running = AtomicInteger()
        val mostAtOnce = AtomicInteger()
        val start = CountDownLatch(1)
        every { courseService.addStudentToCourse(any(), any()) } answers {
            mostAtOnce.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            Thread.sleep(50)
            running.decrementAndGet()
            CourseChange.Changed("Added")
        }

        val pool = Executors.newFixedThreadPool(4)
        repeat(4) { i ->
            pool.submit {
                start.await()
                service.addStudent(if (i % 2 == 0) "CS30-F26-S1" else "CS30-F26-S2", "s$i@sjsu.edu")
            }
        }
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))

        assertEquals(1, mostAtOnce.get())
    }

    // ==================== labs and the problem pool ====================

    @Test
    fun `addLab takes times where the course is taught to UTC, and gives problems without a language the course's`() {
        every { courseRepository.findByCode("CS30-F26-S1") } returns course("CS30-F26-S1").apply { language = "Python" }
        val lab = slot<ScheduledLab>()
        every { courseService.addLab("CS30-F26-S1", capture(lab)) } returns CourseChange.Changed("Added Lab 2")

        val result = service.addLab(
            LabFileInput(
                code = "CS30-F26-S1", labNumber = 2,
                startDateTime = LocalDateTime.of(2026, 10, 1, 10, 0),
                endDateTime = LocalDateTime.of(2026, 10, 1, 11, 15),
                problems = listOf(ProblemInput("plain"), ProblemInput("javaone", language = "Java")),
            )
        )

        assertEquals(listOf("Added Lab 2"), result.messages)
        // Los Angeles is seven hours behind UTC in October.
        assertEquals(LocalDateTime.of(2026, 10, 1, 17, 0), lab.captured.startDateTime)
        assertEquals(listOf("Python", "Java"), lab.captured.problems.map { it.language })
    }

    @Test
    fun `addLab refuses a language no student could use, and changes nothing`() {
        every { courseRepository.findByCode("CS30-F26-S1") } returns course("CS30-F26-S1").apply { language = "Python" }

        val result = service.addLab(
            LabFileInput(
                code = "CS30-F26-S1", labNumber = 2,
                startDateTime = LocalDateTime.of(2026, 10, 1, 10, 0),
                endDateTime = LocalDateTime.of(2026, 10, 1, 11, 15),
                problems = listOf(ProblemInput("plain"), ProblemInput("odd", language = "xxx")),
            )
        )

        assertEquals(AdminOutcome.INVALID, result.outcome)
        assertEquals(listOf("Unknown language 'xxx'; use one of: java, python, c, cpp, javascript"), result.errors)
        verify(exactly = 0) { courseService.addLab(any(), any()) }
    }

    @Test
    fun `addLab for a course that does not exist is not found`() {
        every { courseRepository.findByCode("CS99") } returns null

        val result = service.addLab(
            LabFileInput(code = "CS99", labNumber = 1, startDateTime = LocalDateTime.of(2026, 10, 1, 10, 0), endDateTime = LocalDateTime.of(2026, 10, 1, 11, 0))
        )

        assertEquals(AdminOutcome.NOT_FOUND, result.outcome)
        verify(exactly = 0) { courseService.addLab(any(), any()) }
    }

    @Test
    fun `updateProblemLanguage accepts any case of a supported language and refuses others before looking anything up`() {
        val course = course("CS30-F26-S1")
        every { courseRepository.findByCode("CS30-F26-S1") } returns course
        every { labService.updateProblemLanguage(course, 1, "babyshark", "C++") } returns CourseChange.Changed("Updated")

        assertEquals(AdminOutcome.DONE, service.updateProblemLanguage("CS30-F26-S1", 1, "babyshark", "C++").outcome)

        val refused = service.updateProblemLanguage("CS30-F26-S1", 1, "babyshark", "xxx")
        assertEquals(AdminOutcome.INVALID, refused.outcome)
        assertEquals(listOf("Unknown language 'xxx'; use one of: java, python, c, cpp, javascript"), refused.errors)
        verify(exactly = 0) { labService.updateProblemLanguage(any(), any(), any(), "xxx") }
    }

    @Test
    fun `cancelLab of an unknown course is not found, without touching any lab`() {
        every { courseRepository.findByCode("CS99") } returns null

        val result = service.cancelLab("CS99", 1)

        assertEquals(AdminOutcome.NOT_FOUND, result.outcome)
        verify(exactly = 0) { labService.cancelLab(any(), any()) }
    }

    @Test
    fun `removeProblem removes from the course's pool, and a problem not there is no change`() {
        every { courseRepository.findByCode("CS30-F26-S1") } returns course("CS30-F26-S1")
        every { gitService.removeProblemFromRepo("/repos/problems", "gone") } returns true
        every { gitService.removeProblemFromRepo("/repos/problems", "never") } returns false

        val removed = service.removeProblem("CS30-F26-S1", "gone")
        val again = service.removeProblem("CS30-F26-S1", "never")

        assertTrue(removed.changed)
        assertEquals(AdminOutcome.DONE, again.outcome)
        assertFalse(again.changed)
        assertEquals(listOf("Problem 'never' is not in /repos/problems"), again.messages)
    }

    @Test
    fun `removeProblem refuses a name that would reach outside the pool`() {
        every { courseRepository.findByCode("CS30-F26-S1") } returns course("CS30-F26-S1")

        for (name in listOf("../students", "a/b", ".git", " ")) {
            assertEquals(AdminOutcome.INVALID, service.removeProblem("CS30-F26-S1", name).outcome, name)
        }
        verify(exactly = 0) { gitService.removeProblemFromRepo(any(), any()) }
    }

    @Test
    fun `labsToCheck is every lab of a named course, otherwise the labs still to come`() {
        val now = LocalDateTime.of(2026, 10, 1, 0, 0)
        val s1 = course("CS30-F26-S1").apply {
            addLab(ScheduledLab(labNumber = 1, startDateTime = now.minusDays(7)))
            addLab(ScheduledLab(labNumber = 2, startDateTime = now.plusDays(7)))
        }
        val s2 = course("CS30-F26-S2", 2).apply { addLab(ScheduledLab(labNumber = 1, startDateTime = now.plusDays(1))) }
        every { courseRepository.findByCode("CS30-F26-S1") } returns s1
        every { courseRepository.findAll() } returns listOf(s2, s1)
        every { courseRepository.findByTaEmail("ta@sjsu.edu") } returns listOf(s1)

        assertEquals(listOf(1, 2), service.labsToCheck("CS30-F26-S1", now = now)!!.map { it.labNumber })
        assertEquals(
            listOf(LabRef("CS30-F26-S1", 1, 2, now.plusDays(7)), LabRef("CS30-F26-S2", 2, 1, now.plusDays(1))),
            service.labsToCheck(null, now = now),
        )
        assertEquals(listOf("CS30-F26-S1"), service.labsToCheck(null, "ta@sjsu.edu", now)!!.map { it.code })
        every { courseRepository.findByCode("CS99") } returns null
        assertNull(service.labsToCheck("CS99", now = now))
    }
}
