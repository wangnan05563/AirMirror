package io.github.wangnan05563.airmirror.pc.multi

import java.awt.GraphicsEnvironment
import java.awt.image.BufferedImage
import javax.swing.SwingUtilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test

class TerminalTileViewTest {

    private fun entry(
        id: String = "dev-1",
        name: String = "设备$id",
        alias: String? = null,
        state: TerminalSessionState = TerminalSessionState.ACTIVE,
        role: SyncRole = SyncRole.NOT_IN_GROUP,
        security: TerminalSecurity = TerminalSecurity.SECURE,
        lagging: Boolean = false,
    ): TerminalEntry = TerminalEntry(
        deviceId = id,
        name = name,
        host = "192.168.1.10",
        port = 4001,
        alias = alias,
        sessionState = state,
        syncRole = role,
        security = security,
        lagging = lagging,
    )

    @Test
    fun `tile mapper composes title badges footer and overlay per state - FR-07 FR-09`() {
        // 只读未授权（同步关闭）：无角色徽标/同步徽标，覆盖层「只读 · 未授权控制」+「请求控制」
        val readOnly = TerminalTileMapper.resolve(entry(name = "客厅手机", alias = "备用机", state = TerminalSessionState.READ_ONLY), syncEnabled = false)
        assertEquals("备用机", readOnly.title)
        assertEquals("⋯", readOnly.menuLabel)
        assertNull(readOnly.roleBadge)
        assertNull(readOnly.syncBadge)
        assertEquals("只读", readOnly.footerHint)
        assertEquals("只读 · 未授权控制", readOnly.overlayText)
        assertEquals(TerminalPrimaryAction.REQUEST_CONTROL, readOnly.primaryAction)
        assertEquals("请求控制", readOnly.primaryActionLabel)

        // 同步开启：主控 -> 角色徽标「主控」+ 同步中徽标 + 底部「主控」
        val master = TerminalTileMapper.resolve(entry(role = SyncRole.MASTER), syncEnabled = true)
        assertEquals("主控", master.roleBadge)
        assertEquals("同步中", master.syncBadge)
        assertEquals("主控", master.footerHint)
        assertNull(master.overlayText)

        // 从控：标题栏无角色徽标，但仍是可广播成员 -> 同步中；底部「从控」
        val slave = TerminalTileMapper.resolve(entry(id = "dev-2", role = SyncRole.SLAVE), syncEnabled = true)
        assertNull(slave.roleBadge)
        assertEquals("同步中", slave.syncBadge)
        assertEquals("从控", slave.footerHint)

        // 已暂停同步：角色徽标「已暂停同步」，不再显示同步中，覆盖层「已暂停同步」+「恢复同步」
        val paused = TerminalTileMapper.resolve(entry(role = SyncRole.PAUSED), syncEnabled = true)
        assertEquals("已暂停同步", paused.roleBadge)
        assertNull(paused.syncBadge)
        assertEquals("已暂停同步", paused.footerHint)
        assertEquals("已暂停同步", paused.overlayText)
        assertEquals(TerminalPrimaryAction.RESUME_SYNC, paused.primaryAction)
        assertEquals("恢复同步", paused.primaryActionLabel)

        // 同步开启但未加入同步组：底部「未加入同步组」，无角色/同步中徽标
        val notInGroup = TerminalTileMapper.resolve(entry(), syncEnabled = true)
        assertNull(notInGroup.roleBadge)
        assertNull(notInGroup.syncBadge)
        assertEquals("未加入同步组", notInGroup.footerHint)

        // 同步关闭的底部提示：已授权 / 只读 / 已离线
        assertEquals("已授权", TerminalTileMapper.resolve(entry(), syncEnabled = false).footerHint)
        assertEquals("已离线", TerminalTileMapper.resolve(entry(state = TerminalSessionState.OFFLINE), syncEnabled = false).footerHint)
        assertEquals("只读", TerminalTileMapper.resolve(entry(state = TerminalSessionState.AUTH_INVALID), syncEnabled = false).footerHint)
        val offline = TerminalTileMapper.resolve(entry(state = TerminalSessionState.OFFLINE), syncEnabled = false)
        assertEquals("已离线，已移出同步", offline.overlayText)
        assertEquals("重新连接", offline.primaryActionLabel)

        // 等待授权 / 连接中 / 权限失效覆盖层文案
        assertEquals("等待授权（30 秒超时）", TerminalTileMapper.resolve(entry(state = TerminalSessionState.REQUESTING), syncEnabled = false).overlayText)
        assertEquals("连接中，请稍候…", TerminalTileMapper.resolve(entry(state = TerminalSessionState.CONNECTING), syncEnabled = false).overlayText)
        val invalid = TerminalTileMapper.resolve(entry(state = TerminalSessionState.AUTH_INVALID), syncEnabled = false)
        assertEquals("控制权限已撤销，已移出同步", invalid.overlayText)
        assertEquals("重新授权", invalid.primaryActionLabel)

        // 访客/明文受限：底部只读，覆盖层安全提示
        val guest = TerminalTileMapper.resolve(entry(security = TerminalSecurity(guestSession = true)), syncEnabled = true)
        assertEquals("只读", guest.footerHint)
        assertEquals("访客会话仅观看，不允许控制", guest.overlayText)

        // 可选指标：帧率/延迟文本与同步勾选
        val metrics = TileMetrics(fps = 30, latencyMs = 42, syncChecked = true)
        val withMetrics = TerminalTileMapper.resolve(entry(), syncEnabled = true, metrics = metrics)
        assertEquals("帧率 30fps · 延迟 42ms", withMetrics.metricsText)
        assertTrue(withMetrics.showSyncCheck)
        assertTrue(withMetrics.syncChecked)
        val noMetrics = TerminalTileMapper.resolve(entry(), syncEnabled = true)
        assertNull(noMetrics.metricsText)
        assertFalse(noMetrics.showSyncCheck)
    }

    @Test
    fun `aspect fit contains content without stretching and allows letterbox`() {
        // 16:9 内容放进 4:3 容器：宽度撑满，上下黑边
        val landscape = TileAspectFit.contain(1920, 1080, 800, 600)
        assertEquals(FitRect(0, 75, 800, 450), landscape)
        assertEquals(16.0 / 9.0, landscape.width.toDouble() / landscape.height, 0.002)

        // 竖屏画面放进横屏容器：高度撑满，左右黑边
        val portrait = TileAspectFit.contain(1080, 1920, 800, 600)
        assertEquals(600, portrait.height)
        assertEquals(0, portrait.y)
        assertEquals(231, portrait.x)
        assertEquals(1080.0 / 1920.0, portrait.width.toDouble() / portrait.height, 0.002)

        // 比例一致时铺满
        assertEquals(FitRect(0, 0, 640, 360), TileAspectFit.contain(640, 360, 640, 360))
        // 容器大于内容时按比例放大铺满，不裁剪
        val upscaled = TileAspectFit.contain(1280, 720, 1920, 1080)
        assertEquals(FitRect(0, 0, 1920, 1080), upscaled)
        // 非法尺寸返回空矩形
        assertTrue(TileAspectFit.contain(0, 1080, 800, 600).isEmpty)
        assertTrue(TileAspectFit.contain(1920, 1080, 0, 600).isEmpty)
        assertTrue(TileAspectFit.contain(-1, 10, 800, 600).isEmpty)
    }

    @Test
    fun `tile view renders title bar video area footer overlay and callbacks`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        var menuFor: String? = null
        var actionFor: Pair<String, TerminalPrimaryAction>? = null
        var syncCheckFor: Pair<String, Boolean>? = null
        lateinit var view: TerminalTileView
        SwingUtilities.invokeAndWait {
            view = TerminalTileView(
                onMenu = { menuFor = it },
                onPrimaryAction = { id, action -> actionFor = id to action },
                onSyncCheckChanged = { id, checked -> syncCheckFor = id to checked },
            )
            view.setSize(420, 300)
        }

        // 只读（同步关闭）：覆盖层可见、无徽标、底部提示只读
        SwingUtilities.invokeAndWait {
            view.render(entry(alias = "备用机", state = TerminalSessionState.READ_ONLY), syncEnabled = false)
            assertEquals("备用机", view.nameLabel.text)
            assertEquals("👁", view.statusDot.text)
            assertFalse(view.roleBadgeLabel.isVisible)
            assertFalse(view.syncBadgeLabel.isVisible)
            assertEquals("⋯", view.menuButton.text)
            assertEquals("只读", view.footerHintLabel.text)
            assertFalse(view.metricsLabel.isVisible)
            assertFalse(view.syncCheckBox.isVisible)
            assertTrue(view.overlay.isVisible)
            val content = view.lastContent!!
            assertEquals("只读 · 未授权控制", content.overlayText)
            assertEquals("请求控制", content.primaryActionLabel)
            view.menuButton.doClick()
            assertEquals("dev-1", menuFor)
        }

        // 同步开启的主控 + 可选指标：显示主控/同步中徽标与底部指标，覆盖层隐藏
        SwingUtilities.invokeAndWait {
            view.render(
                entry(role = SyncRole.MASTER),
                syncEnabled = true,
                metrics = TileMetrics(fps = 30, latencyMs = 42, syncChecked = true),
            )
            assertTrue(view.roleBadgeLabel.isVisible)
            assertEquals("主控", view.roleBadgeLabel.text)
            assertTrue(view.syncBadgeLabel.isVisible)
            assertEquals("同步中", view.syncBadgeLabel.text)
            assertEquals("主控", view.footerHintLabel.text)
            assertTrue(view.metricsLabel.isVisible)
            assertEquals("帧率 30fps · 延迟 42ms", view.metricsLabel.text)
            assertTrue(view.syncCheckBox.isVisible)
            assertTrue(view.syncCheckBox.isSelected)
            assertFalse(view.overlay.isVisible)
            // 取消勾选「同步」回调设备与勾选值
            view.syncCheckBox.doClick()
            assertEquals("dev-1" to false, syncCheckFor)
        }

        // 从控：仅同步中徽标；底部从控，覆盖层隐藏
        SwingUtilities.invokeAndWait {
            view.render(entry(id = "dev-2", role = SyncRole.SLAVE), syncEnabled = true)
            assertFalse(view.roleBadgeLabel.isVisible)
            assertTrue(view.syncBadgeLabel.isVisible)
            assertEquals("同步中", view.syncBadgeLabel.text)
            assertEquals("从控", view.footerHintLabel.text)
            assertFalse(view.overlay.isVisible)
        }

        // 已暂停同步：角色徽标与覆盖层同时显示，无同步中徽标
        SwingUtilities.invokeAndWait {
            view.render(entry(id = "dev-3", role = SyncRole.PAUSED), syncEnabled = true)
            assertTrue(view.roleBadgeLabel.isVisible)
            assertEquals("已暂停同步", view.roleBadgeLabel.text)
            assertFalse(view.syncBadgeLabel.isVisible)
            assertEquals("已暂停同步", view.footerHintLabel.text)
            assertTrue(view.overlay.isVisible)
            assertEquals(TerminalPrimaryAction.RESUME_SYNC, view.lastContent!!.primaryAction)
        }

        // 离线（同步关闭）：底部已离线，覆盖层「已离线，已移出同步」+「重新连接」
        SwingUtilities.invokeAndWait {
            view.render(entry(id = "dev-4", state = TerminalSessionState.OFFLINE), syncEnabled = false)
            assertEquals("已离线", view.footerHintLabel.text)
            assertTrue(view.overlay.isVisible)
            assertEquals("已离线，已移出同步", view.lastContent!!.overlayText)
            assertEquals("重新连接", view.lastContent!!.primaryActionLabel)
        }

        // 画面区：等比适配，不拉伸
        SwingUtilities.invokeAndWait {
            view.videoSurface.setSize(800, 600)
            val frame = BufferedImage(1920, 1080, BufferedImage.TYPE_INT_ARGB)
            val frameG = frame.createGraphics()
            frameG.color = java.awt.Color.RED
            frameG.fillRect(0, 0, frame.width, frame.height)
            frameG.dispose()
            view.videoSurface.showFrame(frame)
            assertEquals(FitRect(0, 75, 800, 450), view.videoSurface.fitRect())
            // 实际绘制一次不抛异常
            val canvas = BufferedImage(800, 600, BufferedImage.TYPE_INT_ARGB)
            val g = canvas.createGraphics()
            view.videoSurface.paint(g)
            g.dispose()
            // 画面区上下黑边像素为黑，中间等比内容区已绘制
            assertEquals(0xFF000000.toInt(), canvas.getRGB(400, 10))
            assertEquals(java.awt.Color.RED.rgb, canvas.getRGB(400, 300))
            view.videoSurface.showFrame(null)
            assertTrue(view.videoSurface.fitRect().isEmpty)
        }
    }
}