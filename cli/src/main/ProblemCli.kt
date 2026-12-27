package com.cs30.cli

import picocli.CommandLine.Command
import picocli.CommandLine.Option
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.Callable
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Add one problem to the course's problem pool by uploading it. The server renders its statement
 * and commits it, all or nothing.
 */
@Command(name = AddProblem.NAME, description = ["Add a single problem to the problem pool"])
class AddProblem() : BaseCommand(), Callable<Int> {

    /** See Course2Canvas: set by main() or by tests, absent only in the help listing. */
    lateinit var cs30: Cs30ApiClient

    constructor(cs30: Cs30ApiClient) : this() {
        this.cs30 = cs30
    }

    @Option(names = ["--problem-zip"], description = ["Path to the problem ZIP file"], required = true)
    var problemZip: String = ""

    @Option(names = ["--course-code"], description = ["Course code, e.g. CS30-F26-S1"], required = true)
    var courseCode: String = ""

    override fun call(): Int {
        val zipFile = File(problemZip)
        if (!zipFile.isFile) {
            cli.err("ERROR: ZIP file not found: $problemZip")
            return 1
        }
        val zip = try {
            zipFile.readBytes()
        } catch (e: IOException) {
            cli.err("ERROR: Cannot read $problemZip: ${e.message}")
            return 1
        }
        cli.out("Uploading '${zipFile.name}' to $courseCode...")
        return callServer {
            val name = cs30.uploadProblem(courseCode, zip, zipFile.name)
            cli.out("Problem '$name' uploaded successfully!")
            0
        }
    }

    internal companion object {
        const val NAME = "addproblem"
    }
}

/**
 * Add every problem folder in a directory to the course's problem pool: zipped and uploaded as one,
 * and added as one commit or not at all.
 */
@Command(name = AddProblems.NAME, description = ["Add all problems from a directory to the global problem repository"])
class AddProblems() : BaseCommand(), Callable<Int> {

    lateinit var cs30: Cs30ApiClient

    constructor(cs30: Cs30ApiClient) : this() {
        this.cs30 = cs30
    }

    @Option(names = ["--problems-dir"], description = ["Path to directory containing problem folders"], required = true)
    var problemsDir: String = ""

    @Option(names = ["--course-code"], description = ["Course code, e.g. CS30-F26-S1"], required = true)
    var courseCode: String = ""

    override fun call(): Int {
        val dir = File(problemsDir)
        if (!dir.isDirectory) {
            cli.err("ERROR: Problems directory not found or is not a directory: $problemsDir")
            return 1
        }
        val zip = try {
            zipProblemFolders(dir)
        } catch (e: IOException) {
            cli.err("ERROR: Cannot read $problemsDir: ${e.message}")
            return 1
        }
        cli.out("Uploading problems from '$problemsDir' to $courseCode...")
        return callServer {
            val names = cs30.uploadProblems(courseCode, zip)
            cli.out("${names.size} problem(s) added successfully!")
            0
        }
    }

    internal companion object {
        const val NAME = "addproblems"
    }
}

/** The folders directly in [dir], each with everything under it, as one ZIP. Loose files are left out. */
internal fun zipProblemFolders(dir: File): ByteArray {
    val bytes = ByteArrayOutputStream()
    ZipOutputStream(bytes).use { zip ->
        dir.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.forEach { addToZip(zip, it, it.name) }
    }
    return bytes.toByteArray()
}

private fun addToZip(zip: ZipOutputStream, file: File, entryPath: String) {
    if (file.isDirectory) {
        zip.putNextEntry(ZipEntry("$entryPath/"))
        zip.closeEntry()
        file.listFiles()?.sortedBy { it.name }?.forEach { addToZip(zip, it, "$entryPath/${it.name}") }
    } else {
        zip.putNextEntry(ZipEntry(entryPath))
        file.inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
    }
}

/**
 * Remove one problem from the problem pool the course uses. Which pool is the server's to know:
 * this used to take the pool's path on the server (--git-repo), and now takes the course.
 */
@Command(name = RemoveProblem.NAME, description = ["Remove a single problem from the global problem repository"])
class RemoveProblem() : BaseCommand(), Callable<Int> {

    lateinit var cs30: Cs30ApiClient

    constructor(cs30: Cs30ApiClient) : this() {
        this.cs30 = cs30
    }

    @Option(names = ["--course-code"], description = ["Course code, e.g. CS30-F26-S1; its problem pool is the one changed"], required = true)
    var courseCode: String = ""

    @Option(names = ["--problem-name"], description = ["Name of the problem to remove"], required = true)
    var problemName: String = ""

    override fun call(): Int {
        // A problem is one folder in the pool; the server refuses anything else too.
        if (problemName.isBlank() || problemName.contains('/') || problemName.contains('\\')) {
            cli.err("ERROR: Not a problem name: $problemName")
            return 1
        }
        return report { cs30.removeProblem(courseCode, problemName) }
    }

    internal companion object {
        const val NAME = "removeproblem"
    }
}

/**
 * Validate that all problems in a course exist in the git repo.
 * Outputs the problems that are missing from the git repo.
 */
@Command(name = ValidateCourse.NAME, description = ["Validate that all course problems exist in the git repo"])
class ValidateCourse() : BaseCommand(), Callable<Int> {

    lateinit var cs30: Cs30ApiClient

    constructor(cs30: Cs30ApiClient) : this() {
        this.cs30 = cs30
    }

    @Option(names = ["--course-code"], description = ["Course code, e.g. CS30-F26-S1"], required = true)
    var courseCode: String = ""

    override fun call(): Int = report { cs30.validateCourse(courseCode) }

    internal companion object {
        const val NAME = "validatecourse"
    }
}
