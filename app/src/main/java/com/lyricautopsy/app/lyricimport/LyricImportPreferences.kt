package com.lyricautopsy.app.lyricimport

import android.content.Context
import android.content.SharedPreferences
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Singleton

/**
 * Last successfully saved file-wide lyric split rule and its literal separator.
 *
 * The separator is present only for CUSTOM and keeps intentional whitespace
 * verbatim. The default is 不拆分 with no separator.
 */
data class LyricImportPreferences(
    val splitRule: String = LyricSplitRules.normalizeRule(null),
    val separator: String? = null,
) {
    companion object {
        fun sanitized(splitRule: String?, separator: String?): LyricImportPreferences {
            val rule = LyricSplitRules.normalizeRule(splitRule)
            val storedSeparator = if (rule == LyricSplitRule.CUSTOM.storageKey) {
                separator?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
            return LyricImportPreferences(
                splitRule = if (rule == LyricSplitRule.CUSTOM.storageKey && storedSeparator == null) {
                    LyricSplitRule.NONE.storageKey
                } else {
                    rule
                },
                separator = storedSeparator,
            )
        }
    }
}

/** Observable seam; tests replace the store without touching disk. */
interface LyricImportPreferencesStore {
    val preferences: StateFlow<LyricImportPreferences>

    /** Writes rule and separator together after a lyric save commits. */
    fun setRule(splitRule: String, separator: String?)
}

class InMemoryLyricImportPreferencesStore(
    initial: LyricImportPreferences = LyricImportPreferences(),
) : LyricImportPreferencesStore {
    private val _preferences = MutableStateFlow(
        LyricImportPreferences.sanitized(initial.splitRule, initial.separator),
    )
    override val preferences: StateFlow<LyricImportPreferences> = _preferences.asStateFlow()

    override fun setRule(splitRule: String, separator: String?) {
        _preferences.value = LyricImportPreferences.sanitized(splitRule, separator)
    }
}

internal const val LYRIC_IMPORT_PREFS_NAME = "lyric_import_preferences"
internal const val KEY_LYRIC_SPLIT_RULE = "split_rule"
internal const val KEY_LYRIC_SEPARATOR = "separator"

/** App-private preference storage; no lyric source, line or grant lives here. */
class SharedPreferencesLyricImportPreferencesStore(
    private val prefs: SharedPreferences,
) : LyricImportPreferencesStore {
    private val _preferences = MutableStateFlow(
        LyricImportPreferences.sanitized(
            splitRule = prefs.getString(KEY_LYRIC_SPLIT_RULE, null),
            separator = prefs.getString(KEY_LYRIC_SEPARATOR, null),
        ),
    )
    override val preferences: StateFlow<LyricImportPreferences> = _preferences.asStateFlow()

    override fun setRule(splitRule: String, separator: String?) {
        val sanitized = LyricImportPreferences.sanitized(splitRule, separator)
        val editor = prefs.edit().putString(KEY_LYRIC_SPLIT_RULE, sanitized.splitRule)
        val storedSeparator = sanitized.separator
        if (storedSeparator != null) {
            editor.putString(KEY_LYRIC_SEPARATOR, storedSeparator)
        } else {
            editor.remove(KEY_LYRIC_SEPARATOR)
        }
        editor.commit()
        _preferences.value = sanitized
    }
}

@Module
@InstallIn(SingletonComponent::class)
object LyricImportPreferencesModule {
    @Provides
    @Singleton
    fun provideLyricImportPreferencesStore(
        @ApplicationContext context: Context,
    ): LyricImportPreferencesStore = SharedPreferencesLyricImportPreferencesStore(
        context.getSharedPreferences(LYRIC_IMPORT_PREFS_NAME, Context.MODE_PRIVATE),
    )
}
