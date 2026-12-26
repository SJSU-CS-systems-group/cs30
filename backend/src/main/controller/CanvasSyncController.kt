package com.cs30.server.controller

import com.cs30.server.dto.CourseQuery
import com.cs30.server.dto.StudentOverrideDto
import com.cs30.server.models.CliTokenRole
import com.cs30.server.models.StudentOverride
import com.cs30.server.repository.StudentOverrideRepository
import com.cs30.server.service.CanvasSyncService
import com.cs30.server.service.CliTokenAccess
import com.cs30.server.service.CliTokenAuthorizer
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * The cs30 side of a Canvas sync, for the CLI's course2canvas and submissions2canvas: the lab plan
 * (window, problems, roster) and each student's best submission. The CLI runs these anywhere - it
 * has no database or repo access of its own - so this is where the data leaves the server.
 *
 * Gated by the CLI token rather than a browser session, like the problem upload endpoints, with
 * the rules in [CliTokenAuthorizer]: the admin token reaches any course, a TA token only the
 * courses that TA is assigned to (course_tas), the same ownership rule the TA dashboard applies. Lives under /api/admin/ so
 * the IP allowlist and kiosk gate leave it alone (see WebConfig): being reachable from off campus
 * is the point.
 */
@RestController
@RequestMapping("/api/admin/canvas")
class CanvasSyncController(
    private val authorizer: CliTokenAuthorizer,
    private val canvasSyncService: CanvasSyncService,
    private val studentOverrideRepository: StudentOverrideRepository,
) {
    private val log = LoggerFactory.getLogger(CanvasSyncController::class.java)

    /**
     * The courses a query fits, as refs, so the CLI can settle a fragment and then ask for a lab
     * exactly: with no filters every course the caller may see, with active=true only those that
     * have not ended. Whether none or several is a problem is the CLI's call, so this never 404s.
     * The search covers only what the token may read - every course for the admin, just their own
     * sections for a TA - so, like the other endpoints, it reveals nothing about other courses.
     */
    @GetMapping("/courses")
    fun courses(
        @RequestParam(required = false) code: String?,
        @RequestParam(defaultValue = "false") active: Boolean,
        @RequestHeader("Authorization", required = false) authHeader: String?,
    ): ResponseEntity<Any> {
        val token = when (val access = authorizer.authorize(authHeader)) {
            is CliTokenAccess.Denied -> return access.response
            is CliTokenAccess.Granted -> access.token
        }
        val taEmail = token.email.takeIf { token.role == CliTokenRole.TA }
        val query = CourseQuery(code, active)
        return try {
            val courses = canvasSyncService.findCourses(query, taEmail)
            log.info("[canvas-sync] {} ({}) listed {} course(s) for {}", token.email, token.role, courses.size, query)
            ResponseEntity.ok(courses)
        } catch (e: Exception) {
            log.error("[canvas-sync] failed to list courses for {}", query, e)
            error(HttpStatus.INTERNAL_SERVER_ERROR, e.message ?: "Failed to list the courses")
        }
    }

    @GetMapping("/lab")
    fun lab(
        @RequestParam code: String,
        @RequestParam lab: Int,
        @RequestHeader("Authorization", required = false) authHeader: String?,
    ): ResponseEntity<Any> {
        val token = when (val access = authorizer.authorizeCourse(authHeader, code)) {
            is CliTokenAccess.Denied -> return access.response
            is CliTokenAccess.Granted -> access.token
        }
        return try {
            val plan = canvasSyncService.labPlan(code, lab)
            log.info("[canvas-sync] {} ({}) read lab {} of {}", token.email, token.role, lab, code)
            ResponseEntity.ok(plan)
        } catch (e: IllegalArgumentException) {
            error(HttpStatus.NOT_FOUND, e.message ?: "Not found")
        } catch (e: Exception) {
            log.error("[canvas-sync] failed to read lab {} of {}", lab, code, e)
            error(HttpStatus.INTERNAL_SERVER_ERROR, e.message ?: "Failed to read the lab")
        }
    }

    @GetMapping("/lab/submissions")
    fun submissions(
        @RequestParam code: String,
        @RequestParam lab: Int,
        @RequestParam problem: String,
        @RequestHeader("Authorization", required = false) authHeader: String?,
    ): ResponseEntity<Any> {
        val token = when (val access = authorizer.authorizeCourse(authHeader, code)) {
            is CliTokenAccess.Denied -> return access.response
            is CliTokenAccess.Granted -> access.token
        }
        return try {
            val submissions = canvasSyncService.bestSubmissions(code, lab, problem)
            log.info(
                "[canvas-sync] {} ({}) read {} submission(s) for '{}' in lab {} of {}",
                token.email, token.role, submissions.size, problem, lab, code,
            )
            ResponseEntity.ok(submissions)
        } catch (e: IllegalArgumentException) {
            error(HttpStatus.NOT_FOUND, e.message ?: "Not found")
        } catch (e: Exception) {
            log.error("[canvas-sync] failed to read submissions for '{}' in lab {} of {}", problem, lab, code, e)
            error(HttpStatus.INTERNAL_SERVER_ERROR, e.message ?: "Failed to read the submissions")
        }
    }

    /**
     * The overrides are global (see StudentOverride), so reading is not gated per course the way
     * the lab endpoints are: any admin or TA token may read them - submissions2canvas fetches them
     * on every run, and TAs run that for their sections. Changing one is scoped like the lab
     * endpoints, transposed from a section to a student: the admin may change any override, a TA
     * only one for a student enrolled in a course they are the TA of (see [CliTokenAuthorizer.authorizeStudentChange]).
     */
    @GetMapping("/overrides")
    fun listOverrides(
        @RequestHeader("Authorization", required = false) authHeader: String?,
    ): ResponseEntity<Any> {
        val token = when (val access = authorizer.authorize(authHeader)) {
            is CliTokenAccess.Denied -> return access.response
            is CliTokenAccess.Granted -> access.token
        }
        val overrides = studentOverrideRepository.findAll()
            .map { StudentOverrideDto(it.email, it.studentId) }
            .sortedBy { it.email }
        log.info("[canvas-sync] {} ({}) read {} student override(s)", token.email, token.role, overrides.size)
        return ResponseEntity.ok(overrides)
    }

    /** Adds an override, or repoints an existing one - re-running with a corrected id just works. */
    @PostMapping("/overrides")
    fun putOverride(
        @RequestParam email: String,
        @RequestParam studentId: String,
        @RequestHeader("Authorization", required = false) authHeader: String?,
    ): ResponseEntity<Any> {
        val normalizedEmail = email.trim().lowercase()
        val normalizedId = studentId.trim()
        if (normalizedEmail.isEmpty() || normalizedId.isEmpty()) {
            return error(HttpStatus.BAD_REQUEST, "Both email and studentId are required")
        }
        val token = when (val access = authorizer.authorizeStudentChange(authHeader, normalizedEmail)) {
            is CliTokenAccess.Denied -> return access.response
            is CliTokenAccess.Granted -> access.token
        }
        val previous = studentOverrideRepository.findById(normalizedEmail).orElse(null)?.studentId
        studentOverrideRepository.save(StudentOverride(normalizedEmail, normalizedId))
        log.info(
            "[canvas-sync] {} set student override {} -> {}{}",
            token.email, normalizedEmail, normalizedId,
            if (previous != null) " (was $previous)" else "",
        )
        val verb = if (previous != null) "Updated" else "Added"
        return ResponseEntity.ok(mapOf("message" to "$verb override $normalizedEmail -> $normalizedId"))
    }

    @DeleteMapping("/overrides")
    fun removeOverride(
        @RequestParam email: String,
        @RequestHeader("Authorization", required = false) authHeader: String?,
    ): ResponseEntity<Any> {
        val normalizedEmail = email.trim().lowercase()
        val token = when (val access = authorizer.authorizeStudentChange(authHeader, normalizedEmail)) {
            is CliTokenAccess.Denied -> return access.response
            is CliTokenAccess.Granted -> access.token
        }
        if (!studentOverrideRepository.existsById(normalizedEmail)) {
            return error(HttpStatus.NOT_FOUND, "No override for $normalizedEmail")
        }
        studentOverrideRepository.deleteById(normalizedEmail)
        log.info("[canvas-sync] {} removed student override {}", token.email, normalizedEmail)
        return ResponseEntity.ok(mapOf("message" to "Removed override $normalizedEmail"))
    }

    private fun error(status: HttpStatus, message: String): ResponseEntity<Any> =
        ResponseEntity.status(status).body(mapOf("error" to message))
}
