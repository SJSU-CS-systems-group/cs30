package com.cs30.server.controller

import com.cs30.server.dto.*
import com.cs30.server.repository.LoginSessionRepository
import com.cs30.server.service.ApiTokenStore
import com.cs30.server.service.AppTimeZoneService
import com.cs30.server.service.CourseChange
import com.cs30.server.service.CourseService
import com.cs30.server.service.CourseYamlService
import com.cs30.server.service.CourseYamlSyncSettings
import com.cs30.server.service.GitService
import com.cs30.server.service.LabHealthService
import com.cs30.server.service.ProblemService
import com.cs30.server.service.TaDashboardSettings
import com.cs30.server.service.TaAccess
import com.cs30.server.service.TaIdentityService
import com.cs30.server.service.denied
import data.TaLabProblem
import data.TaProblemDetail
import data.TaStudentStatus
import org.slf4j.LoggerFactory
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*
import java.io.IOException

/**
 * API endpoints for the TA Dashboard.
 * All endpoints require a valid TA token (platform starts with "ta-").
 */
@RestController
@RequestMapping("/api/ta")
class TaController(
    private val taIdentityService: TaIdentityService,
    private val loginSessionRepository: LoginSessionRepository,
    private val tokenStore: ApiTokenStore,
    private val gitService: GitService,
    private val labHealthService: LabHealthService,
    private val appTimeZoneService: AppTimeZoneService,
    private val courseService: CourseService,
    private val courseYamlService: CourseYamlService,
    private val courseYamlSyncSettings: CourseYamlSyncSettings,
    private val problemService: ProblemService,
    private val taDashboardSettings: TaDashboardSettings,
) {
    private val log = LoggerFactory.getLogger(TaController::class.java)

    /**
     * Get all sections where this TA is assigned, with student lists and session status.
     */
    @GetMapping("/sections")
    fun getSections(
        @RequestHeader("Authorization", required = false) authHeader: String?
    ): ResponseEntity<List<TaSectionInfo>> {
        val access = taIdentityService.authorize(authHeader)
        if (access !is TaAccess.Granted) return access.denied()
        val courses = access.courses

        // Get all students from TA's courses
        val allStudents = courses.flatMap { it.students }.toSet()

        // Get all sessions for these students (most recent first)
        val allSessions = if (allStudents.isNotEmpty()) {
            loginSessionRepository.findByStudentEmailInOrderByLoggedInAtDesc(allStudents)
        } else {
            emptyList()
        }

        // Group sessions by email
        val sessionsByEmail = allSessions.groupBy { it.studentEmail }

        // Most recent session per student (for login time, IP, platform)
        val mostRecentSessions = sessionsByEmail.mapValues { it.value.first() }

        // Live sessions only: not logged out and heartbeat within the TTL
        val activeSessions = allSessions.filter(tokenStore::isActive)
            .associateBy { it.studentEmail }

        // Most recent COMPLETED session per student (for last logout time from previous session)
        val lastCompletedSessions = sessionsByEmail.mapValues { (_, sessions) ->
            sessions.firstOrNull { it.loggedOutAt != null }
        }

        val sections = courses.map { course ->
            // Get violation counts and focus status for this section
            val violationCounts: Map<String, Int>
            val focusStatusByEmail: Map<String, Boolean>
            if (course.studentGitRepo.isNotBlank()) {
                violationCounts = gitService.countViolationsForSection(course.studentGitRepo, course.section)
                focusStatusByEmail = gitService.getFocusStatusForSection(course.studentGitRepo, course.section)
            } else {
                violationCounts = emptyMap()
                focusStatusByEmail = emptyMap()
            }

            TaSectionInfo(
                courseId = course.id,
                courseCode = course.code,
                section = course.section,
                students = course.students.map { studentEmail ->
                    val activeSession = activeSessions[studentEmail]
                    val mostRecent = mostRecentSessions[studentEmail]
                    val lastCompleted = lastCompletedSessions[studentEmail]
                    TaStudentInfo(
                        email = studentEmail,
                        status = if (activeSession != null) TaStudentStatus.Active else TaStudentStatus.Offline,
                        token = activeSession?.token,
                        lastLoginAt = mostRecent?.loggedInAt,
                        lastLogoutAt = lastCompleted?.loggedOutAt, // Show logout from previous completed session
                        ipAddress = activeSession?.ipAddress ?: mostRecent?.ipAddress,
                        platform = activeSession?.platform ?: mostRecent?.platform,
                        violationCount = violationCounts[studentEmail] ?: 0,
                        // Not logged in -> no focus to hold. Logged in with no focus event yet -> assume focused.
                        hasFocus = if (activeSession != null) focusStatusByEmail[studentEmail] ?: true else false
                    )
                }.sortedWith(compareBy({ -(it.violationCount) }, { it.status != TaStudentStatus.Active }, { it.email })) // Violations desc, then active first, then by email
            )
        }

        return ResponseEntity.ok(sections)
    }

    /**
     * Get all active student sessions in TA's sections.
     */
    @GetMapping("/sessions")
    fun getActiveSessions(
        @RequestHeader("Authorization", required = false) authHeader: String?
    ): ResponseEntity<List<TaSessionInfo>> {
        val access = taIdentityService.authorize(authHeader)
        if (access !is TaAccess.Granted) return access.denied()
        val taEmail = access.email
        val courses = access.courses
        val allStudents = courses.flatMap { it.students }.toSet()

        if (allStudents.isEmpty()) {
            return ResponseEntity.ok(emptyList())
        }

        val sessions = loginSessionRepository.findByStudentEmailInAndLoggedOutAtIsNull(allStudents)
            .filter(tokenStore::isActive)
            .filter { !it.platform.startsWith("ta-") } // Exclude TA sessions
            .map { session ->
                TaSessionInfo(
                    token = session.token,
                    studentEmail = session.studentEmail,
                    platform = session.platform,
                    ipAddress = session.ipAddress,
                    loggedInAt = session.loggedInAt,
                    lastHeartbeatAt = session.lastHeartbeatAt
                )
            }
            .sortedByDescending { it.lastHeartbeatAt }

        return ResponseEntity.ok(sessions)
    }

    /**
     * Kick a student by revoking their session token.
     * Only allows kicking students in TA's sections.
     */
    @DeleteMapping("/sessions/{token}")
    fun kickStudent(
        @PathVariable token: String,
        @RequestHeader("Authorization", required = false) authHeader: String?
    ): ResponseEntity<Map<String, Any>> {
        val access = taIdentityService.authorize(authHeader)
        if (access !is TaAccess.Granted) return access.denied()
        val taEmail = access.email

        // Verify the session exists and belongs to a student in TA's sections
        val session = loginSessionRepository.findById(token).orElse(null)
        if (session == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(mapOf("error" to "Session not found"))
        }

        // Check if student is in TA's sections
        val allStudents = access.courses.flatMap { it.students }.toSet()

        if (session.studentEmail !in allStudents) {
            log.warn("[ta-kick] TA $taEmail attempted to kick ${session.studentEmail} who is not in their sections")
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(mapOf("error" to "Student not in your sections"))
        }

        // Don't allow kicking TA sessions
        if (session.platform.startsWith("ta-")) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(mapOf("error" to "Cannot kick TA sessions"))
        }

        log.info("[ta-kick] TA $taEmail kicking student ${session.studentEmail}")
        tokenStore.revokeByToken(token)

        return ResponseEntity.ok(mapOf(
            "success" to true,
            "message" to "Session revoked for ${session.studentEmail}"
        ))
    }

    /**
     * Get dashboard statistics for TA's sections.
     */
    @GetMapping("/stats")
    fun getStats(
        @RequestHeader("Authorization", required = false) authHeader: String?
    ): ResponseEntity<TaDashboardStats> {
        val access = taIdentityService.authorize(authHeader)
        if (access !is TaAccess.Granted) return access.denied()
        val taEmail = access.email
        val courses = access.courses
        val allStudents = courses.flatMap { it.students }.toSet()

        val activeSessions = if (allStudents.isNotEmpty()) {
            loginSessionRepository.findByStudentEmailInAndLoggedOutAtIsNull(allStudents)
                .filter(tokenStore::isActive)
                .filter { !it.platform.startsWith("ta-") }
        } else {
            emptyList()
        }

        return ResponseEntity.ok(TaDashboardStats(
            totalStudents = allStudents.size,
            activeStudents = activeSessions.size,
            recentViolations = 0 // TODO: Implement when activity log reading is added
        ))
    }

    /**
     * Get all labs for TA's courses with their active status.
     */
    @GetMapping("/labs")
    fun getLabs(
        @RequestHeader("Authorization", required = false) authHeader: String?
    ): ResponseEntity<List<TaLabInfo>> {
        val access = taIdentityService.authorize(authHeader)
        if (access !is TaAccess.Granted) return access.denied()
        val taEmail = access.email
        val courses = access.courses
        val labs = courses.flatMap { course ->
            course.labs.map { lab ->
                TaLabInfo(
                    labId = lab.id,
                    courseId = course.id,
                    labNumber = lab.labNumber,
                    courseCode = course.code,
                    section = course.section,
                    isActive = lab.isActive,
                    isPast = lab.isPast,
                    startDateTime = appTimeZoneService.toAppZone(lab.startDateTime).toString(),
                    endDateTime = appTimeZoneService.toAppZone(lab.endDateTime).toString(),
                    problems = lab.problems.map { problem ->
                        val bytes = problemService.testDataBytes(course, problem.name)
                        TaLabProblem(problem.name, bytes, isLarge = bytes >= taDashboardSettings.largeProblemBytes)
                    }
                )
            }
        }.sortedWith(compareBy({ it.isPast }, { !it.isActive }, { it.labNumber })) // Active/upcoming labs first, then past, then by number

        return ResponseEntity.ok(labs)
    }

    /**
     * Get active student sessions for a specific lab's course.
     * Returns students enrolled in the course with their session info.
     */
    @GetMapping("/labs/{labId}/students")
    fun getLabStudents(
        @PathVariable labId: String,
        @RequestHeader("Authorization", required = false) authHeader: String?
    ): ResponseEntity<List<TaSessionInfo>> {
        val access = taIdentityService.authorize(authHeader)
        if (access !is TaAccess.Granted) return access.denied()
        val taEmail = access.email
        val courses = access.courses
        val lab = courses.flatMap { it.labs }.find { it.id == labId }
            ?: return ResponseEntity.status(HttpStatus.NOT_FOUND).build()

        val course = lab.course ?: return ResponseEntity.status(HttpStatus.NOT_FOUND).build()
        val students = course.students

        if (students.isEmpty()) {
            return ResponseEntity.ok(emptyList())
        }

        val sessions = loginSessionRepository.findByStudentEmailInAndLoggedOutAtIsNull(students)
            .filter(tokenStore::isActive)
            .filter { !it.platform.startsWith("ta-") }
            .map { session ->
                TaSessionInfo(
                    token = session.token,
                    studentEmail = session.studentEmail,
                    platform = session.platform,
                    ipAddress = session.ipAddress,
                    loggedInAt = session.loggedInAt,
                    lastHeartbeatAt = session.lastHeartbeatAt
                )
            }
            .sortedBy { it.studentEmail }

        return ResponseEntity.ok(sessions)
    }

    /**
     * Run a pre-lab health check (grades an accepted solution for every problem in the lab) for
     * one of the TA's own labs. LabHealthController's /api/admin/lab-health isn't authenticated
     * yet (see its own TODO), so this wraps LabHealthService behind TA auth + ownership checks
     * instead of exposing that endpoint directly to the dashboard.
     */
    @GetMapping("/labs/{labId}/health")
    fun getLabHealth(
        @PathVariable labId: String,
        @RequestHeader("Authorization", required = false) authHeader: String?
    ): ResponseEntity<LabHealthReport> {
        val access = taIdentityService.authorize(authHeader)
        if (access !is TaAccess.Granted) return access.denied()
        val taEmail = access.email
        val courses = access.courses
        val lab = courses.flatMap { it.labs }.find { it.id == labId }
            ?: return ResponseEntity.status(HttpStatus.NOT_FOUND).build()

        val course = lab.course ?: return ResponseEntity.status(HttpStatus.NOT_FOUND).build()

        if (lab.isPast) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build()
        }

        val report = labHealthService.checkLab(course.id, lab.labNumber)
        return ResponseEntity.ok(report)
    }

    /**
     * A problem's description plus all of its test cases, including the hidden (secret) ones, for
     * one of the TA's own labs. The slug must be one of that lab's problems, so only lab problems
     * are ever read from disk. Marked no-store so hidden data isn't cached on shared lab machines.
     */
    @GetMapping("/labs/{labId}/problems/{slug}")
    fun getLabProblem(
        @PathVariable labId: String,
        @PathVariable slug: String,
        @RequestHeader("Authorization", required = false) authHeader: String?
    ): ResponseEntity<TaProblemDetail> {
        val access = taIdentityService.authorize(authHeader)
        if (access !is TaAccess.Granted) return access.denied()
        val lab = access.courses.flatMap { it.labs }.find { it.id == labId }
            ?: return ResponseEntity.status(HttpStatus.NOT_FOUND).build()
        val course = lab.course ?: return ResponseEntity.status(HttpStatus.NOT_FOUND).build()
        if (lab.problems.none { it.name == slug }) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build()
        }

        val detail = try {
            problemService.getProblemDetailForTa(course, slug)
        } catch (e: IOException) {
            // e.g. a test file that is unreadable or was removed mid-read; never log test contents
            log.error("[ta-problem] failed to read problem {} for lab {}: {}", slug, labId, e.message)
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build()
        } ?: return ResponseEntity.status(HttpStatus.NOT_FOUND).build()
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(detail)
    }

    /**
     * Get activity log for a specific student (today's entries).
     * Only allows viewing logs for students in TA's sections.
     */
    @GetMapping("/activity/{courseId}/{studentEmail}")
    fun getStudentActivityLog(
        @PathVariable courseId: String,
        @PathVariable studentEmail: String,
        @RequestParam(required = false, defaultValue = "0") sinceMs: Long,
        @RequestHeader("Authorization", required = false) authHeader: String?
    ): ResponseEntity<List<TaActivityLogEntry>> {
        val access = taIdentityService.authorize(authHeader)
        if (access !is TaAccess.Granted) return access.denied()
        val taEmail = access.email
        // Verify the course belongs to this TA
        val courses = access.courses
        val course = courses.find { it.id == courseId }
            ?: return ResponseEntity.status(HttpStatus.FORBIDDEN).build()

        // Verify the student is enrolled in this course
        if (studentEmail !in course.students) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build()
        }

        if (course.studentGitRepo.isBlank()) {
            return ResponseEntity.ok(emptyList())
        }

        val entries = gitService.getActivityLogForStudent(course.studentGitRepo, course.section, studentEmail, sinceMs)
            .map { entry ->
                TaActivityLogEntry(
                    timestampMs = entry.timestampMs,
                    timestampIso = entry.timestampIso,
                    platform = entry.platform,
                    problem = entry.problem,
                    eventKind = entry.eventKind,
                    detail = entry.detail,
                    severity = entry.severity
                )
            }

        return ResponseEntity.ok(entries)
    }

    @GetMapping("/courses/{courseId}/export")
    fun exportCourseYaml(
        @PathVariable courseId: String,
        @RequestHeader("Authorization", required = false) authHeader: String?,
    ): ResponseEntity<String> {
        val taEmail = taIdentityService.resolve(authHeader)
            ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()

        val courses = taIdentityService.getCoursesForTa(taEmail)
        val match = courses.find { it.id == courseId }
            ?: return ResponseEntity.status(HttpStatus.FORBIDDEN).build()

        // The file covers every course stored in the repo; a TA sees only the ones they are assigned to.
        val allSections = courses
            .filter { it.studentGitRepo == match.studentGitRepo }
            .sortedBy { it.section }

        val yaml = courseYamlService.render(allSections)
        return ResponseEntity.ok()
            .header("Content-Disposition", "attachment; filename=\"${courseYamlSyncSettings.fileName}\"")
            .header("Content-Type", "application/yaml")
            .body(yaml)
    }

    @PostMapping("/courses/{courseId}/students")
    fun addStudent(
        @PathVariable courseId: String,
        @RequestBody body: Map<String, String>,
        @RequestHeader("Authorization", required = false) authHeader: String?,
    ): ResponseEntity<Map<String, Any>> {
        val access = taIdentityService.authorize(authHeader)
        if (access !is TaAccess.Granted) {
            return ResponseEntity.status(
                if (access is TaAccess.Unauthenticated) HttpStatus.UNAUTHORIZED else HttpStatus.FORBIDDEN
            ).body(mapOf("error" to "Not a TA for any course"))
        }
        val taEmail = access.email
        val courses = access.courses
        val course = courses.find { it.id == courseId }
            ?: return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(mapOf("error" to "Course not found or not assigned to you"))

        val email = body["email"]?.trim().orEmpty()
        if (email.isBlank()) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(mapOf("error" to "Student email is required"))
        }

        log.info("[ta-add-student] TA {} adding {} to course {}", taEmail, email, courseId)
        return try {
            val change = courseService.addStudentToCourse(course.code, email)
            val message = change.lines.joinToString("\n")
            log.info("[ta-add-student] TA {} added {} to course {} — {}", taEmail, email, courseId, message)
            when (change) {
                // Already enrolled is still a success: the student is in the course, as asked.
                is CourseChange.Changed, is CourseChange.Unchanged ->
                    ResponseEntity.ok(mapOf("success" to true, "message" to message))
                is CourseChange.NotFound -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(mapOf("error" to message))
                is CourseChange.Refused -> ResponseEntity.status(HttpStatus.CONFLICT).body(mapOf("error" to message))
            }
        } catch (e: Exception) {
            log.error("[ta-add-student] TA {} failed to add {} to course {}", taEmail, email, courseId, e)
            ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(mapOf("error" to (e.message ?: "Failed to add student")))
        }
    }
}
