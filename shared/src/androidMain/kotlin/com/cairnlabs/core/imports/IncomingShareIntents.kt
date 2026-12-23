package com.cairnlabs.core.imports

import android.content.Intent
import android.net.Uri
import android.os.Build

/**
 * Reads another app's share (P9.2): the URIs of an `ACTION_SEND` or
 * `ACTION_SEND_MULTIPLE`, from `EXTRA_STREAM` or, for apps that put them only
 * there, the `ClipData`. Keeps only `content://` URIs of other apps
 * ([IncomingShare.accepts]), each once. Anything malformed is ignored.
 * [isTextOnly] tells apart a share of only text or a link (P16.5 final
 * review), which reaches the vault since share-in takes any type.
 */
object IncomingShareIntents {

    fun urisOf(intent: Intent, packageName: String): List<Uri> {
        val sent: List<Uri> = runCatching {
            when (intent.action) {
                Intent.ACTION_SEND -> listOfNotNull(single(intent))
                Intent.ACTION_SEND_MULTIPLE -> multiple(intent)
                else -> return emptyList()
            }
        }.getOrDefault(emptyList())
        val uris = sent.ifEmpty {
            runCatching { intent.clipData?.let { clip -> (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } } }.getOrNull().orEmpty()
        }
        val own = setOf("$packageName.capture", "$packageName.share")
        return uris.distinct().filter { IncomingShare.accepts(it.scheme, it.authority, own) }
    }

    /**
     * A share with text (`EXTRA_TEXT`, `EXTRA_HTML_TEXT` or text in its
     * `ClipData`) and no stream at all: nothing the vault can save. A share
     * with a stream, even one the vault refuses, is not.
     */
    fun isTextOnly(intent: Intent, packageName: String): Boolean = runCatching {
        if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return false
        if (urisOf(intent, packageName).isNotEmpty()) return false
        val streams = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(single(intent))
            else -> multiple(intent)
        }
        val clip = intent.clipData
        val clipUris = clip?.let { c -> (0 until c.itemCount).mapNotNull { c.getItemAt(it).uri } }.orEmpty()
        if (streams.isNotEmpty() || clipUris.isNotEmpty() || intent.hasExtra(Intent.EXTRA_STREAM)) return false
        val clipText = clip?.let { c -> (0 until c.itemCount).any { !c.getItemAt(it).text.isNullOrEmpty() || !c.getItemAt(it).htmlText.isNullOrEmpty() } } ?: false
        !intent.getCharSequenceExtra(Intent.EXTRA_TEXT).isNullOrEmpty() ||
            !intent.getStringExtra(Intent.EXTRA_HTML_TEXT).isNullOrEmpty() ||
            clipText
    }.getOrDefault(false)

    private fun single(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
        }

    private fun multiple(intent: Intent): List<Uri> =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty().filterNotNull()
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra<android.os.Parcelable>(Intent.EXTRA_STREAM).orEmpty().filterIsInstance<Uri>()
        }
}
