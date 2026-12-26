package jp.contest.winter.temp

import jp.contest.winter.api.ItemId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OmamoriProtectionTest {
    @Test
    fun `cold wears out exactly the first available charm including offhand`() {
        val inventory = arrayOfNulls<ItemId>(41)
        inventory[3] = ItemId.OMAMORI
        inventory[40] = ItemId.OMAMORI
        assertEquals(3, OmamoriProtection.slotToSpend(true, inventory.asSequence()))
        inventory[3] = null
        assertEquals(40, OmamoriProtection.slotToSpend(true, inventory.asSequence()))
        inventory[40] = ItemId.OLD_COIN
        assertNull(OmamoriProtection.slotToSpend(true, inventory.asSequence()))
    }

    @Test
    fun `forced freeze does not look for a charm`() {
        val inventory = sequence<ItemId?> { error("強制凍結で所持品を確認しました") }
        assertNull(OmamoriProtection.slotToSpend(false, inventory))
        assertEquals(45.0, OmamoriProtection.RECOVERY_TEMPERATURE)
    }

    @Test
    fun `lethal freeze damage can be stopped before downing but never after a forced freeze`() {
        assertTrue(OmamoriProtection.canPreventColdDowning(alreadyFrozen = false, debugTemperature = false))
        assertFalse(OmamoriProtection.canPreventColdDowning(alreadyFrozen = true, debugTemperature = false))
        assertFalse(OmamoriProtection.canPreventColdDowning(alreadyFrozen = false, debugTemperature = true))
    }
}
