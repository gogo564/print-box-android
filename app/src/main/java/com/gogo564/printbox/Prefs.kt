package com.gogo564.printbox

import android.content.Context

/// 本地配置：服务器地址、账号、打印队列、会话 Cookie
class Prefs(context: Context) {

    private val sp = context.applicationContext.getSharedPreferences("printbox", Context.MODE_PRIVATE)

    var server: String
        get() = sp.getString("server", "") ?: ""
        set(value) {
            sp.edit().putString("server", value).apply()
        }

    var username: String
        get() = sp.getString("username", "") ?: ""
        set(value) {
            sp.edit().putString("username", value).apply()
        }

    var password: String
        get() = sp.getString("password", "") ?: ""
        set(value) {
            sp.edit().putString("password", value).apply()
        }

    var printerUri: String
        get() = sp.getString("printer_uri", "") ?: ""
        set(value) {
            sp.edit().putString("printer_uri", value).apply()
        }

    var printerName: String
        get() = sp.getString("printer_name", "") ?: ""
        set(value) {
            sp.edit().putString("printer_name", value).apply()
        }

    var cookies: String
        get() = sp.getString("cookies", "") ?: ""
        set(value) {
            sp.edit().putString("cookies", value).apply()
        }

    var csrf: String
        get() = sp.getString("csrf", "") ?: ""
        set(value) {
            sp.edit().putString("csrf", value).apply()
        }

    fun clearSession() {
        sp.edit().remove("cookies").remove("csrf").apply()
    }
}
