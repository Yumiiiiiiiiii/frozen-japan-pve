package jp.contest.winter.skill

import jp.contest.winter.api.ItemId
import jp.contest.winter.api.RecipeEntry
import jp.contest.winter.api.SkillId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SkillAndRecipeLogicTest {

    private val sampleRecipes = listOf(
        ExtendedRecipeEntry(
            RecipeEntry(
                id = "tonjiru",
                resultItem = ItemId.TONJIRU,
                resultAmount = 1,
                requiredSkill = SkillId.COOKING,
                requiredLevel = 1,
                ingredients = mapOf(ItemId.SNOW_VEGETABLE to 2, ItemId.FIREWOOD to 1),
                description = "豚汁"
            ),
            expReward = 45
        ),
        ExtendedRecipeEntry(
            RecipeEntry(
                id = "supreme_nabe",
                resultItem = ItemId.SUPREME_NABE,
                resultAmount = 1,
                requiredSkill = SkillId.COOKING,
                requiredLevel = 3,
                ingredients = mapOf(ItemId.SNOW_VEGETABLE to 2, ItemId.FIREWOOD to 1, ItemId.SCRAP to 1),
                description = "極上鍋"
            ),
            expReward = 90
        ),
        ExtendedRecipeEntry(
            RecipeEntry(
                id = "roasted_mochi",
                resultItem = ItemId.ROASTED_MOCHI,
                resultAmount = 6,
                requiredSkill = SkillId.COOKING,
                requiredLevel = 1,
                ingredients = mapOf(ItemId.FRESH_MOCHI to 1, ItemId.FIREWOOD to 1),
                description = "焼き餅弾"
            ),
            expReward = 45
        ),
        ExtendedRecipeEntry(
            RecipeEntry(
                id = "zunda_mochi",
                resultItem = ItemId.ZUNDA_MOCHI,
                resultAmount = 3,
                requiredSkill = SkillId.COOKING,
                requiredLevel = 1,
                ingredients = mapOf(ItemId.FRESH_MOCHI to 2, ItemId.SNOW_VEGETABLE to 1),
                description = "ずんだ餅弾"
            ),
            expReward = 45
        ),
        ExtendedRecipeEntry(
            RecipeEntry(
                id = "mochi_launcher",
                resultItem = ItemId.MOCHI_LAUNCHER,
                resultAmount = 1,
                requiredSkill = SkillId.TECH,
                requiredLevel = 2,
                ingredients = mapOf(ItemId.FIREWOOD to 2, ItemId.SCRAP to 4),
                description = "お餅ランチャー"
            ),
            expReward = 70
        )
    )

    @Test
    fun `cooking recipe matches regardless of ingredient order`() {
        val matched = RecipeMatcher.matchCookingRecipe(
            listOf(ItemId.FIREWOOD, ItemId.SNOW_VEGETABLE, ItemId.SNOW_VEGETABLE),
            sampleRecipes
        )
        assertNotNull(matched)
        assertEquals("tonjiru", matched?.entry?.id)
        assertEquals(ItemId.TONJIRU, matched?.entry?.resultItem)
    }

    @Test
    fun `unmatched cooking combination returns null for yaminabe fallback`() {
        val matched = RecipeMatcher.matchCookingRecipe(
            listOf(ItemId.SCRAP, ItemId.SCRAP, ItemId.SCRAP),
            sampleRecipes
        )
        assertNull(matched)
    }

    @Test
    fun `skill exp handles single and multiple level ups`() {
        val initial = SkillExpLogic.defaultProgress(SkillId.COOKING)
        assertEquals(1, initial.level)
        assertEquals(100, initial.nextLevelExp)

        // Lv1->2 needs 100, Lv2->3 needs 200 (total 300), remaining 40
        val (updated, gained) = SkillExpLogic.addExp(initial, 340)
        assertEquals(3, updated.level)
        assertEquals(40, updated.currentExp)
        assertEquals(300, updated.nextLevelExp)
        assertEquals(2, gained)
    }

    @Test
    fun `large configured experience cannot wrap the current experience below zero`() {
        val initial = SkillExpLogic.defaultProgress(SkillId.COOKING).copy(currentExp = 99)
        val (updated, gained) = SkillExpLogic.addExp(initial, Int.MAX_VALUE)
        assertTrue(gained > 0)
        assertTrue(updated.currentExp in 0 until updated.nextLevelExp)
        val passed = (updated.level - 1L) * updated.level * 50
        assertEquals(Int.MAX_VALUE.toLong() + 99, passed + updated.currentExp)
    }

    @Test
    fun `tech craft checks level and material shortages`() {
        val launcher = sampleRecipes.first { it.entry.id == "mochi_launcher" }.entry

        assertEquals(
            CraftCheckResult.INSUFFICIENT_LEVEL,
            CraftingLogic.checkCraft(1, mapOf(ItemId.FIREWOOD to 5, ItemId.SCRAP to 5), launcher)
        )
        assertEquals(
            CraftCheckResult.MISSING_INGREDIENTS,
            CraftingLogic.checkCraft(2, mapOf(ItemId.FIREWOOD to 2, ItemId.SCRAP to 3), launcher)
        )
        assertEquals(
            CraftCheckResult.OK,
            CraftingLogic.checkCraft(2, mapOf(ItemId.FIREWOOD to 2, ItemId.SCRAP to 5), launcher)
        )
    }

    @Test
    fun `tech craft consumes exact ingredients or returns null`() {
        val launcher = sampleRecipes.first { it.entry.id == "mochi_launcher" }.entry

        val after = CraftingLogic.consumeFromCounts(
            mapOf(ItemId.FIREWOOD to 2, ItemId.SCRAP to 6),
            launcher
        )
        assertEquals(mapOf(ItemId.SCRAP to 2), after)

        assertNull(
            CraftingLogic.consumeFromCounts(
                mapOf(ItemId.FIREWOOD to 1, ItemId.SCRAP to 6),
                launcher
            )
        )
    }

    @Test
    fun `roasted mochi cooking recipe matches fresh mochi and firewood`() {
        val matched = RecipeMatcher.matchCookingRecipe(
            listOf(ItemId.FIREWOOD, ItemId.FRESH_MOCHI),
            sampleRecipes
        )
        assertNotNull(matched)
        assertEquals("roasted_mochi", matched?.entry?.id)
        assertEquals(ItemId.ROASTED_MOCHI, matched?.entry?.resultItem)
    }

    @Test
    fun `zunda mochi cooking recipe matches two fresh mochi and one snow vegetable`() {
        val matched = RecipeMatcher.matchCookingRecipe(
            listOf(ItemId.FRESH_MOCHI, ItemId.SNOW_VEGETABLE, ItemId.FRESH_MOCHI),
            sampleRecipes
        )
        assertNotNull(matched)
        assertEquals("zunda_mochi", matched?.entry?.id)
        assertEquals(ItemId.ZUNDA_MOCHI, matched?.entry?.resultItem)
    }

    @Test
    fun `merge missing default recipes appends kotatsu trap and keeps existing overrides`() {
        val customLauncher = ExtendedRecipeEntry(
            RecipeEntry(
                id = "mochi_launcher",
                resultItem = ItemId.MOCHI_LAUNCHER,
                resultAmount = 1,
                requiredSkill = SkillId.TECH,
                requiredLevel = 3,
                ingredients = mapOf(ItemId.FIREWOOD to 4, ItemId.SCRAP to 6),
                description = "カスタムお餅ランチャー"
            ),
            expReward = 120
        )
        val kotatsuDefault = ExtendedRecipeEntry(
            RecipeEntry(
                id = "kotatsu_trap",
                resultItem = ItemId.KOTATSU_TRAP,
                resultAmount = 1,
                requiredSkill = SkillId.TECH,
                requiredLevel = 2,
                ingredients = mapOf(ItemId.FIREWOOD to 3, ItemId.SCRAP to 2, ItemId.WINTER_COAT_T1 to 1),
                description = "魔性のこたつ"
            ),
            expReward = 65
        )
        val (merged, addedIds) = RecipeMatcher.mergeMissingDefaultRecipes(
            loaded = listOf(customLauncher),
            defaults = listOf(
                sampleRecipes.first { it.entry.id == "mochi_launcher" },
                kotatsuDefault
            )
        )

        assertEquals(listOf("kotatsu_trap"), addedIds)
        assertEquals(2, merged.size)
        assertEquals(3, merged.first { it.entry.id == "mochi_launcher" }.entry.requiredLevel)
        assertEquals(ItemId.KOTATSU_TRAP, merged.first { it.entry.id == "kotatsu_trap" }.entry.resultItem)
    }
}
