package sim

import com.ak.lynk03dash.SpeedLayout
import com.ak.lynk03dash.TelltaleLogic
import com.ak.lynk03dash.LampState
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * 布局仿真渲染（AWT，不依赖 Android）：
 * 用与 App 相同的 SpeedLayout / TelltaleLogic 逻辑和真实字体度量，
 * 画出「码表 + km/h + 档位徽章」关键区域，直观验证三位数车速不再重叠、
 * 以及指示灯三态颜色可区分。
 *
 * 输出：sim/out/layout_speed_sim.png、telltales_sim.png
 */

private val BG = Color(10, 16, 28)

private fun font(size: Float, bold: Boolean = true) =
    Font("SansSerif", if (bold) Font.BOLD else Font.PLAIN, size.toInt())

fun main() {
    System.setProperty("java.awt.headless", "true")
    val outDir = File(System.getenv("SIM_OUT") ?: "sim/out").apply { mkdirs() }
    renderSpeedLayout(File(outDir, "layout_speed_sim.png"))
    renderTelltales(File(outDir, "telltales_sim.png"))
    println("rendered -> ${outDir.absolutePath}")
}

private fun renderSpeedLayout(out: File) {
    val scenarios = listOf(
        Scenario("86 km/h · 两位 · 定版字号 220px", "86", fit = true),
        Scenario("120 km/h · 旧逻辑 固定 220px（问题复现）", "120", fit = false),
        Scenario("120 km/h · 新逻辑 自适应字号", "120", fit = true),
        Scenario("240 km/h · 新逻辑 自适应字号", "240", fit = true)
    )
    val rowH = 300
    val top = 70
    val w = 1320
    val h = top + scenarios.size * rowH + 20
    val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    val g = img.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    g.color = BG
    g.fillRect(0, 0, w, h)
    g.color = Color(230, 238, 248)
    g.font = font(24f)
    g.drawString("码表布局仿真（1920x720 设计坐标 1:1 裁剪 x=700..1260）— 绿线=安全区 818/1098，红线=相邻元素边界", 24, 38)

    scenarios.forEachIndexed { idx, sc ->
        val rowTop = top + idx * rowH
        // 裁剪区域：设计 x 700..1260 -> 屏幕 x 30..590
        val dx = 30 - 700
        val dy = rowTop - 60
        val clip = g.create() as java.awt.Graphics2D
        clip.clipRect(30, rowTop, 560, 250)

        // 背景参考：模拟场景底色
        clip.color = Color(22, 30, 48)
        clip.fillRect(30, rowTop, 560, 250)

        // 边界参考线
        fun vline(x: Float, c: Color, label: String) {
            clip.color = c
            clip.stroke = BasicStroke(1.5f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, floatArrayOf(6f, 5f), 0f)
            clip.drawLine((x + dx).toInt(), rowTop, (x + dx).toInt(), rowTop + 250)
            clip.stroke = BasicStroke(1f)
            clip.font = font(11f, false)
            clip.drawString(label, (x + dx).toInt() + 3, rowTop + 14)
        }
        vline(798f, Color(255, 120, 120), "驾驶模式右缘 798")
        vline(818f, Color(110, 230, 150), "安全区 818")
        vline(1098f, Color(110, 230, 150), "安全区 1098")
        vline(1104f, Color(255, 120, 120), "徽章 1104")
        vline(1108f, Color(255, 120, 120), "km/h 1108")

        // 驾驶模式文字（居中 768, 基线 262, 30px）
        clip.color = Color(228, 238, 248)
        clip.font = font(30f, false)
        clip.drawString("舒适", (768 + dx - clip.fontMetrics.stringWidth("舒适") / 2).toInt(), (262 + dy).toInt())

        // km/h（左对齐 1108, 基线 274, 30px）
        clip.font = font(30f, false)
        clip.drawString("km/h", (1108 + dx).toInt(), (274 + dy).toInt())

        // 档位徽章 1104..1196, 142..238（圆角 16）
        clip.color = Color(77, 178, 255, 46)
        clip.fillRoundRect((1104 + dx).toInt(), (142 + dy).toInt(), 92, 96, 32, 32)
        clip.color = Color(77, 178, 255)
        clip.stroke = BasicStroke(3f)
        clip.drawRoundRect((1104 + dx).toInt(), (142 + dy).toInt(), 92, 96, 32, 32)
        clip.stroke = BasicStroke(1f)
        clip.font = font(84f)
        clip.drawString("D", (1150 + dx - clip.fontMetrics.stringWidth("D") / 2).toInt(), (190 + dy + 30).toInt())

        // 车速数字：先按 220px 实测宽度，再走 SpeedLayout 自适应
        val bigFont = font(SpeedLayout.MAX_TEXT_SIZE)
        val wAtMax = bigFont.getStringBounds(sc.text, clip.fontRenderContext).width.toFloat()
        val size = if (sc.fit) SpeedLayout.fitTextSize(wAtMax) else SpeedLayout.MAX_TEXT_SIZE
        val textFont = font(size)
        val width = textFont.getStringBounds(sc.text, clip.fontRenderContext).width.toFloat()
        val left = SpeedLayout.CENTER_X - width / 2f
        val right = SpeedLayout.CENTER_X + width / 2f
        clip.font = textFont
        clip.color = if (sc.fit) Color.WHITE else Color(255, 110, 110)
        clip.drawString(
            sc.text,
            (SpeedLayout.CENTER_X + dx - clip.fontMetrics.stringWidth(sc.text) / 2f).toInt(),
            (SpeedLayout.BASELINE_Y + dy).toInt()
        )
        // 实测文本包围盒（细线）
        clip.color = Color(255, 255, 255, 70)
        clip.drawRect(left.toInt() + dx, (120 + dy), width.toInt(), 160)
        clip.dispose()

        // 右侧说明
        val tx = 620
        g.color = if (idx == 1) Color(255, 130, 130) else Color(230, 238, 248)
        g.font = font(22f)
        g.drawString(sc.label, tx, rowTop + 36)
        g.font = font(18f, false)
        g.color = Color(190, 210, 230)
        g.drawString("字号 %.1fpx（220px 时实测宽 %.1fpx）".format(size, wAtMax), tx, rowTop + 72)
        g.drawString("文本范围 x = %.1f .. %.1f（宽 %.1f）".format(left, right, width), tx, rowTop + 100)
        val overlap = SpeedLayout.overlaps(width)
        g.color = if (overlap) Color(255, 110, 110) else Color(110, 230, 150)
        g.font = font(20f)
        g.drawString(if (overlap) "✗ 重叠：压住 km/h 与档位徽章" else "✓ 不重叠：落在安全区 818..1098 内", tx, rowTop + 136)
        if (!overlap) {
            g.color = Color(150, 180, 205)
            g.font = font(16f, false)
            g.drawString("右缘距徽章左缘 %.1fpx，距 km/h %.1fpx".format(
                SpeedLayout.GEAR_BADGE_LEFT - right, SpeedLayout.KMH_LABEL_X - right), tx, rowTop + 164)
        }
    }
    g.dispose()
    ImageIO.write(img, "png", out)
}

private data class Scenario(val label: String, val text: String, val fit: Boolean)

private fun renderTelltales(out: File) {
    val w = 1120
    val h = 420
    val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    val g = img.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    g.color = BG
    g.fillRect(0, 0, w, h)
    g.color = Color(230, 238, 248)
    g.font = font(24f)
    g.drawString("指示灯三态仿真（真实模式读不到 ≠ 关闭）", 28, 40)

    // 与 DashboardView.drawTelltales 完全一致的取色
    fun colorFor(v: Boolean?, on: Color): Color = when (TelltaleLogic.state(v)) {
        LampState.ON -> on
        LampState.OFF -> Color(150, 168, 188, 46)
        LampState.UNKNOWN -> Color(255, 196, 82, 108)
    }
    val cols = listOf(
        Triple("亮 ON（true）", true, Color(255, 92, 92)),
        Triple("灭 OFF（false）", false, Color(255, 92, 92)),
        Triple("读不到 UNKNOWN（null）", null, Color(255, 92, 92))
    )
    cols.forEachIndexed { i, (label, v, on) ->
        val cx = 190 + i * 370
        val cy = 150
        val c = colorFor(v, on)
        g.color = Color(18, 26, 42)
        g.fillRoundRect(cx - 150, cy - 70, 300, 170, 18, 18)
        // 简化的安全带图标（圆头 + 斜带）
        g.color = c
        g.fillOval(cx - 60, cy - 34, 16, 16)
        g.stroke = BasicStroke(7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.drawLine(cx - 56, cy - 12, cx - 62, cy + 16)
        g.drawLine(cx - 84, cy - 12, cx - 24, cy + 20)
        g.drawLine(cx - 62, cy + 16, cx - 86, cy + 38)
        g.drawLine(cx - 62, cy + 16, cx - 30, cy + 38)
        g.stroke = BasicStroke(1f)
        g.font = font(18f, false)
        g.color = Color(225, 236, 248)
        g.drawString(label, cx - 130, cy + 78)
    }

    // 顶部常驻提示（真实模式且任一安全灯未知时）
    val unknown = TelltaleLogic.criticalUnknown(null, null, null, null, null)
    g.color = Color(96, 54, 0, 178)
    g.fillRoundRect(340, 300, 440, 46, 22, 22)
    g.color = Color(255, 196, 82, 150)
    g.stroke = BasicStroke(1.6f)
    g.drawRoundRect(340, 300, 440, 46, 22, 22)
    g.stroke = BasicStroke(1f)
    g.font = font(22f)
    g.color = Color(255, 214, 120)
    val banner = "报警信号未接入 · 请勿行车依赖"
    g.drawString(banner, 560 - g.fontMetrics.stringWidth(banner) / 2, 331)
    g.color = Color(150, 180, 205)
    g.font = font(15f, false)
    g.drawString("横幅显示条件 criticalUnknown(...) = $unknown（全读不到时显示）", 340, 378)
    g.dispose()
    ImageIO.write(img, "png", out)
}
