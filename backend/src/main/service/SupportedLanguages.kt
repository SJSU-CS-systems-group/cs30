package com.cs30.server.service

/**
 * The languages students can write code in: the name the judge runs each under, and the extension
 * a student's code is saved with. A course's or problem's language is one of these names, in any
 * case ("Python", "C++"); anything else would be saved, but no student could run or submit it.
 */
object SupportedLanguages {
    private class Language(val judgeName: String, val extension: String)

    private val JAVA = Language("java", "java")
    private val PYTHON = Language("python", "py")
    private val C = Language("c", "c")
    private val CPP = Language("cpp", "cpp")
    private val JAVASCRIPT = Language("javascript", "js")

    private val BY_NAME = mapOf(
        "java" to JAVA,
        "python" to PYTHON,
        "c" to C,
        "c++" to CPP, "cpp" to CPP,
        "javascript" to JAVASCRIPT, "js" to JAVASCRIPT,
    )

    /** One name per language, to suggest. */
    val NAMES = listOf("java", "python", "c", "cpp", "javascript")

    fun isSupported(name: String): Boolean = name.lowercase() in BY_NAME

    /** The judge's name for [name]; an unsupported name is passed on lowercased, for the judge to refuse. */
    fun judgeName(name: String): String = BY_NAME[name.lowercase()]?.judgeName ?: name.lowercase()

    /** The extension code in [name] is saved with; "txt" for an unsupported name. */
    fun extension(name: String): String = BY_NAME[name.lowercase()]?.extension ?: "txt"

    /** Why [name] is refused, and what to use instead. */
    fun refusal(name: String): String =
        if (name.isBlank()) "No language given (the problem has none and neither does its course); use one of: ${NAMES.joinToString(", ")}"
        else "Unknown language '$name'; use one of: ${NAMES.joinToString(", ")}"
}
