package jp.contest.winter.ui.engine

import jp.contest.winter.api.ItemId
import jp.contest.winter.api.TimePreset
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.event.ClickEvent
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class UiEngineTest {
    @Test fun signedSpaceRoundTrip() {
        for (n in (-2048..2048).toList() + listOf(Int.MIN_VALUE, Int.MAX_VALUE)) {
            val code = SpaceEncoder.encode(n)
            val actual = code.sumOf {
                val i = it.code - SPACE_START
                require(i in 0..19)
                (if (i < 10) 1L else -1L) shl (i % 10)
            }
            assertEquals(n.toLong(), actual)
        }
        assertEquals(2, SpaceEncoder.encode(511).length)
        assertEquals(0, SpaceEncoder.encode(0).length)
    }

    @Test fun shortestEncoding() {
        val distance = mutableMapOf(0 to 0)
        val queue = ArrayDeque(listOf(0))
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            for (i in 0..9) for (sign in listOf(-1, 1)) {
                val next = n + (sign shl i)
                if (next in -2048..2048 && next !in distance) {
                    distance[next] = distance.getValue(n) + 1
                    queue.add(next)
                }
            }
        }
        for (n in -1024..1024) assertEquals(distance[n], SpaceEncoder.encode(n).length, "px=$n")
    }

    @Test fun requiresLiveParticipantAndPermission() {
        for (mask in 0..15) {
            assertEquals(mask == 7, UiClickRouter.allowed(mask and 1 != 0, mask and 2 != 0,
                mask and 4 != 0, mask and 8 != 0))
        }
    }

    @Test fun checksEachIngredient() {
        val cost = mapOf(ItemId.SCRAP to 3, ItemId.FIREWOOD to 2)
        assertTrue(UiClickRouter.enough(cost, cost))
        assertFalse(UiClickRouter.enough(mapOf(ItemId.FIREWOOD to 8), cost))
        assertFalse(UiClickRouter.enough(cost + (ItemId.SCRAP to 2), cost))
    }

    @Test fun noIntermediateWrap() {
        for (px in -512..512) {
            var width = 0
            for (c in SpaceEncoder.encode(px)) {
                width += advance(c)
                assertTrue(width <= maxOf(px, 0), "送り $px の途中で $width に到達")
            }
            assertEquals(px, width)
        }
    }

    private fun advance(c: Char): Int {
        val index = c.code - SPACE_START
        return (if (index < 10) 1 else -1) shl (index % 10)
    }

    @Test fun centeredCanvasUsesRealLinesAndFitsShortScreens() {
        for (screen in screens.values) {
            val rows = screen.rows.size
            val pad = CanvasDialogBuilder.topRows(rows, 480)
            assertTrue(kotlin.math.abs(67 + 9 * pad + rows * 4.5 - 240) <= 4.5)
            val canvas = CanvasDialogBuilder.canvas(screen, emptyList(), emptyMap(), false, pad)
            assertEquals(pad, canvas.children().takeWhile { it == Component.newline() }.size)
            for (height in listOf(240,270,320,360,480,540,720)) {
                val extra = CanvasDialogBuilder.topRows(rows, height)
                assertTrue((rows + extra) * 9 + 43 + 33 <= height || extra == 0)
            }
        }
    }

    @Test fun actualCanvasHasNoWrapAndEachButtonHasOneMatchingRectangle() {
        val variants = screens.values.flatMap { screen ->
            when (screen.id) {
                "craft", "ally", "recipes", "recipes2" -> screen.buttons.filter { it.hover != null }.map { screen.withSelection(it.id) to it.label }
                "lobby" -> TimePreset.entries.map { screen.withSelection(it.name.lowercase()) to it.displayName }
                else -> listOf(screen to "")
            }
        }
        for ((screen, label) in variants) {
            val fields = when (screen.id) {
                "recipes", "recipes2" -> listOf(
                    screen.field("dish", "$label ×1"), screen.field("level", "料理 Lv.2/3 未解放"),
                    screen.field("material3", "米"), screen.field("count3", "✓1/1"),
                    screen.field("action", "鍋に入れる")
                )
                "craft", "ally" -> buildList {
                    add(screen.field("stock", "24/18"))
                    val materials = listOf("薪" to "0/2", "スクラップ" to "✓3/3", "つきたて餅" to "✓15/2")
                    materials.forEachIndexed { i, (name, count) ->
                        add(screen.field("material$i", name))
                        val key = "count$i"
                        val field = screen.field(key, count)
                        val slot = screen.slots.getValue(key)
                        val countWidth = count.fold(0) { width, c -> width + if (c == '✓') 4 else 6 }
                        assertEquals(count, field.text)
                        assertEquals(slot.x + slot.maxWidth, field.x + countWidth, "${screen.id}: $count")
                        add(field)
                    }
                }
                "lobby" -> listOf(Overlay(9, 20, "選択中  $label    参加予定 1人"),
                    Overlay(11, 20, "師走 08:00    正月 10:00    節分 無制限"))
                "result", "defeat" -> listOf(Overlay(5, 108, "MVP   Matchaan"), Overlay(6, 35, "  惜敗"),
                    Overlay(11, 108, "大囲炉裏 0/100"), Overlay(11, 20, "サクッと  1人"))
                else -> listOf(Overlay(6, 11, part = "heat_13"), Overlay(9, 20, "10.1m"),
                    Overlay(11, 108, "01:21　-23℃"))
            }
            val canvas = CanvasDialogBuilder.canvas(screen, fields, emptyMap(), false)
            var x = 0
            var y = 0
            val found = mutableListOf<UiButton>()
            for (part in canvas.children()) {
                val text = (part as TextComponent).content()
                for (c in text) {
                    when (part.font()?.value()) {
                        "ui_slices" -> {
                            assertEquals(screen.rows[y / 9][x / TILE_WIDTH], c.code)
                            assertEquals(1, x % TILE_WIDTH)
                            x += TILE_WIDTH + 1
                        }
                        "ui_space" -> x += advance(c)
                        "ui_gauge" -> x += hudParts.getValue("heat_13").single { it.first == c.code }.second + 1
                        "ui_hitbox" -> {
                            val button = screen.buttons.single { b ->
                                part.clickEvent() == ClickEvent.runCommand("/winter ui click ${screen.id} ${b.id}")
                            }
                            assertEquals(button.x + 1, x)
                            assertEquals(button.y, y)
                            assertEquals(button.glyph, c.code)
                            found.add(button)
                            x += button.w
                        }
                        else -> if (c == '\n') {
                            assertEquals(CANVAS_WIDTH + 2, x)
                            x = 0
                            y += 9
                        } else x += when {
                            // 旧 ui_text で半角空白が 1px になる場合にも行幅を保つ。
                            c == ' ' -> 1
                            c == '　' -> error("全角空白の送り幅がフォントに依存しています")
                            c == '.' || c == ':' -> 2
                            c == 't' -> 4
                            c == '✓' -> 4
                            c == '℃' -> 11
                            c == '×' -> 6
                            c.code > 127 -> 9
                            else -> 6
                        }
                    }
                    assertTrue(x <= CANVAS_WIDTH + 2, "${screen.id} で折り返し x=$x y=$y")
                }
            }
            assertEquals((screen.rows.size - 1) * 9, y)
            assertEquals(CANVAS_WIDTH + 2, x)
            assertEquals(screen.buttons, found)
            for (a in found) for (b in found) {
                if (a != b) assertTrue(a.x + a.w <= b.x || b.x + b.w <= a.x ||
                    a.y + a.h <= b.y || b.y + b.h <= a.y)
            }
        }
    }

    @Test fun hudAndDialogActions() {
        for (step in 0..20) {
            assertEquals(84, hudParts.getValue("hp_$step").sumOf { it.second })
            assertEquals(116, hudParts.getValue("heat_$step").sumOf { it.second })
        }
        assertEquals(288, hudParts.getValue("top").sumOf { it.second })
        assertEquals(276, hudParts.getValue("action").sumOf { it.second })
        assertEquals(316, hudParts.getValue("action_warm").sumOf { it.second })
        val actions = mapOf(
            "lobby" to "quick standard long gate custom start",
            "negotiate" to "food threat throw",
            "frozen_sos" to "sos0 sos1 sos2 rescue",
            "vehicle_cargo" to "prev next load withdraw deposit vehicle",
            "result" to "lobby replay visit",
            "defeat" to "lobby replay visit"
        )
        for ((id, expected) in actions) {
            assertEquals(expected.split(" "), screens.getValue(id).buttons.map { it.id })
        }
        assertEquals(3, screens.getValue("negotiate").buttons.count { it.panel != null })
    }

    @Test fun upgradeMaterialsAreVisibleAboveButtonWithoutHover() {
        val screen = screens.getValue("base")
        val upgrade = screen.buttons.single { it.id == "upgrade" }
        val cost = UiClickRouter.upgradeCost
        val empty = UiClickRouter.upgradeMaterials(emptyMap())
        for ((item, need) in cost) assertTrue("${item.displayName} 0/$need" in empty)
        val full = UiClickRouter.upgradeMaterials(cost.mapValues { 2304 })
        val field = screen.field("upgradeCost", full)
        assertEquals(full, field.text)
        assertEquals(upgrade.y, (field.row + 1) * 9)
    }

    @Test fun upgradeConsumesExactlyTheCostAndNothingWhenShort() {
        val cost = UiClickRouter.upgradeCost
        val inventory = cost.toMutableMap()
        fun pay() = UiClickRouter.payUpgrade(inventory) { id, n ->
            inventory[id] = inventory.getValue(id) - n
            true
        }
        inventory[ItemId.SCRAP] = 0
        assertFalse(pay())
        assertEquals(cost.getValue(ItemId.FIREWOOD), inventory[ItemId.FIREWOOD])
        inventory.putAll(cost)
        assertTrue(pay())
        assertTrue(inventory.values.all { it == 0 })
        assertFalse(pay())
    }

    @Test fun selectionsChangeOnlyTheTileAndItsDetailPanel() {
        val choices = mapOf(
            "recipes" to screens.getValue("recipes").buttons.filter { it.hover != null }.map { it.id },
            "recipes2" to screens.getValue("recipes2").buttons.filter { it.hover != null }.map { it.id },
            "ally" to screens.getValue("ally").buttons.filter { it.hover != null }.map { it.id },
            "craft" to screens.getValue("craft").buttons.filter { it.hover != null }.map { it.id },
            "lobby" to TimePreset.entries.map { it.name.lowercase() }
        )
        for ((id, actions) in choices) {
            val screen = screens.getValue(id)
            val variants = actions.map { action ->
                val button = screen.buttons.single { it.id == action }
                val pressed = screen.withSelection(action)
                assertSame(screen.buttons, pressed.buttons)
                assertNotEquals(screen.rows, pressed.rows)
                pressed.rows.forEachIndexed { y, row ->
                    row.forEachIndexed { x, code ->
                        if (screen.rows[y][x] != code) {
                            if (id != "lobby" && x < 2 && y in 4..19) return@forEachIndexed
                            assertTrue(y * 9 in button.y until button.y + button.h)
                            assertTrue(x * TILE_WIDTH < button.x + button.w && (x + 1) * TILE_WIDTH > button.x)
                        }
                    }
                }
                pressed.rows
            }
            assertEquals(actions.size, variants.distinct().size)
        }
    }

    @Test fun generatedLayout() {
        assertEquals(setOf("base", "craft", "cold", "ally", "custom", "lobby", "gallery", "frozen_sos",
            "negotiate", "vehicle_cargo", "result", "defeat", "recipes", "recipes2"), screens.keys)
        for (screen in screens.values) {
            assertEquals(if (screen.slots.isEmpty()) 16 else 21, screen.rows.size)
            assertTrue(screen.rows.all { it.size * TILE_WIDTH == CANVAS_WIDTH })
            assertEquals(screen.buttons.size, screen.buttons.distinctBy { it.id }.size)
            for (b in screen.buttons) {
                assertTrue(b.x >= 0 && b.x + b.w <= CANVAS_WIDTH)
                assertTrue(b.y >= 0 && b.y + b.h <= screen.rows.size * 9)
                assertEquals(b.hover == null, b.panel == null)
                b.panel?.let { assertEquals(if (screen.id == "negotiate") 1 else 4, it.distinct().size) }
            }
        }
        assertEquals(9, screens.getValue("craft").buttons.count { it.panel != null })
    }
}
