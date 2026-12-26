package jp.contest.winter.core

import jp.contest.winter.api.EnemyType
import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.PresetEntry
import jp.contest.winter.api.TimePreset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

class SessionResultTest {
    private val first = UUID(0, 1)
    private val second = UUID(0, 2)
    private val entry = PresetEntry(100, 200, 40, 120.0, 1.0, 1.0)

    @Test
    fun `ランクの境界と惜敗を判定する`() {
        fun rank(hp: Double, criticals: Int = 0, rescues: Int = 0, elapsed: Long = 100) =
            calculateResultRank(GamePhase.CLEAR, hp, criticals, rescues, elapsed, 100)

        assertEquals(ResultRank.S, rank(1.0, criticals = 5))
        assertEquals(ResultRank.A, rank(1.0, criticals = 5, elapsed = 101))
        assertEquals(ResultRank.A, rank(1.0))
        assertEquals(ResultRank.B, rank(0.999))
        assertEquals(ResultRank.B, rank(2.0 / 3))
        assertEquals(ResultRank.C, rank(0.666))
        assertEquals(ResultRank.S, rank(1.0, rescues = 4))
        assertEquals(ResultRank.C, rank(0.5, criticals = 999, rescues = 999, elapsed = 200))
        assertNull(calculateResultRank(GamePhase.FAILED, 1.0, 10, 10, 0, 100))
    }

    @Test
    fun `複数人の称号を選出し同点では名前とIDを使い実績ゼロは省く`() {
        val b = PlayerContribution(second, "B", mochiCriticals = 2, cookingActions = 5)
        val a = PlayerContribution(first, "A", mochiCriticals = 2, bossDamage = 18.0)
        val awards = selectResultAwards(listOf(b, a))
        assertEquals(a, awards.mvp)
        assertEquals(
            listOf(
                ContributionAward(ContributionTitle.MOCHI, a),
                ContributionAward(ContributionTitle.COOKING, b),
                ContributionAward(ContributionTitle.BOSS, a)
            ),
            awards.titles
        )
        val namesake = a.copy(id = second)
        assertEquals(a, selectResultAwards(listOf(namesake, a)).mvp)
        val empty = selectResultAwards(listOf(a.copy(mochiCriticals = 0, bossDamage = 0.0), PlayerContribution(second, "B")))
        assertNull(empty.mvp)
        assertTrue(empty.titles.isEmpty())
    }

    @Test
    fun `ソロでは最も目立つ部門と総合称号だけを表示する`() {
        val solo = PlayerContribution(first, "A", mochiCriticals = 2, cookingActions = 12, bossDamage = 4.0)
        val selection = selectResultAwards(listOf(solo))
        assertEquals(solo, selection.mvp)
        assertEquals(listOf(ContributionAward(ContributionTitle.COOKING, solo)), selection.titles)
        val idle = PlayerContribution(first, "A")
        assertEquals(idle, selectResultAwards(listOf(idle)).mvp)
        assertTrue(selectResultAwards(listOf(idle)).titles.isEmpty())
    }

    @Test
    fun `戦績を凍結し次試合を初期化しても直近の完了記録を保持する`() {
        var nanos = 0L
        val tracker = SessionStatsTracker { nanos }
        val players = mutableMapOf(first to "A", second to "B")
        tracker.start("first", TimePreset.CUSTOM, entry, players)
        players.clear()
        tracker.enemyDefeated("first", EnemyType.BANDIT)
        tracker.enemyDefeated("older", EnemyType.BANDIT)
        tracker.enemyDefeated("first", EnemyType.ONI_MINION)
        tracker.enemyDefeated("first", EnemyType.SNOW_ONI)
        tracker.enemyDefeated("first", EnemyType.WINTER_BEAR, second)
        tracker.mochiCritical("first", first, cancelled = true)
        tracker.damageBoss("first", first, 12.0)
        tracker.rescue(second, first)
        tracker.deposit(5, second)
        tracker.deposit(2, null)
        tracker.assistCooking(second)
        tracker.completeNabe()
        tracker.completeMochi()
        tracker.autoRepair()
        tracker.gateResult("交渉成立")
        nanos = 109_000_000_001L
        val result = requireNotNull(tracker.finish(GamePhase.CLEAR, 90.0, 120.0))
        assertEquals(entry, result.presetEntry)
        assertEquals(109L, result.elapsedSeconds)
        assertEquals(1, result.bears)
        assertEquals(1, result.players.single { it.id == second }.bearKills)
        assertEquals(0.75, result.hearthRatio)
        assertEquals(listOf(1, 1, 1), listOf(result.bandits, result.oniMinions, result.snowOni))
        assertEquals(listOf(1, 1, 1, 1, 1, 1, 7), listOf(
            result.mochiCriticals, result.bossCancels, result.nabeCompleted, result.mochiCompleted,
            result.rescues, result.autoRepairs, result.repairMaterials
        ))
        assertEquals("交渉成立", result.gateResult)
        assertEquals(PlayerContribution(first, "A", 1, 1, 0, 1, 0, 12.0), result.players.first())
        assertThrows(UnsupportedOperationException::class.java) { (result.players as MutableList).clear() }
        tracker.completeNabe()
        tracker.stop()
        tracker.start("second", TimePreset.QUICK, entry, mapOf(first to "A"))
        assertSame(result, tracker.latest)
        nanos += 9_000_000_000L
        val next = requireNotNull(tracker.finish(GamePhase.FAILED, 0.0, 120.0))
        assertEquals(9L, next.elapsedSeconds)
        assertNull(next.gateResult)
        assertNull(next.rank)
        assertEquals(listOf(PlayerContribution(first, "A")), next.players)
        assertEquals(0, next.nabeCompleted)
        assertEquals(0, next.bandits)
        assertEquals(1, result.nabeCompleted)
        assertEquals(2, result.players.size)
        assertNull(tracker.finish(GamePhase.FAILED, 0.0, 120.0))
        assertSame(next, tracker.latest)
    }

    @Test
    fun `白フェードの明けから待機し停止後の予約を無効にする`() {
        val waiting = ArrayDeque<Pair<Long, () -> Unit>>()
        var cancels = 0
        val lifecycle = ResultLifecycle { ticks, task ->
            waiting.addLast(ticks to task)
            val cancel: () -> Unit = { cancels++ }
            cancel
        }
        val events = mutableListOf<String>()
        fun present(phase: GamePhase, fade: Long) =
            lifecycle.present(phase, fade, { events.add("演出") }, { events.add("表示") })

        present(GamePhase.CLEAR, 30)
        assertTrue(events.isEmpty())
        val (fade, afterFade) = waiting.removeFirst()
        assertEquals(30L, fade)
        afterFade()
        assertEquals(listOf("演出"), events)
        val (clearDelay, showClear) = waiting.removeFirst()
        assertEquals(75L, clearDelay)
        showClear()
        assertEquals(listOf("演出", "表示"), events)

        events.clear()
        present(GamePhase.FAILED, 0)
        val (failureDelay, showFailure) = waiting.removeFirst()
        assertEquals(50L, failureDelay)
        showFailure()
        assertEquals(listOf("演出", "表示"), events)

        present(GamePhase.CLEAR, 30)
        lifecycle.cancelPresentation()
        waiting.removeFirst().second()
        present(GamePhase.FAILED, 0)
        lifecycle.cancelPresentation()
        waiting.removeFirst().second()
        assertEquals(2, cancels)
        assertEquals(listOf("演出", "表示", "演出"), events)
    }

    @Test
    fun `再戦の再入と二重実行を防ぎ以前の画面を無効にする`() {
        val lifecycle = ResultLifecycle { _, _ -> {} }
        var runs = 0
        assertFalse(lifecycle.runAction("old", "current") { error("古いリザルトが実行された") })
        assertFalse(lifecycle.runAction("current", "current") { false })
        assertTrue(lifecycle.runAction("current", "current") {
            lifecycle.cancelPresentation()
            assertFalse(lifecycle.runAction("current", "current") { error("再入した") })
            runs++
            true
        })
        assertFalse(lifecycle.runAction("current", "current") { error("二重実行した") })
        assertTrue(lifecycle.runAction("next", "next") { true })
        assertEquals(1, runs)
    }
}
