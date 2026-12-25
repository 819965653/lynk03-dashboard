package com.ak.lynk03dash

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.Settings
import android.util.Log
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** 一项信号的读取结果：value=null 表示读不到（绝不用假数据填充）。 */
data class SignalReading(val value: Any?, val source: String, val status: String)

/** 真实车辆状态快照（全部可空，null=未知/读不到）。 */
data class VehicleSnapshot(
    var speedKmh: Float? = null, var rpm: Float? = null, var gear: String? = null,
    var fuelPct: Int? = null, var rangeKm: Int? = null, var coolantC: Int? = null,
    var odometerKm: Int? = null, var tripKm: Float? = null,
    var doorOpen: BooleanArray = BooleanArray(4), var doorKnown: Boolean = false,
    var trunkOpen: Boolean? = null, var seatBelt: Boolean? = null,
    var parkingBrake: Boolean? = null, var lowBeam: Boolean? = null,
    var highBeam: Boolean? = null, var autoHold: Boolean? = null,
    var tireWarn: Boolean? = null, var turnLeft: Boolean? = null,
    var turnRight: Boolean? = null, var driveMode: String? = null,
    var outsideTempC: Int? = null, var speedLimitKmh: Int? = null,
    var brake: Boolean? = null
)

/**
 * 原车信号读取（第 5 步）。多通道探测、逐项隔离，读不到返回 null 不崩溃：
 *
 * 通道 A（优先）：AOSP android.car CarPropertyManager，属性 ID 按名反射
 *   android.car.VehiclePropertyIds（缺失时用公开的 AOSP 常量兜底）。
 *   注意权限分级：GEAR_SELECTION/PARKING_BRAKE_ON/ENV_OUTSIDE_TEMPERATURE
 *   为 normal；PERF_VEHICLE_SPEED/FUEL_LEVEL/RANGE_REMAINING 为 dangerous
 *   （需运行时授权）；ENGINE_RPM/ENGINE_COOLANT_TEMP/PERF_ODOMETER/
 *   TIRE_PRESSURE/TURN_SIGNAL_STATE 为 signaturePrivileged，普通第三方
 *   App 大概率读不到——读不到就如实显示 --，靠通道 B 补。
 * 通道 B：ECARX AdaptAPI 反射探测。亿咖通 adapterapi jar 在部分车型挂
 *   boot classpath，普通 App 可反射到类；入口类名来自公开线索
 *   （com.ecarx.xui.adaptapi.car.Car / car.vehicle.IVehicle / IBcm /
 *   IDriveMode / tpms.TPMS 等），方法名未知，故做通用 getter 扫描：
 *   枚举门面对象及二级接口对象的无参 get/is 方法，按方法名关键词映射信号，
 *   发现结果全部打日志并显示在诊断页，供实车回传后精确化。
 * 通道 C：高德车机版标准广播 AUTONAVI_STANDARD_BROADCAST_SEND
 *   （KEY_TYPE=10001 含 CUR_SPEED / LIMITED_SPEED），仅作车速/限速兜底。
 * 通道 D：GPS 车速（LocationManager），仅当前三通道都无车速时兜底，
 *   诊断页明确标注来源=GPS，不冒充原车信号。
 * 另对 Settings.Global/System 常见键做一次性探测并打日志（只诊断不用值，
 * 避免把不明来源的数当车况显示）。
 */
class VehicleDataProvider(private val ctx: Context) {
    companion object { private const val TAG = "Lynk03Dash" }

    @Volatile var snapshot = VehicleSnapshot(); private set
    /** 每项信号的来源/状态，供控制台诊断页展示。 */
    @Volatile var readings: Map<String, SignalReading> = emptyMap(); private set
    @Volatile var channelInfo: String = "未启动"; private set
    @Volatile var discoveredMethods: List<String> = emptyList(); private set

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    @Volatile private var running = false
    private var tickCount = 0

    // ---- 通道 A 状态 ----
    private var carManager: Any? = null       // CarPropertyManager
    private var carObj: Any? = null           // android.car.Car
    private var aospStatus = "未探测"
    private val propIds = HashMap<String, Int>()

    // ---- 通道 B 状态 ----
    private data class EcarxGetter(val obj: Any, val method: Method, val signal: String, val desc: String)
    private var ecarxGetters: List<EcarxGetter> = emptyList()
    private val sensorChannel = EcarxSensorChannel(ctx)
    private var ecarxStatus = "未探测"
    private var ecarxProbed = false

    // ---- 通道 C/D 状态 ----
    @Volatile private var amapSpeedKmh: Float? = null
    @Volatile private var amapLimitKmh: Int? = null
    @Volatile private var amapAtMs = 0L
    @Volatile private var amapLimitAtMs = 0L
    @Volatile private var gpsSpeedKmh: Float? = null
    @Volatile private var gpsAtMs = 0L
    private var receiver: BroadcastReceiver? = null
    private var locListener: LocationListener? = null

    fun start() {
        if (running) return
        running = true
        thread = HandlerThread("vehicle-data").apply { start() }
        handler = Handler(thread!!.looper)
        registerBroadcast()
        registerGps()
        handler?.post { probeChannels() }
        handler?.post(pollRunnable)
        Log.i(TAG, "VehicleDataProvider started")
    }

    fun stop() {
        running = false
        handler?.removeCallbacksAndMessages(null)
        thread?.quitSafely(); thread = null; handler = null
        receiver?.let { try { ctx.unregisterReceiver(it) } catch (e: Exception) { } }
        receiver = null
        locListener?.let {
            try { (ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
                .removeUpdates(it) } catch (e: Exception) { }
        }
        locListener = null
        try { carObj?.javaClass?.getMethod("disconnect")?.invoke(carObj) } catch (e: Exception) { }
        carObj = null; carManager = null
        Log.i(TAG, "VehicleDataProvider stopped")
    }

    /**
     * 运行时权限授予后由 Activity 回调：补注册 GPS 兜底（首次启动时无权限会跳过），
     * 并重试之前失败的 AOSP 探测。重复调用安全。
     */
    fun onPermissionsChanged() {
        handler?.post {
            if (!running) return@post
            registerGps()
            if (carManager == null) probeAosp()
            Log.i(TAG, "permissions changed -> gps=${locListener != null} aosp=$aospStatus")
        }
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            try { pollOnce() } catch (e: Exception) { Log.e(TAG, "poll failed", e) }
            handler?.postDelayed(this, 250)
        }
    }

    // ================= 通道探测 =================

    private fun probeChannels() {
        // 厂商接口/隐藏 API 被拦时可能抛 Error（NoClassDefFoundError 等），这里兜住，绝不带崩进程
        try { probeAosp() } catch (t: Throwable) {
            aospStatus = "异常：${t.javaClass.simpleName}: ${rootMsg(t)}"
            Log.e(TAG, "probeAosp crashed", t)
        }
        try { probeEcarx() } catch (t: Throwable) {
            ecarxStatus = "异常：${t.javaClass.simpleName}: ${rootMsg(t)}"
            Log.e(TAG, "probeEcarx crashed", t)
        }
        try { probeSettingsKeys() } catch (t: Throwable) { Log.w(TAG, "probeSettings failed: ${rootMsg(t)}") }
        channelInfo = "AOSP Car: $aospStatus\nECARX AdaptAPI: $ecarxStatus\nECARX 传感器: ${sensorChannel.status}"
        Log.i(TAG, "channels: $channelInfo")
    }

    /** AOSP android.car：反射创建 Car 并取 CarPropertyManager。 */
    private fun probeAosp() {
        try {
            val carCls = Class.forName("android.car.Car")
            val create = carCls.methods.firstOrNull {
                it.name == "createCar" && it.parameterTypes.size == 1 &&
                    Context::class.java.isAssignableFrom(it.parameterTypes[0])
            } ?: throw NoSuchMethodException("Car.createCar(Context)")
            carObj = create.invoke(null, ctx) ?: throw IllegalStateException("createCar 返回 null")
            val propService = try {
                carCls.getField("PROPERTY_SERVICE").get(null) as String
            } catch (e: Exception) { "property" }
            carManager = carObj!!.javaClass.getMethod("getCarManager", String::class.java)
                .invoke(carObj, propService)
                ?: throw IllegalStateException("getCarManager($propService) 返回 null")
            // 属性 ID 按名反射，缺失用公开 AOSP 常量兜底（见类注释来源）
            val fallback = mapOf(
                "PERF_VEHICLE_SPEED" to 0x11600207, "ENGINE_RPM" to 0x11600305,
                "FUEL_LEVEL" to 0x11600307, "GEAR_SELECTION" to 0x11400400,
                "INFO_FUEL_CAPACITY" to 0x11600104
            )
            val idsCls = try { Class.forName("android.car.VehiclePropertyIds") } catch (e: Exception) { null }
            for (name in AOSP_PROPS.keys + fallback.keys) {
                val id = try { idsCls?.getField(name)?.getInt(null) } catch (e: Exception) { null }
                    ?: fallback[name]
                if (id != null) propIds[name] = id
            }
            aospStatus = "可用（CarPropertyManager 已创建，属性ID ${propIds.size} 项）"
        } catch (t: Throwable) {
            aospStatus = "不可用：${t.javaClass.simpleName}: ${rootMsg(t)}"
            carManager = null
        }
        Log.i(TAG, "AOSP probe: $aospStatus")
    }

    /** ECARX AdaptAPI：反射门面类 + 通用 getter 扫描。 */
    private fun probeEcarx() {
        if (ecarxProbed) return
        ecarxProbed = true
        val facades = listOf(
            "com.ecarx.xui.adaptapi.car.Car",
            "com.ecarx.xui.adaptapi.Car",
            "com.ecarx.car.ECarXCar",
            "com.ecarx.car.VehicleAPI",
            "com.ecarx.vehicleapi.VehicleAPI",
            "com.ecarx.xui.adaptapi.tpms.TPMS",
            "com.ecarx.xui.adaptapi.tbox.TBox"
        )
        val found = mutableListOf<EcarxGetter>()
        val notes = mutableListOf<String>()
        for (clsName in facades) {
            val cls = try { Class.forName(clsName) } catch (t: Throwable) {
                notes.add("$clsName 类不存在"); continue
            }
            val inst = createFacade(cls)
            if (inst == null) { notes.add("$clsName 存在但无法创建实例"); continue }
            notes.add("$clsName 实例OK")
            scanGetters(inst, clsName, 0, found, HashSet())
        }
        ecarxGetters = found
        discoveredMethods = found.map { "${it.signal} <- ${it.desc}" }.sorted()
        ecarxStatus = if (found.isEmpty())
            "未发现可映射 getter（${notes.joinToString("；")}）"
        else "发现 ${found.size} 个候选 getter（${notes.joinToString("；")}）"
        Log.i(TAG, "ECARX probe: $ecarxStatus")
        discoveredMethods.forEach { Log.i(TAG, "ECARX getter: $it") }
    }

    private fun createFacade(cls: Class<*>): Any? {
        // 常见工厂：create(Context)/create()/getInstance(Context)/getInstance()/构造器
        for (name in listOf("create", "getInstance", "createCar", "createTbox")) {
            for (m in cls.methods.filter { it.name == name && Modifier.isStatic(it.modifiers) }) {
                try {
                    m.isAccessible = true
                    val inst = when {
                        m.parameterTypes.isEmpty() -> m.invoke(null)
                        m.parameterTypes.size == 1 &&
                            Context::class.java.isAssignableFrom(m.parameterTypes[0]) ->
                            m.invoke(null, ctx)
                        else -> continue
                    }
                    if (inst != null) return inst
                } catch (e: Exception) { Log.w(TAG, "ECARX ${cls.name}.$name 失败: ${rootMsg(e)}") }
            }
        }
        for (ctor in cls.constructors) {
            try {
                ctor.isAccessible = true
                return when {
                    ctor.parameterTypes.isEmpty() -> ctor.newInstance()
                    ctor.parameterTypes.size == 1 &&
                        Context::class.java.isAssignableFrom(ctor.parameterTypes[0]) ->
                        ctor.newInstance(ctx)
                    else -> continue
                }
            } catch (e: Exception) { }
        }
        return null
    }

    /** 扫描无参 get/is 方法并按名映射信号；对 getXxx() 返回的接口对象递归一层。 */
    private fun scanGetters(obj: Any, path: String, depth: Int,
                            out: MutableList<EcarxGetter>, seen: MutableSet<String>) {
        val cls = obj.javaClass
        for (m in cls.methods) {
            if (m.parameterTypes.isNotEmpty() || m.returnType == Void.TYPE) continue
            val n = m.name
            if (!n.startsWith("get") && !n.startsWith("is")) continue
            if (n in setOf("getClass", "getContext", "getApplicationContext")) continue
            val signal = EcarxSignalMap.forMethod(n)
            if (signal != null) {
                val key = "$signal:${cls.name}.$n"
                if (seen.add(key)) {
                    try { m.isAccessible = true } catch (e: Exception) { }
                    out.add(EcarxGetter(obj, m, signal, "${cls.simpleName}.$n()"))
                }
                continue
            }
            // 二级接口对象（如 getVehicle()->IVehicle、getBcm()->IBcm）
            if (depth < 1 && !m.returnType.isPrimitive &&
                m.returnType != String::class.java &&
                (m.returnType.name.startsWith("com.ecarx") || m.returnType.isInterface)) {
                try {
                    m.isAccessible = true
                    val sub = m.invoke(obj) ?: continue
                    scanGetters(sub, "$path.$n", depth + 1, out, seen)
                } catch (e: Exception) { Log.w(TAG, "ECARX $path.$n() 调用失败: ${rootMsg(e)}") }
            }
        }
    }

    private fun probeSettingsKeys() {
        val keys = listOf("vehicle_speed", "car_speed", "speed", "gear", "fuel_level",
            "odometer", "outside_temperature", "drive_mode")
        for (k in keys) {
            try {
                val v = Settings.Global.getString(ctx.contentResolver, k)
                    ?: Settings.System.getString(ctx.contentResolver, k)
                if (v != null) Log.i(TAG, "Settings 探测命中 $k=$v（仅诊断，未采用）")
            } catch (e: Exception) { }
        }
    }

    private fun registerBroadcast() {
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                if (intent == null) return
                try {
                    val keyType = intent.getIntExtra("KEY_TYPE", -1)
                    if (keyType == 10001) {
                        val cur = intent.getIntExtra("CUR_SPEED", -1)
                        if (cur >= 0) { amapSpeedKmh = cur.toFloat(); amapAtMs = System.currentTimeMillis() }
                        val lim = intent.getIntExtra("LIMITED_SPEED", -1)
                        if (lim > 0) { amapLimitKmh = lim; amapLimitAtMs = System.currentTimeMillis() }
                    }
                } catch (e: Exception) { Log.w(TAG, "AMap broadcast parse: ${e.message}") }
            }
        }
        try {
            ctx.registerReceiver(r, IntentFilter("AUTONAVI_STANDARD_BROADCAST_SEND"))
            receiver = r
            Log.i(TAG, "AMap broadcast receiver registered")
        } catch (e: Exception) { Log.w(TAG, "AMap receiver failed: ${e.message}") }
    }

    private fun registerGps() {
        if (locListener != null) return
        if (ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED) {
            Log.i(TAG, "GPS 兜底未启用：无定位权限")
            return
        }
        try {
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val listener = object : LocationListener {
                override fun onLocationChanged(loc: Location) {
                    if (loc.hasSpeed()) {
                        gpsSpeedKmh = loc.speed * 3.6f
                        gpsAtMs = System.currentTimeMillis()
                    }
                }
                @Deprecated("deprecated") override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
                override fun onProviderEnabled(p: String) {}
                override fun onProviderDisabled(p: String) {}
            }
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500, 0f, listener,
                Looper.getMainLooper())
            locListener = listener
            Log.i(TAG, "GPS speed fallback registered")
        } catch (e: Exception) { Log.w(TAG, "GPS register failed: ${e.message}") }
    }

    // ================= 轮询读取 =================

    /** AOSP 属性表：属性名 -> 信号键。 */
    private val AOSP_PROPS = mapOf(
        "PERF_VEHICLE_SPEED" to "speed", "PERF_VEHICLE_SPEED_DISPLAY" to "speedDisplay",
        "ENGINE_RPM" to "rpm", "GEAR_SELECTION" to "gear", "CURRENT_GEAR" to "gearCurrent",
        "FUEL_LEVEL" to "fuelMl", "INFO_FUEL_CAPACITY" to "fuelCapMl",
        "RANGE_REMAINING" to "range", "ENGINE_COOLANT_TEMP" to "coolant",
        "PERF_ODOMETER" to "odometer", "ENV_OUTSIDE_TEMPERATURE" to "outsideTemp",
        "PARKING_BRAKE_ON" to "parkingBrake", "TURN_SIGNAL_STATE" to "turn",
        "DOOR_POS" to "door", "TIRE_PRESSURE" to "tire",
        "FUEL_LEVEL_LOW" to "fuelLow", "NIGHT_MODE" to "night"
    )

    private fun pollOnce() {
        tickCount++
        val slow = tickCount % 4 == 0   // 慢速项 1s，快速项（车速/转速）250ms
        val now = System.currentTimeMillis()
        val snap = VehicleSnapshot()
        val rd = HashMap<String, SignalReading>()

        // ---- 通道 A ----
        val aosp = HashMap<String, Any?>()
        val aospErr = HashMap<String, String>()
        if (carManager != null) {
            for ((prop, key) in AOSP_PROPS) {
                if (!slow && key !in setOf("speed", "speedDisplay", "rpm", "gear", "turn")) {
                    // 慢速项沿用上次读数
                    readings[key]?.let { rd[key] = it }
                    continue
                }
                val id = propIds[prop]
                if (id == null) { aospErr[key] = "属性ID未知"; continue }
                val (v, err) = readAospProperty(id, key)
                if (v != null) aosp[key] = v else aospErr[key] = err ?: "读不到"
            }
        }
        // ---- 通道 B：精确传感器 ID 优先，泛型 getter 扫描兜底 ----
        val ecarx = HashMap<String, Any?>()
        try {
            for ((k, v) in sensorChannel.read(slow)) ecarx[k] = v
        } catch (t: Throwable) { Log.w(TAG, "sensor channel read failed: ${rootMsg(t)}") }
        val ecarxErr = HashMap<String, String>()
        for (g in ecarxGetters) {
            if (!slow && g.signal !in setOf("speed", "rpm", "gear", "turn")) continue
            if (ecarx.containsKey(g.signal)) continue
            try {
                val v = g.method.invoke(g.obj)
                if (v != null) ecarx[g.signal] = v
                else ecarxErr[g.signal] = "${g.desc} 返回 null"
            } catch (e: Exception) {
                ecarxErr[g.signal] = "${g.desc}: ${rootMsg(e)}"
            }
        }

        fun pick(key: String, aospKey: String = key): Pair<Any?, SignalReading> {
            aosp[aospKey]?.let { return it to SignalReading(it, "AOSP Car", "OK") }
            ecarx[key]?.let { return it to SignalReading(it, "ECARX AdaptAPI", "OK") }
            val err = listOfNotNull(aospErr[aospKey]?.let { "AOSP:$it" },
                ecarxErr[key]?.let { "ECARX:$it" }).joinToString("；")
                .ifEmpty { "无通道" }
            return null to SignalReading(null, "-", err)
        }
        fun num(v: Any?): Float? = when (v) {
            is Number -> v.toFloat()
            is Boolean -> if (v) 1f else 0f
            is String -> v.toFloatOrNull()
            else -> null
        }
        fun bool(v: Any?): Boolean? = when (v) {
            is Boolean -> v
            is Number -> v.toInt() != 0
            is String -> when (v.lowercase()) { "true", "1", "on", "open" -> true
                "false", "0", "off", "close", "closed" -> false; else -> null }
            else -> null
        }

        // 车速：AOSP(m/s) -> ECARX(km/h 假设，诊断标注) -> 高德(5s 过期) -> GPS(5s 过期)
        run {
            val (v, r) = pick("speed")
            val amapFresh = SignalMath.fresh(amapSpeedKmh, amapAtMs, now, SignalMath.AMAP_SPEED_TTL_MS)
            val gpsFresh = SignalMath.fresh(gpsSpeedKmh, gpsAtMs, now, SignalMath.AMAP_SPEED_TTL_MS)
            val kmh = when {
                v != null && r.source == "AOSP Car" -> num(v)?.let { SignalMath.aospSpeedToKmh(it) }
                v != null -> num(v)?.let { SignalMath.ecarxSpeedToKmh(it) }
                amapFresh != null -> {
                    rd["speed"] = SignalReading(amapFresh, "高德广播", "OK"); amapFresh }
                gpsFresh != null -> {
                    rd["speed"] = SignalReading(gpsFresh, "GPS(非原车)", "兜底"); gpsFresh }
                else -> null
            }
            if (v != null) rd["speed"] = SignalReading(kmh, r.source,
                if (r.source == "ECARX AdaptAPI") "OK(单位假设km/h待实车核对)" else r.status)
            else if (!rd.containsKey("speed")) rd["speed"] = r
            snap.speedKmh = kmh
        }
        // 转速
        run {
            val (v, r) = pick("rpm")
            snap.rpm = SignalMath.rpm(num(v))
            rd["rpm"] = SignalReading(snap.rpm, r.source, r.status)
        }
        // 档位：AOSP VehicleGear 位值(1=N 2=R 4=P 8=D) / ECARX 字符串或整数
        run {
            val (v, r) = pick("gear")
            snap.gear = when (v) {
                is String -> SignalMath.ecarxGear(v)
                is Number -> SignalMath.aospGear(v.toInt())
                else -> null
            }
            rd["gear"] = SignalReading(snap.gear ?: v, r.source,
                if (v != null && snap.gear == null) "原值=$v 未识别映射" else r.status)
        }
        // 油量：AOSP FUEL_LEVEL(ml)/容量 -> ECARX 百分比
        run {
            val ml = num(aosp["fuelMl"]); val cap = num(aosp["fuelCapMl"])
            val pctE = num(ecarx["fuelPct"])
            snap.fuelPct = SignalMath.fuelPct(ml, cap, pctE)
            rd["fuelPct"] = SignalReading(snap.fuelPct,
                when { ml != null && cap != null -> "AOSP Car"
                       pctE != null -> "ECARX AdaptAPI"; else -> "-" },
                when { snap.fuelPct != null -> "OK"
                       ml != null -> "有油量ml=$ml 但容量读不到"
                       else -> listOfNotNull(aospErr["fuelMl"]?.let { "AOSP:$it" },
                           ecarxErr["fuelPct"]?.let { "ECARX:$it" }).joinToString("；")
                           .ifEmpty { "无通道" } })
        }
        run { val (v, r) = pick("range")
            snap.rangeKm = SignalMath.rangeKm(num(v))
            rd["range"] = SignalReading(snap.rangeKm, r.source, r.status) }
        run { val (v, r) = pick("coolant")
            snap.coolantC = SignalMath.coolant(num(v))
            rd["coolant"] = SignalReading(snap.coolantC, r.source, r.status) }
        run { val (v, r) = pick("odometer")
            // AOSP PERF_ODOMETER 单位米；ECARX 假设 km（诊断标注）
            val n = num(v)
            snap.odometerKm = if (r.source == "AOSP Car")
                SignalMath.odometerKm(n, null) else SignalMath.odometerKm(null, n)
            rd["odometer"] = SignalReading(snap.odometerKm, r.source,
                if (r.source == "ECARX AdaptAPI") "OK(单位假设km待核对)" else r.status) }
        run { val (v, r) = pick("trip")
            snap.tripKm = SignalMath.tripKm(num(v))
            rd["trip"] = SignalReading(snap.tripKm, r.source, r.status) }
        run { val (v, r) = pick("outsideTemp")
            snap.outsideTempC = SignalMath.outsideTemp(num(v))
            rd["outsideTemp"] = SignalReading(snap.outsideTempC, r.source, r.status) }
        run { val (v, r) = pick("parkingBrake")
            snap.parkingBrake = bool(v)
            rd["parkingBrake"] = SignalReading(snap.parkingBrake, r.source, r.status) }
        run { val (v, r) = pick("seatBelt")
            snap.seatBelt = bool(v)
            rd["seatBelt"] = SignalReading(snap.seatBelt, r.source, r.status) }
        run { val (v, r) = pick("trunk")
            snap.trunkOpen = bool(v)
            rd["trunk"] = SignalReading(snap.trunkOpen, r.source, r.status) }
        run { val (v, r) = pick("autoHold")
            snap.autoHold = bool(v)
            rd["autoHold"] = SignalReading(snap.autoHold, r.source, r.status) }
        run { val (v, r) = pick("lowBeam")
            snap.lowBeam = bool(v)
            rd["lowBeam"] = SignalReading(snap.lowBeam, r.source, r.status) }
        run { val (v, r) = pick("highBeam")
            snap.highBeam = bool(v)
            rd["highBeam"] = SignalReading(snap.highBeam, r.source, r.status) }
        run { val (v, r) = pick("driveMode")
            snap.driveMode = SignalMath.driveMode(v)
            rd["driveMode"] = SignalReading(snap.driveMode ?: v, r.source,
                if (v is Number) "OK(整数映射待实车核对)" else r.status) }
        // 转向：AOSP TURN_SIGNAL_STATE(0无/1左/2右/3双闪) 或 ECARX
        run {
            val (v, r) = pick("turn")
            val (left, right) = SignalMath.turnSignals(num(v)?.toInt())
            snap.turnLeft = left
            snap.turnRight = right
            rd["turn"] = SignalReading(v, r.source,
                if (v != null) "OK(原值=$v)" else r.status)
        }
        // 车门：AOSP DOOR_POS 按区域读（readAospProperty 已汇总任一开）/ ECARX
        run {
            val (v, r) = pick("door")
            val anyOpen = bool(v)
            snap.doorKnown = anyOpen != null
            if (anyOpen == true) snap.doorOpen = booleanArrayOf(true, false, false, false)
            rd["door"] = SignalReading(v, r.source,
                if (v != null) "OK(任一门开=$anyOpen，逐门待实车细化)" else r.status)
        }
        run { val (v, r) = pick("tire")
            val p = num(v)
            snap.tireWarn = SignalMath.tireWarn(p)
            rd["tire"] = SignalReading(v, r.source,
                if (v != null) "OK(胎压原值=$v kPa假设)" else r.status) }
        // 限速：导航广播值有 60s 时效，导航退出后自动过期，不再一直挂着
        val limit = SignalMath.fresh(amapLimitKmh, amapLimitAtMs, now, SignalMath.AMAP_LIMIT_TTL_MS)
        snap.speedLimitKmh = limit
        rd["speedLimit"] = SignalReading(limit,
            if (limit != null) "高德广播" else "-",
            when {
                limit != null -> "OK"
                amapLimitKmh != null -> "已过期（超过 ${SignalMath.AMAP_LIMIT_TTL_MS / 1000}s 无广播）"
                else -> "无导航广播"
            })

        // 慢速项在非慢速轮次沿用上次快照，避免闪烁成 null
        if (!slow) {
            val old = snapshot
            snap.fuelPct = snap.fuelPct ?: old.fuelPct
            snap.rangeKm = snap.rangeKm ?: old.rangeKm
            snap.coolantC = snap.coolantC ?: old.coolantC
            snap.odometerKm = snap.odometerKm ?: old.odometerKm
            snap.tripKm = snap.tripKm ?: old.tripKm
            snap.outsideTempC = snap.outsideTempC ?: old.outsideTempC
            snap.parkingBrake = snap.parkingBrake ?: old.parkingBrake
            snap.seatBelt = snap.seatBelt ?: old.seatBelt
            snap.trunkOpen = snap.trunkOpen ?: old.trunkOpen
            snap.autoHold = snap.autoHold ?: old.autoHold
            snap.lowBeam = snap.lowBeam ?: old.lowBeam
            snap.highBeam = snap.highBeam ?: old.highBeam
            snap.driveMode = snap.driveMode ?: old.driveMode
            snap.tireWarn = snap.tireWarn ?: old.tireWarn
            if (!snap.doorKnown && old.doorKnown) {
                snap.doorKnown = true; snap.doorOpen = old.doorOpen
            }
        }
        if (slow) channelInfo =
            "AOSP Car: $aospStatus\nECARX AdaptAPI: $ecarxStatus\nECARX 传感器: ${sensorChannel.status}"
        snapshot = snap
        // 非慢速轮次没采样的慢速项沿用上一轮诊断读数，避免诊断页 3/4 时间闪成 --（见 DiagnosticsMerge）
        val merged = DiagnosticsMerge.carryForward(rd, readings, slow)
        readings = merged
        if (tickCount % 20 == 1) {  // 每 5 秒打一轮逐项诊断
            for ((k, r) in merged.toSortedMap())
                Log.i(TAG, "signal $k=${r.value} src=${r.source} ${r.status}")
        }
    }

    /** 读 AOSP 属性：先 getProperty 通用接口，区域依次试 0 与常见 area 掩码。 */
    private fun readAospProperty(id: Int, key: String): Pair<Any?, String?> {
        val mgr = carManager ?: return null to "CarPropertyManager 不可用"
        // 车门/胎压按 AOSP area 掩码逐区读取：
        // VehicleAreaDoor: ROW_1_LEFT=0x01000000, ROW_1_RIGHT=0x04000000,
        //                  ROW_2_LEFT=0x10000000, ROW_2_RIGHT=0x40000000（0 为全局）
        // VehicleAreaWheel: FL=1, FR=2, RL=4, RR=8
        val areas = when (key) {
            "door" -> intArrayOf(0, 0x01000000, 0x04000000, 0x10000000, 0x40000000)
            "tire" -> intArrayOf(0, 1, 2, 4, 8)
            else -> intArrayOf(0)
        }
        var lastErr: String? = null
        var anyDoorOpen: Boolean? = null
        for (area in areas) {
            try {
                val m = mgr.javaClass.methods.firstOrNull {
                    it.name == "getProperty" && it.parameterTypes.size == 3
                } ?: throw NoSuchMethodException("getProperty(Class,int,int)")
                val cls = when (key) {
                    "gear", "gearCurrent", "parkingBrake", "turn", "door", "fuelLow", "night" ->
                        Integer::class.java
                    else -> java.lang.Float::class.java
                }
                val result = m.invoke(mgr, cls, id, area) ?: continue
                val value = try {
                    result.javaClass.getMethod("getValue").invoke(result)
                } catch (e: Exception) { result }
                if (value == null) continue
                if (key == "door") {
                    val open = (value as? Number)?.toInt()?.let { it != 0 } ?: false
                    anyDoorOpen = (anyDoorOpen ?: false) || open
                    continue
                }
                return value to null
            } catch (e: Exception) {
                lastErr = rootMsg(e)
                // 权限类错误不必再试其他区域
                if (lastErr.contains("permission", true) ||
                    lastErr.contains("SecurityException")) break
            }
        }
        if (key == "door" && anyDoorOpen != null) return anyDoorOpen to null
        return null to lastErr
    }

    private fun rootMsg(e: Throwable): String {
        var t: Throwable = e
        while (t.cause != null && t.cause !== t) t = t.cause!!
        return "${t.javaClass.simpleName}: ${t.message ?: ""}".trim()
    }

    /** 诊断页文本：通道状态 + 逐项信号值/来源/状态 + 发现的 ECARX getter。 */
    fun diagnosticsText(): String {
        val sb = StringBuilder()
        sb.append(channelInfo).append("\n")
        sb.append("权限: 车速=${perm("android.car.permission.CAR_SPEED")} " +
            "能量=${perm("android.car.permission.CAR_ENERGY")} " +
            "定位=${perm(Manifest.permission.ACCESS_FINE_LOCATION)}\n")
        sb.append("— 信号（null/-- = 读不到，不显示假数据）—\n")
        val labels = linkedMapOf(
            "speed" to "车速km/h", "rpm" to "转速rpm", "gear" to "档位",
            "fuelPct" to "油量%", "range" to "续航km", "coolant" to "水温°C",
            "odometer" to "总里程km", "trip" to "Trip km", "door" to "车门",
            "trunk" to "尾厢", "seatBelt" to "安全带", "parkingBrake" to "驻车",
            "lowBeam" to "近光", "highBeam" to "远光", "autoHold" to "自动驻车",
            "turn" to "转向", "tire" to "胎压", "driveMode" to "驾驶模式",
            "outsideTemp" to "车外温度°C", "speedLimit" to "限速km/h"
        )
        for ((k, label) in labels) {
            val r = readings[k]
            sb.append("$label: ${r?.value ?: "--"}  [${r?.source ?: "-"}] ${r?.status ?: "未读"}\n")
        }
        if (discoveredMethods.isNotEmpty()) {
            sb.append("— ECARX 发现的 getter（请截图回传）—\n")
            discoveredMethods.take(40).forEach { sb.append("  $it\n") }
        }
        return sb.toString()
    }

    private fun perm(p: String): String =
        if (ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED) "已授权" else "未授权"
}
