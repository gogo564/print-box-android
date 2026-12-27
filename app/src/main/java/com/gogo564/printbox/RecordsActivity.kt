package com.gogo564.printbox

import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch

/// 打印记录：列表 + 按原参数重打
class RecordsActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var api: Api
    private lateinit var tvMsg: TextView
    private lateinit var progress: ProgressBar
    private lateinit var container: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_records)
        prefs = Prefs(this)
        api = Api(prefs)

        tvMsg = findViewById(R.id.tvMsg)
        progress = findViewById(R.id.progress)
        container = findViewById(R.id.container)

        findViewById<MaterialButton>(R.id.btnRefresh).setOnClickListener { load() }
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun load() {
        busy(true, "正在读取打印记录…")
        lifecycleScope.launch {
            val loginErr = api.ensureLogin()
            if (loginErr != null) {
                busy(false, loginErr)
                return@launch
            }
            val (err, list) = api.records()
            container.removeAllViews()
            if (err != null) {
                busy(false, err)
                return@launch
            }
            if (list.isEmpty()) {
                busy(false, "还没有打印记录")
                return@launch
            }
            for (r in list) container.addView(buildRow(r))
            busy(false, "共 ${list.size} 条记录")
        }
    }

    private fun buildRow(r: Record): View {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(0, 12, 0, 12)
        val title = TextView(this)
        title.text = r.filename
        title.textSize = 15f
        box.addView(title)
        val sub = TextView(this)
        sub.text = "${r.createdAt}  ·  ${r.pages} 页  ·  ${r.status}"
        sub.textSize = 12f
        box.addView(sub)
        val b = MaterialButton(this)
        b.text = "按原参数重打"
        b.textAllCaps = false
        b.setOnClickListener { reprint(r) }
        box.addView(b)
        return box
    }

    private fun reprint(r: Record) {
        busy(true, "正在重打「${r.filename}」…")
        lifecycleScope.launch {
            val err = api.reprint(r)
            busy(false, if (err == null) "已重新提交打印" else err)
            if (err == null) load()
        }
    }

    private fun busy(b: Boolean, msg: String) {
        progress.visibility = if (b) View.VISIBLE else View.GONE
        tvMsg.text = msg
    }
}
