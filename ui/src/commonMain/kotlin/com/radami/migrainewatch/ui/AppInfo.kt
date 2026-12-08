package com.radami.migrainewatch.ui

/** Which kind of build is running. Debug builds show tools a release never does. */
enum class BuildType { DEBUG, RELEASE }

/** The app's own version and build, as each platform's build reports them. */
data class AppInfo(
    val version: String,
    val buildType: BuildType
)
