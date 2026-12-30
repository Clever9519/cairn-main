package com.cairnlabs.core.find

import com.cairnlabs.core.gallery.MonthKey
import com.cairnlabs.core.gallery.MonthRange
import com.cairnlabs.core.session.IosDateRange
import com.cairnlabs.core.session.IosMonthChoice
import com.cairnlabs.core.ui.FilterText
import com.cairnlabs.core.ui.iphoneCase

/** "Dates" on the Search page: the grid's own sheet (`FilterDatesSheet`), asked of the search's results. Main thread. */
class IphoneSearchDates(private val search: IphoneSearch) : IosDateRange {
    override val title: String get() = iphoneCase(FilterText.DATES)
    override val anyTime: String get() = iphoneCase(FilterText.ANY_TIME)
    override val fromTitle: String get() = FilterText.FROM
    override val toTitle: String get() = FilterText.TO
    override val months: List<IosMonthChoice> get() = search.months().map { IosMonthChoice(it.ordinal, it.shortLabel) }
    override val from: Int get() = search.range.from?.ordinal ?: -1
    override val to: Int get() = search.range.to?.ordinal ?: -1

    private fun month(ordinal: Int): MonthKey? = if (ordinal < 0) null else MonthKey(ordinal / 12, ordinal % 12 + 1)

    private fun range(from: Int, to: Int): MonthRange = MonthRange(month(from), month(to)).inOrder()

    override fun countLine(from: Int, to: Int): String = iphoneCase(FilterText.done(search.countWith(range(from, to)), false))

    override fun canApply(from: Int, to: Int): Boolean = range(from, to).any.not() || search.countWith(range(from, to)) > 0

    override fun apply(from: Int, to: Int) = search.holdTo(range(from, to))
}
