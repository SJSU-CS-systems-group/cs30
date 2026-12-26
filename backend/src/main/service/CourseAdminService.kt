package com.cs30.server.service

import com.cs30.server.dto.AdminOperationResult
import com.cs30.server.dto.AdminOutcome
import com.cs30.server.models.Course
import com.cs30.server.repository.CourseRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Course administration as the admin endpoints offer it: each operation looks the course up by
 * its code, does the work through the services that own it, and answers with an
 * [AdminOperationResult] for any client to show. Knows nothing of HTTP or of who is asking -
 * CourseAdminController checks that first - except where the answer itself depends on it
 * ([findStudent] for a TA).
 */
@Service
open class CourseAdminService(
    private val courseRepository: CourseRepository,
    private val courseService: CourseService,
    private val courseYamlService: CourseYamlService,
    private val gitService: GitService,
) {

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
            course.labs.forEach { add("    - Lab ${it.labNumber}: ${it.startDateTime} to ${it.endDateTime}") }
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

    private fun courseNotFound(code: String) =
        AdminOperationResult.notFound("Course not found: $code${courseService.currentOrFutureCoursesSuffix()}")
}
