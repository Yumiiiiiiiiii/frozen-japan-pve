package jp.contest.winter.ui.engine

import jp.contest.winter.api.ItemCategory
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.RecipeEntry
import jp.contest.winter.cooking.NabeRecipeLogic
import jp.contest.winter.cooking.NabeTransferIssue
import jp.contest.winter.ui.hud.HudLayout

internal fun UiScreen.materialFields(cost: Map<ItemId, Int>, counts: Map<ItemId, Int>) = buildList {
    cost.entries.forEachIndexed { i, (item, need) ->
        if ("material$i" !in slots) return@forEachIndexed
        val have = counts[item] ?: 0
        val ok = have >= need
        val check = if (ok) "✓" else ""
        add(field("material$i", item.displayName))
        add(field("count$i", "$check$have/$need", if (ok) 0x238452 else 0xC04021))
    }
    if ("stock" in slots) add(field("stock", "${counts[ItemId.FIREWOOD] ?: 0}/${counts[ItemId.SCRAP] ?: 0}"))
}

internal object RecipeBook {
    val pages = listOf("recipes", "recipes2")
    const val POT_HELP = "大鍋をスニーク＋右クリック"
    val unavailable = NabeTransferIssue(NabeTransferIssue.Reason.UNAVAILABLE, "このレシピは利用できません")
    val potRequired = NabeTransferIssue(NabeTransferIssue.Reason.POT, POT_HELP)
    val participantRequired =
        NabeTransferIssue(NabeTransferIssue.Reason.PLAYER, "試合中の氷漬けでない参加者のみ作成できます")
    internal const val READY_MARK = "\uE814"
    internal const val LOCKED_MARK = "\uE815"

    fun pageFor(id: String): String? = pages.firstOrNull { page ->
        screens.getValue(page).buttons.any { it.hover == id }
    }

    private data class Source(val short: String, val detail: String)

    private val sources = mapOf(
        ItemId.SNOW_VEGETABLE to Source("野盗", "野盗・おみくじ"),
        ItemId.FIREWOOD to Source("原木採取", "原木採取・野盗・福袋"),
        ItemId.SCRAP to Source("野盗", "野盗・おみくじ"),
        ItemId.RIVER_FISH to Source("野盗", "野盗・福袋"),
        ItemId.RICE to Source("野盗", "野盗・福袋"),
        ItemId.WILD_MUSHROOM to Source("裏山伐採", "裏山での原木採取・冬熊・福袋"),
        ItemId.BEAR_MEAT to Source("冬熊", "裏山の冬熊・福袋"),
        ItemId.FRESH_MOCHI to Source("臼・大鍋", "餅つき臼・大鍋・野盗・福袋")
    )

    fun usesDirectCraft(recipe: RecipeEntry?, fromPot: Boolean): Boolean =
        !fromPot && recipe?.resultItem?.category == ItemCategory.AMMO

    fun tileIssue(
        recipe: RecipeEntry?, counts: Map<ItemId, Int>, level: Int, direct: Boolean,
        resolve: (List<ItemId>) -> RecipeEntry?
    ): NabeTransferIssue? {
        if (recipe == null) return unavailable
        return if (direct) NabeRecipeLogic.craftIssue(recipe, counts, level)
        else NabeRecipeLogic.recipeIssue(recipe, counts, level, resolve)
    }

    fun tileMark(screen: UiScreen, id: String, issue: NabeTransferIssue?): Overlay? = when (issue?.reason) {
        null -> screen.field("badge_$id", READY_MARK, 0x237452)
        NabeTransferIssue.Reason.LEVEL -> screen.field("badge_$id", LOCKED_MARK, 0x545E65)
        else -> null
    }

    fun tooltip(recipe: RecipeEntry, counts: Map<ItemId, Int>, issue: NabeTransferIssue?,
                selected: Boolean = false): String = buildString {
        appendLine("${recipe.resultItem.displayName} ×${recipe.resultAmount}　料理 Lv.${recipe.requiredLevel}")
        appendLine(issue?.message ?: "作れる")
        val lines = if (selected) recipeDescriptionLines[recipe.description] else null
        appendLine(lines?.joinToString("\n") ?: recipe.description)
        for ((item, n) in recipe.ingredients) {
            append("${item.displayName} ${counts[item] ?: 0}/$n")
            sources[item]?.let { append("　${it.detail}") }
            appendLine()
        }
    }.trimEnd()

    fun actionTooltip(direct: Boolean, issue: NabeTransferIssue?): String {
        val action = if (direct) "弾を作る" else "鍋に入れる"
        val hint = issue?.message ?: if (direct) "自分の料理レベルで弾を作ります"
        else "チームの料理レベルで、空の大鍋に材料をまとめて入れます"
        return "$action\n$hint"
    }

    fun fields(
        screen: UiScreen, label: String, recipe: RecipeEntry?, counts: Map<ItemId, Int>,
        level: Int, direct: Boolean, issue: NabeTransferIssue?
    ): List<Overlay> = buildList {
        add(screen.field("action", issue?.reason?.label ?: if (direct) "弾を作る" else "鍋に入れる",
            if (issue == null) 0xFFFFFF else 0x354044))
        if (recipe == null) {
            add(screen.field("dish", label))
            add(screen.field("level", "利用不可", 0xC04021))
            add(screen.field("effect0", "全一覧で設定を確認"))
            return@buildList
        }
        add(screen.field("dish", "${recipe.resultItem.displayName} ×${recipe.resultAmount}"))
        val ok = level >= recipe.requiredLevel
        val status = "料理Lv.${recipe.requiredLevel}で解放" + if (ok) " ✓" else "（現Lv.$level）"
        val levelText = status.takeIf { HudLayout.estimateTextWidthPx(it) <= screen.slots.getValue("level").maxWidth }
            ?: "必要Lv.${recipe.requiredLevel}"
        add(screen.field("level", levelText, if (ok) 0x238452 else 0xA34027))
        val effectWidth = screen.slots.getValue("effect0").maxWidth
        RecipeDescription.lines(recipe.description, effectWidth).forEachIndexed { i, line ->
            add(screen.field("effect$i", line))
        }
        recipe.ingredients.entries.forEachIndexed { i, (item, need) ->
            val have = counts[item] ?: 0
            val count = if (have > 99) "99+" else have.toString()
            add(screen.field("material$i", item.displayName))
            sources[item]?.let { add(screen.field("source$i", it.short, 0x295572)) }
            add(screen.field("count$i", "$count/$need", if (have >= need) 0x238452 else 0xC04021))
        }
    }
}
