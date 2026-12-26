package jp.contest.winter.skill

import jp.contest.winter.api.ItemId
import jp.contest.winter.api.ItemCategory
import org.bukkit.Material

internal object NabeIngredients {
    private val rawIngredients = setOf(ItemId.RIVER_FISH, ItemId.RICE, ItemId.WILD_MUSHROOM, ItemId.BEAR_MEAT)
    private val customIngredients = rawIngredients + setOf(
        ItemId.SNOW_VEGETABLE, ItemId.FIREWOOD, ItemId.SCRAP, ItemId.FRESH_MOCHI
    )

    fun isProtectedRaw(itemId: ItemId?): Boolean = itemId != null && itemId in rawIngredients

    fun protectsVanillaUse(itemId: ItemId?): Boolean =
        isProtectedRaw(itemId) || itemId?.category == ItemCategory.FOOD || when (itemId) {
            ItemId.HAND_WARMER, ItemId.YUNOHANA, ItemId.BINCHOTAN,
            ItemId.OLD_COIN, ItemId.OMAMORI, ItemId.FUKUBUKURO,
            ItemId.FRESH_MOCHI, ItemId.ROASTED_MOCHI, ItemId.ZUNDA_MOCHI -> true
            else -> false
        }

    fun accepts(itemId: ItemId): Boolean = itemId in customIngredients

    fun resolve(custom: ItemId?, material: Material): ItemId? {
        if (custom != null) return custom.takeIf(::accepts)
        return when (material) {
            Material.CARROT, Material.POTATO, Material.BAKED_POTATO,
            Material.BEETROOT, Material.SWEET_BERRIES -> ItemId.SNOW_VEGETABLE
            Material.OAK_LOG, Material.SPRUCE_LOG, Material.BIRCH_LOG, Material.STICK -> ItemId.FIREWOOD
            Material.IRON_NUGGET, Material.IRON_INGOT -> ItemId.SCRAP
            Material.COD, Material.SALMON -> ItemId.RIVER_FISH
            Material.BROWN_MUSHROOM, Material.RED_MUSHROOM -> ItemId.WILD_MUSHROOM
            Material.WHEAT_SEEDS -> ItemId.RICE
            else -> null
        }
    }
}
