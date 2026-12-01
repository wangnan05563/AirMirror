package io.github.wangnan05563.airmirror.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FR-03 首次连接授权：可信列表长期免弹窗、上限 32 台、拒绝后 10 分钟静默、
 * 同一时刻只允许一个活动会话；扫码与投屏码属一次性授权，不入列表。
 * T06112：可信记录 30 天未实际使用即过期，v1 快照迁移、坏版本回退每次确认。
 * T06827：免确认还要「这次连接验签通过的公钥」与记录里那把一致；v1/v2 迁移来的记录没有公钥，一律回落到确认。
 */
class TrustRegistryTest {

    private var clock = 0L
    private val day = 24 * 60 * 60 * 1000L
    private val trustTtl = 30 * day

    /** 形状合法的设备公钥（十六进制）：这里只验「一致/不一致」，真签名在 ReceiverSession 之前已验完。 */
    private val keyA = "a1".repeat(33)
    private val keyB = "b2".repeat(33)
    private fun registry(autoAllowMillis: Long = 5_000L) = TrustRegistry(now = { clock }, autoAllowMillis = autoAllowMillis)

    @Test
    fun unknownDeviceMustBeConfirmedButAutoAllowsAfterFiveSeconds() {
        val subject = registry()
        val decision = subject.decide("tv-hall", "")
        assertEquals(TrustRegistry.Verdict.ASK, decision.verdict)
        assertEquals(5_000L, decision.autoAllowAt)
        clock = 5_000
        subject.allow("tv-hall", "小明的手机", permanent = true, deviceKey = keyA)
        assertEquals(TrustRegistry.Verdict.TRUSTED, subject.decide("tv-hall", keyA).verdict)
    }

    @Test
    fun trustingADeviceWithoutItsKeyDoesNotGrantFreePass() {
        val subject = registry()
        subject.allow("tv-hall", "客厅 TV", permanent = true)
        assertEquals(TrustRegistry.Verdict.ASK, subject.decide("tv-hall", keyA).verdict)
        assertFalse(subject.trusted().single().anchored)
    }

    @Test
    fun anotherDevicesKeyCannotBorrowTheTrustedEntry() {
        val subject = registry()
        subject.allow("phone-a", "小明的手机", permanent = true, deviceKey = keyA)
        assertEquals(TrustRegistry.Verdict.TRUSTED, subject.decide("phone-a", keyA).verdict)
        assertEquals(TrustRegistry.Verdict.ASK, subject.decide("phone-a", keyB).verdict)
        assertEquals(TrustRegistry.Verdict.ASK, subject.decide("phone-a", "").verdict)
    }

    @Test
    fun confirmingAgainRepairsAnUnanchoredRecord() {
        val subject = registry()
        subject.restore("phone-a\t小明的手机\t0")
        assertEquals(TrustRegistry.Verdict.ASK, subject.decide("phone-a", keyA).verdict)
        subject.allow("phone-a", "小明的手机", permanent = true, deviceKey = keyA)
        assertTrue(subject.trusted().single().anchored)
        assertEquals(TrustRegistry.Verdict.TRUSTED, subject.decide("phone-a", keyA).verdict)
    }

    @Test
    fun autoAllowCanBeSwitchedOffInSettings() {
        val subject = registry(autoAllowMillis = 0L)
        assertEquals(Long.MAX_VALUE, subject.decide("tv-hall", "").autoAllowAt)
    }

    @Test
    fun deniedDeviceGetsTenMinutesOfSilenceThenIsAskedAgain() {
        val subject = registry()
        subject.deny("tv-hall")
        clock = 10 * 60_000L - 1
        assertEquals(TrustRegistry.Verdict.SUPPRESSED, subject.decide("tv-hall", keyA).verdict)
        clock = 10 * 60_000L
        assertEquals(TrustRegistry.Verdict.ASK, subject.decide("tv-hall", keyA).verdict)
    }

    @Test
    fun `海量拒绝不会让静默表无限增长`() {
        val subject = registry()
        // 每次拒绝都按设备指纹记一条静默：伪造随机指纹的人能让它随连接次数一直涨
        repeat(200) { i ->
            clock = i.toLong()
            subject.deny("forged-$i")
        }
        // 容量满后按「最早过期」淘汰，最新那条的静默不受影响
        assertEquals(TrustRegistry.Verdict.ASK, subject.decide("forged-0", "").verdict)
        assertEquals(TrustRegistry.Verdict.SUPPRESSED, subject.decide("forged-199", "").verdict)
    }

    @Test
    fun oneTimeGrantFromQrOrCastCodeDoesNotEnterTheTrustedList() {
        val subject = registry()
        subject.allow("guest-pad", "访客平板", permanent = false, deviceKey = keyA)
        assertTrue(subject.trusted().isEmpty())
        // 下次再来仍按首次连接处理
        assertEquals(TrustRegistry.Verdict.ASK, subject.decide("guest-pad", keyA).verdict)
    }

    @Test
    fun onlyOneActiveSessionAtATime() {
        val subject = registry()
        assertTrue(subject.acquireSession("phone-a"))
        assertFalse(subject.acquireSession("phone-b"))
        assertTrue(subject.acquireSession("phone-a"))
        assertEquals("phone-a", subject.active())
        subject.releaseSession("phone-a")
        assertNull(subject.active())
        assertTrue(subject.acquireSession("phone-b"))
    }

    @Test
    fun revokingOrDenyingFreesTheSessionItHeld() {
        val subject = registry()
        subject.allow("phone-a", "A", permanent = true)
        subject.acquireSession("phone-a")
        subject.revoke("phone-a")
        assertNull(subject.active())
        assertTrue(subject.trusted().isEmpty())
        subject.allow("phone-b", "B", permanent = true)
        subject.acquireSession("phone-b")
        subject.deny("phone-b")
        assertNull(subject.active())
    }

    @Test
    fun trustedListCapsAt32DevicesAndEvictsTheLeastRecentlyUsed() {
        val subject = registry(capacityOf = 3)
        subject.allow("a", "A", permanent = true, deviceKey = keyA)
        clock += 1
        subject.allow("b", "B", permanent = true, deviceKey = keyA)
        clock += 1
        subject.allow("c", "C", permanent = true, deviceKey = keyA)
        clock += 1
        subject.allow("d", "D", permanent = true, deviceKey = keyA)
        assertEquals(listOf("d", "c", "b"), subject.trusted().map { it.fingerprint })
        assertEquals(TrustRegistry.Verdict.ASK, subject.decide("a", keyA).verdict)
    }

    @Test
    fun usingATrustedDeviceKeepsItOffTheEvictionEnd() {
        val subject = registry(capacityOf = 2)
        subject.allow("a", "A", permanent = true, deviceKey = keyA)
        clock += 1
        subject.allow("b", "B", permanent = true, deviceKey = keyA)
        clock += 1
        assertTrue(subject.acquireSession("a"))
        clock += 1
        subject.allow("c", "C", permanent = true, deviceKey = keyA)
        assertEquals(listOf("c", "a"), subject.trusted().map { it.fingerprint })
    }

    @Test
    fun defaultCapacityIsThirtyTwo() {
        val subject = registry()
        repeat(35) { index -> subject.allow("d$index", "D$index", permanent = true, deviceKey = keyA); clock += 1 }
        assertEquals(32, subject.trusted().size)
        assertFalse(subject.trusted().any { it.fingerprint == "d0" })
    }

    @Test
    fun pruneDropsExpiredSuppressions() {
        val subject = registry()
        subject.deny("phone-a")
        clock = 10 * 60_000L
        subject.prune()
        assertEquals(TrustRegistry.Verdict.ASK, subject.decide("phone-a", keyA).verdict)
    }

    @Test
    fun snapshotAndRestoreSurviveARestart() {
        val subject = registry()
        subject.allow("phone-a", "小明的手机", permanent = true, deviceKey = keyA)
        clock += 5
        subject.allow("tv-hall", "客厅 TV", permanent = true, deviceKey = keyB)
        val restored = registry()
        restored.restore(subject.snapshot())
        assertEquals(TrustRegistry.Verdict.TRUSTED, restored.decide("phone-a", keyA).verdict)
        assertEquals(listOf("tv-hall", "phone-a"), restored.trusted().map { it.fingerprint })
        assertEquals(listOf("客厅 TV", "小明的手机"), restored.trusted().map { it.name })
        assertEquals(listOf(true, true), restored.trusted().map { it.anchored })
        assertTrue(subject.snapshot().contains(keyA) && subject.snapshot().contains(keyB))
        // 落盘只带列表，拒绝后的静默期与活动会话不跨重启
        assertNull(restored.active())
    }

    @Test
    fun trustedDeviceExpiresAfterThirtyDaysWithoutUse() {
        val subject = registry()
        subject.allow("phone-a", "小明的手机", permanent = true, deviceKey = keyA)
        clock = trustTtl - 1
        assertEquals(TrustRegistry.Verdict.TRUSTED, subject.decide("phone-a", keyA).verdict)
        clock = trustTtl
        assertEquals(TrustRegistry.Verdict.ASK, subject.decide("phone-a", keyA).verdict)
        assertTrue(subject.trusted().isEmpty())
    }

    @Test
    fun actuallyUsingATrustedDeviceRefreshesItsThirtyDayWindow() {
        val subject = registry()
        subject.allow("phone-a", "小明的手机", permanent = true, deviceKey = keyA)
        clock = 20 * day
        assertTrue(subject.acquireSession("phone-a"))
        subject.releaseSession("phone-a")
        clock = 45 * day
        assertEquals(TrustRegistry.Verdict.TRUSTED, subject.decide("phone-a", keyA).verdict)
        clock = 50 * day
        assertEquals(TrustRegistry.Verdict.ASK, subject.decide("phone-a", keyA).verdict)
    }

    @Test
    fun snapshotDropsExpiredDevicesInsteadOfResurrectingThem() {
        val subject = registry()
        subject.allow("phone-a", "小明的手机", permanent = true, deviceKey = keyA)
        clock = trustTtl
        val saved = subject.snapshot()
        assertEquals("# AirMirror TrustRegistry v3", saved)
        assertEquals(TrustRegistry.Verdict.ASK, subject.decide("phone-a", keyA).verdict)
    }

    @Test
    fun legacySnapshotMigratesToV3Unanchored() {
        val subject = registry()
        assertEquals(
            TrustRegistry.RestoreResult.MIGRATED,
            subject.restore("phone-a\t小明的手机\t0"),
        )
        assertTrue(subject.snapshot().startsWith("# AirMirror TrustRegistry v3\n"))
        // 迁移只保住「认识这台设备」，保不住免确认：没有公钥就必须再问一次大屏
        assertEquals(TrustRegistry.Verdict.ASK, subject.decide("phone-a", keyA).verdict)
        assertFalse(subject.trusted().single().anchored)
        assertEquals(
            "# AirMirror TrustRegistry v3\nphone-a\t${PairingLink.escape("小明的手机")}\t0\t-",
            subject.snapshot(),
        )
    }

    @Test
    fun v2SnapshotMigratesWithoutAnchorsAndRepairsOnConfirm() {
        val subject = registry()
        assertEquals(
            TrustRegistry.RestoreResult.MIGRATED,
            subject.restore("# AirMirror TrustRegistry v2\nphone-a\t小明的手机\t0"),
        )
        assertEquals(TrustRegistry.Verdict.ASK, subject.decide("phone-a", keyA).verdict)
        subject.allow("phone-a", "小明的手机", permanent = true, deviceKey = keyA)
        val restored = registry()
        assertEquals(TrustRegistry.RestoreResult.RESTORED, restored.restore(subject.snapshot()))
        assertEquals(TrustRegistry.Verdict.TRUSTED, restored.decide("phone-a", keyA).verdict)
    }

    @Test
    fun unknownSchemaVersionClearsTrustAndFallsBackToAsk() {
        val subject = registry()
        subject.allow("phone-a", "小明的手机", permanent = true, deviceKey = keyA)
        assertEquals(
            TrustRegistry.RestoreResult.FAILED,
            subject.restore("# AirMirror TrustRegistry v9\nphone-a\t小明的手机\t0\t"),
        )
        assertTrue(subject.trusted().isEmpty())
        assertEquals(TrustRegistry.Verdict.ASK, subject.decide("phone-a", keyA).verdict)
        assertEquals("# AirMirror TrustRegistry v3", subject.snapshot())
    }

    @Test
    fun malformedV3SnapshotAlsoFallsBackToAsk() {
        val subject = registry()
        subject.restore("# AirMirror TrustRegistry v3\nphone-a\t小明的手机\t0\t$keyA")
        assertEquals(TrustRegistry.Verdict.TRUSTED, subject.decide("phone-a", keyA).verdict)
        assertEquals(
            TrustRegistry.RestoreResult.FAILED,
            subject.restore("# AirMirror TrustRegistry v3\n这行没有分好的字段"),
        )
        assertTrue(subject.trusted().isEmpty())
        // 伪造成公钥列也挡得住：不是合法十六进制就整份不采信
        assertEquals(
            TrustRegistry.RestoreResult.FAILED,
            subject.restore("# AirMirror TrustRegistry v3\nphone-a\t小明的手机\t0\tzz"),
        )
        assertTrue(subject.trusted().isEmpty())
    }

    @Test
    fun restoreMergesInsteadOfClearingEntriesItDoesNotRecognise() {
        val subject = registry()
        subject.allow("phone-a", "小明的手机", permanent = true, deviceKey = keyA)
        clock += 1
        subject.allow("phone-b", "客厅 TV", permanent = true, deviceKey = keyB)
        // 落盘文件只剩半截时，恢复不该把内存里认得的设备整张抹掉
        subject.restore("phone-c\t访客平板\t${Long.MAX_VALUE}\nphone-a\t改名后的手机\t0\n")
        assertEquals(listOf("phone-c", "phone-b", "phone-a"), subject.trusted().map { it.fingerprint })
        assertEquals("改名后的手机", subject.trusted().last().name)
        // 但已锚定的记录不会被迁移来的空壳洗掉身份
        assertTrue(subject.trusted().first { it.fingerprint == "phone-b" }.anchored)
        assertEquals(TrustRegistry.Verdict.TRUSTED, subject.decide("phone-b", keyB).verdict)
        // 被改名的那条同样保锚：一次异常写入不能把「已证伪」降级成「免确认」
        assertTrue(subject.trusted().first { it.fingerprint == "phone-a" }.anchored)
        assertEquals(TrustRegistry.Verdict.TRUSTED, subject.decide("phone-a", keyA).verdict)
        assertEquals(TrustRegistry.Verdict.ASK, subject.decide("phone-a", keyB).verdict)
    }

    @Test
    fun namesWithTabsAndNewlinesStayOnASingleLine() {
        val subject = registry()
        subject.allow("p", "坏\t名字\n第二行 = & %", permanent = true)
        val saved = subject.snapshot()
        assertEquals(2, saved.split('\n').size)
        val restored = registry()
        restored.restore(saved)
        assertEquals("坏\t名字\n第二行 = & %", restored.trusted().single().name)
    }

    @Test
    fun restoreIgnoresDamagedLinesAndCapsAtCapacity() {
        val subject = registry(capacityOf = 2)
        subject.restore(
            """
            |a	A	1
            |这行没有分好的字段
            |b	B	不是数字
            |	空标识	9
            |c	C	3
            |d	D	4
            """.trimMargin()
        )
        assertEquals(listOf("d", "c"), subject.trusted().map { it.fingerprint })
    }

    @Test
    fun renameOnlyChangesTheDisplayNameAndKeepsTheThirtyDayClock() {
        val subject = registry()
        subject.allow("phone-a", "小明的手机", permanent = true, deviceKey = keyA)
        clock = 5 * day
        assertTrue(subject.rename("phone-a", "  书房手机  "))
        assertEquals("书房手机", subject.trusted().single().name)
        assertEquals(0L, subject.trusted().single().lastUsedAt)
        assertEquals(TrustRegistry.Verdict.TRUSTED, subject.decide("phone-a", keyA).verdict)
    }

    @Test
    fun renameRejectsUnknownDevicesAndBlankNames() {
        val subject = registry()
        subject.allow("phone-a", "小明的手机", permanent = true)
        assertFalse(subject.rename("phone-x", "新名字"))
        assertFalse(subject.rename("phone-a", "   "))
        assertEquals("小明的手机", subject.trusted().single().name)
    }

    @Test
    fun revokeReportsWhetherTheRevokedDeviceHeldTheActiveSession() {
        val subject = registry()
        subject.allow("phone-a", "小明的手机", permanent = true)
        subject.acquireSession("phone-a")
        assertTrue(subject.revoke("phone-a"))
        assertNull(subject.active())
        assertFalse(subject.revoke("phone-a"))
    }

    @Test
    fun clearReportsOnlyATrustedActiveSessionNotAGuestSession() {
        val subject = registry()
        subject.allow("phone-a", "小明的手机", permanent = true)
        subject.allow("guest-pad", "访客平板", permanent = false)
        subject.acquireSession("guest-pad")
        assertFalse(subject.clear())
        assertEquals("guest-pad", subject.active())
        assertTrue(subject.trusted().isEmpty())
    }

    @Test
    fun clearReportsATrustedActiveSession() {
        val subject = registry()
        subject.allow("phone-a", "小明的手机", permanent = true)
        subject.acquireSession("phone-a")
        assertTrue(subject.clear())
        assertNull(subject.active())
        assertTrue(subject.trusted().isEmpty())
    }

    private fun registry(capacityOf: Int, autoAllowMillis: Long = 5_000L) =
        TrustRegistry(now = { clock }, capacity = capacityOf, autoAllowMillis = autoAllowMillis)
}
