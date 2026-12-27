package com.gogo564.printbox

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/// cups-web (/api/*) 的安卓客户端。
/// 会话用 Cookie 头维护，非 GET 请求补 X-CSRF-Token；401/403 自动重登一次。
class Api(private val prefs: Prefs) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .writeTimeout(300, TimeUnit.SECONDS)
        .build()

    companion object {
        /// 用户可能只填 IP，补 http:// 与默认端口 8080
        fun normalize(raw: String): String {
            var s = raw.trim()
            if (s.isEmpty()) return ""
            if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://$s"
            while (s.endsWith("/")) s = s.substring(0, s.length - 1)
            val hostPart = s.substringAfter("://")
            if (!hostPart.contains(":")) s = "$s:8080"
            return s
        }
    }

    fun base(): String = normalize(prefs.server)

    fun hasServer(): Boolean = base().isNotEmpty()

    // ---------------- 底层 ----------------

    private fun storeCookies(headers: List<String>) {
        if (headers.isEmpty()) return
        val map = LinkedHashMap<String, String>()
        prefs.cookies.split(";").forEach { part ->
            val p = part.trim()
            val i = p.indexOf('=')
            if (i > 0) map[p.substring(0, i).trim()] = p.substring(i + 1).trim()
        }
        for (raw in headers) {
            val first = raw.substringBefore(";")
            val i = first.indexOf('=')
            if (i > 0) {
                val name = first.substring(0, i).trim()
                val value = first.substring(i + 1).trim()
                if (name.isNotEmpty()) {
                    map[name] = value
                    if (name == "csrf_token") prefs.csrf = value
                }
            }
        }
        prefs.cookies = map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun execute(path: String, method: String, body: RequestBody?, accept: String?): Pair<Int, ByteArray> {
        val b = Request.Builder().url(base() + path)
        if (prefs.cookies.isNotEmpty()) b.header("Cookie", prefs.cookies)
        if (method != "GET" && prefs.csrf.isNotEmpty()) b.header("X-CSRF-Token", prefs.csrf)
        if (accept != null) b.header("Accept", accept)
        when (method) {
            "POST" -> b.post(body ?: ByteArray(0).toRequestBody(null))
            "PUT" -> b.put(body ?: ByteArray(0).toRequestBody(null))
            else -> b.get()
        }
        client.newCall(b.build()).execute().use { resp ->
            storeCookies(resp.headers("Set-Cookie"))
            val bytes = resp.body?.bytes() ?: ByteArray(0)
            return resp.code to bytes
        }
    }

    private suspend fun call(
        path: String,
        method: String = "GET",
        body: RequestBody? = null,
        accept: String? = "application/json",
        retryAuth: Boolean = true
    ): Pair<Int, ByteArray> = withContext(Dispatchers.IO) {
        var r: Pair<Int, ByteArray> = try {
            execute(path, method, body, accept)
        } catch (e: IOException) {
            return@withContext -1 to ByteArray(0)
        }
        if ((r.first == 401 || r.first == 403) && retryAuth && path != "/api/login") {
            if (loginBlocking() == null) {
                r = try {
                    execute(path, method, body, accept)
                } catch (e: IOException) {
                    -1 to ByteArray(0)
                }
            }
        }
        r
    }

    private fun errorText(code: Int, bytes: ByteArray, fallback: String): String {
        if (code == -1) return "连不上服务器，请检查手机和打印盒子是否在同一 WiFi"
        var msg = "$fallback（HTTP $code）"
        try {
            val e = JSONObject(bytes.toString(Charsets.UTF_8)).optString("error")
            if (e.isNotEmpty()) msg = e
        } catch (_: Exception) {
        }
        return msg
    }

    // ---------------- 登录 ----------------

    private fun loginBlocking(): String? {
        if (!hasServer()) return "请先填写服务器地址"
        val json = JSONObject()
            .put("username", prefs.username.trim())
            .put("password", prefs.password)
            .toString()
        val body = json.toRequestBody("application/json".toMediaType())
        val req = Request.Builder().url(base() + "/api/login").post(body).build()
        return try {
            client.newCall(req).execute().use { resp ->
                storeCookies(resp.headers("Set-Cookie"))
                if (resp.code == 200) null
                else if (resp.code == 401) "用户名或密码不正确"
                else errorText(resp.code, resp.body?.bytes() ?: ByteArray(0), "登录失败")
            }
        } catch (e: IOException) {
            "连不上服务器：${e.message}"
        }
    }

    suspend fun login(): String? = withContext(Dispatchers.IO) { loginBlocking() }

    suspend fun sessionAlive(): Boolean {
        if (!hasServer()) return false
        val (code, _) = call("/api/session", retryAuth = false)
        return code == 200
    }

    /// 登录 + 确保选好了打印队列；返回 null 表示就绪
    suspend fun ensureLogin(): String? {
        if (!hasServer()) return "请先填写服务器地址"
        if (prefs.username.isEmpty()) return "请先在设置里填写用户名和密码"
        if (!sessionAlive()) {
            val err = login()
            if (err != null) return err
        }
        return ensurePrinter()
    }

    suspend fun ensurePrinter(): String? {
        if (prefs.printerUri.isNotEmpty()) return null
        val (err, list) = printers()
        if (err != null) return err
        val p = list.firstOrNull() ?: return "服务器上没有可用的打印机队列"
        prefs.printerUri = p.uri
        prefs.printerName = p.name
        return null
    }

    // ---------------- 打印机 / 任务 ----------------

    suspend fun printers(): Pair<String?, List<Printer>> {
        val (code, bytes) = call("/api/printers")
        if (code != 200) return errorText(code, bytes, "获取打印机失败") to emptyList()
        return try {
            val arr = JSONArray(bytes.toString(Charsets.UTF_8))
            val list = ArrayList<Printer>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                list.add(Printer(o.optString("name"), o.optString("uri")))
            }
            null to list
        } catch (e: Exception) {
            "打印机列表解析失败" to emptyList()
        }
    }

    suspend fun printerInfo(): Pair<String?, JSONObject?> {
        if (prefs.printerUri.isEmpty()) {
            val e = ensurePrinter()
            if (e != null) return e to null
        }
        val q = URLEncoder.encode(prefs.printerUri, "UTF-8")
        val (code, bytes) = call("/api/printer-info?uri=$q")
        if (code != 200) return errorText(code, bytes, "获取打印机状态失败") to null
        return try {
            null to JSONObject(bytes.toString(Charsets.UTF_8))
        } catch (e: Exception) {
            "打印机状态解析失败" to null
        }
    }

    suspend fun jobs(): Pair<String?, List<JobItem>> {
        val (code, bytes) = call("/api/cups-jobs")
        if (code != 200) return errorText(code, bytes, "获取任务失败") to emptyList()
        return try {
            val arr = JSONArray(bytes.toString(Charsets.UTF_8))
            val list = ArrayList<JobItem>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optInt("jobId", o.optInt("id", 0))
                val title = o.optString("name", o.optString("title", "打印任务"))
                val state = o.optString("state", o.optString("stateMessage", ""))
                if (id > 0) list.add(JobItem(id, title, state))
            }
            null to list
        } catch (e: Exception) {
            "任务列表解析失败" to emptyList()
        }
    }

    suspend fun cancelJob(jobId: Int): String? {
        val json = JSONObject().put("printerUri", prefs.printerUri).put("jobId", jobId)
        val body = json.toString().toRequestBody("application/json".toMediaType())
        val (code, bytes) = call("/api/cups-jobs/cancel", "POST", body)
        if (code == 200) return null
        return errorText(code, bytes, "取消失败")
    }

    // ---------------- 转换 / 合并 / 打印 ----------------

    suspend fun convert(
        bytes: ByteArray,
        fileName: String,
        mime: String,
        orientation: String,
        paper: String
    ): Pair<String?, ByteArray> {
        val mp = MultipartBody.Builder().setType(MultipartBody.FORM)
        mp.addFormDataPart("orientation", orientation)
        mp.addFormDataPart("paper_size", paper)
        mp.addFormDataPart("file", fileName, bytes.toRequestBody(mime.toMediaType()))
        val (code, out) = call("/api/convert", "POST", mp.build(), accept = null)
        if (code != 200 || out.isEmpty()) return errorText(code, out, "文档转换失败") to ByteArray(0)
        return null to out
    }

    /// images: (文件名, mime, 字节)，按传入顺序即正面、反面
    suspend fun composeIdCard(images: List<Triple<String, String, ByteArray>>, paper: String): Pair<String?, ByteArray> {
        val mp = MultipartBody.Builder().setType(MultipartBody.FORM)
        mp.addFormDataPart("mode", "id_card")
        mp.addFormDataPart("paper", paper)
        for (img in images) {
            mp.addFormDataPart("files", img.first, img.third.toRequestBody(img.second.toMediaType()))
        }
        val (code, out) = call("/api/compose", "POST", mp.build(), accept = null)
        if (code != 200 || out.isEmpty()) return errorText(code, out, "身份证合并失败") to ByteArray(0)
        return null to out
    }

    suspend fun printPdf(pdf: ByteArray, fileName: String, o: PrintOptions): Pair<String?, Int> {
        val mp = MultipartBody.Builder().setType(MultipartBody.FORM)
        mp.addFormDataPart("printer", prefs.printerUri)
        mp.addFormDataPart("copies", o.copies.toString())
        mp.addFormDataPart("color", if (o.color) "true" else "false")
        mp.addFormDataPart("sides", o.sides)
        mp.addFormDataPart("orientation", o.orientation)
        mp.addFormDataPart("paper_size", o.paperSize)
        mp.addFormDataPart("paper_type", "plain")
        mp.addFormDataPart("print_scaling", o.printScaling)
        if (o.pageRange.isNotBlank()) mp.addFormDataPart("page_range", o.pageRange.trim())
        if (o.pageSet.isNotEmpty()) mp.addFormDataPart("page_set", o.pageSet)
        if (o.mirror) mp.addFormDataPart("mirror", "true")
        mp.addFormDataPart("file", fileName, pdf.toRequestBody("application/pdf".toMediaType()))
        val (code, bytes) = call("/api/print", "POST", mp.build())
        if (code != 200) return errorText(code, bytes, "打印失败") to 0
        return try {
            val o2 = JSONObject(bytes.toString(Charsets.UTF_8))
            null to o2.optInt("pages", 0)
        } catch (e: Exception) {
            null to 0
        }
    }

    // ---------------- 记录 ----------------

    suspend fun records(): Pair<String?, List<Record>> {
        val (code, bytes) = call("/api/print-records")
        if (code != 200) return errorText(code, bytes, "获取打印记录失败") to emptyList()
        return try {
            val arr = JSONArray(bytes.toString(Charsets.UTF_8))
            val list = ArrayList<Record>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                list.add(
                    Record(
                        id = o.optInt("id"),
                        filename = o.optString("filename"),
                        status = o.optString("status"),
                        pages = o.optInt("pages"),
                        createdAt = o.optString("createdAt"),
                        sides = o.optString("sides", "one-sided"),
                        orientation = o.optString("orientation", "portrait"),
                        paperSize = o.optString("paperSize", "A4"),
                        paperType = o.optString("paperType", "plain"),
                        printScaling = o.optString("printScaling", "auto-fit"),
                        pageSet = o.optString("pageSet", ""),
                        copies = o.optInt("copies", 1),
                        color = o.optBoolean("isColor", false),
                        mirror = o.optBoolean("mirror", false)
                    )
                )
            }
            null to list
        } catch (e: Exception) {
            "打印记录解析失败" to emptyList()
        }
    }

    suspend fun reprint(r: Record): String? {
        val json = JSONObject()
            .put("printer", prefs.printerUri)
            .put("sides", r.sides)
            .put("duplex", false)
            .put("color", r.color)
            .put("copies", r.copies)
            .put("orientation", r.orientation)
            .put("paperSize", r.paperSize)
            .put("paperType", r.paperType)
            .put("printScaling", r.printScaling)
            .put("pageRange", "")
            .put("pageSet", r.pageSet)
            .put("mirror", r.mirror)
        val body = json.toString().toRequestBody("application/json".toMediaType())
        val (code, bytes) = call("/api/print-records/${r.id}/reprint", "POST", body)
        if (code == 200) return null
        return errorText(code, bytes, "重打失败")
    }
}
