package com.cs30.server.service

import com.cs30.server.dto.AdminOperationResult
import com.cs30.server.dto.AdminOutcome
import com.cs30.server.dto.LabFileInput
import com.cs30.server.dto.LabHealthReport
import com.cs30.server.dto.LabRef
import com.cs30.server.models.Course
import com.cs30.server.models.Problem
import com.cs30.server.models.ScheduledLab
import com.cs30.server.repository.CourseRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Course, roster, lab and problem-pool administration as the admin endpoints offer it: each operation looks the course up by
 * its code, does the work through the services that own it, and answers with an
 * [AdminOperationResult] for any client to show. Knows nothing of HTTP or of who is asking -
 * CourseAdminController checks that first - except where the answer itself depends on it
 * ([findStudent] for a TA).
 *
 * Changes run one at a time per course.yml (see [withCourseFileLock]), and are not transactional
 * here: each CourseService call commits, and its course.yml commit follows, before the lock is let go.
 */
@Service
open class CourseAdminService(
    private val courseRepository: CourseRepository,
    private val courseService: CourseService,
    private val courseYamlService: CourseYamlService,
    private val gitService: GitService,
    private val appTimeZoneService: AppTimeZoneService,
    private val labService: LabService,
    private val labHealthService: LabHealthService,
) {
    private val log = LoggerFactory.getLogger(CourseAdminService::class.java)

    /** One lock per student repo, i.e. per course.yml: courses sharing a repo share the file. */
    private val courseFileLocks = ConcurrentHashMap<String, ReentrantLock>()

    /** The course's settings, TAs, labs and roster, one line each. */
    @Transactional(readOnly = true)
    open fun findCourse(code: String): AdminOperationResult {
        val course = courseRepository.findByCode(code) ?: return courseNotFound(code)
        val lines = buildList {
            add("Course: ${course.code} (Section ${course.section})")
            add("  Start Date: ${course.startDate.toLocalDate()}")
            add("  End Date: ${course.endDate.toLocalDate()}")
            add("  Problem Git Repository: ${course.problemGitRepo}")
            add("  Student Git Repository: ${course.studentGitRepo}")
            add("  TAs: ${course.taEmails.sorted().joinToString(", ").ifEmpty { "(none)" }}")
            add("  Labs: ${course.labs.size}")
            // Stored in UTC; shown where the course is taught, as in the course file.
            course.labs.sortedBy { it.labNumber }.forEach {
                add("    - Lab ${it.labNumber}: ${appTimeZoneService.toAppZone(it.startDateTime)} to ${appTimeZoneService.toAppZone(it.endDateTime)} (${appTimeZoneService.zone})")
            }
            add("  Students enrolled: ${course.students.size}")
            course.students.forEach { add("    - $it") }
        }
        return AdminOperationResult(messages = lines)
    }

    /**
     * The courses [email] is enrolled in. For a TA ([taEmail] set), only the courses that TA is
     * assigned to: a TA never learns where else a student is enrolled.
     */
    @Transactional(readOnly = true)
    open fun findStudent(email: String, taEmail: String? = null): AdminOperationResult {
        val visibleCodes = taEmail?.let { ta -> courseRepository.findByTaEmail(ta).map { it.code }.toSet() }
        val courses = courseRepository.findByStudentEmail(email)
            .filter { visibleCodes == null || it.code in visibleCodes }
            .sortedWith(compareBy(Course::code))
        if (courses.isEmpty()) return AdminOperationResult.notFound("No courses found for student: $email")
        val lines = listOf("Student: $email", "Enrolled in ${courses.size} course(s):") +
            courses.map { "  - ${it.code} (Section ${it.section})" }
        return AdminOperationResult(messages = lines)
    }

    /**
     * The course.yml that covers [code]: every course stored in the same student repo, exactly as
     * the course.yml sync writes it. Null when there is no such course.
     */
    @Transactional(readOnly = true)
    open fun exportCourse(code: String): String? {
        val course = courseRepository.findByCode(code) ?: return null
        return courseYamlService.render(courseYamlService.findCoursesInRepo(course.studentGitRepo))
    }

    /** Whether every problem the course's labs use is in its problem pool; any missing is an error. */
    @Transactional(readOnly = true)
    open fun validateCourse(code: String): AdminOperationResult {
        val course = courseRepository.findByCode(code) ?: return courseNotFound(code)
        val repo = course.problemGitRepo
        if (repo.isBlank()) {
            return AdminOperationResult(errors = listOf("$code does not have a problem git repository configured"))
        }
        val problems = course.labs.flatMap { lab -> lab.problems.map { it.name } }.toSortedSet()
        if (problems.isEmpty()) {
            return AdminOperationResult(messages = listOf("Validating problems for $code", "No problems found in course."))
        }
        val missing = problems.filterNot { gitService.problemExistsInRepo(repo, it) }
        val lines = listOf(
            "Validating problems for $code",
            "Problem repository: $repo",
            "Checking ${problems.size} problem(s)...",
        ) + problems.map { if (it in missing) "  ✗ $it (MISSING)" else "  ✓ $it" }
        return if (missing.isEmpty()) {
            AdminOperationResult(messages = lines + "All problems exist in the git repo.")
        } else {
            // The check itself worked; what it found is the error, so this is not a refusal.
            AdminOperationResult(
                messages = lines,
                errors = listOf("Missing problems (${missing.size}): ${missing.joinToString(", ")}"),
                outcome = AdminOutcome.DONE,
            )
        }
    }

    /**
     * Applies a whole course.yml (every section, created or updated) and makes sure its git repos
     * exist. Safe to repeat: the same file again leaves the same courses.
     */
    open fun applyCourseFile(yaml: String): AdminOperationResult {
        val input = try {
            courseYamlService.parse(yaml)
        } catch (e: Exception) {
            return AdminOperationResult.invalid("Error parsing the course file: ${e.message}")
        }
        val languages = listOf(input.language).filter(String::isNotBlank) +
            input.sections.flatMap { it.labs }.flatMap { it.problems }
                .map { it.language?.takeIf(String::isNotBlank) ?: input.language }
        refuseUnsupported(languages)?.let { return it }
        return withCourseFileLock(input.studentGitRepo) {
            val repoLines = mutableListOf<String>()
            try {
                // initGitRepo leaves an existing repo alone, so a re-run is harmless.
                listOf("Student" to input.studentGitRepo, "Problem" to input.problemGitRepo)
                    .filter { (_, path) -> path.isNotBlank() }
                    .forEach { (kind, path) ->
                        gitService.initGitRepo(path)
                        repoLines.add("$kind repository ready: $path")
                    }
            } catch (e: Exception) {
                log.error("[course-admin] could not initialize the repos of a course file", e)
                return@withCourseFileLock AdminOperationResult(errors = listOf("Failed to initialize git repositories: ${e.message}"))
            }
            val result = courseService.applyCourseFile(input).toResult()
            result.copy(messages = repoLines + result.messages)
        }
    }

    /** Deletes a course that has ended. */
    open fun removeCourse(code: String): AdminOperationResult = changeCourse(code) { courseService.removeCourse(code) }

    /** [endDate] is a calendar date where the course is taught; the course ends at its start there. */
    open fun changeEndDate(code: String, endDate: LocalDate): AdminOperationResult = changeCourse(code) {
        courseService.changeEndDate(code, appTimeZoneService.toUtc(endDate.atStartOfDay()))
    }

    open fun addStudent(code: String, email: String): AdminOperationResult =
        changeCourse(code) { courseService.addStudentToCourse(code, email) }

    open fun removeStudent(code: String, email: String): AdminOperationResult =
        changeCourse(code) { courseService.removeStudentFromCourse(code, email) }

    open fun addTa(code: String, email: String): AdminOperationResult = changeCourse(code) { courseService.addTA(code, email) }

    open fun removeTa(code: String, email: String): AdminOperationResult =
        changeCourse(code) { courseService.removeTA(code, email) }

    /**
     * Adds the lab in a lab file to its course, or updates the lab with that number: its times, and
     * its problems to exactly the file's. Times are where the course is taught; a problem with no
     * language takes the course's.
     */
    open fun addLab(input: LabFileInput): AdminOperationResult {
        val language = courseRepository.findByCode(input.code)?.language ?: return courseNotFound(input.code)
        refuseUnsupported(input.problems.map { it.language?.takeIf(String::isNotBlank) ?: language })?.let { return it }
        return changeCourse(input.code) { courseService.addLab(input.code, labFrom(input, language)) }
    }

    /** The lab [input] describes, in UTC; a problem without a language takes [courseLanguage]. */
    private fun labFrom(input: LabFileInput, courseLanguage: String): ScheduledLab {
        val lab = ScheduledLab(
            labNumber = input.labNumber,
            startDateTime = appTimeZoneService.toUtc(input.startDateTime),
            endDateTime = appTimeZoneService.toUtc(input.endDateTime),
        )
        input.problems.forEach {
            lab.addProblem(Problem(name = it.name, language = it.language?.takeIf(String::isNotBlank) ?: courseLanguage, note = it.note))
        }
        return lab
    }

    /** Removes a lab and its problems from the course. The problem pool is not touched. */
    open fun cancelLab(code: String, labNumber: Int): AdminOperationResult = changeCourse(code) {
        val course = courseRepository.findByCode(code) ?: return@changeCourse courseNotFoundChange(code)
        labService.cancelLab(course, labNumber)
    }

    open fun updateProblemLanguage(code: String, labNumber: Int, problemName: String, language: String): AdminOperationResult =
        refuseUnsupported(listOf(language)) ?: changeCourse(code) {
            val course = courseRepository.findByCode(code) ?: return@changeCourse courseNotFoundChange(code)
            labService.updateProblemLanguage(course, labNumber, problemName, language)
        }

    /**
     * Deletes a problem from the course's problem pool, which every course sharing that pool uses.
     * A problem the pool does not have is no change. Labs that list the problem keep listing it.
     */
    open fun removeProblem(code: String, problemName: String): AdminOperationResult {
        val course = courseRepository.findByCode(code) ?: return courseNotFound(code)
        val pool = course.problemGitRepo
        if (pool.isBlank()) return AdminOperationResult(errors = listOf("$code does not have a problem git repository configured"))
        // The name becomes a path in the pool: one folder name, nothing that climbs out of it.
        if (problemName.isBlank() || problemName.contains('/') || problemName.contains('\\') || problemName.startsWith(".")) {
            return AdminOperationResult.invalid("Not a problem name: $problemName")
        }
        return if (gitService.removeProblemFromRepo(pool, problemName)) {
            AdminOperationResult(messages = listOf("Removed problem '$problemName' from $pool"), changed = true)
        } else {
            AdminOperationResult(messages = listOf("Problem '$problemName' is not in $pool"))
        }
    }

    /**
     * The labs a health check covers, in the order it reports them: every lab of the course with
     * this [code], or, with none, every lab that has not started yet - in all courses, or for a TA
     * ([taEmail]) in the TA's own. Null when there is no course with that code.
     */
    @Transactional(readOnly = true)
    open fun labsToCheck(code: String?, taEmail: String? = null, now: LocalDateTime = LocalDateTime.now(ZoneOffset.UTC)): List<LabRef>? {
        val courses = when {
            code != null -> listOf(courseRepository.findByCode(code) ?: return null)
            taEmail != null -> courseRepository.findByTaEmail(taEmail)
            else -> courseRepository.findAll()
        }
        return courses.flatMap { course -> course.labs.map { LabRef(course.code, course.section, it.labNumber, it.startDateTime) } }
            .filter { code != null || it.startDateTime.isAfter(now) }
            .sortedWith(compareBy({ it.code }, { it.section }, { it.labNumber }))
    }

    /** One lab's health (see [LabHealthService]); null when there is no course with that code. */
    open fun checkLab(code: String, labNumber: Int): LabHealthReport? {
        val course = courseRepository.findByCode(code) ?: return null
        return labHealthService.checkLab(course.id, labNumber)
    }

    /** Runs [change] to the course with this [code] while holding its course.yml lock. */
    private fun changeCourse(code: String, change: () -> CourseChange): AdminOperationResult {
        val repo = courseRepository.findByCode(code)?.studentGitRepo
        // No course: nothing to serialize against, and the change reports it not found.
        val outcome = if (repo == null) change() else withCourseFileLock(repo, change)
        return outcome.toResult()
    }

    /**
     * Runs [work] while no other change to the courses stored in [studentGitRepo] runs. A command
     * re-sent while the first attempt is still running (say, after a client timeout) then waits for
     * it, instead of racing it into a duplicate course or a second course.yml commit.
     */
    private fun <T> withCourseFileLock(studentGitRepo: String, work: () -> T): T =
        courseFileLocks.computeIfAbsent(studentGitRepo) { ReentrantLock() }.withLock(work)

    private fun CourseChange.toResult(): AdminOperationResult = when (this) {
        is CourseChange.Changed -> AdminOperationResult(messages = lines, changed = true)
        is CourseChange.Unchanged -> AdminOperationResult(messages = lines)
        is CourseChange.NotFound -> AdminOperationResult(errors = lines, outcome = AdminOutcome.NOT_FOUND)
        is CourseChange.Refused -> AdminOperationResult(errors = lines, outcome = AdminOutcome.REFUSED)
    }

    /** Refuses, before anything changes, languages no student could run or submit in; null when all are supported. */
    private fun refuseUnsupported(languages: Collection<String>): AdminOperationResult? {
        val refused = languages.filterNot(SupportedLanguages::isSupported).distinct()
        if (refused.isEmpty()) return null
        return AdminOperationResult(errors = refused.map(SupportedLanguages::refusal), outcome = AdminOutcome.INVALID)
    }

    private fun courseNotFoundChange(code: String) =
        CourseChange.NotFound("Course not found: $code${courseService.currentOrFutureCoursesSuffix()}")

    private fun courseNotFound(code: String) =
        AdminOperationResult.notFound("Course not found: $code${courseService.currentOrFutureCoursesSuffix()}")
}
