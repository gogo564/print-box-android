package com.gogo564.printbox

import android.Manifest
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PrintActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var api: Api

    private var payload: ByteArray = ByteArray(0)
    private var fileName = "document"
    private var mime = "application/octet-stream"
    private var sourceUri: Uri? = null

    // 预转换状态
    private var preconvertJob: Job? = null
    private var convertedPdf: ByteArray? = null
    private var convertedName = ""
    private var convertedPaper = ""
    private var convertedOrientation = ""
    private var convertError: String? = null
    private var convertFromCache = false

    // 手动双面
    private var pendingPdf: ByteArray? = null
    private var pendingName = ""
    private var pendingOptions: PrintOptions? = null

    // WPS 引导后自动抓取新 PDF
    private var waitingPdfSince = 0L

    private lateinit var tvStatus: TextView
    private lateinit var progress: ProgressBar
    private lateinit var btnPrint: MaterialButton
    private lateinit var btnContinue: MaterialButton

    private val pickPdf = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) loadNewFile(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_print)
        prefs = Prefs(this)
        api = Api(prefs)

        tvStatus = findViewById(R.id.tvStatus)
        progress = findViewById(R.id.progress)
        btnPrint = findViewById(R.id.btnPrint)
        btnContinue = findViewById(R.id.btnContinue)

        fileName = intent.getStringExtra("name") ?: "document"
        mime = intent.getStringExtra("mime") ?: "application/octet-stream"
        intent.getStringExtra("uri")?.let { sourceUri = Uri.parse(it) }

        findViewById<TextView>(R.id.tvFile).text = fileName
        val queueName = if (prefs.printerName.isEmpty()) "未选择队列" else prefs.printerName
        findViewById<TextView>(R.id.tvMeta).text = "$mime · $queueName"

        btnPrint.setOnClickListener { startPrint() }
        btnContinue.setOnClickListener { printEvenPages() }

        if (sourceUri == null) {
            busy(false, "没有收到文件，请返回重新选择")
            btnPrint.isEnabled = false
            return
        }
        readSource(sourceUri!!)
    }

    // ---------------- 读文件 ----------------

    private fun readSource(uri: Uri) {
        busy(true, "正在读取文件…")
        lifecycleScope.launch {
            val bytes: ByteArray? = try {
                withContext(Dispatchers.IO) { Files.readAll(this@PrintActivity, uri) }
            } catch (e: Exception) {
                null
            }
            if (bytes == null || bytes.isEmpty()) {
                busy(false, "读取文件失败，请换个文件再试")
                btnPrint.isEnabled = false
                return@launch
            }
            payload = bytes
            busy(false, "文件已就绪（${bytes.size / 1024} KB）")
            startPreconvert()
        }
    }

    /// 选完文件就在后台开始转换，用户调选项的时间被利用掉
    private fun startPreconvert() {
        if (payload.isEmpty()) return
        if (Files.isPdf(fileName, mime)) {
            stage("文件已就绪，确认选项后点「开始打印」")
            return
        }
        if (!api.hasServer()) {
            stage("请先在设置里配置打印服务，再回来打印")
            return
        }
        val options = collectOptions()
        preconvertJob = lifecycleScope.launch {
            stage("正在上传并转换文档…")
            val loginErr = api.ensureLogin()
            if (loginErr != null) {
                convertError = loginErr
                stage("转换准备失败：$loginErr")
                return@launch
            }

            val key = Files.cacheKey(sourceUri, fileName, payload.size)
            val cached = withContext(Dispatchers.IO) { Files.readCache(this@PrintActivity, key) }
            if (cached != null && cached.isNotEmpty()) {
                convertedPdf = cached
                convertedName = Files.asPdfName(fileName)
                convertedPaper = options.paperSize
                convertedOrientation = options.orientation
                convertFromCache = true
                stage("已使用上次的转换结果（缓存在手机里），可直接打印")
                return@launch
            }

            val (err, out) = api.convert(payload, fileName, mime, options.orientation, options.paperSize)
            if (err != null || out.isEmpty()) {
                convertError = err ?: "转换失败"
                stage("文档转换失败，点「开始打印」查看处理办法")
                return@launch
            }
            convertedPdf = out
            convertedName = Files.asPdfName(fileName)
            convertedPaper = options.paperSize
            convertedOrientation = options.orientation
            withContext(Dispatchers.IO) { Files.writeCache(this@PrintActivity, key, out) }
            stage("文档已转成 PDF（${out.size / 1024} KB），可直接打印")
        }
    }

    // ---------------- 打印 ----------------

    private fun startPrint() {
        if (payload.isEmpty()) return
        val options = collectOptions()
        val manualDuplex = findViewById<CheckBox>(R.id.cbManual).isChecked

        lifecycleScope.launch {
            busy(true, "正在准备…")
            val loginErr = api.ensureLogin()
            if (loginErr != null) {
                busy(false, loginErr)
                return@launch
            }

            var pdf = payload
            var name = fileName

            if (!Files.isPdf(fileName, mime)) {
                // 预转换可能还在跑，等它
                if (preconvertJob != null) {
                    busy(true, "等待文档转换完成…")
                    preconvertJob?.join()
                }
                var out = convertedPdf
                if (out == null) {
                    busy(false, convertError ?: "文档转换失败")
                    showGuideDialog(convertError ?: "服务器无法把该文档转成 PDF")
                    return@launch
                }
                // 用户在预转换之后改过纸张/方向，需要按新参数重转
                if (convertedPaper != options.paperSize || convertedOrientation != options.orientation) {
                    stage("选项已变更，正在按新参数重新转换…")
                    val (e2, out2) = api.convert(payload, fileName, mime, options.orientation, options.paperSize)
                    if (e2 != null || out2.isEmpty()) {
                        busy(false, e2 ?: "转换失败")
                        showGuideDialog(e2 ?: "服务器无法把该文档转成 PDF")
                        return@launch
                    }
                    convertedPdf = out2
                    convertedPaper = options.paperSize
                    convertedOrientation = options.orientation
                    withContext(Dispatchers.IO) {
                        Files.writeCache(this@PrintActivity, Files.cacheKey(sourceUri, fileName, payload.size), out2)
                    }
                    out = out2
                }
                pdf = out
                name = convertedName.ifEmpty { Files.asPdfName(fileName) }
                if (convertFromCache) stage("使用缓存中的 PDF（已跳过转换）")
            }

            if (manualDuplex) {
                busy(true, "正在打印奇数页…")
                val (e1, pages) = api.printPdf(pdf, name, withPageSet(options, "odd"))
                if (e1 != null) {
                    busy(false, e1)
                    return@launch
                }
                pendingPdf = pdf
                pendingName = name
                pendingOptions = options
                btnContinue.visibility = View.VISIBLE
                busy(false, "奇数页已发出（$pages 页）。把纸原样放回纸盒后，点下面「继续打印偶数页」。")
                return@launch
            }

            busy(true, "正在发送打印任务…")
            val (err, pages) = api.printPdf(pdf, name, options)
            busy(false, if (err == null) "已提交打印任务，共 $pages 页。到打印机取纸即可。" else err)
        }
    }

    private fun printEvenPages() {
        val pdf = pendingPdf ?: return
        val base = pendingOptions ?: return
        lifecycleScope.launch {
            busy(true, "正在打印偶数页…")
            val (err, pages) = api.printPdf(pdf, pendingName, withPageSet(base, "even-reverse"))
            btnContinue.visibility = View.GONE
            busy(false, if (err == null) "偶数页已发出（$pages 页），手动双面完成。" else err)
        }
    }

    private fun withPageSet(src: PrintOptions, pageSet: String): PrintOptions = PrintOptions(
        copies = src.copies,
        color = src.color,
        sides = "one-sided",
        orientation = src.orientation,
        paperSize = src.paperSize,
        printScaling = src.printScaling,
        pageRange = src.pageRange,
        pageSet = pageSet,
        mirror = src.mirror
    )

    private fun collectOptions(): PrintOptions {
        val o = PrintOptions()
        o.copies = (findViewById<EditText>(R.id.etCopies).text.toString().toIntOrNull() ?: 1).coerceIn(1, 99)
        val paperIdx = findViewById<Spinner>(R.id.spPaper).selectedItemPosition
        o.paperSize = arrayOf("A4", "A5", "Letter").getOrElse(paperIdx) { "A4" }
        o.orientation = if (findViewById<Spinner>(R.id.spOrientation).selectedItemPosition == 1) "landscape" else "portrait"
        val sidesIdx = findViewById<Spinner>(R.id.spSides).selectedItemPosition
        o.sides = arrayOf("one-sided", "two-sided-long-edge", "two-sided-short-edge").getOrElse(sidesIdx) { "one-sided" }
        val setIdx = findViewById<Spinner>(R.id.spPageSet).selectedItemPosition
        o.pageSet = arrayOf("", "odd", "even").getOrElse(setIdx) { "" }
        o.printScaling = if (findViewById<Spinner>(R.id.spScaling).selectedItemPosition == 1) "none" else "auto-fit"
        o.pageRange = findViewById<EditText>(R.id.etRange).text.toString().trim()
        o.color = findViewById<CheckBox>(R.id.cbColor).isChecked
        o.mirror = findViewById<CheckBox>(R.id.cbMirror).isChecked
        return o
    }

    // ---------------- 转换失败引导 ----------------

    private fun showGuideDialog(reason: String) {
        if (isFinishing) return
        val legacy = Files.isLegacyOffice(fileName, mime)
        val tip = if (legacy) {
            "这是老版 Office 格式（.doc / .xls / .ppt），服务器转不了。\n\n用 WPS 打开 → 工具 → 输出为 PDF，再回来打印即可。"
        } else {
            "服务器没能把这个文件转成 PDF，常见原因是文件加密、损坏或格式特殊。\n\n用 WPS 打开 → 工具 → 输出为 PDF，或另存为 PDF 后再打印。"
        }
        AlertDialog.Builder(this)
            .setTitle("这个文件需要先转成 PDF")
            .setMessage("$reason\n\n$tip")
            .setPositiveButton("用 WPS 打开") { _, _ -> openInOffice() }
            .setNeutralButton("我已转好，去选 PDF") { _, _ -> pickPdf.launch(arrayOf("application/pdf")) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun openInOffice() {
        val uri = sourceUri ?: return
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(Intent.createChooser(view, "用 WPS 或 Office 打开"))
            waitingPdfSince = System.currentTimeMillis()
            ensureReadPermission()
            stage("在 WPS 里导出 PDF 后回到本应用，我会自动识别；没识别到就点「我已转好，去选 PDF」")
        } catch (e: Exception) {
            Toast.makeText(this, "没有找到能打开该文件的应用，请先安装 WPS", Toast.LENGTH_LONG).show()
        }
    }

    private fun ensureReadPermission() {
        if (Build.VERSION.SDK_INT in 23..32) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                try {
                    requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), 1001)
                } catch (_: Exception) {
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (waitingPdfSince > 0L && System.currentTimeMillis() - waitingPdfSince < 10 * 60 * 1000L) {
            val found = findNewPdf(waitingPdfSince)
            if (found != null) {
                waitingPdfSince = 0L
                AlertDialog.Builder(this)
                    .setTitle("发现刚导出的 PDF")
                    .setMessage(found.second + "\n\n要直接打印这个文件吗？")
                    .setPositiveButton("打印它") { _, _ -> loadNewFile(found.first) }
                    .setNegativeButton("不用", null)
                    .show()
            }
        }
    }

    private fun findNewPdf(since: Long): Pair<Uri, String>? {
        return try {
            val collection = MediaStore.Files.getContentUri("external")
            val proj = arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DISPLAY_NAME)
            val sel = MediaStore.Files.FileColumns.MIME_TYPE + "=? AND " +
                    MediaStore.Files.FileColumns.DATE_ADDED + ">=?"
            val sinceSec = (since / 1000L - 30L).toString()
            val cur = contentResolver.query(
                collection, proj, sel, arrayOf("application/pdf", sinceSec),
                MediaStore.Files.FileColumns.DATE_ADDED + " DESC"
            )
            cur?.use {
                if (it.moveToFirst()) {
                    val id = it.getLong(0)
                    val name = it.getString(1) ?: "converted.pdf"
                    return ContentUris.withAppendedId(collection, id) to name
                }
            }
            null
        } catch (e: Exception) {
            null
        }
    }

    /// 拿到新文件（用户手选 PDF 或自动抓到的 PDF）后，原地换成打印对象
    private fun loadNewFile(uri: Uri) {
        sourceUri = uri
        fileName = Files.displayName(this, uri)
        mime = Files.mimeType(this, uri)
        findViewById<TextView>(R.id.tvFile).text = fileName
        findViewById<TextView>(R.id.tvMeta).text = "$mime"
        convertedPdf = null
        convertedName = ""
        convertedPaper = ""
        convertedOrientation = ""
        convertError = null
        convertFromCache = false
        btnContinue.visibility = View.GONE
        btnPrint.isEnabled = true
        readSource(uri)
    }

    // ---------------- UI 小工具 ----------------

    private fun busy(b: Boolean, msg: String) {
        progress.visibility = if (b) View.VISIBLE else View.GONE
        btnPrint.isEnabled = !b
        tvStatus.text = msg
    }

    private fun stage(msg: String) {
        progress.visibility = View.GONE
        btnPrint.isEnabled = true
        tvStatus.text = msg
    }
}
