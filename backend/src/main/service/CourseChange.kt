package com.cs30.server.service

/**
 * What a course, roster or lab change did, with the lines to tell the user. Replaces returning a
 * bare message that every caller had to inspect (`startsWith("Added")`) to learn whether it worked.
 *
 * [Unchanged] is a success: the course was already as asked (a student already enrolled, a TA
 * already gone), so repeating a change - such as re-running a command that timed out - is safe.
 */
sealed interface CourseChange {
    val lines: List<String>

    data class Changed(override val lines: List<String>) : CourseChange {
        constructor(line: String) : this(listOf(line))
    }

    data class Unchanged(override val lines: List<String>) : CourseChange {
        constructor(line: String) : this(listOf(line))
    }

    data class NotFound(override val lines: List<String>) : CourseChange {
        constructor(line: String) : this(listOf(line))
    }

    /** Not allowed as asked, such as removing a course that has not ended or a course file that does not check out. */
    data class Refused(override val lines: List<String>) : CourseChange {
        constructor(line: String) : this(listOf(line))
    }
}
