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

/// 队列页：打印机状态 + 未完成任务（可取消）
class QueueActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var api: Api
    private lateinit var tvPrinter: TextView
    private lateinit var tvMsg: TextView
    private lateinit var progress: ProgressBar
    private lateinit var container: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_queue)
        prefs = Prefs(this)
        api = Api(prefs)

        tvPrinter = findViewById(R.id.tvPrinter)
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
        busy(true, "正在读取打印机状态…")
        lifecycleScope.launch {
            val loginErr = api.ensureLogin()
            if (loginErr != null) {
                busy(false, loginErr)
                return@launch
            }
            val (ierr, info) = api.printerInfo()
            if (ierr != null) {
                busy(false, ierr)
                return@launch
            }
            val state = info?.optString("state", "") ?: ""
            val stateMsg = info?.optString("stateMessage", "") ?: ""
            val queued = info?.optInt("queuedJobs", 0) ?: 0
            val name = prefs.printerName.ifEmpty { prefs.printerUri }
            tvPrinter.text = "$name\n状态：${state.ifEmpty { "未知" }}  ·  排队 $queued 个${if (stateMsg.isEmpty()) "" else "\n$stateMsg"}"

            val (jerr, jobs) = api.jobs()
            container.removeAllViews()
            if (jerr != null) {
                busy(false, jerr)
                return@launch
            }
            if (jobs.isEmpty()) {
                busy(false, "队列里没有未完成的任务")
                return@launch
            }
            for (j in jobs) container.addView(buildRow(j))
            busy(false, "共 ${jobs.size} 个任务在队列中")
        }
    }

    private fun buildRow(j: JobItem): View {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(0, 12, 0, 12)
        val t = TextView(this)
        t.text = "#${j.jobId}  ${j.title}${if (j.state.isEmpty()) "" else "（${j.state}）"}"
        t.textSize = 14f
        box.addView(t)
        val b = MaterialButton(this)
        b.text = "取消这个任务"
        b.textAllCaps = false
        b.setOnClickListener { cancel(j.jobId) }
        box.addView(b)
        return box
    }

    private fun cancel(jobId: Int) {
        busy(true, "正在取消任务 #$jobId…")
        lifecycleScope.launch {
            val err = api.cancelJob(jobId)
            if (err != null) {
                busy(false, err)
                return@launch
            }
            load()
        }
    }

    private fun busy(b: Boolean, msg: String) {
        progress.visibility = if (b) View.VISIBLE else View.GONE
        tvMsg.text = msg
    }
}
