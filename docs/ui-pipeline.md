# 冬囲い工房の生成と動作確認

## 再生成

Windows、Python 3.13、Google Chrome、同梱の M PLUS Rounded 1c Medium（ui-src/fonts/OFL.txt）を使用。PowerShell でリポジトリ直下から実行する。Chrome は Playwright の chrome チャンネルを使う。

```powershell
uv venv build/ui-env --python 3.13
uv pip install --python build/ui-env/Scripts/python.exe -r scripts/ui_pipeline/requirements.txt
build/ui-env/Scripts/python.exe scripts/ui_pipeline/build_pack_and_kt.py
build/ui-env/Scripts/python.exe -m unittest discover -s scripts/ui_pipeline
build/ui-env/Scripts/python.exe scripts/ui_pipeline/validate_ui.py
python scripts/validate_rp.py
./gradlew test
./gradlew build packageResourcePack
```

- `ui-src/hub_*.html` と `theme.css` を編集する。詳細パネルは hub.js、アイテムは illustrations.js で一覧と詳細に同じパックの PNG を使う。生成時に custom_model_data と GUI 用モデルの layer0 を照合する。
- `render_ui.py` で DOM の矩形を読み、工房 300×189、その他 300×144 の本文を 3 倍で描画する。各行の 4 枚の画像は 225×27。ボタンの上端と高さは 9 の倍数に揃える。
- `gen_hitbox.py` は両端 2 画素の α が 1 の画像を同寸ごとに共有する。26.3 のクリック判定はグリフの実高を使うため、各ボタンの上端の行に 1 回だけ置く。判定の右端には送り幅が使われるため、PNG は DOM 幅から 1px 引く。ascent は基準線と同じ 7 にし、上端の 1px のずれを防ぐ。
- 本文幅 320px のうち左右余白を除いた 312px を、各文字の処理途中でも超えないようにする。300px 巻き戻す際は負の送りを先に適用する。正の送りを先に適用すると一時的に 320px に達し、背景とクリック領域が別の行になる。
- 固定ホバー画像の向きは UV 座標で決める。工房の詳細は 180×216 の 4 枚を左上から行順に配置する。パネルと金枠はどちらも 256×256 のアトラスの中央をまたぐように両辺を 128px より大きく保つ。
- `build_pack_and_kt.py` が `resourcepack/assets/winter/` 以下の `textures/ui/generated/`、`textures/gui/sprites/tooltip/`、`font/ui_*.json` と `ui/engine/UiScreensGenerated.kt` を出力する。
- [確認画像](ui-mockups/phase1_debug_preview.png) の緑線がボタン、横線が行境界。お餅ランチャーの選択状態を合成している。実際の所持数等はサーバーが表示時に取得する。

## 26.3 の確認手順

1. `build/resourcepack/frozen-japan-pve-rp.zip` を Minecraft 26.3 のリソースパック画面で有効化する。サーバーから旧版が配信される場合はローカル検証用の配信を切るか、同じ新版を配信する。
2. `./gradlew runServer` を実行し、コンソールの `winter dialogtest hub` で全画面の生成を確認する。ゲームから localhost へ接続する。
3. `/winter dialog hub` でクラフトを開く。4 タブを切り替え、各タイルにマウスを置く。左パネルと金枠の位置、カーソル付近の黒紫枠の有無、最下行のクリックを GUI スケール 2・3・自動で確認する。F2 で撮影し、ゲームディレクトリの screenshots を確認する。
4. 試合参加中にタイルを選び、素材の過不足と実行後の消費・獲得数を確認する。豚汁・おでん・焼き餅弾は鍋のレシピを開く。拠点管理で一括納品、味方召喚で上限・素材不足、耐寒診断で数値の更新を確認する。氷漬け時は消費できないことを確認する。
5. `/winter ui shader off` 後に開き直すと通常の説明になる。`on` で固定表示に戻す。設定は接続中のプレイヤー単位。パックを読み込めない環境ではこのコマンドでシェーダー自体のコンパイルは回避できない。

26.3 の GUI は `assets/minecraft/shaders/core/text.vsh` の IS_GUI 分岐を使う。色は ShaderTagColor と合わせる。固定位置は Dialog のヘッダー 33、上余白 30、フッター 5、本文余白 4、本文高さ 189（門前交渉は 144）、アクション行 30 に依存する。画面をスクロールする場合や異なるクライアントでは通常ホバーを使用する。F3+H の詳細ツールチップは追加のアイテム情報を出す場合がある。

## HUD とゲーム画面の確認

体温 ActionBar の高さは `scripts/ui_pipeline/actionbar.py` の `ACTIONBAR_Y_SHIFT` で調整する。再生成すると `winter:ui_actionbar` の画像・文字と [選択アイテム名ガイド付きプレビュー](ui-mockups/actionbar_check.png) に反映される。

`ui-src/hud/index.html` を開くと配置例、末尾に `?parts` を付けると各部品を確認できる。再生成時に `build/ui-preview/` に HUD の配置例と各 Dialog の背景を出力する。HUD は実寸の 2 倍で撮影し、幅 96px 以下の帯に分けて `winter:ui_hud` に登録する。HP と体温は空を含む 0〜20。白色のバニラ BossBar は透過するため、同じパックを使う他の白色バーにも影響する。

`ui-src/dialogs/` は300×144px。交渉カードの固定座標は工房と分けて管理する。詳細画面は共通の罫線入り背景を必要な行だけ使い、入力、確認、アイテムのプレビューには Paper の標準部品を併用する。画像内の操作は表示ごとの識別子とセッション、有効期限、プレイヤーを照合する。

管理者は `/winter dialog` で一覧を開ける。コンソールの `winter dialogtest hub` は全テンプレートを両ホバー方式で生成する。クリックや描画はクライアントで確認する。

| コマンド末尾 | 確認内容 |
|---|---|
| hud | 10秒間のプレビュー。5秒で警告と餅の種類が交代し、元の表示に戻る |
| hub | 工房4タブ、詳細、耐寒の内訳とゲージ |
| recipes | レシピ帳の2ページと全レシピ一覧 |
| lobby | 現在の設定、カスタム値の保持。開始は実際に試合を開始する |
| negotiate | 体験表示。3枚の金枠と説明、通常ホバーへの切替。実戦では先着・消費・時間切れも確認 |
| sos | 通常時は例示値。実際の氷漬け時は吹き出しと救助が有効 |
| cargo | 体験表示。実車から開いてページ送り、満杯、拠点外、納品、乗車と回収を確認 |
| result clear / result failed | 桜と氷、称号、見学ボタンの戦績。実際の再戦は試合後の管理者のみ |

### 文字幅とスクリーンショット補正

- 26.3 標準の英数字の送りを `HudLayout.estimateTextWidthPx` で共有する。例として `10.1m` は 26px。小数点を 6px とすると中央揃えの行だけ 2px 右にずれ、GUI スケール 3 では 6px の段差になる。
- `winter:ui_text` の ℃ は 10×8px で送り 11px。ゲート温度計にも同じフォントを適用する。
- Toast は 14px の枠に 8px の文字を中央配置するため ascent を 8 から 10 に変更。文字の上下に 3px ずつ確保する。HUD のゲージは ascent -2、Dialog では同じ画像を ascent 4 の `winter:ui_gauge` で使い、次の背景行に隠れないようにする。

### ボタンの選択表示

工房のレシピとロビーのプリセットは `aria-pressed="false"` を付けておく。Playwright が各ボタンを一つずつ true にして撮影し、通常状態から変わった帯だけを `selectedSlices` に登録する。選択時の配色と印は `ui-src/theme.css` で変更できる。選択中の原本画像は `build/ui-preview/craft_pick_*.png` と `lobby_*.png` で確認できる。ゲーム内ではホバーを外した後、別のタブから戻った時、カスタム設定を適用した時に選択表示を確認する。

### 空白を含む可変文字列の行ずれ

`winter:ui_text` では半角空白 4px と全角空白 9px を bitmap の参照より先に定義する。26.3 の `ascii.png` の半角空白は透明で、先に採用されると送りが 1px になる。中央揃えでは空白 1 個の誤差 3px で背景全体が約 1.5px 動く。HUD と Canvas の可変テキストは `HudLayout.appendText` を通し、既存パックでも `winter:ui_space` で空白を明示する。

実機では「お餅ランチャー」から「防寒着 T1」「防寒着 T2」に切り替え、選択名と同じ行の枠を確認する。ロビー下部の 2 行、リザルトの MVP と総合評価でも左右の枠が縦につながることを確認する。

## 工房の位置調整

- 参照画像は `docs/ui-mockups/v2_hub_craft.jpg`。生成した `phase1_preview.png` の数値は見本。隣の `phase1_debug_preview.png` は青が帯、緑が操作、オレンジが動的な数値欄。ほかのタブは `build/ui-preview/hub_*.png`。
- 画面高さの初期値は GUI の 480px（1440p、倍率3）。解像度を GUI スケールで割った高さを `/winter ui height 360` のように指定すると、次に開く画面から接続中だけ適用される。入力範囲は 240〜1080。スクロールが必要な場合は GUI スケールを下げる。
- 右下の所持素材は薪とスクラップの順。クラフト画面でこの欄を押すとレシピ帳が開く。「全一覧・技術」から携帯カイロ・応急修復材・雪上軽トラを含むレシピ図鑑へ進める。味方はタイルで選択後、召喚ボタンで確定する。
- 選択時の素材数とスキル値はサーバーの現在値。ホバー画像内の条件は標準設定向けで、レシピを変更したときは `ui-src/hub.js` も更新する。

## レシピ帳

- 既存の生成物がある作業ツリーでレシピ帳だけを作り直す場合は、`python scripts/ui_pipeline/build_pack_and_kt.py --recipes-only` を使う。他の画面の PNG、プレビュー、HUD、ActionBar は既存のファイルを参照する。単独生成の検証は `validate_ui.py --recipes-only` でも行える。
- 異なるブランチの生成物を統合した直後は最初に全体を再生成する。HUD と ActionBar が同じ部品の番号を共有するため、レシピ帳だけの生成では両フォント間の番号のずれは直らない。背景・判定・通常 HUD は U+E900～U+F7FF、カイロ付き背景・カイロ・豆は U+F800～U+F8FF を使う。

- `winter.ui` 権限のプレイヤーは `/winter recipes` で閲覧できる。工房の料理を選んで実行すると該当ページが開く。大鍋以外から開いた場合、弾は自分の料理レベルで直接作成できる。
- 大鍋をスニーク＋右クリック、または空の鍋を空手で右クリックすると、その鍋に材料をまとめて投入できる。チームの最高料理レベルを使う。投入前に鍋から6ブロックを超えて離れた場合と、別の人が先に投入した場合に消費がないことを確認する。通常の右クリックで混ぜる操作と完成品の回収も確認する。
- `ui-src/hub_recipes.html` と同じファイルの `?page=2` から `recipes`（基本8品）と `recipes2`（6品と弾3種）を生成する。各ページで工房の金枠番号 0〜8 を再利用し、固定ホバー画像は `panel_book_*` に分ける。標準設定と異なるレシピや利用不可のタイルは通常ホバーになる。タイルがない追加レシピは「全一覧・技術」に表示する。
- `build/ui-preview/hub_recipes.png` と `hub_recipes2.png` に可変の説明・素材・調理可否の見本を出力する。`recipes_debug.png` と `recipes2_debug.png` で判定枠と寄せ鍋の4素材を確認する。`validate_ui.py` は生成時の矩形から、文字欄同士や挿絵・罫線との重なりを検査する。標準レシピの変更時は `hub.js` の `recipeInfo` を更新し、再生成後に `RecipeBookTest` で同梱設定と照合する。

## 本文の高さと再表示

26.3 の FocusableTextWidget は、本文の自然幅で改めて高さを求める。300px の画像に左右 1px の送りを足し、途中の最大幅も最終幅も 302px にする。以前は途中の 301px で計測時だけ 21 行が 42 行になり、GUI 高さ 480px の工房では本文が 4px 上に押し出されていた。

余白は CanvasDialogBuilder.topRows が決める。本文の先頭に改行を追加し、ホバーの色の緑成分にも同じ行数を反映する。これにより描画・動的文字・判定が同時に動く。標準の工房は 9 行、ロビーは 11 行。タブやプリセット変更などは afterAction を NONE にして画面を維持し、終了操作時は明示的に閉じる。確認用の標準 Dialog と短い見出しは対象外。
