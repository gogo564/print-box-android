package com.gogo564.printbox

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.IOException

object Files {

    fun displayName(ctx: Context, uri: Uri): String {
        if (uri.scheme == "file") return uri.lastPathSegment ?: "file"
        var name: String? = null
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) name = c.getString(idx)
                }
            }
        } catch (_: Exception) {
        }
        return name ?: uri.lastPathSegment ?: "file"
    }

    fun mimeType(ctx: Context, uri: Uri): String {
        try {
            ctx.contentResolver.getType(uri)?.let { if (it.isNotEmpty()) return it }
        } catch (_: Exception) {
        }
        val n = displayName(ctx, uri).lowercase()
        return when {
            n.endsWith(".pdf") -> "application/pdf"
            n.endsWith(".jpg") || n.endsWith(".jpeg") -> "image/jpeg"
            n.endsWith(".png") -> "image/png"
            n.endsWith(".doc") -> "application/msword"
            n.endsWith(".docx") -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            n.endsWith(".xls") -> "application/vnd.ms-excel"
            n.endsWith(".xlsx") -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            n.endsWith(".ppt") -> "application/vnd.ms-powerpoint"
            n.endsWith(".pptx") -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            n.endsWith(".txt") -> "text/plain"
            else -> "application/octet-stream"
        }
    }

    fun readAll(ctx: Context, uri: Uri): ByteArray {
        ctx.contentResolver.openInputStream(uri)?.use { return it.readBytes() }
        throw IOException("无法读取该文件")
    }

    fun isPdf(name: String, mime: String): Boolean =
        mime.equals("application/pdf", true) || name.lowercase().endsWith(".pdf")

    fun asPdfName(name: String): String {
        val base = name.substringBeforeLast('.', name)
        return "$base.pdf"
    }
}
