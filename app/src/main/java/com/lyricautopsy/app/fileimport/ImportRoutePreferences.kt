package com.lyricautopsy.app.fileimport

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

/** The file kinds an import can choose. */
enum class ImportFileKind {
    AUDIO,
    LYRICS,
    /** Ticket 05: local CSV/TSV vocabulary preview; remembered separately. */
    VOCABULARY,
}

/**
 * The picker route offered for a file kind. SYSTEM is the platform
 * Open Document picker; OTHER_APP is an openable Get Content chooser backed by
 * an installed compatible file manager. Default is always SYSTEM.
 */
enum class PickerRoute {
    SYSTEM,
    OTHER_APP,
}

val PickerRoute.displayLabel: String
    get() = when (this) {
        PickerRoute.SYSTEM -> "系统选择器"
        PickerRoute.OTHER_APP -> "其他应用"
    }

/** Storyboard S1.06 explanation used when a remembered other-app has no handler. */
const val NO_OTHER_APP_HANDLER_MESSAGE: String = "没有可用的其他应用，请使用系统选择器。"

/** Last successful route per file kind. Never stored in Room. */
data class ImportRoutePreferences(
    val audio: PickerRoute = PickerRoute.SYSTEM,
    val lyrics: PickerRoute = PickerRoute.SYSTEM,
    val vocabulary: PickerRoute = PickerRoute.SYSTEM,
) {
    fun routeFor(kind: ImportFileKind): PickerRoute = when (kind) {
        ImportFileKind.AUDIO -> audio
        ImportFileKind.LYRICS -> lyrics
        ImportFileKind.VOCABULARY -> vocabulary
    }

    fun withRoute(kind: ImportFileKind, route: PickerRoute): ImportRoutePreferences = when (kind) {
        ImportFileKind.AUDIO -> copy(audio = route)
        ImportFileKind.LYRICS -> copy(lyrics = route)
        ImportFileKind.VOCABULARY -> copy(vocabulary = route)
    }
}

/** Observable seam; tests replace the store to isolate route memory. */
interface ImportRoutePreferencesStore {
    val preferences: StateFlow<ImportRoutePreferences>
    fun setRoute(kind: ImportFileKind, route: PickerRoute)
}

/** In-memory replacement used by UI tests and previews. */
class InMemoryImportRoutePreferencesStore(
    initial: ImportRoutePreferences = ImportRoutePreferences(),
) : ImportRoutePreferencesStore {
    private val _preferences = MutableStateFlow(initial)
    override val preferences: StateFlow<ImportRoutePreferences> = _preferences.asStateFlow()

    override fun setRoute(kind: ImportFileKind, route: PickerRoute) {
        _preferences.value = _preferences.value.withRoute(kind, route)
    }
}

internal const val IMPORT_ROUTE_PREFS_NAME = "import_route_preferences"
internal const val KEY_AUDIO_ROUTE = "audio_route"
internal const val KEY_LYRICS_ROUTE = "lyrics_route"
internal const val KEY_VOCABULARY_ROUTE = "vocabulary_route"
internal const val ROUTE_VALUE_SYSTEM = "system"
internal const val ROUTE_VALUE_OTHER_APP = "other_app"

internal fun routeStorageKey(kind: ImportFileKind): String = when (kind) {
    ImportFileKind.AUDIO -> KEY_AUDIO_ROUTE
    ImportFileKind.LYRICS -> KEY_LYRICS_ROUTE
    ImportFileKind.VOCABULARY -> KEY_VOCABULARY_ROUTE
}

internal fun encodeImportRoute(route: PickerRoute): String = when (route) {
    PickerRoute.SYSTEM -> ROUTE_VALUE_SYSTEM
    PickerRoute.OTHER_APP -> ROUTE_VALUE_OTHER_APP
}

/** Missing or unknown stored values always start on the system picker. */
internal fun decodeImportRoute(raw: String?): PickerRoute = when (raw) {
    ROUTE_VALUE_OTHER_APP -> PickerRoute.OTHER_APP
    else -> PickerRoute.SYSTEM
}

/**
 * App-private preference storage for the last successful route per file kind.
 * Keys are separate for audio and lyrics; provider grants and lyric content
 * never live here (or in Room).
 */
class SharedPreferencesImportRoutePreferencesStore(
    private val prefs: SharedPreferences,
) : ImportRoutePreferencesStore {
    private val _preferences = MutableStateFlow(
        ImportRoutePreferences(
            audio = decodeImportRoute(prefs.getString(KEY_AUDIO_ROUTE, null)),
            lyrics = decodeImportRoute(prefs.getString(KEY_LYRICS_ROUTE, null)),
            vocabulary = decodeImportRoute(prefs.getString(KEY_VOCABULARY_ROUTE, null)),
        ),
    )
    override val preferences: StateFlow<ImportRoutePreferences> = _preferences.asStateFlow()

    override fun setRoute(kind: ImportFileKind, route: PickerRoute) {
        prefs.edit()
            .putString(routeStorageKey(kind), encodeImportRoute(route))
            .commit()
        _preferences.value = _preferences.value.withRoute(kind, route)
    }
}

@Module
@InstallIn(SingletonComponent::class)
object ImportRouteModule {
    @Provides
    @Singleton
    fun provideImportRoutePreferencesStore(
        @ApplicationContext context: Context,
    ): ImportRoutePreferencesStore = SharedPreferencesImportRoutePreferencesStore(
        context.getSharedPreferences(IMPORT_ROUTE_PREFS_NAME, Context.MODE_PRIVATE),
    )
}
