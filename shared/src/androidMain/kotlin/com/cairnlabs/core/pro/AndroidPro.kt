package com.cairnlabs.core.pro

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.io.JavaVaultFileSystem
import com.cairnlabs.core.io.OsDirectorySync
import com.cairnlabs.core.session.AndroidLockDriver
import com.cairnlabs.core.session.GraceKind
import java.util.concurrent.Executor

/** Makes the [BillingLink] of the process: Google Play unless the build gives its own (the debug build, P11.4). */
typealias BillingLinkFactory = (Context, activity: () -> Activity?) -> BillingLink

/**
 * Pro on Android (P11.1c): the one [ProModel] of the process, on the `pro` file in `noBackupFilesDir`, with Play
 * behind it. It checkpoints the trial clock at app start, at every return to the foreground, at every unlock and once
 * a minute while the vault is open, and asks Play for the purchases at every foreground (a launch is the first one)
 * and unlock. Every write of the file runs on [io]. **Main thread** except [startTrial].
 */
class AndroidPro(
    context: Context,
    private val lock: AndroidLockDriver,
    private val io: Executor,
    activity: () -> Activity?,
    billingLink: BillingLinkFactory? = null,
) {
    private val handler = Handler(Looper.getMainLooper())

    val purchases = PlayPurchases(
        link = billingLink?.invoke(context.applicationContext, activity) ?: PlayBilling(context, activity),
        main = { task -> if (Looper.myLooper() == handler.looper) task() else handler.post(task) },
        deliver = { task -> io.execute(task) },
        hash = VaultCrypto::hash,
        beginGrace = {
            val grace = lock.beginGrace(GraceKind.PLAY_PURCHASE)
            ({ grace.release() })
        },
        schedule = { ms, task ->
            val run = Runnable { task() }
            handler.postDelayed(run, ms)
            ({ handler.removeCallbacks(run) })
        },
    )

    val model = ProModel(
        store(context),
        AndroidProClock(context),
        purchases,
    )

    private val everyMinute = object : Runnable {
        override fun run() {
            if (!lock.manager.isUnlocked) return
            checkpoint()
            handler.postDelayed(this, MINUTE_MS)
        }
    }

    init {
        checkpoint()
        lock.manager.addForegroundListener {
            checkpoint()
            model.restorePurchases()
        }
        lock.manager.addLockListener { handler.removeCallbacks(everyMinute) }
    }

    /** Setup's and restore's hook (plan §3.3). They call it on their worker, so it runs there. */
    fun startTrial() = model.startTrial()

    /** Restore's hook (P28.1): the trial counts from the restored vault's first item, if it has one. */
    fun startTrialAt(anchorWall: Long?) = if (anchorWall == null) model.startTrial() else model.startTrialAt(anchorWall)

    /** Every opened vault, any area (`UnlockFlow.onVaultOpened`). */
    fun vaultOpened() {
        io.execute { model.onVaultOpened() }
        model.restorePurchases()
    }

    /** The vault is open: the clock is checkpointed once a minute until the lock. */
    fun unlocked() {
        handler.removeCallbacks(everyMinute)
        handler.postDelayed(everyMinute, MINUTE_MS)
    }

    private fun checkpoint() {
        io.execute { model.checkpoint() }
    }

    companion object {
        private const val MINUTE_MS = 60_000L

        private fun store(context: Context) =
            ProStore(JavaVaultFileSystem(context.applicationContext.noBackupFilesDir, OsDirectorySync))

        /**
         * Pro has ended, read from the `pro` file and the clocks now, nothing written (plan §6.1): for the locked
         * camera, which has no host. A trial not started has not ended. A read that fails says it has not.
         */
        fun hasEnded(context: Context): Boolean =
            runCatching { TrialClock(AndroidProClock(context)).checkpoint(store(context).read()).proEnded }.getOrDefault(false)
    }
}
