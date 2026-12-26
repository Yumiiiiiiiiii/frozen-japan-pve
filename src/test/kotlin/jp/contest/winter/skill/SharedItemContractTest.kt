package jp.contest.winter.skill

import jp.contest.winter.core.SessionDrops
import jp.contest.winter.api.ItemCategory
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.SkillId
import jp.contest.winter.cooking.NabeState
import jp.contest.winter.temp.ColdItemValues
import org.bukkit.Material
import org.bukkit.configuration.file.YamlConfiguration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SharedItemContractTest {
    @Test
    fun `洞窟素材の技術レシピからカイロを二個作れる`() {
        val stream = requireNotNull(javaClass.classLoader.getResourceAsStream("config/recipes.yml"))
        val yaml = stream.reader(Charsets.UTF_8).use { YamlConfiguration.loadConfiguration(it) }
        val recipes = RecipeConfig.read(yaml.get("tech-recipes"), SkillId.TECH) { error(it) }
        val recipe = recipes.single { it.entry.id == "hand_warmer" }.entry
        assertEquals(ItemId.HAND_WARMER, recipe.resultItem)
        assertEquals(2, recipe.resultAmount)
        assertEquals(mapOf(ItemId.YUNOHANA to 1, ItemId.BINCHOTAN to 2, ItemId.SCRAP to 1), recipe.ingredients)
    }

    @Test
    fun `new dishes agree with bundled recipes and use distinct pot ingredients`() {
        val stream = requireNotNull(javaClass.classLoader.getResourceAsStream("config/recipes.yml"))
        val yaml = stream.reader(Charsets.UTF_8).use { YamlConfiguration.loadConfiguration(it) }
        val warnings = mutableListOf<String>()
        val recipes = RecipeConfig.read(yaml.get("cooking-recipes"), SkillId.COOKING) { warnings.add(it) }
        assertTrue(warnings.isEmpty(), warnings.joinToString("\n"))
        assertEquals(9, NewDishRecipes.defaults.size)
        assertEquals(recipes.size, recipes.map { it.entry.ingredients }.toSet().size)

        for (default in NewDishRecipes.defaults) {
            val entry = default.entry
            assertEquals(default, recipes.single { it.entry.id == entry.id })
            val slots = entry.ingredients.flatMap { (id, count) -> List(count) { id } }.reversed()
            assertTrue(slots.size <= NabeState.MAX_SLOTS)
            assertEquals(default, RecipeMatcher.matchCookingRecipe(slots, recipes, entry.requiredLevel))
            assertNull(RecipeMatcher.matchCookingRecipe(slots, recipes, entry.requiredLevel - 1))
        }

        val amounts = NewDishRecipes.defaults.associate { it.entry.resultItem to it.entry.resultAmount }
        assertEquals(3, amounts[ItemId.YAMA_ONIGIRI])
        assertEquals(2, amounts[ItemId.KUMA_KUSHI])

        val existing = recipes.filterNot { it.entry.resultItem in amounts }
        val (completed, addedIds) = RecipeMatcher.mergeMissingDefaultRecipes(existing, NewDishRecipes.defaults)
        assertEquals(NewDishRecipes.defaults.map { it.entry.id }.toSet(), addedIds.toSet())
        assertEquals(recipes.toSet(), completed.toSet())
    }

    @Test
    fun `invalid ingredients never leave a partial recipe and absent values use defaults`() {
        val valid = mapOf("id" to "test", "result-item" to "NANAKUSA_GAYU", "ingredients" to mapOf("rice" to 1))
        val warnings = mutableListOf<String>()
        val recipes = RecipeConfig.read(
            listOf(
                valid + ("ingredients" to mapOf("rice" to 1, "UNKNOWN" to 1)),
                valid + ("ingredients" to mapOf("rice" to 5)),
                valid + ("ingredients" to mapOf("rice" to -1)),
                valid + ("result-amount" to "many"),
                valid + ("result-item" to "UNKNOWN"),
                valid
            ),
            SkillId.COOKING
        ) { warnings.add(it) }
        assertEquals(5, warnings.size)
        val recipe = recipes.single()
        assertEquals(mapOf(ItemId.RICE to 1), recipe.entry.ingredients)
        assertEquals(1, recipe.entry.resultAmount)
        assertEquals(1, recipe.entry.requiredLevel)
        assertEquals(20, recipe.expReward)
    }

    @Test
    fun `vanilla fish mushrooms and seeds resolve to the same pot ingredients`() {
        assertEquals(ItemId.RIVER_FISH, NabeIngredients.resolve(null, Material.COD))
        assertEquals(ItemId.RIVER_FISH, NabeIngredients.resolve(null, Material.SALMON))
        assertEquals(ItemId.WILD_MUSHROOM, NabeIngredients.resolve(null, Material.BROWN_MUSHROOM))
        assertEquals(ItemId.WILD_MUSHROOM, NabeIngredients.resolve(null, Material.RED_MUSHROOM))
        assertEquals(ItemId.RICE, NabeIngredients.resolve(null, Material.WHEAT_SEEDS))
        assertEquals(ItemId.BEAR_MEAT, NabeIngredients.resolve(ItemId.BEAR_MEAT, Material.BEEF))
        assertNull(NabeIngredients.resolve(null, Material.BEEF))
        assertNull(NabeIngredients.resolve(ItemId.ROASTED_SWEET_POTATO, Material.BAKED_POTATO))
        assertFalse(NabeIngredients.isProtectedRaw(null))
        assertTrue(NabeIngredients.isProtectedRaw(ItemId.RICE))
    }

    @Test
    fun `repeat recipe IDs keep the first valid entry and settings with unknown keys warn`() {
        val first = mapOf("id" to "soup", "result-item" to "TONJIRU", "ingredients" to mapOf("rice" to 1), "typo" to 10)
        val warnings = mutableListOf<String>()
        val parsed = RecipeConfig.read(listOf(first, first - "typo" + ("id" to "SOUP"), first - "typo" +
            ("id" to "other") + ("description" to 30)), SkillId.COOKING) { warnings.add(it) }
        assertEquals(listOf("soup", "other"), parsed.map { it.entry.id })
        assertTrue(warnings.any { "typo" in it })
        assertTrue(warnings.any { "重複" in it })
        assertTrue(warnings.any { "説明" in it })
    }

    @Test
    fun `vanilla processors protect new foods and tools while plain substitutes stay usable`() {
        for (item in listOf(ItemId.RICE, ItemId.WILD_MUSHROOM, ItemId.RIVER_FISH, ItemId.BEAR_MEAT,
            ItemId.OLD_COIN, ItemId.OMAMORI, ItemId.FUKUBUKURO, ItemId.FRESH_MOCHI, ItemId.YOSENABE)) {
            assertTrue(NabeIngredients.protectsVanillaUse(item), item.key)
        }
        assertFalse(NabeIngredients.protectsVanillaUse(null))
        assertFalse(NabeIngredients.protectsVanillaUse(ItemId.FIREWOOD))
    }

    @Test
    fun `session loot stays valid across stages but does not carry to the next match`() {
        assertTrue(SessionDrops.belongsToSession("match-one", "match-one"))
        assertFalse(SessionDrops.belongsToSession("match-one", "match-two"))
        assertFalse(SessionDrops.belongsToSession("match-one", null))
        assertTrue(SessionDrops.belongsToSession(null, "match-two"))
    }

    @Test
    fun `new dishes grant the declared body and quality scaled warmth effects`() {
        val expected = mapOf(
            ItemId.NANAKUSA_GAYU to Triple(20, 7, 100),
            ItemId.GRILLED_FISH to Triple(20, 5, 80),
            ItemId.KINOKO_JIRU to Triple(25, 9, 120),
            ItemId.YAMA_ONIGIRI to Triple(10, 4, 60),
            ItemId.OZONI to Triple(35, 11, 140),
            ItemId.KUMA_KUSHI to Triple(15, 5, 80),
            ItemId.ISHIKARI_NABE to Triple(45, 14, 160),
            ItemId.KUMA_NABE to Triple(50, 15, 180),
            ItemId.YOSENABE to Triple(60, 16, 200)
        )
        for ((id, values) in expected) {
            val effect = checkNotNull(FoodEffects[id])
            assertEquals(values, Triple(effect.bodyTemperature, effect.resistance, effect.warmthSeconds), id.key)
            assertEquals(values.third * 5 / 4, effect.duration(effect.warmthSeconds, 2), id.key)
            assertEquals(values.third * 3 / 2, effect.duration(effect.warmthSeconds, 3), id.key)
        }
        val fish = checkNotNull(FoodEffects[ItemId.GRILLED_FISH])
        assertEquals(DishPotion.HASTE, fish.potion)
        assertEquals(60, fish.potionSeconds)
        assertEquals(DishPotion.NIGHT_VISION, FoodEffects[ItemId.KINOKO_JIRU]?.potion)
        assertEquals(120, FoodEffects[ItemId.KINOKO_JIRU]?.potionSeconds)
        assertEquals(DishPotion.ABSORPTION, FoodEffects[ItemId.OZONI]?.potion)
        assertEquals(DishPotion.REGENERATION, FoodEffects[ItemId.NANAKUSA_GAYU]?.potion)
        assertEquals(4.0, FoodEffects[ItemId.NANAKUSA_GAYU]?.scaledHealing(1))
        assertEquals(8.0, FoodEffects[ItemId.NANAKUSA_GAYU]?.scaledHealing(2))
        assertEquals(12.0, FoodEffects[ItemId.NANAKUSA_GAYU]?.scaledHealing(3))
        assertEquals(24.0, FoodEffects[ItemId.KUMA_NABE]?.scaledHealing(3))
        assertEquals(30, FoodEffects[ItemId.KUMA_KUSHI]?.potionSeconds)
        assertEquals(90, FoodEffects[ItemId.KUMA_NABE]?.potionSeconds)
        assertEquals(0.7f, FoodEffects[ItemId.YAMA_ONIGIRI]?.consumeSeconds)
        assertTrue(ColdItemValues.isSneezeCureItem(ItemId.ISHIKARI_NABE))
        assertTrue(ColdItemValues.isSneezeCureItem(ItemId.KUMA_NABE))
        assertFalse(ColdItemValues.isSneezeCureItem(ItemId.KINOKO_JIRU))
    }

    @Test
    fun `hot soup thaws and shared warmth stays within range of living mobile allies`() {
        val hotSoups = listOf(ItemId.KINOKO_JIRU, ItemId.OZONI, ItemId.ISHIKARI_NABE, ItemId.KUMA_NABE, ItemId.YOSENABE)
        for (soup in hotSoups) {
            assertTrue(ColdItemValues.isHotSoupForInstantThaw(soup))
            assertTrue(ColdItemValues.offhandResistance(soup) > 0.0)
        }
        assertFalse(ColdItemValues.isHotSoupForInstantThaw(ItemId.GRILLED_FISH))
        assertTrue(checkNotNull(FoodEffects[ItemId.YOSENABE]).shareNearby)
        assertTrue(FoodEffects.receivesSharedWarmth(64.0, alive = true, frozen = false, downed = false))
        assertFalse(FoodEffects.receivesSharedWarmth(64.01, alive = true, frozen = false, downed = false))
        assertFalse(FoodEffects.receivesSharedWarmth(1.0, alive = false, frozen = false, downed = false))
        assertFalse(FoodEffects.receivesSharedWarmth(1.0, alive = true, frozen = true, downed = false))
        assertFalse(FoodEffects.receivesSharedWarmth(1.0, alive = true, frozen = false, downed = true))
    }

    @Test
    fun `fukubukuro draws three rewards and each ticket belongs to its weighted pool`() {
        val tickets = listOf(0, 12, FukubukuroLoot.totalWeight - 1).iterator()
        val opened = FukubukuroLoot.open { limit ->
            assertEquals(FukubukuroLoot.totalWeight, limit)
            tickets.next()
        }
        assertEquals(listOf(ItemId.FIREWOOD, ItemId.RICE, ItemId.OLD_COIN), opened.map { it.item })
        assertFalse(tickets.hasNext())

        val distribution = (0 until FukubukuroLoot.totalWeight).map(FukubukuroLoot::roll).groupingBy { it }.eachCount()
        for ((reward, count) in distribution) {
            assertEquals(reward.weight, count)
            assertTrue(reward.amount > 0)
            assertTrue(reward.item.category in setOf(ItemCategory.MATERIAL, ItemCategory.AMMO, ItemCategory.FOOD))
        }
    }
}
