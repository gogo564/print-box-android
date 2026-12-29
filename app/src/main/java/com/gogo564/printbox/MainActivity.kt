package com.gogo564.printbox

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var api: Api

    private val printableMimes = arrayOf(
        "application/pdf",
        "image/*",
        "application/msword",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.ms-excel",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.ms-powerpoint",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "text/plain"
    )

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) openPrint(uri, null)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)
        api = Api(prefs)

        findViewById<MaterialButton>(R.id.btnPickFile).setOnClickListener { pickFile.launch(printableMimes) }
        findViewById<MaterialButton>(R.id.btnScan).setOnClickListener { startScan() }
        findViewById<MaterialButton>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<MaterialButton>(R.id.btnIdCard).setOnClickListener {
            startActivity(Intent(this, IdCardActivity::class.java))
        }
        findViewById<MaterialButton>(R.id.btnQueue).setOnClickListener {
            startActivity(Intent(this, QueueActivity::class.java))
        }
        findViewById<MaterialButton>(R.id.btnRecords).setOnClickListener {
            startActivity(Intent(this, RecordsActivity::class.java))
        }

        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            Intent.ACTION_SEND_MULTIPLE -> {
                val list = IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                if (list != null && list.size > 1) {
                    Toast.makeText(this, "已取第 1 个文件，其余请单独分享（身份证请用「身份证打印」）", Toast.LENGTH_LONG).show()
                }
                list?.firstOrNull()
            }
            Intent.ACTION_VIEW -> intent.data
            else -> null
        }
        if (uri != null) openPrint(uri, intent.type)
    }

    private fun openPrint(uri: Uri, type: String?) {
        val name = Files.displayName(this, uri)
        var mime = type
        if (mime.isNullOrBlank() || mime == "*/*") mime = Files.mimeType(this, uri)
        startActivity(
            Intent(this, PrintActivity::class.java)
                .putExtra("uri", uri.toString())
                .putExtra("name", name)
                .putExtra("mime", mime)
        )
    }

    private fun refreshStatus() {
        val tv = findViewById<TextView>(R.id.tvServer)
        if (!api.hasServer()) {
            tv.text = "未连接：点「自动搜索打印服务」，或到设置里手动填地址"
            tv.setTextColor(ContextCompat.getColor(this, R.color.err))
            return
        }
        tv.setTextColor(ContextCompat.getColor(this, R.color.text_sub))
        tv.text = "${api.base()}  ·  正在检查连接…"
        lifecycleScope.launch {
            val ok = api.sessionAlive()
            tv.text = if (ok) "${api.base()}  ·  已连接" else "${api.base()}  ·  未登录，请到设置里登录"
            tv.setTextColor(ContextCompat.getColor(this@MainActivity, if (ok) R.color.ok else R.color.err))
        }
    }

    private fun startScan() {
        val tv = findViewById<TextView>(R.id.tvServer)
        val btn = findViewById<MaterialButton>(R.id.btnScan)
        btn.isEnabled = false
        lifecycleScope.launch {
            val list = Discovery.find(this@MainActivity) { msg ->
                tv.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_sub))
                tv.text = msg
            }
            btn.isEnabled = true
            if (list.isEmpty()) {
                tv.text = "没有搜到打印服务。请确认手机连的是盒子同一个 WiFi，或到设置里手动填地址。"
                tv.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.err))
                return@launch
            }
            if (list.size == 1) useServer(list[0]) else chooseServer(list)
        }
    }

    private fun chooseServer(list: List<String>) {
        AlertDialog.Builder(this)
            .setTitle("选择打印服务")
            .setItems(list.toTypedArray()) { _, which -> useServer(list[which]) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun useServer(url: String) {
        prefs.server = url
        prefs.clearSession()
        askLogin()
    }

    private fun askLogin() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_login, null)
        val etUser = view.findViewById<EditText>(R.id.etUser)
        val etPass = view.findViewById<EditText>(R.id.etPass)
        etUser.setText(prefs.username)
        etPass.setText(prefs.password)
        AlertDialog.Builder(this)
            .setTitle("登录打印服务")
            .setMessage(api.base())
            .setView(view)
            .setCancelable(false)
            .setPositiveButton("登录") { _, _ ->
                prefs.username = etUser.text.toString().trim()
                prefs.password = etPass.text.toString()
                doLogin()
            }
            .setNegativeButton("稍后") { _, _ -> refreshStatus() }
            .show()
    }

    private fun doLogin() {
        val tv = findViewById<TextView>(R.id.tvServer)
        tv.text = "正在登录…"
        lifecycleScope.launch {
            val err = api.login()
            if (err == null) {
                api.ensurePrinter()
                refreshStatus()
            } else {
                tv.text = err
                tv.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.err))
            }
        }
    }
}
