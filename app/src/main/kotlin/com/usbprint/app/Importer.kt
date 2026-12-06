package com.usbprint.app

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.util.UUID

/** Copies picked or shared files into private storage and turns them into one entry per page. */
class Importer(private val ctx: Context) {
    class Result(val entries: List<PageEntry>, val errors: List<String>)

    private val inbox = File(ctx.cacheDir, "inbox").apply { mkdirs() }

    init { // clear files left over from earlier sessions
        inbox.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 24 * 3600_000L }?.forEach { it.delete() }
    }

    fun displayName(uri: Uri): String = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment ?: "file"

    fun import(uris: List<Uri>): Result {
        val entries = ArrayList<PageEntry>()
        val errors = ArrayList<String>()
        for (uri in uris) {
            val name = displayName(uri)
            try {
                val type = ctx.contentResolver.getType(uri).orEmpty()
                val lower = name.lowercase()
                val isPdf = type == "application/pdf" || lower.endsWith(".pdf")
                val isImg = type.startsWith("image/") || Regex(".*\\.(jpe?g|png|webp|bmp|gif)$").matches(lower)
                if (!isPdf && !isImg) { errors += "$name: only PDF files and photos are supported"; continue }

                val f = File(inbox, "${UUID.randomUUID()}.${if (isPdf) "pdf" else "img"}")
                (ctx.contentResolver.openInputStream(uri) ?: throw IllegalStateException("cannot read the file")).use { i -> f.outputStream().use { i.copyTo(it) } }

                if (isPdf) {
                    val pages = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { fd -> PdfRenderer(fd).use { it.pageCount } }
                    if (pages == 0) { errors += "$name: the PDF has no pages"; f.delete(); continue }
                    val src = Source(f, true, name)
                    for (p in 0 until pages) entries += PageEntry(UUID.randomUUID().toString(), src, p, if (pages > 1) "$name · page ${p + 1}" else name)
                } else {
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(f.absolutePath, o)
                    if (o.outWidth <= 0) { errors += "$name: cannot read this image"; f.delete(); continue }
                    val rot = when (runCatching { ExifInterface(f.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)) {
                        6 -> 90; 3 -> 180; 8 -> 270; else -> 0
                    }
                    entries += PageEntry(UUID.randomUUID().toString(), Source(f, false, name, rot), 0, name)
                }
            } catch (e: Exception) { errors += "$name: ${e.message}" }
        }
        return Result(entries, errors)
    }
}
