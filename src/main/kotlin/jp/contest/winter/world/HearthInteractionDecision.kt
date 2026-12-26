package jp.contest.winter.world

import jp.contest.winter.api.ItemId
import org.bukkit.Material

internal enum class HearthInteractionDecision {
    OPEN_DASHBOARD,
    DEPOSIT,
    FIRE_WEAPON,
    USE_ITEM;

    companion object {
        private val ownActions = setOf(
            ItemId.WINTER_COAT_T1, ItemId.WINTER_COAT_T2, ItemId.FUKUBUKURO,
            ItemId.KOTATSU_TRAP, ItemId.KARAKURI_SNOWMAN_KIT, ItemId.RESCUE_DOG_WHISTLE, ItemId.SNOW_VEHICLE
        )

        fun isRangedWeapon(itemId: ItemId?): Boolean =
            itemId == ItemId.MOCHI_LAUNCHER || itemId == ItemId.BEAN_MACHINE_GUN

        fun decide(
            mainItem: ItemId?,
            offItem: ItemId? = null,
            canFire: Boolean = false,
            canDeposit: Boolean = false,
            keepsOwnAction: Boolean = false
        ): HearthInteractionDecision = when {
            canDeposit -> DEPOSIT
            mainItem == ItemId.HAND_WARMER || offItem == ItemId.HAND_WARMER -> USE_ITEM
            isRangedWeapon(mainItem) -> if (canFire) FIRE_WEAPON else OPEN_DASHBOARD
            keepsOwnAction || mainItem in ownActions -> USE_ITEM
            else -> OPEN_DASHBOARD
        }

        fun matchesConfiguredExclusion(item: ItemId?, material: Material, tokens: Set<String>): Boolean {
            val names = listOfNotNull(item?.key, item?.name, material.name)
            return tokens.any { raw ->
                val token = raw.trim()
                if (token.startsWith("*")) {
                    token.length > 1 && names.any { it.endsWith(token.drop(1), ignoreCase = true) }
                } else {
                    names.any { it.equals(token, ignoreCase = true) }
                }
            }
        }

        fun offHandKeepsOwnAction(item: ItemId?): Boolean = item in ownActions
    }
}
