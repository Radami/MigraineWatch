package com.radami.migrainewatch.data.local

import com.radami.migrainewatch.domain.Severity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Logged entries outlive app versions, so what is written for a severity is pinned here,
 * independent of the enum's constant names.
 */
class SeverityConverterTest {

    private val converters = Converters()

    /** The spellings the database already holds; changing one would orphan existing entries. */
    @Test
    fun `each severity is stored under its pinned spelling`() {
        val stored = Severity.entries.associateWith { converters.severityToString(it) }

        assertEquals(
            mapOf(
                Severity.CLEAR to "CLEAR",
                Severity.MILD to "MILD",
                Severity.AURA to "AURA",
                Severity.MIGRAINE to "MIGRAINE"
            ),
            stored
        )
    }

    @Test
    fun `every severity reads back as itself`() {
        Severity.entries.forEach { severity ->
            assertEquals(severity, converters.stringToSeverity(converters.severityToString(severity)))
        }
    }

    /** A value only a newer build could have written fails with the value named, not silently. */
    @Test
    fun `an unknown stored severity fails loudly`() {
        val failure = assertFailsWith<IllegalStateException> { converters.stringToSeverity("SEVERE") }

        assertEquals("Unknown stored severity: \"SEVERE\"", failure.message)
    }
}
