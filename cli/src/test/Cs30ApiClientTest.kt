package cli

import com.cs30.cli.Cs30ApiClient
import com.cs30.cli.Cs30ApiException
import com.cs30.server.dto.CourseQuery
import com.cs30.server.dto.CourseRef
import com.fasterxml.jackson.core.JacksonException
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.Executors

/**
 * The CLI's side of the contract with CanvasSyncController and CourseAdminController, against a stand-in server: what goes
 * on the wire, how the JSON comes back, and how each failure reads to the person running the
 * command - those messages are all they get, since the server's log is not in front of them.
 */
class Cs30ApiClientTest {

    private lateinit var server: HttpServer
    private var status = 200
    private var body = ""
    private var contentType = "application/json"
    private var receivedAuthorization: String? = null
    private var receivedTarget: String? = null
    private var receivedMethod: String? = null
    private var receivedRequestId: String? = null
    private var receivedAccept: String? = null
    private var receivedContentType: String? = null
    private var receivedBody: String? = null
    /** How long the stand-in server waits before it answers. */
    private var delayMillis = 0L

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        // More than one thread, so a request the client gave up on does not hold up the next.
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/") { exchange ->
            receivedAuthorization = exchange.requestHeaders.getFirst("Authorization")
            receivedTarget = exchange.requestURI.toString()
            receivedMethod = exchange.requestMethod
            receivedRequestId = exchange.requestHeaders.getFirst("X-Request-Id")
            receivedAccept = exchange.requestHeaders.getFirst("Accept")
            receivedContentType = exchange.requestHeaders.getFirst("Content-Type")
            receivedBody = exchange.requestBody.readBytes().decodeToString()
            if (delayMillis > 0) Thread.sleep(delayMillis)
            val bytes = body.toByteArray()
            exchange.responseHeaders.add("Content-Type", contentType)
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @AfterEach
    fun stop() {
        server.stop(0)
    }

    private fun baseUrl() = "http://127.0.0.1:${server.address.port}/"

    private fun client(token: String = "secret", longRequestTimeout: Duration = Duration.ofSeconds(600)) =
        Cs30ApiClient(baseUrl(), token, longRequestTimeout)

    private val planJson = """
        {"courseCode":"CS30","section":1,"labNumber":1,
         "startDateTime":"2026-02-10T10:00:00","endDateTime":"2026-02-10T11:15:00",
         "problems":[{"name":"babyshark","note":"Bonus"},{"name":"tenkinds","note":null}],
         "studentEmails":["a@example.com","b@sjsu.edu"],
         "addedLater":true}
    """.trimIndent()

    @Test
    fun `labPlan sends the token, asks for the lab by query, and parses the plan`() {
        body = planJson

        val plan = client().labPlan("CS 30", 1)

        assertEquals("Bearer secret", receivedAuthorization)
        assertEquals("/api/admin/canvas/lab?code=CS+30&lab=1", receivedTarget)
        assertEquals("CS30", plan.courseCode)
        assertEquals(1, plan.labNumber)
        assertEquals(LocalDateTime.of(2026, 2, 10, 10, 0), plan.startDateTime)
        assertEquals(LocalDateTime.of(2026, 2, 10, 11, 15), plan.endDateTime)
        assertEquals(listOf("babyshark", "tenkinds"), plan.problems.map { it.name })
        assertEquals("Bonus", plan.problems[0].note)
        assertNull(plan.problems[1].note)
        assertEquals(listOf("a@example.com", "b@sjsu.edu"), plan.studentEmails)
    }

    @Test
    fun `bestSubmissions names the problem and parses the list`() {
        body = """
            [{"email":"a@example.com","submission":{"highestPassed":7,"total":10,
              "fileName":"submission-2026-07-27T21-39-23.py","code":"print(1)\n","submittedAt":"2026-07-27T21-39-23"}}]
        """.trimIndent()

        val submissions = client().bestSubmissions("CS30", 1, "baby shark")

        assertEquals(
            "/api/admin/canvas/lab/submissions?code=CS30&lab=1&problem=baby+shark",
            receivedTarget,
        )
        assertEquals(1, submissions.size)
        assertEquals("a@example.com", submissions[0].email)
        assertEquals(7, submissions[0].submission.highestPassed)
        assertEquals("print(1)\n", submissions[0].submission.code)
        assertEquals("2026-07-27T21-39-23", submissions[0].submission.submittedAt)

        body = "[]"
        assertTrue(client().bestSubmissions("CS30", 1, "babyshark").isEmpty())
    }

    @Test
    fun `findCourses sends only the filters given and parses the list`() {
        body = """[{"code":"CS30-S26-S1","section":1}]"""

        assertEquals(listOf(CourseRef("CS30-S26-S1", 1)), client().findCourses(CourseQuery("cs 3")))
        assertEquals("/api/admin/canvas/courses?code=cs+3", receivedTarget)

        client().findCourses(CourseQuery("cs30", active = true))
        assertEquals("/api/admin/canvas/courses?code=cs30&active=true", receivedTarget)

        body = "[]"
        assertTrue(client().findCourses(CourseQuery(active = true)).isEmpty())
        assertEquals("/api/admin/canvas/courses?active=true", receivedTarget)
    }

    @Test
    fun `studentOverrides reads the list from the overrides endpoint`() {
        body = """[{"email":"student@example.com","studentId":"000123456"}]"""

        val overrides = client().studentOverrides()

        assertEquals("GET", receivedMethod)
        assertEquals("/api/admin/canvas/overrides", receivedTarget)
        assertEquals(1, overrides.size)
        assertEquals("student@example.com", overrides[0].email)
        assertEquals("000123456", overrides[0].studentId)

        body = "[]"
        assertTrue(client().studentOverrides().isEmpty())
    }

    @Test
    fun `the override changes go on the query and come back as the server's message`() {
        body = """{"message":"Added override student@example.com -> 000123456"}"""
        assertEquals(
            "Added override student@example.com -> 000123456",
            client().addStudentOverride("student@example.com", "000123456"),
        )
        assertEquals("POST", receivedMethod)
        assertEquals("/api/admin/canvas/overrides?email=student%40example.com&studentId=000123456", receivedTarget)

        body = """{"message":"Removed override student@example.com"}"""
        assertEquals("Removed override student@example.com", client().removeStudentOverride("student@example.com"))
        assertEquals("DELETE", receivedMethod)
        assertEquals("/api/admin/canvas/overrides?email=student%40example.com", receivedTarget)
    }

    @Test
    fun `an HTML answer from an older server throws, never a false success`() {
        // A server without the endpoint answers unknown paths with the web app's page, HTTP 200.
        // The JacksonException reaches the command, which prints NOT_JSON_ERROR for it.
        contentType = "text/html"
        body = "<!DOCTYPE html><html><body>CS30 Code Editor</body></html>"

        assertThrows(JacksonException::class.java) { client().studentOverrides() }
        // The add must not report OK when nothing understood it.
        assertThrows(JacksonException::class.java) { client().addStudentOverride("a@example.com", "1") }
    }

    @Test
    fun `an override change refused for a non-admin token reads in the server's words`() {
        status = 403
        body = """{"error":"Only the admin can change student overrides"}"""

        assertEquals(
            "Only the admin can change student overrides",
            failure { client().addStudentOverride("a@example.com", "1") },
        )
    }

    private fun failure(block: () -> Unit): String =
        assertThrows(Cs30ApiException::class.java) { block() }.message!!

    @Test
    fun `a refused token says so, with the server's reason`() {
        status = 401
        body = """{"error":"Valid CLI token required"}"""

        val message = failure { client("wrong").labPlan("CS30", 1) }

        assertEquals("the server rejected the CLI token: Valid CLI token required", message)
    }

    @Test
    fun `a refusal or a miss is reported in the server's words`() {
        status = 403
        body = """{"error":"This token is not the TA for CS30"}"""
        assertEquals(
            "This token is not the TA for CS30",
            failure { client().labPlan("CS30", 1) },
        )

        status = 404
        body = """{"error":"Lab 9 not found in CS30. Labs: 1, 2"}"""
        assertEquals(
            "Lab 9 not found in CS30. Labs: 1, 2",
            failure { client().labPlan("CS30", 9) },
        )
    }

    @Test
    fun `an unexpected status shows what was asked and what came back`() {
        status = 502
        contentType = "text/html"
        body = "<html>Bad Gateway</html>"

        val message = failure { client().bestSubmissions("CS30", 1, "babyshark") }

        assertEquals(
            "read submissions for babyshark in lab 1 of CS30 failed: HTTP 502: Bad Gateway",
            message,
        )
    }

    @Test
    fun `a server that cannot be reached is reported as such`() {
        val url = baseUrl()
        server.stop(0)

        val message = failure { Cs30ApiClient(url, "secret").labPlan("CS30", 1) }

        assertTrue(message.startsWith("cannot reach $url: "), message)
        // The JDK's ConnectException carries no message; the class name stands in rather than "null".
        assertTrue(message.removePrefix("cannot reach $url: ").isNotBlank() && !message.endsWith("null"), message)
    }

    @Test
    fun `missing configuration is reported before any request is made`() {
        assertEquals(
            "no cs30 server configured: pass --server, set CS30_BACKEND_URL, or put cs30.backend.url in cs30.properties",
            failure { Cs30ApiClient("", "secret").labPlan("CS30", 1) },
        )
        assertEquals(
            "no CLI token: pass --token, set CS30_ADMIN_TOKEN, or put cs30.cli.token in cs30.properties",
            failure { client(token = " ").labPlan("CS30", 1) },
        )
        assertNull(receivedTarget, "nothing should have reached the server")
    }

    // ---------------------------------------------------------------- admin operations

    @Test
    fun `findCourse puts the code in the path and parses the result`() {
        body = """{"messages":["Course: CS 30-S1 (Section 1)"],"errors":[],"changed":false,"error":null,"addedLater":1}"""

        val result = client().findCourse("CS 30-S1")

        assertEquals("/api/admin/courses/CS%2030-S1", receivedTarget)
        assertEquals("GET", receivedMethod)
        assertEquals(listOf("Course: CS 30-S1 (Section 1)"), result.messages)
        assertTrue(result.errors.isEmpty())
    }

    @Test
    fun `a 404 or 409 result is returned to report, not thrown`() {
        status = 404
        body = """{"messages":[],"errors":["Course not found: NOPE"],"changed":false,"error":"Course not found: NOPE"}"""
        assertEquals(listOf("Course not found: NOPE"), client().findCourse("NOPE").errors)

        status = 409
        body = """{"messages":[],"errors":["no problem repo"],"changed":false,"error":"no problem repo"}"""
        assertEquals(listOf("no problem repo"), client().validateCourse("CS30-F26-S1").errors)
        assertEquals("/api/admin/courses/CS30-F26-S1/validation", receivedTarget)
    }

    @Test
    fun `a refused token is still an exception for admin operations`() {
        status = 403
        body = """{"error":"This token is not the TA for CS30-F26-S2"}"""

        assertEquals("This token is not the TA for CS30-F26-S2", failure { client().findCourse("CS30-F26-S2") })
    }

    @Test
    fun `findStudent sends the email as a query parameter`() {
        body = """{"messages":["Student: a+b@sjsu.edu"],"errors":[],"changed":false}"""

        client().findStudent("a+b@sjsu.edu")

        assertEquals("/api/admin/students?email=a%2Bb%40sjsu.edu", receivedTarget)
    }

    @Test
    fun `exportCourse asks for YAML and returns the text as it is`() {
        contentType = "text/yaml"
        body = "sections:\n- code: \"CS30-F26-S1\"\n"

        assertEquals(body, client().exportCourse("CS30-F26-S1"))
        assertEquals("/api/admin/courses/CS30-F26-S1/export", receivedTarget)
        assertEquals("text/yaml, application/json", receivedAccept)
    }

    @Test
    fun `every request of one client carries the same request id`() {
        body = """{"messages":[],"errors":[],"changed":false}"""
        val client = client()

        client.findCourse("A")
        val first = receivedRequestId
        client.findStudent("a@sjsu.edu")

        assertEquals(client.requestId, first)
        assertEquals(client.requestId, receivedRequestId)
        assertTrue(client.requestId != client().requestId, "each run gets its own id")
    }

    // ==================== course and roster changes ====================

    @Test
    fun `applyCourseFile sends the file as the body of a PUT and parses the result`() {
        body = """{"messages":["Added course: CS30-F26-S1 (Section 1)"],"errors":[],"changed":true}"""
        val yaml = "startDate: 2026-09-01\nsections:\n  - code: CS30-F26-S1\n"

        val result = client().applyCourseFile(yaml)

        assertEquals("PUT", receivedMethod)
        assertEquals("/api/admin/courses", receivedTarget)
        assertEquals("application/yaml", receivedContentType)
        assertEquals(yaml, receivedBody)
        assertEquals(listOf("Added course: CS30-F26-S1 (Section 1)"), result.messages)
        assertTrue(result.changed)
    }

    @Test
    fun `a course file the server cannot parse comes back as a result, not an exception`() {
        status = 400
        body = """{"messages":[],"errors":["Error parsing the course file: bad"],"changed":false,"error":"Error parsing the course file: bad"}"""

        val result = client().applyCourseFile("not: [yaml")

        assertEquals(listOf("Error parsing the course file: bad"), result.errors)
    }

    @Test
    fun `each roster change goes to its own method and path, with the email as a query`() {
        body = """{"messages":["ok"],"errors":[],"changed":true}"""
        val c = client()

        c.addStudent("CS30 F26", "a+b@sjsu.edu")
        assertEquals("POST" to "/api/admin/courses/CS30%20F26/students?email=a%2Bb%40sjsu.edu", receivedMethod to receivedTarget)
        c.removeStudent("CS30-F26-S1", "amy@sjsu.edu")
        assertEquals("DELETE" to "/api/admin/courses/CS30-F26-S1/students?email=amy%40sjsu.edu", receivedMethod to receivedTarget)
        c.addTa("CS30-F26-S1", "ta@sjsu.edu")
        assertEquals("POST" to "/api/admin/courses/CS30-F26-S1/tas?email=ta%40sjsu.edu", receivedMethod to receivedTarget)
        c.removeTa("CS30-F26-S1", "ta@sjsu.edu")
        assertEquals("DELETE" to "/api/admin/courses/CS30-F26-S1/tas?email=ta%40sjsu.edu", receivedMethod to receivedTarget)
        c.changeEndDate("CS30-F26-S1", LocalDate.of(2026, 12, 20))
        assertEquals("PATCH" to "/api/admin/courses/CS30-F26-S1/end-date?endDate=2026-12-20", receivedMethod to receivedTarget)
        c.removeCourse("CS30-F26-S1")
        assertEquals("DELETE" to "/api/admin/courses/CS30-F26-S1", receivedMethod to receivedTarget)
    }

    @Test
    fun `a change refused for the token's role reads as the server's reason`() {
        status = 403
        body = """{"error":"Only the admin token can do this"}"""

        val e = assertThrows(Cs30ApiException::class.java) { client().addStudent("CS30-F26-S1", "amy@sjsu.edu") }

        assertTrue(e.message!!.contains("Only the admin token can do this"), e.message)
    }

    @Test
    fun `a request that outlives its timeout says it is safe to re-run, with the request id to look up`() {
        delayMillis = 3_000
        val c = client(longRequestTimeout = Duration.ofSeconds(1))

        val e = assertThrows(Cs30ApiException::class.java) { c.applyCourseFile("sections: []") }

        assertTrue(e.message!!.contains("timed out after 1s"), e.message)
        assertTrue(e.message!!.contains("safe to re-run"), e.message)
        assertTrue(e.message!!.contains(c.requestId), e.message)
    }

    // ==================== labs, problems, uploads ====================

    @Test
    fun `uploadProblem sends the zip and the course as one multipart form, and reads back the problem's name`() {
        body = """{"success":true,"problemName":"hello"}"""

        val name = client().uploadProblem("CS30-F26-S1", byteArrayOf(80, 75, 3, 4), "hello.zip")

        assertEquals("hello", name)
        assertEquals("POST" to "/api/ta/problems/upload", receivedMethod to receivedTarget)
        assertTrue(receivedContentType!!.startsWith("multipart/form-data; boundary="), receivedContentType)
        assertTrue(receivedBody!!.contains("name=\"courseCode\"\r\n\r\nCS30-F26-S1\r\n"), receivedBody)
        assertTrue(receivedBody!!.contains("name=\"file\"; filename=\"hello.zip\""), receivedBody)
        assertTrue(receivedBody!!.contains("PK"), "the zip's bytes are in the form")
    }

    @Test
    fun `uploadProblems returns the names the server added, and a refused upload reads as its reason`() {
        body = """{"success":true,"problemsAdded":2,"problemNames":["alpha","beta"]}"""
        assertEquals(listOf("alpha", "beta"), client().uploadProblems("CS30-F26-S1", byteArrayOf(1)))
        assertEquals("/api/ta/problems/upload-batch", receivedTarget)

        status = 403
        body = """{"error":"This token is not the TA for CS30-F26-S1"}"""
        val e = assertThrows(Cs30ApiException::class.java) { client().uploadProblems("CS30-F26-S1", byteArrayOf(1)) }
        assertEquals("This token is not the TA for CS30-F26-S1", e.message)
    }

    @Test
    fun `lab changes go to the lab's path`() {
        body = """{"messages":["ok"],"errors":[],"changed":true}"""
        val c = client()

        c.addLab("code: CS30-F26-S1\n")
        assertEquals("PUT" to "/api/admin/labs", receivedMethod to receivedTarget)
        assertEquals("code: CS30-F26-S1\n", receivedBody)
        c.cancelLab("CS30-F26-S1", 2)
        assertEquals("DELETE" to "/api/admin/courses/CS30-F26-S1/labs/2", receivedMethod to receivedTarget)
        c.updateProblemLanguage("CS30-F26-S1", 1, "two words", "c++")
        assertEquals(
            "PATCH" to "/api/admin/courses/CS30-F26-S1/labs/1/problems/two%20words/language?language=c%2B%2B",
            receivedMethod to receivedTarget,
        )
        c.removeProblem("CS30-F26-S1", "hello")
        assertEquals("DELETE" to "/api/admin/courses/CS30-F26-S1/problems/hello", receivedMethod to receivedTarget)
    }

    @Test
    fun `the labs to check and each lab's health parse from the server's JSON`() {
        body = """[{"code":"CS30-F26-S1","section":1,"labNumber":2,"startDateTime":"2026-10-01T17:00:00"}]"""
        val labs = client().labsToCheck(null)
        assertEquals("/api/admin/labs", receivedTarget)
        assertEquals(LocalDateTime.of(2026, 10, 1, 17, 0), labs.single().startDateTime)

        client().labsToCheck("CS30-F26-S1")
        assertEquals("/api/admin/labs?code=CS30-F26-S1", receivedTarget)

        body = """{"courseId":"x","labNumber":2,"ok":false,"judgeReachable":false,"judgeReady":false,"problems":[]}"""
        val report = client().checkLab("CS30-F26-S1", 2)
        assertEquals("/api/admin/courses/CS30-F26-S1/labs/2/health", receivedTarget)
        assertEquals(false, report.judgeReachable)
    }

    @Test
    fun `an error page instead of JSON is reported by its title, not printed raw`() {
        status = 400
        contentType = "text/html"
        body = "<!doctype html><html><head><title>HTTP Status 400 – Bad Request</title><style>body {}</style></head></html>"

        val e = assertThrows(Cs30ApiException::class.java) { client().removeProblem("CS30-F26-S1", "x") }

        assertEquals("remove problem x failed: HTTP 400: HTTP Status 400 – Bad Request", e.message)
    }
}
