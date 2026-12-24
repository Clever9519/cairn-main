package com.cairnlabs.core.ui

import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.ember.Ember
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.scan.ScanToolsModel
import com.cairnlabs.core.ui.theme.Brand
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.pressScale
import com.cairnlabs.core.ui.theme.tabular

/* ---- Words (spec S9, S10) ------------------------------------------------------------ */

/** The two rows of a scan's menu in Files; they are only there for a PDF the scanner made. */
internal const val COMBINE_ROW = "Combine with another scan"
internal const val SPLIT_ROW = "Move pages to a new PDF"

internal const val COMBINE_TITLE = "Combine with another scan"
internal const val COMBINE_LINE = "Its pages go after this one's. The other scan moves to Recently deleted."
internal const val SPLIT_TITLE = "Move pages to a new PDF"
internal const val SPLIT_LINE =
    "Tap the pages to move. They keep their order, and at least one stays. The old copy goes to Recently deleted."
internal const val SPLIT_SECOND_HALF = "Second half"
internal const val SPLIT_CLEAR = "Clear"

/** How many page tiles are in a row of the split sheet. */
internal const val SPLIT_COLUMNS = 3

/** A page tile of the split sheet, to a screen reader: its number and whether it will move. */
internal fun splitTileDescription(number: Int, picked: Boolean): String =
    if (picked) "Page $number, will move" else "Page $number, stays"

/** The most the grid shows before it scrolls on its own, so the button under it stays in sight. */
private val SPLIT_GRID_MOST = 280.dp

/**
 * The sheets a scan's menu in Files opens (spec S9 and S10): [tools] says what to show, and a lock or the tab going
 * ends them at once ([ScanToolsModel.end]). They follow the phone's theme and are `VaultSheet`s, so the window's secure
 * flag covers them; the free limit's own sheet shows if a new file is not allowed (the model asks it).
 */
@Composable
internal fun ScanToolsSheets(tools: ScanToolsModel) {
    tools.combine?.let { sheet -> CombineSheet(tools, sheet) }
    tools.split?.let { sheet -> SplitSheet(tools, sheet) }
}

@Composable
private fun CombineSheet(tools: ScanToolsModel, sheet: ScanToolsModel.CombineSheet) {
    VaultSheet(onDismiss = tools::closeSheet, title = COMBINE_TITLE) {
        val working = tools.working
        if (working != null) {
            WorkingLine(working)
            return@VaultSheet
        }
        Body(COMBINE_LINE, align = TextAlign.Start)
        if (sheet.rows.isEmpty()) {
            Body(ScanToolsModel.EMPTY, align = TextAlign.Start, modifier = Modifier.padding(top = 8.dp))
            return@VaultSheet
        }
        ListGroup {
            for (row in sheet.rows) {
                ListRow(
                    title = row.name,
                    detail = row.detail,
                    icon = VaultIcons.PictureAsPdf,
                    enabled = row.enabled,
                    end = if (row.enabled) RowEnd.Chevron else RowEnd.None,
                    onClick = { tools.combineWith(row) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SplitSheet(tools: ScanToolsModel, sheet: ScanToolsModel.SplitSheet) {
    VaultSheet(onDismiss = tools::closeSheet, title = SPLIT_TITLE) {
        val working = tools.working
        if (working != null) {
            WorkingLine(working)
            return@VaultSheet
        }
        Body(SPLIT_LINE, align = TextAlign.Start)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
            VaultChip(SPLIT_SECOND_HALF, selected = false, onClick = tools::secondHalf)
            if (tools.picked.isNotEmpty()) VaultChip(SPLIT_CLEAR, selected = false, onClick = tools::clearPicked)
        }
        // Three to a row; the grid scrolls on its own so the button below it stays where it is.
        Column(
            Modifier.heightIn(max = SPLIT_GRID_MOST).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            (0 until sheet.pages).chunked(SPLIT_COLUMNS).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (page in row) {
                        PageTile(page + 1, picked = page in tools.picked, onClick = { tools.toggle(page) }, modifier = Modifier.weight(1f))
                    }
                    repeat(SPLIT_COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        PrimaryAction(tools.moveLabel, onClick = tools::move, enabled = tools.canMove)
    }
}

/**
 * One page of the scan in the split sheet: its number, with an Ember tick when it is to move (as selecting in Photos).
 * The scan's page pictures are not drawn here; the number says which page it is.
 */
@Composable
private fun PageTile(number: Int, picked: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val ember = emberUi()
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier
            .aspectRatio(0.78f)
            .pressScale()
            .clip(shape)
            // Ember (Android): surface tiles, the picked one outlined in the text colour (components.md, selection).
            .background(if (ember) (if (picked) Ember.colors.surface3 else Ember.colors.surface1) else if (picked) scheme.primaryContainer else scheme.surfaceContainer)
            .border(if (picked) 2.dp else 1.dp, if (picked) scanPick() else if (ember) Ember.colors.outline else scheme.outlineVariant, shape)
            .selectable(selected = picked, role = Role.Checkbox, onClick = onClick)
            .semantics { contentDescription = splitTileDescription(number, picked) },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "$number",
            style = if (ember) Ember.type.screenTitle.tabular() else MaterialTheme.typography.headlineSmall.tabular(),
            color = if (ember) Ember.colors.textPrimary else if (picked) scheme.onPrimaryContainer else scheme.onSurface,
        )
        if (picked) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(8.dp).size(24.dp).background(if (ember) Ember.colors.inverse else Brand.Ember, CircleShape),
                contentAlignment = Alignment.Center,
            ) { Icon(VaultIcons.Check, contentDescription = null, tint = if (ember) Ember.colors.onInverse else Brand.OnEmber, modifier = Modifier.size(16.dp)) }
        }
    }
}

/** The ring and the words while a combine or a move is under way. */
@Composable
private fun WorkingLine(text: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        BusyRing(Modifier.size(48.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
