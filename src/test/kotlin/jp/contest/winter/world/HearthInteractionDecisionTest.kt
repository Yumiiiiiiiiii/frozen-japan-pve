package jp.contest.winter.world

import jp.contest.winter.api.ItemId
import jp.contest.winter.world.HearthInteractionDecision.Companion.decide
import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HearthInteractionDecisionTest {
    @Test
    fun `stone blade and ordinary tools open the dashboard`() {
        assertEquals(HearthInteractionDecision.OPEN_DASHBOARD, decide(ItemId.STARTER_WINTER_BLADE))
        assertEquals(HearthInteractionDecision.OPEN_DASHBOARD, decide(null))
    }

    @Test
    fun `mochi launcher only takes priority when it can fire`() {
        assertEquals(HearthInteractionDecision.FIRE_WEAPON, decide(ItemId.MOCHI_LAUNCHER, canFire = true))
        assertEquals(HearthInteractionDecision.OPEN_DASHBOARD, decide(ItemId.MOCHI_LAUNCHER, canFire = false))
    }

    @Test
    fun `bean machine gun only takes priority when it can fire`() {
        assertEquals(HearthInteractionDecision.FIRE_WEAPON, decide(ItemId.BEAN_MACHINE_GUN, canFire = true))
        assertEquals(HearthInteractionDecision.OPEN_DASHBOARD, decide(ItemId.BEAN_MACHINE_GUN, canFire = false))
    }

    @Test
    fun `materials can be deposited with a warmer in the off hand`() {
        for (item in listOf(ItemId.FIREWOOD, ItemId.BINCHOTAN, ItemId.YUNOHANA, ItemId.SCRAP)) {
            assertEquals(HearthInteractionDecision.DEPOSIT, decide(item, ItemId.HAND_WARMER, canDeposit = true))
        }
        assertEquals(HearthInteractionDecision.USE_ITEM, decide(ItemId.STARTER_WINTER_BLADE, ItemId.HAND_WARMER))
    }

    @Test
    fun `active items and explicit exclusions still have their own right click actions`() {
        for (item in listOf(ItemId.WINTER_COAT_T1, ItemId.WINTER_COAT_T2, ItemId.KOTATSU_TRAP,
            ItemId.KARAKURI_SNOWMAN_KIT, ItemId.RESCUE_DOG_WHISTLE, ItemId.SNOW_VEHICLE)) {
            assertEquals(HearthInteractionDecision.USE_ITEM, decide(item))
        }
        assertEquals(HearthInteractionDecision.USE_ITEM, decide(null, keepsOwnAction = true))
        assertTrue(HearthInteractionDecision.matchesConfiguredExclusion(null, Material.IRON_SHOVEL, setOf("*_SHOVEL")))
    }
}
