package jp.contest.winter.skill

import jp.contest.winter.api.ItemId
import jp.contest.winter.api.RecipeEntry
import jp.contest.winter.api.SkillId
import jp.contest.winter.cooking.NabeState

internal object RecipeConfig {
    private val fieldsUsed = setOf("id", "result-item", "result-amount", "required-level", "exp-reward", "ingredients", "description")

    fun read(section: Any?, skill: SkillId, warn: (String) -> Unit): List<ExtendedRecipeEntry> {
        if (section == null) return emptyList()
        if (section !is List<*>) {
            warn("${skill.displayName}レシピはリストで指定してください。")
            return emptyList()
        }
        val usedIds = mutableSetOf<String>()
        return section.mapIndexedNotNull { index, raw ->
            val fields = raw as? Map<*, *>
            val id = (fields?.get("id") as? String)?.trim()?.takeIf(String::isNotEmpty)
            val label = id ?: "${skill.displayName} #${index + 1}"
            val result = itemId(fields?.get("result-item"))
            if (id == null || result == null || fields == null) {
                warn("レシピ「$label」をスキップしました。ID または完成品が不正です（${fields?.get("result-item")}）。")
                return@mapIndexedNotNull null
            }

            val amount = fields.readInt("result-amount", default = 1, allowed = 1..64)
            val level = fields.readInt("required-level", default = 1, allowed = 1..Int.MAX_VALUE)
            val exp = fields.readInt("exp-reward", default = 20, allowed = 0..Int.MAX_VALUE)
            if (amount == null || level == null || exp == null) {
                warn("レシピ「$label」をスキップしました。完成数、必要レベル、経験値のいずれかが不正です。")
                return@mapIndexedNotNull null
            }

            val ingredients = readIngredients(fields["ingredients"], skill)
            if (ingredients == null) {
                warn("レシピ「$label」をスキップしました。材料名または個数が不正です（${fields["ingredients"]}）。")
                return@mapIndexedNotNull null
            }
            (fields.keys - fieldsUsed).forEach { warn("レシピ「$label」の不明な設定 $it を無視しました。") }
            val description = fields["description"]
            if (description != null && description !is String) warn("レシピ「$label」の説明が不正なため無視しました。")
            if (!usedIds.add(id.lowercase())) {
                warn("レシピ「$label」をスキップしました。ID が重複しています。")
                return@mapIndexedNotNull null
            }
            ExtendedRecipeEntry(
                RecipeEntry(id, result, amount, skill, level, ingredients, (description as? String).orEmpty()), exp
            )
        }
    }

    private fun readIngredients(raw: Any?, skill: SkillId): Map<ItemId, Int>? {
        if (raw !is Map<*, *> || raw.isEmpty()) return null
        val ingredients = linkedMapOf<ItemId, Int>()
        for ((key, value) in raw) {
            val item = itemId(key) ?: return null
            val count = (value as? Number)?.toString()?.toIntOrNull()?.takeIf { it > 0 } ?: return null
            if (item in ingredients || (skill == SkillId.COOKING && !NabeIngredients.accepts(item))) return null
            ingredients[item] = count
        }
        if (skill == SkillId.COOKING && ingredients.values.sumOf { it.toLong() } > NabeState.MAX_SLOTS) return null
        return ingredients
    }

    private fun itemId(raw: Any?): ItemId? = (raw as? String)?.trim()?.lowercase()?.let(ItemId::fromKey)

    private fun Map<*, *>.readInt(key: String, default: Int, allowed: IntRange): Int? =
        if (key !in this) default else (get(key) as? Number)?.toString()?.toIntOrNull()?.takeIf { it in allowed }
}
