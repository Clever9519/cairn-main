package com.cairnlabs.core.session

import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.gallery.MonthKey
import com.cairnlabs.core.gallery.MonthRange
import com.cairnlabs.core.ui.FilterText
import com.cairnlabs.core.ui.FindShow
import com.cairnlabs.core.ui.findShowFilter
import com.cairnlabs.core.ui.findShowOf
import com.cairnlabs.core.ui.iphoneCase

/*
 * The date filter of the iPhone's grid, on the shared `GalleryModel`: the months to choose from, how many the choice
 * would show and the button that applies it, as Android's sheet (`ui/FilterSheet.kt`). A month is its ordinal; -1 is an
 * open end.
 */

class IosMonthChoice internal constructor(val ordinal: Int, val label: String)

/** What the dates sheet (`FilterDatesSheet`) asks: of the grid's filter, or of the Search page's. */
interface IosDateRange {
    val title: String
    val anyTime: String
    val fromTitle: String
    val toTitle: String
    val months: List<IosMonthChoice>
    val from: Int
    val to: Int
    fun countLine(from: Int, to: Int): String
    fun canApply(from: Int, to: Int): Boolean
    fun apply(from: Int, to: Int)
}

class IosDateFilter internal constructor(private val vault: UnlockedVaultV2, private val model: GalleryModel<*>) : IosDateRange {
    override val title: String get() = iphoneCase(FilterText.DATES)
    override val anyTime: String get() = iphoneCase(FilterText.ANY_TIME)
    override val fromTitle: String get() = FilterText.FROM
    override val toTitle: String get() = FilterText.TO

    /** Every month with something here, by the order's date, oldest first. */
    override val months: List<IosMonthChoice>
        get() = if (vault.isLocked) emptyList() else model.monthsWith(model.sort).map { IosMonthChoice(it.ordinal, it.shortLabel) }

    override val from: Int get() = model.filter.from?.ordinal ?: -1
    override val to: Int get() = model.filter.to?.ordinal ?: -1

    private fun month(ordinal: Int): MonthKey? = if (ordinal < 0) null else MonthKey(ordinal / 12, ordinal % 12 + 1)

    private fun range(from: Int, to: Int): MonthRange = MonthRange(month(from), month(to)).inOrder()

    private fun fits(from: Int, to: Int): Int =
        model.countWith(findShowFilter(findShowOf(model.filter)).within(range(from, to)), model.sort)

    private fun everything(from: Int, to: Int): Boolean = findShowOf(model.filter) == FindShow.ALL && range(from, to).any

    /** The button before it is pressed: "Show 12 items", "Show all" or "Nothing fits". */
    override fun countLine(from: Int, to: Int): String = iphoneCase(FilterText.done(fits(from, to), everything(from, to)))

    /** Android's button is off when nothing fits (and the choice is not everything). */
    override fun canApply(from: Int, to: Int): Boolean = fits(from, to) > 0 || everything(from, to)

    override fun apply(from: Int, to: Int) {
        val range = range(from, to)
        model.setRange(range.from, range.to)
    }
}
