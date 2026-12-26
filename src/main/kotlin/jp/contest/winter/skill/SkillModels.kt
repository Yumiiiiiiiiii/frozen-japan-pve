package jp.contest.winter.skill

import jp.contest.winter.api.ItemId
import jp.contest.winter.api.RecipeEntry
import jp.contest.winter.api.SkillId
import jp.contest.winter.api.SkillProgress

/**
 * EXP 報酬付きの拡張レシピエントリ（api/RecipeEntry を変更せずに保持）。
 */
data class ExtendedRecipeEntry(
    val entry: RecipeEntry,
    val expReward: Int
)

/**
 * クラフト事前チェック結果。
 */
enum class CraftCheckResult {
    OK,
    INSUFFICIENT_LEVEL,
    MISSING_INGREDIENTS
}

/**
 * スキルレベル・経験値の純粋計算ロジック（単体テスト対象）。
 */
object SkillExpLogic {
    fun nextLevelExp(level: Int): Int = level.coerceAtLeast(1) * 100

    /**
     * 現在の進捗に [amount] のEXPを加算し、(更新後の進捗, 上昇レベル数) を返す。
     */
    fun addExp(current: SkillProgress, amount: Int): Pair<SkillProgress, Int> {
        val safeAmount = amount.coerceAtLeast(0)
        var level = current.level.coerceAtLeast(1)
        var exp = current.currentExp.coerceAtLeast(0).toLong() + safeAmount
        var next = nextLevelExp(level)
        var gainedLevels = 0

        while (exp >= next) {
            exp -= next
            level += 1
            next = nextLevelExp(level)
            gainedLevels += 1
        }

        return SkillProgress(
            skillId = current.skillId,
            level = level,
            currentExp = exp.toInt(),
            nextLevelExp = next
        ) to gainedLevels
    }

    fun defaultProgress(skillId: SkillId): SkillProgress = SkillProgress(
        skillId = skillId,
        level = 1,
        currentExp = 0,
        nextLevelExp = nextLevelExp(1)
    )
}

/**
 * 鍋調理レシピの順序不同マルチセット一致判定（単体テスト対象）。
 */
object RecipeMatcher {
    /**
     * 投入された食材リスト [slots] に完全一致（順序不同）し、かつ必要料理Lvを満たす料理レシピを返す。
     * 一致しない場合やレベル不足の場合は null（呼び出し側で「温かい闇鍋」へフォールバック）。
     */
    fun matchCookingRecipe(
        slots: List<ItemId>,
        recipes: List<ExtendedRecipeEntry>,
        availableCookingLevel: Int = Int.MAX_VALUE
    ): ExtendedRecipeEntry? {
        if (slots.isEmpty()) return null
        val counts = slots.groupingBy { it }.eachCount()
        return recipes.firstOrNull { ext ->
            ext.entry.requiredSkill == SkillId.COOKING &&
                ext.entry.requiredLevel <= availableCookingLevel &&
                ext.entry.ingredients == counts
        }
    }

    /**
     * 既存設定ファイルから読み込んだレシピ一覧に、JAR同梱の標準レシピのうち未定義のものを補完する。
     * 既存レシピの設定（必要レベル・素材等）は優先して維持する。
     */
    fun mergeMissingDefaultRecipes(
        loaded: List<ExtendedRecipeEntry>,
        defaults: List<ExtendedRecipeEntry>
    ): Pair<List<ExtendedRecipeEntry>, List<String>> {
        val merged = loaded.toMutableList()
        val existingKeys = loaded.map { it.entry.requiredSkill to it.entry.id.lowercase() }.toMutableSet()
        val addedIds = mutableListOf<String>()

        for (def in defaults) {
            val key = def.entry.requiredSkill to def.entry.id.lowercase()
            if (existingKeys.add(key)) {
                merged.add(def)
                addedIds.add(def.entry.id)
            }
        }
        return merged to addedIds
    }
}

/**
 * 技術クラフトの条件判定・素材消費シミュレーション（単体テスト対象）。
 */
object CraftingLogic {
    fun checkCraft(
        playerLevel: Int,
        inventoryCounts: Map<ItemId, Int>,
        recipe: RecipeEntry
    ): CraftCheckResult {
        if (playerLevel < recipe.requiredLevel) {
            return CraftCheckResult.INSUFFICIENT_LEVEL
        }
        val hasAll = recipe.ingredients.all { (itemId, required) ->
            (inventoryCounts[itemId] ?: 0) >= required
        }
        return if (hasAll) CraftCheckResult.OK else CraftCheckResult.MISSING_INGREDIENTS
    }

    /**
     * 所持数マップからレシピ素材を消費した新しいマップを返す。不足時は null。
     */
    fun consumeFromCounts(
        inventoryCounts: Map<ItemId, Int>,
        recipe: RecipeEntry
    ): Map<ItemId, Int>? {
        val result = inventoryCounts.toMutableMap()
        for ((itemId, required) in recipe.ingredients) {
            val have = result[itemId] ?: 0
            if (have < required) return null
            val remaining = have - required
            if (remaining <= 0) {
                result.remove(itemId)
            } else {
                result[itemId] = remaining
            }
        }
        return result
    }
}
