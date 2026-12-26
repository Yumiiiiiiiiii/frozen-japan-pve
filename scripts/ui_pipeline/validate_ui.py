from itertools import combinations
import json
import re
from PIL import Image
from build_pack_and_kt import PACK, KT, PREVIEW, ROOT, strip_at, SCALE, TILE, COLUMNS
from build_pack_and_kt import ACTION_CODES, ACTION_EXTRAS, DIALOG_CODES
from actionbar import ACTIONBAR_PREVIEW, ACTIONBAR_Y_SHIFT, TEXT_GROUPS, uses_actionbar


def validate_recipe_slots(layout):
    slots = [dict(slot, height=9) for slot in layout["slots"]]
    by_name = {slot["id"]: slot for slot in slots}
    assert len(by_name) == len(slots), "レシピ帳に重複する文字欄があります"
    required = {"dish", "level", "action"}
    required.update(f"{prefix}{i}" for prefix in ("effect", "material", "source", "count") for i in range(4))
    assert required <= by_name.keys(), required - by_name.keys()
    assert 8 <= sum(name.startswith("badge_") for name in by_name) <= 9

    def intersects(a, b, gap=0):
        return (a["x"] < b["x"] + b["width"] and b["x"] < a["x"] + a["width"]
                and a["y"] < b["y"] + b["height"] + gap and b["y"] < a["y"] + a["height"] + gap)

    for a, b in combinations(slots, 2):
        assert not intersects(a, b), (a["id"], b["id"])
    for slot in slots:
        assert slot["y"] % 9 == 0 and 4 <= slot["y"] <= 189 - 9 - 4, slot
        for obstacle in layout["obstacles"]:
            assert not intersects(slot, obstacle, obstacle["gap"]), (slot["id"], obstacle["id"])
    obstacles = {rect["id"]: rect for rect in layout["obstacles"]}
    assert obstacles["左見出し"]["y"] == obstacles["右見出し"]["y"]
    assert not intersects(obstacles["タブ帯"], obstacles["左見出し"], 4)
    assert not intersects(obstacles["素材の罫線"], obstacles["素材の見出し"], 4)


def validate(recipes_only=False):
    seen = set()
    source = KT.read_text(encoding="utf-8")
    assert source.count("    UiScreen(") == 14
    assert source.count('UiButton("pick_') == 9 + 17
    assert source.count('UiButton("select_') == 2
    for path in PACK.glob("font/ui_*.json"):
        json.loads(path.read_text(encoding="utf-8"))
    slices = {}
    for name in ("hud", "space", "slices", "hitbox"):
        providers = json.loads((PACK / f"font/ui_{name}.json").read_text())["providers"]
        assert providers
        for p in providers:
            if name == "space":
                assert p["advances"] == {chr(0xe800+i): (1 if i<10 else -1)*2**(i%10)
                                         for i in range(20)}
                assert not seen.intersection(map(ord,p["advances"]))
                seen.update(map(ord, p["advances"]))
                continue
            code = ord(p["chars"][0])
            part = p["file"].split("/")[-1].removeprefix("hud_").rsplit("_", 1)[0]
            codes = ACTION_CODES if name == "hud" and part in ACTION_EXTRAS else DIALOG_CODES
            assert code in codes and code not in seen and str(code) in source, (p["file"], hex(code))
            seen.add(code)
            if name == "slices":
                slices[code] = PACK / "textures" / p["file"].split(":")[1]
            with Image.open(PACK / "textures" / p["file"].split(":")[1]) as im:
                assert max(im.size) <= 256 and p["ascent"] <= p["height"] <= 256
                alpha = im.getchannel("A")
                assert alpha.getbbox()[2] == im.width
                assert name == "hud" or p["ascent"] == 7
                filename = p["file"].split("/")[-1]
                if filename.startswith("panel_") or filename.endswith("highlight.png"):
                    assert min(im.size) > 128
                    assert im.width * p["height"] == im.height * ({"highlight.png":49,"hub_highlight.png":36}.get(filename,60 if p["height"] == 72 else 120))
                if name == "hitbox":
                    _, w, h = filename.removesuffix(".png").split("_")
                    assert (im.width+1, im.height) == (int(w), int(h))
                    assert p["height"] == im.height
                    assert alpha.getpixel((0,0)) == alpha.getpixel((-1,-1)) == 1
                    assert alpha.histogram()[1:] == [2]+[0]*254
    # 実際の差し替え表で画面を復元して、選択中の原本と全画素を比較する。
    variants = re.findall(r'"(craft_pick_\w+|recipes2?_pick_\w+|ally_select_\w+|lobby_\w+)" to mapOf\((.+?)\)', source)
    assert len(variants) == 15 + 17
    blocked_variants = re.findall(r'"(recipes2?_execute_blocked)" to mapOf\((.+?)\)', source)
    if "internal val recipeDescriptionLines" in source:
        assert len(blocked_variants) == 2
    preview = ROOT / "build/ui-preview"
    book_layouts = {}
    for screen in ("recipes", "recipes2"):
        generated = source.split(f'    UiScreen("{screen}",', 1)[1].split("    )),", 1)[0]
        path = preview / f"{screen}_layout.json"
        if '"badge_' in generated and preview.is_dir():
            book_layouts[screen] = json.loads(path.read_text(encoding="utf-8"))
            validate_recipe_slots(book_layouts[screen])
            expected_slots = {
                (slot["id"], slot["x"], slot["y"], slot["width"], slot["align"])
                for slot in book_layouts[screen]["slots"]
            }
            assert expected_slots == {
                (key, int(x), int(y), int(w), align)
                for key, x, y, w, align in re.findall(r'"(\w+)" to UiSlot\((\d+), (\d+), (\d+), "(\w+)"\)', generated)
            }
    for key, entries in variants + blocked_variants:
        screen = key.split("_")[0]
        patch = {int(i): slices[int(c)] for i, c in re.findall(r"(\d+) to (\d+)", entries)}
        length = COLUMNS * (16 if screen == "lobby" else 21)
        assert patch and all(0 <= i < length for i in patch)
        variant_path = preview / (key + ".png")
        if not variant_path.is_file():
            continue
        with Image.open(variant_path) as expected:
            for i in range(length):
                row, col = divmod(i, COLUMNS)
                path = patch.get(i, PACK / f"textures/ui/generated/{screen}_{row*9}_{col*TILE}.png")
                with Image.open(path) as tile:
                    original = strip_at(expected, col*TILE, row*9)
                    assert tile.tobytes() == original.tobytes(), (key,i)
            if key.endswith("_execute_blocked"):
                with Image.open(preview / f"{screen}.png") as normal:
                    box = tuple(v * SCALE for v in (160, 153, 222, 180))
                    baseline = normal.copy()
                    baseline.paste(expected.crop(box), box)
                    assert expected.tobytes() == baseline.tobytes(), key
                    red, green, blue, _ = expected.getpixel((191*SCALE, 160*SCALE))
                    assert max(red, green, blue) - min(red, green, blue) <= 12, key
    # 固定表示した詳細の上下左右とタイル枠を画素単位で検査する。
    if preview.is_dir():
        generated = PACK / "textures/ui/generated"
        with Image.open(generated / "hub_highlight.png") as frame:
            assert frame.getchannel("A").getbbox() == (0,5,180,175)
            assert frame.getpixel((90,90))[3] == 0
        for key, _ in variants:
            if key.startswith("lobby_") or not (preview / (key + ".png")).is_file():
                continue
            book = key.startswith("recipes")
            item = ("book_" if book else "") + key.split("_", 2)[2]
            panel = Image.new("RGBA", (360,432))
            for i in range(4):
                with Image.open(generated / f"panel_{item}_{i}.png") as part:
                    assert part.size == (180,216)
                    panel.paste(part, (180*(i%2),216*(i//2)))
            assert panel.getchannel("A").getextrema() == (255,255)
            with Image.open(preview / (key + ".png")) as selected:
                # レシピ帳は品名・効果も可変。固定のイラスト部分を照合する。
                top, bottom = (33,135) if book else (0,312)
                if (screen := key.split("_")[0]) in book_layouts:
                    hero = next(r for r in book_layouts[screen]["obstacles"] if r["id"] == "料理の挿絵")
                    top = (hero["y"] - 36) * SCALE
                    bottom = top + hero["height"] * SCALE
                assert selected.crop((69,108+top,429,108+bottom)).tobytes() == panel.crop((0,top,360,bottom)).tobytes(), item
    with Image.open(ROOT / "docs/ui-mockups/phase2_hud_preview.png") as hud:
        assert hud.size == (640*SCALE, 360*SCALE)
    for zone in ("base_town", "mountain", "bridge_river", "city", "field", "cave"):
        for prefix in ("zone_", "side_zone_"):
            assert f'"{prefix}{zone}" to listOf(' in source
    for gauge in ("heat", "hp", "repair", "thaw"):
        for i in range(21):
            assert f'"{gauge}_{i}" to listOf(' in source
    text = json.loads((PACK / "font/ui_text.json").read_text())["providers"]
    units = text[0]
    assert text[1] == {"type": "space", "advances": {" ": 4, "　": 9}}, "空白の幅を参照フォントより優先する"
    assert units["chars"] == ["℃"] and units["ascent"] == 7
    with Image.open(PACK / "textures/ui/generated/celsius.png") as unit:
        assert unit.size == (10*SCALE, 8*SCALE) and unit.getchannel("A").getbbox()[2] == 10*SCALE
    if '"badge_' in source:
        for index, (name, char) in enumerate((("book_ready", "\ue814"), ("book_locked", "\ue815")), start=2):
            assert ord(char) not in seen
            seen.add(ord(char))
            assert text[index] == dict(
                type="bitmap", file=f"winter:ui/generated/{name}.png", height=8, ascent=7, chars=[char]
            )
            with Image.open(PACK / f"textures/ui/generated/{name}.png") as mark:
                assert mark.size == (8, 8) and mark.getchannel("A").getbbox() == (0, 0, 8, 8)
    gauges = json.loads((PACK / "font/ui_gauge.json").read_text())["providers"]
    assert len(gauges) == 105 and all(p["height"] == p["ascent"] == 4 for p in gauges)
    hud = json.loads((PACK / "font/ui_hud.json").read_text())["providers"]
    expected = {}
    for p in hud:
        name = p["file"].split("/")[-1].removeprefix("hud_").removesuffix(".png").rsplit("_", 1)[0]
        if uses_actionbar(name):
            expected[p["file"].replace("/hud_", "/actionbar_")] = p
    actionbar = json.loads((PACK / "font/ui_actionbar.json").read_text())["providers"]
    actual = set()
    matched = set()
    for p in actionbar:
        chars, = p["chars"]
        assert not actual.intersection(chars)
        actual.update(chars)
        original = expected.get(p["file"])
        if original:
            # 単独生成では再採番しない既存の別フォントも、ファイル名から元画像を特定して照合する。
            assert len(chars) == 1 and p["file"] not in matched
            matched.add(p["file"])
            if not recipes_only:
                assert chars == original["chars"][0], (p["file"], "HUD と ActionBar の全体再生成が必要です")
        base_ascent = original["ascent"] if original else 7
        base_height = original["height"] if original else 8
        assert p["ascent"] == base_ascent + ACTIONBAR_Y_SHIFT
        assert p["height"] == max(base_height, p["ascent"])
        with Image.open(PACK / "textures" / p["file"].split(":")[1]) as im:
            assert im.height == p["height"] * SCALE and max(im.size) <= 256
            assert im.getchannel("A").getbbox()[3] <= base_height * SCALE
            if original:
                with Image.open(PACK / "textures" / original["file"].split(":")[1]) as before:
                    assert im.width == before.width
                    assert im.crop((0, 0, before.width, before.height)).tobytes() == before.tobytes()
            else:
                advance = dict((text, width) for width, text in TEXT_GROUPS)[chars]
                cell = (advance - 1) * SCALE
                assert im.width == cell * len(chars)
                for x in range(0, im.width, cell):
                    assert im.getchannel("A").crop((x, 0, x+cell, im.height)).getbbox()[2] == cell
    assert matched == expected.keys()
    assert not slices.keys() & {ord(char) for char in actual}, "ActionBar と画面の帯が重複しています"
    letters = set("".join(text for _, text in TEXT_GROUPS))
    assert letters <= actual and len(actual) == len(expected) + len(letters)
    with Image.open(ACTIONBAR_PREVIEW) as preview:
        assert preview.size == (704*SCALE, 138*SCALE)
    assert Image.open(PREVIEW).size == (300*SCALE, 189*SCALE)
    print(f"UI OK ({len(seen)} glyphs)")


if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser(description="統合メニューを検証")
    parser.add_argument("--recipes-only", action="store_true", help="レシピ帳単独生成後の検証")
    validate(recipes_only=parser.parse_args().recipes_only)
