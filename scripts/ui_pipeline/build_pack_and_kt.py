import argparse
from io import BytesIO
import json
from PIL import Image, ImageDraw
from render_ui import ROOT, WIDTH, SCALE, TILE, COLUMNS, render, render_hud
from gen_hitbox import hitbox
from recipe_output import merge_recipe_output, recipe_description_code, recipe_texture
from actionbar import shifted, text_atlases, uses_actionbar, write_preview

PACK = ROOT / "resourcepack/assets/winter"
OUT = PACK / "textures/ui/generated"
KT = ROOT / "src/main/kotlin/jp/contest/winter/ui/engine/UiScreensGenerated.kt"
PREVIEW = ROOT / "docs/ui-mockups/phase1_debug_preview.png"
DIALOG_CODES = range(0xe900, 0xf800)
ACTION_CODES = range(0xf800, 0xf900)
ACTION_EXTRAS = ("action_warm", "warmer", "beans")
ZONE_EXTRAS = ("zone_cave", "side_zone_cave")
BOOK_MARKS = {
    "book_ready": ("\ue814", [
        "..####..", ".######.", "#####.##", "####.###", "#.#.####", "##.#####", ".######.", "..####..",
    ]),
    "book_locked": ("\ue815", [
        "..####..", ".##..##.", ".#....#.", "########", "###..###", "###..###", "########", ".######.",
    ]),
}


def book_mark_providers():
    # 8px の白いシルエットを Canvas の文字色で着色する。送りは 9px。
    for name, (char, rows) in BOOK_MARKS.items():
        icon = Image.new("RGBA", (8, 8))
        for y, row in enumerate(rows):
            for x, pixel in enumerate(row):
                if pixel == "#":
                    icon.putpixel((x, y), (255, 255, 255, 255))
        icon.save(OUT / f"{name}.png")
        yield dict(type="bitmap", file=f"winter:ui/generated/{name}.png", height=8, ascent=7, chars=[char])


def strip_at(image, x, y):
    tile = image.crop(tuple(v*SCALE for v in (x, y, x+TILE, y+9)))
    # 透明な右端も一定の送り幅にする。
    if not tile.getchannel("A").crop((tile.width-1,0,tile.width,tile.height)).getbbox():
        tile.putpixel((tile.width-1,0), (255,255,255,1))
    return tile


def reserve_existing(fonts):
    # 異なる版の生成物を合わせた場合、既存の HUD・ActionBar と衝突する料理の帯だけを再採番する。
    reserved = set()
    existing = {}
    for kind in ("hud", "actionbar", "slices", "hitbox"):
        providers = json.loads((PACK / f"font/ui_{kind}.json").read_text(encoding="utf-8"))["providers"]
        for p in providers:
            if kind in ("slices", "hitbox"):
                code = ord(p["chars"][0])
                if code in reserved and recipe_texture(p["file"]):
                    continue
                assert code not in reserved, p["file"]
                fonts[kind].append(p)
                existing[p["file"]] = code
            reserved.update(ord(c) for row in p["chars"] for c in row)
    return existing, reserved


def build(recipes_only=False):
    OUT.mkdir(parents=True, exist_ok=True)
    KT.parent.mkdir(parents=True, exist_ok=True)
    fonts = {"hud": [], "slices": [], "hitbox": [], "space": [{"type": "space", "advances": {
        chr(0xe800 + i + offset): sign * (1 << i)
        for sign, offset in [(1, 0), (-1, 10)] for i in range(10)
    }}]}
    ids = iter(DIALOG_CODES)
    # カイロ枠などを追加しても、既存の Dialog 差し替え帯の番号を維持する。
    action_ids = iter(ACTION_CODES)
    # ?????????????????????
    zone_ids = iter(reversed(DIALOG_CODES))
    glyphs = {}
    existing = {}
    if recipes_only:
        previous = KT.read_text(encoding="utf-8")
        assert 'UiScreen("recipes2",' in previous, "レシピ帳を含む既存の生成物が必要です"
        existing, reserved = reserve_existing(fonts)
        ids = (code for code in ids if code not in reserved)

    def provider(name, image, height, ascent, chars):
        assert max(image.size) <= 256 and ascent <= height
        target = OUT / (name + ".png")
        data = BytesIO()
        image.save(data, format="PNG")
        if not target.exists() or target.read_bytes() != data.getvalue():
            temp = target.with_suffix(".tmp")
            temp.write_bytes(data.getvalue())
            temp.replace(target)
        return dict(type="bitmap", file="winter:ui/generated/"+name+".png",
                    height=height, ascent=ascent, chars=[chars])

    def bitmap(name, image, height, kind="slices", ascent=7, codepoints=ids):
        if name not in glyphs:
            file = f"winter:ui/generated/{name}.png"
            code = existing.get(file)
            if recipes_only and not recipe_texture(file):
                assert kind == "hitbox", file
            if code is None:
                code = next(codepoints)
                fonts[kind].append(provider(name, image, height, ascent, chr(code)))
            elif recipe_texture(file):
                # 再生成した帯はコードを維持し、画像だけを更新する。
                provider(name, image, height, ascent, chr(code))
            glyphs[name] = code
        return glyphs[name]

    lines = ["""// 自動生成。編集は ui-src と scripts/ui_pipeline で行う。
package jp.contest.winter.ui.engine

internal data class UiButton(
    val id: String, val label: String, val x: Int, val y: Int, val w: Int, val h: Int,
    val glyph: Int, val hover: String? = null, val panel: List<Int>? = null
)
internal data class UiSlot(val x: Int, val y: Int, val maxWidth: Int, val align: String)
internal data class UiScreen(val id: String, val rows: List<List<Int>>, val buttons: List<UiButton>,
    val slots: Map<String, UiSlot>)
internal const val SPACE_START = 0xe800
internal const val CANVAS_WIDTH = 300
internal const val TILE_WIDTH = %d
internal val screens = listOf(""" % TILE]
    selections = {}
    descriptions = {}
    for screen, bg, buttons, panels, slots in render(recipes_only=recipes_only):
        height = bg.height // SCALE
        preview_dir = ROOT / "build/ui-preview"
        preview_dir.mkdir(parents=True, exist_ok=True)
        bg.save(preview_dir / (screen + ".png"))
        lines.append(f'    UiScreen("{screen}", listOf(')
        for y in range(0, height, 9):
            row = []
            for x in range(0, WIDTH, TILE):
                strip = strip_at(bg, x, y)
                row.append(bitmap(f"{screen}_{y}_{x}", strip, 9))
            lines.append("        listOf("+", ".join(map(str, row))+"),")
        lines.append("    ), listOf(")
        for b in buttons:
            x, y, w, h = (b[k] for k in "xywh")
            assert x >= 0 and y >= 0 and x+w <= WIDTH and y+h <= height
            if b.get("hover"):
                i = list(panels).index(b["hover"])
                expected = {"craft": (160+40*(i%3),45+36*(i//3),36,36),
                            "ally": (178+44*i,45,36,36),
                            "negotiate": (138+52*i,27,49,27)}
                layout = "craft" if screen in ("recipes", "recipes2") else screen
                assert layout != "craft" or i < 9, "ShaderTagColor.CRAFT_FRAME は 1 ページ 9 枠まで"
                assert (x,y,w,h) == expected[layout], "text.vsh の座標も更新してください"
            assert all(isinstance(n, int) for n in (x,y,w,h)) and y % 9 == h % 9 == 0, b
            # activeRight は bitmap 幅 + 1。ファイル名は DOM の判定寸法。
            glyph = bitmap(f"hit_{w}_{h}", hitbox(w - 1, h), h, "hitbox")
            for suffix, pressed in ((b["id"], b.get("selected")), ("execute_blocked", b.get("blocked"))):
                if pressed is None:
                    continue
                key = screen + "_" + suffix
                pressed.save(preview_dir / (key + ".png"))
                selections[key] = {}
                for sy in range(0, height, 9):
                    for sx in range(0, WIDTH, TILE):
                        tile = strip_at(pressed, sx, sy)
                        if tile.tobytes() != strip_at(bg, sx, sy).tobytes():
                            selections[key][sy//9*COLUMNS + sx//TILE] = tile
                assert selections[key], key
            extra = ""
            if key := b.get("hover"):
                if "description" in b:
                    desc = b["description"]
                    assert 1 <= len(desc) <= 4, key
                    assert descriptions.setdefault("".join(desc), desc) == desc
                panel = panels[key]
                if slots:
                    # 4分割で 3 倍の密度を保ち、UV 判定用に両辺を 129〜256px に収める。
                    assert panel.size == (360,432)
                    codes = []
                    for i in range(4):
                        px,py = i%2*180, i//2*216
                        part = panel.crop((px,py,px+180,py+216))
                        # 工房にもある料理は、レシピ帳専用の詳細画像を使う。
                        prefix = "panel_book_" if screen in ("recipes", "recipes2") else "panel_"
                        codes.append(bitmap(f"{prefix}{key}_{i}", part, 72))
                else:
                    codes = [bitmap("panel_"+key, panel.resize((240,180),Image.Resampling.LANCZOS),90)]
                extra = f', "{key}", listOf({", ".join(map(str,codes))})'
            lines.append(f'        UiButton("{b["id"]}", "{b["label"]}", {x}, {y}, {w}, {h}, {glyph}{extra}),')
        lines.append("    ), mapOf(")
        for slot in slots:
            x,y,w = [slot[k] for k in ("x","y","width")]
            assert all(isinstance(i,int) for i in (x,y,w)) and y % 9 == 0 and y+9 <= height and x+w <= WIDTH, slot
            lines.append(f'        "{slot["id"]}" to UiSlot({x}, {y}, {w}, "{slot["align"]}"),')
        lines.append("    )),")
        samples = {"craft": "mochi_launcher", "recipes": "tonjiru", "recipes2": "yosenabe"}
        if screen in samples:
            sample = Image.open(preview_dir / f"hub_{screen}.png").convert("RGBA")
            if screen == "craft":
                sample.save(PREVIEW.with_name("phase1_preview.png"))
            # 出力した背景帯に選択差分とサンプルの数値欄を合成する。
            preview = Image.new("RGBA", bg.size)
            changes = selections[f"{screen}_pick_{samples[screen]}"]
            if screen == "recipes2":
                changes = changes | selections[f"{screen}_execute_blocked"]
            for y in range(0, height, 9):
                for x in range(0, WIDTH, TILE):
                    tile = changes.get(y//9*COLUMNS+x//TILE)
                    if tile is None:
                        tile = Image.open(OUT / f"{screen}_{y}_{x}.png")
                    preview.paste(tile, (SCALE*x,SCALE*y))
            for slot in slots:
                x,y,w = (SCALE*slot[k] for k in ("x","y","width"))
                preview.paste(sample.crop((x,y,x+w,y+9*SCALE)), (x,y))
            draw = ImageDraw.Draw(preview, "RGBA")
            for y in range(0, height*SCALE, 9*SCALE):
                draw.line((0, y, WIDTH*SCALE, y), "#7199b0")
            for x in range(TILE*SCALE, WIDTH*SCALE, TILE*SCALE):
                draw.line((x,0,x,height*SCALE), "#7199b0")
            for b in buttons:
                x, y, w, h = (SCALE*b[k] for k in "xywh")
                draw.rectangle((x, y, x+w-1, y+h-1), outline="#52f4cb")
            for slot in slots:
                x,y,w = (SCALE*slot[k] for k in ("x","y","width"))
                draw.rectangle((x,y,x+w-1,y+9*SCALE-1), outline="#ff8344")
            preview.save(PREVIEW if screen == "craft" else preview_dir / f"{screen}_debug.png")
    description_code = recipe_description_code(descriptions)

    def selection_entries():
        for key, tiles in selections.items():
            pairs = [f'{i} to {bitmap(f"selected_{key}_{i}", tile, 9)}' for i, tile in tiles.items()]
            yield f'    "{key}" to mapOf({", ".join(pairs)}),\n'

    if recipes_only:
        screen_code = "\n".join(lines[1:]) + "\n"
        selected_code = "".join(selection_entries())
        KT.write_text(merge_recipe_output(previous, screen_code, selected_code, description_code), encoding="utf-8")
        used = {f"winter:ui/generated/{name}.png" for name in glyphs}
        for kind in ("slices", "hitbox"):
            active = [p for p in fonts[kind] if not recipe_texture(p["file"]) or p["file"] in used]
            path = PACK / f"font/ui_{kind}.json"
            data = json.dumps(dict(providers=active), indent=2) + "\n"
            if data != path.read_text(encoding="utf-8"):
                path.write_text(data, encoding="utf-8")
        # 作れる料理・未解放の印は文字フォントに登録する。温度の単位と空白の優先順は変えない。
        path = PACK / "font/ui_text.json"
        text = json.loads(path.read_text(encoding="utf-8"))["providers"]
        marks = list(book_mark_providers())
        files = {p["file"] for p in marks}
        text = [p for p in text if p.get("file") not in files]
        path.write_text(json.dumps(dict(providers=text[:2] + marks + text[2:]), indent=2) + "\n", encoding="utf-8")
        return

    lines.append(").associateBy { it.id }")
    # 両辺を 256px アトラスの半分より大きくし、UV から四隅を識別する。
    frame = Image.new("RGBA", (245, 135))
    ImageDraw.Draw(frame).rounded_rectangle((0, 0, 244, 134), 15, outline="#ffe084", width=7)
    lines.append(f'internal const val HIGHLIGHT = {bitmap("highlight", frame, 27)}')
    square = Image.new("RGBA", (180,180))
    ImageDraw.Draw(square).rectangle((0,5,179,174), outline="#e4a212", width=6)
    lines.append(f'internal const val HUB_HIGHLIGHT = {bitmap("hub_highlight", square, 36)}')
    parts = {}
    action_parts = {}
    action_letters = {}
    fonts["actionbar"] = []
    for name, image, ascent in render_hud():
        if name == "celsius":
            image.save(OUT / "celsius.png")
            fonts["text"] = [
                dict(type="bitmap", file="winter:ui/generated/celsius.png", height=8, ascent=7, chars=["℃"]),
                # ascii.png の空セル（送り 1px）より先に空白幅を確定する。
                dict(type="space", advances={" ": 4, "　": 9}),
                *book_mark_providers(),
                dict(type="reference", id="minecraft:include/default"),
                dict(type="reference", id="minecraft:default"),
            ]
            # トップバー右側の時間・温度用の上下中央揃えフォント（ascent=5）。
            fonts["top_text"] = [
                dict(type="bitmap", file="winter:ui/generated/celsius.png", height=8, ascent=5, chars=["℃"]),
                dict(type="space", advances={" ": 4, "　": 9}),
            ]
            from PIL import ImageFont
            from actionbar import ROUNDED_FONT
            top_font = ImageFont.truetype(ROUNDED_FONT, 9 * SCALE)
            top_groups = [(2, ":"), (6, "-0123456789"), (8, "∞"), (9, "ボス戦春の朝")]
            for t_idx, (advance, chars) in enumerate(top_groups):
                cell_w = (advance - 1) * SCALE
                atlas = Image.new("RGBA", (cell_w * len(chars), 8 * SCALE))
                for c_i, ch in enumerate(chars):
                    left, top, right, bottom = top_font.getbbox(ch, anchor="ls")
                    glyph = Image.new("RGBA", (right - left, bottom - top))
                    ImageDraw.Draw(glyph).text((-left, -top), ch, font=top_font, anchor="ls", fill="white")
                    if glyph.width > cell_w:
                        glyph = glyph.resize((cell_w, glyph.height), Image.Resampling.LANCZOS)
                    cell = Image.new("RGBA", (cell_w, atlas.height))
                    cell.paste(glyph, ((cell_w - glyph.width) // 2, min(7 * SCALE + top, cell.height - glyph.height)))
                    if cell.getchannel("A").getbbox()[2] < cell_w:
                        cell.putpixel((cell_w - 1, 0), (255, 255, 255, 1))
                    atlas.paste(cell, (c_i * cell_w, 0))
                fonts["top_text"].append(provider(f"top_text_{t_idx}", atlas, 8, 5, chars))
            fonts["top_text"].extend([
                dict(type="reference", id="minecraft:include/default"),
                dict(type="reference", id="minecraft:default"),
            ])
            continue
        strips = parts.setdefault(name, [])
        index = len(strips)
        height = image.height // SCALE
        codepoints = zone_ids if name in ZONE_EXTRAS else action_ids if name in ACTION_EXTRAS else ids
        code = bitmap(f"hud_{name}_{index}", image, height, "hud", ascent, codepoints)
        if name.startswith(("heat_", "hp_", "thaw_")):
            # 次行の背景に隠れないよう Dialog では同じ行の上から 3px に描く。
            fonts.setdefault("gauge", []).append(dict(fonts["hud"][-1], ascent=4))
        strips.append(f"{code} to {image.width//SCALE}")
        if uses_actionbar(name):
            padded, shifted_height, shifted_ascent = shifted(image, height, ascent)
            fonts["actionbar"].append(provider(f"actionbar_{name}_{index}", padded, shifted_height,
                                               shifted_ascent, chr(code)))
            action_parts.setdefault(name, []).append((padded, shifted_ascent))
    for index, (chars, atlas) in enumerate(text_atlases()):
        padded, height, ascent = shifted(atlas, 8, 7)
        fonts["actionbar"].append(provider(f"actionbar_text_{index}", padded, height, ascent, chars))
        width = padded.width // len(chars)
        for i, char in enumerate(chars):
            action_letters[char] = (padded.crop((i * width, 0, (i + 1) * width, padded.height)), ascent)
    write_preview(action_parts, action_letters)
    lines.append("internal val hudParts = mapOf(")
    for name, strips in parts.items():
        lines.append(f'    "{name}" to listOf({", ".join(strips)}),')
    lines.append(")")
    # 通常の背景と異なる帯だけを追加。既存のグリフ番号を維持する。
    lines.append(description_code.rstrip("\n"))
    lines.append("internal val selectedSlices = mapOf(")
    lines.extend(line.rstrip("\n") for line in selection_entries())
    lines.append(")")
    KT.write_text("\n".join(lines)+"\n", encoding="utf-8")
    for name, providers in fonts.items():
        (PACK / f"font/ui_{name}.json").write_text(json.dumps(dict(providers=providers), indent=2)+"\n")
    # HUD 専用に使う白いバニラバーの帯だけを消す。
    boss = ROOT / "resourcepack/assets/minecraft/textures/gui/sprites/boss_bar"
    boss.mkdir(parents=True, exist_ok=True)
    for suffix in ("background", "progress"):
        Image.new("RGBA", (182, 5)).save(boss / f"white_{suffix}.png")
    tooltip = PACK / "textures/gui/sprites/tooltip"
    tooltip.mkdir(parents=True, exist_ok=True)
    for suffix in ("background", "frame"):
        Image.new("RGBA", (16, 16)).save(tooltip / f"canvas_{suffix}.png")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="統合メニューを生成")
    parser.add_argument("--recipes-only", action="store_true", help="既存の生成物からレシピ帳だけを再生成する")
    args = parser.parse_args()
    build(recipes_only=args.recipes_only)
    from validate_ui import validate
    validate(recipes_only=args.recipes_only)
