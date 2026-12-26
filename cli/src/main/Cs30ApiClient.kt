package com.cs30.cli

import com.cs30.server.dto.AdminOperationResult
import com.cs30.server.dto.CanvasLabPlan
import com.cs30.server.dto.CourseQuery
import com.cs30.server.dto.CourseRef
import com.cs30.server.dto.StudentBestSubmission
import com.cs30.server.dto.StudentOverrideDto
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Duration
import java.time.LocalDate
import java.util.UUID

/** Raised for any problem talking to the cs30 server, with a message fit to print as it is. */
class Cs30ApiException(message: String) : RuntimeException(message)

/**
 * The cs30 server as the commands that run remotely see it: the endpoints CanvasSyncController
 * and CourseAdminController expose, authenticated with the CLI token. This is the only way those commands reach cs30 - they
 * have no database or repository access of their own, so they can run from any machine.
 *
 * Configuration is checked on first use rather than in the constructor, so a command can still
 * print its help on a machine where nothing is configured yet.
 *
 * Every request of one command run carries the same [requestId] (`X-Request-Id`), which the server
 * logs, so a run can be traced in the server log.
 */
class Cs30ApiClient(
    private val baseUrl: String,
    private val token: String,
    /** For the operations that can take minutes on the server, such as importing a whole course. */
    private val longRequestTimeout: Duration = DEFAULT_LONG_REQUEST_TIMEOUT,
) {
    val requestId: String = UUID.randomUUID().toString()

    private val mapper = jacksonObjectMapper()
        .registerModule(JavaTimeModule())
        // The server may grow fields; an older CLI keeps working.
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)

    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(15))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    internal companion object {
        val REQUEST_TIMEOUT: Duration = Duration.ofSeconds(60)
        val DEFAULT_LONG_REQUEST_TIMEOUT: Duration = Duration.ofSeconds(600)
        const val OVERRIDES_PATH = "/api/admin/canvas/overrides"
    }

    // A JacksonException from any of these means the 2xx body was not the expected JSON -
    // typically the web app's HTML, which an older server answers with for a path it does not
    // know. The commands catch it and say so (see NOT_JSON_ERROR).

    /**
     * The courses a query fits, over those this token may see: one to go on with, none or several
     * to report. CourseQuery(active = true) alone is the courses that have not ended.
     */
    fun findCourses(query: CourseQuery): List<CourseRef> =
        mapper.readValue(
            get(
                "/api/admin/canvas/courses",
                listOfNotNull(
                    query.code?.let { "code" to it },
                    ("active" to "true").takeIf { query.active },
                ),
                "list courses matching $query",
            )
        )

    /** The lab as the Canvas commands need it. Throws Cs30ApiException when it cannot be read. */
    fun labPlan(code: String, lab: Int): CanvasLabPlan =
        mapper.readValue(
            get(
                "/api/admin/canvas/lab",
                labQuery(code, lab),
                "read lab $lab of $code",
            )
        )

    /** Every enrolled student's best submission for one problem of the lab - students without one are absent. */
    fun bestSubmissions(
        code: String,
        lab: Int,
        problem: String,
    ): List<StudentBestSubmission> =
        mapper.readValue(
            get(
                "/api/admin/canvas/lab/submissions",
                labQuery(code, lab) + ("problem" to problem),
                "read submissions for $problem in lab $lab of $code",
            )
        )

    /** Every student override: enrollment email → the Canvas student id to match instead. */
    fun studentOverrides(): List<StudentOverrideDto> =
        mapper.readValue(get(OVERRIDES_PATH, emptyList(), "read student overrides"))

    /** Adds an override, or repoints an existing one. Returns the server's message. */
    fun addStudentOverride(email: String, studentId: String): String =
        serverMessage(
            send("POST", OVERRIDES_PATH, listOf("email" to email, "studentId" to studentId), "add override for $email")
        )

    /** Removes an override. Returns the server's message; an unknown email is a Cs30ApiException. */
    fun removeStudentOverride(email: String): String =
        serverMessage(send("DELETE", OVERRIDES_PATH, listOf("email" to email), "remove override for $email"))

    /** The course's settings, TAs, labs and roster. */
    fun findCourse(code: String): AdminOperationResult =
        sendForResult("GET", coursePath(code), emptyList(), "read course $code")

    /** The courses a student is enrolled in (for a TA token, only the TA's own courses). */
    fun findStudent(email: String): AdminOperationResult =
        sendForResult("GET", "/api/admin/students", listOf("email" to email), "look up student $email")

    /** The course.yml covering the course, as the server's course.yml sync writes it. */
    fun exportCourse(code: String): String =
        // JSON too: a refusal or a miss comes back as a JSON error, which a YAML-only Accept would turn into a 406.
        send("GET", coursePath(code) + "/export", emptyList(), "export course $code", accept = "text/yaml, application/json")

    /** Whether every problem the course uses is in its problem pool. */
    fun validateCourse(code: String): AdminOperationResult =
        sendForResult("GET", coursePath(code) + "/validation", emptyList(), "validate course $code")

    /** Creates or updates every course in a course.yml. The server parses it, so its errors come back verbatim. */
    fun applyCourseFile(yaml: String): AdminOperationResult =
        sendForResult(
            "PUT", "/api/admin/courses", emptyList(), "apply the course file",
            body = yaml, contentType = "application/yaml", timeout = longRequestTimeout,
        )

    fun removeCourse(code: String): AdminOperationResult =
        sendForResult("DELETE", coursePath(code), emptyList(), "remove course $code")

    fun changeEndDate(code: String, endDate: LocalDate): AdminOperationResult =
        sendForResult("PATCH", coursePath(code) + "/end-date", listOf("endDate" to endDate.toString()), "change the end date of $code")

    fun addStudent(code: String, email: String): AdminOperationResult =
        sendForResult("POST", coursePath(code) + "/students", listOf("email" to email), "add student $email to $code")

    fun removeStudent(code: String, email: String): AdminOperationResult =
        sendForResult("DELETE", coursePath(code) + "/students", listOf("email" to email), "remove student $email from $code")

    fun addTa(code: String, email: String): AdminOperationResult =
        sendForResult("POST", coursePath(code) + "/tas", listOf("email" to email), "add TA $email to $code")

    fun removeTa(code: String, email: String): AdminOperationResult =
        sendForResult("DELETE", coursePath(code) + "/tas", listOf("email" to email), "remove TA $email from $code")

    private fun coursePath(code: String) = "/api/admin/courses/${segment(code)}"

    /** The `message` field of a success body. Not JSON at all throws, like every other response. */
    private fun serverMessage(body: String): String =
        mapper.readValue<Map<String, String?>>(body)["message"] ?: "OK"

    private fun labQuery(code: String, lab: Int) = listOf(
        "code" to code,
        "lab" to lab.toString(),
    )

    private fun requireConfig() {
        if (baseUrl.isBlank()) {
            throw Cs30ApiException(
                "no cs30 server configured: pass --server, set CS30_BACKEND_URL, or put cs30.backend.url in cs30.properties"
            )
        }
        if (token.isBlank()) {
            throw Cs30ApiException(
                "no CLI token: pass --token, set CS30_ADMIN_TOKEN, or put cs30.cli.token in cs30.properties"
            )
        }
    }

    private fun get(path: String, query: List<Pair<String, String>>, describe: String): String =
        send("GET", path, query, describe)

    /**
     * Sends an admin operation and returns its result - including when the server answers 4xx with
     * one, such as an unknown course, so the command reports it like any other outcome. A refusal
     * of the token itself, or an answer that is no result at all, is a Cs30ApiException as for [send].
     */
    private fun sendForResult(
        method: String,
        path: String,
        query: List<Pair<String, String>>,
        describe: String,
        body: String? = null,
        contentType: String? = null,
        timeout: Duration = REQUEST_TIMEOUT,
    ): AdminOperationResult {
        val (status, answer) = exchange(method, path, query, describe, "application/json", body, contentType, timeout)
        if (status in 200..299 || (status in 400..499 && status != 401 && status != 403 && isResult(answer))) {
            return mapper.readValue(answer)
        }
        throw failure(status, answer, describe)
    }

    /** Whether [body] is an AdminOperationResult rather than a bare `{"error": …}` or HTML. */
    private fun isResult(body: String): Boolean = try {
        mapper.readTree(body)?.has("errors") == true
    } catch (e: Exception) {
        false
    }

    /**
     * Sends [method] to [path] and returns the body of a 2xx response. Anything else becomes a
     * Cs30ApiException that says what went wrong in the server's own words when it gave any (the
     * `error` field of its JSON body), so a refused token or an unknown course reads the same over
     * HTTP as it did when the command ran on the server.
     */
    private fun send(
        method: String,
        path: String,
        query: List<Pair<String, String>>,
        describe: String,
        accept: String = "application/json",
    ): String {
        val (status, body) = exchange(method, path, query, describe, accept)
        if (status in 200..299) return body
        throw failure(status, body, describe)
    }

    /** One request, answered with its status and body; only a request that gets no answer throws. */
    private fun exchange(
        method: String,
        path: String,
        query: List<Pair<String, String>>,
        describe: String,
        accept: String,
        body: String? = null,
        contentType: String? = null,
        timeout: Duration = REQUEST_TIMEOUT,
    ): Pair<Int, String> {
        requireConfig()
        val url = baseUrl.trimEnd('/') + path +
            if (query.isEmpty()) "" else "?" +
                query.joinToString("&") { (name, value) -> name + "=" + URLEncoder.encode(value, Charsets.UTF_8) }
        val request = HttpRequest.newBuilder(URI.create(url))
            .header("Authorization", "Bearer $token")
            .header("Accept", accept)
            .header("X-Request-Id", requestId)
            .apply { contentType?.let { header("Content-Type", it) } }
            .timeout(timeout)
            .method(method, body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody())
            .build()

        val response = try {
            http.send(request, HttpResponse.BodyHandlers.ofString())
        } catch (e: HttpTimeoutException) {
            // The server may well have finished the work after the client stopped waiting.
            throw Cs30ApiException(
                "$describe timed out after ${timeout.seconds}s; the server may still be finishing it, " +
                    "and it is safe to re-run (request $requestId in the server log)"
            )
        } catch (e: IOException) {
            // A refused connection comes as a ConnectException with no message at all.
            val reason = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            throw Cs30ApiException("cannot reach $baseUrl: $reason")
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw Cs30ApiException("$describe interrupted")
        }

        return response.statusCode() to response.body().orEmpty()
    }

    /** What a non-2xx answer means, in the server's own words when it gave any. */
    private fun failure(status: Int, body: String, describe: String): Cs30ApiException {
        val error = errorMessage(body)
        return Cs30ApiException(
            when (status) {
                401 -> "the server rejected the CLI token: ${error ?: "HTTP 401"}"
                403, 404 -> error ?: "$describe failed: HTTP $status"
                else -> "$describe failed: HTTP $status" +
                    (error ?: body.take(300).takeIf { it.isNotBlank() })?.let { ": $it" }.orEmpty()
            }
        )
    }

    /** [value] as one URL path segment: a course code is written into the path. */
    private fun segment(value: String): String = URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

    /** The `error` field of the JSON body the server sends on failure, or null when there is none. */
    private fun errorMessage(body: String): String? = try {
        mapper.readTree(body)?.get("error")?.takeIf { it.isTextual }?.asText()
    } catch (e: Exception) {
        null
    }
}

/**
 * What a JacksonException out of Cs30ApiClient means to the person running a command: the server
 * answered 2xx but not with JSON - typically the web app's HTML for a path an older release does
 * not know. Every remote command catches the exception and prints this.
 */
internal const val NOT_JSON_ERROR =
    "ERROR: the server did not answer with JSON - it may be running a release without this endpoint"
