package com.gogo564.printbox

import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch

class SettingsActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var api: Api
    private lateinit var etServer: EditText
    private lateinit var etUser: EditText
    private lateinit var etPass: EditText
    private lateinit var tvMsg: TextView
    private lateinit var progress: ProgressBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        prefs = Prefs(this)
        api = Api(prefs)

        etServer = findViewById(R.id.etServer)
        etUser = findViewById(R.id.etUser)
        etPass = findViewById(R.id.etPass)
        tvMsg = findViewById(R.id.tvMsg)
        progress = findViewById(R.id.progress)

        etServer.setText(prefs.server)
        etUser.setText(prefs.username)
        etPass.setText(prefs.password)

        findViewById<MaterialButton>(R.id.btnScan).setOnClickListener { scan() }
        findViewById<MaterialButton>(R.id.btnTest).setOnClickListener { test() }
        findViewById<MaterialButton>(R.id.btnSave).setOnClickListener { save() }
    }

    private fun applyFields() {
        prefs.server = Api.normalize(etServer.text.toString())
        prefs.username = etUser.text.toString().trim()
        prefs.password = etPass.text.toString()
        etServer.setText(prefs.server)
    }

    private fun busy(b: Boolean, msg: String) {
        progress.visibility = if (b) View.VISIBLE else View.GONE
        tvMsg.text = msg
    }

    private fun scan() {
        findViewById<MaterialButton>(R.id.btnScan).isEnabled = false
        lifecycleScope.launch {
            val list = Discovery.find(this@SettingsActivity) { msg -> busy(true, msg) }
            findViewById<MaterialButton>(R.id.btnScan).isEnabled = true
            if (list.isEmpty()) {
                busy(false, "没有搜到打印服务，请确认手机和盒子在同一个 WiFi")
                return@launch
            }
            busy(false, "找到 ${list.size} 个服务，已填入第一个；不对就手动改。")
            etServer.setText(list[0])
        }
    }

    private fun test() {
        applyFields()
        busy(true, "正在测试连接…")
        lifecycleScope.launch {
            val err = api.login()
            if (err == null) {
                val (perr, list) = api.printers()
                if (perr != null) {
                    busy(false, "登录成功，但读取打印机失败：$perr")
                    return@launch
                }
                val first = list.firstOrNull()
                if (first != null) {
                    prefs.printerUri = first.uri
                    prefs.printerName = first.name
                }
                busy(false, "连接成功，打印机队列：${list.joinToString("、") { it.name }}")
            } else {
                busy(false, err)
            }
        }
    }

    private fun save() {
        applyFields()
        if (!api.hasServer()) {
            busy(false, "请先填写服务器地址")
            return
        }
        busy(true, "正在保存并登录…")
        lifecycleScope.launch {
            val err = api.login()
            if (err != null) {
                busy(false, err)
                return@launch
            }
            val perr = api.ensurePrinter()
            busy(false, if (perr == null) "已保存并登录成功，队列：${prefs.printerName}" else perr)
        }
    }
}
