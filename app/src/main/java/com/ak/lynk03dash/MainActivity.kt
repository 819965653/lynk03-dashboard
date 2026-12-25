package com.ak.lynk03dash

import android.app.Activity
import android.app.Presentation
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 车机投影设置（中控屏触摸操作，唯一入口，无模拟/预览界面）。
 *
 * 投影内容为原车真实信号（[VehicleDataProvider] 多通道读取），无模拟数据；
 * 读不到的信号显示 --。控制台下方为信号诊断区，逐项显示值/来源/状态。
 * 通过 Presentation 显示到仪表副屏（预期 displayId=2、1920x720、FLAG_PRESENTATION），
 * 并调用 DimNaviService 开关让原厂仪表图层让位。
 *
 * 安全与恢复：
 * - 不自动投影，必须手动点「开始投影」；
 * - 停止按钮、退出控制台、onDestroy、系统/原厂 dismiss 都会关开关恢复原厂；
 * - 投影 claim 持久化到 SharedPreferences（commit 同步写），进程被杀后
 *   下次打开控制台先释放残留开关；
 * - 开始前检查副屏，无副屏时明确提示、不崩溃；
 * - 投影开关状态读回（事务码 10）显示在控制台。
 */
class MainActivity : Activity() {
    companion object {
        private const val TAG = "Lynk03Dash"
        private const val PREFS = "dash_state"
        private const val KEY_PROJECTION_ACTIVE = "projection_active"
        private const val CLUSTER_DISPLAY_ID = 2
        private const val CLUSTER_W = 1920
        private const val CLUSTER_H = 720
    }

    private lateinit var statusView: TextView
    private lateinit var stateView: TextView
    private lateinit var startBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var diagView: TextView
    private lateinit var provider: VehicleDataProvider
    private lateinit var remoteView: TextView
    private var remoteDebug: RemoteDebug? = null
    private lateinit var updateView: TextView
    private lateinit var shizukuView: TextView
    private lateinit var installBtn: Button
    private var pendingApk: java.io.File? = null
    private val diagTick = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            try { diagView.text = provider.diagnosticsText() } catch (_: Throwable) {}
            if (::remoteView.isInitialized) remoteView.text = remoteDebug?.statusText() ?: ""
            if (::updateView.isInitialized) updateView.text = remoteDebug?.updateStatus ?: ""
            if (::shizukuView.isInitialized) shizukuView.text = remoteDebug?.shizukuStatus() ?: ""
            handler.postDelayed(this, 1000)
        }
    }
    private var presentation: Presentation? = null
    private var dashView: DashboardView? = null
    private val handler = Handler(Looper.getMainLooper())

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.i(TAG, "console onCreate MODEL=${Build.MODEL} DEVICE=${Build.DEVICE} " +
            "PRODUCT=${Build.PRODUCT} Android=${Build.VERSION.RELEASE} API=${Build.VERSION.SDK_INT}")

        // 上次若异常退出（进程被杀等）留下投影未释放，先释放，避免仪表被长期占用
        var recovered = false
        if (prefs().getBoolean(KEY_PROJECTION_ACTIVE, false)) {
            Log.w(TAG, "stale projection claim found, releasing switch on startup")
            DimProjection.setProjection(false)
            setClaim(false)
            recovered = true
        }

        // ---------- 设置界面：深色卡片式，大按钮适配车机触摸 ----------
        val bg = Color.rgb(8, 12, 20)
        val cardBg = Color.rgb(18, 26, 40)
        val accent = Color.rgb(77, 178, 255)
        fun rounded(fill: Int, stroke: Int? = null, radius: Int = 18) =
            android.graphics.drawable.GradientDrawable().apply {
                setColor(fill); cornerRadius = dp(radius).toFloat()
                if (stroke != null) setStroke(dp(1), stroke)
            }
        fun card(): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(cardBg, Color.rgb(38, 54, 78))
            setPadding(dp(24), dp(18), dp(24), dp(18))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8); bottomMargin = dp(8) }
        }
        fun title(text: String, size: Float = 20f, color: Int = Color.WHITE) = TextView(this).apply {
            this.text = text; textSize = size; setTextColor(color)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        fun body(text: String, size: Float = 16f, color: Int = Color.rgb(178, 196, 216)) =
            TextView(this).apply {
                this.text = text; textSize = size; setTextColor(color)
                setLineSpacing(0f, 1.25f)
            }
        fun actionButton(label: String, primary: Boolean, onClick: () -> Unit): Button =
            Button(this).apply {
                text = label; textSize = 21f; minHeight = dp(76)
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                background = rounded(
                    if (primary) Color.rgb(16, 92, 180) else Color.rgb(28, 40, 58),
                    if (primary) accent else Color.rgb(52, 72, 100), 16
                )
                setTextColor(Color.WHITE)
                stateListAnimator = null
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6); bottomMargin = dp(6) }
                setOnClickListener { onClick() }
            }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(24), dp(28), dp(28))
            setBackgroundColor(bg)
        }
        // 头部
        root.addView(title("领克 03 仪表", 32f))
        val ver = try { packageManager.getPackageInfo(packageName, 0).let { "v${it.versionName} (${it.versionCode})" } } catch (_: Exception) { "" }
        root.addView(body("2025 款 · 自定义仪表投影 · 原车真实信号 · $ver", 16f, accent).apply {
            setPadding(0, dp(4), 0, dp(6))
        })
        // 状态卡
        val statusCard = card()
        stateView = title("", 24f, Color.rgb(129, 212, 250))
        statusCard.addView(stateView)
        statusCard.addView(body(
            "⚠ 请停车操作。投影会覆盖原厂仪表（含报警灯）；读不到的信号显示 --，" +
            "未全部验证前行车中不要依赖本仪表。停止投影或退出本页即恢复原厂。",
            15f, Color.rgb(255, 193, 7)
        ).apply { setPadding(0, dp(8), 0, 0) })
        root.addView(statusCard)
        // 投影操作卡
        val projCard = card()
        projCard.addView(title("仪表投影"))
        startBtn = actionButton("▶  开始投影到仪表", true) { startProjection() }
        stopBtn = actionButton("■  停止投影（恢复原厂仪表）", false) { stopProjection("user") }
        projCard.addView(startBtn)
        projCard.addView(stopBtn)
        projCard.addView(actionButton("🎬  模拟预览（手机上看动态效果）", false) {
            startActivity(android.content.Intent(this, PreviewActivity::class.java))
        })
        projCard.addView(actionButton("刷新设备 / 副屏 / 投影状态", false) {
            refreshStatus("已刷新。")
        })
        root.addView(projCard)
        // 信号诊断卡
        val diagCard = card()
        diagCard.addView(title("信号诊断"))
        diagCard.addView(body("每秒刷新 · 逐项显示值 / 来源 / 状态，请截图回传", 14f).apply {
            setPadding(0, dp(2), 0, dp(8))
        })
        diagView = TextView(this).apply {
            textSize = 15f; setTextColor(Color.rgb(190, 225, 200))
            typeface = android.graphics.Typeface.MONOSPACE
            setLineSpacing(0f, 1.2f)
        }
        diagCard.addView(diagView)
        root.addView(diagCard)
        // 设备信息卡
        val infoCard = card()
        infoCard.addView(title("设备与副屏"))
        statusView = body("", 15f, Color.rgb(200, 215, 230)).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(0, dp(6), 0, 0)
        }
        infoCard.addView(statusView)
        root.addView(infoCard)
        // 远程调试卡
        val remoteCard = card()
        remoteCard.addView(title("远程调试"))
        remoteView = body("远程调试：连接中…", 15f, Color.rgb(129, 212, 250)).apply {
            setPadding(0, dp(6), 0, 0)
        }
        remoteCard.addView(remoteView)
        remoteCard.addView(body(
            "打开 App 后自动连接 eb.chifan8.cn:8080 上报诊断，可在网页远程查看并下发投影指令。",
            14f
        ).apply { setPadding(0, dp(4), 0, 0) })
        updateView = body("热更新：暂无新版本", 15f, Color.rgb(190, 225, 200)).apply {
            setPadding(0, dp(8), 0, 0)
        }
        remoteCard.addView(updateView)
        installBtn = actionButton("⬇  安装已下载的补丁", true) { installPendingApk() }
        installBtn.isEnabled = false; installBtn.alpha = 0.35f
        remoteCard.addView(installBtn)
        shizukuView = body("Shizuku：检测中…", 15f, Color.rgb(190, 225, 200)).apply {
            setPadding(0, dp(8), 0, 0)
        }
        remoteCard.addView(shizukuView)
        remoteCard.addView(actionButton("🔑  请求 Shizuku 授权", false) {
            remoteDebug?.requestShizuku()
        })
        root.addView(remoteCard)
        // 说明卡
        val helpCard = card()
        helpCard.addView(title("操作说明"))
        helpCard.addView(body(
            "1）停车、挂 P 档，先截图信号诊断区；\n" +
            "2）点「开始投影」，核对仪表车速 / 档位 / 油量与原厂是否一致，读不到的项应显示 --；\n" +
            "3）点「停止投影」确认原厂仪表恢复；\n" +
            "4）异常时退出 App 或重启车机即可恢复。",
            16f
        ).apply { setPadding(0, dp(6), 0, 0) })
        helpCard.addView(actionButton("退出（自动停止投影）", false) { finish() })
        root.addView(helpCard)
        setContentView(ScrollView(this).apply {
            setBackgroundColor(bg); addView(root)
        })

        provider = VehicleDataProvider(applicationContext)
        provider.start()
        remoteDebug = RemoteDebug(
            context = applicationContext,
            reportProvider = {
                org.json.JSONObject()
                    .put("device", "${Build.MODEL} ${Build.PRODUCT} Android ${Build.VERSION.RELEASE}")
                    .put("projecting", presentation != null)
                    .put("updateStatus", remoteDebug?.updateStatus ?: "")
                    .put("versionCode", try {
                        packageManager.getPackageInfo(packageName, 0).versionCode
                    } catch (_: Exception) { 0 })
                    .put("diagnostics", provider.diagnosticsText())
                    .put("info", displaysInfo())
            },
            onCommand = { cmd ->
                handler.post {
                    when (cmd) {
                        "start" -> startProjection()
                        "stop" -> stopProjection("remote")
                        "refresh" -> refreshStatus("远程刷新。")
                    }
                }
            },
            onUpdateReady = { file, vn ->
                handler.post {
                    pendingApk = file
                    installBtn.isEnabled = true; installBtn.alpha = 1f
                    refreshStatus("补丁 v$vn 已下载，点「安装已下载的补丁」更新（系统会弹安装确认）。")
                }
            }
        ).also { it.start() }
        requestSignalPermissions()
        handler.post(diagTick)
        refreshStatus(
            if (recovered) "已释放上次未关闭的投影开关，原厂仪表应已恢复。"
            else "就绪。投影默认关闭，点「开始投影」才开启。"
        )
    }

    /** 申请 dangerous 级车载权限（车速/能量）与定位（GPS 兜底）；拒绝也不崩溃。 */
    private fun requestSignalPermissions() {
        val wanted = arrayOf(
            "android.car.permission.CAR_SPEED",
            "android.car.permission.CAR_ENERGY",
            android.Manifest.permission.ACCESS_FINE_LOCATION
        ).filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) {
            Log.i(TAG, "requesting permissions: $wanted")
            try { requestPermissions(wanted.toTypedArray(), 1) }
            catch (e: Exception) { Log.w(TAG, "requestPermissions failed: ${e.message}") }
        }
    }

    /**
     * 授权结果回来后通知数据层补注册 GPS / 重试 AOSP 探测。
     * 之前缺这一步：首次启动时 provider 先于权限弹窗启动，GPS 兜底被永久跳过。
     */
    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = permissions.indices.filter {
            grantResults.getOrElse(it) { android.content.pm.PackageManager.PERMISSION_DENIED } ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        }.map { permissions[it].substringAfterLast('.') }
        Log.i(TAG, "onRequestPermissionsResult code=$requestCode granted=$granted")
        if (::provider.isInitialized) provider.onPermissionsChanged()
    }

    /** 调系统安装器安装已下载补丁（Android 要求用户确认，无法静默安装）。 */
    private fun installPendingApk() {
        val f = pendingApk
        if (f == null || !f.exists()) {
            refreshStatus("还没有下载好的补丁。"); return
        }
        try {
            val uri = android.net.Uri.parse("content://com.ak.lynk03dash.apk/${f.name}")
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "install apk failed", e)
            refreshStatus("调起安装器失败: ${e.message}。可能需在系统设置允许本 App 安装未知应用。")
        }
    }

    private fun prefs() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** claim 必须同步落盘：进程随时可能被杀，apply 异步写可能丢。 */
    private fun setClaim(active: Boolean) {
        prefs().edit().putBoolean(KEY_PROJECTION_ACTIVE, active).commit()
    }

    private fun displays(): List<Display> =
        (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).displays.toList()

    private fun displayDesc(d: Display): String {
        val flags = mutableListOf<String>()
        if (d.flags and Display.FLAG_PRESENTATION != 0) flags.add("PRESENTATION")
        if (d.flags and Display.FLAG_PRIVATE != 0) flags.add("PRIVATE")
        if (d.flags and Display.FLAG_SECURE != 0) flags.add("SECURE")
        return "displayId=${d.displayId} ${d.mode.physicalWidth}x${d.mode.physicalHeight}" +
            " name=${d.name} flags=${flags.joinToString(",").ifEmpty { "-" }}"
    }

    private fun displaysInfo(): String {
        val sb = StringBuilder()
        sb.append("设备: MODEL=${Build.MODEL} DEVICE=${Build.DEVICE} PRODUCT=${Build.PRODUCT}\n")
        sb.append("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        sb.append(" / 目标车机: 2025 领克03 geely_fx11 / CS11_A4 / Android 11\n")
        sb.append("DimNaviService: ${if (DimProjection.isServiceAvailable()) "存在" else "不存在（非亿咖通车机？）"}\n")
        sb.append("屏幕列表:\n")
        displays().forEach { sb.append("  ").append(displayDesc(it)).append("\n") }
        val cluster = findClusterDisplay()
        sb.append("仪表副屏候选: ${cluster?.let { displayDesc(it) } ?: "无"}\n")
        sb.append("投影开关读回: ${stateText(DimProjection.getProjectionState())}")
        return sb.toString()
    }

    private fun stateText(v: Int): String = when (v) {
        1 -> "1（开）"; 0 -> "0（关）"; else -> "$v（读不到）"
    }

    private fun refreshStatus(msg: String) {
        val projecting = presentation != null
        val readback = DimProjection.getProjectionState()
        stateView.text = if (projecting) "● 投影中（开关读回 ${stateText(readback)}）"
            else "○ 未投影（开关读回 ${stateText(readback)}）"
        startBtn.isEnabled = !projecting
        stopBtn.isEnabled = projecting
        startBtn.alpha = if (projecting) 0.35f else 1f
        stopBtn.alpha = if (projecting) 1f else 0.35f
        statusView.text = msg + "\n\n" + displaysInfo()
        Log.i(TAG, "status: $msg projecting=$projecting switchReadback=$readback")
        displays().forEach { Log.i(TAG, "display ${displayDesc(it)}") }
    }

    /**
     * 找仪表副屏：优先 displayId=2，其次任意非主屏的 PRESENTATION 屏，
     * 最后任意非主屏。找不到返回 null（调用方提示、不崩溃）。
     */
    private fun findClusterDisplay(): Display? {
        val all = displays()
        all.firstOrNull { it.displayId == CLUSTER_DISPLAY_ID }?.let { return it }
        all.firstOrNull {
            it.displayId != Display.DEFAULT_DISPLAY &&
                (it.flags and Display.FLAG_PRESENTATION) != 0
        }?.let { return it }
        return all.firstOrNull { it.displayId != Display.DEFAULT_DISPLAY }
    }

    private fun startProjection() {
        if (presentation != null) {
            refreshStatus("投影已在运行，先停止再重新开始。")
            return
        }
        val display = findClusterDisplay()
        if (display == null) {
            Log.w(TAG, "startProjection aborted: no secondary display")
            refreshStatus("✗ 没找到副屏（无 displayId=2 / PRESENTATION 屏），无法投影。" +
                "这台设备可能不是目标车机，或副屏未被系统暴露。请截图本页回传。")
            return
        }
        val w = display.mode.physicalWidth
        val h = display.mode.physicalHeight
        val sizeWarn = if (w != CLUSTER_W || h != CLUSTER_H)
            "注意：副屏是 ${w}x$h，与预期 ${CLUSTER_W}x$CLUSTER_H 不一致，画面将等比缩放（letterbox）。"
        else ""
        if (sizeWarn.isNotEmpty()) Log.w(TAG, sizeWarn)
        Log.i(TAG, "startProjection -> ${displayDesc(display)}")

        // 先落 claim 再开开关：中途进程被杀，下次启动也能释放残留
        setClaim(true)
        val switched = DimProjection.setProjection(true)
        try {
            val p = Presentation(this, display)
            // 车机投影：真实信号模式，无模拟数据；用 Presentation 的 context
            // 以匹配副屏的密度/资源
            val view = DashboardView(p.context)
            view.provider = provider
            p.setContentView(view)
            p.setOnDismissListener {
                // 被系统/原厂地图抢占 dismiss 时同步释放开关，避免状态不一致
                Log.w(TAG, "presentation dismissed externally, releasing switch")
                DimProjection.setProjection(false)
                setClaim(false)
                presentation = null
                dashView = null
                if (!isFinishing && !isDestroyed) {
                    refreshStatus("投影被系统关闭（可能原厂地图抢占），已释放开关，原厂仪表应已恢复。")
                }
            }
            p.show()
            presentation = p
            dashView = view
            Log.i(TAG, "presentation shown on displayId=${display.displayId} switchOk=$switched")
            refreshStatus(
                "✓ 投影已开启 -> displayId=${display.displayId}（${w}x$h），" +
                    "开关调用${if (switched) "成功" else "失败（原厂图层可能仍盖在上面，请截图回传）"}。" +
                    sizeWarn + "停车确认仪表画面；点「停止投影」恢复原厂。"
            )
            // 稍等系统生效后真正读回开关状态并给出结论（不再只是换一句文案）
            handler.postDelayed({
                if (presentation != null && !isFinishing && !isDestroyed) {
                    when (DimProjection.getProjectionState()) {
                        1 -> refreshStatus("投影运行中（开关读回 1，已确认生效）。停车观察，行车勿操作。")
                        0 -> refreshStatus("⚠ 画面已显示但开关读回 0：原厂图层可能未让位，请核对仪表并截图回传；点「停止投影」可恢复。")
                        else -> refreshStatus("投影运行中（开关状态读不到，见下方读回值）。停车观察，行车勿操作。")
                    }
                }
            }, 600)
        } catch (e: Exception) {
            Log.e(TAG, "startProjection failed", e)
            DimProjection.setProjection(false)
            setClaim(false)
            presentation = null
            dashView = null
            refreshStatus("✗ 开启投影失败: ${e.javaClass.simpleName}: ${e.message}，已释放开关。请截图回传。")
        }
    }

    private fun stopProjection(reason: String) {
        val wasProjecting = presentation != null
        val claimPersisted = prefs().getBoolean(KEY_PROJECTION_ACTIVE, false)
        val releaseSwitch = ProjectionPolicy.shouldReleaseSwitch(wasProjecting, claimPersisted)
        presentation?.setOnDismissListener(null)
        try { presentation?.dismiss() } catch (e: Exception) { Log.e(TAG, "dismiss failed", e) }
        presentation = null
        dashView = null
        // 开关是整机共享的：只有确实开启过投影（Presentation 存活或 claim 落盘）才写 0，
        // 否则「打开控制台看一眼就退出」会误关原厂导航正在使用的仪表图层。
        if (releaseSwitch) {
            DimProjection.setProjection(false)
            setClaim(false)
        } else {
            Log.i(TAG, "projection stop skipped switch release: never claimed (reason=$reason)")
        }
        Log.i(TAG, "projection stopped: reason=$reason wasProjecting=$wasProjecting released=$releaseSwitch")
        if (!isFinishing && !isDestroyed) {
            refreshStatus(
                if (releaseSwitch) "投影已停止，原厂仪表应已恢复（开关读回见上）。"
                else "未开启过投影，无需释放开关（未向 DimNaviService 写入任何状态）。"
            )
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        remoteDebug?.stop()
        if (::provider.isInitialized) provider.stop()
        stopProjection("onDestroy")
        super.onDestroy()
    }
}
