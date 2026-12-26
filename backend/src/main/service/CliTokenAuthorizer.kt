package com.cs30.server.service

import com.cs30.server.models.CliToken
import com.cs30.server.models.CliTokenRole
import com.cs30.server.repository.CourseRepository
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Service

/** The outcome of a [CliTokenAuthorizer] check: the caller's token, or why it was refused. */
sealed interface CliTokenAccess {
    data class Granted(val token: CliToken) : CliTokenAccess

    data class Denied(val status: HttpStatus, val message: String) : CliTokenAccess {
        /** The response to send instead of doing the work, in the `{"error": …}` shape the CLI prints. */
        val response: ResponseEntity<Any> get() = ResponseEntity.status(status).body(mapOf("error" to message))
    }
}

/**
 * Decides what a request's CLI token may do. The one place the rules for the endpoints the CLI
 * calls live, so every endpoint applies the same ones and the CLI itself enforces nothing:
 *
 * - the admin token may do anything;
 * - a TA token may act only on the courses that TA is assigned to (course_tas);
 * - PROFESSOR tokens are refused - courses have no owner yet to scope them to, and nothing issues one.
 *
 * A TA asking about a course that does not exist is refused exactly as for someone else's course,
 * so the answer reveals nothing about which courses exist.
 */
@Service
class CliTokenAuthorizer(
    private val cliTokenService: CliTokenService,
    private val courseRepository: CourseRepository,
) {
    private val log = LoggerFactory.getLogger(CliTokenAuthorizer::class.java)

    /** Any admin or TA token: for what is either global or narrowed to the TA's courses afterwards. */
    fun authorize(authHeader: String?): CliTokenAccess {
        val token = cliTokenService.resolveAuthorization(authHeader)
            ?: return CliTokenAccess.Denied(HttpStatus.UNAUTHORIZED, "Valid CLI token required")
        return when (token.role) {
            CliTokenRole.ADMIN, CliTokenRole.TA -> CliTokenAccess.Granted(token)
            else -> CliTokenAccess.Denied(HttpStatus.FORBIDDEN, "Only the admin or a TA can use this")
        }
    }

    /** The admin token only: adding and removing courses, students and TAs. */
    fun authorizeAdmin(authHeader: String?): CliTokenAccess =
        whenGranted(authorize(authHeader)) { token ->
            if (token.role == CliTokenRole.ADMIN) {
                CliTokenAccess.Granted(token)
            } else {
                log.warn("[cli-token] {} ({}) denied an admin-only action", token.email, token.role)
                CliTokenAccess.Denied(HttpStatus.FORBIDDEN, "Only the admin token can do this")
            }
        }

    /** The admin, or the TA of the course with this [code]. */
    fun authorizeCourse(authHeader: String?, code: String): CliTokenAccess =
        whenGranted(authorize(authHeader)) { token ->
            if (token.role == CliTokenRole.ADMIN || courseRepository.findByTaEmail(token.email).any { it.code == code }) {
                CliTokenAccess.Granted(token)
            } else {
                log.warn("[cli-token] TA {} denied: not the TA for {}", token.email, code)
                CliTokenAccess.Denied(HttpStatus.FORBIDDEN, "This token is not the TA for $code")
            }
        }

    /**
     * The admin, or the TA of a course [studentEmail] is enrolled in - the course rule carried from
     * the course to its students, for changes that are about one student rather than one course.
     */
    fun authorizeStudentChange(authHeader: String?, studentEmail: String): CliTokenAccess =
        whenGranted(authorize(authHeader)) { token ->
            val enrolled = token.role == CliTokenRole.ADMIN ||
                courseRepository.findByTaEmail(token.email).any { course ->
                    course.students.any { it.equals(studentEmail, ignoreCase = true) }
                }
            if (enrolled) {
                CliTokenAccess.Granted(token)
            } else {
                log.warn("[cli-token] TA {} denied: {} is not enrolled in their course(s)", token.email, studentEmail)
                CliTokenAccess.Denied(
                    HttpStatus.FORBIDDEN,
                    "This token can only change overrides for students enrolled in its own course(s), " +
                        "and $studentEmail is not",
                )
            }
        }

    private inline fun whenGranted(access: CliTokenAccess, check: (CliToken) -> CliTokenAccess): CliTokenAccess =
        when (access) {
            is CliTokenAccess.Denied -> access
            is CliTokenAccess.Granted -> check(access.token)
        }
}
