package com.lyricautopsy.app.library

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.lyricautopsy.app.NewLexemeDialog
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.pronunciation.PendingPronunciationDraft
import com.lyricautopsy.app.pronunciation.PendingPronunciationRepository
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Ticket 05 seam: the only clipboard writer for selected text, a recognized
 * headword or its reading. Production uses the platform clipboard; tests inject
 * a recorder. It is called only from an explicit copy action — no automatic
 * external transfer, sharing or network path exists anywhere.
 */
fun interface SelectionClipboard {
    fun copy(text: String)
}

internal class AndroidSelectionClipboard(context: Context) : SelectionClipboard {
    private val clipboard = context.applicationContext
        .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    override fun copy(text: String) {
        clipboard.setPrimaryClip(ClipData.newPlainText("LyricAutopsy 选中文字", text))
    }
}

/** Starts the editable 新建词条 form from a selection; null hides the action. */
fun interface SelectionCreateHost {
    fun requestCreate(prefill: NewLexemePrefill)
}

/** One active selection per screen: selecting another surface clears the old one. */
@Stable
class SelectionCoordinator {
    var activeOwner: Any? by mutableStateOf(null)
    /** Single shared 已加入待补充发音 confirmation per screen (never duplicated per text surface). */
    var pendingPronunciationSaved: Boolean by mutableStateOf(false)
}

val LocalSelectionCoordinator = compositionLocalOf<SelectionCoordinator?> { null }
val LocalSelectionCreateHost = compositionLocalOf<SelectionCreateHost?> { null }
val LocalSelectionClipboard = compositionLocalOf<SelectionClipboard?> { null }
val LocalPendingPronunciationRepository = compositionLocalOf<PendingPronunciationRepository?> { null }
val LocalOpenPronunciationTasks = compositionLocalOf<(() -> Unit)?> { null }
val LocalSelectionTrackExternalUuid = compositionLocalOf<String?> { null }

/** Optional source snapshot attached to a pending request from a lyric line. */
data class SelectionSourceSnapshot(
    val trackExternalUuid: String? = null,
    val versionUuid: String? = null,
    val lineKey: String? = null,
    val contextText: String? = null,
)

/**
 * Full-screen Ticket 04 form used when 新建词条 is opened from a selection. The
 * form is an overlay: the reader, practice draft and playback stay composed
 * behind it, and cancelling only clears this request.
 */
@Composable
internal fun SelectionNewLexemeDialog(
    prefill: NewLexemePrefill,
    repository: LexemeLibraryRepository?,
    onCancel: () -> Unit,
    onCreated: (LexemeCreationOutcome.Created) -> Unit,
    resolveUriDisplayName: ((String) -> String)? = null,
    onPersonalAudioAttached: () -> Unit = {},
    pickPersonalAudioResults: (() -> List<com.lyricautopsy.app.audioimport.AudioSelectionResult>)? = null,
    audioPreviewer: com.lyricautopsy.app.pronunciation.PersonalAudioPreviewer? = null,
    playback: com.lyricautopsy.app.playback.PlaybackController? = null,
) {
    NewLexemeDialog(
        initialLanguage = prefill.language,
        prefill = prefill,
        repository = repository,
        onCancel = onCancel,
        onCreated = onCreated,
        resolveUriDisplayName = resolveUriDisplayName,
        onPersonalAudioAttached = onPersonalAudioAttached,
        pickPersonalAudioResults = pickPersonalAudioResults,
        audioPreviewer = audioPreviewer,
        playback = playback,
    )
}

@Stable
private class SurfaceSelectionState {
    var start: Int? by mutableStateOf(null)
    var end: Int? by mutableStateOf(null)
    val active: Boolean get() = start != null && end != null

    fun set(start: Int, end: Int) {
        this.start = start
        this.end = end
    }

    fun clear() {
        start = null
        end = null
    }
}

/**
 * Text with long-press selection handles and an explicit action bar.
 *
 * The selection range is tracked in UTF-16 offsets against the displayed text,
 * so copy actions and the literal draft prefill come from the real selection,
 * including inflected forms such as 残って. Taps are not consumed until a long
 * press wins, which keeps word lookup, line selection and translation toggles
 * working alongside selection. Only the requested value is ever copied.
 */
@Composable
internal fun SelectableSurfaceText(
    text: AnnotatedString,
    languageTag: String?,
    recognized: List<RecognizedSelectionSpan> = emptyList(),
    modifier: Modifier = Modifier,
    textModifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    fontWeight: FontWeight? = null,
    color: Color = Color.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    /** Consumes a simple tap (e.g. translation hide/reveal) so ancestors do not also act. */
    onConsumingTap: (() -> Unit)? = null,
    /** Accessible click target for a consuming tap, with the same tag tests already use. */
    tapTag: String? = null,
    tapLabel: String? = null,
    pendingSource: SelectionSourceSnapshot? = null,
) {
    val plainText = text.text
    val context = LocalContext.current
    val fallbackClipboard = remember(context) { AndroidSelectionClipboard(context) }
    val clipboard = LocalSelectionClipboard.current ?: fallbackClipboard
    val createHost = LocalSelectionCreateHost.current
    val coordinator = LocalSelectionCoordinator.current
    val pendingRepository = LocalPendingPronunciationRepository.current
    val openTasks = LocalOpenPronunciationTasks.current
    val scope = rememberCoroutineScope()
    val owner = remember { Any() }
    val density = LocalDensity.current
    val selectionState = remember(plainText) { SurfaceSelectionState() }
    var layoutResult by remember(plainText) { mutableStateOf<TextLayoutResult?>(null) }
    val currentText by rememberUpdatedState(plainText)
    val currentRecognized by rememberUpdatedState(recognized)

    val snapshot = remember(
        selectionState.start,
        selectionState.end,
        plainText,
        languageTag,
        recognized,
    ) {
        val start = selectionState.start
        val end = selectionState.end
        if (start == null || end == null || end <= start) {
            null
        } else {
            SelectionSnapshot(
                text = plainText,
                languageTag = languageTag,
                start = start,
                end = end,
                recognized = recognized,
            )
        }
    }

    LaunchedEffect(coordinator?.activeOwner) {
        val active = coordinator?.activeOwner
        if (active != null && active != owner) selectionState.clear()
    }
    LaunchedEffect(snapshot, coordinator) {
        if (coordinator != null) {
            if (snapshot != null) {
                coordinator.activeOwner = owner
            } else if (coordinator.activeOwner == owner) {
                coordinator.activeOwner = null
            }
        }
    }
    BackHandler(enabled = snapshot != null) { selectionState.clear() }

    val actions = selectionActions(
        snapshot = snapshot,
        allowCreate = createHost != null,
        allowPending = pendingRepository != null,
    )
    val layout = layoutResult
    val selectionColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
    val handleColor = MaterialTheme.colorScheme.primary
    val handleInnerColor = MaterialTheme.colorScheme.surface

    Box(
        modifier = modifier
            .then(if (onConsumingTap != null) Modifier.consumeTap(onConsumingTap) else Modifier)
            .pointerInput(plainText) {
                awaitEachGesture {
                    // Observe on the Initial pass so a long press can consume the
                    // release before a word link or row tap handles it; simple taps
                    // are never consumed and still reach word lookup or row selection.
                    val down = awaitFirstDown(
                        requireUnconsumed = false,
                        pass = PointerEventPass.Initial,
                    )
                    if (selectionState.active) return@awaitEachGesture
                    val currentLayout = layoutResult ?: return@awaitEachGesture
                    val longPressTimeout = viewConfiguration.longPressTimeoutMillis
                    val touchSlop = viewConfiguration.touchSlop
                    var longPressed = false
                    var initialStart = 0
                    var initialEnd = 0
                    while (true) {
                        val event = if (!longPressed) {
                            withTimeoutOrNull(longPressTimeout) {
                                awaitPointerEvent(PointerEventPass.Initial)
                            }
                        } else {
                            awaitPointerEvent(PointerEventPass.Initial)
                        }
                        if (event == null) {
                            // Long press won: select the recognized occurrence or
                            // the word/phrase under the finger, then keep tracking
                            // the same pointer to extend the range.
                            longPressed = true
                            val offset = currentLayout.getOffsetForPosition(down.position)
                            val bounds = selectionWordBounds(
                                currentText,
                                offset,
                                currentRecognized,
                            ) ?: break
                            initialStart = bounds.start
                            initialEnd = bounds.end
                            selectionState.set(initialStart, initialEnd)
                            continue
                        }
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!longPressed) {
                            if (change.isConsumed) break
                            if (!change.pressed) break
                            if ((change.position - down.position).getDistance() > touchSlop) break
                        } else {
                            change.consume()
                            if (!change.pressed) break
                            val offset = currentLayout.getOffsetForPosition(change.position)
                            val length = currentText.length
                            selectionState.set(
                                minOf(initialStart, offset).coerceIn(0, length),
                                maxOf(initialEnd, offset).coerceIn(0, length),
                            )
                        }
                    }
                }
            },
    ) {
        val selectionDraw = if (snapshot != null) {
            Modifier.drawBehind {
                val selectedLayout = layout ?: return@drawBehind
                val path = runCatching {
                    selectedLayout.getPathForRange(snapshot.rangeStart, snapshot.rangeEnd)
                }.getOrNull() ?: return@drawBehind
                drawPath(path, color = selectionColor)
            }
        } else {
            Modifier
        }
        Text(
            text = text,
            modifier = textModifier.then(selectionDraw),
            style = style,
            fontWeight = fontWeight,
            color = color,
            maxLines = maxLines,
            overflow = overflow,
            onTextLayout = { layoutResult = it },
        )
        if (onConsumingTap != null && tapTag != null) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .semantics {
                        onClick(label = tapLabel) {
                            onConsumingTap()
                            true
                        }
                    }
                    .testTag(tapTag),
            )
        }
        if (snapshot != null && layout != null) {
            val start = snapshot.rangeStart
            val end = snapshot.rangeEnd
            Canvas(Modifier.matchParentSize()) {
                val geometry = selectionHandleGeometry(layout, start, end, density)
                    ?: return@Canvas
                drawCircle(handleColor, geometry.radius, geometry.startKnob)
                drawCircle(handleInnerColor, geometry.radius * 0.42f, geometry.startKnob)
                drawCircle(handleColor, geometry.radius, geometry.endKnob)
                drawCircle(handleInnerColor, geometry.radius * 0.42f, geometry.endKnob)
            }
            // The overlay owns handle drags and outside taps while a selection is
            // active, so the content underneath cannot also react to those touches.
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .pointerInput(plainText) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val currentLayout = layoutResult ?: return@awaitEachGesture
                            val activeStart = selectionState.start ?: return@awaitEachGesture
                            val activeEnd = selectionState.end ?: return@awaitEachGesture
                            val geometry = selectionHandleGeometry(
                                currentLayout,
                                activeStart,
                                activeEnd,
                                density,
                            ) ?: return@awaitEachGesture
                            val hitRadius = with(density) { 24.dp.toPx() }
                            val startDistance = minOf(
                                (down.position - geometry.startKnob).getDistance(),
                                (down.position - geometry.startAnchor).getDistance(),
                            )
                            val endDistance = minOf(
                                (down.position - geometry.endKnob).getDistance(),
                                (down.position - geometry.endAnchor).getDistance(),
                            )
                            val hitStart = startDistance <= hitRadius && startDistance <= endDistance
                            val hitEnd = endDistance <= hitRadius && !hitStart
                            if (hitStart || hitEnd) {
                                down.consume()
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    change.consume()
                                    if (!change.pressed) break
                                    val offset = currentLayout.getOffsetForPosition(change.position)
                                    val length = currentText.length
                                    if (hitStart) {
                                        val currentEnd = selectionState.end ?: break
                                        selectionState.start = offset.coerceIn(
                                            0,
                                            (currentEnd - 1).coerceAtLeast(0),
                                        )
                                    } else {
                                        val currentStart = selectionState.start ?: break
                                        selectionState.end = offset.coerceIn(
                                            (currentStart + 1).coerceAtMost(length),
                                            length,
                                        )
                                    }
                                }
                            } else {
                                // A tap outside the handles cancels the selection and
                                // swallows the gesture so no link or row tap fires.
                                down.consume()
                                selectionState.clear()
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    change.consume()
                                    if (!change.pressed) break
                                }
                            }
                        }
                    },
            )
            val barAnchor = selectionBarAnchor(layout, snapshot)
            if (barAnchor != null && actions.isNotEmpty()) {
                SelectionActionBar(
                    actions = actions,
                    anchor = barAnchor,
                    onAction = { action ->
                        when (action) {
                            SelectionActionKind.CREATE_LEXEME -> {
                                val prefill = selectionPrefill(snapshot, languageTag)
                                if (prefill != null && createHost != null) {
                                    selectionState.clear()
                                    createHost.requestCreate(prefill)
                                }
                            }
                            SelectionActionKind.ADD_PENDING -> {
                                val repo = pendingRepository
                                val language = SupportedLanguage.fromTag(snapshot.languageTag)?.tag
                                if (repo != null && language != null) {
                                    val literal = snapshot.selectedText
                                    val suggestedLexemeId = snapshot.matched?.lexemeId
                                    scope.launch {
                                        runCatching {
                                            repo.save(
                                                PendingPronunciationDraft(
                                                    language = language,
                                                    selectedText = literal,
                                                    lexemeId = suggestedLexemeId,
                                                    trackExternalUuid = pendingSource?.trackExternalUuid,
                                                    versionUuid = pendingSource?.versionUuid,
                                                    lineKey = pendingSource?.lineKey,
                                                    contextText = pendingSource?.contextText,
                                                ),
                                            )
                                        }.onSuccess {
                                            selectionState.clear()
                                            coordinator?.pendingPronunciationSaved = true
                                        }
                                    }
                                }
                            }
                            else -> {
                                val value = selectionCopyValue(snapshot, action)
                                if (value != null) clipboard.copy(value)
                            }
                        }
                    },
                    onCancel = { selectionState.clear() },
                )
            }
        }
    }
}


/** Renders the single per-screen save confirmation banner for 待补充发音 inline in the reader column. */
@Composable
internal fun PendingPronunciationSaveFeedbackBanner(
    visible: Boolean,
    onDismiss: () -> Unit,
    onOpenTasks: (() -> Unit)?,
) {
    if (visible) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            shape = RoundedCornerShape(14.dp),
            tonalElevation = 5.dp,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "已加入待补充发音",
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("pending_save_feedback"),
                )
                if (onOpenTasks != null) {
                    TextButton(
                        onClick = {
                            onDismiss()
                            onOpenTasks()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier.testTag("pending_save_view"),
                    ) { Text("查看") }
                }
                TextButton(
                    onClick = onDismiss,
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier.testTag("pending_save_feedback_dismiss"),
                ) { Text("关闭") }
            }
        }
    }
}

/** Convenience overload for plain text surfaces. */
@Composable
internal fun SelectableSurfaceText(
    text: String,
    languageTag: String?,
    recognized: List<RecognizedSelectionSpan> = emptyList(),
    modifier: Modifier = Modifier,
    textModifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    fontWeight: FontWeight? = null,
    color: Color = Color.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    onConsumingTap: (() -> Unit)? = null,
    tapTag: String? = null,
    tapLabel: String? = null,
    pendingSource: SelectionSourceSnapshot? = null,
) = SelectableSurfaceText(
    text = AnnotatedString(text),
    languageTag = languageTag,
    recognized = recognized,
    modifier = modifier,
    textModifier = textModifier,
    style = style,
    fontWeight = fontWeight,
    color = color,
    maxLines = maxLines,
    overflow = overflow,
    onConsumingTap = onConsumingTap,
    tapTag = tapTag,
    tapLabel = tapLabel,
    pendingSource = pendingSource,
)

private data class SelectionBarAnchor(
    val x: Float,
    val top: Float,
    val height: Float,
)

private fun selectionBarAnchor(
    layout: TextLayoutResult,
    snapshot: SelectionSnapshot,
): SelectionBarAnchor? {
    val length = snapshot.text.length
    if (length == 0) return null
    val offset = snapshot.rangeStart.coerceIn(0, length - 1)
    val box = runCatching { layout.getBoundingBox(offset) }.getOrNull() ?: return null
    return SelectionBarAnchor(
        x = box.center.x,
        top = box.top,
        height = box.height.coerceAtLeast(1f),
    )
}

private data class SelectionHandleGeometry(
    val startAnchor: Offset,
    val startKnob: Offset,
    val endAnchor: Offset,
    val endKnob: Offset,
    val radius: Float,
)

private fun selectionHandleGeometry(
    layout: TextLayoutResult,
    start: Int,
    end: Int,
    density: Density,
): SelectionHandleGeometry? {
    val length = layout.layoutInput.text.length
    if (length == 0 || end <= start) return null
    val startBox = runCatching { layout.getBoundingBox(start.coerceIn(0, length - 1)) }
        .getOrNull() ?: return null
    val endBox = runCatching { layout.getBoundingBox((end - 1).coerceIn(0, length - 1)) }
        .getOrNull() ?: return null
    val radius = with(density) { 9.dp.toPx() }
    val startAnchor = Offset(startBox.left, startBox.top)
    val endAnchor = Offset(endBox.right, endBox.bottom)
    return SelectionHandleGeometry(
        startAnchor = startAnchor,
        // Knobs stay inside the text bounds so they are always visible and
        // touchable even inside clipped cards and lazy lists.
        startKnob = Offset(
            startBox.left + minOf(radius, startBox.width / 2f),
            startBox.top + minOf(radius, startBox.height / 2f),
        ),
        endAnchor = endAnchor,
        endKnob = Offset(
            endBox.right - minOf(radius, endBox.width / 2f),
            endBox.bottom - minOf(radius, endBox.height / 2f),
        ),
        radius = radius,
    )
}

private class SelectionBarPositionProvider(
    private val anchor: SelectionBarAnchor,
    private val density: Float,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val gap = (10f * density).toInt()
        val handleClearance = (10f * density).toInt()
        val margin = (8f * density).toInt()
        val rawX = anchorBounds.left + anchor.x.toInt() - popupContentSize.width / 2
        val aboveY = anchorBounds.top + anchor.top.toInt() - popupContentSize.height - gap - handleClearance
        val belowY = anchorBounds.top + anchor.top.toInt() + anchor.height.toInt() + gap + handleClearance
        val rawY = if (aboveY >= margin) aboveY else belowY
        val maxX = (windowSize.width - popupContentSize.width - margin).coerceAtLeast(margin)
        val maxY = (windowSize.height - popupContentSize.height - margin).coerceAtLeast(margin)
        return IntOffset(
            rawX.coerceIn(margin, maxX),
            rawY.coerceIn(margin, maxY),
        )
    }
}

@Composable
private fun SelectionActionBar(
    actions: List<SelectionActionKind>,
    anchor: SelectionBarAnchor,
    onAction: (SelectionActionKind) -> Unit,
    onCancel: () -> Unit,
) {
    val density = LocalDensity.current.density
    val positionProvider = remember(anchor, density) {
        SelectionBarPositionProvider(anchor, density)
    }
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onCancel,
        properties = PopupProperties(
            focusable = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
    ) {
        Surface(
            modifier = Modifier.testTag("selection_action_bar"),
            shape = RoundedCornerShape(14.dp),
            tonalElevation = 3.dp,
            shadowElevation = 6.dp,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Row(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                actions.forEach { action ->
                    TextButton(
                        onClick = { onAction(action) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag(selectionActionTestTag(action)),
                    ) {
                        Text(
                            text = action.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (action == SelectionActionKind.CREATE_LEXEME) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        )
                    }
                }
                TextButton(
                    onClick = onCancel,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("selection_action_cancel"),
                ) {
                    Text(
                        text = "取消",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

internal fun selectionActionTestTag(action: SelectionActionKind): String = when (action) {
    SelectionActionKind.COPY_SELECTION -> "selection_action_copy"
    SelectionActionKind.COPY_HEADWORD -> "selection_action_copy_headword"
    SelectionActionKind.COPY_READING -> "selection_action_copy_reading"
    SelectionActionKind.ADD_PENDING -> "selection_action_add_pending"
    SelectionActionKind.CREATE_LEXEME -> "selection_action_create"
}

/**
 * A simple tap that yields to a long press and consumes only the up event when
 * it fires, so an outer row observer does not also treat the tap as a row click.
 */
private fun Modifier.consumeTap(onTap: () -> Unit): Modifier = pointerInput(onTap) {
    observeSimpleTap(consumeUp = true, onTap = onTap)
}

/** Observes a simple tap without consuming it, for the lyric row's line selection. */
internal fun Modifier.observeTap(onTap: () -> Unit): Modifier = pointerInput(onTap) {
    observeSimpleTap(consumeUp = false, onTap = onTap)
}

private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.observeSimpleTap(
    consumeUp: Boolean,
    onTap: () -> Unit,
) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            waitForUpOrCancellation()
        }
        if (up != null && !up.isConsumed) {
            if (consumeUp) up.consume()
            onTap()
        }
    }
}
