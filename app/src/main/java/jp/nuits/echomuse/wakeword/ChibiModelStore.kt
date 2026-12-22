package jp.nuits.echomuse.wakeword

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * The chibi-asr model as a file the native library can map. The APK carries it when it was present at build
 * time (see `app/build.gradle.kts`); a file already in place is used even if the APK has none.
 */
object ChibiModelStore {
    const val MODEL_NAME = "chibi-asr-int4.gguf"
    private const val TAG = "ChibiWakeWord"

    /** The model file, unpacked first if necessary; null when there is none or it cannot be unpacked. */
    fun prepare(context: Context): File? {
        val assets = context.assets
        val target = File(File(context.filesDir, "musegadget"), MODEL_NAME)
        // Stored uncompressed in the APK, so the descriptor knows its size.
        val bundledSize = try {
            assets.openFd(MODEL_NAME).use { it.length }
        } catch (_: FileNotFoundException) {
            null
        }
        return try {
            val startedAt = System.nanoTime()
            val before = target.lastModified()
            val file = ensure(target, bundledSize) { assets.open(MODEL_NAME) }
            when {
                file == null -> Log.w(TAG, "No $MODEL_NAME in the APK or in ${target.parent}")
                file.lastModified() != before ->
                    Log.i(TAG, "Extracted $file (${file.length()} bytes) in ${(System.nanoTime() - startedAt) / 1_000_000} ms")
                else -> Log.i(TAG, "Using $file (${file.length()} bytes)")
            }
            file
        } catch (e: IOException) {
            Log.e(TAG, "Could not extract $MODEL_NAME", e)
            null
        }
    }

    /**
     * Makes [target] a complete copy of the bundled model unless its size already is [bundledSize]. The file is
     * only ever replaced by a rename: a running engine keeps the old one mapped.
     */
    internal fun ensure(target: File, bundledSize: Long?, open: () -> InputStream): File? {
        val present = if (target.isFile) target.length() else 0L
        if (bundledSize == null) return target.takeIf { present > 0L }
        if (present == bundledSize) return target

        val dir = target.absoluteFile.parentFile ?: throw IOException("$target has no folder")
        dir.mkdirs()
        val tmp = File(dir, ".${target.name}.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                open().use { it.copyTo(out, 256 * 1024) }
                out.fd.sync()
            }
            if (tmp.length() != bundledSize) throw IOException("${tmp.length()} of $bundledSize bytes unpacked")
            if (!tmp.renameTo(target)) throw IOException("Could not rename $tmp to $target")
        } finally {
            tmp.delete()
        }
        return target
    }
}
