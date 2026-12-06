package com.radami.migrainewatch.domain

/**
 * Declaration order runs clear to worst; screens that list severities (calendar legend,
 * log entry picker) rely on it. Keep the progression if a new one is added.
 *
 * [wireName] is the persisted spelling, deliberately not [name], so renaming a constant can't
 * orphan the entries already logged with it. The spellings match the enum names the database
 * held before wire names existed, so stored rows read back unchanged.
 */
enum class Severity(val wireName: String) {
    CLEAR("CLEAR"),
    MILD("MILD"),
    AURA("AURA"),
    MIGRAINE("MIGRAINE");

    /** Whether the day counts as a symptom event; CLEAR does not, same as never logged. */
    val isSymptomEvent: Boolean get() = this != CLEAR

    companion object {
        /**
         * The severity [wireName] names, or null if it names none. Stored data can outlive the
         * code that wrote it, so callers must handle an unreadable value themselves.
         */
        fun ofWireName(wireName: String): Severity? =
            entries.firstOrNull { it.wireName == wireName }
    }
}
