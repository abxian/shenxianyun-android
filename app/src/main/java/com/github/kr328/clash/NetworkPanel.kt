package com.github.kr328.clash

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.util.AtomicFile
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.github.kr328.clash.service.util.sendOverrideChanged
import com.github.kr328.clash.service.store.ServiceStore
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.URI
import javax.net.ssl.HttpsURLConnection

internal fun MainActivity.openNetworkPanel() {
    val host = this
    val store = ServiceStore(this)
    val file = AtomicFile(filesDir.resolve("clash/network-settings.json"))
    val old = runCatching { JSONObject(String(file.readFully())) }.getOrElse { JSONObject() }
    val keys = listOf("smart", "secure", "compatible", "profile", "custom")
    val labels = listOf("智能推荐 · 国内优先直连", "增强防污染 · 加密解析", "兼容模式 · 使用真实 IP", "跟随订阅", "自定义加密 DNS")
    val pad = (20 * resources.displayMetrics.density).toInt()
    val body = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(pad, pad / 2, pad, 0)
    }
    fun label(value: String) = TextView(host).also { it.text = value; body.addView(it) }
    val modes = Spinner(this).apply {
        adapter = ArrayAdapter(host, android.R.layout.simple_spinner_dropdown_item, labels)
        setSelection(keys.indexOf(old.optString("Mode")).coerceAtLeast(0))
        minimumHeight = pad * 2
        body.addView(this)
    }
    val server = EditText(this).apply {
        hint = "https://…/dns-query"
        setSingleLine()
        setText(old.optString("Server"))
        body.addView(this)
    }
    val ipv4 = CheckBox(this).apply {
        text = "只解析 IPv4（IPv6 网络异常时尝试）"
        isChecked = old.optBoolean("IPv4")
        body.addView(this)
    }
    modes.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
        override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        override fun onItemSelected(parent: AdapterView<*>?, view: android.view.View?, i: Int, id: Long) {
            server.visibility = if (keys[i] == "custom") android.view.View.VISIBLE else android.view.View.GONE
            ipv4.isEnabled = keys[i] != "profile"
        }
    }
    val hijack = CheckBox(this).apply {
        text = "VPN 接管普通 DNS 请求（重连生效）"
        isChecked = store.dnsHijacking
        body.addView(this)
    }
    label("局域网沿用本地解析。跟随订阅保留原策略。检测只访问所填网站首页，不记录地址。")
    val input = EditText(this).apply {
        hint = "输入网站域名"
        setSingleLine()
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        body.addView(this)
    }
    val result = label("")
    val test = Button(this).apply { text = "检测网站"; body.addView(this) }
    val dialog = AlertDialog.Builder(this).setTitle("网络与 DNS")
        .setView(ScrollView(this).apply { addView(body) })
        .setNegativeButton("取消", null).setPositiveButton("保存", null)
        .setNeutralButton("恢复推荐", null).show()
    var job: Job? = null
    dialog.setOnDismissListener { job?.cancel() }
    test.setOnClickListener {
        val name = input.text.toString().trim().removePrefix("https://").substringBefore('/').lowercase()
        if (!Regex("([a-z0-9-]{1,63}\\.)+[a-z]{2,63}").matches(name) || name.endsWith(".local") || name.endsWith(".lan")) {
            input.error = "请输入公网域名"; return@setOnClickListener
        }
        if (Build.VERSION.SDK_INT < 23) {
            result.text = "当前系统无法确认 VPN 路径，已取消检测"; return@setOnClickListener
        }
        val cm = getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork
        if (net == null || cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != true) {
            result.text = "请先连接 VPN，避免绕过当前规则"; return@setOnClickListener
        }
        test.isEnabled = false
        result.text = "正在检测当前 VPN 路径…"
        job = lifecycleScope.launch {
            result.text = withContext(Dispatchers.IO) {
                val start = android.os.SystemClock.elapsedRealtime()
                try {
                    val conn = net.openConnection(URI("https://$name/").toURL()) as HttpsURLConnection
                    try {
                        conn.instanceFollowRedirects = false
                        conn.connectTimeout = 6000
                        conn.readTimeout = 6000
                        conn.useCaches = false
                        conn.requestMethod = "HEAD"
                        val code = conn.responseCode
                        val elapsed = android.os.SystemClock.elapsedRealtime() - start
                        "HTTPS 已响应 · $elapsed ms · HTTP $code" + when (code) {
                            403, 429 -> "，网站限制访问，尝试更换节点"
                            in 500..599 -> "，网站服务异常"
                            else -> ""
                        }
                    } finally { conn.disconnect() }
                } catch (_: java.net.UnknownHostException) {
                    "域名解析失败，请检查拼写或尝试增强防污染"
                } catch (_: javax.net.ssl.SSLException) {
                    "证书或加密连接异常，请检查时间和网络"
                } catch (_: Exception) {
                    "连接未完成，请检查节点或尝试兼容模式"
                }
            }
            test.isEnabled = true
        }
    }
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
        modes.setSelection(0); ipv4.isChecked = false; hijack.isChecked = true; server.setText("")
        result.text = "点击保存应用推荐设置"
    }
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val key = keys[modes.selectedItemPosition]
        val value = if (key == "custom") server.text.toString().trim() else ""
        val uri = runCatching { URI(value) }.getOrNull()
        if (key == "custom" && (uri == null || uri.scheme != "https" || uri.host == null ||
                uri.rawUserInfo != null || uri.fragment != null || uri.query != null || uri.path.isNullOrEmpty())) {
            server.error = "请输入不含凭据、参数的 HTTPS DNS 地址"; return@setOnClickListener
        }
        val settings = JSONObject().put("Mode", key).put("Server", value).put("IPv4", ipv4.isChecked)
        runCatching {
            val out = file.startWrite()
            try {
                out.write(settings.toString().toByteArray())
                file.finishWrite(out)
            } catch (e: Exception) {
                file.failWrite(out); throw e
            }
            store.dnsHijacking = hijack.isChecked
            sendOverrideChanged()
        }.onSuccess {
            Toast.makeText(host, "已保存，VPN 接管选项在重连时生效", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }.onFailure { result.text = "保存失败，请重试" }
    }
}
