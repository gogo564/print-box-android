package com.gogo564.printbox

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.security.MessageDigest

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

    /// 老版 Office 二进制格式，服务端多半转不了，需要引导用户自己转 PDF
    fun isLegacyOffice(name: String, mime: String): Boolean {
        val n = name.lowercase()
        return n.endsWith(".doc") || n.endsWith(".xls") || n.endsWith(".ppt") ||
                mime.equals("application/msword", true) ||
                mime.equals("application/vnd.ms-excel", true) ||
                mime.equals("application/vnd.ms-powerpoint", true)
    }

    // ---------------- 转换结果本地缓存 ----------------

    private fun sha1(text: String): String {
        val md = MessageDigest.getInstance("SHA-1")
        val d = md.digest(text.toByteArray())
        val sb = StringBuilder()
        for (b in d) sb.append(String.format("%02x", b))
        return sb.toString()
    }

    /// 同一个来源文件（uri + 名字 + 大小）算出固定的缓存键
    fun cacheKey(uri: Uri?, name: String, size: Int): String =
        sha1("${uri?.toString() ?: name}|$name|$size")

    private fun cacheDir(ctx: Context): File = File(ctx.cacheDir, "conv").apply { mkdirs() }

    fun readCache(ctx: Context, key: String): ByteArray? {
        val f = File(cacheDir(ctx), "$key.pdf")
        if (!f.isFile || f.length() <= 0L) return null
        return try {
            f.readBytes()
        } catch (e: Exception) {
            null
        }
    }

    fun writeCache(ctx: Context, key: String, bytes: ByteArray) {
        try {
            File(cacheDir(ctx), "$key.pdf").writeBytes(bytes)
        } catch (_: Exception) {
        }
        pruneCache(ctx)
    }

    private fun pruneCache(ctx: Context, maxBytes: Long = 64L * 1024 * 1024) {
        try {
            val dir = cacheDir(ctx)
            val list = dir.listFiles() ?: return
            var total = 0L
            for (f in list) total += f.length()
            if (total <= maxBytes) return
            for (f in list.sortedBy { it.lastModified() }) {
                if (total <= maxBytes) break
                val len = f.length()
                if (f.delete()) total -= len
            }
        } catch (_: Exception) {
        }
    }
}
