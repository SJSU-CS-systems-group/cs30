package com.cs30.cli

import picocli.CommandLine.Command
import picocli.CommandLine.Option
import java.io.File
import java.io.IOException
import java.util.concurrent.Callable

/**
 * Add a lab to a course from a lab file, or update the lab with that number. The file names the
 * course; it is sent to the server as it is, which reads it and applies it.
 */
@Command(name = AddLab.NAME, description = ["Add or update a lab to an existing course from YAML file"])
class AddLab() : BaseCommand(), Callable<Int> {

    /** See Course2Canvas: set by main() or by tests, absent only in the help listing. */
    lateinit var cs30: Cs30ApiClient

    constructor(cs30: Cs30ApiClient) : this() {
        this.cs30 = cs30
    }

    @Option(names = ["--lab-file"], description = ["Path to YAML lab file"], required = true)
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
        return report { cs30.addLab(yaml) }
    }

    internal companion object {
        const val NAME = "addlab"
    }
}

/** Cancel a lab: remove it and its problems from the course. The problem pool is not touched. */
@Command(name = CancelLab.NAME, description = ["Cancel a lab and delete its problems from the database"])
class CancelLab() : BaseCommand(), Callable<Int> {

    lateinit var cs30: Cs30ApiClient

    constructor(cs30: Cs30ApiClient) : this() {
        this.cs30 = cs30
    }

    @Option(names = ["--course-code"], description = ["Course code, e.g. CS30-F26-S1"], required = true)
    var courseCode: String = ""

    @Option(names = ["--lab"], description = ["Lab number to cancel"], required = true)
    var labNumber: Int = 0

    override fun call(): Int = report { cs30.cancelLab(courseCode, labNumber) }

    internal companion object {
        const val NAME = "cancellab"
    }
}

/** Change the language one problem is graded in, in one lab. */
@Command(name = UpdateProblemLanguage.NAME, description = ["Update a problem's language in the database"])
class UpdateProblemLanguage() : BaseCommand(), Callable<Int> {

    lateinit var cs30: Cs30ApiClient

    constructor(cs30: Cs30ApiClient) : this() {
        this.cs30 = cs30
    }

    @Option(names = ["--course-code"], description = ["Course code, e.g. CS30-F26-S1"], required = true)
    var courseCode: String = ""

    @Option(names = ["--lab"], description = ["Lab number"], required = true)
    var labNumber: Int = 0

    @Option(names = ["--problem-name"], description = ["Name of the problem to update"], required = true)
    var problemName: String = ""

    @Option(names = ["--language"], description = ["New programming language (e.g., python, java, cpp)"], required = true)
    var language: String = ""

    override fun call(): Int = report { cs30.updateProblemLanguage(courseCode, labNumber, problemName, language) }

    internal companion object {
        const val NAME = "updateproblemlanguage"
    }
}
