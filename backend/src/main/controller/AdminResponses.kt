package com.cs30.server.controller

import com.cs30.server.dto.AdminOperationResult
import com.cs30.server.dto.AdminOutcome
import com.cs30.server.models.CliToken
import com.cs30.server.service.CliTokenAccess
import com.cs30.server.service.CliTokenAuthorizer
import org.slf4j.Logger
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity

// What the admin controllers the CLI calls (courses, labs, problems) have in common: how they let
// a token in, how a result becomes a response, and how a change is logged.

/** The header clients identify a request by, so a run that timed out on the client can be found in the server log. */
internal const val REQUEST_ID_HEADER = "X-Request-Id"

/** Runs [work] only for the admin token; otherwise answers with the refusal. */
internal inline fun CliTokenAuthorizer.forAdmin(
    authHeader: String?,
    work: (CliToken) -> ResponseEntity<Any>,
): ResponseEntity<Any> = when (val access = authorizeAdmin(authHeader)) {
    is CliTokenAccess.Denied -> access.response
    is CliTokenAccess.Granted -> work(access.token)
}

/** Runs [work] when the token may act on the course with this [code]; otherwise answers with the refusal. */
internal inline fun CliTokenAuthorizer.forCourse(
    authHeader: String?,
    code: String,
    work: (CliToken) -> ResponseEntity<Any>,
): ResponseEntity<Any> = when (val access = authorizeCourse(authHeader, code)) {
    is CliTokenAccess.Denied -> access.response
    is CliTokenAccess.Granted -> work(access.token)
}

/** The result with the status its outcome calls for. */
internal fun AdminOperationResult.toResponse(): ResponseEntity<Any> {
    val status = when (outcome) {
        AdminOutcome.DONE -> HttpStatus.OK
        AdminOutcome.NOT_FOUND -> HttpStatus.NOT_FOUND
        AdminOutcome.REFUSED -> HttpStatus.CONFLICT
        AdminOutcome.INVALID -> HttpStatus.BAD_REQUEST
    }
    return ResponseEntity.status(status).body(this)
}

/** Logs what a change did - including when it changed nothing or was refused - and passes it on. */
internal fun AdminOperationResult.logged(log: Logger, action: String, token: CliToken, requestId: String?): AdminOperationResult {
    log.info("[course-admin] {} {}: {} (changed={}) [request {}]", token.email, action, outcome, changed, requestId)
    return this
}
