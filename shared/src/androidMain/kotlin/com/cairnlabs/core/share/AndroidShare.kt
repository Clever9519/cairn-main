package com.cairnlabs.core.share

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.VaultPaths
import com.cairnlabs.core.files.outgoingMime
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.media.AndroidThumbnails
import com.cairnlabs.core.media.NotCleanedException
import com.cairnlabs.core.session.GraceKind
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer

/**
 * [ShareLauncher] on Android: `ACTION_SEND` (one copy) or
 * `ACTION_SEND_MULTIPLE`, and `ACTION_VIEW` for one file opened in another app
 * (P16.5), each inside the system chooser. [start] is `Main`'s
 * activity-result launcher while the Activity exists; its result comes to
 * [onResult]. When each is over is [LaunchWatch]'s call: the share sheet at
 * its result; a view at its result if the chooser reported no app chosen,
 * otherwise when the vault is back on screen after leaving it (the host
 * passes on [onAppStopped] and [onAppStarted]), or after 60 s.
 * [beginGrace] takes rule 5's grace of that kind and returns its release;
 * [schedule] runs a task later on the main thread and returns its cancel.
 */
class AndroidShareLauncher(
    context: Context,
    private val start: () -> ((Intent) -> Unit)?,
    beginGrace: (GraceKind) -> (() -> Unit),
    schedule: (delayMs: Long, task: () -> Unit) -> (() -> Unit),
) : ShareLauncher {

    private val appContext = context.applicationContext
    private val watch = LaunchWatch(beginGrace, schedule)

    /** The current view's own number, so a chooser's report counts only for the view it was opened for. */
    private var currentView = 0L

    override fun launch(files: List<SharedFile>, onReturned: () -> Unit): Boolean {
        val launch = start() ?: return false
        val uris = files.map { FileProvider.getUriForFile(appContext, authority(appContext), File(appContext.filesDir, it.path)) }
        val intent = intentFor(uris, files.map { it.mimeType })
        if (!watch.begin(GraceKind.SHARE_SHEET, onReturned = onReturned)) return false
        return try {
            launch(chooserFor(intent))
            true
        } catch (e: Exception) {
            // Neither the callback nor the grace may stick.
            watch.failed()
            revokeAll()
            false
        }
    }

    /**
     * `ACTION_VIEW` with a read-only grant to [file]'s copy (P16.5), always
     * inside the system chooser, under rule 5's open-in-app grace. The
     * chooser says itself when no app opens the type; only a chooser that
     * cannot start at all is [ViewStart.NO_APP]. The activity result is the
     * end only when the chooser reported no app chosen: see [LaunchWatch].
     *
     * The chooser reports the app chosen through an `IntentSender`
     * (`EXTRA_CHOSEN_COMPONENT`) to a broadcast receiver registered here for
     * this one view, not exported, and unregistered when the view ends or the
     * vault locks. Its `PendingIntent` names this app's package, and is mutable
     * only so the chooser can add the component it reports. It carries a
     * random number for this view that no other app can read, and a report
     * without it is ignored: before Android 13 a runtime receiver cannot be
     * marked not exported.
     */
    override fun view(file: SharedFile, onReturned: () -> Unit): ViewStart {
        val launch = start() ?: return ViewStart.FAILED
        val uri = FileProvider.getUriForFile(appContext, authority(appContext), File(appContext.filesDir, file.path))
        val view = ViewId.next()
        currentView = view
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (view == currentView && intent?.getLongExtra(EXTRA_VIEW, 0L) == view) watch.onChosen()
            }
        }
        val filter = IntentFilter(chosenAction(appContext))
        val registered = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                // No such flag before Android 13; the number above is the check instead.
                appContext.registerReceiver(receiver, filter)
            }
        }.isSuccess
        val unregister: () -> Unit = { if (registered) runCatching<Unit> { appContext.unregisterReceiver(receiver) } }
        val chooser = chooserFor(viewIntentFor(uri, file.mimeType), chosenSender(appContext, view))
        if (!watch.begin(GraceKind.OPEN_IN_APP, onEnd = { unregister() }, onReturned = onReturned)) {
            unregister()
            return ViewStart.BUSY
        }
        return try {
            launch(chooser)
            ViewStart.OPENED
        } catch (e: Exception) {
            watch.failed()
            revokeAll()
            if (e is ActivityNotFoundException) ViewStart.NO_APP else ViewStart.FAILED
        }
    }

    /** `Main`'s result: the share sheet is over, and so is a view no app was chosen for; a chosen viewer may not be. Main thread. */
    fun onResult() = watch.onResult()

    /** The vault's app left the foreground. Main thread. */
    fun onAppStopped() = watch.onAppStopped()

    /** The vault's app is in the foreground again. Main thread. */
    fun onAppStarted() = watch.onAppStarted()

    /** The vault locked: no copy may be read any more, and nothing is reported. */
    fun onLock() {
        watch.onLock()
        revokeAll()
    }

    override fun revokeAll() {
        runCatching { appContext.revokeUriPermission(folderUri(appContext), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    /**
     * The system chooser for [intent], without the vault itself, which takes shares since P9.2.
     * With [chosen], the chooser reports the app the owner picks through it.
     */
    private fun chooserFor(intent: Intent, chosen: IntentSender? = null): Intent {
        val chooser = if (chosen != null) Intent.createChooser(intent, null, chosen) else Intent.createChooser(intent, null)
        val own = runCatching {
            @Suppress("DEPRECATION")
            appContext.packageManager.queryIntentActivities(intent, 0)
                .filter { it.activityInfo.packageName == appContext.packageName }
                .map { android.content.ComponentName(it.activityInfo.packageName, it.activityInfo.name) }
        }.getOrDefault(emptyList())
        if (own.isNotEmpty()) chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, own.toTypedArray())
        return chooser
    }

    companion object {
        fun authority(context: Context): String = context.packageName + ".share"

        /** Which view a chooser's report is for. */
        private const val EXTRA_VIEW = "com.cairnlabs.core.share.VIEW"

        private const val REQUEST_CHOSEN = 1

        /** The action of the chooser's report, in this app's own namespace. */
        internal fun chosenAction(context: Context): String = context.packageName + ".share.CHOSEN"

        /**
         * The `IntentSender` the chooser reports the chosen app to: a broadcast to this app's
         * package only. Mutable (Android 12 and later ask for it to be said), so the chooser can
         * fill in `EXTRA_CHOSEN_COMPONENT` (and, from Android 15, `EXTRA_CHOOSER_RESULT`); the
         * package and action are fixed here. Any report counts: the receiver reads neither.
         */
        internal fun chosenSender(context: Context, view: Long): IntentSender {
            val report = Intent(chosenAction(context)).setPackage(context.packageName).putExtra(EXTRA_VIEW, view)
            val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            return PendingIntent.getBroadcast(context, REQUEST_CHOSEN, report, mutable or PendingIntent.FLAG_CANCEL_CURRENT).intentSender
        }

        /** Every URI in `share/` has this as a prefix, so revoking it revokes them all. */
        fun folderUri(context: Context): Uri =
            Uri.Builder().scheme("content").authority(authority(context)).appendPath(VaultPaths.SHARE).build()

        /**
         * One file to open (P16.5): its type normalised ([outgoingMime]: lower case, no parameters, a
         * plain `type/subtype` or `application/octet-stream`), read-only on the flags and on `ClipData`
         * as [intentFor], never a write grant.
         */
        fun viewIntentFor(uri: Uri, type: String): Intent =
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, outgoingMime(type))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .apply { clipData = ClipData.newRawUri("", uri) }

        /** Read-only grants, on the flags and on `ClipData` (which the chooser passes on to the chosen app). Types as [outgoingMime]. */
        fun intentFor(uris: List<Uri>, rawTypes: List<String>): Intent {
            val types = rawTypes.map(::outgoingMime)
            val type = when {
                types.distinct().size == 1 -> types.first()
                types.all { it.startsWith("image/") } -> "image/*"
                types.all { it.startsWith("video/") } -> "video/*"
                else -> "*/*"
            }
            val intent = if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.single())
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            }
            return intent.setType(type)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .apply {
                    clipData = ClipData.newRawUri("", uris.first()).also { clip -> uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) } }
                }
        }
    }
}

/**
 * A HEIC, HEIF or AVIF shared as a JPEG (P9.1): decoded by `ImageDecoder`,
 * which applies the orientation, and compressed at quality 95 with no EXIF.
 * Above [MAX_PIXELS] it is decoded at half size, or smaller, until it fits.
 */
object AndroidReencode {

    /** 24 megapixels: about 96 MB as a bitmap. */
    const val MAX_PIXELS = 24_000_000L

    /** The most an encoded HEIC may be to be decoded here, as for the viewer. */
    const val MAX_BYTES = 128L shl 20

    const val QUALITY = 95

    fun toJpeg(vault: UnlockedVaultV2, item: ItemV2, sink: ByteSink) {
        // §26.10.1: an AVIF is read by AndroidAvif wherever Android's decoder cannot (before Android 12).
        val avif = item.mimeType.lowercase() == "image/avif"
        if (Build.VERSION.SDK_INT < 28 && !avif) throw NotCleanedException("this phone's Android cannot convert it (Android 9 or later is needed)")
        if (item.plaintextSize > MAX_BYTES) throw NotCleanedException("it is too large to convert")
        val buffer = ByteBuffer.allocateDirect(item.plaintextSize.toInt())
        try {
            vault.openItem(item.id).use { opened ->
                opened.reader.readAll(ByteSink { bytes, offset, length -> buffer.put(bytes, offset, length) })
            }
            buffer.flip()
            val bitmap = (if (Build.VERSION.SDK_INT >= 28) decode(buffer) else null)
                ?: (if (avif) decodeAvif(buffer) else null)
                ?: throw NotCleanedException("it would not decode")
            try {
                val out = object : OutputStream() {
                    override fun write(b: Int) = sink.write(byteArrayOf(b.toByte()), 0, 1)
                    override fun write(b: ByteArray, off: Int, len: Int) = sink.write(b, off, len)
                }
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)) throw NotCleanedException("it would not convert")
            } finally {
                AndroidThumbnails.wipe(bitmap)
            }
        } finally {
            buffer.clear()
            val zeros = ByteArray(minOf(64 * 1024, buffer.capacity()).coerceAtLeast(1))
            while (buffer.hasRemaining()) buffer.put(zeros, 0, minOf(zeros.size, buffer.remaining()))
        }
    }

    /** An AVIF by avif-coder, which refuses one above its own pixel limit or of unknown size. */
    private fun decodeAvif(buffer: ByteBuffer): Bitmap? {
        val view = buffer.duplicate().apply { rewind() }
        val (w, h) = com.cairnlabs.core.media.AvifSniff.size(view.limit()) { view.get(it).toInt() and 0xFF } ?: return null
        return com.cairnlabs.core.media.AndroidAvif.decode(buffer, maxOf(w, h) / sampleFor(w, h))
    }

    /** Halves the size until it fits [MAX_PIXELS]. */
    internal fun sampleFor(width: Int, height: Int): Int {
        var sample = 1
        while (width.toLong() / sample * (height.toLong() / sample) > MAX_PIXELS) sample *= 2
        return sample
    }

    @RequiresApi(28)
    private fun decode(buffer: ByteBuffer): Bitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(buffer)) { decoder, info, _ ->
            val sample = sampleFor(info.size.width, info.size.height)
            if (sample > 1) decoder.setTargetSampleSize(sample)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
        }
    }.getOrNull()
}
