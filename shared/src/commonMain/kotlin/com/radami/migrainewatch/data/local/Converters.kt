package com.radami.migrainewatch.data.local

import androidx.room.TypeConverter
import com.radami.migrainewatch.domain.Severity
import kotlinx.datetime.LocalDate
import kotlin.time.Instant

class Converters {
    @TypeConverter fun instantToLong(v: Instant): Long = v.toEpochMilliseconds()
    @TypeConverter fun longToInstant(v: Long): Instant = Instant.fromEpochMilliseconds(v)

    @TypeConverter fun localDateToString(v: LocalDate): String = v.toString()
    @TypeConverter fun stringToLocalDate(v: String): LocalDate = LocalDate.parse(v)

    @TypeConverter fun listToString(v: List<String>): String = v.joinToString(",")
    @TypeConverter fun stringToList(v: String): List<String> =
        if (v.isEmpty()) emptyList() else v.split(",")

    // By wire name, never the enum's name, so renaming a constant can't orphan logged entries.
    @TypeConverter fun severityToString(v: Severity): String = v.wireName

    // Unreadable only if a newer build wrote a severity this one doesn't know. There is no
    // honest stand-in for a user's own log entry, so it fails loudly, naming the value.
    @TypeConverter fun stringToSeverity(v: String): Severity =
        Severity.ofWireName(v) ?: error("Unknown stored severity: \"$v\"")
}
