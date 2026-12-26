package jp.contest.winter.ui.engine

import com.google.gson.JsonParser
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.RecipeEntry
import jp.contest.winter.api.SkillId
import jp.contest.winter.cooking.NabeTransferIssue
import jp.contest.winter.skill.RecipeConfig
import jp.contest.winter.ui.hud.HudLayout
import org.bukkit.configuration.file.YamlConfiguration
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.File

class RecipeBookTest {
    private val recipes = run {
        val stream = requireNotNull(javaClass.classLoader.getResourceAsStream("config/recipes.yml"))
        val yaml = stream.reader(Charsets.UTF_8).use { YamlConfiguration.loadConfiguration(it) }
        RecipeConfig.read(yaml.get("cooking-recipes"), SkillId.COOKING) { error(it) }.map { it.entry }
    }

    @Test fun bundledRecipesMatchBothGeneratedPagesAndHoverText() {
        val js = File("ui-src/hub.js").readText().replace("\r\n", "\n")
        val table = js.substringAfter("const recipeInfo=").substringBefore("\nconst book=")
        val rows = JsonParser.parseString(table).asJsonArray.map { it.asJsonArray }
        assertEquals(17, recipes.size)
        assertEquals(recipes.size, rows.size)
        val tiles = RecipeBook.pages.flatMapIndexed { index, page ->
            val screen = screens.getValue(page)
            val choices = screen.buttons.filter { it.hover != null }
            assertTrue(choices.size in 1..9)
            assertEquals(rows.filter { it[0].asInt == index + 1 }.map { it[1].asString }, choices.map { it.hover })
            assertTrue(screen.buttons.map { it.id }.containsAll(RecipeBook.pages + listOf("close", "craft", "execute", "details")))
            assertTrue(choices.all { "badge_${it.hover}" in screen.slots })
            choices
        }
        assertEquals(recipes.map { it.id }.sorted(), tiles.mapNotNull { it.hover }.sorted())
        for (recipe in recipes) {
            val row = rows.single { it[1].asString == recipe.id }
            val tile = tiles.single { it.hover == recipe.id }
            assertEquals("pick_${recipe.id}", tile.id)
            assertEquals(recipe.resultItem.displayName, tile.label)
            assertEquals(tile.label, row[2].asString)
            assertEquals(recipe.requiredLevel, row[3].asInt)
            assertEquals(recipe.resultAmount, row[4].asInt)
            val fixedLines = row[5].asString.split('|')
            assertEquals(recipe.description, fixedLines.joinToString(""))
            assertTrue(fixedLines.size in 1..4, recipe.id)
            assertEquals(recipe.ingredients.mapKeys { it.key.displayName },
                row[6].asJsonObject.entrySet().associate { it.key to it.value.asInt })
            val screen = screens.getValue(requireNotNull(RecipeBook.pageFor(recipe.id)))
            val fields = RecipeBook.fields(screen, tile.label, recipe, recipe.ingredients, 3, false, null)
            assertTrue(fields.any { it.text == "料理Lv.${recipe.requiredLevel}で解放 ✓" })
            assertTrue(fields.any { it.text == "${tile.label} ×${recipe.resultAmount}" })
            val effectRows = (0..3).map { screen.slots.getValue("effect$it").y / 9 }
            val effect = fields.filter { it.row in effectRows && it.x < 150 }.map { it.text }
            assertEquals(fixedLines, effect, recipe.id)
            fixedLines.forEachIndexed { index, line ->
                assertTrue(HudLayout.estimateTextWidthPx(line) <= screen.slots.getValue("effect$index").maxWidth, line)
            }
            assertTrue(fields.all { it.row in 0..20 })
        }
        assertNull(RecipeBook.pageFor("custom"))
    }

    @Test fun customizedAmmoUsesLiveCostsAndPersonalLevelOnlyForDirectCraft() {
        val recipe = recipes.single { it.resultItem == ItemId.FRESH_MOCHI }.copy(
            requiredLevel = 3, ingredients = mapOf(ItemId.BEAR_MEAT to 2), description = "特製の弾", resultAmount = 4
        )
        val screen = screens.getValue(requireNotNull(RecipeBook.pageFor(recipe.id)))
        assertTrue(RecipeBook.usesDirectCraft(recipe, fromPot = false))
        assertFalse(RecipeBook.usesDirectCraft(recipe, fromPot = true))
        val issue = RecipeBook.tileIssue(recipe, emptyMap(), 1, true) { error("直接クラフトでは鍋の照合は不要") }
        val direct = RecipeBook.fields(screen, "つきたて餅", recipe, emptyMap(), 1, true, issue).map { it.text }
        assertTrue(direct.containsAll(listOf("つきたて餅 ×4", "特製の弾", "冬熊",
            "熊肉", "0/2", "Lv不足", "料理Lv.3で解放（現Lv.1）")))
        val pot = RecipeBook.fields(screen, "つきたて餅", recipe, recipe.ingredients, 3, false, null).map { it.text }
        assertTrue(pot.containsAll(listOf("鍋に入れる", "料理Lv.3で解放 ✓", "2/2")))
    }

    @Test fun fourIngredientsFitWithoutChangingCraftOrAlly() {
        val recipe = recipes.single { it.resultItem == ItemId.YOSENABE }
        val screen = screens.getValue(requireNotNull(RecipeBook.pageFor(recipe.id)))
        val counts = recipe.ingredients - ItemId.RICE
        val fields = RecipeBook.fields(screen, "寄せ鍋", recipe, counts, 2, false, RecipeBook.potRequired)
        assertEquals(4, recipe.ingredients.size)
        recipe.ingredients.keys.forEachIndexed { i, item ->
            val row = screen.slots.getValue("material$i").y / 9
            assertTrue(fields.any { it.row == row && it.text == item.displayName })
            val expected = if (item == ItemId.RICE) "0/1" else "1/1"
            assertTrue(fields.any { it.row == row && it.text == expected })
            val source = if (item == ItemId.WILD_MUSHROOM) "裏山伐採" else "野盗"
            assertTrue(fields.any { it.row == row && it.text == source })
        }
        assertTrue(fields.any { it.text == "料理Lv.3で解放（現Lv.2）" })
        assertTrue(fields.any { it.text == "鍋から開く" })
        assertTrue(RecipeBook.actionTooltip(false, RecipeBook.potRequired).contains(RecipeBook.POT_HELP))
        assertTrue(RecipeBook.fields(screen, "寄せ鍋", null, counts, 3, false, RecipeBook.unavailable)
            .any { it.text == "利用不可" })
        for (id in listOf("craft", "ally")) {
            val original = screens.getValue(id)
            assertFalse("material3" in original.slots)
            assertEquals(7, original.materialFields(recipe.ingredients, counts).size)
        }
    }

    @Test fun tileMarksAndExecuteReasonsUseSharedRecipeChecks() {
        val recipe = recipes.single { it.resultItem == ItemId.YOSENABE }
        val screen = screens.getValue(requireNotNull(RecipeBook.pageFor(recipe.id)))
        fun check(level: Int, counts: Map<ItemId, Int>, matched: RecipeEntry? = recipe) =
            RecipeBook.tileIssue(recipe, counts, level, false) { matched }
        val ready = check(3, recipe.ingredients)
        assertNull(ready)
        assertEquals(RecipeBook.READY_MARK, RecipeBook.tileMark(screen, recipe.id, ready)?.text)
        val locked = check(2, emptyMap())
        assertEquals(NabeTransferIssue.Reason.LEVEL, locked?.reason)
        assertEquals(RecipeBook.LOCKED_MARK, RecipeBook.tileMark(screen, recipe.id, locked)?.text)
        val missing = check(3, emptyMap())
        assertEquals(NabeTransferIssue.Reason.MATERIALS, missing?.reason)
        assertNull(RecipeBook.tileMark(screen, recipe.id, missing))
        assertTrue(RecipeBook.fields(screen, "寄せ鍋", recipe, emptyMap(), 3, false, missing)
            .any { it.text == "素材不足" })
        assertTrue(RecipeBook.actionTooltip(false, missing).contains("必要素材が不足"))
        val conflict = check(3, recipe.ingredients, recipe.copy(id = "別レシピ"))
        assertEquals(NabeTransferIssue.Reason.CONFLICT, conflict?.reason)
        assertNull(RecipeBook.tileMark(screen, recipe.id, conflict))
    }

    @Test fun sourcesStayWithTheirIngredientAndTooltipKeepsTheFullCount() {
        val recipe = recipes.single { it.resultItem == ItemId.OZONI }
        val screen = screens.getValue("recipes2")
        val counts = mapOf(ItemId.FRESH_MOCHI to 1024)
        val fields = RecipeBook.fields(screen, "お雑煮", recipe, counts, 2, false, null)
        assertTrue(fields.any { it.text == "99+/1" })
        assertTrue(fields.any { it.text == "臼・大鍋" })
        val tip = RecipeBook.tooltip(recipe, counts, null)
        assertTrue(tip.contains("つきたて餅 1024/1　餅つき臼・大鍋"))
        assertTrue(tip.contains("山きのこ 0/1　裏山での原木採取・冬熊"))
    }

    @Test fun descriptionsKeepWordsAndNumberUnitsTogether() {
        val examples = mapOf(
            ItemId.KINOKO_JIRU to listOf("暗視120秒"),
            ItemId.KUMA_NABE to listOf("攻撃力上昇90秒", "くしゃみ解除"),
            ItemId.YOSENABE to listOf("8ブロック", "体温+60", "耐寒+16℃"),
            ItemId.ZUNDA_MOCHI to listOf("ずんだエリア")
        )
        for ((item, words) in examples) {
            val entry = recipes.single { it.resultItem == item }
            val lines = RecipeDescription.lines(entry.description, 120)
            assertTrue(words.all { word -> lines.any { word in it } }, entry.id)
            assertTrue(RecipeBook.tooltip(entry, emptyMap(), null, selected = true)
                .contains(lines.joinToString("\n")))
        }
        val custom = "暗視120秒・くしゃみ解除・オフハンド所持。耐寒+5℃。"
        val lines = RecipeDescription.lines(custom, 120)
        assertEquals(custom, lines.joinToString(""))
        assertTrue(listOf("120秒", "くしゃみ", "オフハンド", "5℃").all { word -> lines.any { word in it } })
    }

    @Test fun blockedActionChangesOnlyTheExecuteButtonBackground() {
        for (page in RecipeBook.pages) {
            val screen = screens.getValue(page)
            val selected = screen.withSelection(screen.buttons.first { it.hover != null }.id)
            val blocked = selected.withSelection("execute_blocked")
            val action = screen.buttons.single { it.id == "execute" }
            assertSame(selected.buttons, blocked.buttons)
            assertNotEquals(selected.rows, blocked.rows)
            blocked.rows.forEachIndexed { y, row ->
                row.forEachIndexed { x, code ->
                    if (code != selected.rows[y][x]) {
                        assertTrue(y * 9 in action.y until action.y + action.h)
                        assertTrue(x * TILE_WIDTH < action.x + action.w && (x + 1) * TILE_WIDTH > action.x)
                    }
                }
            }
        }
    }
}
