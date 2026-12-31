package com.cs30.server.controller

import com.cs30.server.dto.AdminOperationResult
import com.cs30.server.dto.LabFileInput
import com.cs30.server.models.CliTokenRole
import com.cs30.server.service.CliTokenAccess
import com.cs30.server.service.CliTokenAuthorizer
import com.cs30.server.service.CourseAdminService
import com.cs30.server.service.CourseYamlService
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * Lab administration over HTTP, for the CLI's addlab, cancellab, updateproblemlanguage and
 * doctor --labs. The admin may act on any course, a TA on the courses they are assigned to (see
 * [CliTokenAuthorizer.authorizeCourse]); the work is [CourseAdminService]'s.
 */
@RestController
@RequestMapping("/api/admin")
class LabAdminController(
    private val authorizer: CliTokenAuthorizer,
    private val courseAdminService: CourseAdminService,
    private val courseYamlService: CourseYamlService,
) {
    private val log = LoggerFactory.getLogger(LabAdminController::class.java)

    /**
     * Adds or updates the lab in a lab file, sent as the request body. The course is named inside
     * the file, so the file is read before the token is checked against that course.
     */
    @PutMapping("/labs")
    fun addLab(
        @RequestBody(required = false) yaml: String?,
        @RequestHeader("Authorization", required = false) authHeader: String?,
        @RequestHeader(REQUEST_ID_HEADER, required = false) requestId: String?,
    ): ResponseEntity<Any> {
        // A bad token is told so before anything is said about its file.
        (authorizer.authorize(authHeader) as? CliTokenAccess.Denied)?.let { return it.response }
        if (yaml.isNullOrBlank()) return AdminOperationResult.invalid("The lab file is empty").toResponse()
        val input: LabFileInput = try {
            courseYamlService.parseLabFile(yaml)
        } catch (e: Exception) {
            return AdminOperationResult.invalid("Error parsing the lab file: ${e.message}").toResponse()
        }
        return authorizer.forCourse(authHeader, input.code) { token ->
            courseAdminService.addLab(input)
                .logged(log, "set lab ${input.labNumber} of ${input.code}", token, requestId).toResponse()
        }
    }

    @DeleteMapping("/courses/{code}/labs/{lab}")
    fun cancelLab(
        @PathVariable code: String,
        @PathVariable lab: Int,
        @RequestHeader("Authorization", required = false) authHeader: String?,
        @RequestHeader(REQUEST_ID_HEADER, required = false) requestId: String?,
    ): ResponseEntity<Any> = authorizer.forCourse(authHeader, code) { token ->
        courseAdminService.cancelLab(code, lab).logged(log, "cancelled lab $lab of $code", token, requestId).toResponse()
    }

    @PatchMapping("/courses/{code}/labs/{lab}/problems/{problem}/language")
    fun updateProblemLanguage(
        @PathVariable code: String,
        @PathVariable lab: Int,
        @PathVariable problem: String,
        @RequestParam language: String,
        @RequestHeader("Authorization", required = false) authHeader: String?,
        @RequestHeader(REQUEST_ID_HEADER, required = false) requestId: String?,
    ): ResponseEntity<Any> = authorizer.forCourse(authHeader, code) { token ->
        if (language.isBlank()) return@forCourse AdminOperationResult.invalid("The language is empty").toResponse()
        courseAdminService.updateProblemLanguage(code, lab, problem, language)
            .logged(log, "set the language of $problem in lab $lab of $code to $language", token, requestId).toResponse()
    }

    /**
     * The labs a health check covers (see [CourseAdminService.labsToCheck]): all of [code]'s, or
     * with none every lab still to come - in every course for the admin, in a TA's own for a TA.
     * The client then checks them one at a time ([checkLab]), reporting each as it finishes.
     */
    @GetMapping("/labs")
    fun labsToCheck(
        @RequestParam(required = false) code: String?,
        @RequestHeader("Authorization", required = false) authHeader: String?,
    ): ResponseEntity<Any> {
        if (code != null) {
            return authorizer.forCourse(authHeader, code) {
                ResponseEntity.ok(courseAdminService.labsToCheck(code).orEmpty())
            }
        }
        return when (val access = authorizer.authorize(authHeader)) {
            is CliTokenAccess.Denied -> access.response
            is CliTokenAccess.Granted -> {
                val taEmail = access.token.email.takeIf { access.token.role == CliTokenRole.TA }
                ResponseEntity.ok(courseAdminService.labsToCheck(null, taEmail).orEmpty())
            }
        }
    }

    /**
     * One lab's health: its problem files, and whether an accepted solution grades AC. Slow - each
     * problem is a real submission to the judge - so the client allows it the long timeout.
     */
    @GetMapping("/courses/{code}/labs/{lab}/health")
    fun checkLab(
        @PathVariable code: String,
        @PathVariable lab: Int,
        @RequestHeader("Authorization", required = false) authHeader: String?,
        @RequestHeader(REQUEST_ID_HEADER, required = false) requestId: String?,
    ): ResponseEntity<Any> = authorizer.forCourse(authHeader, code) { token ->
        log.info("[course-admin] {} checking lab {} of {} [request {}]", token.email, lab, code, requestId)
        courseAdminService.checkLab(code, lab)?.let { ResponseEntity.ok<Any>(it) }
            ?: AdminOperationResult.notFound("Course not found: $code").toResponse()
    }
}
