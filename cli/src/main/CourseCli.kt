package com.cs30.cli

import picocli.CommandLine.Command
import picocli.CommandLine.Option
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.concurrent.Callable

/**
 * Add or update courses from a course.yml: every section in it, matched by code. The file is sent
 * to the server as it is, which parses it, creates the git repos if needed, and applies it.
 */
@Command(name = AddCourse.NAME, description = ["Add a new course from YAML file"])
class AddCourse() : BaseCommand(), Callable<Int> {

    /** See Course2Canvas: set by main() or by tests, absent only in the help listing. */
    lateinit var cs30: Cs30ApiClient

    constructor(cs30: Cs30ApiClient) : this() {
        this.cs30 = cs30
    }

    @Option(names = ["--course-file"], description = ["Path to YAML course file"], required = true)
    var filePath: String = ""

    override fun call(): Int {
        val file = File(filePath)
        if (!file.isFile) {
            cli.err("ERROR: File not found: $filePath")
            return 1
        }
        val yaml = try {
            file.readText()
        } catch (e: IOException) {
            cli.err("ERROR: Cannot read $filePath: ${e.message}")
            return 1
        }
        return report { cs30.applyCourseFile(yaml) }
    }

    internal companion object {
        const val NAME = "addcourse"
    }
}

/** Add a student to a course. Already enrolled is not an error: the student is in the course, as asked. */
@Command(name = AddStudent.NAME, description = ["Add a student email to a course"])
class AddStudent() : BaseCommand(), Callable<Int> {

    lateinit var cs30: Cs30ApiClient

    constructor(cs30: Cs30ApiClient) : this() {
        this.cs30 = cs30
    }

    @Option(names = ["--course-code"], description = ["Course code, e.g. CS30-F26-S1"], required = true)
    var code: String = ""

    @Option(names = ["--email"], description = ["Student email"], required = true)
    var email: String = ""

    override fun call(): Int = report { cs30.addStudent(code, email) }

    internal companion object {
        const val NAME = "addstudent"
    }
}

/** Changes the end date of a course. */
@Command(name = ChangeEndDate.NAME, description = ["Changes end date of a course"])
class ChangeEndDate() : BaseCommand(), Callable<Int> {

    lateinit var cs30: Cs30ApiClient

    constructor(cs30: Cs30ApiClient) : this() {
        this.cs30 = cs30
    }

    @Option(names = ["--course-code"], description = ["Course code, e.g. CS30-F26-S1"], required = true)
    var code: String = ""

    @Option(names = ["--end-date"], description = ["New end date (yyyy-MM-dd)"], required = true)
    var endDate: String = ""

    override fun call(): Int {
        // Checked here too, so a typo is caught before anything is sent.
        val date = try {
            LocalDate.parse(endDate)
        } catch (e: DateTimeParseException) {
            cli.err("ERROR: Invalid date format: $endDate (expected yyyy-MM-dd)")
            return 1
        }
        return report { cs30.changeEndDate(code, date) }
    }

    internal companion object {
        const val NAME = "changeenddate"
    }
}

/** Removes a course, only once it has ended. */
@Command(name = RemoveCourse.NAME, description = ["Removes a course"])
class RemoveCourse() : BaseCommand(), Callable<Int> {

    lateinit var cs30: Cs30ApiClient

    constructor(cs30: Cs30ApiClient) : this() {
        this.cs30 = cs30
    }

    @Option(names = ["--course-code"], description = ["Course code, e.g. CS30-F26-S1"], required = true)
    var code: String = ""

    override fun call(): Int = report { cs30.removeCourse(code) }

    internal companion object {
        const val NAME = "removecourse"
    }
}

/** Remove a student from a course. Not enrolled is not an error: the student is out of the course, as asked. */
@Command(name = RemoveStudent.NAME, description = ["Remove a student from a course"])
class RemoveStudent() : BaseCommand(), Callable<Int> {

    lateinit var cs30: Cs30ApiClient

    constructor(cs30: Cs30ApiClient) : this() {
        this.cs30 = cs30
    }

    @Option(names = ["--course-code"], description = ["Course code, e.g. CS30-F26-S1"], required = true)
    var code: String = ""

    @Option(names = ["--email"], description = ["Student email"], required = true)
    var email: String = ""

    override fun call(): Int = report { cs30.removeStudent(code, email) }

    internal companion object {
        const val NAME = "removestudent"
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
 * Add a TA to a course. A course may have several; this adds one and leaves the rest.
 * "setta" is kept as an alias for the command's earlier name, when a section had a single TA.
 */
@Command(
    name = AddTA.NAME,
    aliases = [AddTA.OLD_NAME],
    description = ["Add a TA to a course section"],
)
class AddTA() : BaseCommand(), Callable<Int> {

    lateinit var cs30: Cs30ApiClient

    constructor(cs30: Cs30ApiClient) : this() {
        this.cs30 = cs30
    }

    @Option(names = ["--course-code"], description = ["Course code, e.g. CS30-F26-S1"], required = true)
    var code: String = ""

    @Option(names = ["--email"], description = ["TA email"], required = true)
    var email: String = ""

    override fun call(): Int = report { cs30.addTa(code, email) }

    internal companion object {
        const val NAME = "addta"
        const val OLD_NAME = "setta"
    }
}

/** Remove one TA from a course. Which one has to be named: a course may have several. */
@Command(name = RemoveTA.NAME, description = ["Remove a TA from a course section"])
class RemoveTA() : BaseCommand(), Callable<Int> {

    lateinit var cs30: Cs30ApiClient

    constructor(cs30: Cs30ApiClient) : this() {
        this.cs30 = cs30
    }

    @Option(names = ["--course-code"], description = ["Course code, e.g. CS30-F26-S1"], required = true)
    var code: String = ""

    @Option(names = ["--email"], description = ["TA email to remove"], required = true)
    var email: String = ""

    override fun call(): Int = report { cs30.removeTa(code, email) }

    internal companion object {
        const val NAME = "removeta"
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
