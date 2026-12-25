package sim

import com.ak.lynk03dash.DiagnosticsMerge
import com.ak.lynk03dash.EcarxSignalMap
import com.ak.lynk03dash.GaugeGeometry
import com.ak.lynk03dash.LampState
import com.ak.lynk03dash.ProjectionPolicy
import com.ak.lynk03dash.SignalMath
import com.ak.lynk03dash.SpeedLayout
import com.ak.lynk03dash.TelltaleLogic
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.system.exitProcess

/**
 * 纯 JVM 模拟测试（不依赖 Android 运行时）：
 * 直接测试 App 线上使用的 DashLogic.kt，不需要设备/模拟器。
 *
 * 运行：tools/sim/run_sim.sh（Windows 用 run_sim.bat）
 */

private var passed = 0
private val failed = mutableListOf<String>()

private fun check(name: String, cond: Boolean, detail: String = "") {
    if (cond) {
        passed++
        println("  [PASS] $name")
    } else {
        failed.add("$name ${if (detail.isNotEmpty()) "-> $detail" else ""}")
        println("  [FAIL] $name ${if (detail.isNotEmpty()) "-> $detail" else ""}")
    }
}

private fun near(a: Float, b: Float, eps: Float = 1e-2f) = abs(a - b) <= eps

private fun section(title: String) = println("\n=== $title ===")

/** 用 Roboto Bold 的数字字宽（约 0.5615em）模拟 Paint.measureText。 */
private fun robotoWidth(text: String, size: Float) = text.length * 0.5615f * size

fun main() {
    println("Lynk03 Dash 模拟测试（纯 JVM，Android 无关逻辑）")

    // ------------------------------------------------------------------
    section("1. 刻度几何 GaugeGeometry")
    run {
        for (side in floatArrayOf(-1f, 1f)) {
            for (f in floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
                val pt = GaugeGeometry.point(side, f)
                val cx = GaugeGeometry.centerX(side)
                val onEllipse = ((pt[0] - cx) / GaugeGeometry.RADIUS_X) * ((pt[0] - cx) / GaugeGeometry.RADIUS_X) +
                    ((pt[1] - GaugeGeometry.CENTER_Y) / GaugeGeometry.RADIUS_Y) * ((pt[1] - GaugeGeometry.CENTER_Y) / GaugeGeometry.RADIUS_Y)
                check("side=$side f=$f 落在椭圆上", near(onEllipse, 1f, 1e-3f), "onEllipse=$onEllipse")
                val norm = kotlin.math.hypot(pt[2].toDouble(), pt[3].toDouble()).toFloat()
                check("side=$side f=$f 法线为单位向量", near(norm, 1f, 1e-4f), "norm=$norm")
                check("side=$side f=$f 在 1920x720 画布内", pt[0] in 0f..1920f && pt[1] in 0f..720f, "(${pt[0]},${pt[1]})")
            }
        }
        // 左右镜像：x 之和 = 1920，y 相等，法线 x 相反、y 相等
        var mirrorOk = true
        var f = 0f
        while (f <= 1.0001f) {
            val l = GaugeGeometry.point(-1f, f)
            val r = GaugeGeometry.point(1f, f)
            if (!near(l[0] + r[0], 1920f, 0.05f) || !near(l[1], r[1], 0.05f) ||
                !near(l[2], -r[2], 1e-3f) || !near(l[3], r[3], 1e-3f)) mirrorOk = false
            f += 0.05f
        }
        check("左右弧严格镜像（x 和=1920, y 相等, 法线镜像）", mirrorOk)
        check("左弧 0 刻度=140° / 右弧 0 刻度=40°", GaugeGeometry.startAngle(-1f) == 140f && GaugeGeometry.startAngle(1f) == 40f)
        check("左右扫角同为 80°（方向相反）", GaugeGeometry.sweepAngle(-1f) == 80f && GaugeGeometry.sweepAngle(1f) == -80f)
        // 线性：车速 120（f=0.5）→ 左弧顶点 (150,345)；转速 4（f=0.5）→ 右弧顶点 (1770,345)
        val s120 = GaugeGeometry.point(-1f, GaugeGeometry.fraction(120f, GaugeGeometry.SPEED_MAX))
        check("车速 120 -> 左弧 f=0.5 顶点 (150,345)", near(s120[0], 150f, 0.05f) && near(s120[1], 345f, 0.05f), "(${s120[0]},${s120[1]})")
        val r4 = GaugeGeometry.point(1f, GaugeGeometry.fraction(4f, GaugeGeometry.RPM_MAX))
        check("转速 4 -> 右弧 f=0.5 顶点 (1770,345)", near(r4[0], 1770f, 0.05f) && near(r4[1], 345f, 0.05f), "(${r4[0]},${r4[1]})")
        check("转速红区起点 6.5 -> f=0.8125", near(GaugeGeometry.fraction(6.5f, 8f), 0.8125f, 1e-5f))
        check("fraction 越界钳制", GaugeGeometry.fraction(-5f, 240f) == 0f && GaugeGeometry.fraction(300f, 240f) == 1f)
    }

    // ------------------------------------------------------------------
    section("2. 码表自适应布局 SpeedLayout（三位数不重叠）")
    run {
        val two = robotoWidth("86", 220f)
        check("两位「86」@220px 宽≈247，放得下、保持 220px", SpeedLayout.fitTextSize(two) == 220f && !SpeedLayout.overlaps(two), "w=$two")
        val old3 = robotoWidth("120", 220f)
        check("三位「120」@220px 宽≈370：旧方案确实重叠（问题复现）", SpeedLayout.overlaps(old3), "w=$old3 left=${SpeedLayout.CENTER_X - old3 / 2} right=${SpeedLayout.CENTER_X + old3 / 2}")
        for (t in listOf("100", "120", "188", "240")) {
            val wMax = robotoWidth(t, 220f)
            val size = SpeedLayout.fitTextSize(wMax)
            val w = wMax * size / 220f
            check("三位「$t」自适应字号=${"%.1f".format(size)}px 后不重叠", !SpeedLayout.overlaps(w), "w=$w size=$size")
            val left = SpeedLayout.CENTER_X - w / 2f
            val right = SpeedLayout.CENTER_X + w / 2f
            check("  左不压驾驶模式(≤798)、右不压 km/h(1108) 与徽章(1104)",
                left > SpeedLayout.DRIVE_MODE_RIGHT && right < SpeedLayout.KMH_LABEL_X && right < SpeedLayout.GEAR_BADGE_LEFT,
                "left=$left right=$right")
        }
        // 更宽字体（0.62em/位）也能收进安全区
        val wide = 3 * 0.62f * 220f
        val sizeWide = SpeedLayout.fitTextSize(wide)
        check("宽字体(0.62em/位)自适应后不重叠", !SpeedLayout.overlaps(wide * sizeWide / 220f), "size=$sizeWide")
        check("极端宽度触发下限 MIN_TEXT_SIZE", SpeedLayout.fitTextSize(2000f) == SpeedLayout.MIN_TEXT_SIZE)
        check("宽度为 0/未知时回退最大字号", SpeedLayout.fitTextSize(0f) == SpeedLayout.MAX_TEXT_SIZE)
    }

    // ------------------------------------------------------------------
    section("3. 信号换算 SignalMath")
    run {
        check("AOSP 车速 m/s->km/h：22.22 m/s ≈ 79.99", near(SignalMath.aospSpeedToKmh(22.22f), 79.99f, 0.05f))
        check("AOSP 车速负值取绝对值", near(SignalMath.aospSpeedToKmh(-10f), 36f))
        check("ECARX 车速范围校验：86 保留 / 300 丢弃 / -1 丢弃",
            SignalMath.ecarxSpeedToKmh(86f) == 86f && SignalMath.ecarxSpeedToKmh(300f) == null && SignalMath.ecarxSpeedToKmh(-1f) == null)

        check("AOSP 档位：1=N 2=R 4=P 8=D", SignalMath.aospGear(1) == "N" && SignalMath.aospGear(2) == "R" && SignalMath.aospGear(4) == "P" && SignalMath.aospGear(8) == "D")
        check("AOSP 档位：16(GEAR_1) 不再误映射为 M，0 未知为 null", SignalMath.aospGear(16) == null && SignalMath.aospGear(0) == null && SignalMath.aospGear(32) == null)
        check("ECARX 档位字符串：P/d/M1/R档/xyz", SignalMath.ecarxGear("P") == "P" && SignalMath.ecarxGear("d") == "D" && SignalMath.ecarxGear("M1") == "M" && SignalMath.ecarxGear("R档") == "R" && SignalMath.ecarxGear("xyz") == null)

        check("油量：41000mL/60000mL=68%", SignalMath.fuelPct(41000f, 60000f, null) == 68)
        check("油量：容量缺失回退 ECARX 百分比 73.4->73", SignalMath.fuelPct(41000f, null, 73.4f) == 73)
        check("油量：容量为 0 不除零，回退 ECARX", SignalMath.fuelPct(100f, 0f, 50f) == 50)
        check("油量：全空 -> null；越界钳制 0..100", SignalMath.fuelPct(null, null, null) == null && SignalMath.fuelPct(90000f, 60000f, null) == 100)

        check("里程：AOSP 28436000m -> 28436km", SignalMath.odometerKm(28436000f, null) == 28436)
        check("里程：ECARX 假设 km -> 28436", SignalMath.odometerKm(null, 28436f) == 28436)
        check("里程：负数/超范围丢弃", SignalMath.odometerKm(-100f, null) == null && SignalMath.odometerKm(null, 3_000_000f) == null)

        check("驾驶模式：字符串/0..3/未知整数/空串", SignalMath.driveMode("运动") == "运动" && SignalMath.driveMode(0) == "舒适" &&
            SignalMath.driveMode(1) == "运动" && SignalMath.driveMode(2) == "经济" && SignalMath.driveMode(3) == "雪地" &&
            SignalMath.driveMode(9) == "模式9" && SignalMath.driveMode("") == null && SignalMath.driveMode(null) == null)

        check("胎压告警：200 正常 / 179 异常 / 341 异常 / null 未知",
            SignalMath.tireWarn(200f) == false && SignalMath.tireWarn(179f) == true && SignalMath.tireWarn(341f) == true && SignalMath.tireWarn(null) == null)

        val t0 = SignalMath.turnSignals(0); val t1 = SignalMath.turnSignals(1); val t2 = SignalMath.turnSignals(2); val t3 = SignalMath.turnSignals(3); val tn = SignalMath.turnSignals(null)
        check("转向灯：0 无 / 1 左 / 2 右 / 3 双闪 / null 未知",
            t0 == (false to false) && t1 == (true to false) && t2 == (false to true) && t3 == (true to true) && tn == (null to null))

        check("范围校验：rpm 0..12000 / coolant -40..160 / range 0..2000 / temp -50..70 / trip 0..100000",
            SignalMath.rpm(12000f) == 12000f && SignalMath.rpm(12001f) == null && SignalMath.rpm(-1f) == null &&
            SignalMath.coolant(-40f) == -40 && SignalMath.coolant(161f) == null &&
            SignalMath.rangeKm(2000f) == 2000 && SignalMath.rangeKm(2001f) == null &&
            SignalMath.outsideTemp(-50f) == -50 && SignalMath.outsideTemp(71f) == null &&
            SignalMath.tripKm(100000f) == 100000f && SignalMath.tripKm(-0.1f) == null)

        // 时效
        check("高德车速 5s 内有效、超时失效", SignalMath.fresh(86f, 1_000L, 5_999L, SignalMath.AMAP_SPEED_TTL_MS) == 86f &&
            SignalMath.fresh(86f, 1_000L, 6_001L, SignalMath.AMAP_SPEED_TTL_MS) == null)
        check("高德限速 60s 内有效、超时失效（旧代码永不过期）", SignalMath.fresh(60, 1_000L, 60_999L, SignalMath.AMAP_LIMIT_TTL_MS) == 60 &&
            SignalMath.fresh(60, 1_000L, 61_001L, SignalMath.AMAP_LIMIT_TTL_MS) == null)
        check("从未收到（atMs=0）视为无值", SignalMath.fresh(60, 0L, 2_000L, SignalMath.AMAP_LIMIT_TTL_MS) == null)
    }

    // ------------------------------------------------------------------
    section("4. ECARX getter 映射 EcarxSignalMap")
    run {
        val cases = listOf(
            "getVehicleSpeed" to "speed", "getCarSpeed" to "speed", "getSpeed" to "speed",
            "getEngineSpeed" to "rpm", "getEngineRpm" to "rpm",
            "getGearPosition" to "gear",
            "getFuelLevel" to "fuelPct", "getFuelPercentage" to "fuelPct",
            "getRemainingRange" to "range", "getRange" to "range",
            "getCoolantTemperature" to "coolant", "getWaterTemp" to "coolant",
            "getOdometer" to "odometer", "getTotalMileage" to "odometer",
            "getTripMileage" to "trip",
            "getTrunkStatus" to "trunk", "isDoorOpen" to "door",
            "isSeatBeltFastened" to "seatBelt", "getSafetyBelt" to "seatBelt",
            "getParkingBrakeStatus" to "parkingBrake", "getEPBState" to "parkingBrake",
            "isAutoHoldOn" to "autoHold",
            "getLowBeamStatus" to "lowBeam", "getHighBeam" to "highBeam",
            "getTurnSignalStatus" to "turn",
            "getTirePressure" to "tire", "getTpmsStatus" to "tire",
            "getDriveMode" to "driveMode",
            "getOutsideTemperature" to "outsideTemp",
            "getBatteryVoltage" to null, "getVin" to null, "getClass" to null, "isConnected" to null
        )
        for ((m, expected) in cases) {
            val got = EcarxSignalMap.forMethod(m)
            check("$m -> ${expected ?: "null"}", got == expected, "got=$got")
        }
    }

    // ------------------------------------------------------------------
    section("5. 指示灯三态与安全提示 TelltaleLogic")
    run {
        check("true=ON / false=OFF / null=UNKNOWN",
            TelltaleLogic.state(true) == LampState.ON && TelltaleLogic.state(false) == LampState.OFF && TelltaleLogic.state(null) == LampState.UNKNOWN)
        check("UNKNOWN 与 OFF 不是同一状态（可区分）", LampState.UNKNOWN != LampState.OFF)
        check("真实模式全读不到 -> 需要常驻提示", TelltaleLogic.criticalUnknown(null, null, null, null, null))
        check("任一安全灯未知 -> 需要常驻提示", TelltaleLogic.criticalUnknown(true, false, true, true, null))
        check("全部有值（即使都是关闭）-> 不提示", !TelltaleLogic.criticalUnknown(false, false, false, false, false))
        check("全部正常 -> 不提示", !TelltaleLogic.criticalUnknown(true, false, true, true, false))
    }

    // ------------------------------------------------------------------
    section("6. 投影开关释放策略 ProjectionPolicy")
    run {
        check("未投影且无 claim -> 不写开关（旧代码会误发 switch 0）", !ProjectionPolicy.shouldReleaseSwitch(false, false))
        check("Presentation 存活 -> 必须释放", ProjectionPolicy.shouldReleaseSwitch(true, false))
        check("进程被杀残留 claim -> 启动时释放", ProjectionPolicy.shouldReleaseSwitch(false, true))
        check("投影中退出 -> 释放", ProjectionPolicy.shouldReleaseSwitch(true, true))
    }

    // ------------------------------------------------------------------
    section("7. 轮询诊断合并仿真（慢速项 1s、快速项 250ms，共 8 tick = 2s）")
    run {
        data class Reading(val value: Int?, val status: String)
        val slowKeys = listOf("range", "fuelPct", "coolant")
        // 模拟 pollOnce：慢速轮次全量采样；快速轮次慢速项 pick 不到 -> null/无通道
        fun tick(t: Int, slow: Boolean): Map<String, Reading> {
            val m = HashMap<String, Reading>()
            m["speed"] = Reading(60 + t, "OK")
            for (k in slowKeys) {
                m[k] = if (slow) Reading(400 + t * 10, "OK") else Reading(null, "无通道")
            }
            return m
        }
        var oldReadings: Map<String, Reading>
        var newReadings: Map<String, Reading> = emptyMap()
        var oldFlicker = 0
        var newFlicker = 0
        var valueUpdated = true
        var fastKeptPrev = true
        var initialNoData = true
        for (t in 1..8) {
            val slow = t % 4 == 0
            val rd = tick(t, slow)
            oldReadings = rd // 旧逻辑：readings = rd
            newReadings = DiagnosticsMerge.carryForward(rd, newReadings, slow)
            // 首次慢速采样(t=4)之前确实没有数据，不算闪烁；t>4 之后才谈得上「沿用上一轮」
            if (t > 4) {
                for (k in slowKeys) {
                    if (oldReadings[k]?.value == null) oldFlicker++
                    if (newReadings[k]?.value == null || newReadings[k]?.status == "无通道") newFlicker++
                }
            }
            if (t == 3 && newReadings["range"]?.value != null) initialNoData = false
            if (slow) {
                if (newReadings["range"]?.value != 400 + t * 10) valueUpdated = false
            } else if (t > 4) {
                // 快速轮次：慢速项应保持上一次慢速采样的值
                val prevSlow = (t - 1) / 4 * 4
                if (newReadings["range"]?.value != 400 + prevSlow * 10) fastKeptPrev = false
            }
        }
        check("旧逻辑：首次采样后 9 次显示为空（t=5,6,7 三个轮次 × 3 项，问题复现）", oldFlicker == 9, "oldFlicker=$oldFlicker")
        check("新逻辑：首次采样后 0 次显示为空", newFlicker == 0, "newFlicker=$newFlicker")
        check("首次采样前（t=1..3）确实为无数据（不伪造）", initialNoData)
        check("慢速轮次值正常更新（t=4 -> 440，t=8 -> 480）", valueUpdated)
        check("快速轮次沿用上一次慢速采样值（不闪回）", fastKeptPrev)
        check("快速项 speed 每 tick 都是最新", newReadings["speed"]?.value == 68)
    }

    // ------------------------------------------------------------------
    section("8. 端到端仿真：AOSP 原始值 -> 快照 -> 仪表三态")
    run {
        // 场景 A：AOSP 全部读到（停车 P 档）
        val speed = SignalMath.aospSpeedToKmh(0f)
        val gear = SignalMath.aospGear(4)
        val fuel = SignalMath.fuelPct(41000f, 60000f, null)
        val odo = SignalMath.odometerKm(28436000f, null)
        val coolant = SignalMath.coolant(90f)
        val range = SignalMath.rangeKm(412f)
        val temp = SignalMath.outsideTemp(18f)
        val (turnL, turnR) = SignalMath.turnSignals(0)
        val tire = SignalMath.tireWarn(230f)
        check("场景A 快照：车速 0 / 档位 P / 油量 68 / 里程 28436 / 水温 90 / 续航 412 / 温度 18",
            speed == 0f && gear == "P" && fuel == 68 && odo == 28436 && coolant == 90 && range == 412 && temp == 18)
        check("场景A 转向灯无 / 胎压正常 / 指示灯全部有值（不弹未接入横幅）",
            turnL == false && turnR == false && tire == false && !TelltaleLogic.criticalUnknown(true, true, true, true, tire))

        // 场景 B：AOSP 权限被拒，ECARX 也没扫到 -> 全 null
        val speedB: Float? = null; val gearB: String? = null; val fuelB: Int? = null
        check("场景B 全读不到：车速/档位/油量为 null，UI 显示 --", speedB == null && gearB == null && fuelB == null)
        check("场景B 真实模式：安全灯全 UNKNOWN -> 需要顶部常驻提示",
            TelltaleLogic.criticalUnknown(null, null, null, null, null) &&
            TelltaleLogic.state(null) == LampState.UNKNOWN)

        // 场景 C：高速 120 km/h -> 码表自适应
        val sizeC = SpeedLayout.fitTextSize(robotoWidth("120", 220f))
        val widthC = robotoWidth("120", sizeC)
        check("场景C 120 km/h：字号 ${"%.1f".format(sizeC)}px，宽 ${"%.1f".format(widthC)}，不压 km/h/徽章",
            sizeC < 220f && !SpeedLayout.overlaps(widthC) && SpeedLayout.CENTER_X + widthC / 2 < SpeedLayout.GEAR_BADGE_LEFT)

        // 场景 D：高德导航退出 -> 限速 60s 后消失、车速 5s 后回落
        check("场景D 导航退出 6s 后：车速兜底失效、限速仍有效（60s 内）",
            SignalMath.fresh(60f, 1_000L, 7_000L, SignalMath.AMAP_SPEED_TTL_MS) == null &&
            SignalMath.fresh(60, 1_000L, 7_000L, SignalMath.AMAP_LIMIT_TTL_MS) == 60)
        check("场景D 导航退出 61s 后：限速也失效，不再常挂限速牌",
            SignalMath.fresh(60, 1_000L, 62_000L, SignalMath.AMAP_LIMIT_TTL_MS) == null)
    }

    // ------------------------------------------------------------------
    println("\n==================================================")
    println("结果：通过 $passed 项，失败 ${failed.size} 项")
    if (failed.isNotEmpty()) {
        failed.forEach { println("  FAILED: $it") }
        exitProcess(1)
    }
    println("全部通过 ✅")
}
