import com.cs30.server.service.SupportedLanguages
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The languages a course may use, and what the judge and the student repo get for each. */
class SupportedLanguagesTest {

    @Test
    fun `every spelling a course file uses is supported, in any case`() {
        listOf("Java", "python", "C", "C++", "cpp", "JavaScript", "js").forEach {
            assertTrue(SupportedLanguages.isSupported(it), it)
        }
        listOf("", "xxx", "Rust", "py").forEach { assertFalse(SupportedLanguages.isSupported(it), it) }
    }

    @Test
    fun `each language maps to the judge's name and a file extension, as before`() {
        assertEquals("cpp" to "cpp", SupportedLanguages.judgeName("C++") to SupportedLanguages.extension("C++"))
        assertEquals("python" to "py", SupportedLanguages.judgeName("Python") to SupportedLanguages.extension("Python"))
        assertEquals("javascript" to "js", SupportedLanguages.judgeName("js") to SupportedLanguages.extension("js"))
        assertEquals("xxx" to "txt", SupportedLanguages.judgeName("XXX") to SupportedLanguages.extension("XXX"))
    }
}
