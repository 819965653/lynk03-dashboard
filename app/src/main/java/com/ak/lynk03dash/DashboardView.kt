package com.ak.lynk03dash

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.RadialGradient
import android.graphics.BlurMaskFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.View
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 显示状态：全部可空，null=未知，界面显示 --/熄灭，绝不填假数据。
 *  由 VehicleDataProvider 填充原车信号；无模拟数据。 */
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
    /** 原车信号来源；投影时由控制台注入，读不到的项保持 null 显示 --。 */
    var provider: VehicleDataProvider? = null
    /** 模拟预览模式（仅手机预览页开启，画面标注「模拟数据」；投影永不开启）。 */
    var simulate = false
    private var elapsed = 0f
    private var gearAnimT = 1f
    // 动态效果：弹簧平滑显示值（真实值不变，只平滑指针运动）、开机扫表、峰值残影
    private var dispSpeed = 0f; private var velSpeed = 0f
    private var dispRpm = 0f; private var velRpm = 0f
    private var peakSpeed = 0f; private var peakRpm = 0f
    private var sweepT = 0f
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
            if (sweepT < 1f) sweepT = min(1f, sweepT + dt / 1.4f)
            if (simulate) applySnapshot(simSnapshot(elapsed))
            else provider?.snapshot?.let { applySnapshot(it) }
            // 弹簧积分：车速沉稳（刚度低），转速灵敏（刚度高），带轻微过冲的物理感
            val ts = state.speedKmh ?: 0f
            velSpeed += ((ts - dispSpeed) * 42f - velSpeed * 11f) * dt
            dispSpeed += velSpeed * dt
            val tr = (state.rpm ?: 0f) / 1000f
            velRpm += ((tr - dispRpm) * 90f - velRpm * 15f) * dt
            dispRpm += velRpm * dt
            // 峰值残影缓慢衰减
            peakSpeed = max(dispSpeed, peakSpeed - dt * 18f)
            peakRpm = max(dispRpm, peakRpm - dt * 0.9f)
            invalidate(); handler.postDelayed(this, 16)
        }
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

    /** 模拟数据：加速-巡航-减速循环，档位/转向/油量联动。仅预览用。 */
    private fun simSnapshot(t: Float): VehicleSnapshot {
        val cyc = t % 24f
        val speed = when {
            cyc < 7f -> 118f * (1f - kotlin.math.exp(-cyc / 2.6f))
            cyc < 15f -> 118f + 14f * kotlin.math.sin((cyc - 7f) * 0.9f)
            cyc < 20f -> 118f * kotlin.math.exp(-(cyc - 15f) / 2.2f)
            else -> 0f
        }
        val gear = when {
            speed < 1f -> if (cyc > 21f) "P" else "N"
            speed < 35f -> "D"; speed < 70f -> "D"; else -> "D"
        }
        val rpm = (900f + speed * 34f + 500f * kotlin.math.sin(t * 3.1f)).coerceIn(750f, 6800f)
        return VehicleSnapshot(
            speedKmh = speed, rpm = if (speed < 1f) 780f else rpm, gear = gear,
            fuelPct = 68, rangeKm = 412, coolantC = 90, odometerKm = 28436,
            tripKm = 326.8f, doorKnown = true, trunkOpen = false,
            seatBelt = true, parkingBrake = speed < 1f, lowBeam = true,
            autoHold = true, tireWarn = false,
            turnLeft = cyc in 9f..12f, turnRight = cyc in 16f..18f,
            driveMode = "舒适", outsideTempC = 24, speedLimitKmh = 60
        )
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); running = true
        lastTickMs = System.currentTimeMillis(); handler.post(tick) }
    override fun onDetachedFromWindow() { running = false; handler.removeCallbacks(tick); super.onDetachedFromWindow() }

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
        // ---- 光效层 1：宽幅模糊光晕弧（光溢出到背景）----
        p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.BUTT; p.shader = null
        p.maskFilter = BlurMaskFilter(38f, BlurMaskFilter.Blur.NORMAL)
        p.strokeWidth = 74f
        val glowSegs = 24
        for (i in 0 until glowSegs) {
            val t = (i + 0.5f) / glowSegs
            var col = grad(stops, t)
            if (value * t > redFrom) col = mix(col, Color.rgb(255,45,45), 0.8f)
            p.color = alpha(col, (46 * (0.4f + 0.6f * t)).toInt())
            c.drawArc(oval, start + sweep * i / glowSegs,
                sweep / glowSegs + 1.2f, false, p)
        }
        // ---- 光效层 2：中层辉光 ----
        p.maskFilter = BlurMaskFilter(16f, BlurMaskFilter.Blur.NORMAL)
        p.strokeWidth = 52f
        for (i in 0 until glowSegs) {
            val t = (i + 0.5f) / glowSegs
            var col = grad(stops, t)
            if (value * t > redFrom) col = mix(col, Color.rgb(255,45,45), 0.8f)
            p.color = alpha(col, (80 * (0.45f + 0.55f * t)).toInt())
            c.drawArc(oval, start + sweep * i / glowSegs,
                sweep / glowSegs + 1.2f, false, p)
        }
        p.maskFilter = null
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
                // 彗星尾：靠 0 端渐暗、头部最亮，避免整条弧一样亮的生硬感
                val comet = 0.45f + 0.55f * t
                p.color = alpha(col, (a * comet).toInt().coerceIn(0, 255))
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
        // ---- 光效层 3：端点径向光斑（光源感）----
        p.style = Paint.Style.FILL
        val endCol = grad(stops, 1f)
        p.shader = RadialGradient(pt[0], pt[1], 95f,
            intArrayOf(alpha(endCol, 150), alpha(endCol, 55), alpha(endCol, 0)),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(pt[0], pt[1], 95f, p)
        p.shader = null
        p.color = alpha(endCol, 110); c.drawCircle(pt[0], pt[1], 17f, p)
        p.color = grad(core, 1f); c.drawCircle(pt[0], pt[1], 9f, p)
        p.color = Color.WHITE; c.drawCircle(pt[0], pt[1], 4f, p)
    }

    /** 动态高亮层：峰值残影点、当前值附近刻度/数字放大发亮、端点呼吸光晕。 */
    private fun drawGaugeDynamic(c: Canvas, side: Float, value: Float, peak: Float,
                                 vmax: Float, labels: List<Float>, col: Int) {
        val f1 = (value / vmax).coerceIn(0f, 1f)
        // 峰值残影
        val pf = (peak / vmax).coerceIn(0f, 1f)
        if (pf > f1 + 0.01f) {
            val pt = gaugePoint(side, pf)
            p.style = Paint.Style.FILL; p.color = alpha(col, 90)
            c.drawCircle(pt[0], pt[1], 7f, p)
            p.color = alpha(Color.WHITE, 120); c.drawCircle(pt[0], pt[1], 3f, p)
        }
        // 端点呼吸光晕
        if (f1 > 0.001f) {
            val pt = gaugePoint(side, f1)
            val pulse = 0.5f + 0.5f * kotlin.math.sin(elapsed * 4.2f)
            p.style = Paint.Style.FILL
            p.color = alpha(col, (36 + 30 * pulse).toInt())
            c.drawCircle(pt[0], pt[1], 30f + 6f * pulse, p)
            p.color = alpha(col, 70); c.drawCircle(pt[0], pt[1], 20f, p)
        }
        // 数字随指针接近放大变亮（ARC Cluster 的做法）
        tp.textAlign = Paint.Align.CENTER; bold()
        for (v in labels) {
            val prox = (1f - abs(v - value) / (vmax * 0.16f)).coerceIn(0f, 1f)
            if (prox <= 0.02f) continue
            val pt = gaugePoint(side, v / vmax)
            tp.textSize = 30f + 13f * prox
            tp.color = alpha(mix(Color.WHITE, col, prox * 0.85f), (120 + 135 * prox).toInt())
            tp.setShadowLayer(12f * prox, 0f, 0f, alpha(col, (200 * prox).toInt()))
            c.drawText(v.toInt().toString(), pt[0] + pt[2] * 78f,
                       pt[1] + pt[3] * 78f + 10f + 3f * prox, tp)
            tp.clearShadowLayer()
        }
        p.style = Paint.Style.FILL
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        val s = min(width / DW, height / DH)
        canvas.save(); canvas.translate((width-DW*s)/2f, (height-DH*s)/2f); canvas.scale(s, s)
        canvas.clipRect(0f,0f,DW,DH)
        if (staticCache == null) staticCache = buildStatic()
        canvas.drawBitmap(staticCache!!, 0f, 0f, null)
        // 开机扫表：1.4s 内指针扫满再回落到真实值（easeOutCubic）
        val sweepFrac = if (sweepT < 1f) {
            val t = sweepT; val e = 1f - (1f - t) * (1f - t) * (1f - t)
            if (t < 0.55f) e / 0.91f else 1f - (t - 0.55f) / 0.45f
        } else 0f
        val showSpeed = if (sweepT < 1f) max(dispSpeed, 240f * sweepFrac.coerceIn(0f, 1f)) else dispSpeed
        val showRpm = if (sweepT < 1f) max(dispRpm, 8f * sweepFrac.coerceIn(0f, 1f)) else dispRpm
        drawGaugeFill(canvas, -1f, showSpeed, 240f,
            listOf(0f to Color.rgb(4,52,190),0.45f to Color.rgb(16,130,255),0.8f to Color.rgb(48,200,255),1f to Color.rgb(150,245,255)),
            listOf(0f to Color.rgb(120,210,255),1f to Color.rgb(225,252,255)))
        drawGaugeFill(canvas, 1f, showRpm, 8f,
            listOf(0f to Color.rgb(196,64,0),0.45f to Color.rgb(255,128,4),0.8f to Color.rgb(255,186,32),1f to Color.rgb(255,236,140)),
            listOf(0f to Color.rgb(255,190,90),1f to Color.rgb(255,246,205)), redFrom = 6.5f)
        drawGaugeDynamic(canvas, -1f, showSpeed, peakSpeed, 240f,
            listOf(0f,60f,120f,180f,240f), Color.rgb(90,200,255))
        drawGaugeDynamic(canvas, 1f, showRpm, peakRpm, 8f,
            (0..8).map { it.toFloat() }, Color.rgb(255,180,84))
        // 换挡闪烁：转速进红区时右弧边缘红光脉冲
        if (showRpm > 6.5f) {
            val flash = (0.5f + 0.5f * kotlin.math.sin(elapsed * 14f))
            p.style = Paint.Style.STROKE; p.strokeWidth = 60f; p.strokeCap = Paint.Cap.BUTT
            p.color = alpha(Color.rgb(255,45,45), (50 + 90 * flash).toInt())
            val oval = gaugeOval(1f)
            canvas.drawArc(oval, gaugeStart(1f) + gaugeSweep(1f) * (6.5f/8f),
                gaugeSweep(1f) * (1.5f/8f), false, p)
            p.style = Paint.Style.FILL
        }
        drawNavPlaceholder(canvas); drawMusicPlaceholder(canvas)
        drawLimitSign(canvas); drawTelltales(canvas); drawDoorIcon(canvas)
        drawCoolant(canvas); drawOdometer(canvas); drawTemp(canvas)
        // 安全相关指示灯读不到时，必须在画面上明确告知（不能画成「灭」）
        if (TelltaleLogic.criticalUnknown(
                state.seatBelt, state.parkingBrake, state.lowBeam, state.autoHold, state.tireWarn)) {
            drawUnknownBanner(canvas)
        }
        drawSpeedGear(canvas); drawFuel(canvas); drawClock(canvas)
        if (simulate) {
            tp.textAlign = Paint.Align.CENTER; bold(); tp.textSize = 26f
            tp.color = Color.rgb(255, 193, 7)
            canvas.drawText("— 模拟数据预览 —", DW / 2f, 40f, tp)
        }
        canvas.restore()
    }

    private fun buildStatic(): Bitmap {
        val bmp = Bitmap.createBitmap(1920, 720, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val bg = BitmapFactory.decodeResource(resources, R.drawable.scene_sport)
        if (bg != null) c.drawBitmap(bg, Rect(0,0,bg.width,bg.height), RectF(0f,0f,DW,DH), Paint(Paint.FILTER_BITMAP_FLAG))
        // 顶部/底部压暗（中央强、刻度列弱，简化羽化）
        p.style = Paint.Style.FILL
        // 顶部压暗：逐像素 alpha（纵向衰减 × 横向羽化），无条纹无边界
        run {
            val tw = 960; val th = 165
            val px = IntArray(tw * th)
            for (yy in 0 until th) {
                val yFade = 1f - yy.toFloat() / th
                for (xx in 0 until tw) {
                    val cx = xx * 2f
                    val feather = when {
                        cx < 330f -> 0.25f + 0.75f * (cx / 330f)
                        cx > 1590f -> 0.25f + 0.75f * ((DW - cx) / 330f)
                        else -> 1f
                    }
                    val a = (150f * yFade * feather).toInt().coerceIn(0, 255)
                    px[yy * tw + xx] = Color.argb(a, 2, 4, 10)
                }
            }
            val bmp = Bitmap.createBitmap(px, tw, th, Bitmap.Config.ARGB_8888)
            c.drawBitmap(bmp, Rect(0,0,tw,th), RectF(0f,0f,DW,330f),
                Paint(Paint.FILTER_BITMAP_FLAG))
        }
        p.shader = LinearGradient(0f,545f,0f,720f, Color.TRANSPARENT, Color.argb(165,2,4,10), Shader.TileMode.CLAMP)
        c.drawRect(0f,545f,DW,720f,p); p.shader = null
        drawGaugeStatic(c, -1f, 240f, listOf(0f,60f,120f,180f,240f), 10f, 30f)
        drawGaugeStatic(c, 1f, 8f, (0..8).map { it.toFloat() }, 0.25f, 0.5f, redFrom = 6.5f)
        val rp = gaugePoint(1f, 0f)
        tp.textAlign = Paint.Align.CENTER; normal(); tp.textSize = 19f
        tp.color = Color.rgb(196,214,232)
        c.drawText("x1000 r/min", rp[0] + rp[2] * 78f, rp[1] + rp[3] * 78f + 50f, tp)
        glassCard(c, RectF(264f,255f,660f,435f)); glassCard(c, RectF(1260f,255f,1656f,435f))
        return bmp
    }

    private fun glassCard(c: Canvas, r: RectF) {
        // 苹果液态玻璃：大圆角 + 镜面边缘 + 内折射亮边 + 柔和投影
        val rad = 30f
        // 柔和投影（两层）
        p.style = Paint.Style.FILL; p.shader = null
        p.maskFilter = BlurMaskFilter(22f, BlurMaskFilter.Blur.NORMAL)
        p.color = Color.argb(120, 0, 0, 0)
        c.drawRoundRect(RectF(r.left+2f, r.top+14f, r.right-2f, r.bottom+14f), rad, rad, p)
        p.maskFilter = BlurMaskFilter(8f, BlurMaskFilter.Blur.NORMAL)
        p.color = Color.argb(90, 0, 0, 0)
        c.drawRoundRect(RectF(r.left+4f, r.top+6f, r.right-4f, r.bottom+6f), rad, rad, p)
        p.maskFilter = null
        // 玻璃体：纵向透光渐变（上亮下深）
        p.shader = LinearGradient(0f, r.top, 0f, r.bottom,
            intArrayOf(Color.argb(88, 150, 185, 225), Color.argb(72, 70, 105, 150),
                       Color.argb(110, 26, 44, 74), Color.argb(150, 10, 18, 36)),
            floatArrayOf(0f, 0.35f, 0.72f, 1f), Shader.TileMode.CLAMP)
        c.drawRoundRect(r, rad, rad, p); p.shader = null
        c.save()
        val clip = Path().apply { addRoundRect(r, rad, rad, Path.Direction.CW) }
        c.clipPath(clip)
        // 顶部镜面反光带
        p.shader = LinearGradient(0f, r.top, 0f, r.top + r.height()*0.5f,
            Color.argb(72,255,255,255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.drawRect(r, p)
        // 斜向光泽
        p.shader = null; p.color = Color.argb(26,255,255,255)
        val sheen = Path().apply {
            moveTo(r.left + r.width()*0.18f, r.bottom); lineTo(r.left + r.width()*0.55f, r.top)
            lineTo(r.left + r.width()*0.78f, r.top); lineTo(r.left + r.width()*0.41f, r.bottom); close() }
        c.drawPath(sheen, p)
        // 底部内阴影（厚度）
        p.shader = LinearGradient(0f, r.bottom - r.height()*0.32f, 0f, r.bottom,
            Color.TRANSPARENT, Color.argb(80,0,0,0), Shader.TileMode.CLAMP)
        c.drawRect(r, p); p.shader = null
        c.restore()
        // 镜面边缘：全周细亮边 + 顶部强高光 + 左侧次高光 + 底部暗边
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1.4f; p.color = Color.argb(150, 210, 232, 252)
        c.drawRoundRect(r, rad, rad, p)
        p.strokeWidth = 2.4f; p.color = Color.argb(235, 255, 255, 255)
        c.drawLine(r.left + rad*0.8f, r.top + 1f, r.right - rad*0.8f, r.top + 1f, p)
        p.color = Color.argb(160, 230, 246, 255)
        c.drawLine(r.left + 1f, r.top + rad*0.8f, r.left + 1f, r.bottom - rad*0.8f, p)
        p.color = Color.argb(120, 190, 220, 248)
        c.drawLine(r.right - 1f, r.top + rad*0.8f, r.right - 1f, r.bottom - rad*0.8f, p)
        p.color = Color.argb(170, 4, 10, 20)
        c.drawLine(r.left + rad*0.8f, r.bottom - 1f, r.right - rad*0.8f, r.bottom - 1f, p)
        // 内折射亮边（距边缘 3px 的内圈微光）
        p.strokeWidth = 1.2f; p.color = Color.argb(70, 255, 255, 255)
        c.drawRoundRect(RectF(r.left+3f, r.top+3f, r.right-3f, r.bottom-3f), rad-3f, rad-3f, p)
        p.style = Paint.Style.FILL
    }

    private fun drawNavPlaceholder(c: Canvas) {
        tp.textAlign = Paint.Align.CENTER; normal(); tp.textSize = 24f
        tp.color = Color.rgb(170,196,220)
        c.drawText("导航未连接", 462f, 338f, tp)
        tp.textSize = 19f; tp.color = Color.rgb(130,156,182)
        c.drawText("等待导航数据", 462f, 370f, tp)
    }
    private fun drawMusicPlaceholder(c: Canvas) {
        tp.textAlign = Paint.Align.CENTER; normal(); tp.textSize = 24f
        tp.color = Color.rgb(170,196,220)
        c.drawText("音乐未连接", 1458f, 338f, tp)
        tp.textSize = 19f; tp.color = Color.rgb(130,156,182)
        c.drawText("等待播放信息", 1458f, 370f, tp)
    }
    /** 报警信号未接入的常驻提示（顶部居中，避开码表/转向灯/油量区）。 */
    private fun drawUnknownBanner(c: Canvas) {
        p.style = Paint.Style.FILL; p.color = Color.argb(178, 96, 54, 0)
        c.drawRoundRect(RectF(772f,16f,1148f,58f),21f,21f,p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f; p.color = Color.argb(150, 255, 196, 82)
        c.drawRoundRect(RectF(772f,16f,1148f,58f),21f,21f,p); p.style = Paint.Style.FILL
        tp.textAlign = Paint.Align.CENTER; bold(); tp.textSize = 22f
        tp.color = Color.rgb(255,214,120)
        c.drawText("报警信号未接入 · 请勿行车依赖", 960f, 44f, tp)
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
        c.drawText(state.driveMode ?: "--",768f,262f,tp)
        bold(); tp.color = Color.WHITE
        tp.shader = LinearGradient(0f, 70f, 0f, 285f,
            intArrayOf(Color.WHITE, Color.rgb(232,242,252), Color.rgb(168,196,224)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        tp.setShadowLayer(26f,0f,0f,Color.argb(130,130,200,255))
        if (state.speedKmh != null) {
            // 三位数车速按实测宽度自适应缩小，避免压住右侧 km/h 与档位徽章
            val txt = state.speedKmh!!.toInt().toString()
            tp.textSize = SpeedLayout.MAX_TEXT_SIZE
            tp.textSize = SpeedLayout.fitTextSize(tp.measureText(txt))
            c.drawText(txt, SpeedLayout.CENTER_X, SpeedLayout.BASELINE_Y, tp)
        } else { tp.textSize = 170f; c.drawText("--", SpeedLayout.CENTER_X, 262f, tp) }
        tp.clearShadowLayer(); tp.shader = null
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
        p.shader = LinearGradient(0f,-48f,0f,48f,
            intArrayOf(alpha(mix(gc,Color.WHITE,0.55f),a*3/4),
                       alpha(mix(gc,Color.WHITE,0.12f),a/2),
                       alpha(mix(gc,Color.BLACK,0.45f),a*2/3)),
            floatArrayOf(0f,0.45f,1f), Shader.TileMode.CLAMP)
        c.drawRoundRect(badge,16f,16f,p); p.shader = null
        p.color = alpha(Color.WHITE, a*2/3)
        c.drawLine(-30f,-46f,30f,-46f,p)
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
