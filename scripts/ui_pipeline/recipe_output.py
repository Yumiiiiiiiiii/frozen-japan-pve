import json
import re


def recipe_description_code(descriptions):
    entries = []
    # 本文は行を連結して復元する。
    for lines in descriptions.values():
        encoded = [json.dumps(line, ensure_ascii=False).replace("$", "\\$") for line in lines]
        entries.append(f"    listOf({', '.join(encoded)}),")
    return "internal val recipeDescriptionLines = listOf(\n" + "\n".join(entries) + "\n).associateBy { it.joinToString(\"\") }\n"


def merge_recipe_output(source, screens, selections, descriptions):
    # 生成済みの画面・差分のうち、レシピ帳の定義だけを差し替える。
    source, count = re.subn(r'^    UiScreen\("recipes2?",.*?^    \)\),\n', "", source, flags=re.M | re.S)
    assert count == 2
    source = source.replace(").associateBy { it.id }", screens + ").associateBy { it.id }", 1)
    source = re.sub(r'^internal val recipeDescriptionLines = listOf\(\n.*?^\)\.associateBy \{.*?\}\n',
                    "", source, flags=re.M | re.S)
    source = re.sub(r'^    "recipes2?_[^"\n]+" to mapOf\([^\n]+\),\n', "", source, flags=re.M)
    marker = "internal val selectedSlices = mapOf(\n"
    assert source.count(marker) == 1
    return source.replace(marker, descriptions + marker + selections, 1)


def recipe_texture(file):
    name = file.rsplit("/", 1)[-1]
    return name.startswith(("recipes_", "recipes2_", "panel_book_", "selected_recipes_", "selected_recipes2_"))
