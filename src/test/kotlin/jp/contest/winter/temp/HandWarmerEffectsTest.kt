package jp.contest.winter.temp

import jp.contest.winter.api.ItemId
import jp.contest.winter.skill.NabeIngredients
import jp.contest.winter.world.HearthInteractionDecision
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.UUID

class HandWarmerEffectsTest {
    @Test
    fun `洞窟素材とカイロはバニラ利用を防ぎ行動不能中はカイロを使えない`() {
        for (item in listOf(ItemId.HAND_WARMER, ItemId.YUNOHANA, ItemId.BINCHOTAN)) {
            assertTrue(NabeIngredients.protectsVanillaUse(item))
            assertFalse(NabeIngredients.accepts(item))
        }
        assertTrue(HandWarmerEffects.canActivate(false, false, false, false))
        assertFalse(HandWarmerEffects.canActivate(true, false, false, false))
        assertFalse(HandWarmerEffects.canActivate(false, true, false, false))
        assertFalse(HandWarmerEffects.canActivate(false, false, true, false))
        assertFalse(HandWarmerEffects.canActivate(false, false, false, true))
    }

    @Test
    fun resistanceStacksWithFoodAndRefreshExpiresAtSixtySeconds() {
        val effects = HandWarmerEffects()
        val id = UUID.randomUUID()
        effects.refresh(id, 100)
        assertEquals(60, effects.secondsRemaining(id, 100))
        assertTrue(effects.activatedThisTick(id, 100))
        val resistance = TemperatureLogic.calculateResistanceBreakdown(0.0, 5.0, 20, 0.0, 0)
        val withWarmer = resistance.copy(handWarmerBonusC = effects.bonus(id, 100))
        assertEquals(resistance.totalResistanceC + 12.0, withWarmer.totalResistanceC)
        effects.refresh(id, 1100)
        assertEquals(60, effects.secondsRemaining(id, 1100))
        assertEquals(1, effects.secondsRemaining(id, 2299))
        effects.expire(2300)
        assertEquals(0.0, effects.bonus(id, 2300))
        assertEquals(0, effects.secondsRemaining(id, 2300))
    }

    @Test
    fun sessionCleanupClearsAllWarmersAndHearthIgnoresTheirUse() {
        val effects = HandWarmerEffects()
        val players = List(2) { UUID.randomUUID() }
        players.forEach { effects.refresh(it, 0) }
        effects.clear()
        players.forEach { assertEquals(0.0, effects.bonus(it, 1)) }
        assertEquals(HearthInteractionDecision.USE_ITEM, HearthInteractionDecision.decide(ItemId.HAND_WARMER))
    }
}
