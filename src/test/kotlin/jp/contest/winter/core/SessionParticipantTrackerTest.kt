package jp.contest.winter.core

import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.PlayerScalingConfig
import jp.contest.winter.api.PresetEntry
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.api.TimePreset
import jp.contest.winter.temp.DownedLogic
import jp.contest.winter.temp.DownedState
import jp.contest.winter.world.HearthCostCategory
import jp.contest.winter.world.HearthUpgradeConfig
import jp.contest.winter.world.HearthUpgradeTracker
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

class SessionParticipantTrackerTest {
    private val departing = UUID(0, 1)
    private val remaining = UUID(0, 2)
    private val stage = SeasonStage.SHIWASU

    @Test
    fun `途中参加と再接続で装備の重複を防ぎダウンと氷漬けを判別する`() {
        val tracker = SessionParticipantTracker()
        var kitGrants = 0
        val initial = checkNotNull(tracker.arrive(departing, stage))
        assertFalse(initial.reconnecting)
        assertFalse(initial.recoveryPenalty)
        tracker.grantStarterKit(departing) { kitGrants++ }
        assertNull(tracker.arrive(departing, stage))

        tracker.leave(departing, stage, downed = true, frozen = false)
        val reconnect = checkNotNull(tracker.arrive(departing, SeasonStage.SHOGATSU))
        assertTrue(reconnect.reconnecting)
        assertEquals(stage, reconnect.previousStage)
        assertTrue(reconnect.recoveryPenalty)
        tracker.grantStarterKit(departing) { kitGrants++ }
        assertEquals(1, kitGrants)

        tracker.leave(departing, stage, downed = false, frozen = true)
        assertTrue(checkNotNull(tracker.arrive(departing, stage)).recoveryPenalty)
        tracker.leave(departing, stage, downed = false, frozen = false)
        assertFalse(checkNotNull(tracker.arrive(departing, stage)).recoveryPenalty)
    }

    @Test
    fun `退出直後に就寝分母と救急搬送と囲炉裏の目標を更新する`() {
        val tracker = SessionParticipantTracker()
        tracker.arrive(departing, stage)
        tracker.arrive(remaining, stage)
        val scaling = PlayerScalingConfig(1, 10, 0.2, 0.25, 0.35, 0.15, 1.0)
        val downed = DownedState()
        val upgrades = HearthUpgradeTracker()
        val config = HearthUpgradeConfig.default()
        fun targets(count: Int) = config.computeScaledCostsForNextLevel(1, TimePreset.STANDARD, count)
        fun online() = tracker.ids.filter(tracker::isOnline).toSet()
        fun sleepStatus() = StageProgressionLogic.computeSleepStatus(
            tracker.ids, online(), emptySet(), setOf(remaining), scaling
        )
        fun responders() = online().count { it != remaining }

        val twoPlayerCosts = targets(2)
        for ((category, soloCost) in targets(1)) {
            upgrades.tryDeliver(category, soloCost, twoPlayerCosts)
        }
        assertFalse(StageProgressionLogic.isAllEligibleSleeping(stage, sleepStatus()))
        assertFalse(DownedLogic.tickEmergencyCountdown(downed, responders(), 10, 20))
        assertEquals(1, upgrades.currentLevel)

        assertTrue(tracker.leave(departing, stage, downed = false, frozen = false))
        tracker.afterDeparture(onEmpty = { error("参加者が残っています") }, onRemaining = {
            assertTrue(StageProgressionLogic.isAllEligibleSleeping(stage, sleepStatus()))
            assertFalse(DownedLogic.tickEmergencyCountdown(downed, responders(), 0, 20))
            assertFalse(DownedLogic.tickEmergencyCountdown(downed, responders(), 10, 20))
            assertTrue(DownedLogic.tickEmergencyCountdown(downed, responders(), 10, 20))
            assertEquals(2, upgrades.completeIfSatisfied(targets(online().size)))
            assertEquals(0, upgrades.getDelivered(HearthCostCategory.FIREWOOD))
        })
        assertEquals(2, upgrades.currentLevel)
    }

    @Test
    fun `ソロ退出で猶予が始まり59秒で再開し次の退出から60秒で一度だけ終了する`() {
        var now = 0L
        val tracker = SessionParticipantTracker { now }
        tracker.arrive(departing, stage)
        var pauses = 0
        var cleanups = 0
        fun depart() {
            assertTrue(tracker.leave(departing, stage, downed = false, frozen = false))
            tracker.afterDeparture(onEmpty = { pauses++ }, onRemaining = { error("全員退出済みです") })
        }
        fun expire() = tracker.expireGrace(CoreRuntimeSettings().emptyGraceSeconds) {
            cleanups++
            tracker.clear()
        }

        depart()
        assertEquals(SessionParticipantTracker.Presence.EMPTY_PAUSED, tracker.presence)
        now += 59.seconds.inWholeNanoseconds
        assertFalse(expire())
        assertTrue(checkNotNull(tracker.arrive(departing, stage)).resumed)
        assertEquals(SessionParticipantTracker.Presence.RUNNING, tracker.presence)
        now += 1.seconds.inWholeNanoseconds
        assertFalse(expire())

        depart()
        now += 60.seconds.inWholeNanoseconds
        assertTrue(expire())
        assertFalse(expire())
        assertEquals(2, pauses)
        assertEquals(1, cleanups)
        assertTrue(tracker.ids.isEmpty())
    }

    @Test
    fun `途中参加者の戦績を再登録で上書きせずリザルト時間から猶予を除く`() {
        var now = 0L
        val stats = SessionStatsTracker { now }
        stats.start("試合", TimePreset.STANDARD, PresetEntry(100, 100, 30, 100.0, 1.0, 1.0), emptyMap())
        stats.registerParticipant(remaining, "参加者")
        stats.assistCooking(remaining)
        now += 20.seconds.inWholeNanoseconds
        stats.pause()
        now += 59.seconds.inWholeNanoseconds
        stats.resume()
        stats.registerParticipant(remaining, "参加者")
        now += 10.seconds.inWholeNanoseconds
        val result = checkNotNull(stats.finish(GamePhase.CLEAR, 100.0, 100.0))
        assertEquals(30L, result.elapsedSeconds)
        assertEquals(1, result.players.single().cookingActions)
    }
}
