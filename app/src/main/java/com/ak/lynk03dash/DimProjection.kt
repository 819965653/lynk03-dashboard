package com.ak.lynk03dash

import android.os.IBinder
import android.os.Parcel
import android.util.Log

/**
 * 封装亿咖通 DimNaviService 的 binder 调用。
 *
 * 接口事实来自开源项目 DiPlay（GPL-3.0）的公开说明，此处为独立实现：
 * 服务名 "DimNaviService"，描述符 "ecarx.dimprotocol.custom.service.IDimNaviService"，
 * 事务码 9 = notifyDimProjectScreenSwitch(1 开 / 0 关)，事务码 10 = 读取投影状态。
 * ServiceManager.getService 是隐藏 API，只能反射调用。
 *
 * 注意：投影开关是整机共享状态，原厂地图也会抢占；调用方必须在退出时释放。
 */
object DimProjection {
    private const val TAG = "Lynk03Dash"
    private const val SERVICE_NAME = "DimNaviService"
    private const val DESCRIPTOR = "ecarx.dimprotocol.custom.service.IDimNaviService"
    private const val TXN_SET_SWITCH = 9
    private const val TXN_GET_STATE = 10

    private fun binder(): IBinder? {
        return try {
            val sm = Class.forName("android.os.ServiceManager")
            val getService = sm.getMethod("getService", String::class.java)
            getService.invoke(null, SERVICE_NAME) as? IBinder
        } catch (t: Throwable) {
            // 隐藏 API 被拦时抛的是 NoClassDefFoundError（Error 而非 Exception），必须用 Throwable 兜住
            Log.e(TAG, "getService($SERVICE_NAME) failed: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    /** DimNaviService 是否存在（控制台诊断用；不存在多半不是亿咖通车机）。 */
    fun isServiceAvailable(): Boolean {
        val b = binder()
        val alive = b?.isBinderAlive == true
        Log.i(TAG, "DimNaviService available=${b != null} alive=$alive")
        return b != null
    }

    /** 开/关仪表投影图层。返回是否成功发出调用。 */
    fun setProjection(on: Boolean): Boolean {
        val b = binder() ?: run {
            Log.w(TAG, "DimNaviService not found (not an ECARX head unit?)")
            return false
        }
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            data.writeInt(if (on) 1 else 0)
            val ok = b.transact(TXN_SET_SWITCH, data, reply, 0)
            reply.readException()
            Log.i(TAG, "notifyDimProjectScreenSwitch(${if (on) 1 else 0}) transact=$ok")
            ok
        } catch (t: Throwable) {
            Log.e(TAG, "setProjection($on) failed: ${t.javaClass.simpleName}: ${t.message}")
            false
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    /** 读取当前投影状态：1 开 / 0 关 / -1 读取失败。 */
    fun getProjectionState(): Int {
        val b = binder() ?: return -1
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            val ok = b.transact(TXN_GET_STATE, data, reply, 0)
            if (!ok) return -1
            reply.readException()
            val v = reply.readInt()
            Log.i(TAG, "projection state=$v")
            v
        } catch (t: Throwable) {
            Log.e(TAG, "getProjectionState failed: ${t.javaClass.simpleName}: ${t.message}")
            -1
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}
