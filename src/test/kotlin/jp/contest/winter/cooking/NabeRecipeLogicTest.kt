package jp.contest.winter.cooking

import jp.contest.winter.api.ItemId
import jp.contest.winter.api.RecipeEntry
import jp.contest.winter.api.SkillId
import jp.contest.winter.skill.ExtendedRecipeEntry
import jp.contest.winter.skill.RecipeMatcher
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NabeRecipeLogicTest {
    private val veg = ItemId.SNOW_VEGETABLE
    private val wood = ItemId.FIREWOOD
    private val soup = RecipeEntry("tonjiru", ItemId.TONJIRU, 1, SkillId.COOKING, 1,
        mapOf(veg to 2, wood to 1), "")
    private val oden = soup.copy(id = "oden", resultItem = ItemId.ODEN,
        requiredLevel = 2, ingredients = mapOf(veg to 3, wood to 1))
    private val recipes = listOf(oden, soup).map { ExtendedRecipeEntry(it, 1) }
    private val unknown = "→ 闇鍋（組み合わせなし）"

    @Test fun predictionCountsDuplicatesAndChoosesNearestUnlockedRecipe() {
        fun predict(vararg items: ItemId) = NabeRecipeLogic.prediction(items.toList(), recipes, 2)
        assertEquals("", predict())
        assertEquals("$unknown\nあと 薪×1 で 豚汁", predict(veg, veg))
        assertEquals("$unknown\nあと 雪中野菜×2 で 豚汁", predict(wood))
        assertEquals("→ 豚汁\nあと 雪中野菜×1 で おでん", predict(wood, veg, veg))
        assertEquals("→ おでん", predict(veg, wood, veg, veg))
        assertEquals(unknown, predict(wood, wood))
        assertEquals(unknown, predict(ItemId.RICE))
        assertEquals("おでんは料理Lv.2で解放\n→ 闇鍋",
            NabeRecipeLogic.prediction(listOf(wood, veg, veg, veg), recipes, 1))
        val tech = soup.copy(requiredSkill = SkillId.TECH)
        assertEquals(unknown, NabeRecipeLogic.prediction(listOf(veg), listOf(ExtendedRecipeEntry(tech, 0)), 3))
    }

    @Test fun predictionShowsTheFirstUnlockForRecipesWithTheSameIngredients() {
        val other = oden.copy(id = "supreme_nabe", resultItem = ItemId.SUPREME_NABE, requiredLevel = 3)
        val choices = listOf(ExtendedRecipeEntry(other, 1)) + recipes
        val ingredients = listOf(veg, veg, veg, wood)
        assertEquals("おでんは料理Lv.2で解放\n→ 闇鍋", NabeRecipeLogic.prediction(ingredients, choices, 1))
        assertEquals("→ おでん", NabeRecipeLogic.prediction(ingredients, choices, 2))
        assertEquals("→ 極上鍋", NabeRecipeLogic.prediction(ingredients, choices, 3))
    }

    @Test fun ingredientLabelGroupsDuplicatesAndLimitsLineWidth() {
        assertEquals("具材 0/4", NabeRecipeLogic.ingredientLines(emptyList()))
        assertEquals("雪中野菜×2・薪", NabeRecipeLogic.ingredientLines(listOf(veg, wood, veg)))
        assertEquals("雪中野菜・薪\n川魚・米",
            NabeRecipeLogic.ingredientLines(listOf(veg, wood, ItemId.RIVER_FISH, ItemId.RICE)))
    }

    @Test fun dirtyKeyChangesWhenAnotherDishUnlocks() {
        val state = NabeState("pot")
        state.addIngredients(listOf(veg, veg, wood))
        fun key(level: Int) = state.renderDirtyKey(NabeRecipeLogic.prediction(state.ingredients, recipes, level))
        assertEquals("→ 豚汁", NabeRecipeLogic.prediction(state.ingredients, recipes, 1))
        assertEquals(key(1), key(1))
        assertNotEquals(key(1), key(2))
        assertEquals(key(2), key(3))
    }

    @Test fun normalClicksStillAddStirAndCollect() {
        val state = NabeState("pot")
        fun opens(sneaking: Boolean, emptyHand: Boolean) = NabeRecipeLogic.opensBook(state, sneaking, emptyHand)
        assertTrue(opens(false, true))
        assertFalse(opens(false, false))
        state.addIngredient(veg)
        assertFalse(opens(false, true))
        assertTrue(opens(true, false))
        state.tick(90, 1.0) { null }
        assertTrue(state.stirWindowActive)
        assertFalse(opens(false, true))
        assertTrue(opens(true, true))
        state.forceComplete { null }
        assertFalse(opens(false, true))
        assertTrue(opens(true, false))
    }

    @Test fun transferChecksAllRequirementsBeforeAddingAnything() {
        val state = NabeState("pot")
        fun error(
            counts: Map<ItemId, Int> = oden.ingredients, level: Int = 2, distance: Double = 36.0,
            active: Boolean = true, participant: Boolean = true, frozen: Boolean = false
        ) = NabeRecipeLogic.transferIssue(state, oden, counts, level, distance, active, participant, frozen) { items ->
            RecipeMatcher.matchCookingRecipe(items, recipes, level)?.entry
        }
        assertNull(error())
        assertEquals(NabeTransferIssue.Reason.MATERIALS, error(counts = mapOf(veg to 3))?.reason)
        assertNotNull(error(counts = mapOf(veg to 2, wood to 1)))
        assertEquals(NabeTransferIssue.Reason.LEVEL, error(level = 1)?.reason)
        assertEquals(NabeTransferIssue.Reason.DISTANCE, error(distance = 36.01)?.reason)
        assertNotNull(error(active = false))
        assertNotNull(error(participant = false))
        assertNotNull(error(frozen = true))
        assertTrue(state.ingredients.isEmpty())
        state.addIngredient(veg)
        assertEquals(NabeTransferIssue.Reason.BUSY, error()?.reason)
        assertFalse(state.addIngredients(listOf(veg, veg, veg, wood)))
        assertEquals(listOf(veg), state.ingredients)
        state.tick(90, 1.0) { null }
        assertTrue(state.stirWindowActive)
        assertNotNull(error())
        state.forceComplete { null }
        assertNotNull(error())
        state.reset()
        assertNull(error())
        assertTrue(state.addIngredients(listOf(veg, veg, veg, wood)))
        assertEquals(NabeTickEvent.PROGRESSING, state.tick(5, 1.0) { null })
        assertNotNull(error())
    }

    @Test fun `通常操作と一括投入は同じ距離と行動可否を使う`() {
        assertNull(NabeRecipeLogic.accessIssue(36.0, active = true, participant = true, incapacitated = false))
        assertNotNull(NabeRecipeLogic.accessIssue(36.1, active = true, participant = true, incapacitated = false))
        assertNotNull(NabeRecipeLogic.accessIssue(Double.NaN, active = true, participant = true, incapacitated = false))
        assertNotNull(NabeRecipeLogic.accessIssue(1.0, active = false, participant = true, incapacitated = false))
        assertNotNull(NabeRecipeLogic.accessIssue(1.0, active = true, participant = false, incapacitated = false))
        assertNotNull(NabeRecipeLogic.accessIssue(1.0, active = true, participant = true, incapacitated = true))
    }

    @Test fun `完成時のレシピを一度だけ回収できて闇鍋では少量の経験値を得る`() {
        val state = NabeState("pot")
        val original = ExtendedRecipeEntry(soup, 45)
        var current = original
        state.addIngredients(listOf(veg, veg, wood))
        assertTrue(state.forceComplete { current })
        current = ExtendedRecipeEntry(soup.copy(resultAmount = 64), 300)
        val dish = requireNotNull(state.takeDish())
        assertEquals(original, dish.recipe)
        assertNotEquals(current, dish.recipe)
        assertEquals(45, dish.expReward)
        assertNull(state.takeDish())

        state.addIngredients(listOf(wood))
        assertTrue(state.forceComplete { null })
        val fallback = requireNotNull(state.takeDish())
        assertNull(fallback.recipe)
        assertEquals(15, fallback.expReward)
        assertTrue(state.ingredients.isEmpty())
    }
}
