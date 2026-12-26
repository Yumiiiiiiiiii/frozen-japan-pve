package jp.contest.winter.display

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class HearthFireStateTest {
    private fun tier(ratio: Double, previous: HearthFireTier? = null) = HearthFireState.tierFor(ratio, previous)

    @Test
    fun `火力の割合で段階が決まる`() {
        assertEquals(HearthFireTier.ROARING, tier(1.0))
        assertEquals(HearthFireTier.ROARING, tier(0.80))
        assertEquals(HearthFireTier.STEADY, tier(0.75))
        assertEquals(HearthFireTier.LOW, tier(0.40))
        assertEquals(HearthFireTier.WEAK, tier(0.15))
        assertEquals(HearthFireTier.DYING, tier(0.01))
        assertEquals(HearthFireTier.OUT, tier(0.0))
    }

    @Test
    fun `境目付近の回復では段階が行き来しない`() {
        var current = tier(0.79)
        for (ratio in listOf(0.801, 0.799, 0.805, 0.798, 0.82)) {
            current = tier(ratio, current)
            assertEquals(HearthFireTier.STEADY, current, "ratio=$ratio")
        }
        assertEquals(HearthFireTier.ROARING, tier(0.84, current))
        // 下がる方向は境目ですぐ切り替わる
        assertEquals(HearthFireTier.STEADY, tier(0.79, HearthFireTier.ROARING))
        // 一気に回復した場合は途中の段階で止まらない
        assertEquals(HearthFireTier.ROARING, tier(1.0, HearthFireTier.DYING))
    }

    @Test
    fun `雪の命中は薪の演出より優先し、終われば元に戻る`() {
        val state = HearthFireState()
        val normal = state.frame(1.0, 0).height
        assertTrue(state.feed(10))
        assertTrue(state.frame(1.0, 11).height > normal)
        assertTrue(state.hitBySnow(12))
        assertTrue(state.frame(1.0, 13).height < normal)
        assertEquals(normal, state.frame(1.0, 100).height, 1e-4f)
    }

    @Test
    fun `消火後は薪や雪の演出で炎が戻らず、熾火と煙は時間で消える`() {
        val state = HearthFireState()
        state.frame(1.0, 0)
        state.feed(1)
        val justOut = state.frame(0.0, 2)
        assertEquals(0f, justOut.height)
        assertEquals(HearthEmbers.DIM, justOut.embers)
        assertTrue(justOut.smoke > 0f)
        assertFalse(state.feed(3))
        assertFalse(state.hitBySnow(3))
        val later = state.frame(0.0, 2 + HearthFireState.SMOKE_LINGER_TICKS)
        assertEquals(HearthEmbers.ASH, later.embers)
        assertEquals(0f, later.smoke)
    }

    @Test
    fun `弱い火ほど不安定で、大寒波では風下へ倒れる`() {
        val state = HearthFireState()
        val steady = state.frame(0.6, 0)
        val weak = state.frame(0.15, 10)
        assertTrue(weak.sway > steady.sway)
        assertEquals(0f, steady.wind)
        assertTrue(state.frame(0.6, 20, windy = true).wind > 0f)
    }

    @Test
    fun `再点火は火種から育つ`() {
        val state = HearthFireState()
        state.frame(0.0, 0)
        val spark = state.frame(1.0, 10).height
        val growing = state.frame(1.0, 30).height
        val grown = state.frame(1.0, 10 + HearthFireState.IGNITE_TICKS).height
        assertTrue(spark < growing && growing < grown)
        assertEquals(HearthFireTier.ROARING.height, grown, 1e-4f)
    }
}
