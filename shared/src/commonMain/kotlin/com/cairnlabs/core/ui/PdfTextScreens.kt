package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.smart.text.PdfPageText
import com.cairnlabs.core.smart.text.PdfShownText
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberTokensFor
import com.cairnlabs.core.ui.ember.EmberTokensFor
import com.cairnlabs.core.ui.ember.EmberPrimaryPill
import com.cairnlabs.core.ui.ember.emberClickable
import com.cairnlabs.core.ui.ember.emberReadable
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.largeText

/*
 * The PDF reader's Text view (docs/SMART_SCREENS_SPEC.md, "Text you can read and copy"): "Pages | Text" at the top,
 * then the text page by page, which can be selected, with "Copy this page" and "Copy all". The search's words are
 * marked.
 */

internal const val PDF_MODE_PAGES = "Pages"
internal const val PDF_TEXT_TITLE = "Text"
internal const val PDF_TEXT_COPY_ALL = "Copy all"
internal const val PDF_TEXT_COPY_PAGE = "Copy this page"
internal const val PDF_TEXT_LOADING = "Reading the text…"
internal const val PDF_TEXT_NONE = "No text was found in this PDF."
internal const val PDF_TEXT_NOT_READ = "Still reading the text of this PDF."
internal const val PDF_TEXT_FAILED = "The text of this PDF could not be read."
internal const val PDF_TEXT_COPIED_PART = "Copied the first part of the text. It was too long to copy all of it."
internal const val PDF_TEXT_EMPTY_PAGE = "No text to show on this page."

internal fun pdfPageLabel(page: Int, count: Int) = "Page ${page + 1} of $count"

/**
 * Whether the Text view is on over the PDF reader, and what it shows. The text is kept while the reader is open, so
 * going to Pages and back keeps the place; it is dropped with the reader, and a lock removes it. Main thread.
 */
@Stable
internal class PdfTextState {
    var open by mutableStateOf(false)
        private set

    /** Null while reading; empty when there is no text. */
    var pages by mutableStateOf<List<PdfPageText>?>(null)
        private set

    var failed by mutableStateOf(false)
        private set

    /** Text reading has not reached this PDF yet. */
    var notRead by mutableStateOf(false)
        private set

    var notice by mutableStateOf<String?>(null)

    /** The Text view's place. */
    val list = LazyListState()

    private var ticket = 0

    /**
     * Shows the Text view, reading the text through [load] when it has none yet (or not all of it), which answers on
     * the main thread with null when it could not.
     */
    fun show(load: (onDone: (List<PdfPageText>?, notRead: Boolean) -> Unit) -> Unit) {
        open = true
        notice = null
        if (pages != null && !failed && !notRead) return
        failed = false
        val mine = ++ticket
        load { got, unread ->
            if (mine != ticket) return@load
            pages = got.orEmpty()
            failed = got == null
            notRead = unread
        }
    }

    fun close() {
        open = false
        notice = null
    }
}

/** A part of the Text view's list: a page's label, or some of its lines ([lines] null: it has none). */
internal class PdfTextBlock(val page: Int, val label: Boolean, val lines: List<String>?)

/** The list for [pageCount] pages of which [pages] have text. A very long page is cut into several parts. */
internal fun pdfTextBlocks(pages: List<PdfPageText>, pageCount: Int): List<PdfTextBlock> {
    val byPage = pages.associateBy { it.page }
    val count = maxOf(pageCount, (pages.maxOfOrNull { it.page } ?: -1) + 1)
    return buildList {
        for (page in 0 until count) {
            add(PdfTextBlock(page, label = true, lines = null))
            val lines = byPage[page]?.lines.orEmpty()
            if (lines.isEmpty()) add(PdfTextBlock(page, label = false, lines = null))
            else lines.chunked(LINES_PER_BLOCK).forEach { add(PdfTextBlock(page, label = false, lines = it)) }
        }
    }
}

private const val LINES_PER_BLOCK = 100

/** The page "Copy this page" means: the one with the most of itself on screen. [seen] is (page, pixels shown). */
internal fun pageInFront(seen: List<Pair<Int, Int>>): Int? =
    seen.groupBy({ it.first }, { it.second }).maxByOrNull { (_, px) -> px.sum() }?.key

/** [line] with every match of [terms] marked, as search matches them ([markedRanges]). */
internal fun markedLine(line: String, terms: List<String>, mark: Color): AnnotatedString = buildAnnotatedString {
    append(line)
    for (range in markedRanges(line, terms)) addStyle(SpanStyle(background = mark), range.first, range.last + 1)
}

/**
 * Where [terms] are found in [line], compared as search compares them ([com.cairnlabs.core.smart.text.TextFold]: each
 * character lower-cased on its own, a comma between two digits left out, so "2316" marks "2,316"), as ranges of [line].
 */
internal fun markedRanges(line: String, terms: List<String>): List<IntRange> {
    val (folded, from) = foldWithPlaces(line)
    val out = ArrayList<IntRange>()
    for (term in terms) {
        val t = foldWithPlaces(term).first
        if (t.isEmpty()) continue
        var i = 0
        while (true) {
            val at = folded.indexOf(t, i)
            if (at < 0) break
            out += from[at]..from[at + t.length - 1]
            i = at + t.length
        }
    }
    return out
}

/** [s] folded as [com.cairnlabs.core.smart.text.TextFold] folds its UTF-8, and where in [s] each folded character came from. */
internal fun foldWithPlaces(s: String): Pair<String, IntArray> {
    val out = StringBuilder(s.length)
    val from = IntArray(s.length)
    var n = 0
    var prevDigit = false
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) {
            // Four bytes in UTF-8: TextFold keeps them as they are.
            out.append(c).append(s[i + 1])
            from[n++] = i
            from[n++] = i + 1
            prevDigit = false
            i += 2
            continue
        }
        if (c == ',' && prevDigit && i + 1 < s.length && s[i + 1] in '0'..'9') {
            i++
            continue
        }
        out.append(if (c.isSurrogate()) c else c.lowercaseChar())
        from[n++] = i
        prevDigit = c in '0'..'9'
        i++
    }
    return out.toString() to from.copyOf(n)
}

/** "Pages | Text" at the top of the PDF reader. */
@Composable
internal fun ReaderModeSwitch(text: Boolean, onPages: () -> Unit, onText: () -> Unit) = EmberTokensFor(emberUi()) {
    ReaderModeSwitchBody(text = text, onPages = onPages, onText = onText)
}

@Composable
private fun ReaderModeSwitchBody(text: Boolean, onPages: () -> Unit, onText: () -> Unit) {
    val c = Ember.colors
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).background(if (c.isDark) c.surface2 else c.surface3, CircleShape).padding(4.dp).selectableGroup(),
    ) {
        for ((label, on, pick) in listOf(Triple(PDF_MODE_PAGES, !text, onPages), Triple(PDF_TEXT_TITLE, text, onText))) {
            Box(
                Modifier.weight(1f)
                    .heightIn(min = 48.dp)
                    .background(if (on) (if (c.isDark) c.indicator else Color.White) else Color.Transparent, CircleShape)
                    .selectable(selected = on, role = Role.Tab, onClick = pick),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, style = Ember.type.label, color = if (on) c.textPrimary else c.textSecondary)
            }
        }
    }
}

/**
 * The Text view, over the reader, in the theme's own colours, for reading. [onCopy] takes a selection, a page or
 * everything, and whether it was too long and was cut short ([PdfShownText.all]).
 */
@Composable
internal fun PdfTextScreen(
    state: PdfTextState,
    name: String,
    pageCount: Int,
    terms: List<String>,
    onClose: () -> Unit,
    onShare: () -> Unit,
    menu: List<Pair<String, (() -> Unit)?>>,
    modeSwitch: @Composable () -> Unit,
    onCopy: (text: String, cut: Boolean) -> Unit,
) = EmberTokensFor(emberUi()) {
    PdfTextScreenBody(state = state, name = name, pageCount = pageCount, terms = terms, onClose = onClose, onShare = onShare, menu = menu, modeSwitch = modeSwitch, onCopy = onCopy)
}

@Composable
private fun PdfTextScreenBody(
    state: PdfTextState,
    name: String,
    pageCount: Int,
    terms: List<String>,
    onClose: () -> Unit,
    onShare: () -> Unit,
    menu: List<Pair<String, (() -> Unit)?>>,
    modeSwitch: @Composable () -> Unit,
    onCopy: (text: String, cut: Boolean) -> Unit,
) {
    val pages = state.pages
    val c = Ember.colors
    val mark = c.coralChip
    val blocks = remember(pages, pageCount) { pages?.takeIf { it.isNotEmpty() }?.let { pdfTextBlocks(it, pageCount) }.orEmpty() }
    val front by remember(blocks) {
        derivedStateOf {
            val info = state.list.layoutInfo
            pageInFront(
                info.visibleItemsInfo.mapNotNull { item ->
                    blocks.getOrNull(item.index)?.let { b ->
                        b.page to (minOf(item.offset + item.size, info.viewportEndOffset) - maxOf(item.offset, 0)).coerceAtLeast(0)
                    }
                },
            )
        }
    }
    Surface(Modifier.fillMaxSize(), color = c.bg) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().emberReadable()) {
            ReaderTextBar(name, onClose, onShare, menu)
            modeSwitch()
            if (blocks.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp)) {
                    Text(
                        when {
                            pages == null -> PDF_TEXT_LOADING
                            state.failed -> PDF_TEXT_FAILED
                            state.notRead -> PDF_TEXT_NOT_READ
                            else -> PDF_TEXT_NONE
                        },
                        style = Ember.type.body,
                        color = c.textSecondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                PrivateSelection({ onCopy(it, false) }, Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(state = state.list, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 16.dp), modifier = Modifier.fillMaxSize()) {
                        items(blocks.size) { i ->
                            val block = blocks[i]
                            val lines = block.lines
                            when {
                                block.label -> Text(
                                    pdfPageLabel(block.page, maxOf(pageCount, block.page + 1)),
                                    style = Ember.type.meta,
                                    color = c.textSecondary,
                                    modifier = Modifier.padding(top = 16.dp, bottom = 8.dp).semantics { heading() },
                                )
                                lines == null -> Text(PDF_TEXT_EMPTY_PAGE, style = Ember.type.meta, color = c.textSecondary)
                                else -> Text(
                                    markedPage(lines, terms, mark),
                                    style = Ember.type.body,
                                    color = c.textPrimary,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
            state.notice?.let { NoticeCard(it, onDismiss = { state.notice = null }, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
            if (blocks.isNotEmpty()) {
                val here = pages.orEmpty().firstOrNull { it.page == front }
                val copyPage: @Composable (Modifier) -> Unit = { place ->
                    Box(
                        place.heightIn(min = 52.dp)
                            .background(c.surface3, CircleShape)
                            .emberClickable(CircleShape, enabled = here != null) {
                                here?.let { p -> PdfShownText.all(listOf(p)).let { onCopy(it.text, it.cut) } }
                            }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text(PDF_TEXT_COPY_PAGE, style = Ember.type.label, color = if (here != null) c.textPrimary else c.textDisabled, textAlign = TextAlign.Center) }
                }
                val copyAll: @Composable (Modifier) -> Unit = { place ->
                    EmberPrimaryPill(PDF_TEXT_COPY_ALL, { PdfShownText.all(pages.orEmpty()).let { onCopy(it.text, it.cut) } }, place, leading = VaultIcons.Copy)
                }
                if (largeText()) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        copyPage(Modifier.fillMaxWidth())
                        copyAll(Modifier.fillMaxWidth())
                    }
                } else {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        copyPage(Modifier.weight(1f))
                        copyAll(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/** A page's lines, one under another, with the search's words marked. */
internal fun markedPage(lines: List<String>, terms: List<String>, mark: Color): AnnotatedString = buildAnnotatedString {
    lines.forEachIndexed { i, line ->
        if (i > 0) append('\n')
        append(markedLine(line, terms, mark))
    }
}

/** The reader's own top bar, over the Text view. */
@Composable
private fun ReaderTextBar(name: String, onClose: () -> Unit, onShare: () -> Unit, menu: List<Pair<String, (() -> Unit)?>>) {
    val c = Ember.colors
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        com.cairnlabs.core.ui.ember.EmberCircleButton(VaultIcons.ArrowBack, "Close", onClose)
        Text(
            name,
            style = Ember.type.listTitle,
            color = c.textPrimary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.MiddleEllipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp).semantics { heading() },
        )
        VaultIconButton(onClick = onShare) { androidx.compose.material3.Icon(VaultIcons.Share, contentDescription = "Share") }
        MoreMenu(entries = menu)
    }
}
