package cli

import com.cs30.cli.CliApplication
import com.cs30.server.dto.AdminOutcome
import com.cs30.server.dto.CourseInput
import com.cs30.server.repository.CourseRepository
import com.cs30.server.service.CourseAccessService
import com.cs30.server.service.CourseAdminService
import com.cs30.server.service.CourseYamlService
import com.cs30.server.service.GitService
import com.fasterxml.jackson.module.kotlin.readValue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import java.io.File
import java.time.LocalDate

/**
 * The end-to-end property from issue #252: after any change, re-importing the course file the
 * system wrote is a no-op instead of deleting the students added since.
 *
 * Changes go through CourseAdminService, the code behind the admin endpoints the CLI calls.
 *
 * Deliberately a full Spring context rather than a unit test - the sync hangs off a real
 * transaction's after-completion phase, and that is the part unit tests cannot exercise. The tests
 * are NOT @Transactional: they need commits to actually happen.
 */
@SpringBootTest(classes = [CliApplication::class])
class CourseYamlSyncIntegrationTest {

    @Autowired lateinit var courseYamlService: CourseYamlService
    @Autowired lateinit var gitService: GitService
    @Autowired lateinit var courseRepository: CourseRepository
    @Autowired lateinit var courseAccess: CourseAccessService
    @Autowired lateinit var courseAdminService: CourseAdminService

    @TempDir lateinit var tempDir: File

    private lateinit var studentRepo: String
    private lateinit var code: String

    @BeforeEach
    fun setUp() {
        studentRepo = File(tempDir, "students").absolutePath
        gitService.initGitRepo(studentRepo)
        // A unique code per test: the H2 database is shared across the class.
        code = "CMPE${System.nanoTime() % 100_000}"
    }

    private fun courseFile(vararg sections: Int): File {
        val yaml = buildString {
            appendLine("startDate: \"2026-08-19\"")
            appendLine("endDate: \"2026-12-15\"")
            appendLine("studentGitRepo: $studentRepo")
            appendLine("problemGitRepo: ${File(tempDir, "problems").absolutePath}")
            appendLine("language: Java")
            appendLine("sections:")
            sections.forEach { section ->
                appendLine("  - code: ${code(section)}")
                appendLine("    number: $section")
                appendLine("    tas:")
                appendLine("      - ta$section@sjsu.edu")
                appendLine("      - ta${section}b@sjsu.edu")
                appendLine("    students:")
                appendLine("      - roster$section@sjsu.edu")
                appendLine("    labs:")
                appendLine("      - number: 1")
                appendLine("        startDateTime: \"2026-08-27T16:43:00\"")
                appendLine("        endDateTime: \"2026-08-27T18:00:00\"")
                appendLine("        problems:")
                appendLine("          - name: quoted")
                appendLine("            language: Java")
            }
        }
        return File(tempDir, "course-$code.yml").apply { writeText(yaml) }
    }

    /** Imports [file] the way PUT /api/admin/courses does, and checks it went through. */
    private fun importCourse(file: File) {
        val result = courseAdminService.applyCourseFile(file.readText())
        assertEquals(AdminOutcome.DONE, result.outcome, result.errors.toString())
    }

    private fun syncedFile() = File(studentRepo, "course.yml")

    private fun git(vararg args: String): String {
        val process = ProcessBuilder(listOf("git", "-C", studentRepo) + args).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        process.waitFor()
        return output.trim()
    }

    private fun commitCount() = git("rev-list", "--count", "HEAD").toIntOrNull() ?: 0

    /** Each section is its own course, identified by its own code; all of them share [studentRepo]. */
    private fun code(section: Int) = "$code-S$section"

    private fun roster(section: Int): List<String> =
        courseYamlService.findCoursesInRepo(studentRepo).single { it.section == section }.students.sorted()

    @Test
    fun `importing a course writes the file once, not once per section`() {
        importCourse(courseFile(1, 2))

        assertTrue(syncedFile().exists(), "course.yml should have been written to the student repo")
        assertEquals(1, commitCount(), "a two-section import should produce one commit, not two")

        val written: CourseInput = courseYamlService.mapper.readValue(syncedFile())
        assertEquals(listOf(1, 2), written.sections.map { it.number })
        assertEquals(listOf(code(1), code(2)), written.sections.map { it.code })
    }

    @Test
    fun `adding a student updates the file, and re-importing it keeps that student`() {
        importCourse(courseFile(1))
        val afterImport = commitCount()

        // The exact path that lost three students in issue #252.
        assertEquals(AdminOutcome.DONE, courseAdminService.addStudent(code(1), "added@sjsu.edu").outcome)

        val written: CourseInput = courseYamlService.mapper.readValue(syncedFile())
        assertEquals(listOf("added@sjsu.edu", "roster1@sjsu.edu"), written.sections.single().students)
        assertEquals(afterImport + 1, commitCount())

        // Re-import the file the system wrote. Before this change, this deleted the manual add.
        val regenerated = File(tempDir, "regenerated.yml").apply { writeText(syncedFile().readText()) }
        importCourse(regenerated)

        assertEquals(listOf("added@sjsu.edu", "roster1@sjsu.edu"), roster(1))
    }

    @Test
    fun `re-importing the generated file changes nothing, so it makes no new commit`() {
        importCourse(courseFile(1, 2))
        val before = commitCount()

        val regenerated = File(tempDir, "regenerated.yml").apply { writeText(syncedFile().readText()) }
        importCourse(regenerated)

        assertEquals(before, commitCount(), "an unchanged re-import should not commit anything")
        assertEquals(git("status", "--porcelain"), "", "the working tree should be clean")
    }

    @Test
    fun `changing one course's end date rewrites the shared file once`() {
        importCourse(courseFile(1, 2))
        val before = commitCount()

        assertEquals(AdminOutcome.DONE, courseAdminService.changeEndDate(code(1), LocalDate.of(2026, 12, 20)).outcome)

        assertEquals(before + 1, commitCount(), "one change, so one commit")
        val written: CourseInput = courseYamlService.mapper.readValue(syncedFile())
        assertEquals("2026-12-20", written.endDate.toString())
    }

    @Test
    fun `the written file round-trips through the export unchanged`() {
        importCourse(courseFile(1, 2))

        // exportcourse calls the server, whose export endpoint answers with exactly this.
        assertEquals(syncedFile().readText(), courseAdminService.exportCourse(code(2)))
    }

    @Test
    fun `isTa works on a course read outside a transaction`() {
        // taEmails is an @ElementCollection and open-in-view is off, so a Course handed to
        // CourseAccessService by ProblemService/CodeService/LabController is detached by then.
        // If the collection is lazy this throws LazyInitializationException, and every student
        // lab-access check fails with it.
        importCourse(courseFile(1))
        val courseId = courseRepository.findByCode(code(1))!!.id

        val detached = courseRepository.findById(courseId).orElseThrow()

        assertTrue(courseAccess.isTa(detached, "ta1@sjsu.edu"), "the section's TA should be recognised")
        assertTrue(courseAccess.isTa(detached, "TA1@sjsu.edu"), "TA matching is case-insensitive")
    }
}
