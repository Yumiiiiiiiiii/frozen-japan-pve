package jp.contest.winter.skill

import jp.contest.winter.api.ItemId
import jp.contest.winter.temp.ColdItemValues
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

class WinterCoatAndStarterLogicTest {

    @Test
    fun `full set armor resistance does not quadruple bonus`() {
        val t1Full = listOf(
            ItemId.WINTER_COAT_T1_HEAD,
            ItemId.WINTER_COAT_T1,
            ItemId.WINTER_COAT_T1_LEGS,
            ItemId.WINTER_COAT_T1_FEET
        )
        assertEquals(8.0, ColdItemValues.calculateEquippedArmorResistance(t1Full), 0.001)

        val t2Full = listOf(
            ItemId.WINTER_COAT_T2_HEAD,
            ItemId.WINTER_COAT_T2,
            ItemId.WINTER_COAT_T2_LEGS,
            ItemId.WINTER_COAT_T2_FEET
        )
        assertEquals(16.0, ColdItemValues.calculateEquippedArmorResistance(t2Full), 0.001)
    }

    @Test
    fun `partial unequip scales resistance cleanly and deduplicates slots`() {
        val t1Three = listOf(
            ItemId.WINTER_COAT_T1_HEAD,
            ItemId.WINTER_COAT_T1,
            ItemId.WINTER_COAT_T1_LEGS
        )
        assertEquals(6.0, ColdItemValues.calculateEquippedArmorResistance(t1Three), 0.001)

        val t2Two = listOf(
            ItemId.WINTER_COAT_T2_HEAD,
            ItemId.WINTER_COAT_T2
        )
        assertEquals(8.0, ColdItemValues.calculateEquippedArmorResistance(t2Two), 0.001)

        // 同一スロット重複は最大値のみ採用
        val duplicateChest = listOf(ItemId.WINTER_COAT_T1, ItemId.WINTER_COAT_T2)
        assertEquals(4.0, ColdItemValues.calculateEquippedArmorResistance(duplicateChest), 0.001)

        assertEquals(0.0, ColdItemValues.calculateEquippedArmorResistance(emptyList()), 0.001)
    }

    @Test
    fun `upgrading from T1 full set to T2 returns only main T1 chest and discards sub parts`() {
        val current = mapOf(
            ArmorSlotKind.HEAD to ItemId.WINTER_COAT_T1_HEAD,
            ArmorSlotKind.CHEST to ItemId.WINTER_COAT_T1,
            ArmorSlotKind.LEGS to ItemId.WINTER_COAT_T1_LEGS,
            ArmorSlotKind.FEET to ItemId.WINTER_COAT_T1_FEET
        )
        val plan = WinterCoatLogic.planFullEquip(targetTier = 2, currentArmor = current)
        assertFalse(plan.alreadyEquipped)
        assertEquals(setOf(ArmorSlotKind.CHEST), plan.slotsToReturn)
        assertEquals(
            setOf(ArmorSlotKind.HEAD, ArmorSlotKind.LEGS, ArmorSlotKind.FEET),
            plan.slotsToDiscardSubParts
        )
        assertEquals(ItemId.WINTER_COAT_T2_HEAD, plan.piecesToEquip[ArmorSlotKind.HEAD])
        assertEquals(ItemId.WINTER_COAT_T2, plan.piecesToEquip[ArmorSlotKind.CHEST])
        assertEquals(ItemId.WINTER_COAT_T2_LEGS, plan.piecesToEquip[ArmorSlotKind.LEGS])
        assertEquals(ItemId.WINTER_COAT_T2_FEET, plan.piecesToEquip[ArmorSlotKind.FEET])
    }

    @Test
    fun `already equipped same tier skips replacement and non-coat armor is returned`() {
        val alreadyT2 = mapOf(
            ArmorSlotKind.HEAD to ItemId.WINTER_COAT_T2_HEAD,
            ArmorSlotKind.CHEST to ItemId.WINTER_COAT_T2,
            ArmorSlotKind.LEGS to ItemId.WINTER_COAT_T2_LEGS,
            ArmorSlotKind.FEET to ItemId.WINTER_COAT_T2_FEET
        )
        assertTrue(WinterCoatLogic.planFullEquip(2, alreadyT2).alreadyEquipped)

        val mixedVanilla = mapOf<ArmorSlotKind, ItemId?>(
            ArmorSlotKind.HEAD to null,
            ArmorSlotKind.CHEST to ItemId.WINTER_COAT_T1,
            ArmorSlotKind.LEGS to null
        )
        val plan = WinterCoatLogic.planFullEquip(1, mixedVanilla)
        assertFalse(plan.alreadyEquipped)
        assertEquals(setOf(ArmorSlotKind.HEAD, ArmorSlotKind.CHEST, ArmorSlotKind.LEGS), plan.slotsToReturn)
    }

    @Test
    fun `manual placement of either chest starts a full set and returns only displaced vanilla pieces`() {
        for (tier in 1..2) {
            val otherTier = 3 - tier
            val incoming = WinterCoatLogic.pieceItemId(tier, ArmorSlotKind.CHEST)
            val armor = mapOf(
                ArmorSlotKind.CHEST to incoming,
                ArmorSlotKind.HEAD to null,
                ArmorSlotKind.LEGS to WinterCoatLogic.pieceItemId(otherTier, ArmorSlotKind.LEGS)
            )
            val plan = WinterCoatLogic.planFullEquip(tier, armor, chestAlreadyPlaced = true)

            assertFalse(plan.alreadyEquipped)
            assertEquals(WinterCoatLogic.fullSetMap(tier), plan.piecesToEquip)
            assertEquals(incoming, plan.piecesToEquip[ArmorSlotKind.CHEST])
            assertEquals(setOf(ArmorSlotKind.HEAD), plan.slotsToReturn)
            assertEquals(setOf(ArmorSlotKind.LEGS), plan.slotsToDiscardSubParts)
        }
    }

    @Test
    fun `repeated manual equip returns nothing and reequipping after a removal returns only the replacement armor`() {
        val full = WinterCoatLogic.fullSetMap(2)
        val duplicate = WinterCoatLogic.planFullEquip(2, full, chestAlreadyPlaced = true)
        assertTrue(duplicate.alreadyEquipped)
        assertTrue(duplicate.slotsToReturn.isEmpty())

        val afterUnequip = full - ArmorSlotKind.HEAD
        val reequipped = WinterCoatLogic.planFullEquip(2, afterUnequip, chestAlreadyPlaced = true)
        assertTrue(reequipped.slotsToReturn.isEmpty())
        assertEquals(setOf(ArmorSlotKind.LEGS, ArmorSlotKind.FEET), reequipped.slotsToDiscardSubParts)

        val afterVanillaReplacement = afterUnequip + (ArmorSlotKind.HEAD to null)
        val replaced = WinterCoatLogic.planFullEquip(2, afterVanillaReplacement, chestAlreadyPlaced = true)
        assertEquals(setOf(ArmorSlotKind.HEAD), replaced.slotsToReturn)
    }

    @Test
    fun `coat guard blocks recursive equip for the same player and releases after application`() {
        val guard = WinterCoatEquipGuard()
        val player = UUID.randomUUID()
        val other = UUID.randomUUID()
        val applied = mutableListOf<UUID>()
        guard.equip(player) {
            assertTrue(guard.isEquipping(player))
            applied.add(player)
            guard.equip(player) { applied.add(player) }
            guard.equip(other) { applied.add(other) }
        }
        assertFalse(guard.isEquipping(player))
        guard.equip(player) { applied.add(player) }
        assertEquals(listOf(player, other, player), applied)
    }
}
