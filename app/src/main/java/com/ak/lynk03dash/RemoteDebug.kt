package com.ak.lynk03dash

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 远程调试客户端：车机无公网 IP，由 App 主动每 2 秒向调试服务器上报
 * 信号诊断/设备信息，服务器在响应里下发指令（start/stop/refresh）。
 * 服务器：eb.chifan8.cn:8080（server/dash_debug_server.py），token 鉴权。
 * 网络失败只记日志、自动重试，不影响投影与诊断。
 */
class RemoteDebug(
    private val context: android.content.Context,
    private val reportProvider: () -> JSONObject,
    private val onCommand: (String) -> Unit,
    private val onUpdateReady: (java.io.File, String) -> Unit
) {
    companion object {
        private const val TAG = "Lynk03Dash"
        private const val ENDPOINT = "http://eb.chifan8.cn:8080/api/report"
        private val TOKEN get() = DebugToken.VALUE
        private const val INTERVAL_MS = 2000L
    }

    @Volatile private var running = false
    private var thread: Thread? = null
    @Volatile var lastOkMs: Long = 0L
        private set
    @Volatile var lastError: String? = null
        private set
    @Volatile var updateStatus: String = "热更新：暂无新版本"
        private set
    private var downloadedVersion = 0
    private val pendingShellResults = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())

    fun start() {
        if (running) return
        running = true
        thread = Thread {
            Log.i(TAG, "remote debug started -> $ENDPOINT")
            while (running) {
                try {
                    val report = reportProvider()
                    synchronized(pendingShellResults) {
                        if (pendingShellResults.isNotEmpty()) {
                            val arr = org.json.JSONArray()
                            pendingShellResults.forEach { arr.put(it) }
                            report.put("shell_results", arr)
                            pendingShellResults.clear()
                        }
                    }
                    val body = report.toString()
                    val conn = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 5000
                        readTimeout = 5000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json")
                        setRequestProperty("X-Token", TOKEN)
                    }
                    conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                    val code = conn.responseCode
                    val resp = (if (code in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader()?.readText() ?: ""
                    conn.disconnect()
                    if (code in 200..299) {
                        lastOkMs = System.currentTimeMillis()
                        lastError = null
                        val cmds: JSONArray = JSONObject(resp).optJSONArray("commands") ?: JSONArray()
                        for (i in 0 until cmds.length()) {
                            val c = cmds.optString(i)
                            Log.i(TAG, "remote debug command: $c")
                            onCommand(c)
                        }
                        val shellArr = JSONObject(resp).optJSONArray("shell")
                        if (shellArr != null) for (i in 0 until shellArr.length()) {
                            execShell(shellArr.optString(i))
                        }
                        JSONObject(resp).optJSONObject("update")?.let { upd ->
                            val vc = upd.optInt("versionCode", 0)
                            if (vc > downloadedVersion) downloadUpdate(upd)
                        }
                    } else {
                        lastError = "HTTP $code"
                        Log.w(TAG, "remote debug report failed: HTTP $code $resp")
                    }
                } catch (e: Exception) {
                    lastError = e.javaClass.simpleName + ": " + e.message
                    Log.w(TAG, "remote debug report error: ${e.message}")
                }
                try { Thread.sleep(INTERVAL_MS) } catch (_: InterruptedException) { break }
            }
        }.apply { isDaemon = true; name = "remote-debug"; start() }
    }

    fun shizukuReady(): Boolean = try {
        rikka.shizuku.Shizuku.pingBinder() &&
            rikka.shizuku.Shizuku.checkSelfPermission() ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) { false }

    fun shizukuStatus(): String = try {
        when {
            !rikka.shizuku.Shizuku.pingBinder() -> "Shizuku：未运行/未安装"
            shizukuReady() -> "Shizuku：已授权，远程 Shell 以 shell 权限执行"
            else -> "Shizuku：运行中，未授权（点下方按钮授权）"
        }
    } catch (e: Throwable) { "Shizuku：不可用 ${e.message}" }

    fun requestShizuku() {
        try {
            if (rikka.shizuku.Shizuku.pingBinder() && !shizukuReady())
                rikka.shizuku.Shizuku.requestPermission(1001)
        } catch (e: Throwable) { Log.w(TAG, "shizuku request: ${e.message}") }
    }

    /** 执行远程 shell 命令（App 自身权限，非 ADB shell 权限），结果随下次上报回传。 */
    private fun execShell(cmd: String) {
        if (cmd.isBlank()) return
        Log.i(TAG, "remote shell: $cmd")
        val output = try {
            val proc: Process = if (shizukuReady()) {
                Log.i(TAG, "remote shell via Shizuku")
                rikka.shizuku.Shizuku::class.java
                    .getDeclaredMethod("newProcess", Array<String>::class.java,
                        Array<String>::class.java, String::class.java)
                    .apply { isAccessible = true }
                    .invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
            } else {
                Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
            }
            val out = StringBuilder()
            val reader = Thread {
                try { proc.inputStream.bufferedReader().forEachLine { out.append(it).append('\n') } } catch (_: Exception) {}
            }
            val errReader = Thread {
                try { proc.errorStream.bufferedReader().forEachLine { out.append(it).append('\n') } } catch (_: Exception) {}
            }
            reader.start(); errReader.start()
            val finished = proc.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)
            if (!finished) { proc.destroyForcibly(); out.append("[超时 15s 已终止]\n") }
            reader.join(1000); errReader.join(1000)
            out.toString().take(8000).ifEmpty { "(无输出)" }
        } catch (e: Exception) {
            "执行失败: ${e.message}"
        }
        pendingShellResults.add(JSONObject().put("cmd", cmd).put("output", output))
    }

    /** 下载补丁 APK 并校验 SHA-256，成功后回调 UI 弹安装。 */
    private fun downloadUpdate(upd: JSONObject) {
        val vc = upd.optInt("versionCode", 0)
        val vn = upd.optString("versionName", vc.toString())
        val sha = upd.optString("sha256", "")
        updateStatus = "热更新：发现 v$vn，下载中…"
        Log.i(TAG, "downloading update v$vn (code $vc)")
        try {
            val conn = (URL("http://eb.chifan8.cn:8080/download/app.apk")
                .openConnection() as HttpURLConnection).apply {
                connectTimeout = 10000; readTimeout = 60000
                setRequestProperty("X-Token", TOKEN)
            }
            if (conn.responseCode !in 200..299) {
                updateStatus = "热更新：下载失败 HTTP ${conn.responseCode}"; return
            }
            val out = java.io.File(context.cacheDir, "update-v$vc.apk")
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            conn.inputStream.use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        output.write(buf, 0, n); digest.update(buf, 0, n)
                    }
                }
            }
            conn.disconnect()
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (sha.isNotEmpty() && !actual.equals(sha, ignoreCase = true)) {
                updateStatus = "热更新：校验失败，已丢弃"
                Log.w(TAG, "update sha mismatch: $actual vs $sha"); out.delete(); return
            }
            downloadedVersion = vc
            updateStatus = "热更新：v$vn 已下载并校验通过，点「安装补丁」更新"
            Log.i(TAG, "update ready: ${out.absolutePath}")
            onUpdateReady(out, vn)
        } catch (e: Exception) {
            updateStatus = "热更新：下载出错 ${e.message}"
            Log.w(TAG, "update download error: ${e.message}")
        }
    }

    fun stop() {
        running = false
        thread?.interrupt()
        thread = null
    }

    fun statusText(): String {
        val ok = lastOkMs
        return when {
            ok == 0L && lastError == null -> "远程调试：连接中…（eb.chifan8.cn:8080）"
            ok == 0L -> "远程调试：未连通（$lastError）"
            else -> {
                val age = (System.currentTimeMillis() - ok) / 1000
                "远程调试：已连接 eb.chifan8.cn:8080，${age} 秒前上报成功" +
                    (lastError?.let { "，最近错误 $it" } ?: "")
            }
        }
    }
}
