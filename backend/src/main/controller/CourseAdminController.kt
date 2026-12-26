package com.cs30.server.controller

import com.cs30.server.dto.AdminOperationResult
import com.cs30.server.dto.AdminOutcome
import com.cs30.server.models.CliToken
import com.cs30.server.models.CliTokenRole
import com.cs30.server.service.CliTokenAccess
import com.cs30.server.service.CliTokenAuthorizer
import com.cs30.server.service.CourseAdminService
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * Course administration over HTTP, for the CLI: each endpoint checks the CLI token with
 * [CliTokenAuthorizer] and hands the work to [CourseAdminService]. Under /api/admin/, so the IP
 * allowlist and kiosk gate leave it alone (see WebConfig) and the CLI works from any machine.
 *
 * Clients send an `X-Request-Id`; it is logged with each operation, so a run that timed out on the
 * client can be found in the server log.
 */
@RestController
@RequestMapping("/api/admin")
class CourseAdminController(
    private val authorizer: CliTokenAuthorizer,
    private val courseAdminService: CourseAdminService,
) {
    private val log = LoggerFactory.getLogger(CourseAdminController::class.java)

    @GetMapping("/courses/{code}")
    fun findCourse(
        @PathVariable code: String,
        @RequestHeader("Authorization", required = false) authHeader: String?,
        @RequestHeader(REQUEST_ID, required = false) requestId: String?,
    ): ResponseEntity<Any> = forCourse(authHeader, code) { token ->
        log.info("[course-admin] {} ({}) read {} [request {}]", token.email, token.role, code, requestId)
        courseAdminService.findCourse(code).toResponse()
    }

    /** A TA sees only the courses they are assigned to; see [CourseAdminService.findStudent]. */
    @GetMapping("/students")
    fun findStudent(
        @RequestParam email: String,
        @RequestHeader("Authorization", required = false) authHeader: String?,
        @RequestHeader(REQUEST_ID, required = false) requestId: String?,
    ): ResponseEntity<Any> {
        val token = when (val access = authorizer.authorize(authHeader)) {
            is CliTokenAccess.Denied -> return access.response
            is CliTokenAccess.Granted -> access.token
        }
        log.info("[course-admin] {} ({}) looked up student {} [request {}]", token.email, token.role, email, requestId)
        val taEmail = token.email.takeIf { token.role == CliTokenRole.TA }
        return courseAdminService.findStudent(email, taEmail).toResponse()
    }

    /** The course.yml covering this course, as YAML text: what `exportcourse` saves. */
    @GetMapping("/courses/{code}/export")
    fun exportCourse(
        @PathVariable code: String,
        @RequestHeader("Authorization", required = false) authHeader: String?,
        @RequestHeader(REQUEST_ID, required = false) requestId: String?,
    ): ResponseEntity<Any> = forCourse(authHeader, code) { token ->
        log.info("[course-admin] {} ({}) exported {} [request {}]", token.email, token.role, code, requestId)
        val yaml = courseAdminService.exportCourse(code)
            ?: return@forCourse AdminOperationResult.notFound("Course not found: $code").toResponse()
        ResponseEntity.ok().contentType(YAML).body(yaml)
    }

    @GetMapping("/courses/{code}/validation")
    fun validateCourse(
        @PathVariable code: String,
        @RequestHeader("Authorization", required = false) authHeader: String?,
        @RequestHeader(REQUEST_ID, required = false) requestId: String?,
    ): ResponseEntity<Any> = forCourse(authHeader, code) { token ->
        log.info("[course-admin] {} ({}) validated {} [request {}]", token.email, token.role, code, requestId)
        courseAdminService.validateCourse(code).toResponse()
    }

    /** Runs [work] when the token may act on the course with this [code]; otherwise answers with the refusal. */
    private inline fun forCourse(
        authHeader: String?,
        code: String,
        work: (CliToken) -> ResponseEntity<Any>,
    ): ResponseEntity<Any> = when (val access = authorizer.authorizeCourse(authHeader, code)) {
        is CliTokenAccess.Denied -> access.response
        is CliTokenAccess.Granted -> work(access.token)
    }

    private fun AdminOperationResult.toResponse(): ResponseEntity<Any> {
        val status = when (outcome) {
            AdminOutcome.DONE -> HttpStatus.OK
            AdminOutcome.NOT_FOUND -> HttpStatus.NOT_FOUND
            AdminOutcome.REFUSED -> HttpStatus.CONFLICT
        }
        return ResponseEntity.status(status).body(this)
    }

    private companion object {
        const val REQUEST_ID = "X-Request-Id"
        val YAML: MediaType = MediaType("text", "yaml")
    }
}
