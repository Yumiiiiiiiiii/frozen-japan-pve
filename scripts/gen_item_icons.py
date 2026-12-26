#!/usr/bin/env python3
"""追加アイテムの16×16スプライトと確認用の一覧を描く。"""

import argparse
from pathlib import Path

from PIL import Image, ImageDraw


TEXTURES = Path(__file__).resolve().parents[1] / "resourcepack/assets/winter/textures/item"
ICONS = {}


def sprite(name):
    image = Image.new("RGBA", (16, 16))
    ICONS[name] = image
    return ImageDraw.Draw(image)


def steam(draw, paths, color="#aabbd2"):
    for path in paths:
        draw.line(path, fill=color)


def bowl(name, palette, broth, *, rim=7, left=1, right=14):
    draw = sprite(name)
    edge, shadow, clay, shine = palette
    draw.polygon([(left, rim), (left + 1, rim - 1), (right - 1, rim - 1), (right, rim),
                  (right, 10), (right - 2, 13), (11, 14), (4, 14), (left, 10)], fill=edge)
    draw.polygon([(left + 1, rim), (right - 1, rim), (right - 1, 10), (11, 13), (5, 13),
                  (left + 1, 10)], fill=shadow)
    draw.polygon([(left + 1, rim + 1), (right - 2, rim + 1), (11, 11), (9, 12), (5, 12),
                  (left + 1, 10)], fill=clay)
    draw.line([(left + 2, 10), (left + 4, 10)], fill=shine)
    draw.line([(left + 2, rim), (right - 2, rim)], fill=broth[0])
    draw.line([(left + 3, rim + 1), (right - 3, rim + 1)], fill=broth[1])
    return draw


def skewer(name, fish=False):
    draw = sprite(name)
    draw.line([(2, 14), (13, 3)], fill="#3e261a", width=3)
    draw.line([(2, 14), (13, 3)], fill="#d7a65b")
    if fish:
        draw.polygon([(1, 8), (4, 8), (5, 5), (9, 3), (12, 2), (14, 3), (14, 6),
                      (12, 8), (9, 10), (6, 10), (3, 13), (2, 12), (3, 10)], fill="#30232b")
        draw.polygon([(3, 9), (5, 9), (6, 6), (10, 4), (13, 3), (13, 6), (11, 8),
                      (8, 9), (6, 9), (3, 11)], fill="#d58b49")
        draw.line([(6, 8), (9, 5), (11, 4)], fill="#f7d388")
        draw.line([(8, 6), (9, 8)], fill="#885040")
        draw.point((12, 5), fill="#30232b")
        draw.point((10, 3), fill="#fff4ce")
        draw.point((11, 7), fill="#fff4ce")
    else:
        for x, y in [(3, 9), (6, 6), (9, 3)]:
            draw.polygon([(x, y + 1), (x + 2, y), (x + 4, y + 1), (x + 4, y + 3),
                          (x + 2, y + 4), (x, y + 3)], fill="#321c24")
            draw.polygon([(x + 1, y + 1), (x + 3, y + 1), (x + 3, y + 3), (x + 1, y + 3)], fill="#a04d38")
            draw.line([(x + 1, y + 1), (x + 2, y + 1)], fill="#ef9960")
            draw.point((x + 3, y + 2), fill="#63323a")


def draw_ingredients():
    draw = sprite("river_fish")
    draw.polygon([(1, 9), (4, 9), (5, 6), (8, 3), (12, 2), (14, 3), (14, 6), (11, 9),
                  (7, 11), (6, 11), (3, 14), (1, 14), (2, 11)], fill="#202e42")
    draw.polygon([(3, 10), (5, 10), (6, 6), (9, 4), (12, 3), (13, 4), (13, 6), (10, 8),
                  (7, 10), (5, 11), (2, 13)], fill="#5796ac")
    draw.line([(6, 9), (10, 7), (13, 5)], fill="#c3e0e2")
    draw.line([(6, 7), (8, 5), (10, 4)], fill="#7cd0ce")
    draw.line([(7, 6), (8, 8)], fill="#347184")
    draw.point((12, 4), fill="#202e42")

    draw = sprite("rice")
    draw.polygon([(3, 7), (4, 5), (6, 4), (7, 2), (10, 2), (12, 5), (13, 6),
                  (14, 9), (13, 13), (11, 14), (4, 14), (2, 12), (2, 9)], fill="#493324")
    draw.polygon([(4, 8), (5, 6), (7, 6), (8, 3), (10, 3), (11, 6), (13, 8),
                  (13, 11), (11, 13), (4, 13), (3, 11)], fill="#bf8650")
    draw.polygon([(4, 10), (4, 8), (6, 7), (10, 7), (11, 8), (11, 11), (10, 12), (5, 12)], fill="#e6bb7c")
    draw.line([(5, 9), (6, 8)], fill="#fff6d6")
    draw.line([(8, 9), (9, 8)], fill="#fff6d6")
    draw.line([(6, 11), (7, 10)], fill="#fff6d6")
    draw.line([(9, 11), (10, 10)], fill="#fff6d6")
    draw.line([(6, 5), (11, 5)], fill="#86613c")
    draw.line([(11, 5), (12, 4)], fill="#e6bb7c")

    draw = sprite("wild_mushroom")
    draw.polygon([(1, 8), (1, 6), (4, 3), (6, 2), (10, 2), (12, 4), (12, 7),
                  (10, 8), (9, 9), (9, 12), (11, 13), (10, 14), (5, 14), (4, 13),
                  (5, 11), (5, 9), (2, 9)], fill="#382630")
    draw.polygon([(2, 7), (3, 5), (6, 3), (10, 3), (11, 5), (11, 7), (8, 8), (3, 8)], fill="#af633e")
    draw.line([(4, 5), (6, 4), (8, 4)], fill="#ecad6b")
    draw.line([(3, 7), (7, 7), (10, 6)], fill="#6f3c33")
    draw.polygon([(6, 9), (8, 8), (8, 12), (9, 13), (5, 13), (6, 12)], fill="#e9c69d")
    draw.polygon([(9, 11), (10, 9), (13, 8), (15, 10), (15, 12), (13, 12), (13, 14),
                  (11, 14), (11, 12), (9, 12)], fill="#382630")
    draw.polygon([(10, 11), (12, 9), (13, 9), (14, 10), (14, 11)], fill="#af633e")
    draw.point((12, 10), fill="#ecad6b")
    draw.point((12, 13), fill="#e9c69d")

    draw = sprite("bear_meat")
    draw.polygon([(1, 9), (4, 5), (9, 3), (13, 3), (15, 5), (15, 9), (13, 12),
                  (10, 14), (5, 14), (1, 12)], fill="#38212b")
    draw.polygon([(2, 9), (5, 6), (10, 4), (13, 4), (14, 5), (14, 9), (12, 12),
                  (9, 13), (5, 13), (2, 11)], fill="#8b3945")
    draw.polygon([(2, 9), (5, 6), (10, 4), (13, 4), (13, 7), (10, 10), (7, 12), (3, 11)], fill="#c25858")
    draw.line([(4, 8), (7, 7), (10, 5), (12, 5)], fill="#f1a894")
    draw.line([(5, 10), (7, 9), (9, 9), (11, 7)], fill="#8b3945")
    draw.point((8, 9), fill="#f6c9a5")

    draw = sprite("old_coin")
    draw.polygon([(5, 2), (10, 2), (13, 4), (14, 7), (14, 10), (12, 13), (9, 14),
                  (5, 14), (2, 12), (1, 9), (1, 6), (3, 3)], fill="#3c2a23")
    draw.polygon([(5, 3), (10, 3), (12, 4), (13, 7), (13, 10), (11, 12), (8, 13),
                  (5, 13), (3, 11), (2, 8), (2, 6), (4, 4)], fill="#996331")
    draw.polygon([(5, 3), (10, 3), (12, 5), (12, 9), (10, 11), (6, 12), (3, 10),
                  (2, 7), (4, 4)], fill="#ce9c4f")
    draw.line([(3, 7), (4, 5), (6, 4), (9, 4)], fill="#f6d27a")
    draw.rectangle((5, 6, 9, 10), fill="#996331")
    draw.rectangle((6, 6, 9, 9), fill="#3c2a23")
    draw.rectangle((6, 7, 8, 8), fill=(0, 0, 0, 0))
    draw.point((4, 9), fill="#998450")
    draw.point((11, 6), fill="#998450")


def draw_dishes():
    draw = bowl("nanakusa_gayu", ("#35303b", "#afa18a", "#e1cea8", "#fff0cd"), ("#f5ebcd", "#fff4d8"), rim=8)
    draw.line([(3, 7), (7, 6), (11, 7)], fill="#f5ebcd")
    draw.line([(5, 7), (6, 8)], fill="#6b9a53")
    draw.point((8, 7), fill="#477449")
    draw.point((10, 8), fill="#6b9a53")
    steam(draw, [[(5, 4), (4, 3), (5, 2)], [(10, 5), (9, 4), (10, 3), (10, 2)]])

    skewer("grilled_fish", fish=True)

    draw = bowl("kinoko_jiru", ("#35273a", "#6b4766", "#9a6c88", "#c895a4"), ("#d79761", "#f2bc7f"), left=2, right=13)
    draw.line([(4, 7), (5, 5), (7, 5), (8, 6)], fill="#63382f", width=2)
    draw.line([(5, 6), (7, 6)], fill="#b96e49")
    draw.point((6, 7), fill="#ffdc9d")
    draw.line([(9, 7), (10, 5), (12, 6)], fill="#63382f")
    draw.point((10, 6), fill="#d79761")
    steam(draw, [[(7, 3), (6, 2), (7, 1)], [(11, 3), (12, 2)]], "#c8b7d5")

    draw = sprite("yama_onigiri")
    draw.polygon([(1, 11), (3, 7), (6, 3), (8, 1), (10, 3), (13, 7), (15, 11),
                  (14, 13), (11, 14), (4, 14), (2, 13)], fill="#3a343a")
    draw.polygon([(2, 11), (4, 7), (8, 2), (10, 4), (13, 8), (14, 11), (13, 13), (4, 13)], fill="#dacba8")
    draw.polygon([(3, 10), (6, 5), (8, 3), (10, 5), (12, 8), (12, 11), (4, 12)], fill="#fff1d3")
    draw.polygon([(5, 10), (7, 9), (10, 9), (11, 10), (11, 13), (10, 14), (5, 14)], fill="#293d3a")
    draw.line([(6, 12), (6, 11), (8, 10), (9, 10)], fill="#4b6f55")
    draw.point((7, 6), fill="#b9855d")
    draw.point((10, 7), fill="#74905c")
    draw.point((4, 9), fill="#a47552")

    draw = bowl("ozoni", ("#262b48", "#394573", "#657db1", "#aebcdd"), ("#ecc28e", "#fff0c9"), rim=8)
    draw.polygon([(5, 6), (6, 5), (10, 5), (11, 6), (11, 8), (5, 8)], fill="#a5886d")
    draw.rectangle((6, 6, 10, 7), fill="#fff5da")
    draw.point((7, 6), fill="#ffffff")
    draw.point((11, 8), fill="#6c9b59")
    draw.line([(3, 8), (4, 7)], fill="#e38556")
    draw.line([(6, 11), (9, 11)], fill="#c7daf0")
    draw.point((7, 12), fill="#aebcdd")
    steam(draw, [[(9, 3), (8, 2), (9, 1)], [(12, 4), (13, 3)]])

    draw = bowl("ishikari_nabe", ("#223543", "#32677d", "#64a6a8", "#b1ddcb"), ("#d7a663", "#ffe3a2"), rim=8)
    for x, y in [(3, 6), (8, 5)]:
        draw.polygon([(x, y + 1), (x + 2, y), (x + 4, y), (x + 4, y + 2),
                      (x + 3, y + 3), (x, y + 3)], fill="#854745")
        draw.line([(x + 1, y + 2), (x + 3, y + 1)], fill="#f18e71", width=2)
        draw.point((x + 2, y + 1), fill="#ffd1a0")
    draw.line([(11, 8), (12, 7), (13, 7)], fill="#6c9b59")
    steam(draw, [[(7, 4), (6, 3), (7, 2)], [(11, 3), (12, 2), (12, 1)]])

    skewer("kuma_kushi")

    draw = bowl("kuma_nabe", ("#2b252b", "#51434b", "#77616b", "#ad8882"), ("#b76a3e", "#da9656"), rim=8)
    draw.line([(0, 8), (2, 8), (2, 10), (0, 10), (0, 8)], fill="#2b252b")
    draw.line([(13, 8), (15, 8), (15, 10), (13, 10)], fill="#2b252b")
    draw.line([(4, 12), (11, 12)], fill="#3e343a")
    for x, y in [(3, 5), (7, 6), (10, 5)]:
        draw.polygon([(x, y + 1), (x + 2, y), (x + 3, y + 1), (x + 3, y + 2),
                      (x + 2, y + 3), (x, y + 3)], fill="#5c3031")
        draw.line([(x + 1, y + 1), (x + 2, y + 1)], fill="#ad6451")
    draw.point((7, 8), fill="#87a665")
    steam(draw, [[(5, 4), (4, 3), (5, 2)], [(10, 3), (9, 2), (10, 1)]], "#cba5ab")

    draw = bowl("yosenabe", ("#47282c", "#9b4532", "#cd6944", "#f5b973"), ("#eaa352", "#ffda81"), rim=8)
    draw.line([(3, 7), (4, 5), (6, 6)], fill="#56864d", width=2)
    draw.line([(4, 6), (5, 7)], fill="#afd375")
    draw.rectangle((7, 5, 9, 7), fill="#fff1c5")
    draw.line([(10, 8), (11, 6), (12, 6)], fill="#e88965", width=2)
    draw.point((11, 7), fill="#ffc298")
    draw.line([(5, 12), (10, 12)], fill="#f5b973")
    draw.line([(4, 2), (6, 2)], fill="#ffd176")
    draw.line([(5, 1), (5, 3)], fill="#ffd176")
    steam(draw, [[(9, 3), (8, 2), (9, 1)], [(12, 4), (13, 3), (13, 2)]])


def draw_tools():
    draw = sprite("omamori")
    draw.line([(7, 4), (6, 3), (6, 1), (8, 1), (9, 2), (9, 3), (8, 4)], fill="#62433b", width=2)
    draw.line([(7, 3), (7, 1), (8, 1), (9, 2)], fill="#ffdc8b")
    draw.polygon([(2, 7), (5, 4), (10, 4), (13, 7), (13, 13), (12, 14), (3, 14), (2, 13)], fill="#28253d")
    draw.polygon([(3, 7), (5, 5), (10, 5), (12, 7), (12, 13), (3, 13)], fill="#63538d")
    draw.line([(4, 7), (5, 6), (10, 6), (11, 7), (11, 12), (4, 12), (4, 7)], fill="#ad86b0")
    draw.line([(7, 7), (7, 11)], fill="#ffe4a1")
    draw.line([(6, 9), (9, 9)], fill="#ffe4a1")
    draw.point((9, 11), fill="#ffe4a1")

    draw = sprite("fukubukuro")
    draw.polygon([(3, 1), (12, 1), (13, 2), (11, 5), (13, 7), (15, 11), (14, 14),
                  (2, 14), (0, 12), (1, 9), (4, 5), (2, 2)], fill="#3e2733")
    draw.polygon([(3, 2), (12, 2), (10, 5), (12, 7), (14, 11), (13, 13), (2, 13),
                  (1, 11), (3, 8), (5, 5)], fill="#b74043")
    draw.polygon([(3, 9), (5, 6), (10, 6), (12, 9), (11, 11), (9, 12), (3, 12)], fill="#e36655")
    draw.line([(5, 3), (10, 3)], fill="#e36655")
    draw.line([(4, 5), (11, 5)], fill="#ffce76")
    draw.line([(7, 5), (5, 8)], fill="#ffce76")
    draw.line([(8, 5), (10, 7)], fill="#ffce76")
    draw.polygon([(8, 8), (10, 10), (8, 12), (6, 10)], fill="#ffdf98")
    draw.point((8, 10), fill="#b74043")


def contact_sheet(path):
    sheet = Image.new("RGB", (664, 584), "#544c60")
    draw = ImageDraw.Draw(sheet)
    for index, (name, icon) in enumerate(ICONS.items()):
        x, y = index % 4 * 166, index // 4 * 146
        draw.rectangle((x + 9, y + 8, x + 155, y + 119), fill="#786f80")
        enlarged = icon.resize((112, 112), Image.Resampling.NEAREST)
        sheet.paste(enlarged, (x + 15, y + 8), enlarged)
        sheet.paste(icon, (x + 134, y + 98), icon)
        draw.text((x + 14, y + 125), name, fill="#fff2dc")
    sheet.save(path)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--preview", type=Path, help="拡大一覧PNGの保存先")
    args = parser.parse_args()
    draw_ingredients()
    draw_dishes()
    draw_tools()
    for name, icon in ICONS.items():
        icon.save(TEXTURES / f"{name}.png")
    if args.preview:
        contact_sheet(args.preview)


if __name__ == "__main__":
    main()
