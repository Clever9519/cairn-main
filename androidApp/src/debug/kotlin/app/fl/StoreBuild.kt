package app.fl

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import app.fl.fakeplay.FakePlayLink
import com.cairnlabs.core.pro.BillingLinkFactory
import java.io.File

/**
 * The debug build's store: a pretend Google Play (P11.4), driven by `app_fakeplay/config` in the app's private
 * folder, which only `adb shell run-as` can write (docs/TEST_PLAN.md "The fake store"). The release build has its
 * own copy of this function that returns null, and a build check refuses a release that holds the fake.
 */
internal fun billingLinkFactory(app: Application): BillingLinkFactory? = { context, activity ->
    val file = File(context.getDir("fakeplay", Context.MODE_PRIVATE), "config")
    val handler = Handler(Looper.getMainLooper())
    FakePlayLink(
        read = { runCatching { file.readText() }.getOrDefault("") },
        write = { text -> runCatching { file.writeText(text) } },
        post = { task -> handler.post(task) },
        openScreen = { onBack -> openOtherScreen(app, activity(), onBack) },
        log = { Log.i("FakePlay", it) },
    )
}

/** Another app's screen (the phone's date settings) stands for Play's purchase screen; Back returns. */
private fun openOtherScreen(app: Application, from: Activity?, onBack: () -> Unit): Boolean {
    if (from == null) return false
    val callbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) {
            app.unregisterActivityLifecycleCallbacks(this)
            onBack()
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
        override fun onActivityStarted(activity: Activity) {}
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }
    app.registerActivityLifecycleCallbacks(callbacks)
    return runCatching { from.startActivity(Intent(Settings.ACTION_DATE_SETTINGS)) }
        .onFailure { app.unregisterActivityLifecycleCallbacks(callbacks) }
        .isSuccess
}
