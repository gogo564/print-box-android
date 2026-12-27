package com.gogo564.printbox

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/// 身份证正反面：客户端只负责把两张图交给服务端 /api/compose 合成到一张 A4
class IdCardActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var api: Api
    private val images = ArrayList<Triple<String, String, ByteArray>>()

    private lateinit var tvMsg: TextView
    private lateinit var progress: ProgressBar
    private lateinit var btnPrint: MaterialButton

    private val pickImages = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        lifecycleScope.launch {
            busy(true, "正在读取照片…")
            val picked = withContext(Dispatchers.IO) {
                uris.take(2).mapNotNull { u ->
                    try {
                        Triple(
                            Files.displayName(this@IdCardActivity, u),
                            Files.mimeType(this@IdCardActivity, u),
                            Files.readAll(this@IdCardActivity, u)
                        )
                    } catch (e: Exception) {
                        null
                    }
                }
            }
            images.clear()
            images.addAll(picked)
            refreshThumbs()
            if (images.size < 2) {
                busy(false, "只读到 ${images.size} 张，请重新选择，注意一次要选两张")
            } else {
                busy(false, "已选好正反面，点「打印到一页」")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_idcard)
        prefs = Prefs(this)
        api = Api(prefs)

        tvMsg = findViewById(R.id.tvMsg)
        progress = findViewById(R.id.progress)
        btnPrint = findViewById(R.id.btnPrint)

        findViewById<MaterialButton>(R.id.btnPickImages).setOnClickListener {
            pickImages.launch(arrayOf("image/*"))
        }
        findViewById<MaterialButton>(R.id.btnSwap).setOnClickListener {
            if (images.size == 2) {
                images.reverse()
                refreshThumbs()
                busy(false, "已调换正反面顺序")
            } else {
                busy(false, "先选两张照片再调换")
            }
        }
        btnPrint.setOnClickListener { doPrint() }
    }

    private fun refreshThumbs() {
        val front = findViewById<ImageView>(R.id.ivFront)
        val back = findViewById<ImageView>(R.id.ivBack)
        front.setImageBitmap(null)
        back.setImageBitmap(null)
        images.getOrNull(0)?.let { front.setImageBitmap(thumb(it.third)) }
        images.getOrNull(1)?.let { back.setImageBitmap(thumb(it.third)) }
    }

    private fun thumb(bytes: ByteArray): Bitmap? = try {
        val opts = BitmapFactory.Options()
        opts.inSampleSize = 4
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    } catch (e: Exception) {
        null
    }

    private fun doPrint() {
        if (images.size < 2) {
            busy(false, "请先选择身份证正面和反面两张照片")
            return
        }
        val copies = (findViewById<EditText>(R.id.etCopies).text.toString().toIntOrNull() ?: 1).coerceIn(1, 99)
        lifecycleScope.launch {
            busy(true, "正在合并正反面…")
            val loginErr = api.ensureLogin()
            if (loginErr != null) {
                busy(false, loginErr)
                return@launch
            }
            val (cerr, pdf) = api.composeIdCard(images, "A4")
            if (cerr != null || pdf.isEmpty()) {
                busy(false, cerr ?: "合并失败")
                return@launch
            }
            busy(true, "正在发送打印任务…")
            val o = PrintOptions(copies = copies, sides = "one-sided", orientation = "portrait", paperSize = "A4", printScaling = "auto-fit")
            val (err, pages) = api.printPdf(pdf, "idcard.pdf", o)
            busy(false, if (err == null) "已提交，共 $pages 页" else err)
        }
    }

    private fun busy(b: Boolean, msg: String) {
        progress.visibility = if (b) View.VISIBLE else View.GONE
        btnPrint.isEnabled = !b
        tvMsg.text = msg
    }
}
