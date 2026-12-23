package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.imports.ImportModel
import com.cairnlabs.core.limits.ItemAllowance
import com.cairnlabs.core.limits.LimitKind
import com.cairnlabs.core.pro.ProFeature
import com.cairnlabs.core.pro.ProPaywall
import com.cairnlabs.core.pro.ProPrice
import com.cairnlabs.core.pro.ProRules
import com.cairnlabs.core.pro.ProStatus
import com.cairnlabs.core.pro.ProView
import com.cairnlabs.core.ui.theme.Brand
import com.cairnlabs.core.ui.theme.VaultIcons

/*
 * Everything the screens say about Pro (Phase 11, P11.3c). Every string here reads the same in every area: nothing
 * depends on which one is open.
 */

/** Pro's screens' way to the store; null where there is none (tests): no tags, no row, no counters. */
val LocalPro = staticCompositionLocalOf<ProPaywall?> { null }

internal const val PRO_TITLE = "Cairn Pro"
internal const val PRO_TAG = "Pro"

/** P26.3 (H2): a single Pro row's tag during the trial, neutral: it works now, and says it is on trial. */
internal const val TRIAL_TAG = "Trial"

/** What Pro gives; a gate marks its own row in the paywall's table (P26.3, H1). */
internal enum class ProBenefit { UNLIMITED, DECOY, DISGUISE, LOCKED, WATCH }

internal const val TABLE_TICK = "✓"
internal const val TABLE_NONE = "–"

/** One row of the paywall's Free vs Pro table. [benefit] is what a gate can ask for; null: nothing marks it. */
internal class ProRow(val label: String, val free: String, val pro: String, val benefit: ProBenefit?)

/** The paywall's table (P26.3, audit H1): the same rows everywhere Pro is sold. Free's numbers are the real limits. */
internal val PRO_TABLE: List<ProRow> = listOf(
    ProRow("Photos", "${LimitKind.PHOTOS.free}", "Unlimited", ProBenefit.UNLIMITED),
    ProRow("Videos", "${LimitKind.VIDEOS.free}", "Unlimited", ProBenefit.UNLIMITED),
    ProRow("Files", "${LimitKind.FILES.free}", "Unlimited", ProBenefit.UNLIMITED),
    ProRow("Decoy vault and duress unlock", TABLE_NONE, TABLE_TICK, ProBenefit.DECOY),
    ProRow("Disguised icon", TABLE_NONE, TABLE_TICK, ProBenefit.DISGUISE),
    ProRow("Camera without unlocking", TABLE_NONE, TABLE_TICK, ProBenefit.LOCKED),
    ProRow("Intruder photo and unlock history", TABLE_NONE, TABLE_TICK, ProBenefit.WATCH),
    ProRow("Camera, scanner, encryption, backup, audio, notes", TABLE_TICK, TABLE_TICK, null),
)

/** The benefit a gate asked for, marked in the table; null when the sheet opened with no reason. */
internal fun benefitFor(reason: ProReason): ProBenefit? = when (reason) {
    is ProReason.Limit -> ProBenefit.UNLIMITED
    is ProReason.Feature -> when (reason.feature) {
        ProFeature.UNLIMITED_ITEMS -> ProBenefit.UNLIMITED
        ProFeature.DECOY, ProFeature.DURESS_PIN -> ProBenefit.DECOY
        ProFeature.DISGUISE -> ProBenefit.DISGUISE
        ProFeature.CAPTURE_WHILE_LOCKED, ProFeature.SAVE_WHILE_LOCKED -> ProBenefit.LOCKED
        ProFeature.INTRUDER_PHOTO, ProFeature.UNLOCK_HISTORY -> ProBenefit.WATCH
    }
    else -> null
}

/** "Trial: 2 days left. Nothing is charged when it ends." (P26.3, H1), during the trial only, in the neutral colour. */
internal fun trialSheetLine(msLeft: Long): String =
    trialLeftText(msLeft).replace("Pro trial: ", "Trial: ") + ". Nothing is charged when it ends."

internal const val GET_PRO = "Get Pro"
internal const val GO_UNLIMITED = "Go unlimited"

/** P26.3 (D9, upsell B): at this many items, once, during the trial. The text carries no price (rule 3, D6). */
internal const val VALUE_CARD_AT = 25
internal const val VALUE_CARD_TEXT = "You've hidden 25 things. Keep it unlimited after your trial: one payment, no subscription."
internal const val SEE_PRO = "See Pro"
internal const val NO_SUBSCRIPTION = "No subscription. No account."
internal const val RESTORE_PURCHASE = "Restore purchase"
internal const val NEVER_LOCKED = "Nothing you save is ever locked away."
internal const val PRO_UNAVAILABLE = "Unavailable without Google Play"
internal const val PRO_PRICE_LOADING = "Getting the price from Google Play…"
internal const val PRO_OWNED = "You have Pro."
internal const val PRO_FREE = "Free version"
internal const val PRO_PENDING = "Payment pending. Open Cairn once you've paid, so Google Play can confirm it."
internal const val PRO_NOT_NOW = "Not now"
internal const val PRO_DONE = "Done"
internal const val PRO_GOT_IT = "Got it"
internal const val PRO_FOR_FREE = "Get Pro for free"
internal const val PRO_OFFER_TEXT = "Willing to share a post and a reel about Cairn on Instagram? Contact us and get Pro for free."
internal const val PRO_COPY_EMAIL = "Copy email"
internal const val PRO_COPIED = "Copied"

/** Where the offer is answered (P23.7; "for now", kept until a brand domain exists, D3). The one place it is written. */
internal const val PRO_OFFER_ADDRESS = "cairn.support@example.com"

/** Why the Pro sheet opened. */
sealed interface ProReason {
    /** The owner asked: the Pro row, or a Get Pro button. */
    data object None : ProReason

    /** Ready's trial row (P26.3): "What's in Pro", closed with Got it. */
    data object Ready : ProReason

    /** An add a free limit refused (plan §4.2). */
    data class Limit(val kind: LimitKind) : ProReason

    /** A Pro feature was to be turned on or chosen (plan §1.3). */
    data class Feature(val feature: ProFeature) : ProReason

    /** The trial is over (plan §6.3). */
    data object TrialEnded : ProReason
}

internal fun freeLimitText(kind: LimitKind): String = "The free limit is ${kind.free} ${kind.many}. Nothing was added or lost."

internal fun proFeatureText(feature: ProFeature): String {
    // P26.1: unlimited adding reads as a promise, not "… is part of Pro".
    if (feature == ProFeature.UNLIMITED_ITEMS) return "Pro has no limits on photos, videos and files."
    val what = when (feature) {
        ProFeature.UNLIMITED_ITEMS -> "Unlimited items"
        ProFeature.DISGUISE -> "A disguised app icon and name"
        ProFeature.CAPTURE_WHILE_LOCKED -> "Capture while locked"
        ProFeature.SAVE_WHILE_LOCKED -> "Saving without unlocking"
        ProFeature.INTRUDER_PHOTO -> "Photo after wrong tries"
        ProFeature.UNLOCK_HISTORY -> "Unlock history"
        ProFeature.DECOY -> "Setting up a decoy"
        // No "PIN" here: the sheet also opens where the duress unlock is a pattern.
        ProFeature.DURESS_PIN -> "Duress unlock"
    }
    return "$what is part of Pro."
}

/** What the sheet draws, top to bottom (P26.3, audit H1): hero, table, price card, button, trial line, links. */
internal data class ProSheetContent(
    /** The hero's line under "Cairn Pro", by why the sheet opened. */
    val subtitle: String,
    /** The table's rows. */
    val rows: List<ProRow> = PRO_TABLE,
    /** The benefit to mark: the one a gate asked for. */
    val highlight: ProBenefit? = null,
    /** "Trial: 7 days left. Nothing is charged when it ends." during the trial. */
    val trial: String? = null,
    /** The price card's line (Play's price, or why there is none); null: nothing to buy. */
    val price: String?,
    /** Pro is bought, or a purchase is waiting. */
    val state: String?,
    /** The Get Pro button; null: not shown. [ctaLabel] carries Play's price once it is known. */
    val getPro: Boolean,
    val ctaLabel: String = GET_PRO,
    val getProEnabled: Boolean,
    /** "No subscription. No account." under the price. */
    val noSubscription: Boolean,
    val restore: Boolean,
    /** "Get Pro for free" (C1, P32.7): the Instagram offer, behind a link. */
    val otherWays: Boolean = false,
    /** The closing button; null: swiping or Back does. */
    val close: String?,
    /** [close] is the sheet's main button (Ready's "Got it"), Get Pro the second one. */
    val closePrimary: Boolean = false,
    val footer: String?,
)

internal fun proSheetContent(reason: ProReason, view: ProView, price: ProPrice): ProSheetContent {
    val owned = view.status is ProStatus.Pro
    val pending = !owned && view.pending
    val known = (price as? ProPrice.Known)?.text
    val canBuy = !owned && !pending
    val trialMs = (view.status as? ProStatus.Trial)?.msLeft ?: ProRules.TRIAL_MS
    val subtitle = when {
        owned -> "Keep everything, hide everything."
        reason is ProReason.Ready -> ReadyText.trial(trialMs) + ", free."
        reason is ProReason.Limit -> "You've reached ${reason.kind.free} ${reason.kind.many}."
        reason is ProReason.Feature -> proFeatureText(reason.feature)
        reason is ProReason.TrialEnded -> "Your trial has ended. Everything you saved stays yours."
        else -> "Keep everything, hide everything."
    }
    val highlight = benefitFor(reason).takeUnless { owned }
    return ProSheetContent(
        subtitle = subtitle,
        highlight = highlight,
        trial = (view.status as? ProStatus.Trial)?.let { trialSheetLine(it.msLeft) },
        price = when {
            !canBuy -> null
            price is ProPrice.Unavailable -> PRO_UNAVAILABLE
            known != null -> "$known · one payment · yours for good"
            else -> PRO_PRICE_LOADING
        },
        state = when {
            owned -> PRO_OWNED
            pending -> PRO_PENDING
            else -> null
        },
        getPro = canBuy,
        ctaLabel = if (known != null) "$GET_PRO for $known" else GET_PRO,
        getProEnabled = canBuy && price !is ProPrice.Unavailable,
        noSubscription = canBuy && known != null,
        // P27.7 (S4): the trial-end sheet offers Restore purchase too, for someone who bought on another phone.
        restore = !owned,
        otherWays = !owned,
        close = when {
            owned -> PRO_DONE
            reason is ProReason.Ready -> PRO_GOT_IT
            reason is ProReason.TrialEnded -> PRO_NOT_NOW
            else -> null
        },
        closePrimary = !owned && reason is ProReason.Ready,
        footer = NEVER_LOCKED,
    )
}

/**
 * The one Pro paywall, opened from every gate (P26.3). The store is connected for as long as it is open, and the
 * price is Play's, shown only here (rule 3). A window of the app, so it inherits FLAG_SECURE. [onDismiss] runs on a
 * swipe, Back and its closing button.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun ProSheet(reason: ProReason, onDismiss: () -> Unit) {
    val pro = LocalPro.current
    val view = proView()
    DisposableEffect(pro) {
        pro?.open()
        onDispose { pro?.close() }
    }
    val content = proSheetContent(reason, view, pro?.price ?: ProPrice.Unavailable)
    val scheme = MaterialTheme.colorScheme
    var otherWays by remember { mutableStateOf(false) }
    if (otherWays) OtherWaysSheet { otherWays = false }
    VaultSheet(onDismiss = onDismiss) {
        // P32.7 (Owner): one page with no scroll on a phone at normal text, so the price, Restore purchase and
        // Get Pro for free show at once: the cat sits beside the title, the price is a line, the table is tighter.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).background(Brand.Gradient, CircleShape), contentAlignment = Alignment.Center) {
                Cat(CatPose.Sitting(), Modifier.size(28.dp))
            }
            Text(
                PRO_TITLE,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(start = 10.dp).semantics { heading() },
            )
        }
        Text(
            content.subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
        Spacer(Modifier.height(10.dp))
        ProTable(content.rows, content.highlight)
        Spacer(Modifier.height(10.dp))
        content.state?.let {
            NoticeCard(it, tone = if (it == PRO_OWNED) Tone.OK else Tone.INFO)
            Spacer(Modifier.height(10.dp))
        }
        content.price?.let {
            Text(
                it,
                style = if (pro?.price is ProPrice.Known) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            if (content.noSubscription) {
                Text(
                    NO_SUBSCRIPTION,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(8.dp))
        }
        val buy = {
            if (reason is ProReason.TrialEnded) pro?.trialEndSeen()
            pro?.buy()
            Unit
        }
        if (content.closePrimary && content.close != null) {
            PrimaryAction(content.close, onDismiss)
            if (content.getPro) QuietAction(content.ctaLabel, buy, Modifier.fillMaxWidth(), enabled = content.getProEnabled)
        } else {
            if (content.getPro) PrimaryAction(content.ctaLabel, buy, enabled = content.getProEnabled)
            content.close?.let { QuietAction(it, onDismiss, Modifier.fillMaxWidth()) }
        }
        content.trial?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
        }
        content.footer?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
        }
        pro?.message?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
        }
        // L15: Restore is a small link here, not a button as big as Get Pro; C1: the offer is one more link.
        androidx.compose.foundation.layout.FlowRow(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        ) {
            if (content.restore) VaultTextButton(onClick = { pro?.restore() }) { Text(RESTORE_PURCHASE) }
            if (content.otherWays) VaultTextButton(onClick = { otherWays = true }) { Text(PRO_FOR_FREE) }
        }
    }
}

/** The Free vs Pro table: two narrow columns; the row a gate asked for is marked and bold (P26.3, H1). */
@Composable
private fun ProTable(rows: List<ProRow>, highlight: ProBenefit?) {
    val scheme = MaterialTheme.colorScheme
    // P26.10 (B1): the Pro column grows with the font, so "Unlimited" never splits mid-word at large text.
    val grow = (LocalDensity.current.fontScale - 1f).coerceIn(0f, 1f)
    val freeW = (64f + 10f * grow).dp
    val proW = (84f + 64f * grow).dp
    // P26.11 (B11): from 1.5× text the widened columns would squeeze the names ("Disgui / sed"), so each row stacks.
    val stacked = LocalDensity.current.fontScale >= 1.5f
    Surface(color = scheme.surfaceContainer, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 6.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                Text("Free", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.width(freeW))
                Text("Pro", style = MaterialTheme.typography.labelMedium, color = scheme.primary, textAlign = TextAlign.Center, modifier = Modifier.width(proW))
            }
            for (row in rows) {
                val marked = highlight != null && row.benefit == highlight
                val rowModifier = Modifier
                    .fillMaxWidth()
                    .background(if (marked) scheme.primary.copy(alpha = 0.12f) else Color.Transparent)
                    .semantics(mergeDescendants = true) { }
                    .padding(horizontal = 14.dp, vertical = 3.dp)
                val label = @Composable { modifier: Modifier ->
                    Text(
                        row.label,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (marked) FontWeight.SemiBold else null,
                        modifier = modifier,
                    )
                }
                if (stacked) {
                    // P26.11 (B11): at large text the name gets the full width, and its two cells sit under it.
                    Column(rowModifier) {
                        label(Modifier.fillMaxWidth())
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                            TableCell(row.free, scheme.onSurfaceVariant, Modifier.width(freeW))
                            TableCell(row.pro, scheme.primary, Modifier.width(proW))
                        }
                    }
                } else {
                    Row(rowModifier, verticalAlignment = Alignment.CenterVertically) {
                        label(Modifier.weight(1f).padding(end = 8.dp))
                        TableCell(row.free, scheme.onSurfaceVariant, Modifier.width(freeW))
                        TableCell(row.pro, scheme.primary, Modifier.width(proW))
                    }
                }
            }
        }
    }
}

@Composable
private fun TableCell(text: String, color: Color, modifier: Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        if (text == TABLE_TICK) {
            Icon(VaultIcons.Check, contentDescription = "Yes", tint = color, modifier = Modifier.size(18.dp))
        } else {
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = color,
                textAlign = TextAlign.Center,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.semantics { if (text == TABLE_NONE) contentDescription = "No" },
            )
        }
    }
}

/**
 * "Get Pro for free" (P26.3, audit C1; named so in P32.7): the Instagram offer, behind a quiet link instead of under the buy button.
 * The address is copied, not opened: nothing leaves the app, so the vault does not lock. Cairn sends nothing.
 */
@Composable
internal fun OtherWaysSheet(onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    VaultSheet(onDismiss = onDismiss, title = PRO_FOR_FREE) {
        Text(PRO_OFFER_TEXT, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
        Text(PRO_OFFER_ADDRESS, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 14.dp, bottom = 12.dp))
        TonalAction(
            if (copied) PRO_COPIED else PRO_COPY_EMAIL,
            { clipboard.setText(AnnotatedString(PRO_OFFER_ADDRESS)); copied = true },
            icon = if (copied) VaultIcons.Check else null,
        )
        QuietAction("Close", onDismiss, Modifier.fillMaxWidth())
    }
}

/** The status now, redrawn as it changes. With no store it reads as Pro: nothing is offered. */
@Composable
internal fun proView(): ProView {
    val pro = LocalPro.current ?: return ProView(ProStatus.Pro, pending = false)
    val view by pro.view.collectAsState()
    return view
}

/**
 * The tag of a single gated row (P26.3, H2): "Trial" in the neutral tone while the trial runs (it works now), "Pro"
 * once it has ended, none with Pro. Rows are never hidden.
 */
@Composable
internal fun proTag(): String? = proTagFor(proView().status)

internal fun proTagFor(status: ProStatus): String? = when (status) {
    is ProStatus.Pro -> null
    is ProStatus.Trial -> TRIAL_TAG
    else -> PRO_TAG
}

/** The banner of a page where nearly every row is Pro (P26.3, H2): one line instead of a tag on each row. */
internal fun proBannerText(status: ProStatus): String? = when (status) {
    is ProStatus.Pro -> null
    is ProStatus.Trial -> "★ Pro features, included in your trial (" + trialLeftText(status.msLeft).removePrefix("Pro trial: ") + ")"
    else -> "★ Hide Cairn itself: disguise, decoy and duress unlock are Pro."
}

/** The banner, with Get Pro for the free plan; nothing with Pro. */
@Composable
internal fun ProBanner(modifier: Modifier = Modifier) {
    val status = proView().status
    val text = proBannerText(status) ?: return
    var getPro by remember { mutableStateOf(false) }
    if (getPro) ProSheet(ProReason.None) { getPro = false }
    NoticeCard(
        text,
        modifier = modifier,
        tone = Tone.NEUTRAL,
        icon = VaultIcons.StarFilled,
        action = if (status is ProStatus.Trial) null else ({ VaultTextButton(onClick = { getPro = true }) { Text(GET_PRO) } }),
        actionBeside = status !is ProStatus.Trial,
    )
}

/** [open] while there is something to sell: null with Pro and during the trial. */
@Composable
internal fun proUpsell(open: () -> Unit): (() -> Unit)? = open.takeUnless { proView().status.hasPro }

/** The kinds each tab's counter reads (plan §4.2). */
internal val PHOTO_COUNTERS = listOf(LimitKind.PHOTOS, LimitKind.VIDEOS)
internal val FILE_COUNTERS = listOf(LimitKind.FILES)

/** "92 of 100 photos · 9 of 10 videos", or null: nothing near a limit, Pro or the trial. Read again when [changes] does. */
@Composable
internal fun proCounter(allowance: ItemAllowance?, kinds: List<LimitKind>, changes: Any?): String? {
    val status = proView().status
    return remember(allowance, changes, status.hasPro) {
        allowance?.nearLimit(kinds)?.joinToString(" · ")?.ifEmpty { null }
    }
}

/** "92 of 100 photos" becomes "92 of 100 free photos used" (P26.3, upsell #8). */
internal fun limitCardText(counter: String): String =
    counter.split(" · ").joinToString(" · ") { it.replace(Regex("^(\\d+ of \\d+) (\\w+)$"), "$1 free $2 used") }

/**
 * The counter card on Photos and Files past 80 % of a free limit (P26.3, #8). Its ✕ hides it until the vault locks
 * ([onDismiss] flips a state the screen holds), never longer: nothing is stored.
 */
@Composable
internal fun ProCounterCard(counter: String, onGetPro: (() -> Unit)?, modifier: Modifier = Modifier, onDismiss: (() -> Unit)? = null) {
    NoticeCard(
        limitCardText(counter),
        tone = Tone.NEUTRAL,
        modifier = modifier,
        onDismiss = onDismiss,
        action = onGetPro?.let { open -> { VaultTextButton(onClick = open) { Text(GO_UNLIMITED) } } },
        actionBeside = true,
    )
}

/** Get Pro under an import's summary that the free limit cut short; null otherwise. */
internal fun getProAction(import: ImportModel, onGetPro: (() -> Unit)?): (@Composable () -> Unit)? {
    if (onGetPro == null || import.overLimit.isEmpty()) return null
    return { VaultTextButton(onClick = onGetPro) { Text(GET_PRO) } }
}

/** "Pro trial: 2 days left" (plan §6.3), counting a started day as a day. */
internal fun trialLeftText(msLeft: Long): String {
    val days = ((msLeft + ProRules.DAY_MS - 1) / ProRules.DAY_MS).coerceAtLeast(1)
    return "Pro trial: " + (if (days == 1L) "1 day left" else "$days days left")
}

/** P31.10: the pill beside the Photos title, with the trial's days counted as [trialLeftText] counts them; none with Pro. */
internal fun proPillText(status: ProStatus): String? = when (status) {
    is ProStatus.Pro -> null
    is ProStatus.Trial -> "★ Pro · " + trialDays(status.msLeft)
    else -> "★ Pro"
}

/** What a screen reader says for [proPillText]. */
internal fun proPillDescription(status: ProStatus): String =
    if (status is ProStatus.Trial) "Pro, ${trialDays(status.msLeft)} left" else "Pro"

/** "7 days", "1 day": a started day counts as a day. */
private fun trialDays(msLeft: Long): String {
    val days = ((msLeft + ProRules.DAY_MS - 1) / ProRules.DAY_MS).coerceAtLeast(1)
    return if (days == 1L) "1 day" else "$days days"
}

/** The Pro row's lines. A payment on its way is said during the trial too. */
internal fun proRowDetail(view: ProView): String {
    val status = view.status
    if (status is ProStatus.Pro) return PRO_OWNED
    val trial = (status as? ProStatus.Trial)?.let { trialLeftText(it.msLeft) }
    val pending = PRO_PENDING.takeIf { view.pending }
    return listOfNotNull(trial, pending).joinToString("\n").ifEmpty { PRO_FREE }
}

/** The slim Pro row's value (P26.3, upsell A): the trial's countdown, "Get Pro", or "Yours for good". */
internal fun proRowValue(view: ProView): String = when {
    view.status is ProStatus.Pro -> "Yours for good"
    view.pending -> "Payment pending"
    view.status is ProStatus.Trial -> trialLeftText((view.status as ProStatus.Trial).msLeft).replace("Pro trial: ", "Trial: ")
    else -> GET_PRO
}

/**
 * The "Cairn Pro" row of the Vault tab (P26.3, #3, L15): one slim row with its status as the value; it opens the
 * paywall, where Restore purchase is a small link. [onGetPro] opens it.
 */
@Composable
internal fun ProCard(pro: ProPaywall, onGetPro: () -> Unit, modifier: Modifier = Modifier) {
    val view = proView()
    DisposableEffect(pro) { onDispose { pro.clearMessage() } }
    Group(modifier) {
        ListRow(
            title = PRO_TITLE,
            icon = VaultIcons.StarFilled,
            tone = Tone.INFO,
            value = proRowValue(view),
            end = RowEnd.Chevron,
            onClick = onGetPro,
        )
    }
}
