package com.cairnlabs.core.smart

import android.content.Context
import java.io.File

/**
 * Where Smart features' model files live on Android: the app's own `noBackupFilesDir/models`, so ONNX Runtime maps
 * each from a path instead of taking it whole into the Java heap. That folder is not the vault's (`filesDir`), is never
 * backed up, and holds only the app's own models, the same for everyone: nothing of the owner's. Since 2026-12-25 the
 * files are downloaded once, when the owner turns a feature on ([ModelDownloader], Owner's decision), and nothing is
 * copied from the app. A file is opened only once its SHA-256 matches, checked once in each process ([ModelCopies]).
 */
object ModelFiles {
    const val FOLDER = "models"

    fun dir(context: Context) = File(context.applicationContext.noBackupFilesDir, FOLDER)

    /** [file]'s path once its hash matches, or null when it is not downloaded (or did not match and was deleted). Worker thread. */
    fun path(context: Context, file: ModelFile): String? = ModelCopies.path(dir(context), file)

    /** One model file, for a session: [open] makes it from the checked path; a failure has the file hashed again. */
    class Copy(context: Context, private val file: ModelFile) {
        private val dir = dir(context)

        fun <T> open(create: (String) -> T): T = ModelCopies.open(dir, file, create)
    }

    fun copy(context: Context, file: ModelFile) = Copy(context, file)
}
