import json
import unittest
from unittest.mock import patch

from build_pack_and_kt import ACTION_CODES, DIALOG_CODES, reserve_existing

from recipe_output import merge_recipe_output, recipe_description_code, recipe_texture


class RecipeOutputTest(unittest.TestCase):
    def test_only_recipe_definitions_are_replaced(self):
        first = '    UiScreen("recipes", old_first\n    )),\n'
        second = '    UiScreen("recipes2", old_second\n    )),\n'
        craft = '    UiScreen("craft", craft_rows\n    )),\n'
        hud = 'internal val hudParts = mapOf(\n    "heat_0" to listOf(32 to 70),\n)\n'
        craft_selection = '    "craft_pick_tonjiru" to mapOf(2 to 30),\n'
        old_selection = '    "recipes_pick_tonjiru" to mapOf(2 to 31),\n'
        old = (
            "internal val screens = listOf(\n" + craft + first + second + ").associateBy { it.id }\n"
            + hud + "internal val selectedSlices = mapOf(\n" + craft_selection + old_selection + ")\n"
        )
        screen_code = (first + second).replace("old_", "new_")
        selection_code = old_selection.replace("31", "33")
        descriptions = recipe_description_code({"暗視120秒・即時解凍": ["暗視120秒・", "即時解凍"]})
        updated = merge_recipe_output(old, screen_code, selection_code, descriptions)
        self.assertIn(craft + screen_code, updated)
        self.assertIn(hud + descriptions, updated)
        self.assertIn(craft_selection, updated)
        self.assertNotIn(old_selection, updated)
        self.assertEqual(updated, merge_recipe_output(updated, screen_code, selection_code, descriptions))

    def test_recipe_allocation_keeps_actionbar_codes_reserved(self):
        def glyph(file, code):
            return {"file": file, "chars": [chr(code)]}

        fonts = {"slices": [], "hitbox": []}
        sources = [
            [glyph("hud.png", 0xed00)],
            [glyph("actionbar.png", 0xeca1), glyph("warmer.png", 0xf804)],
            [glyph("recipes_45_75.png", 0xeca1), glyph("recipes2_0_0.png", 0xeca2)],
            [glyph("hit_18_27.png", 0xe901)],
        ]
        with patch("pathlib.Path.read_text", side_effect=[json.dumps({"providers": s}) for s in sources]):
            existing, reserved = reserve_existing(fonts)
        self.assertNotIn("recipes_45_75.png", existing)
        self.assertEqual(existing["recipes2_0_0.png"], 0xeca2)
        self.assertEqual(fonts["slices"], [sources[2][1]])
        self.assertEqual(fonts["hitbox"], sources[3])
        self.assertTrue({0xeca1, 0xed00, 0xf804} <= reserved)
        self.assertTrue(set(ACTION_CODES).isdisjoint(DIALOG_CODES))

    def test_recipe_texture_scope(self):
        self.assertTrue(recipe_texture("winter:ui/generated/selected_recipes2_execute_blocked_70.png"))
        self.assertTrue(recipe_texture("winter:ui/generated/panel_book_tonjiru_0.png"))
        self.assertFalse(recipe_texture("winter:ui/generated/panel_tonjiru_0.png"))
        self.assertFalse(recipe_texture("winter:ui/generated/craft_0_0.png"))
        self.assertFalse(recipe_texture("winter:ui/generated/hud_celsius_0.png"))
