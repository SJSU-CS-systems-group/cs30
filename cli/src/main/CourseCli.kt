package com.cs30.cli

import com.cs30.server.dto.CourseInput
import com.cs30.server.service.AppTimeZoneService
import com.cs30.server.service.CourseService
import com.cs30.server.service.CourseYamlService
import com.cs30.server.service.GitService
import org.springframework.stereotype.Component
import picocli.CommandLine.Command
import picocli.CommandLine.Option
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.util.concurrent.Callable

/**
 * Add a new course from a YAML file. The YAML file should contain course details and a list of students.
 * Updates a course if it already exists (matched by code).
 */
@Command(name = "addcourse", description = ["Add a new course from YAML file"])
@Component
@org.springframework.context.annotation.Scope("prototype")
class AddCourse(
    private val courseService: CourseService,
    private val courseYamlService: CourseYamlService,
    private val gitService: GitService,
) : BaseCommand(), Callable<Int> {

    @Option(names = ["--course-file"], description = ["Path to YAML course file"], required = true)
    var filePath: String = ""

    override fun call(): Int {
        val file = java.io.File(filePath)

        if (!file.exists() || !file.isFile) {
            cli.err("ERROR: File not found: $filePath")
            return 1
        }

        // The same mapper that writes course.yml, so an exported file parses back in.
        val courseInput: CourseInput = try {
            courseYamlService.parse(file)
        } catch (e: Exception) {
            cli.err("ERROR: Error parsing file: ${e.message}")
            return 1
        }

        // Initialize git repos (shared across all sections) - skips if already exists
        try {
            if (courseInput.studentGitRepo.isNotBlank()) {
                cli.out("Initializing student git repository: ${courseInput.studentGitRepo}")
                gitService.initGitRepo(courseInput.studentGitRepo)
                cli.out("  ✓ Student repository ready")
            }
            if (courseInput.problemGitRepo.isNotBlank()) {
                cli.out("Initializing problem git repository: ${courseInput.problemGitRepo}")
                gitService.initGitRepo(courseInput.problemGitRepo)
                cli.out("  ✓ Problem repository ready")
            }
        } catch (e: Exception) {
            cli.err("ERROR: Failed to initialize git repositories: ${e.message}")
            return 1
        }

        val results = courseService.applyCourseFile(courseInput)
        results.forEach { if (it.startsWith("ERROR")) cli.err(it) else cli.out(it) }
        return if (results.any { it.startsWith("ERROR") }) 1 else 0
    }
}

/**
 * Add a new student to an existing course.
 * If the course does not exist, prints an error message.
 */
@Command(name = "addstudent", description = ["Add a student email to a course"])
@Component
@org.springframework.context.annotation.Scope("prototype")
class AddStudent(
    private val courseService: CourseService
) : BaseCommand(), Callable<Int> {

    @Option(names = ["--course-code"], description = ["Course code, e.g. CS30-F26-S1"], required = true)
    var code: String = ""

    @Option(names = ["--email"], description = ["Student email"], required = true)
    var email: String = ""

    override fun call(): Int {
        val result = courseService.addStudentToCourse(code, email)
        if (result.startsWith("Added")) cli.out(result) else cli.err(result)
        return if (result.startsWith("Added")) 0 else 1
    }
}

/**
 * Changes the end date of an existing course.
 */
@Command(name = "changeenddate", description = ["Changes end date of a course"])
@Component
@org.springframework.context.annotation.Scope("prototype")
class ChangeEndDate(
    private val appTimeZoneService: AppTimeZoneService,
    private val courseService: CourseService,
) : BaseCommand(), Callable<Int> {

    @Option(names = ["--course-code"], description = ["Course code, e.g. CS30-F26-S1"], required = true)
    var code: String = ""

    @Option(names = ["--end-date"], description = ["New end date (yyyy-MM-dd)"], required = true)
    var endDate: String = ""

    override fun call(): Int {
        val newEndDate = try {
            appTimeZoneService.toUtc(LocalDate.parse(endDate).atStartOfDay())
        } catch (e: Exception) {
            cli.err("ERROR: Invalid date format: $endDate (expected yyyy-MM-dd)")
            return 1
        }

        val result = courseService.changeEndDate(code, newEndDate)
        if (result.startsWith("ERROR")) cli.err(result) else cli.out(result)
        return if (result.startsWith("ERROR")) 1 else 0
    }
}

/**
 * Removes a course by code, only once it has ended.
 */
@Command(name = "removecourse", description = ["Removes a course"])
@Component
@org.springframework.context.annotation.Scope("prototype")
class RemoveCourse(
    private val courseService: CourseService
) : BaseCommand(), Callable<Int> {

    @Option(names = ["--course-code"], description = ["Course code, e.g. CS30-F26-S1"], required = true)
    var code: String = ""

    override fun call(): Int {
        val result = courseService.removeCourse(code)
        if (result.startsWith("Deleted")) cli.out(result) else cli.err(result)
        return if (result.startsWith("Deleted")) 0 else 1
    }
}

/**
 * Remove a student email from an existing course.
 */
@Command(name = "removestudent", description = ["Remove a student from a course"])
@Component
@org.springframework.context.annotation.Scope("prototype")
class RemoveStudent(
    private val courseService: CourseService
) : BaseCommand(), Callable<Int> {

    @Option(names = ["--course-code"], description = ["Course code, e.g. CS30-F26-S1"], required = true)
    var code: String = ""

    @Option(names = ["--email"], description = ["Student email"], required = true)
    var email: String = ""

    override fun call(): Int {
        val result = courseService.removeStudentFromCourse(code, email)
        if (result.startsWith("Removed")) cli.out(result) else cli.err(result)
        return if (result.startsWith("Removed")) 0 else 1
    }
}

@Command(name = FindCourse.NAME, description = ["Display course attributes and enrolled students"])
class FindCourse() : BaseCommand(), Callable<Int> {

    /** See Course2Canvas: set by main() or by tests, absent only in the help listing. */
    lateinit var cs30: Cs30ApiClient

    constructor(cs30: Cs30ApiClient) : this() {
        this.cs30 = cs30
    }

    @Option(names = ["--course-code"], description = ["Course code, e.g. CS30-F26-S1"], required = true)
    var code: String = ""

    override fun call(): Int = report { cs30.findCourse(code) }

    internal companion object {
        const val NAME = "findcourse"
    }
}

/**
 * Find all courses that contain a student email and print the course code and section.
 */
@Command(name = FindStudent.NAME, description = ["Find courses containing a student email"])
class FindStudent() : BaseCommand(), Callable<Int> {

    lateinit var cs30: Cs30ApiClient

    constructor(cs30: Cs30ApiClient) : this() {
        this.cs30 = cs30
    }

    @Option(names = ["--email"], description = ["Student email"], required = true)
    var email: String = ""

    override fun call(): Int = report { cs30.findStudent(email) }

    internal companion object {
        const val NAME = "findstudent"
    }
}

/**
 * Add a TA to a course section. A section may have several; this adds one and leaves the rest.
 * "setta" is kept as an alias for the command's earlier name, when a section had a single TA.
 */
@Command(
    name = "addta",
    aliases = ["setta"],
    description = ["Add a TA to a course section"],
)
@Component
@org.springframework.context.annotation.Scope("prototype")
class AddTA(
    private val courseService: CourseService
) : BaseCommand(), Callable<Int> {

    @Option(names = ["--course-code"], description = ["Course code, e.g. CS30-F26-S1"], required = true)
    var code: String = ""

    @Option(names = ["--email"], description = ["TA email"], required = true)
    var email: String = ""

    override fun call(): Int {
        val result = courseService.addTA(code, email)
        if (result.startsWith("Added")) cli.out(result) else cli.err(result)
        return if (result.startsWith("Added")) 0 else 1
    }
}

/**
 * Remove one TA from a course section. Which one has to be named: a section may have several.
 */
@Command(name = "removeta", description = ["Remove a TA from a course section"])
@Component
@org.springframework.context.annotation.Scope("prototype")
class RemoveTA(
    private val courseService: CourseService
) : BaseCommand(), Callable<Int> {

    @Option(names = ["--course-code"], description = ["Course code, e.g. CS30-F26-S1"], required = true)
    var code: String = ""

    @Option(names = ["--email"], description = ["TA email to remove"], required = true)
    var email: String = ""

    override fun call(): Int {
        val result = courseService.removeTA(code, email)
        if (result.startsWith("Removed")) cli.out(result) else cli.err(result)
        return if (result.startsWith("Removed")) 0 else 1
    }
}

/**
 * Export the current state of a course as a course.yml file, as the server's course.yml sync writes
 * it: every course stored in the same student repo. Accessible to both admin and TA tokens (read-only).
 */
@Command(name = ExportCourse.NAME, description = ["Export current DB state of a course as course.yml"])
class ExportCourse() : BaseCommand(), Callable<Int> {

    lateinit var cs30: Cs30ApiClient

    constructor(cs30: Cs30ApiClient) : this() {
        this.cs30 = cs30
    }

    @Option(names = ["--course-code"], description = ["Course code, e.g. CS30-F26-S1"], required = true)
    var code: String = ""

    @Option(names = ["--output"], description = ["Output file path (default: print to stdout)"], required = false)
    var outputFile: String = ""

    override fun call(): Int = callServer {
        val yaml = cs30.exportCourse(code)
        if (outputFile.isBlank()) {
            cli.out(yaml)
            return@callServer 0
        }
        val target = expandHome(outputFile)
        try {
            target.writeText(yaml)
        } catch (e: IOException) {
            cli.err("ERROR: Cannot write $outputFile: ${e.message}")
            return@callServer 1
        }
        cli.out("Exported to ${target.path}")
        0
    }

    internal companion object {
        const val NAME = "exportcourse"
    }

    /**
     * Expands a leading `~` the way a shell would. Needed because the shell leaves it alone in
     * `--output=~/file.yml` (only a `~` starting a word is expanded), so the CLI gets it literally.
     */
    private fun expandHome(path: String): File {
        val home = System.getProperty("user.home")
        return when {
            path == "~" -> File(home)
            path.startsWith("~/") -> File(home, path.removePrefix("~/"))
            else -> File(path)
        }
    }
}
