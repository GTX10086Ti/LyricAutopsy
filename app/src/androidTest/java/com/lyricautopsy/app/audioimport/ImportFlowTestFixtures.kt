package com.lyricautopsy.app.audioimport

import android.content.Intent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import com.lyricautopsy.app.PrimaryDestination
import com.lyricautopsy.app.baseline.BaselineContentProvider
import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.audioimport.AudioImportDraftFactory
import com.lyricautopsy.app.audioimport.AudioImportEnvironment
import com.lyricautopsy.app.audioimport.SongLearningScreen
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.library.MediaHealthSnapshot
import com.lyricautopsy.app.library.TrackImportRepository
import com.lyricautopsy.app.library.TrackImportRepositoryImpl
import com.lyricautopsy.app.library.TrackImportResult
import com.lyricautopsy.app.library.ReviewedImportChoice
import com.lyricautopsy.app.library.ReviewedImportCandidate
import com.lyricautopsy.app.library.ReviewedImportOutcome
import com.lyricautopsy.app.library.ReviewedImportRequest
import com.lyricautopsy.app.library.TrackRelinkResult
import com.lyricautopsy.app.lyricimport.GetContentLrcDocument
import com.lyricautopsy.app.lyricimport.LrcImportEnvironment
import com.lyricautopsy.app.lyricimport.LrcImportInteractor
import com.lyricautopsy.app.lyricimport.LrcReadException
import com.lyricautopsy.app.lyricimport.InMemoryLyricImportPreferencesStore
import com.lyricautopsy.app.lyricimport.LrcSelectionResult
import com.lyricautopsy.app.lyricimport.LyricImportPreferencesStore
import com.lyricautopsy.app.lyricimport.OpenLrcDocument
import com.lyricautopsy.app.lyricimport.ReviewedLyrics
import com.lyricautopsy.app.trackbundle.AudioMetadata
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.TrackBundleFingerprint
import com.lyricautopsy.app.trackbundle.TrackImporter
import com.lyricautopsy.app.trackbundle.TrackLyrics
import com.lyricautopsy.app.trackbundle.TrackMediaLocator
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import java.util.concurrent.CountDownLatch

internal const val VALID_LRC = "[00:03.00]Hello\n[00:05.00]World\n"
internal const val ALTERNATE_LRC = "[00:07.00]Goodbye\n"
internal const val MALFORMED_LRC = "[00:xy]Bad bracket\n"
internal const val INCONCLUSIVE_LRC = "[00:01.00]123\n[00:02.00]456\n"
internal const val STRUCTURED_LRC =
    "\uFEFF[ti:夜]\r\n[00:01.00]Hello\r\n[00:04.00][00:05.00]Repeat\r\n"
internal const val BILINGUAL_LRC =
    "[ti:晚风]\n" +
        "[00:06.00]The rain has left the avenue\n" +
        "[00:12.00]Hold me close\t抱紧我\n" +
        "[00:17.00]Let the streetlights lead us home\n" +
        "[00:22.00]I remember every turn | 我记得每个转弯\n" +
        "[00:28.00]We follow the river\n"
internal const val READ_ONLY_GRANT = Intent.FLAG_GRANT_READ_URI_PERMISSION
internal const val FULL_GRANT =
    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION

internal fun audioSelection(
    uri: String = "content://fixture/audio/1",
    flags: Int = FULL_GRANT,
): AudioSelectionResult = AudioSelectionResult(uri, flags)

internal fun lrcSelection(
    uri: String = "content://fixture/lrc/1",
    flags: Int = READ_ONLY_GRANT,
): LrcSelectionResult = LrcSelectionResult(uri, flags)

internal fun longLrc(lineCount: Int = 80): String = buildString {
    repeat(lineCount) { index ->
        val minute = index / 60
        val second = (index + 1) % 60
        append(String.format("[%02d:%02d.00]Line %d original lyric text%n", minute, second, index + 1))
    }
}

/** Registry that queues automatic results and can hold one request for late/cancel delivery. */
internal class ControlledResultRegistry : ActivityResultRegistry() {
    var throwOnLrcLaunch = false
    val audioResults = ArrayDeque<AudioSelectionResult?>()
    val lrcResults = ArrayDeque<LrcSelectionResult?>()

    var audioLaunchCount = 0
        private set
    var lrcLaunchCount = 0
        private set
    var audioSystemLaunchCount = 0
        private set
    var audioOtherLaunchCount = 0
        private set
    var lrcSystemLaunchCount = 0
        private set
    var lrcOtherLaunchCount = 0
        private set
    val audioDeliveries = mutableListOf<(AudioSelectionResult?) -> Unit>()
    val lrcDeliveries = mutableListOf<(LrcSelectionResult?) -> Unit>()
    var pendingAudioDeliver: ((AudioSelectionResult?) -> Unit)? = null
        private set
    var pendingLrcDeliver: ((LrcSelectionResult?) -> Unit)? = null
        private set
    private var lastAudioDeliver: ((AudioSelectionResult?) -> Unit)? = null
    private var lastLrcDeliver: ((LrcSelectionResult?) -> Unit)? = null

    override fun <I, O> onLaunch(
        requestCode: Int,
        contract: ActivityResultContract<I, O>,
        input: I,
        options: ActivityOptionsCompat?,
    ) {
        when (contract) {
            is OpenAudioDocument, is GetContentAudioDocument -> {
                audioLaunchCount += 1
                if (contract is OpenAudioDocument) audioSystemLaunchCount += 1 else audioOtherLaunchCount += 1
                @Suppress("UNCHECKED_CAST")
                val deliver: (AudioSelectionResult?) -> Unit = { value ->
                    dispatchResult(requestCode, value as O)
                }
                lastAudioDeliver = deliver
                audioDeliveries += deliver
                if (audioResults.isNotEmpty()) {
                    deliver(audioResults.removeFirst())
                } else {
                    pendingAudioDeliver = deliver
                }
            }
            is OpenLrcDocument, is GetContentLrcDocument -> {
                if (throwOnLrcLaunch) error("fixture picker launch failure")
                lrcLaunchCount += 1
                if (contract is OpenLrcDocument) lrcSystemLaunchCount += 1 else lrcOtherLaunchCount += 1
                @Suppress("UNCHECKED_CAST")
                val deliver: (LrcSelectionResult?) -> Unit = { value ->
                    dispatchResult(requestCode, value as O)
                }
                lastLrcDeliver = deliver
                lrcDeliveries += deliver
                if (lrcResults.isNotEmpty()) {
                    deliver(lrcResults.removeFirst())
                } else {
                    pendingLrcDeliver = deliver
                }
            }
        }
    }

    fun deliverPendingAudio(result: AudioSelectionResult?) {
        val deliver = pendingAudioDeliver
        pendingAudioDeliver = null
        deliver?.invoke(result)
    }

    fun deliverPendingLrc(result: LrcSelectionResult?) {
        val deliver = pendingLrcDeliver
        pendingLrcDeliver = null
        deliver?.invoke(result)
    }

    /** Invokes an earlier launch's callback, simulating an out-of-order result. */
    fun deliverAudioForLaunch(index: Int, result: AudioSelectionResult?) {
        audioDeliveries.getOrNull(index)?.invoke(result)
    }

    fun deliverLrcForLaunch(index: Int, result: LrcSelectionResult?) {
        lrcDeliveries.getOrNull(index)?.invoke(result)
    }

    fun deliverLateAudio(result: AudioSelectionResult?) {
        lastAudioDeliver?.invoke(result)
    }

    fun deliverLateLrc(result: LrcSelectionResult?) {
        lastLrcDeliver?.invoke(result)
    }
}

internal class FakePickerRouteResolver(
    var audioHandlerLabel: String? = null,
    var lrcHandlerLabel: String? = null,
    var vocabularyHandlerLabel: String? = null,
) : com.lyricautopsy.app.fileimport.PickerRouteResolver {
    override fun otherAppHandler(
        kind: com.lyricautopsy.app.fileimport.ImportFileKind,
    ): com.lyricautopsy.app.fileimport.PickerRouteHandler? {
        val label = when (kind) {
            com.lyricautopsy.app.fileimport.ImportFileKind.AUDIO -> audioHandlerLabel
            com.lyricautopsy.app.fileimport.ImportFileKind.LYRICS -> lrcHandlerLabel
            com.lyricautopsy.app.fileimport.ImportFileKind.VOCABULARY -> vocabularyHandlerLabel
        } ?: return null
        return com.lyricautopsy.app.fileimport.PickerRouteHandler(
            packageName = "com.example.filemanager",
            activityName = "com.example.filemanager.PickActivity",
            label = label,
        )
    }
}

internal class RegistryOwner(
    override val activityResultRegistry: ActivityResultRegistry,
) : ActivityResultRegistryOwner

internal class TemporaryPersistFailureEnvironment : AudioImportEnvironment {
    override fun resolveDisplayName(uriString: String): String = "temporary.flac"
    override fun resolveMimeType(uriString: String): String = "audio/flac"
    override fun resolveDurationMs(uriString: String): Long? = 225_000L
    override fun canRead(uriString: String): Boolean = true
    override fun containsAudioTrack(uriString: String): Boolean = true
    override fun persistReadPermission(uriString: String) { throw SecurityException("fixture grant failed") }
    override fun hasPersistedReadPermission(uriString: String): Boolean = false
}

internal open class FakeAudioEnvironment(
    private val displayNameById: Map<String, String> = mapOf("1" to "fixture.flac", "2" to "new.flac"),
    private val durationById: Map<String, Long?> = mapOf("1" to 225_000L, "2" to 200_000L),
    private val invalidUris: Set<String> = emptySet(),
    private val persistLatch: CountDownLatch? = null,
    private val mimeType: String? = "audio/flac",
) : AudioImportEnvironment {
    @Volatile
    var persistCalls = 0
        private set

    private fun idOf(uriString: String): String = uriString.substringAfterLast('/')

    override fun resolveDisplayName(uriString: String): String =
        displayNameById[idOf(uriString)] ?: "fixture.flac"

    override fun resolveMimeType(uriString: String): String? =
        if (uriString in invalidUris) "text/plain" else mimeType

    override fun resolveDurationMs(uriString: String): Long? = durationById[idOf(uriString)]

    override fun persistReadPermission(uriString: String) {
        persistCalls += 1
        persistLatch?.await()
    }

    override fun hasPersistedReadPermission(uriString: String): Boolean = true
}

internal class NotPersistableEnvironment(
    private val durationMs: Long? = 200_000L,
) : AudioImportEnvironment {
    override fun resolveDisplayName(uriString: String): String = "loose.flac"
    override fun resolveMimeType(uriString: String): String = "audio/flac"
    override fun resolveDurationMs(uriString: String): Long? = durationMs
    override fun persistReadPermission(uriString: String) {
        throw SecurityException("权限不可持久保存")
    }
    override fun hasPersistedReadPermission(uriString: String): Boolean = false
}

internal class RecoverablePermissionEnvironment : AudioImportEnvironment {
    @Volatile
    var persistCalls = 0
        private set

    override fun resolveDisplayName(uriString: String): String = "fixture.flac"
    override fun resolveMimeType(uriString: String): String = "audio/flac"
    override fun resolveDurationMs(uriString: String): Long? = 225_000L
    private var firstRead = true
    override fun canRead(uriString: String): Boolean = if (firstRead) {
        firstRead = false
        false
    } else true
    override fun persistReadPermission(uriString: String) {
        persistCalls += 1
        if (persistCalls == 1) {
            throw SecurityException(
                "No persistable permission grants found for UID 10148 and Uri content://fixture/audio/1",
            )
        }
    }
    override fun hasPersistedReadPermission(uriString: String): Boolean = persistCalls > 1
}

internal class FakeLrcEnvironment(
    private val textByUri: (String) -> String = { uri ->
        when {
            uri.contains("/bad") -> MALFORMED_LRC
            uri.contains("/empty") -> ""
            uri.contains("/wrong") -> "This is a plain note without timestamps\n"
            uri.contains("/digits") -> INCONCLUSIVE_LRC
            uri.contains("/structured") -> STRUCTURED_LRC
            uri.contains("/bilingual") -> BILINGUAL_LRC
            uri.endsWith("/2") -> ALTERNATE_LRC
            uri.contains("/long") -> longLrc()
            else -> VALID_LRC
        }
    },
    private val nameByUri: (String) -> String = { uri ->
        when {
            uri.endsWith("/bad") -> "broken.lrc"
            uri.endsWith("/empty") -> "empty.lrc"
            uri.endsWith("/wrong") -> "notes.txt"
            uri.contains("/digits") -> "numbers.lrc"
            uri.contains("/structured") -> "structured.lrc"
            uri.contains("/bilingual") -> "bilingual.lrc"
            uri.endsWith("/2") -> "alternate.lrc"
            uri.contains("/long") -> "long.lrc"
            else -> "fixture.lrc"
        }
    },
    private val readLatch: CountDownLatch? = null,
) : LrcImportEnvironment {
    @Volatile
    var readCalls = 0
        private set

    override fun resolveDisplayName(uriString: String): String = nameByUri(uriString)

    override fun readText(uriString: String): String {
        readCalls += 1
        readLatch?.await()
        if (uriString.contains("/unreadable")) throw LrcReadException("无法读取该 LRC 文件。")
        return textByUri(uriString)
    }
}

internal class CountingTrackImporter : TrackImporter {
    @Volatile
    var createBundleCalls = 0
        private set

    override fun createBundle(
        audioDraft: AudioImportDraft,
        lrcFileName: String?,
        lrcResult: com.lyricautopsy.app.lyricimport.LrcParseResult,
    ): TrackBundle {
        createBundleCalls += 1
        val rawLines = lrcResult.lines.map { it.rawLine }
        return TrackBundle(
            draftId = "fixture-bundle",
            metadata = AudioMetadata("Fixture Song", "Fixture Artist", 225_000L),
            mediaLocator = TrackMediaLocator.from(audioDraft),
            lyrics = TrackLyrics(lrcFileName, lrcResult, rawLines),
            sourceFingerprint = TrackBundleFingerprint.calculate(audioDraft.uriString, rawLines),
        )
    }
}

internal class FakeImportRepository(
    initialItems: List<LibraryTrack> = emptyList(),
) : TrackImportRepository {
    private val itemsFlow = MutableStateFlow(initialItems)
    override val library: Flow<List<LibraryTrack>> = itemsFlow.asStateFlow()
    val items: List<LibraryTrack> get() = itemsFlow.value

    @Volatile
    var hangNext = false

    @Volatile
    var persistCalls = 0
        private set

    @Volatile
    var persistStarted = 0
        private set

    @Volatile
    var persistCompleted = 0
        private set

    var persistGate: CompletableDeferred<Unit>? = null
    var nextError: RuntimeException? = null
    var duplicateNext = false
    var decisionRequestNext: ReviewedImportRequest? = null
    var lastDecisionChoice: ReviewedImportChoice? = null
    var lastPrimaryLanguage: String? = null
        private set
    var lastIsMixedLanguage: Boolean = false
        private set
    var lastLineLanguages: List<String?>? = null
        private set
    var lastReviewed: ReviewedLyrics? = null
        private set
    val reviewedCalls = mutableListOf<ReviewedLyrics>()
    val reviewedBundles = mutableListOf<TrackBundle>()
    var relinkResult: TrackRelinkResult = TrackRelinkResult.TrackNotFound
    var relinkCalls = 0
        private set

    override fun observeMediaHealth(trackId: Long): Flow<MediaHealthSnapshot?> = flowOf(null)

    override suspend fun refreshMediaHealth(trackId: Long): MediaHealthSnapshot? = null

    override suspend fun refreshLibraryMediaHealth(): List<MediaHealthSnapshot> = emptyList()

    override suspend fun relinkMedia(
        trackId: Long,
        draft: AudioImportDraft,
    ): TrackRelinkResult {
        relinkCalls += 1
        return relinkResult
    }

    override suspend fun persistReviewed(
        bundle: TrackBundle,
        reviewed: ReviewedLyrics,
    ): TrackImportResult {
        lastReviewed = reviewed
        reviewedCalls += reviewed
        reviewedBundles += bundle
        return persist(
            bundle = bundle,
            externalUuid = null,
            primaryLanguage = reviewed.primaryLanguage,
            isMixedLanguage = reviewed.isMixedLanguage,
            lineLanguages = reviewed.lineLanguages,
        )
    }

    override suspend fun decideReviewed(
        bundle: TrackBundle,
        reviewed: ReviewedLyrics,
        request: ReviewedImportRequest?,
        choice: ReviewedImportChoice?,
        targetTrackId: Long?,
    ): ReviewedImportOutcome {
        lastReviewed = reviewed
        lastDecisionChoice = choice
        if (choice == null && decisionRequestNext != null) {
            return ReviewedImportOutcome.NeedsDecision(decisionRequestNext!!)
        }
        return when (choice) {
            ReviewedImportChoice.CANCEL -> ReviewedImportOutcome.Cancelled
            ReviewedImportChoice.OPEN_EXISTING -> {
                val candidate = request?.candidates?.firstOrNull { it.trackId == targetTrackId }
                    ?: return ReviewedImportOutcome.Rejected("no target")
                ReviewedImportOutcome.Opened(candidate.trackId, "existing-${candidate.trackId}")
            }
            ReviewedImportChoice.ADD_VERSION -> ReviewedImportOutcome.Saved(targetTrackId ?: 1L, "existing-${targetTrackId ?: 1L}")
            ReviewedImportChoice.SAVE_INDEPENDENT, null -> when (val result = persistReviewed(bundle, reviewed)) {
                is TrackImportResult.Saved -> ReviewedImportOutcome.Saved(result.trackId, result.externalUuid)
                is TrackImportResult.Duplicate -> ReviewedImportOutcome.Rejected("duplicate")
            }
        }
    }

    override suspend fun persist(
        bundle: TrackBundle,
        externalUuid: String?,
        primaryLanguage: String?,
        isMixedLanguage: Boolean,
        lineLanguages: List<String?>?,
    ): TrackImportResult {
        persistCalls += 1
        persistStarted += 1
        lastPrimaryLanguage = primaryLanguage
        lastIsMixedLanguage = isMixedLanguage
        lastLineLanguages = lineLanguages
        if (hangNext) {
            hangNext = false
            awaitCancellation()
        }
        persistGate?.await()
        nextError?.let { error ->
            nextError = null
            throw error
        }
        if (duplicateNext) {
            duplicateNext = false
            return TrackImportResult.Duplicate(
                trackId = 1L,
                externalUuid = externalUuid ?: "existing-uuid",
                reason = com.lyricautopsy.app.library.DuplicateReason.SOURCE_FINGERPRINT,
            )
        }
        persistCompleted += 1
        val trackId = (itemsFlow.value.maxOfOrNull { it.trackId } ?: 0L) + 1L
        val uuid = externalUuid ?: "fixture-uuid-$trackId"
        itemsFlow.value = itemsFlow.value + LibraryTrack(
            trackId = trackId,
            externalUuid = uuid,
            title = bundle.title,
            artist = bundle.artist,
            durationMs = bundle.durationMs,
            primaryLanguage = primaryLanguage,
            isMixedLanguage = isMixedLanguage,
            sourceFingerprint = bundle.sourceFingerprint,
            mediaHealthState = MediaHealthState.HEALTHY.storageKey,
        )
        return TrackImportResult.Saved(trackId, uuid)
    }
}

internal fun libraryFixture(trackId: Long = 2L): LibraryTrack = LibraryTrack(
    trackId = trackId,
    externalUuid = "existing-$trackId",
    title = "Existing song",
    artist = "Existing artist",
    durationMs = 180_000L,
    primaryLanguage = "en",
    sourceFingerprint = "existing-fingerprint-$trackId",
    mediaHealthState = MediaHealthState.STALE_PERMISSION.storageKey,
)

internal fun setGuidedScreen(
    composeRule: ComposeContentTestRule,
    registry: ControlledResultRegistry,
    audioEnvironment: AudioImportEnvironment = FakeAudioEnvironment(),
    lrcEnvironment: FakeLrcEnvironment = FakeLrcEnvironment(),
    repository: TrackImportRepository = FakeImportRepository(),
    importer: TrackImporter = CountingTrackImporter(),
    onOpenTrack: (LibraryTrack) -> Unit = {},
    onFlowFocus: (Boolean) -> Unit = {},
    restorationTester: androidx.compose.ui.test.junit4.StateRestorationTester? = null,
    routeStore: com.lyricautopsy.app.fileimport.ImportRoutePreferencesStore =
        com.lyricautopsy.app.fileimport.InMemoryImportRoutePreferencesStore(),
    lyricRuleStore: LyricImportPreferencesStore = InMemoryLyricImportPreferencesStore(),
    routeResolver: com.lyricautopsy.app.fileimport.PickerRouteResolver = FakePickerRouteResolver(),
    lrcRegistryProvider: (() -> ActivityResultRegistry?)? = null,
) {
    val content: @androidx.compose.runtime.Composable () -> Unit = {
        CompositionLocalProvider(
            LocalActivityResultRegistryOwner provides RegistryOwner(registry),
        ) {
            LyricAutopsyTheme {
                SongLearningScreen(
                    contentProvider = object : BaselineContentProvider {
                        override fun summary(destination: PrimaryDestination): String = when (destination) {
                            PrimaryDestination.SongLearning ->
                                "学歌：从本地曲库导入歌曲，浏览歌词并学习词条。"
                            PrimaryDestination.GlobalReview ->
                                "背词：在本地复习已收藏的词条，并查看它们在歌曲中的出现位置。"
                        }
                    },
                    audioImportDraftFactory = AudioImportDraftFactory(audioEnvironment),
                    lrcImportInteractor = LrcImportInteractor(lrcEnvironment),
                    trackImporter = importer,
                    trackImportRepository = repository,
                    onOpenTrack = onOpenTrack,
                    onImportFlowFocusChanged = onFlowFocus,
                    importRoutePreferencesStore = routeStore,
                    lyricImportPreferencesStore = lyricRuleStore,
                    pickerRouteResolver = routeResolver,
                    lrcRegistryProvider = lrcRegistryProvider,
                )
            }
        }
    }
    if (restorationTester != null) {
        restorationTester.setContent { content() }
    } else {
        composeRule.setContent { content() }
    }
}

internal fun ComposeContentTestRule.waitForTag(tag: String, timeout: Long = 10_000) {
    waitUntil(timeoutMillis = timeout) {
        onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }
}

internal fun ComposeContentTestRule.waitUntilGone(tag: String, timeout: Long = 10_000) {
    waitUntil(timeoutMillis = timeout) {
        onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
    }
}

internal fun ComposeContentTestRule.openGuidedImport() {
    onNodeWithTag("open_import_song").performScrollTo().assertIsDisplayed().performClick()
    waitForTag("import_toolbar_title")
}

internal fun ComposeContentTestRule.enterReviewFromLibrary(registry: ControlledResultRegistry) {
    registry.audioResults.add(audioSelection())
    registry.lrcResults.add(lrcSelection())
    openGuidedImport()
    onNodeWithTag("select_audio").performClick()
    waitForTag("select_lrc_lyrics")
    onNodeWithTag("select_lrc_lyrics").performClick()
    waitForTag("check_lrc_name")
}

internal fun ComposeContentTestRule.assertMinTouchTarget(tag: String, minDp: Float = 48f) {
    val node = onNodeWithTag(tag).fetchSemanticsNode()
    val density = node.layoutInfo.density.density
    val widthDp = node.boundsInRoot.width / density
    val heightDp = node.boundsInRoot.height / density
    check(widthDp >= minDp - 0.5f && heightDp >= minDp - 0.5f) {
        "Touch target $tag is ${widthDp}dp x ${heightDp}dp, expected at least ${minDp}dp"
    }
}
