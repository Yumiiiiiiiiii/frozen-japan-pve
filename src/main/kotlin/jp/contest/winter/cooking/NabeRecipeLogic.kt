package jp.contest.winter.cooking

import jp.contest.winter.api.ItemId
import jp.contest.winter.api.RecipeEntry
import jp.contest.winter.api.SkillId
import jp.contest.winter.skill.CraftCheckResult
import jp.contest.winter.skill.CraftingLogic
import jp.contest.winter.skill.ExtendedRecipeEntry
import jp.contest.winter.skill.RecipeMatcher

internal data class NabeTransferIssue(val reason: Reason, val message: String) {
    enum class Reason(val label: String) {
        PLAYER("操作不可"), DISTANCE("鍋に近づく"), BUSY("空の鍋が必要"),
        POT("鍋から開く"), UNAVAILABLE("利用不可"), CONFLICT("レシピが競合"),
        LEVEL("Lv不足"), MATERIALS("素材不足")
    }
}

internal object NabeRecipeLogic {
    fun accessIssue(distanceSquared: Double, active: Boolean, participant: Boolean, incapacitated: Boolean): NabeTransferIssue? {
        if (!active || !participant || incapacitated)
            return NabeTransferIssue(NabeTransferIssue.Reason.PLAYER, "試合中の行動可能な参加者のみ大鍋を使えます")
        if (distanceSquared !in 0.0..36.0)
            return NabeTransferIssue(NabeTransferIssue.Reason.DISTANCE, "大鍋から6ブロック以内に近づいてください")
        return null
    }

    fun opensBook(state: NabeState, sneaking: Boolean, emptyHand: Boolean): Boolean =
        sneaking || (emptyHand && state.ingredients.isEmpty() && !state.completed && !state.stirWindowActive)

    fun ingredientLines(slots: List<ItemId>): String {
        if (slots.isEmpty()) return "具材 0/${NabeState.MAX_SLOTS}"
        return slots.groupingBy { it }.eachCount().entries.chunked(2).joinToString("\n") { row ->
            row.joinToString("・") { (item, n) -> item.displayName + if (n > 1) "×$n" else "" }
        }
    }

    fun prediction(slots: List<ItemId>, recipes: List<ExtendedRecipeEntry>, level: Int): String {
        if (slots.isEmpty()) return ""
        val match = RecipeMatcher.matchCookingRecipe(slots, recipes, level)
        val counts = slots.groupingBy { it }.eachCount()
        val locked = if (match == null) recipes.asSequence().map { it.entry }
            .filter { it.requiredSkill == SkillId.COOKING && it.ingredients == counts }
            .minByOrNull { it.requiredLevel } else null
        val status = when {
            match != null -> "→ ${match.entry.resultItem.displayName}"
            locked != null -> "${locked.resultItem.displayName}は料理Lv.${locked.requiredLevel}で解放\n→ 闇鍋"
            else -> "→ 闇鍋（組み合わせなし）"
        }
        // 既に入れた分を取り出さずに作れる、残り個数が最少の一品だけを案内する。
        val next = recipes.asSequence().map { it.entry }.filter { r ->
            r.requiredSkill == SkillId.COOKING && r.requiredLevel <= level &&
                r.ingredients.values.sum() in (slots.size + 1)..NabeState.MAX_SLOTS &&
                counts.all { (item, n) -> (r.ingredients[item] ?: 0) >= n }
        }.minByOrNull { it.ingredients.values.sum() } ?: return status
        val missing = next.ingredients.mapNotNull { (item, n) ->
            val rest = n - (counts[item] ?: 0)
            if (rest > 0) "${item.displayName}×$rest" else null
        }.joinToString("・")
        return "$status\nあと $missing で ${next.resultItem.displayName}"
    }

    fun transferIssue(
        state: NabeState, recipe: RecipeEntry, counts: Map<ItemId, Int>, level: Int,
        distanceSquared: Double, active: Boolean, participant: Boolean, frozen: Boolean,
        resolve: (List<ItemId>) -> RecipeEntry?
    ): NabeTransferIssue? {
        accessIssue(distanceSquared, active, participant, frozen)?.let { return it }
        if (state.completed || state.ingredients.isNotEmpty() || state.progress > 0.0 || state.stirWindowActive)
            return NabeTransferIssue(NabeTransferIssue.Reason.BUSY, "空の大鍋を使ってください")
        return recipeIssue(recipe, counts, level, resolve)
    }

    fun recipeIssue(
        recipe: RecipeEntry, counts: Map<ItemId, Int>, level: Int, resolve: (List<ItemId>) -> RecipeEntry?
    ): NabeTransferIssue? {
        if (recipe.requiredSkill != SkillId.COOKING || recipe.ingredients.isEmpty() ||
            recipe.ingredients.values.any { it !in 1..NabeState.MAX_SLOTS } ||
            recipe.ingredients.values.sumOf { it.toLong() } > NabeState.MAX_SLOTS)
            return NabeTransferIssue(NabeTransferIssue.Reason.UNAVAILABLE, "このレシピは大鍋で作れません")
        craftIssue(recipe, counts, level)?.let { return it }
        val items = recipe.ingredients.flatMap { (item, n) -> List(n) { item } }
        return if (resolve(items) == recipe) null
        else NabeTransferIssue(NabeTransferIssue.Reason.CONFLICT, "同じ材料の別のレシピが優先されています")
    }

    fun craftIssue(recipe: RecipeEntry, counts: Map<ItemId, Int>, level: Int): NabeTransferIssue? {
        return when (CraftingLogic.checkCraft(level, counts, recipe)) {
            CraftCheckResult.INSUFFICIENT_LEVEL ->
                NabeTransferIssue(NabeTransferIssue.Reason.LEVEL, "料理Lv.${recipe.requiredLevel} が必要です（現在 Lv.$level）")
            CraftCheckResult.MISSING_INGREDIENTS ->
                NabeTransferIssue(NabeTransferIssue.Reason.MATERIALS, "必要素材が不足しています")
            CraftCheckResult.OK -> null
        }
    }
}
