package com.infdesk.hanziwriting.ui

/** SharedPreferences keys used by SettingsScreen and the practice experience. */
object PracticePreferences {
    const val PREFS_NAME = "hanzi_practice_preferences"
    const val PRACTICE_CHARACTERS_INDIVIDUALLY = "practice_characters_individually"
    const val USE_ORIGINAL_STROKES = "use_original_strokes"

    // Defaults when the user has never changed the setting.
    const val PRACTICE_CHARACTERS_INDIVIDUALLY_DEFAULT = true
    const val USE_ORIGINAL_STROKES_DEFAULT = true
}
