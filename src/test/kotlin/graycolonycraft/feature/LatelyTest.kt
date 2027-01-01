package graycolonycraft.feature

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class LatelyTest {
    @Test
    fun `the same thing is new again after its time or when it is forgotten`() {
        val lately = Lately<String>(100)
        assertTrue(lately.isNew("a", 0))
        assertFalse(lately.isNew("a", 99))
        assertTrue(lately.isNew("b", 99))
        // Asking has not made it longer.
        assertTrue(lately.isNew("a", 100))
        lately.forget("a")
        assertTrue(lately.isNew("a", 101))
        assertFalse(lately.isNew("b", 101))
    }
}
