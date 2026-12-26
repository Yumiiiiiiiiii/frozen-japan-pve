# AGENTS.md — 『極寒ニッポン防衛記（仮）』開発規約

## 1. プロジェクト概要と優先方針
- **目的:** 1週間・5人体制で完成させる「冬」テーマの Paper プラグイン（協力サバイバル × 体験型調理 × 拠点防衛）。
- **絶対優先:** MVP（1周遊べる状態）の完成を最優先する。車・餅つき臼・こたつトラップ・味方NPC召喚・野盗の餅詰まり等の拡張要素は、指示があるまで実装しない。冬熊・賽銭箱の抽選・料理の追加・レシピ帳・採掘洞窟・携帯カイロは実装対象とする。拡張しやすい Registry / Factory 設計は維持する。
- **言語・出力:** 思考やエージェント間のやり取りは英語でよいが、ユーザーへの最終報告・コメント・ゲーム内テキストは日本語とする。

## 2. 確定環境・ビルド検証
- **Server API:** Paper `26.3`（Java 25 / Kotlin `2.5.0` / Gradle）
- **依存プラグイン:** BDEngine（出力データ）, `<DisplayEntityUtils または displaymotion>`, PacketEvents, FancyNpcs
- **必須検証コマンド:** コード変更後は必ず以下を実行し、エラー0を確認してから完了報告する。
  - `./gradlew build`（コンパイル・テスト確認）
  - `./gradlew deploy`（ビルド後、検証用サーバーへ SFTP 経由で JAR をアップロード）
  - リソースパック変更時：`python3 scripts/validate_rp.py`（または JSON 構文チェック）

## 3. 厳守ルール・禁止事項（レガシーAPI禁止）
- 冬囲い工房は `docs/ui-mockups/v2_hub_craft.jpg` のみを参照。クリーム白・アイスブルー・朱オレンジのポップな冬を HTML/CSS・インライン SVG で制作し、Playwright で描画。`scripts/ui_pipeline/` で切り出し・フォント・`UiScreensGenerated.kt` を生成し、プレビューと判定枠を確認する。
- **レガシー装飾禁止:** `§` や `ChatColor` を使用しない。必ず Adventure API（`Component` / `MiniMessage`）を使用する。
- **旧ItemMeta多用禁止:** 飲食設定・モデル・属性などは Paper の `DataComponentTypes` と `PersistentDataContainer`（PDC）を優先する。
- **チェストGUI新規作成禁止:** メニュー・設定・確認画面はすべて **Paper Dialog API** を使用する。
- **Dialog API 推測禁止:** Dialog API のビルダー・型を記憶で書かない。必ず `docs/dialog-api-ref.md` と `.agents/skills/paper-dialog-ui/SKILL.md` を参照する。
- **タスク乱立禁止:** プレイヤー・エンティティごとに毎tickの `BukkitRunnable` を乱立させない。周期処理は各サービスの単一スケジューラ（5〜10tick、補間のみ2tick）へ集約する。
- **エンティティ掃除義務:** プラグイン生成の全 DisplayEntity / InteractionEntity / 敵Mob に共通 PDC タグ（`winter_session_id`）を付与し、セッション終了・ワールド切替時に一括削除できるようにする。

## 4. パッケージ境界と責任範囲
`api/` パッケージの契約は Day 1 に凍結する。無断変更せず、変更が必要な場合は影響パッケージを明示して提案すること。

- `jp.contest.winter.api` — 共通Enum・ID・`GameConfig`・サービスインターフェース（変更要合意）
- `jp.contest.winter.core` — セッション進行（第1〜3節・立春）、就寝遷移、プリセット、`/winter` デバッグコマンド
- `jp.contest.winter.world` — 4ワールドシームレス切替（`world_shiwasu` / `shogatsu` / `setsubun` / `risshun`）、フェード演出、拠点ブロック破壊＆自動修復同期
- `jp.contest.winter.temp` — 気温・耐寒計算、大囲炉裏HP/燃料、氷漬けダウン＆レスキュー
- `jp.contest.winter.skill` — 料理/技術スキル、`DataComponent` カスタムアイテム、レシピ定義
- `jp.contest.winter.cooking` — `NabeStation`（DisplayEntity体験型調理）
- `jp.contest.winter.ui.dialog` — Dialog API 画面実装
- `jp.contest.winter.ui.hud` — BossBar / ActionBar / Sidebar / 警告トーストキュー
- `jp.contest.winter.combat` — 敵Factory（野盗・雪鬼・子分・冬熊）、`enemies.yml` の基本能力と再読込、`WeaponHandler`（お餅ランチャー）
- `jp.contest.winter.display` — `StationView`、BDEngine再生、頭上 `TextDisplay`、伸びる餅補間、SE/パーティクル

## 5. コア仕様の前提（矛盾防止）
- **基本は夜:** 第1〜3節は常に夜。第1・第2節は就寝（または時間切れ強制移行）で暗転し次ワールドの同一座標へ移動。第3節は制限時間なし、ボス「雪鬼」撃破でのみ明るい朝の「立春」へ移行。
- **敗北条件:** 大囲炉裏の HP が 0 になること。
- **敵の棲み分け:** 山側には縄張りを守る冬熊だけが出る。拠点・大囲炉裏・柵は襲わない。第1節の野盗は市街地だけに現れ、第2節から小規模な拠点襲撃・破壊開始、第3節は雪鬼＋子分が拠点のみを狙い野盗と実質共闘。
- **状態と見た目の分離:** 鍋の具材・壊れた柵座標・温度計・設置物などの状態はメモリ上で管理し、ワールド切替時の暗転中に新ワールドの同一座標へ再描画する。
