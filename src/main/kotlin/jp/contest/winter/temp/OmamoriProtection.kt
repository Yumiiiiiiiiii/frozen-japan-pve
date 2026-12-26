package jp.contest.winter.temp

import jp.contest.winter.api.ItemId

internal object OmamoriProtection {
    const val RECOVERY_TEMPERATURE = 45.0
    const val RESISTANCE = 8.0
    const val DURATION_SECONDS = 30

    fun canPreventColdDowning(alreadyFrozen: Boolean, debugTemperature: Boolean): Boolean =
        !alreadyFrozen && !debugTemperature

    fun slotToSpend(allowOmamori: Boolean, inventoryItems: Sequence<ItemId?>): Int? {
        if (!allowOmamori) return null
        return inventoryItems.indexOfFirst { it == ItemId.OMAMORI }.takeIf { it >= 0 }
    }
}
