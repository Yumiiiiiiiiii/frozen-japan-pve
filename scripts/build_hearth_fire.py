#!/usr/bin/env python3
"""大囲炉裏の炎・熾火アセット(アニメテクスチャ/モデル/アイテム定義)を生成する。

    python scripts/build_hearth_fire.py

炎は足元を固定した交差板。テクスチャのアニメはクライアントで再生されるため通信は増えない。
ノイズと揺れは周期関数なので、最終コマから先頭コマへ継ぎ目なくつながる。
"""
import json
import math
import random
import struct
import zlib
from pathlib import Path

from PIL import Image

ASSETS = Path(__file__).resolve().parents[1] / "resourcepack" / "assets" / "winter"
W, H, FRAMES = 16, 24, 12
EMBER, EMBER_FRAMES = 32, 8

FLAME_PALETTES = {  # 芯 → 縁
    "bright": [(255, 240, 128), (255, 202, 36), (255, 134, 12), (232, 72, 12)],
    "red": [(255, 176, 48), (246, 104, 14), (206, 48, 12), (138, 26, 14)],
    "soul": [(220, 255, 255), (120, 236, 244), (46, 170, 214), (24, 98, 160)],
}
# 名前, 乱数の種, 揺れの位相, 1コマのtick数(炎どうしがそろわないように変える)
FLAMES = [("a", 11, 0.0, 2), ("b", 29, 2.1, 2), ("c", 47, 4.2, 3)]


def write_png(path, rows):
    height, width = len(rows), len(rows[0])
    raw = b"".join(b"\x00" + b"".join(bytes(p) for p in row) for row in rows)

    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))

    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0))
                     + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b""))


def write_json(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, indent=1) + "\n", encoding="utf-8", newline="\n")


def value_noise(seed, width, period, cell):
    """縦方向に period で巡回する値ノイズ。"""
    rng = random.Random(seed)
    cols, rows = width // cell + 2, period // cell
    grid = [[rng.random() for _ in range(cols)] for _ in range(rows)]

    def sample(x, y):
        gx, gy = x / cell, (y % period) / cell
        x0, y0 = int(gx), int(gy)
        fx, fy = gx - x0, gy - y0
        top = grid[y0 % rows][x0] * (1 - fx) + grid[y0 % rows][x0 + 1] * fx
        bottom = grid[(y0 + 1) % rows][x0] * (1 - fx) + grid[(y0 + 1) % rows][x0 + 1] * fx
        return top * (1 - fy) + bottom * fy

    return sample


def flame_intensity(seed, phase):
    coarse = value_noise(seed, W, H, 4)
    fine = value_noise(seed + 1, W, H, 2)
    frames = []
    for t in range(FRAMES):
        turn = 2 * math.pi * t / FRAMES
        rise = t * H / FRAMES
        grid = []
        for y in range(H):
            v = (H - 1 - y) / (H - 1)  # 0=根元
            stretch = 0.82 + 0.08 * math.sin(turn * 2 + phase)  # 上端の手前で先が切れる
            half = 7.2 * max(0.0, 1 - v / stretch) ** 0.75 * (0.72 + 0.28 * min(1.0, v / 0.16))
            center = 7.5 + math.sin(turn + v * 3.6 + phase) * v * 2.6
            row = []
            for x in range(W):
                n = coarse(x, y + rise) * 0.65 + fine(x, y + rise * 2) * 0.35
                if half < 0.4:
                    value = (n - 0.80) * 1.6 if v < 0.97 else -1.0  # ちぎれた火の先
                    value -= abs(x - center) * 0.12
                else:
                    value = 1.0 - abs(x - center) / half - v * 0.34 + (n - 0.52) * (0.35 + v * 1.05)
                row.append(value)
            grid.append(row)
        frames.append(grid)
    return frames


def flame_strip(intensity, palette):
    rows = []
    for grid in intensity:
        for y in range(H):
            row = []
            for x in range(W):
                value = grid[y][x]
                if value > 0.72:
                    color = palette[0]
                elif value > 0.46:
                    color = palette[1]
                elif value > 0.23:
                    color = palette[2]
                elif value > 0.07:
                    color = palette[3]
                else:
                    row.append((0, 0, 0, 0))
                    continue
                row.append((*color, 255))
            rows.append(row)
    return rows


def ember_strip(state):
    rng = random.Random(83)
    seeds = []
    while len(seeds) < 44:  # 大きさの違う炭のかけら
        sx, sy = rng.uniform(1, EMBER - 1), rng.uniform(1, EMBER - 1)
        if all(math.hypot(sx - a, sy - b) > 3.4 for a, b in seeds):
            seeds.append((sx, sy))
    heat = [rng.random() for _ in seeds]
    phase = [rng.uniform(0, 2 * math.pi) for _ in seeds]
    speed = [rng.choice((1, 1, 2, 3)) for _ in seeds]
    cells, edges = [], []
    for y in range(EMBER):
        for x in range(EMBER):
            near = sorted((math.hypot(x - sx, y - sy), i) for i, (sx, sy) in enumerate(seeds))[:2]
            cells.append(near[0][1])
            edges.append(near[1][0] - near[0][0])
    frames = 1 if state == "ash" else EMBER_FRAMES
    rows = []
    for t in range(frames):
        for y in range(EMBER):
            row = []
            for x in range(EMBER):
                i = cells[y * EMBER + x]
                corner = math.hypot(max(0, abs(x - 15.5) - 9), max(0, abs(y - 15.5) - 9))
                if corner > 6.4 + (heat[i] - 0.5) * 2.5:
                    row.append((0, 0, 0, 0))
                    continue
                crack = edges[y * EMBER + x] < 1.0
                flicker = 0.5 + 0.5 * math.sin(2 * math.pi * t * speed[i] / EMBER_FRAMES + phase[i])
                glow = max(0.0, min(1.0, heat[i] * 0.55 + flicker * 0.6 - 0.1))
                if state == "ash":
                    shade = 38 + int(heat[i] * 34) - (16 if crack else 0)
                    color = (shade + 3, shade, shade)
                elif crack and heat[i] > (0.34 if state == "hot" else 0.5):  # 赤熱する割れ目は一部だけ
                    low, high = ((150, 38, 10), (255, 184, 52)) if state == "hot" else ((74, 18, 9), (168, 58, 18))
                    color = tuple(int(a + (b - a) * glow) for a, b in zip(low, high))
                elif state == "hot" and heat[i] > 0.78:
                    color = (int(96 + 100 * glow), int(26 + 40 * glow), 10)
                else:
                    shade = 20 + int(heat[i] * 22)
                    color = (shade + (10 if state == "hot" else 4), shade, shade)
                row.append((*color, 255))
            rows.append(row)
    return rows


def emit(name, strip, frame_size, frametime, model):
    texture = f"winter:item/prop/{name}"
    write_png(ASSETS / "textures" / "item" / "prop" / f"{name}.png", strip)
    if len(strip) > frame_size[1]:
        write_json(ASSETS / "textures" / "item" / "prop" / f"{name}.png.mcmeta",
                   {"animation": {"width": frame_size[0], "height": frame_size[1], "frametime": frametime}})
    model = {"textures": {"0": texture, "particle": texture}, **model}
    write_json(ASSETS / "models" / "item" / "prop" / f"{name}.json", model)
    write_json(ASSETS / "items" / "prop" / f"{name}.json",
               {"model": {"type": "minecraft:model", "model": texture}})


def flame_elements():
    """直立して見えるが、陰影は上面扱い(暗くならない)の交差板。

    アイテムモデルは shade:false が効かず、縦の面は暗く沈む。そこで面をほぼ寝かせて上向きにし、
    表示側(HearthVisualService)で縦に大きく引き伸ばす。表裏は別々の面が受け持つ。
    """
    half = 0.25  # 板の奥行きの半分(px)
    rise = half * math.sin(math.radians(22.5))
    elements = []
    for axis, angle, flip in (("x", -22.5, True), ("x", 22.5, False), ("z", 22.5, True), ("z", -22.5, False)):
        if axis == "x":  # 幅は X、高さは Z 方向に寝ている
            box = {"from": [0, rise, 8 - half], "to": [16, rise, 8 + half]}
            face = {"uv": [0, 16, 16, 0] if flip else [0, 0, 16, 16], "texture": "#0"}
        else:  # 幅は Z、高さは X 方向
            box = {"from": [8 - half, rise, 0], "to": [8 + half, rise, 16]}
            face = {"uv": [0, 0, 16, 16], "texture": "#0", "rotation": 90 if flip else 270}  # 上下は回転だけで合わせる
        elements.append({**box, "shade": False, "light_emission": 15,
                         "rotation": {"origin": [8, rise, 8], "axis": axis, "angle": angle},
                         "faces": {"up": face}})
    return elements


def cold_cores():
    """消火後に使う薪モデル。炭の赤熱だけを灰色にする(薪の形と色は変えない)。"""
    models = ASSETS / "models" / "item" / "prop"
    textures = ASSETS / "textures" / "item" / "prop"
    for level in (1, 2, 3, 4):
        model = json.loads((models / f"hearth_core_{level}.json").read_text(encoding="utf-8"))
        image = Image.open(textures / f"hearth_core_{level}.png").convert("RGBA")
        sx, sy = image.width / 16, image.height / 16
        coal_pixels = set()
        for element in model["elements"]:
            if element.get("name", "").startswith("coal"):
                for face in element["faces"].values():
                    u1, v1, u2, v2 = face["uv"]
                    coal_pixels.update((x, y)
                                       for x in range(int(min(u1, u2) * sx), math.ceil(max(u1, u2) * sx))
                                       for y in range(int(min(v1, v2) * sy), math.ceil(max(v1, v2) * sy)))
        for xy in coal_pixels:
            r, g, b, a = image.getpixel(xy)
            grey = int(0.3 * r + 0.59 * g + 0.11 * b)
            grey = 30 + grey // 5
            image.putpixel(xy, (grey + 2, grey, grey, a))
        name = f"hearth_core_{level}_cold"
        image.save(textures / f"{name}.png")
        model["textures"] = {key: f"winter:item/prop/{name}" for key in model["textures"]}
        write_json(models / f"{name}.json", model)
        write_json(ASSETS / "items" / "prop" / f"{name}.json",
                   {"model": {"type": "minecraft:model", "model": f"winter:item/prop/{name}"}})


def single_log():
    """炉の周りに並べる薪1本。hearth_core_1 の1本目(胴と両端)を原点に寄せて使う。"""
    models = ASSETS / "models" / "item" / "prop"
    core = json.loads((models / "hearth_core_1.json").read_text(encoding="utf-8"))
    elements = []
    for element in core["elements"][:3]:
        moved = dict(element)
        for key in ("from", "to"):
            x, y, z = element[key]
            moved[key] = [x, round(y - 2.0, 4), round(z + 4.95, 4)]
        elements.append(moved)
    write_json(models / "hearth_log.json", {**core, "elements": elements})
    write_json(ASSETS / "items" / "prop" / "hearth_log.json",
               {"model": {"type": "minecraft:model", "model": "winter:item/prop/hearth_log"}})


def main():
    face = {"uv": [0, 0, 16, 16], "texture": "#0"}
    fixed = {"display": {"fixed": {"rotation": [0, 0, 0], "translation": [0, 8, 0], "scale": [1, 1, 1]}}}
    flame_model = {"elements": flame_elements(), **fixed}
    for suffix, seed, phase, frametime in FLAMES:
        intensity = flame_intensity(seed, phase)
        for palette_name, palette in FLAME_PALETTES.items():
            if palette_name == "soul" and suffix != "c":
                continue
            emit(f"hearth_flame_{suffix}_{palette_name}", flame_strip(intensity, palette), (W, H),
                 frametime, flame_model)
    cold_cores()
    single_log()
    for state, frametime in (("hot", 5), ("dim", 9), ("ash", 1)):
        model = {"elements": [{"from": [0, 0, 0], "to": [16, 0.5, 16], "shade": False,
                               "light_emission": 0 if state == "ash" else (15 if state == "hot" else 7),
                               "faces": {"up": face}}], **fixed}
        emit(f"hearth_embers_{state}", ember_strip(state), (EMBER, EMBER), frametime, model)


if __name__ == "__main__":
    main()
