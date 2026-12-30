package com.cairnlabs.core.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.CorrectionText
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.emberUi

/**
 * "Choose thumbnail" of a person or a category (docs/PLAN_PEOPLE_CATEGORY_MENU.md): theirs only, three across. One tap
 * gives [onChoose] the item, or null for "Use the automatic one", and closes; Back changes nothing. A window of the app:
 * a lock removes it with the screen that opened it.
 */
@Composable
internal fun ChooseThumbPage(
    model: GalleryModel<ImageBitmap>,
    items: List<ItemV2>,
    name: String,
    /** The owner chose one before. */
    chosen: Boolean,
    onChoose: (ItemV2?) -> Unit,
    onClosed: () -> Unit,
) {
    // The new look only, as its menu line is.
    if (!emberUi()) return
    // One tap only: the page takes a moment to leave.
    val done = remember { booleanArrayOf(false) }
    EmberFullPage(onClosed) { close ->
        val choose: (ItemV2?) -> Unit = { item ->
            if (!done[0]) {
                done[0] = true
                onChoose(item)
                close()
            }
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            FlowHeader(CorrectionText.CHOOSE_THUMB, close, Modifier.padding(horizontal = 16.dp), back = true)
            // The words scroll with the pictures, so that at the largest text on a short phone there is still room for them.
            LazyVerticalGrid(
                GridCells.Fixed(3),
                Modifier.widthIn(max = 640.dp).fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(CorrectionText.tapForThumb(name), style = Ember.type.body, color = Ember.colors.textSecondary, modifier = Modifier.padding(bottom = 12.dp))
                }
                if (chosen) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Box(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { choose(null) }.padding(vertical = 12.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(CorrectionText.AUTOMATIC_THUMB, style = Ember.type.body, color = Ember.colors.coralText)
                        }
                    }
                }
                items(items, key = { it.id.toHex() }) { item ->
                    Tile(item, model, selected = false, notBackedUp = false, onOpen = { choose(item) }, modifier = Modifier, choosable = false)
                }
            }
        }
    }
}
