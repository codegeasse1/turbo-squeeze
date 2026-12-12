package com.turbosqueeze.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

/** Saves a finished video into the public Movies/TurboSqueeze gallery. Blocking: call on IO. */
object GallerySaver {

    fun save(ctx: Context, f: File, mime: String): String? {
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/TurboSqueeze")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val collection = MediaStore.Video.Media
                    .getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val uri = ctx.contentResolver.insert(collection, values) ?: return null
                ctx.contentResolver.openOutputStream(uri)?.use { out ->
                    f.inputStream().use { inp ->
                        val buffer = ByteArray(1024 * 1024)
                        while (true) {
                            val n = inp.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                        }
                    }
                }
                val done = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                ctx.contentResolver.update(uri, done, null, null)
                uri.toString()
            } else {
                @Suppress("DEPRECATION")
                val movies = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
                val dir = File(movies, "TurboSqueeze").apply { mkdirs() }
                val dest = File(dir, f.name)
                f.copyTo(dest, overwrite = true)
                ctx.sendBroadcast(Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, Uri.fromFile(dest)))
                dest.absolutePath
            }
        } catch (_: Exception) {
            null
        }
    }
}
