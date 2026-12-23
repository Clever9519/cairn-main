package app.fl.fakeplay

import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.pro.FakeProClock
import com.cairnlabs.core.pro.PlayAnswer
import com.cairnlabs.core.pro.PlayPurchases
import com.cairnlabs.core.pro.PlayStatus
import com.cairnlabs.core.pro.ProModel
import com.cairnlabs.core.pro.ProRules
import com.cairnlabs.core.pro.ProStatus
import com.cairnlabs.core.pro.ProStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P11.4: the debug build's pretend Play, driven as the phone checks drive it (by its text file), with the real
 * [PlayPurchases] and [ProModel] above it.
 */
class FakePlayLinkTest {

    private var file = ""
    private val posted = mutableListOf<() -> Unit>()
    private var screenBack: (() -> Unit)? = null
    private var screenOpens = true
    private var graces = 0
    private var released = 0
    private var limit: (() -> Unit)? = null
    private val log = mutableListOf<String>()

    private val link = FakePlayLink(
        read = { file },
        write = { file = it },
        post = { posted += it },
        openScreen = { back -> screenBack = back; screenOpens },
        log = { log += it },
    )

    private val store = PlayPurchases(
        link = link,
        main = { it() },
        deliver = { it() },
        hash = { ByteArray(32) { 1 } },
        beginGrace = { graces++; { released++ } },
        schedule = { _, task -> limit = task; { limit = null } },
    )

    private val clock = FakeProClock()
    private val model = ProModel(ProStore(MemoryFileSystem()), clock, store)

    /** The main thread: everything posted, and what that posts. */
    private fun run() {
        while (posted.isNotEmpty()) posted.removeAt(0)()
    }

    private fun trialOver() {
        model.startTrial()
        clock.pass(ProRules.TRIAL_MS)
        model.checkpoint()
    }

    private fun buy() {
        model.buy()
        run()
    }

    private fun check() {
        model.restorePurchases()
        run()
    }

    private fun config() = FakePlayLink.FakePlayConfig.parse(file)

    private fun price(): String? {
        var got: String? = "unread"
        model.openPaywall { got = it }
        run()
        model.closePaywall()
        return got
    }

    @Test
    fun theDefaultIsAPlayThatSellsAndOwnsNothing() {
        trialOver()
        assertEquals(FakePlayLink.PRICE, price())
        check()
        assertEquals(ProStatus.Free, model.status.value)
        assertEquals("close", log.last(), "connected only while there is something to do")
    }

    @Test
    fun buyingGivesProAndIsAcknowledged() {
        trialOver()
        buy()
        assertEquals(ProStatus.Pro, model.status.value)
        assertTrue(config().acknowledged)
        assertEquals(1, graces)
        assertEquals(1, released)
        check()
        assertEquals(ProStatus.Pro, model.status.value)
        assertEquals(1, log.count { it == "acknowledge" })
    }

    @Test
    fun aPendingPurchaseCompletesWhenTheAccountSaysOwned() {
        trialOver()
        file = "buy=pending"
        buy()
        assertEquals(ProStatus.Pending, model.status.value)
        assertTrue(log.none { it == "acknowledge" })
        file = "account=owned"
        check()
        assertEquals(ProStatus.Pro, model.status.value)
        assertTrue(config().acknowledged)
    }

    @Test
    fun cancelChangesNothing() {
        trialOver()
        file = "buy=cancel"
        buy()
        assertEquals(ProStatus.Free, model.status.value)
        assertEquals(1, released)
        assertNull(limit)
    }

    @Test
    fun aRefundTakesProAtTheNextCheck() {
        trialOver()
        buy()
        file = "account=none"
        assertEquals(ProStatus.Pro, model.status.value)
        check()
        assertEquals(ProStatus.Free, model.status.value)
    }

    @Test
    fun withoutPlayThereIsNoPriceAndNothingIsTakenAway() {
        trialOver()
        buy()
        file = "play=off"
        assertNull(price())
        check()
        buy()
        assertEquals(ProStatus.Pro, model.status.value)
        assertEquals(1, graces, "no screen, so no grace")
    }

    @Test
    fun anAccountThatOwnsProRestoresIt() {
        trialOver()
        file = "account=owned"
        var answer: PlayAnswer? = null
        model.restorePurchases { answer = it }
        run()
        assertEquals(PlayStatus.OWNED, (answer as PlayAnswer.Ok).status)
        assertEquals(ProStatus.Pro, model.status.value)
    }

    @Test
    fun buyingWhatIsAlreadyOwnedGivesPro() {
        trialOver()
        file = "account=owned"
        buy()
        assertEquals(ProStatus.Pro, model.status.value)
    }

    @Test
    fun theOtherScreenHoldsTheGraceUntilTheAppIsBack() {
        trialOver()
        file = "screen=settings"
        buy()
        assertEquals(1, graces)
        assertEquals(0, released)
        assertEquals(ProStatus.Free, model.status.value)
        screenBack!!()
        run()
        assertEquals(1, released)
        assertEquals(ProStatus.Pro, model.status.value)
    }

    @Test
    fun aReturnPastTheLimitIsPickedUpAtTheNextCheck() {
        trialOver()
        file = "screen=settings"
        buy()
        limit!!()
        run()
        assertEquals(1, released)
        screenBack!!()
        run()
        assertEquals(ProStatus.Free, model.status.value, "the connection that waited is closed")
        assertEquals(FakePlayLink.Account.OWNED, config().account, "the money went all the same")
        check()
        assertEquals(ProStatus.Pro, model.status.value)
    }

    @Test
    fun aScreenThatDoesNotOpenReleasesTheGrace() {
        trialOver()
        file = "screen=settings"
        screenOpens = false
        buy()
        assertEquals(1, released)
        assertEquals(ProStatus.Free, model.status.value)
    }

    @Test
    fun theFileReadsLineByLineAndSurvivesRewriting() {
        val parsed = FakePlayLink.FakePlayConfig.parse(" play = off \r\nbuy=pending\naccount=owned\nscreen=settings\nack=true\nnoise\nbuy2=x")
        assertEquals(FakePlayLink.FakePlayConfig(false, FakePlayLink.Buy.PENDING, FakePlayLink.Account.OWNED, true, true), parsed)
        assertEquals(parsed, FakePlayLink.FakePlayConfig.parse(parsed.text()))
        assertEquals(FakePlayLink.FakePlayConfig(), FakePlayLink.FakePlayConfig.parse("play=maybe\nbuy=?\n"))
    }
}
