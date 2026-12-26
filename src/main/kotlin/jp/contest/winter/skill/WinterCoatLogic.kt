package jp.contest.winter.skill

import jp.contest.winter.api.ItemId
import java.util.UUID

/**
 * 防寒着4部位のスロット区分。
 */
enum class ArmorSlotKind {
    HEAD,
    CHEST,
    LEGS,
    FEET
}

/**
 * 防寒着（T1 / T2）全身自動装着の入れ替え計画（純粋ロジック結果）。
 */
data class FullEquipPlan(
    val alreadyEquipped: Boolean,
    val targetTier: Int,
    val piecesToEquip: Map<ArmorSlotKind, ItemId>,
    val slotsToReturn: Set<ArmorSlotKind>,
    val slotsToDiscardSubParts: Set<ArmorSlotKind>
)

/**
 * 防寒着の全身セット判定・換装計画の純粋ロジック（JUnit 5 単体テスト対象）。
 */
object WinterCoatLogic {

    fun coatTierOf(itemId: ItemId?): Int? = when (itemId) {
        ItemId.WINTER_COAT_T1,
        ItemId.WINTER_COAT_T1_HEAD,
        ItemId.WINTER_COAT_T1_LEGS,
        ItemId.WINTER_COAT_T1_FEET -> 1
        ItemId.WINTER_COAT_T2,
        ItemId.WINTER_COAT_T2_HEAD,
        ItemId.WINTER_COAT_T2_LEGS,
        ItemId.WINTER_COAT_T2_FEET -> 2
        else -> null
    }

    fun isMainCoatItem(itemId: ItemId?): Boolean =
        itemId == ItemId.WINTER_COAT_T1 || itemId == ItemId.WINTER_COAT_T2

    fun isCompanionSubPart(itemId: ItemId?): Boolean = when (itemId) {
        ItemId.WINTER_COAT_T1_HEAD,
        ItemId.WINTER_COAT_T1_LEGS,
        ItemId.WINTER_COAT_T1_FEET,
        ItemId.WINTER_COAT_T2_HEAD,
        ItemId.WINTER_COAT_T2_LEGS,
        ItemId.WINTER_COAT_T2_FEET -> true
        else -> false
    }

    fun slotOf(itemId: ItemId?): ArmorSlotKind? = when (itemId) {
        ItemId.WINTER_COAT_T1_HEAD, ItemId.WINTER_COAT_T2_HEAD -> ArmorSlotKind.HEAD
        ItemId.WINTER_COAT_T1, ItemId.WINTER_COAT_T2 -> ArmorSlotKind.CHEST
        ItemId.WINTER_COAT_T1_LEGS, ItemId.WINTER_COAT_T2_LEGS -> ArmorSlotKind.LEGS
        ItemId.WINTER_COAT_T1_FEET, ItemId.WINTER_COAT_T2_FEET -> ArmorSlotKind.FEET
        else -> null
    }

    fun pieceItemId(tier: Int, slot: ArmorSlotKind): ItemId = when (tier) {
        2 -> when (slot) {
            ArmorSlotKind.HEAD -> ItemId.WINTER_COAT_T2_HEAD
            ArmorSlotKind.CHEST -> ItemId.WINTER_COAT_T2
            ArmorSlotKind.LEGS -> ItemId.WINTER_COAT_T2_LEGS
            ArmorSlotKind.FEET -> ItemId.WINTER_COAT_T2_FEET
        }
        else -> when (slot) {
            ArmorSlotKind.HEAD -> ItemId.WINTER_COAT_T1_HEAD
            ArmorSlotKind.CHEST -> ItemId.WINTER_COAT_T1
            ArmorSlotKind.LEGS -> ItemId.WINTER_COAT_T1_LEGS
            ArmorSlotKind.FEET -> ItemId.WINTER_COAT_T1_FEET
        }
    }

    fun fullSetMap(tier: Int): Map<ArmorSlotKind, ItemId> =
        ArmorSlotKind.entries.associateWith { pieceItemId(tier, it) }

    fun totalBonusC(tier: Int): Double = if (tier >= 2) 16.0 else 8.0

    fun pieceBonusC(tier: Int): Double = totalBonusC(tier) / 4.0

    /**
     * 現在の4スロット防具識別結果から、対象ティアの全身装着計画を生成する。
     * - すでに4部位すべて対象ティアで揃っている場合は alreadyEquipped = true（消費・入れ替え不要）。
     * - 非防寒着アイテムおよび既存の代表胴（WINTER_COAT_T1/T2）はすべて返却対象。
     * - 自動展開された付随サブパーツ（HEAD/LEGS/FEET）は破棄対象として増殖を防ぐ。
     */
    fun planFullEquip(
        targetTier: Int,
        currentArmor: Map<ArmorSlotKind, ItemId?>,
        chestAlreadyPlaced: Boolean = false
    ): FullEquipPlan {
        val targetPieces = fullSetMap(targetTier)
        val alreadyEquipped = ArmorSlotKind.entries.all { slot ->
            currentArmor[slot] == targetPieces[slot]
        }
        if (alreadyEquipped) {
            return FullEquipPlan(
                alreadyEquipped = true,
                targetTier = targetTier,
                piecesToEquip = targetPieces,
                slotsToReturn = emptySet(),
                slotsToDiscardSubParts = emptySet()
            )
        }

        val toReturn = linkedSetOf<ArmorSlotKind>()
        val toDiscard = linkedSetOf<ArmorSlotKind>()
        for (slot in currentArmor.keys) {
            if (chestAlreadyPlaced && slot == ArmorSlotKind.CHEST) continue
            val existing = currentArmor[slot]
            if (isCompanionSubPart(existing)) {
                toDiscard.add(slot)
            } else {
                // 非防寒着アイテム or 代表防寒着胴(WINTER_COAT_T1/T2) → 安全に返却
                toReturn.add(slot)
            }
        }
        return FullEquipPlan(
            alreadyEquipped = false,
            targetTier = targetTier,
            piecesToEquip = targetPieces,
            slotsToReturn = toReturn,
            slotsToDiscardSubParts = toDiscard
        )
    }
}

/** 装備反映中に発火した同一プレイヤーのイベントを無視する。 */
internal class WinterCoatEquipGuard {
    private val equippingPlayers = mutableSetOf<UUID>()

    fun isEquipping(playerId: UUID): Boolean = playerId in equippingPlayers

    fun equip(playerId: UUID, apply: () -> Unit) {
        if (!equippingPlayers.add(playerId)) return
        try {
            apply()
        } finally {
            equippingPlayers.remove(playerId)
        }
    }
}
