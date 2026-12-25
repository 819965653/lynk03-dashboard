package com.ak.lynk03dash

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * 纯逻辑层（不依赖任何 Android API，可在 JVM 上直接单测/仿真）。
 *
 * App 的绘制、数据换算、投影释放策略都调用这里，保证「测过的就是线上跑的」。
 */

/** 刻度几何：左右弧同一椭圆镜像，值与角度严格线性。 */
object GaugeGeometry {
    const val DESIGN_W = 1920f
    const val DESIGN_H = 720f
    const val CENTER_X = 960f
    const val CENTER_Y = 345f
    const val OFFSET_X = 550f
    const val RADIUS_X = 260f
    const val RADIUS_Y = 334f
    const val SPEED_MAX = 240f
    const val RPM_MAX = 8f
    const val RPM_RED_FROM = 6.5f

    fun centerX(side: Float): Float = CENTER_X + side * OFFSET_X

    /** 左弧 140°→220°，右弧 40°→−40°（同为 80° 扫角）。 */
    fun startAngle(side: Float): Float = if (side < 0f) 140f else 40f
    fun sweepAngle(side: Float): Float = if (side < 0f) 80f else -80f

    /** 椭圆上 f∈[0,1] 处的坐标 + 内法线单位向量，返回 [x, y, nx, ny]。 */
    fun point(side: Float, f: Float): FloatArray {
        val cx = centerX(side)
        val theta = Math.toRadians((startAngle(side) + sweepAngle(side) * f).toDouble())
        val x = cx + RADIUS_X * cos(theta).toFloat()
        val y = CENTER_Y + RADIUS_Y * sin(theta).toFloat()
        var gx = (x - cx) / (RADIUS_X * RADIUS_X)
        var gy = (y - CENTER_Y) / (RADIUS_Y * RADIUS_Y)
        val n = hypot(gx, gy)
        gx /= n
        gy /= n
        return floatArrayOf(x, y, -gx, -gy)
    }

    /** 值 -> 填充比例（0..1），越界钳制。 */
    fun fraction(value: Float, vmax: Float): Float = (value / vmax).coerceIn(0f, 1f)
}

/**
 * 中央码表自适应布局。
 *
 * 码表中心 x=958；左侧「驾驶模式」文字右缘约 x=798，右侧 km/h 标签左缘 x=1108、
 * 档位徽章左缘 x=1104。两位以内 220px 保持定版设计；三位数（≥100 km/h）按
 * 实测宽度等比缩小，保证不压住 km/h 与档位徽章。
 */
object SpeedLayout {
    const val CENTER_X = 958f
    const val BASELINE_Y = 274f
    const val MAX_TEXT_SIZE = 220f
    const val MIN_TEXT_SIZE = 120f
    const val LEFT_LIMIT = 818f
    const val RIGHT_LIMIT = 1098f
    const val AVAILABLE_WIDTH = RIGHT_LIMIT - LEFT_LIMIT
    const val KMH_LABEL_X = 1108f
    const val GEAR_BADGE_LEFT = 1104f
    const val DRIVE_MODE_RIGHT = 798f

    /**
     * @param widthAtMaxSize 以 [maxSize] 字号实测的文本宽度（Paint.measureText）
     * @return 适配可用宽度的字号；放得下时返回 [maxSize]
     */
    fun fitTextSize(
        widthAtMaxSize: Float,
        maxSize: Float = MAX_TEXT_SIZE,
        available: Float = AVAILABLE_WIDTH,
        minSize: Float = MIN_TEXT_SIZE
    ): Float {
        if (widthAtMaxSize <= 0f || widthAtMaxSize <= available) return maxSize
        return (maxSize * available / widthAtMaxSize).coerceAtLeast(minSize)
    }

    /** 给定文本宽度（中心 x=958）是否越出安全区、压到两侧元素。 */
    fun overlaps(width: Float): Boolean {
        val left = CENTER_X - width / 2f
        val right = CENTER_X + width / 2f
        return left < LEFT_LIMIT || right > RIGHT_LIMIT
    }
}

/** 指示灯三态：亮 / 灭 / 读不到（未知）。未知绝不能画成「灭」。 */
enum class LampState { ON, OFF, UNKNOWN }

object TelltaleLogic {
    fun state(v: Boolean?): LampState = when (v) {
        true -> LampState.ON
        false -> LampState.OFF
        null -> LampState.UNKNOWN
    }

    /** 安全相关指示灯任一读不到时，画面必须常驻提示（DESIGN §1.5）。 */
    fun criticalUnknown(
        seatBelt: Boolean?, parkingBrake: Boolean?, lowBeam: Boolean?,
        autoHold: Boolean?, tireWarn: Boolean?
    ): Boolean = listOf(seatBelt, parkingBrake, lowBeam, autoHold, tireWarn).any { it == null }
}

/** 投影开关释放策略：只有确实开启过投影才允许向整机共享开关写 0。 */
object ProjectionPolicy {
    /**
     * 开关是整机共享状态（原厂导航也会用）。若只是打开控制台看一眼就退出，
     * 绝不能发 notifyDimProjectScreenSwitch(0)，否则可能误关原厂导航的仪表图层。
     */
    fun shouldReleaseSwitch(presentationActive: Boolean, claimPersisted: Boolean): Boolean =
        presentationActive || claimPersisted
}

/** 诊断读数合并：非慢速轮次没采样的慢速项沿用上一轮读数，避免诊断页闪烁成 --。 */
object DiagnosticsMerge {
    val SLOW_KEYS: Set<String> = setOf(
        "fuelPct", "range", "coolant", "odometer", "trip", "outsideTemp",
        "parkingBrake", "seatBelt", "trunk", "autoHold", "lowBeam", "highBeam",
        "driveMode", "tire", "door"
    )

    fun <T> carryForward(
        current: Map<String, T>,
        previous: Map<String, T>,
        slow: Boolean
    ): Map<String, T> {
        if (slow) return current
        val out = HashMap(current)
        for (k in SLOW_KEYS) previous[k]?.let { out[k] = it }
        return out
    }
}

/** 车辆信号换算与映射（单位、范围校验、时效）。全部为纯函数。 */
object SignalMath {
    const val AMAP_SPEED_TTL_MS = 5_000L
    const val AMAP_LIMIT_TTL_MS = 60_000L

    /** AOSP PERF_VEHICLE_SPEED 单位 m/s。 */
    fun aospSpeedToKmh(v: Float): Float = abs(v) * 3.6f

    /** ECARX 车速单位按 km/h 假设，仅接受合理范围（诊断页标注待实车核对）。 */
    fun ecarxSpeedToKmh(v: Float): Float? = v.takeIf { it in 0f..260f }

    /**
     * AOSP VehicleGear 位值：1=N、2=R、4=P、8=D；16 是 GEAR_1（一档）不是 M，
     * 不映射（M 只能来自 ECARX 字符串）。
     */
    fun aospGear(code: Int): String? = when (code) {
        1 -> "N"
        2 -> "R"
        4 -> "P"
        8 -> "D"
        else -> null
    }

    /** ECARX 档位字符串（如 "P"、"D档"、"M1"）取首个 PRNDM 字母。 */
    fun ecarxGear(text: String): String? =
        text.uppercase().firstOrNull { it in "PRNDM" }?.toString()

    /** 油量：AOSP 油量(mL)/容量(mL) 优先，否则 ECARX 百分比。 */
    fun fuelPct(ml: Float?, capacityMl: Float?, ecarxPct: Float?): Int? = when {
        ml != null && capacityMl != null && capacityMl > 0f ->
            (ml / capacityMl * 100f).toInt().coerceIn(0, 100)
        ecarxPct != null -> ecarxPct.toInt().coerceIn(0, 100)
        else -> null
    }

    /** 里程：AOSP PERF_ODOMETER 单位米；ECARX 假设已是 km。 */
    fun odometerKm(aospMeters: Float?, ecarxKm: Float?): Int? {
        val km = when {
            aospMeters != null -> aospMeters / 1000f
            ecarxKm != null -> ecarxKm
            else -> return null
        }
        if (km < 0f) return null
        return km.toInt().takeIf { it in 0..2_000_000 }
    }

    fun driveMode(v: Any?): String? = when (v) {
        is String -> v.takeIf { it.isNotBlank() }
        is Number -> when (v.toInt()) {
            0 -> "舒适"; 1 -> "运动"; 2 -> "经济"; 3 -> "雪地"; else -> "模式${v.toInt()}"
        }
        else -> null
    }

    /** 胎压（kPa）低于 180 或高于 340 视为异常。 */
    fun tireWarn(kpa: Float?): Boolean? = kpa?.let { it < 180f || it > 340f }

    /** 转向灯码：0 无 / 1 左 / 2 右 / 3 双闪 -> (左, 右)。 */
    fun turnSignals(code: Int?): Pair<Boolean?, Boolean?> = when (code) {
        null -> null to null
        1 -> true to false
        2 -> false to true
        3 -> true to true
        else -> false to false
    }

    fun inRange(v: Float?, lo: Float, hi: Float): Float? = v?.takeIf { it in lo..hi }
    fun rpm(v: Float?): Float? = inRange(v, 0f, 12000f)
    fun coolant(v: Float?): Int? = inRange(v, -40f, 160f)?.toInt()
    fun rangeKm(v: Float?): Int? = inRange(v, 0f, 2000f)?.toInt()
    fun outsideTemp(v: Float?): Int? = inRange(v, -50f, 70f)?.toInt()
    fun tripKm(v: Float?): Float? = inRange(v, 0f, 100_000f)

    /** 时效过滤：超过 ttl 的广播值视为过期（导航退出后限速不能一直挂着）。 */
    fun <T> fresh(value: T?, atMs: Long, nowMs: Long, ttlMs: Long): T? =
        if (value != null && atMs > 0L && nowMs - atMs in 0..ttlMs) value else null
}

/** ECARX AdaptAPI 方法名 -> 信号键。关键词须明确，宁缺毋滥。 */
object EcarxSignalMap {
    fun forMethod(name: String): String? {
        val n = name.lowercase()
        return when {
            "vehiclespeed" in n || n == "getspeed" || "carspeed" in n -> "speed"
            "enginespeed" in n || "rpm" in n || "tachometer" in n -> "rpm"
            "gear" in n -> "gear"
            "fuellevel" in n || "fuelpercent" in n || "fuelpercentage" in n -> "fuelPct"
            "remainingrange" in n || "drivingrange" in n || n.removePrefix("get") == "range" -> "range"
            "coolant" in n || "watertemp" in n -> "coolant"
            "odometer" in n || "totalmileage" in n || "totaldistance" in n -> "odometer"
            "trip" in n && ("mileage" in n || "distance" in n || "odometer" in n) -> "trip"
            "trunk" in n || "tailgate" in n || "backdoor" in n -> "trunk"
            "door" in n -> "door"
            "seatbelt" in n || "safetybelt" in n -> "seatBelt"
            "parkingbrake" in n || "handbrake" in n || "epb" in n -> "parkingBrake"
            "autohold" in n -> "autoHold"
            "lowbeam" in n || "dipped" in n -> "lowBeam"
            "highbeam" in n || "mainbeam" in n -> "highBeam"
            "turnsignal" in n || "turnlight" in n || "indicator" in n -> "turn"
            "tirepressure" in n || "tyrepressure" in n || "tpms" in n -> "tire"
            "drivemode" in n || "drivingmode" in n -> "driveMode"
            "outsidetemp" in n || "ambienttemp" in n || "exteriortemp" in n -> "outsideTemp"
            else -> null
        }
    }
}
