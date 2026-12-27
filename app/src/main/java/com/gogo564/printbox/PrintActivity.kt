package com.gogo564.printbox

import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PrintActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var api: Api

    private var payload: ByteArray = ByteArray(0)
    private var fileName = "document"
    private var mime = "application/octet-stream"

    private var pendingPdf: ByteArray? = null
    private var pendingName = ""
    private var pendingOptions: PrintOptions? = null

    private lateinit var tvStatus: TextView
    private lateinit var progress: ProgressBar
    private lateinit var btnPrint: MaterialButton
    private lateinit var btnContinue: MaterialButton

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
        findViewById<TextView>(R.id.tvFile).text = fileName
        val queueName = if (prefs.printerName.isEmpty()) "未选择队列" else prefs.printerName
        findViewById<TextView>(R.id.tvMeta).text = "$mime · $queueName"

        btnPrint.setOnClickListener { startPrint() }
        btnContinue.setOnClickListener { printEvenPages() }

        val uriStr = intent.getStringExtra("uri")
        if (uriStr == null) {
            busy(false, "没有收到文件，请返回重新选择")
            btnPrint.isEnabled = false
            return
        }
        val uri = Uri.parse(uriStr)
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
            busy(false, "文件已就绪（${bytes.size / 1024} KB），确认选项后点「开始打印」")
        }
    }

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
            if (!Files.isPdf(name, mime)) {
                busy(true, "正在把文档转成 PDF，稍等…")
                val (cerr, out) = api.convert(pdf, name, mime, options.orientation, options.paperSize)
                if (cerr != null || out.isEmpty()) {
                    busy(false, cerr ?: "文档转换失败")
                    return@launch
                }
                pdf = out
                name = Files.asPdfName(name)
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

    /// 手动双面必然单面输出，且靠 page_set 过滤页码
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

    private fun busy(b: Boolean, msg: String) {
        progress.visibility = if (b) View.VISIBLE else View.GONE
        btnPrint.isEnabled = !b
        tvStatus.text = msg
    }
}
