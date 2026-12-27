package com.cs30.server.controller

import com.cs30.server.service.CliTokenAuthorizer
import com.cs30.server.service.CourseAdminService
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The problem pool over HTTP, for the CLI's removeproblem. A course names the pool: the admin may
 * remove from any course's, a TA from their own courses'. Uploads are TaProblemController's.
 */
@RestController
@RequestMapping("/api/admin")
class ProblemAdminController(
    private val authorizer: CliTokenAuthorizer,
    private val courseAdminService: CourseAdminService,
) {
    private val log = LoggerFactory.getLogger(ProblemAdminController::class.java)

    @DeleteMapping("/courses/{code}/problems/{problem}")
    fun removeProblem(
        @PathVariable code: String,
        @PathVariable problem: String,
        @RequestHeader("Authorization", required = false) authHeader: String?,
        @RequestHeader(REQUEST_ID_HEADER, required = false) requestId: String?,
    ): ResponseEntity<Any> = authorizer.forCourse(authHeader, code) { token ->
        courseAdminService.removeProblem(code, problem)
            .logged(log, "removed problem $problem from the pool of $code", token, requestId).toResponse()
    }
}
