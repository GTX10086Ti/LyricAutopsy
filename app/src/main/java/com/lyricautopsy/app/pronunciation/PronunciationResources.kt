package com.lyricautopsy.app.pronunciation

import com.lyricautopsy.app.model.SupportedLanguage

/** Ticket 11: languages that can be chosen independently for optional resources. */
enum class PronunciationLanguage(
    val language: SupportedLanguage,
    val targetHeadwords: Int,
) {
    JAPANESE(SupportedLanguage.JAPANESE, 8_000),
    ENGLISH(SupportedLanguage.ENGLISH, 5_000),
    ;

    val tag: String get() = language.tag
    val displayName: String get() = language.displayName
    val targetLabel: String get() = "$displayName · ${formatTargetHeadwords(targetHeadwords)} 词"
}

private fun formatTargetHeadwords(value: Int): String =
    value.toString().reversed().chunked(3).joinToString(",").reversed()

/** Ticket 11: the three separately released editions of one language. */
enum class ResourceKind(val label: String) {
    DICTIONARY("词典"),
    AUDIO("发音"),
    COMBINED("合并包"),
}

/**
 * Ticket 11: a destination is either not published yet or a verified https
 * download. Unreleased entries are never turned into a placeholder link.
 */
sealed interface ResourceDestination {
    data object Unreleased : ResourceDestination

    data class Verified(val url: String) : ResourceDestination {
        init {
            require(url.startsWith("https://") && url.length > "https://".length) {
                "Verified resource destinations must be https URLs"
            }
        }
    }
}

data class OptionalResource(
    val language: PronunciationLanguage,
    val kind: ResourceKind,
    val destination: ResourceDestination,
) {
    val isVerified: Boolean get() = destination is ResourceDestination.Verified
    val statusLabel: String get() = if (isVerified) "已验证 · 外部浏览器" else "未发布"
}

/**
 * Injectable catalog seam. The shipped default has no published URLs, so every
 * resource is explicitly unreleased; tests can supply a verified destination.
 */
class PronunciationResourceCatalog(
    entries: List<OptionalResource> = emptyList(),
) {
    private val byKey: Map<Pair<PronunciationLanguage, ResourceKind>, OptionalResource> =
        PronunciationLanguage.entries.flatMap { language ->
            ResourceKind.entries.map { kind ->
                language to kind
            }
        }.associateWith { (language, kind) ->
            entries.lastOrNull { it.language == language && it.kind == kind }
                ?: OptionalResource(language, kind, ResourceDestination.Unreleased)
        }

    fun resourcesFor(language: PronunciationLanguage): List<OptionalResource> =
        ResourceKind.entries.map { kind -> resource(language, kind) }

    fun resource(language: PronunciationLanguage, kind: ResourceKind): OptionalResource =
        byKey.getValue(language to kind)

    companion object {
        /** The shipped catalog: both languages, all editions explicitly unreleased. */
        fun default(): PronunciationResourceCatalog = PronunciationResourceCatalog()

        fun withVerified(
            language: PronunciationLanguage,
            kind: ResourceKind,
            url: String,
        ): PronunciationResourceCatalog = PronunciationResourceCatalog(
            listOf(OptionalResource(language, kind, ResourceDestination.Verified(url))),
        )
    }
}

enum class ExternalLinkLaunchResult { OPENED, NO_BROWSER, FAILED }

/** Android supplies the real ACTION_VIEW launcher; tests supply a recording stub. */
fun interface ExternalLinkLauncher {
    fun launch(url: String): ExternalLinkLaunchResult
}

sealed interface ResourceLinkOutcome {
    val resource: OptionalResource

    data class Opened(
        override val resource: OptionalResource,
        val url: String,
    ) : ResourceLinkOutcome

    data class Unreleased(override val resource: OptionalResource) : ResourceLinkOutcome

    data class NoBrowser(
        override val resource: OptionalResource,
        val url: String,
    ) : ResourceLinkOutcome

    data class Failed(
        override val resource: OptionalResource,
        val url: String,
    ) : ResourceLinkOutcome

    val message: String
        get() = when (this) {
            is Opened -> "已在外部浏览器打开${resource.language.displayName}${resource.kind.label}；下载完成后返回此处导入本地文件。"
            is Unreleased -> "${resource.language.displayName}${resource.kind.label}尚未发布，无法打开链接。"
            is NoBrowser -> "未找到可用的浏览器，无法打开链接。"
            is Failed -> "无法打开浏览器，请稍后重试。"
        }
}

/**
 * Only an explicit [open] call can reach [ExternalLinkLauncher], and only a
 * verified destination does. Composition and language selection never open a link.
 */
class PronunciationResourceLinks(
    private val launcher: ExternalLinkLauncher,
) {
    fun open(resource: OptionalResource): ResourceLinkOutcome = when (val destination = resource.destination) {
        ResourceDestination.Unreleased -> ResourceLinkOutcome.Unreleased(resource)
        is ResourceDestination.Verified -> when (launcher.launch(destination.url)) {
            ExternalLinkLaunchResult.OPENED -> ResourceLinkOutcome.Opened(resource, destination.url)
            ExternalLinkLaunchResult.NO_BROWSER -> ResourceLinkOutcome.NoBrowser(resource, destination.url)
            ExternalLinkLaunchResult.FAILED -> ResourceLinkOutcome.Failed(resource, destination.url)
        }
    }
}

data class InstalledResourceSummary(
    val dictionaryEntries: Int = 0,
    val pronunciationPacks: Int = 0,
    val pronunciationRecordings: Int = 0,
) {
    val isEmpty: Boolean
        get() = dictionaryEntries == 0 && pronunciationPacks == 0 && pronunciationRecordings == 0

    val summaryLine: String
        get() = "词典 $dictionaryEntries 词 · 发音包 $pronunciationPacks · 录音 $pronunciationRecordings 条"
}

data class PronunciationLibraryState(
    val selectedLanguage: PronunciationLanguage = PronunciationLanguage.JAPANESE,
    val installedByLanguage: Map<PronunciationLanguage, InstalledResourceSummary> = emptyMap(),
    val notice: String? = null,
) {
    val installed: InstalledResourceSummary
        get() = installedByLanguage[selectedLanguage] ?: InstalledResourceSummary()

    fun selectLanguage(language: PronunciationLanguage): PronunciationLibraryState =
        copy(selectedLanguage = language, notice = null)

    fun withInstalled(
        language: PronunciationLanguage,
        summary: InstalledResourceSummary,
    ): PronunciationLibraryState = copy(installedByLanguage = installedByLanguage + (language to summary))

    fun withLinkOutcome(outcome: ResourceLinkOutcome): PronunciationLibraryState =
        copy(notice = outcome.message)

    /** Returning from the external browser or a picker changes no library state. */
    fun onExternalReturn(): PronunciationLibraryState = this
}
