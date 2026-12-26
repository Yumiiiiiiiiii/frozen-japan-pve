import json
from io import BytesIO
from pathlib import Path
from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
WIDTH, HEIGHT = 300, 144
SCALE, TILE = 3, 75
COLUMNS = WIDTH // TILE


def gui_textures():
    assets = ROOT / "resourcepack/assets"
    textures = {}
    for path in (assets / "minecraft/items").glob("*.json"):
        root = json.loads(path.read_text("utf8"))["model"]
        if root.get("property") != "minecraft:custom_model_data":
            continue
        for case in root["cases"]:
            key = case["when"]
            if not isinstance(key, str) or not key.startswith("winter:"):
                continue
            model = case["model"]
            if model.get("property") == "minecraft:display_context":
                model = next((c["model"] for c in model["cases"] if "gui" in c["when"]), model["fallback"])
            namespace, name = model["model"].split(":")
            source = assets / namespace / "models" / (name + ".json")
            layer = json.loads(source.read_text("utf8"))["textures"]["layer0"]
            namespace, texture = layer.split(":")
            textures[key.split(":")[1]] = (assets / namespace / "textures" / (texture + ".png")).as_uri()
    return textures


def render(recipes_only=False):
    from playwright.sync_api import sync_playwright

    with sync_playwright() as pw:
        browser = pw.chromium.launch(channel="chrome")
        page = browser.new_page(viewport=dict(width=WIDTH, height=HEIGHT), device_scale_factor=SCALE)
        textures = gui_textures()
        src = ROOT / "ui-src"
        book = src / "hub_recipes.html"
        paths = sorted(set(src.glob("hub_*.html")) - {book}) + sorted(src.glob("dialogs/*.html"))
        pages = [(path, path.stem.removeprefix("hub_"), "") for path in paths]
        pages.extend([(book, "recipes", ""), (book, "recipes2", "?page=2")])
        for path, name, query in pages:
            recipe_page = path == book
            if recipes_only and not recipe_page:
                continue
            hub = path.name.startswith("hub_")
            page.set_viewport_size(dict(width=WIDTH, height=189 if hub else HEIGHT))
            page.goto(path.as_uri()+query)
            page.evaluate("document.fonts.ready")
            assert page.evaluate("Array.from(document.images).every(i => i.naturalWidth > 0)")
            slots = []
            if hub:
                assert page.evaluate("""document.fonts.check('500 8px Workshop', '冬囲い工房')""")
                preview = ROOT / "build/ui-preview"
                preview.mkdir(exist_ok=True, parents=True)
                page.screenshot(path=preview / ("hub_"+name+".png"), omit_background=True)
                page.evaluate("document.body.classList.remove('sample')")
                slots = page.locator("[data-ui-slot]").evaluate_all("""nodes => nodes.map(n => {
                    const {x,y,width}=n.getBoundingClientRect()
                    return {id:n.dataset.uiSlot,x,y,width,align:n.dataset.align||getComputedStyle(n).textAlign}
                })""")
                if name in ("recipes", "recipes2"):
                    obstacles = page.locator("[data-ui-avoid]").evaluate_all("""nodes => nodes.map(n => {
                        const {x,y,width,height}=n.getBoundingClientRect()
                        return {id:n.dataset.uiAvoid,x,y,width,height,gap:Number(n.dataset.gap||0)}
                    })""")
                    (preview / f"{name}_layout.json").write_text(
                        json.dumps(dict(slots=slots, obstacles=obstacles), ensure_ascii=False, indent=2),
                        encoding="utf-8"
                    )
                page.evaluate("document.querySelector('[aria-pressed=true]')?.setAttribute('aria-pressed','false')")
            buttons = page.locator("[data-ui-action]").evaluate_all(r"""nodes => nodes.map(n => {
                const {x,y,width:w,height:h}=n.getBoundingClientRect()
                return {x,y,w,h,id:n.dataset.uiAction,hover:n.dataset.uiHover,label:n.ariaLabel||n.innerText.trim().replace(/\s+/g,' ')}
            })""")
            def capture():
                return Image.open(BytesIO(page.screenshot(omit_background=True))).convert("RGBA")

            if hub and page.locator("article").count():
                page.locator("article").evaluate("n => n.replaceChildren()")
            background = capture()
            if recipe_page:
                action = next(btn for btn in buttons if btn["id"] == "execute")
                node = page.locator('[data-ui-action="execute"]')
                node.evaluate("n => n.setAttribute('data-blocked', '')")
                x, y, w, h = (action[k] for k in "xywh")
                box = tuple(v*SCALE for v in (x, y, x+w, y+h))
                blocked = background.copy()
                blocked.paste(capture().crop(box), box)
                action["blocked"] = blocked
                node.evaluate("n => n.removeAttribute('data-blocked')")
            # ホバー用 article が重なる前に、選択中の各ボタンを撮影する。
            for btn in buttons:
                node = page.locator('[data-ui-action="'+btn["id"]+'"]')
                if node.get_attribute("aria-pressed") != "false":
                    continue
                if hub:
                    node.evaluate("n => n.click()")
                    key = btn["hover"]
                    item = {"snow": "karakuri_snowman_kit", "dog": "rescue_dog_whistle"}.get(key, key)
                    for img in (node.locator("img"), page.locator("article img")):
                        assert img.evaluate("n => n.src") == textures[item], item
                        img.evaluate("n => n.decode()")
                    shot = capture()
                    # タイル外の影や静止部分のアンチエイリアス揺れは差分に含めない。
                    selected = background.copy()
                    x,y,w,h = (btn[k] for k in "xywh")
                    for left,top,width,height in [(23,36,120,144), (x,y,w,h)]:
                        box = tuple(v*SCALE for v in (left,top,left+width,top+height))
                        selected.paste(shot.crop(box),box)
                    btn["selected"] = selected
                    continue
                node.evaluate("n => n.setAttribute('aria-pressed', 'true')")
                # 再描画時に別のアイコンや和紙ノイズが変わっても、選択範囲外に持ち込まない。
                crop = Image.open(BytesIO(node.screenshot())).convert("RGBA")
                assert crop.size == (SCALE * btn["w"], SCALE * btn["h"])
                btn["selected"] = background.copy()
                btn["selected"].paste(crop, (SCALE * btn["x"], SCALE * btn["y"]))
                node.evaluate("n => n.setAttribute('aria-pressed', 'false')")
            panels = {}
            for btn in buttons:
                if not btn.get("hover"):
                    continue
                if hub:
                    page.locator('[data-ui-hover="'+btn["hover"]+'"]').evaluate("n=>panel(n,true)")
                    page.locator("article img").evaluate("n => n.decode()")
                    # 見出しなど隣接要素を含めず、選択時と完全に同じ矩形を切り出す。
                    rect = page.locator("article").bounding_box()
                    assert rect == dict(x=23,y=36,width=120,height=144)
                    if recipe_page:
                        btn["description"] = [line for line in page.locator("article .effect span").all_text_contents() if line]
                    panels[btn["hover"]] = capture().crop((23*SCALE,36*SCALE,143*SCALE,180*SCALE))
                    continue
                page.locator('[data-ui-action="'+btn["id"]+'"]').evaluate(r"""n => {
                    document.querySelector('article')?.remove()
                    const a=document.querySelector('template').content.firstElementChild.cloneNode(true)
                    a.querySelector('img').src=n.querySelector('img').src
                    a.querySelector('b').textContent=n.innerText.trim().replace(/\s+/g,' ')
                    a.querySelector('strong').textContent=n.dataset.description
                    a.querySelector('small').textContent=n.dataset.cost || '選択して必要素材を確認'
                    document.body.append(a)
                }""")
                panels[btn["hover"]] = Image.open(BytesIO(page.locator("article").screenshot())).convert("RGBA")
            yield name, background, buttons, panels, slots
            if name == "result":
                page.evaluate("document.body.className='ice'")
                yield "defeat", capture(), buttons, panels, slots
        browser.close()


def render_hud():
    from playwright.sync_api import sync_playwright

    with sync_playwright() as pw:
        browser = pw.chromium.launch(channel="chrome")
        page = browser.new_page(viewport=dict(width=320, height=360), device_scale_factor=SCALE)
        url = (ROOT / "ui-src/hud/index.html").as_uri()
        page.set_viewport_size(dict(width=640, height=360))
        page.goto(url)
        page.evaluate("document.fonts.ready")
        preview = page.screenshot(path=ROOT / "build/ui-preview/hud.png")
        (ROOT / "docs/ui-mockups/phase2_hud_preview.png").write_bytes(preview)
        page.goto(url + "?parts")
        page.evaluate("document.fonts.ready")
        assert page.evaluate("Array.from(document.images).every(i => i.naturalWidth > 0)")
        for node in page.locator("[data-part]").all():
            name = node.get_attribute("data-part")
            ascent = int(node.get_attribute("data-ascent") or 7)
            gauge = name in ("heat", "hp", "repair", "thaw")
            for step in range(21 if gauge else 1):
                if gauge:
                    node.evaluate("(n, step) => n.style.setProperty('--fill', step * 5 + '%')", step)
                im = Image.open(BytesIO(node.screenshot(omit_background=True))).convert("RGBA")
                assert im.width % SCALE == im.height % SCALE == 0
                for x in range(0, im.width, 84*SCALE):
                    part = im.crop((x, 0, min(im.width, x+84*SCALE), im.height))
                    # 透明な右端でも bitmap の送り幅を固定する。
                    if part.getchannel("A").getbbox()[2] != part.width:
                        part.putpixel((part.width-1, 0), (255,255,255,1))
                    yield name + (f"_{step}" if gauge else ""), part, ascent
        browser.close()
