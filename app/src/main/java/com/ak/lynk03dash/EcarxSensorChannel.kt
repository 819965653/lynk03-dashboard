package com.ak.lynk03dash

import android.content.Context
import android.os.SystemClock
import android.util.Log

/**
 * ECARX AdaptAPI 精确传感器通道。
 *
 * 接口事实（类名/方法名/传感器 ID）来自公开开源项目
 * github.com/1399179-hue/Lynk03Dash 的记录（同车型 CS11_A4），
 * 实现为本项目独立编写，未复制其代码。
 *
 * 读法：Car.create(ctx) -> ICar.getSensorManager() -> ISensor
 *   getSensorLatestValue(id): Float / getSensorEvent(id): Int
 * 胎压：TPMS.create(ctx).connect() -> getTireState(pos).getPressure() (kPa)
 * 驾驶模式：ICar.getICarFunction().getFunctionValue(0x22010100, zone=2)
 */
class EcarxSensorChannel(private val ctx: Context) {
    companion object {
        private const val TAG = "Lynk03Dash"
        private const val CAR = "com.ecarx.xui.adaptapi.car.Car"
        private const val ICAR = "com.ecarx.xui.adaptapi.car.ICar"
        private const val ISENSOR = "com.ecarx.xui.adaptapi.car.sensor.ISensor"
        private const val TPMS = "com.ecarx.xui.adaptapi.tpms.TPMS"

        // 传感器 ID（公开记录）
        private const val S_SPEED_MS = 1048832          // 车速 m/s
        private const val S_FUEL = 1050112              // 油量
        private const val S_ODOMETER = 1050368          // 总里程 km
        private const val S_RANGE = 1050624             // 续航 km
        private const val S_RPM = 1050880               // 转速
        private const val S_AMBIENT = 1051392           // 环温
        private const val S_COOLANT = 1052416           // 水温
        private const val S_BRAKE_DEPTH = 1053440       // 刹车深度
        private const val S_ACCEL_DEPTH = 1053696       // 油门深度
        private const val S_SPEED_IPK = 1055232         // 仪表车速 km/h
        private const val S_GEAR = 2097664              // 档位事件

        private const val FUNC_DRIVE_MODE = 570491136   // 0x22010100
        private const val DRIVE_MODE_ZONE = 2
    }

    @Volatile var status: String = "未探测"; private set
    private var sensorMgr: Any? = null
    private var carFunction: Any? = null
    private var tpmsMgr: Any? = null
    private var lastAttemptMs = 0L
    private var lastTpmsAttemptMs = 0L

    private fun ensure(): Any? {
        sensorMgr?.let { return it }
        val now = SystemClock.elapsedRealtime()
        if (lastAttemptMs != 0L && now - lastAttemptMs < 5000) return null
        lastAttemptMs = now
        return try {
            val car = Class.forName(CAR).getMethod("create", Context::class.java)
                .invoke(null, ctx) ?: throw IllegalStateException("Car.create 返回 null")
            val iCar = Class.forName(ICAR)
            carFunction = try { iCar.getMethod("getICarFunction").invoke(car) } catch (_: Throwable) { null }
            val mgr = iCar.getMethod("getSensorManager").invoke(car)
                ?: throw IllegalStateException("getSensorManager 返回 null")
            sensorMgr = mgr
            status = "已连接 ISensor"
            Log.i(TAG, "ECARX sensor channel connected: ${mgr.javaClass.name}")
            mgr
        } catch (t: Throwable) {
            val cause = (t as? java.lang.reflect.InvocationTargetException)?.cause ?: t
            status = "不可用：${cause.javaClass.simpleName}: ${cause.message}"
            Log.w(TAG, "ECARX sensor channel failed: $status")
            null
        }
    }

    private fun latest(mgr: Any, id: Int): Float? = try {
        val v = Class.forName(ISENSOR)
            .getMethod("getSensorLatestValue", Int::class.javaPrimitiveType)
            .invoke(mgr, id)
        (v as? Number)?.toFloat()?.takeIf { it.isFinite() }
    } catch (_: Throwable) { null }

    private fun event(mgr: Any, id: Int): Int? = try {
        val v = Class.forName(ISENSOR)
            .getMethod("getSensorEvent", Int::class.javaPrimitiveType)
            .invoke(mgr, id)
        (v as? Number)?.toInt()
    } catch (_: Throwable) { null }

    private fun gearOf(e: Int?): String? = when (e) {
        2097712 -> "P"
        2097728 -> "R"
        2097680 -> "N"
        2097696 -> "D"
        in 2097665..2097674 -> "M${(e ?: 0) - 2097664}"
        else -> null
    }

    private fun driveMode(): String? {
        val fn = carFunction ?: return null
        val raw = try {
            val m2 = fn.javaClass.methods.firstOrNull {
                it.name == "getFunctionValue" && it.parameterTypes.size == 2 }
            val m1 = fn.javaClass.methods.firstOrNull {
                it.name == "getFunctionValue" && it.parameterTypes.size == 1 }
            when {
                m2 != null -> (m2.invoke(fn, FUNC_DRIVE_MODE, DRIVE_MODE_ZONE) as? Number)?.toInt()
                m1 != null -> (m1.invoke(fn, FUNC_DRIVE_MODE) as? Number)?.toInt()
                else -> null
            }
        } catch (_: Throwable) { null } ?: return null
        return when (raw) {
            570491137, 570491152, 570491156 -> "ECO"
            570491138, 570491153 -> "舒适"
            570491139, 570491144 -> "运动"
            570491157 -> "赛道"
            570491145 -> "雪地"
            570491146, 570491147, 570491149, 570491155 -> "越野"
            570491142, 570491143, 570491148 -> "混动"
            570491200 -> "个性化"
            else -> null
        }
    }

    /** 四轮胎压 kPa（左前/右前/左后/右后），任一读不到为 null。 */
    fun tirePressuresKpa(): List<Float?>? {
        val mgr = ensureTpms() ?: return null
        val getState = mgr.javaClass.methods.firstOrNull {
            it.name == "getTireState" && it.parameterTypes.size == 1 } ?: return null
        fun bar(pos: Int): Float? {
            return try {
                val st = getState.invoke(mgr, pos) ?: return null
                val raw = st.javaClass.methods.firstOrNull {
                    it.name == "getPressure" && it.parameterTypes.isEmpty() }
                    ?.invoke(st) as? Number
                raw?.toFloat()?.takeIf { it.isFinite() && it > 1f && it < 637.5f }
            } catch (_: Throwable) { null }
        }
        val list = listOf(bar(1), bar(3), bar(2), bar(4))
        return if (list.all { it == null }) null else list
    }

    private fun ensureTpms(): Any? {
        tpmsMgr?.let { return it }
        val now = SystemClock.elapsedRealtime()
        if (lastTpmsAttemptMs != 0L && now - lastTpmsAttemptMs < 15000) return null
        lastTpmsAttemptMs = now
        return try {
            val inst = Class.forName(TPMS).getMethod("create", Context::class.java)
                .invoke(null, ctx) ?: return null
            try { inst.javaClass.getMethod("connect").invoke(inst) } catch (_: Throwable) {}
            tpmsMgr = inst
            inst
        } catch (_: Throwable) { null }
    }

    /**
     * 读取一轮，返回 signal key -> 值（与 VehicleDataProvider 的 ecarx map 同键）。
     * speed 已换算 km/h；gear/driveMode 为字符串；tire 为最低胎压 kPa。
     */
    fun read(slow: Boolean): Map<String, Any> {
        val mgr = ensure() ?: return emptyMap()
        val out = HashMap<String, Any>()
        // 快速项
        val ipk = latest(mgr, S_SPEED_IPK)?.takeIf { it in 0f..320f }
        val ms = if (ipk == null) latest(mgr, S_SPEED_MS)?.takeIf { it in 0f..90f } else null
        (ipk ?: ms?.times(3.6f))?.let { out["speed"] = it }
        latest(mgr, S_RPM)?.takeIf { it in 0f..10000f }?.let { out["rpm"] = it }
        gearOf(event(mgr, S_GEAR))?.let { out["gear"] = it }
        if (!slow) return out
        latest(mgr, S_COOLANT)?.takeIf { it in -40f..160f }?.let { out["coolant"] = it }
        latest(mgr, S_AMBIENT)?.takeIf { it in -50f..80f }?.let { out["outsideTemp"] = it }
        latest(mgr, S_RANGE)?.takeIf { it in 0f..2000f }?.let { out["range"] = it }
        latest(mgr, S_ODOMETER)?.takeIf { it > 0f && it <= 2_000_000f }?.let { out["odometer"] = it }
        latest(mgr, S_FUEL)?.let { raw ->
            val pct = when {
                raw in 0.1f..100f -> raw
                raw > 100f -> (raw / 1000f).takeIf { it in 1f..100f }
                else -> null
            }
            pct?.let { out["fuelPct"] = it }
        }
        latest(mgr, S_BRAKE_DEPTH)?.takeIf { it in 0f..100f }?.let { out["brakeDepth"] = it }
        latest(mgr, S_ACCEL_DEPTH)?.takeIf { it in 0f..100f }?.let { out["accelDepth"] = it }
        driveMode()?.let { out["driveMode"] = it }
        tirePressuresKpa()?.let { list ->
            out["tirePressures"] = list.joinToString("/") { it?.let { v -> "%.0f".format(v) } ?: "--" }
            list.filterNotNull().minOrNull()?.let { out["tire"] = it }
        }
        return out
    }
}
