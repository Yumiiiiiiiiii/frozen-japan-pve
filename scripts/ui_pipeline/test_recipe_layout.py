import unittest

from validate_ui import validate_recipe_slots


class RecipeLayoutTest(unittest.TestCase):
    def setUp(self):
        def rect(name, x, y, width, height=9, gap=0):
            return dict(id=name, x=x, y=y, width=width, height=height, gap=gap)

        slots = [rect("dish", 23, 45, 120), rect("level", 23, 81, 120), rect("action", 164, 162, 54)]
        for i in range(4):
            y = 144 + i * 9
            slots.extend([
                rect(f"effect{i}", 23, 90 + i * 9, 120),
                rect(f"material{i}", 23, y, 45),
                rect(f"source{i}", 72, y, 36),
                rect(f"count{i}", 112, y, 31),
            ])
        slots.extend(rect(f"badge_{i}", 161 + (i % 3) * 40, 45 + (i // 3) * 36, 10) for i in range(8))
        self.layout = dict(slots=slots, obstacles=[
            rect("タブ帯", 0, 0, 300, 27, 4),
            rect("左見出し", 23, 32, 120, gap=4),
            rect("右見出し", 160, 32, 116, gap=4),
            rect("料理の挿絵", 23, 58, 120, 19, 4),
            rect("素材の罫線", 23, 130, 120, 1, 4),
            rect("素材の見出し", 23, 135, 120),
            rect("タイルのアイコン", 172, 49, 19, 19),
        ])

    def test_four_materials_and_long_description_fit(self):
        validate_recipe_slots(self.layout)

    def test_text_cannot_touch_art_or_rule(self):
        for label in ("料理の挿絵", "素材の罫線"):
            obstacle = next(r for r in self.layout["obstacles"] if r["id"] == label)
            obstacle["y"] -= 1
            with self.subTest(label=label), self.assertRaisesRegex(AssertionError, label):
                validate_recipe_slots(self.layout)
            obstacle["y"] += 1

    def test_material_columns_cannot_overlap(self):
        source = next(r for r in self.layout["slots"] if r["id"] == "source0")
        source["x"] = 67
        with self.assertRaisesRegex(AssertionError, "material0.*source0"):
            validate_recipe_slots(self.layout)

    def test_badge_cannot_overlap_tile_icon(self):
        badge = next(r for r in self.layout["slots"] if r["id"] == "badge_0")
        badge["x"] += 3
        with self.assertRaisesRegex(AssertionError, "badge_0.*タイルのアイコン"):
            validate_recipe_slots(self.layout)
