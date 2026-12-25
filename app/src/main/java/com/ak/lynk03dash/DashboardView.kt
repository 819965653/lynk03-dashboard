package com.ak.lynk03dash

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** 显示状态：全部可空，null=未知，界面显示 --/熄灭，绝不填假数据。
 *  真实模式由 VehicleDataProvider 填充；演示模式由内置模拟填充并标注。 */
data class DashState(
    var speedKmh: Float? = null, var rpm: Float? = null, var gear: String? = null,
    var fuelPct: Int? = null, var rangeKm: Int? = null, var coolantC: Int? = null,
    var doorOpen: BooleanArray = BooleanArray(4), var doorKnown: Boolean = false,
    var trunkOpen: Boolean? = null,
    var turnLeft: Boolean? = null, var turnRight: Boolean? = null,
    var seatBelt: Boolean? = null, var parkingBrake: Boolean? = null,
    var lowBeam: Boolean? = null, var autoHold: Boolean? = null,
    var tireWarn: Boolean? = null, var driveMode: String? = null,
    var outsideTempC: Int? = null, var speedLimitKmh: Int? = null,
    var odometerKm: Int? = null, var tripKm: Float? = null
)

enum class DashMode { REAL, DEMO }

/**
 * 定版仪表 UI（1920x720 设计坐标，letterbox 等比缩放）。
 * 底图 scene_sport：运动姿态晚霞场景（无刻度）。刻度完全程序渲染：
 * AI 烘焙刻度不对称、间距非线性、0 锚点标错，故弃用烘焙底图；
 * 左右弧严格镜像对称（同一椭圆 a/b、同一 80° 扫角、同一轨道/填充宽），
 * 值与角度线性对应，填充平头严格起于 0 刻度。
 * 静态层（底图+刻度轨道/刻度线/数字+暗角+玻璃卡基底+限速牌+指示灯）
 * 预渲染 Bitmap 缓存；动态填充每帧渲染。
 */
class DashboardView(context: Context) : View(context) {
    companion object {
        const val DW = 1920f; const val DH = 720f
        /** 填充三层：外光晕 50 / 主体 36 / 芯线 7（宽, 透明度, 是否用芯线渐变）。 */
        private val FILL_LAYERS = arrayOf(Triple(50f, 55, false), Triple(36f, 255, false), Triple(7f, 160, true))
    }

    val state = DashState()
    private data class Song(val title: String, val artist: String, val c0: Int, val c1: Int, val lyrics: List<String>)
    private val songs = listOf(
        Song("海阔天空", "Beyond", Color.rgb(22,24,68), Color.rgb(255,122,48),
            listOf("在人海之中，寻找那道属于自己的光","原谅我这一生不羁放纵爱自由","也会怕有一天会跌倒")),
        Song("夜空中最亮的星", "逃跑计划", Color.rgb(6,12,40), Color.rgb(64,160,255),
            listOf("夜空中最亮的星，能否听清","那仰望的人，心底的孤独和叹息","我祈祷拥有一颗透明的心灵")),
        Song("晴天", "周杰伦", Color.rgb(40,14,64), Color.rgb(255,105,180),
            listOf("故事的小黄花，从出生那年就飘着","童年的荡秋千，随记忆一直晃到现在","刮风这天，我试过握着你手"))
    )
    private var songIndex = 0; private var lyricIndex = 0
    private var songProgress = 0.38f; private var lyricTimer = 0f
    private var driveMode = "舒适"
    private var navDist = 300; private var navRoad = "滨江大道"; private var navEn = "Binjiang Ave"
    private var navRight = true
    private var elapsed = 0f; private var speedTarget = 86f
    private var gearAnimT = 1f; private var lastGearDemo = 0f; private var gearDemoIdx = 0
    private val gears = listOf("D","M","D","N","D","R","P","D")
    private var turnSide = 1 // 1右 -1左 0无，周期切换演示
    private var staticCache: Bitmap? = null

    private val handler = Handler(Looper.getMainLooper())
    private var running = false; private var lastTickMs = 0L
    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val now = System.currentTimeMillis()
            val dt = min(0.1f, (now - lastTickMs) / 1000f).coerceAtLeast(0.001f)
            lastTickMs = now
            elapsed += dt
            if (gearAnimT < 1f) gearAnimT = min(1f, gearAnimT + dt / 0.5f)
            if (mode == DashMode.DEMO) step(dt)
            else provider?.snapshot?.let { applySnapshot(it) }
            invalidate(); handler.postDelayed(this, 33)
        }
    }
    /** REAL=原车信号（车机投影，默认）；DEMO=演示数据（仅手机预览，界面明确标注）。 */
    var mode: DashMode = DashMode.REAL
        private set
    var provider: VehicleDataProvider? = null

    fun setMode(m: DashMode) {
        mode = m
        if (m == DashMode.DEMO) { // 演示初始值
            state.speedKmh = 86f; state.rpm = 2400f; setGear("D")
            state.fuelPct = 68; state.rangeKm = 412; state.coolantC = 90
            state.odometerKm = 28436; state.tripKm = 326.8f
            state.outsideTempC = 18; state.speedLimitKmh = 60
            state.seatBelt = true; state.parkingBrake = false
            state.lowBeam = true; state.autoHold = true; state.tireWarn = true
            state.doorKnown = true
        } else { // 真实模式先清空，等 provider 填充，杜绝残留假数据
            val keep = state.doorOpen
            state.speedKmh = null; state.rpm = null; state.gear = null
            state.fuelPct = null; state.rangeKm = null; state.coolantC = null
            state.odometerKm = null; state.tripKm = null
            state.outsideTempC = null; state.speedLimitKmh = null
            state.seatBelt = null; state.parkingBrake = null
            state.lowBeam = null; state.autoHold = null; state.tireWarn = null
            state.turnLeft = null; state.turnRight = null
            state.trunkOpen = null; state.doorKnown = false
            state.doorOpen = keep
        }
        invalidate()
    }

    private fun applySnapshot(snap: VehicleSnapshot) {
        val prevGear = state.gear
        state.speedKmh = snap.speedKmh; state.rpm = snap.rpm
        state.gear = snap.gear
        if (snap.gear != null && snap.gear != prevGear) gearAnimT = 0f
        state.fuelPct = snap.fuelPct; state.rangeKm = snap.rangeKm
        state.coolantC = snap.coolantC; state.odometerKm = snap.odometerKm
        state.tripKm = snap.tripKm; state.doorOpen = snap.doorOpen
        state.doorKnown = snap.doorKnown; state.trunkOpen = snap.trunkOpen
        state.turnLeft = snap.turnLeft; state.turnRight = snap.turnRight
        state.seatBelt = snap.seatBelt; state.parkingBrake = snap.parkingBrake
        state.lowBeam = snap.lowBeam; state.autoHold = snap.autoHold
        state.tireWarn = snap.tireWarn; state.driveMode = snap.driveMode
        state.outsideTempC = snap.outsideTempC
        state.speedLimitKmh = snap.speedLimitKmh
    }

    init { isClickable = true }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); running = true
        lastTickMs = System.currentTimeMillis(); handler.post(tick) }
    override fun onDetachedFromWindow() { running = false; handler.removeCallbacks(tick); super.onDetachedFromWindow() }

    private fun step(dt: Float) {
        if (Random.nextFloat() < dt * 0.22f) speedTarget = Random.nextInt(0, 121).toFloat()
        val sine = 62f + 48f * sin(elapsed * 0.11f)
        val target = (speedTarget * 0.6f + sine * 0.4f).coerceIn(0f, 120f)
        state.speedKmh = (state.speedKmh ?: 0f) + (target - (state.speedKmh ?: 0f)) * min(1f, dt * 0.55f)
        state.speedKmh = (state.speedKmh ?: 0f).coerceIn(0f, 120f)
        val rpmT = 780f + (state.speedKmh ?: 0f) * 27f + if (state.gear == "M") 1100f else 0f
        state.rpm = (state.rpm ?: 800f) + (rpmT - (state.rpm ?: 800f)) * min(1f, dt * 3f)
        navDist -= max(0, ((state.speedKmh ?: 0f) / 3.6f * dt).toInt())
        if (navDist <= 0) { navDist = Random.nextInt(250, 1500); navRight = !navRight
            val roads = listOf("滨江大道" to "Binjiang Ave","中山路" to "Zhongshan Rd","环城快速路" to "Ring Expressway","学府街" to "Xuefu St")
            val r = roads.random(); navRoad = r.first; navEn = r.second }
        songProgress += dt / 210f; lyricTimer += dt
        if (lyricTimer > 3.4f) { lyricTimer = 0f; lyricIndex = (lyricIndex + 1) % songs[songIndex].lyrics.size }
        if (songProgress >= 1f) nextSong()
        turnSide = when ((elapsed / 6f).toInt() % 3) { 0 -> 1; 1 -> -1; else -> 0 }
        state.turnLeft = turnSide == -1; state.turnRight = turnSide == 1
        if (elapsed - lastGearDemo > 14f) { lastGearDemo = elapsed
            gearDemoIdx = (gearDemoIdx + 1) % gears.size; setGear(gears[gearDemoIdx]) }
    }

    fun setGear(g: String) { state.gear = g; gearAnimT = 0f
        driveMode = when (g) { "M" -> "运动"; "R" -> "倒车"; "P" -> "驻车"; "N" -> "空档"; else -> "舒适" } }
    fun nextSong() { songIndex = (songIndex + 1) % songs.size; lyricIndex = 0; songProgress = 0f }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (mode != DashMode.DEMO) return true // 真实模式不接受触摸改数据
        if (e.action != MotionEvent.ACTION_DOWN) return true
        val s = min(width / DW, height / DH)
        val x = (e.x - (width - DW * s) / 2f) / s; val y = (e.y - (height - DH * s) / 2f) / s
        when {
            x in 1090f..1210f && y in 130f..250f -> {
                val order = listOf("P","R","N","D","M")
                setGear(order[(order.indexOf(state.gear) + 1) % order.size]); lastGearDemo = elapsed }
            x in 1256f..1652f && y in 240f..450f -> nextSong()
            x in 312f..604f && y in 270f..421f -> navDist = 300
        }
        return true
    }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif", Typeface.NORMAL) }
    private fun bold() { tp.typeface = Typeface.create("sans-serif", Typeface.BOLD) }
    private fun normal() { tp.typeface = Typeface.create("sans-serif", Typeface.NORMAL) }
    private fun alpha(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))
    private fun mix(a: Int, b: Int, t: Float): Int { val tt = t.coerceIn(0f, 1f)
        return Color.rgb((Color.red(a)+(Color.red(b)-Color.red(a))*tt).toInt(),
            (Color.green(a)+(Color.green(b)-Color.green(a))*tt).toInt(),
            (Color.blue(a)+(Color.blue(b)-Color.blue(a))*tt).toInt()) }
    private fun grad(stops: List<Pair<Float,Int>>, t: Float): Int {
        if (t <= stops[0].first) return stops[0].second
        for (i in 0 until stops.size - 1) { val (p0,c0)=stops[i]; val (p1,c1)=stops[i+1]
            if (t <= p1) return mix(c0, c1, (t-p0)/max(p1-p0,1e-6f)) }
        return stops.last().second }

    // 刻度系统：借鉴开源库 anastr/SpeedView（Apache-2.0）PointerSpeedometer
    // 的绘制方法（椭圆 RectF + Canvas.drawArc + 恒定 strokeWidth + 渐变），
    // 自行实现，未复制其代码。左右严格镜像：中心 x=960∓550、a=260、b=334、
    // cy=345、扫角 80°（左 140°→220°，右 40°→-40°），轨道宽 46、填充宽 36。
    // 几何常量与算法在 DashLogic.GaugeGeometry（纯函数，可 JVM 单测）。
    private fun gaugeOval(side: Float) = RectF(
        GaugeGeometry.centerX(side) - GaugeGeometry.RADIUS_X, GaugeGeometry.CENTER_Y - GaugeGeometry.RADIUS_Y,
        GaugeGeometry.centerX(side) + GaugeGeometry.RADIUS_X, GaugeGeometry.CENTER_Y + GaugeGeometry.RADIUS_Y
    )
    private fun gaugeStart(side: Float) = GaugeGeometry.startAngle(side)
    private fun gaugeSweep(side: Float) = GaugeGeometry.sweepAngle(side)
    private fun gaugePoint(side: Float, f: Float): FloatArray = GaugeGeometry.point(side, f)
    private fun offsetArcPath(side: Float, offset: Float): Path {
        val path = Path()
        for (i in 0..160) {
            val pt = gaugePoint(side, i / 160f)
            val x = pt[0] + pt[2] * offset; val y = pt[1] + pt[3] * offset
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        return path
    }
    /** 静态刻度：轨道凹槽 + 三级刻度线 + 数字（预渲染进静态层）。 */
    private fun drawGaugeStatic(c: Canvas, side: Float, vmax: Float, labels: List<Float>,
                                minor: Float, mid: Float, redFrom: Float = 1e9f) {
        val oval = gaugeOval(side); val start = gaugeStart(side); val sweep = gaugeSweep(side)
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.BUTT; p.shader = null
        p.strokeWidth = 56f; p.color = Color.argb(130, 0, 0, 0)
        p.setShadowLayer(14f, 0f, 5f, Color.argb(130, 0, 0, 0))
        c.drawArc(oval, start, sweep, false, p); p.clearShadowLayer()
        p.strokeWidth = 50f; p.color = Color.argb(95, 110, 135, 160)
        c.drawArc(oval, start, sweep, false, p)
        p.strokeWidth = 46f; p.color = Color.argb(238, 9, 15, 25)
        c.drawArc(oval, start, sweep, false, p)
        if (redFrom < vmax) { // 红区段（轨道上）
            p.color = Color.argb(225, 96, 20, 26)
            c.drawArc(oval, start + sweep * (redFrom / vmax),
                sweep * (1f - redFrom / vmax), false, p)
        }
        p.strokeWidth = 2.2f; p.color = Color.argb(70, 190, 215, 240)
        c.drawPath(offsetArcPath(side, 21.5f), p)
        p.color = Color.argb(110, 200, 228, 255)
        c.drawPath(offsetArcPath(side, -21.5f), p)
        // 刻度线三级：长(带数字)/中/短，沿弧按值均匀（角度线性）
        val steps = Math.round(vmax / minor)
        for (i in 0..steps) {
            val v = i * minor
            val isLabel = labels.any { abs(it - v) < 1e-4f }
            val isMid = abs(v / mid - Math.round(v / mid)) < 1e-4f
            val len: Float; val w: Float; val a: Int
            when { isLabel -> { len = 22f; w = 4.2f; a = 240 }
                   isMid -> { len = 15f; w = 3.2f; a = 200 }
                   else -> { len = 9f; w = 2.2f; a = 150 } }
            val pt = gaugePoint(side, v / vmax)
            p.strokeWidth = w
            p.color = if (v >= redFrom) Color.rgb(255, 84, 84)
                      else Color.argb(a, 235, 244, 252)
            c.drawLine(pt[0] + pt[2] * 26f, pt[1] + pt[3] * 26f,
                       pt[0] + pt[2] * (26f + len), pt[1] + pt[3] * (26f + len), p)
        }
        // 数字：左右镜像位置、同一字号
        tp.textAlign = Paint.Align.CENTER; bold(); tp.textSize = 30f
        for (v in labels) {
            val pt = gaugePoint(side, v / vmax)
            tp.color = if (v >= redFrom) Color.rgb(255, 110, 110)
                       else Color.rgb(240, 247, 253)
            c.drawText(v.toInt().toString(), pt[0] + pt[2] * 78f,
                       pt[1] + pt[3] * 78f + 10f, tp)
        }
        p.style = Paint.Style.FILL
    }
    /** 动态填充：平头严格起于 0 刻度，恒宽，渐变+光晕+末端发光点。 */
    private fun drawGaugeFill(c: Canvas, side: Float, value: Float, vmax: Float,
                              stops: List<Pair<Float,Int>>, core: List<Pair<Float,Int>>,
                              redFrom: Float = 1e9f) {
        val f1 = (value / vmax).coerceIn(0f, 1f); if (f1 <= 0f) return
        val oval = gaugeOval(side); val start = gaugeStart(side)
        val sweep = gaugeSweep(side) * f1
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.BUTT; p.shader = null
        for ((w, a, useCore) in FILL_LAYERS) {
            p.strokeWidth = w
            val segs = 48
            for (i in 0 until segs) {
                val f0 = i.toFloat() / segs; val t = f0 + 0.5f / segs
                var col = grad(if (useCore) core else stops, t)
                val v = value * t
                if (v > redFrom) col = mix(col, Color.rgb(255,45,45),
                    ((v - redFrom) / 1.5f).coerceIn(0f, 1f))
                p.color = alpha(col, a)
                // 重叠只朝末端方向，起点保持精确平头对齐 0 刻度
                c.drawArc(oval, start + sweep * f0,
                    sweep / segs + if (sweep > 0) 0.6f else -0.6f, false, p)
            }
            val pt = gaugePoint(side, f1)
            var endCol = grad(if (useCore) core else stops, 1f)
            if (value > redFrom) endCol = mix(endCol, Color.rgb(255,45,45),
                ((value - redFrom) / 1.5f).coerceIn(0f, 1f))
            p.style = Paint.Style.FILL; p.color = alpha(endCol, a)
            c.drawCircle(pt[0], pt[1], w / 2f, p)
            p.style = Paint.Style.STROKE
        }
        val pt = gaugePoint(side, f1)
        p.style = Paint.Style.FILL
        p.color = alpha(grad(stops, 1f), 110); c.drawCircle(pt[0], pt[1], 17f, p)
        p.color = grad(core, 1f); c.drawCircle(pt[0], pt[1], 9f, p)
        p.color = Color.WHITE; c.drawCircle(pt[0], pt[1], 4f, p)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        val s = min(width / DW, height / DH)
        canvas.save(); canvas.translate((width-DW*s)/2f, (height-DH*s)/2f); canvas.scale(s, s)
        canvas.clipRect(0f,0f,DW,DH)
        if (staticCache == null) staticCache = buildStatic()
        canvas.drawBitmap(staticCache!!, 0f, 0f, null)
        drawGaugeFill(canvas, -1f, state.speedKmh ?: 0f, 240f,
            listOf(0f to Color.rgb(10,90,255),0.55f to Color.rgb(30,170,255),1f to Color.rgb(90,235,255)),
            listOf(0f to Color.rgb(120,210,255),1f to Color.rgb(225,252,255)))
        drawGaugeFill(canvas, 1f, (state.rpm ?: 0f)/1000f, 8f,
            listOf(0f to Color.rgb(255,110,0),0.55f to Color.rgb(255,165,10),1f to Color.rgb(255,215,60)),
            listOf(0f to Color.rgb(255,190,90),1f to Color.rgb(255,246,205)), redFrom = 6.5f)
        if (mode == DashMode.DEMO) { drawNavContent(canvas); drawLyricsContent(canvas) }
        else { drawNavPlaceholder(canvas); drawMusicPlaceholder(canvas) }
        drawLimitSign(canvas); drawTelltales(canvas); drawDoorIcon(canvas)
        drawCoolant(canvas); drawOdometer(canvas); drawTemp(canvas)
        if (mode == DashMode.DEMO) drawDemoLabel(canvas)
        // 真实模式下安全相关指示灯读不到时，必须在画面上明确告知（不能画成「灭」）
        if (mode == DashMode.REAL && TelltaleLogic.criticalUnknown(
                state.seatBelt, state.parkingBrake, state.lowBeam, state.autoHold, state.tireWarn)) {
            drawUnknownBanner(canvas)
        }
        drawSpeedGear(canvas); drawFuel(canvas); drawClock(canvas)
        canvas.restore()
    }

    private fun buildStatic(): Bitmap {
        val bmp = Bitmap.createBitmap(1920, 720, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val bg = BitmapFactory.decodeResource(resources, R.drawable.scene_sport)
        if (bg != null) c.drawBitmap(bg, Rect(0,0,bg.width,bg.height), RectF(0f,0f,DW,DH), Paint(Paint.FILTER_BITMAP_FLAG))
        // 顶部/底部压暗（中央强、刻度列弱，简化羽化）
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f,0f,0f,330f, Color.argb(150,2,4,10), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.drawRect(330f,0f,1590f,330f,p)
        p.shader = LinearGradient(0f,545f,0f,720f, Color.TRANSPARENT, Color.argb(165,2,4,10), Shader.TileMode.CLAMP)
        c.drawRect(0f,545f,DW,720f,p); p.shader = null
        drawGaugeStatic(c, -1f, 240f, listOf(0f,60f,120f,180f,240f), 10f, 30f)
        drawGaugeStatic(c, 1f, 8f, (0..8).map { it.toFloat() }, 0.25f, 0.5f, redFrom = 6.5f)
        val rp = gaugePoint(1f, 0f)
        tp.textAlign = Paint.Align.CENTER; normal(); tp.textSize = 19f
        tp.color = Color.rgb(196,214,232)
        c.drawText("x1000 r/min", rp[0] + rp[2] * 78f, rp[1] + rp[3] * 78f + 50f, tp)
        glassCard(c, RectF(312f,270f,604f,421f)); glassCard(c, RectF(1256f,240f,1652f,450f))
        return bmp
    }

    private fun glassCard(c: Canvas, r: RectF) {
        // 玻璃近似：半透明纵向渐变 + 斜向光泽 + 高光描边（无真实背景模糊）
        p.style = Paint.Style.FILL; p.color = Color.argb(120,0,0,0)
        c.drawRoundRect(RectF(r.left,r.top+12f,r.right,r.bottom+12f),20f,20f,p)
        p.shader = LinearGradient(0f,r.top,0f,r.bottom,
            intArrayOf(Color.argb(96,52,78,108),Color.argb(128,22,38,60),Color.argb(168,6,12,24)),
            floatArrayOf(0f,0.45f,1f), Shader.TileMode.CLAMP)
        c.drawRoundRect(r,20f,20f,p); p.shader = null
        c.save(); val clip = Path().apply { addRoundRect(r,20f,20f,Path.Direction.CW) }; c.clipPath(clip)
        p.color = Color.argb(34,255,255,255)
        val sheen = Path().apply { moveTo(r.left+r.width()*0.25f,r.bottom); lineTo(r.left+r.width()*0.62f,r.top)
            lineTo(r.left+r.width()*0.85f,r.top); lineTo(r.left+r.width()*0.48f,r.bottom); close() }
        c.drawPath(sheen,p)
        p.shader = LinearGradient(0f,r.top,0f,r.top+r.height()*0.42f, Color.argb(52,255,255,255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.drawRect(r,p); p.shader = null; c.restore()
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f; p.color = Color.argb(130,190,224,252)
        c.drawRoundRect(r,20f,20f,p)
        p.strokeWidth = 2.2f; p.color = Color.argb(215,255,255,255)
        c.drawLine(r.left+16f,r.top+0.8f,r.right-16f,r.top+0.8f,p)
        p.color = Color.argb(150,225,244,255); c.drawLine(r.left+0.8f,r.top+16f,r.left+0.8f,r.bottom-20f,p)
        p.color = Color.argb(170,2,6,12); c.drawLine(r.left+16f,r.bottom-0.8f,r.right-16f,r.bottom-0.8f,p)
        p.style = Paint.Style.FILL
    }

    private fun progress(c: Canvas, x0: Float, x1: Float, y: Float, frac: Float, stops: List<Pair<Float,Int>>) {
        p.style = Paint.Style.FILL; p.color = Color.argb(80,110,132,155)
        c.drawRoundRect(RectF(x0,y,x1,y+5f),2.5f,2.5f,p)
        val ex = x0 + (x1-x0)*frac.coerceIn(0f,1f)
        p.shader = LinearGradient(x0,0f,ex,0f, grad(stops,0f), grad(stops,1f), Shader.TileMode.CLAMP)
        if (ex > x0) c.drawRoundRect(RectF(x0,y,ex,y+5f),2.5f,2.5f,p)
        p.shader = null; p.color = Color.rgb(240,248,255); c.drawCircle(ex,y+2.5f,6f,p)
    }

    private fun drawNavPlaceholder(c: Canvas) {
        tp.textAlign = Paint.Align.CENTER; normal(); tp.textSize = 24f
        tp.color = Color.rgb(170,196,220)
        c.drawText("导航未连接", 458f, 338f, tp)
        tp.textSize = 19f; tp.color = Color.rgb(130,156,182)
        c.drawText("等待导航数据", 458f, 370f, tp)
    }
    private fun drawMusicPlaceholder(c: Canvas) {
        tp.textAlign = Paint.Align.CENTER; normal(); tp.textSize = 24f
        tp.color = Color.rgb(170,196,220)
        c.drawText("音乐未连接", 1454f, 338f, tp)
        tp.textSize = 19f; tp.color = Color.rgb(130,156,182)
        c.drawText("等待播放信息", 1454f, 370f, tp)
    }
    private fun drawDemoLabel(c: Canvas) {
        p.style = Paint.Style.FILL; p.color = Color.argb(170,120,70,0)
        c.drawRoundRect(RectF(862f,18f,1058f,56f),19f,19f,p)
        tp.textAlign = Paint.Align.CENTER; bold(); tp.textSize = 24f
        tp.color = Color.rgb(255,214,120)
        c.drawText("演示数据", 960f, 45f, tp)
    }
    /** 真实模式下报警信号未接入的常驻提示（顶部居中，避开码表/转向灯/油量区）。 */
    private fun drawUnknownBanner(c: Canvas) {
        p.style = Paint.Style.FILL; p.color = Color.argb(178, 96, 54, 0)
        c.drawRoundRect(RectF(772f,16f,1148f,58f),21f,21f,p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f; p.color = Color.argb(150, 255, 196, 82)
        c.drawRoundRect(RectF(772f,16f,1148f,58f),21f,21f,p); p.style = Paint.Style.FILL
        tp.textAlign = Paint.Align.CENTER; bold(); tp.textSize = 22f
        tp.color = Color.rgb(255,214,120)
        c.drawText("报警信号未接入 · 请勿行车依赖", 960f, 44f, tp)
    }
    private fun drawNavContent(c: Canvas) {
        val dir = if (navRight) 1f else -1f
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
        for ((w,a) in listOf(22f to 70, 12f to 255)) { p.strokeWidth = w; p.color = Color.argb(a,62,222,150)
            val path = Path().apply { moveTo(358f,382f); lineTo(358f,326f); lineTo(358f+40f*dir,326f) }
            c.drawPath(path,p) }
        p.style = Paint.Style.FILL; p.color = Color.rgb(62,222,150)
        val head = Path().apply { moveTo(358f+30f*dir,303f); lineTo(358f+71f*dir,326f); lineTo(358f+30f*dir,349f); close() }
        c.drawPath(head,p)
        tp.textAlign = Paint.Align.LEFT; bold(); tp.color = Color.WHITE; tp.textSize = 46f
        val dist = if (navDist >= 1000) String.format(Locale.US, "%.1f", navDist/1000f) else navDist.toString()
        c.drawText(dist, 444f, 318f, tp)
        normal(); tp.textSize = 27f; tp.color = Color.rgb(224,236,248)
        c.drawText(if (navDist>=1000) "km" else "m", 444f+tp.measureText(dist)*1.9f, 318f, tp)
        tp.textSize = 23f; tp.color = Color.rgb(214,228,242); c.drawText(navRoad,444f,354f,tp)
        tp.textSize = 19f; tp.color = Color.rgb(158,180,204); c.drawText(navEn,444f,382f,tp)
        val frac = 1f - (navDist % 500)/500f
        progress(c,444f,577f,398f,frac,listOf(0f to Color.rgb(24,160,104),1f to Color.rgb(96,240,168)))
    }

    private fun drawLyricsContent(c: Canvas) {
        val song = songs[songIndex]; val cover = RectF(1284f,276f,1380f,372f)
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f,cover.top,0f,cover.bottom, song.c0, song.c1, Shader.TileMode.CLAMP)
        c.drawRoundRect(cover,12f,12f,p); p.shader = null
        p.color = Color.argb(235,255,226,166); c.drawCircle(cover.centerX(),cover.centerY()+14f,15f,p)
        p.color = Color.argb(120,14,22,52); c.drawRect(cover.left,cover.centerY()+20f,cover.right,cover.bottom,p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.4f; p.color = Color.argb(140,255,255,255)
        c.drawRoundRect(cover,12f,12f,p); p.style = Paint.Style.FILL
        tp.textAlign = Paint.Align.LEFT; bold(); tp.color = Color.rgb(244,248,252); tp.textSize = 26f
        var title = "${song.title} — ${song.artist}"
        while (tp.measureText(title) > 228f && title.length > 4) title = title.dropLast(1)
        c.drawText(title,1396f,311f,tp)
        normal(); tp.textSize = 25f; tp.color = Color.rgb(206,222,238)
        var lyric = song.lyrics[lyricIndex]
        while (tp.measureText(lyric) > 228f && lyric.length > 4) lyric = lyric.dropLast(1)
        c.drawText(lyric,1400f,359f,tp)
        progress(c,1400f,1624f,408f,songProgress,listOf(0f to Color.rgb(96,170,250),1f to Color.rgb(190,232,255)))
    }

    private fun gearColor(g: String) = when(g){ "D"->Color.rgb(77,178,255); "R"->Color.rgb(255,180,84)
        "N"->Color.rgb(201,214,226); "P"->Color.rgb(255,90,90); "M"->Color.rgb(255,59,107); else->Color.WHITE }

    private fun turnArrow(c: Canvas, cx: Float, cy: Float, dir: Float, lit: Boolean) {
        p.style = Paint.Style.FILL
        p.color = if (lit) Color.rgb(84,242,166) else Color.argb(150,26,74,52)
        val path = Path().apply { moveTo(cx-dir*26f,cy-13f); lineTo(cx+dir*4f,cy-13f); lineTo(cx+dir*4f,cy-27f)
            lineTo(cx+dir*30f,cy); lineTo(cx+dir*4f,cy+27f); lineTo(cx+dir*4f,cy+13f); lineTo(cx-dir*26f,cy+13f); close() }
        c.drawPath(path,p)
    }

    private fun drawSpeedGear(c: Canvas) {
        val blink = (elapsed*1.6f)%1f < 0.55f
        turnArrow(c,782f,128f,-1f, blink && state.turnLeft == true)
        turnArrow(c,1148f,112f,1f, blink && state.turnRight == true)
        tp.textAlign = Paint.Align.CENTER; normal(); tp.color = Color.rgb(228,238,248); tp.textSize = 30f
        c.drawText(if (mode == DashMode.DEMO) driveMode else (state.driveMode ?: "--"),768f,262f,tp)
        bold(); tp.color = Color.WHITE
        tp.setShadowLayer(26f,0f,0f,Color.argb(130,130,200,255))
        if (state.speedKmh != null) {
            // 三位数车速按实测宽度自适应缩小，避免压住右侧 km/h 与档位徽章
            val txt = state.speedKmh!!.toInt().toString()
            tp.textSize = SpeedLayout.MAX_TEXT_SIZE
            tp.textSize = SpeedLayout.fitTextSize(tp.measureText(txt))
            c.drawText(txt, SpeedLayout.CENTER_X, SpeedLayout.BASELINE_Y, tp)
        } else { tp.textSize = 170f; c.drawText("--", SpeedLayout.CENTER_X, 262f, tp) }
        tp.clearShadowLayer()
        tp.textAlign = Paint.Align.LEFT; normal(); tp.textSize = 30f; tp.color = Color.rgb(228,238,248)
        c.drawText("km/h",1108f,274f,tp)
        // 档位徽章 pop 动画 + 变色
        val gearText = state.gear ?: "--"; val gc = gearColor(state.gear ?: ""); val t = gearAnimT
        val scale = when { t<0.45f -> 0.55f+0.67f*(1f-(1f-t/0.45f)*(1f-t/0.45f))
            t<0.7f -> 1.22f-0.26f*((t-0.45f)/0.25f); else -> 0.96f+0.04f*((t-0.7f)/0.3f) }
        val a = (min(1f,t/0.35f)*255).toInt()
        c.save(); c.translate(1150f,190f+(1f-min(1f,t/0.45f))*20f); c.scale(scale,scale)
        val badge = RectF(-46f,-48f,46f,48f)
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f,-48f,0f,48f, alpha(mix(gc,Color.WHITE,0.25f),a/2), alpha(gc,a/3), Shader.TileMode.CLAMP)
        c.drawRoundRect(badge,16f,16f,p); p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.color = alpha(gc,a)
        p.setShadowLayer(18f,0f,0f,alpha(gc,a)); c.drawRoundRect(badge,16f,16f,p); p.clearShadowLayer()
        p.style = Paint.Style.FILL
        tp.textAlign = Paint.Align.CENTER; bold(); tp.color = alpha(mix(gc,Color.WHITE,0.45f),a)
        tp.textSize = if (gearText.length > 1) 52f else 84f
        c.drawText(gearText,0f,30f,tp); c.restore()
    }

    private fun drawFuel(c: Canvas) {
        // 右上无边界油量
        p.style = Paint.Style.STROKE; p.strokeWidth = 3.2f; p.color = Color.rgb(244,248,252)
        c.drawRoundRect(RectF(1612f,30f,1635f,61f),3f,3f,p)
        p.style = Paint.Style.FILL; c.drawRect(1617f,35f,1630f,45f,p)
        p.style = Paint.Style.STROKE
        val hose = Path().apply { moveTo(1635f,39f); lineTo(1643f,46f); lineTo(1643f,59f) }; c.drawPath(hose,p)
        p.style = Paint.Style.FILL
        tp.textAlign = Paint.Align.LEFT; bold(); tp.color = Color.WHITE; tp.textSize = 36f
        tp.setShadowLayer(8f,0f,0f,Color.argb(120,130,205,255))
        c.drawText(state.fuelPct?.let { "$it%" } ?: "--%",1656f,58f,tp); tp.clearShadowLayer()
        tp.textAlign = Paint.Align.RIGHT; normal(); tp.textSize = 21f; tp.color = Color.rgb(222,236,250)
        c.drawText("续航 ${state.rangeKm?.toString() ?: "--"} km",1866f,54f,tp)
        val bx0=1612f; val bx1=1866f; val by=74f
        p.color = Color.argb(200,52,74,98); c.drawRoundRect(RectF(bx0,by,bx1,by+10f),5f,5f,p)
        val ex = bx0+(bx1-bx0)*(state.fuelPct ?: 0)/100f
        val low = (state.fuelPct ?: 100) <= 15
        if (state.fuelPct != null) {
        p.shader = LinearGradient(bx0,0f,ex,0f,
            if (low) Color.rgb(220,60,50) else Color.rgb(24,118,220),
            if (low) Color.rgb(255,120,90) else Color.rgb(150,236,255), Shader.TileMode.CLAMP)
        c.drawRoundRect(RectF(bx0,by,ex,by+10f),5f,5f,p); p.shader = null }
        p.color = Color.argb(160,10,24,40)
        for (tt in listOf(0.25f,0.5f,0.75f)) { val tx=bx0+(bx1-bx0)*tt; c.drawRect(tx,by+1.5f,tx+1.6f,by+8.5f,p) }
        if (state.fuelPct != null) { p.color = Color.rgb(245,252,255); c.drawCircle(ex,by+5f,5f,p) }
    }

    private fun drawClock(c: Canvas) {
        val cal = Calendar.getInstance()
        tp.textAlign = Paint.Align.LEFT; bold(); tp.color = Color.rgb(240,246,252); tp.textSize = 32f
        c.drawText(String.format(Locale.US, "%02d:%02d",cal.get(Calendar.HOUR_OF_DAY),cal.get(Calendar.MINUTE)),56f,63f,tp)
    }
    private fun drawTemp(c: Canvas) {
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f; p.color = Color.argb(170,150,172,198)
        c.drawLine(172f,34f,172f,70f,p)
        p.strokeWidth = 4.5f; p.color = Color.rgb(150,212,255); c.drawLine(214f,35f,214f,58f,p)
        p.strokeWidth = 3.5f; c.drawCircle(214f,62f,9f,p)
        p.style = Paint.Style.FILL; c.drawCircle(214f,62f,3.5f,p)
        tp.textAlign = Paint.Align.LEFT; normal(); tp.color = Color.rgb(214,230,244); tp.textSize = 32f
        c.drawText(state.outsideTempC?.let { "$it°C" } ?: "--°C",238f,63f,tp)
    }
    private fun drawLimitSign(c: Canvas) {
        val limit = state.speedLimitKmh ?: return
        p.style = Paint.Style.FILL; p.color = Color.argb(150,0,0,0); c.drawCircle(460f,488f,42f,p)
        p.color = Color.rgb(250,252,254); c.drawCircle(458f,482f,42f,p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 9f; p.color = Color.rgb(236,40,48)
        c.drawCircle(458f,482f,37f,p); p.style = Paint.Style.FILL
        tp.textAlign = Paint.Align.CENTER; bold(); tp.color = Color.rgb(16,20,28); tp.textSize = 42f
        c.drawText(limit.toString(),458f,497f,tp)
        tp.textAlign = Paint.Align.LEFT; normal(); tp.color = Color.rgb(214,230,244); tp.textSize = 24f
        c.drawText("限速",514f,490f,tp)
    }
    private fun drawCoolant(c: Canvas) {
        tp.textAlign = Paint.Align.LEFT; normal(); tp.color = Color.rgb(196,216,238); tp.textSize = 20f
        c.drawText("水温",56f,636f,tp)
        p.style = Paint.Style.STROKE; p.strokeWidth = 4f; p.color = Color.rgb(170,208,240)
        c.drawLine(68f,650f,68f,668f,p); p.strokeWidth = 3f; c.drawCircle(68f,671f,7f,p)
        p.style = Paint.Style.FILL; c.drawCircle(68f,671f,3.2f,p)
        val gx0=92f; val gx1=300f; val gy=660f
        p.shader = LinearGradient(gx0,0f,gx1,0f,
            intArrayOf(Color.rgb(60,155,255),Color.rgb(120,220,210),Color.rgb(255,84,64)),
            floatArrayOf(0f,0.55f,1f), Shader.TileMode.CLAMP)
        c.drawRoundRect(RectF(gx0,gy,gx1,gy+9f),4.5f,4.5f,p); p.shader = null
        val frac = state.coolantC?.let { ((it - 40) / 90f).coerceIn(0f, 1f) }
        val mx = gx0+(gx1-gx0)*(frac ?: 0f)
        if (frac != null) {
            p.color = Color.argb(140,180,230,225); c.drawCircle(mx,gy+4.5f,10f,p)
            p.color = Color.rgb(245,252,255); c.drawCircle(mx,gy+4.5f,5f,p)
        }
        tp.color = Color.rgb(222,236,250)
        c.drawText(state.coolantC?.let { "$it°C" } ?: "--°C",314f,672f,tp)
    }
    private fun drawDoorIcon(c: Canvas) {
        val dx=960f; val dy=628f
        p.style = Paint.Style.FILL; p.color = Color.argb(120,10,22,30)
        c.drawRoundRect(RectF(dx-17f,dy-34f,dx+17f,dy+34f),13f,13f,p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2.5f; p.color = Color.argb(225,150,220,180)
        c.drawRoundRect(RectF(dx-17f,dy-34f,dx+17f,dy+34f),13f,13f,p)
        p.strokeWidth = 2f; p.color = Color.argb(165,150,220,180)
        c.drawRoundRect(RectF(dx-12f,dy-15f,dx+12f,dy+12f),6f,6f,p)
        if (state.doorKnown && state.doorOpen.any { it }) {
            p.style = Paint.Style.FILL; p.color = Color.rgb(255,80,80)
            c.drawCircle(dx, dy - 40f, 6f, p)
            tp.textAlign = Paint.Align.CENTER; bold(); tp.textSize = 19f
            tp.color = Color.rgb(255,120,120); c.drawText("车门未关", dx, dy - 52f, tp)
        }
        if (state.trunkOpen == true) {
            tp.textAlign = Paint.Align.CENTER; bold(); tp.textSize = 19f
            tp.color = Color.rgb(255,120,120); c.drawText("尾厢未关", dx, dy + 58f, tp)
        }
        p.style = Paint.Style.FILL
    }
    private fun drawTelltales(c: Canvas) {
        val ty=686f
        // 三态：亮=正常色 / 灭=暗灰 / 读不到=暗琥珀（与「灭」可区分，并配合顶部常驻提示）
        fun lit(on: Boolean?, c: Int): Int = when (TelltaleLogic.state(on)) {
            LampState.ON -> c
            LampState.OFF -> Color.argb(46,150,168,188)
            LampState.UNKNOWN -> Color.argb(108,255,196,82)
        }
        val red=lit(state.seatBelt, Color.rgb(255,92,92))
        val redP=lit(state.parkingBrake, Color.rgb(255,92,92))
        val green=lit(state.lowBeam, Color.rgb(66,224,152))
        val greenH=lit(state.autoHold, Color.rgb(66,224,152))
        val amber=lit(state.tireWarn, Color.rgb(255,196,82))
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
        // 安全带
        var x=786f; p.style=Paint.Style.FILL; p.color=red; c.drawCircle(x,ty-17f,7.5f,p)
        p.style=Paint.Style.STROKE; p.strokeWidth=6f
        c.drawLine(x-1f,ty-7f,x-4f,ty+11f,p); c.drawLine(x-15f,ty-7f,x+14f,ty+15f,p)
        c.drawLine(x-4f,ty+11f,x-16f,ty+24f,p); c.drawLine(x-4f,ty+11f,x+12f,ty+24f,p)
        // 驻车
        x=882f; p.color=redP; p.strokeWidth=4.5f
        c.drawArc(RectF(x-34f,ty-21f,x-6f,ty+21f),100f,160f,false,p)
        c.drawArc(RectF(x+6f,ty-21f,x+34f,ty+21f),280f,160f,false,p)
        p.strokeWidth=4f; c.drawCircle(x,ty,15.5f,p)
        tp.textAlign=Paint.Align.CENTER; bold(); tp.color=redP; tp.textSize=29f; c.drawText("P",x,ty+10f,tp)
        // 近光
        x=972f; p.color=green; p.strokeWidth=4.5f
        for (i in 0..3) { val yy=ty-15f+i*9.5f; c.drawLine(x-31f,yy,x-9f,yy+5.5f,p) }
        p.style=Paint.Style.FILL; c.drawArc(RectF(x-9f,ty-20f,x+31f,ty+20f),270f,180f,true,p)
        // 自动驻车
        x=1068f; tp.color=greenH; tp.textSize=24f; c.drawText("A HOLD",x,ty+1f,tp)
        tp.textSize=19f; c.drawText("AUTO",x,ty+23f,tp)
        // 胎压
        x=1152f; p.style=Paint.Style.STROKE; p.color=amber; p.strokeWidth=6f
        c.drawArc(RectF(x-20f,ty-20f,x+20f,ty+23f),300f,300f,false,p)
        tp.color=amber; tp.textSize=33f; c.drawText("!",x,ty+11f,tp)
        p.style=Paint.Style.FILL
    }
    private fun drawOdometer(c: Canvas) {
        tp.textAlign=Paint.Align.LEFT; normal(); tp.color=Color.rgb(164,194,222); tp.textSize=25f
        c.drawText("总里程",1548f,642f,tp); c.drawText("Trip",1774f,642f,tp)
        bold(); tp.color=Color.rgb(244,248,252); tp.textSize=36f
        c.drawText(state.odometerKm?.let { String.format(Locale.US, "%,d", it) } ?: "--",1548f,686f,tp)
        tp.textSize=33f; c.drawText(state.tripKm?.let { String.format(Locale.US, "%.1f", it) } ?: "--",1768f,686f,tp)
        normal(); tp.color=Color.rgb(196,212,230); tp.textSize=24f
        c.drawText("km",1710f,692f,tp); c.drawText("km",1868f,692f,tp)
        p.style=Paint.Style.FILL; p.color=Color.argb(180,135,165,195); c.drawRect(1748f,622f,1749.6f,694f,p)
    }
}
