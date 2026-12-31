package com.cs30.server.dto

import com.fasterxml.jackson.annotation.JsonIgnore
import java.time.LocalDateTime

data class AdminCliTokenInfo(
    val id: String,
    val email: String,
    val role: String
)

data class AdminCheckSessionResponse(
    val hasActiveSession: Boolean,
    val email: String?
)

/**
 * The body every admin operation answers with, whatever the outcome: the lines to show the user
 * ([messages]), what went wrong ([errors]), and whether anything was changed. [error] repeats
 * [errors] in the `{"error": …}` field every other endpoint fails with, so clients that only read
 * that field still show the reason.
 *
 * [outcome] says how it went for the HTTP status (see CourseAdminController) and is not sent: the
 * status line carries it.
 */
data class AdminOperationResult(
    val messages: List<String> = emptyList(),
    val errors: List<String> = emptyList(),
    val changed: Boolean = false,
    @get:JsonIgnore val outcome: AdminOutcome = if (errors.isEmpty()) AdminOutcome.DONE else AdminOutcome.REFUSED,
) {
    val error: String? get() = errors.takeIf { it.isNotEmpty() }?.joinToString("\n")

    companion object {
        fun notFound(message: String) = AdminOperationResult(errors = listOf(message), outcome = AdminOutcome.NOT_FOUND)

        /** The request itself was wrong, such as a course file that does not parse or a malformed date. */
        fun invalid(message: String) = AdminOperationResult(errors = listOf(message), outcome = AdminOutcome.INVALID)
    }
}

/** One lab of one course, as the lab health check lists what it is about to check. [startDateTime] is UTC. */
data class LabRef(
    val code: String,
    val section: Int,
    val labNumber: Int,
    val startDateTime: LocalDateTime,
)

/** How an admin operation went. */
enum class AdminOutcome { DONE, NOT_FOUND, REFUSED, INVALID }
