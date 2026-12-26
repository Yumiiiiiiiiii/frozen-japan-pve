# 未使用モデル・テクスチャ・アニメーション調査レポート

> 調査対象: `winter_enemy_models.zip` / `winter_item_models.zip`（ルート直下）
> 比較対象: `assets/bettermodel/`、`resourcepack/`、`src/main/resources/config/models.yml`、`CombatServiceImpl.kt`、`DefaultDisplayFacade.kt`、`BaseDefenseServiceImpl.kt`、`BetterModelBridge.kt`、`Ids.kt`
> 関連資料: `docs/bettermodel-inventory.md`、`docs/models/ANIMATION_LIST.md`、`docs/models/model_spec.json`、`docs/models/MOUTH_MECHANISM.md`、`docs/models/VALIDATION.md`
> 調査日: 2026-12-25

このドキュメントは、他のエージェントが未実装アニメーション・未使用プロップ・アイテムモデル差分を活用して実装へすぐ着手できるよう、実データから抽出した完全一覧と実装設計メモをまとめたものです。

---

## 1. 全体サマリー

### 1-1. `winter_enemy_models.zip`（全18 `.bbmodel`）
- **同期状態:** 敵7種・プロップ11種のすべてが `assets/bettermodel/{enemies,props}/` と **SHA-256 完全一致**。
- **埋め込みテクスチャ:** 各 `.bbmodel` に1枚ずつ計18枚。`docs/models/VALIDATION.md` で言及されている `yukioni_emissive.png` は zip 内にも `yukioni.bbmodel` 内にも存在しない。
- **未使用の敵モデル（2種）:** `winter_bandit_sled`, `bandit_sled`。
- **未使用のプロップモデル（6種）:** `mochi_stretched`, `zunda_splat`, `furoshiki_food`, `loot_sack`, `rice_bale`, `bandit_mallet`。
- **使用中の敵モデル（5種）:** `winter_bear`（裏山）, `winter_bandit`（重み50）, `winter_bandit_firewood`（重み25）, `winter_bandit_food`（重み25）, `yukioni`。
- **使用中のプロップモデル（5種）:**
  - `giant_snowball` ← `prop-bindings.oni_snow_boulder`（`spin` のみ再生）
  - `yakimochi` ← `prop-bindings.mochi_projectile_roasted`（`idle` のみ再生）
  - `mochi_in_mouth` ← `prop-bindings.mochi_projectile_fresh`（`idle` のみ再生）
  - `mochi_foot_splat` ← `prop-bindings.mochi_tether_splat`（`land` のみ再生）
  - `firewood_bundle` ← `prop-bindings.repair_depot`（静的）

### 1-2. `winter_item_models.zip`
- **完全未使用（未配置）:** `winter_launcher_two_hand_pose.bbmodel`（要素31・ボーン19・テクスチャ `winter_launcher.png` 128x128・アニメ `idle` / `walk` / `fire`）。
- **`winter_item_resourcepack.zip` vs ローカル `resourcepack/`:**
  - 完全一致: **94** ファイル
  - zip のみに存在: **0** ファイル
  - 差分あり: **27** ファイル（うち PNG 23枚は全枚サイズ同一・画素データ差異あり、`glyph-overrides.json` は実質同一内容、3DモデルJSON 3件に差異あり）
  - 特に **`mochi_launcher_3d.json` / `mochi_launcher_3d.png`** は構造が大きく異なる（zip版18パーツのバズーカ型 vs ローカル版12パーツのホッパー型）。
- **未収録アイテム:** `ItemId.SNOW_VEHICLE`（雪上軽トラ）のアイテムモデル・テクスチャは zip 側・ローカル側ともに未収録（バニラ `minecraft:minecart` 表示）。

---

## 2. 未使用モデル・テクスチャ一覧（`winter_enemy_models.zip`）

| 区分 | モデルID | パス | テクスチャ | 要素数 | アニメ数 | 現状 |
|---|---|---|---|---:|---:|---|
| 敵 | `winter_bandit_sled` | `enemies/winter_bandit_sled.bbmodel` | `winter_bandit_sled.png` (256x256) | 201 | 54 | `models.yml` 登録済 / `enemy-bindings` 未割当（ソリ引き手） |
| 敵 | `bandit_sled` | `enemies/bandit_sled.bbmodel` | `bandit_sled.png` (256x256) | 111 | 12 | `models.yml` 登録済 / `enemy-bindings` 未割当（荷台ソリ） |
| プロップ | `mochi_stretched` | `props/mochi_stretched.bbmodel` | `mochi_stretched.png` (128x128) | 7 | 2 | `models.yml` 登録済 / `prop-bindings` 未割当（現在は `BlockDisplay`） |
| プロップ | `zunda_splat` | `props/zunda_splat.bbmodel` | `zunda_splat.png` (128x128) | 6 | 2 | `models.yml` 登録済 / `prop-bindings` 未割当（ずんだ未実装） |
| プロップ | `furoshiki_food` | `props/furoshiki_food.bbmodel` | `furoshiki_food.png` (128x128) | 17 | 0 | `models.yml` 登録済 / `prop-bindings` 未割当（静的） |
| プロップ | `loot_sack` | `props/loot_sack.bbmodel` | `loot_sack.png` (128x128) | 4 | 0 | `models.yml` 登録済 / `prop-bindings` 未割当（静的） |
| プロップ | `rice_bale` | `props/rice_bale.bbmodel` | `rice_bale.png` (128x128) | 7 | 0 | `models.yml` 登録済 / `prop-bindings` 未割当（静的） |
| プロップ | `bandit_mallet` | `props/bandit_mallet.bbmodel` | `bandit_mallet.png` (128x128) | 5 | 0 | `models.yml` 登録済 / `prop-bindings` 未割当（静的） |

---

## 3. 使用中モデルの未使用アニメーション完全一覧

`CombatServiceImpl.kt` が実際に呼び出している敵アニメのステートキー（22種）:
`attack`, `attack_heavy`, `defeat`, `drop_special`, `hurt`, `idle`, `mochi_cheeks_expand`, `mochi_choke_loop`, `mochi_hot`, `mochi_mouth_hit`, `mochi_recover`, `mochi_spit`, `mochi_stuck`, `mouth_open_end`, `mouth_open_loop`, `mouth_open_start`, `roar_start`, `run`, `snowball_throw`, `spawn`, `stun`, `walk`

> 注意: `expr_*` 系は顔ボーンのみを含むため、本体アニメーションの上に重ねて再生すること（単独再生すると隠してある部品が見える場合あり — `docs/models/VALIDATION.md`）。

### `winter_bandit`（合計 46 / 使用中 17 / 登録済・未呼出 3 / 未登録 26）

- 隠し部品 (`hidden_until_animated`, 6件): `mochi_feet_right`, `mochi_strand_right`, `zunda_feet_right`, `mochi_feet_left`, `mochi_strand_left`, `zunda_feet_left`
- ロケーター: `mouth_attach` (bone=`head`, pos=`[0.0, 25.11, -3.97]`), `projectile_origin` (bone=`head`, pos=`[0.0, 24.88, -6.27]`), `mouth_target` (bone=`mouth_center`, pos=`[0.0, 24.19, -5.35]`)

#### 登録済・未呼出（3本）
| アニメ名 | models.ymlキー | 秒 | 再生 | マーカー | 備考 |
|---|---|---:|---|---|---|
| `knockback` | `knockback` | 0.90 | `once` | `impact` 0.0s/0t, `recovered` 0.9s/18t | - |
| `blown_away` | `blown_away` | 2.00 | `hold` | `impact` 0.0s/0t, `first_land` 0.9s/18t, `rest` 1.25s/25t | falls on its back with the body centred on the origin; the server applies the knockback distance |
| `recover` | `recover` | 1.80 | `once` | `standing` 1.62s/32t | starts from the blown_away end pose and stands up at the origin |

#### `models.yml` 未登録・未使用（26本）
| アニメ名 | 秒 | 再生 | マーカー | 備考 |
|---|---:|---|---|---|
| `idle_look_around` | 4.00 | `loop` | - | - |
| `idle_shiver` | 2.00 | `loop` | - | - |
| `sneak` | 1.40 | `loop` | - | ground speed 0.45 blocks/s |
| `search` | 3.20 | `loop` | - | - |
| `steal` | 1.60 | `hold` | `grab` 0.65s/13t, `loot_in_arms` 1.35s/27t | - |
| `pickup` | 1.10 | `hold` | `grab` 0.5s/10t, `loot_in_arms` 0.9s/18t | - |
| `carry_idle` | 2.00 | `loop` | - | - |
| `carry_walk` | 1.00 | `loop` | - | ground speed 0.73 blocks/s |
| `carry_run` | 0.70 | `loop` | - | ground speed 2.01 blocks/s |
| `escape` | 1.20 | `loop` | - | ground speed 2.60 blocks/s; looks back while laughing |
| `drop_loot` | 1.00 | `hold` | `release` 0.2s/4t, `loot_lands` 0.6s/12t | - |
| `laugh` | 1.60 | `loop` | - | - |
| `shout` | 1.30 | `once` | `voice` 0.45s/9t | - |
| `zunda_stuck` | 2.40 | `loop` | - | green mochi: splats on body and feet, footing slips |
| `stumble` | 1.10 | `once` | - | - |

- **表情オーバーレイ `expr_*`（11本, 各0.10s / `hold`）:** `expr_normal`, `expr_smirk`, `expr_found_loot`, `expr_angry`, `expr_surprised`, `expr_laugh`, `expr_mouth_open`, `expr_mochi_panic`, `expr_hot`, `expr_crying`, `expr_faint`

### `winter_bandit_firewood`（合計 49 / 使用中 18 / 登録済・未呼出 5 / 未登録 26）

- 隠し部品 (`hidden_until_animated`, 6件): `mochi_feet_right`, `mochi_strand_right`, `zunda_feet_right`, `mochi_feet_left`, `mochi_strand_left`, `zunda_feet_left`
- ロケーター: `mouth_attach` (bone=`head`, pos=`[0.0, 25.11, -3.97]`), `projectile_origin` (bone=`head`, pos=`[0.0, 24.88, -6.27]`), `mouth_target` (bone=`mouth_center`, pos=`[0.0, 24.19, -5.35]`)

#### 登録済・未呼出（5本）
| アニメ名 | models.ymlキー | 秒 | 再生 | マーカー | 備考 |
|---|---|---:|---|---|---|
| `knockback` | `knockback` | 0.90 | `once` | `impact` 0.0s/0t, `recovered` 0.9s/18t | - |
| `blown_away` | `blown_away` | 2.00 | `hold` | `impact` 0.0s/0t, `first_land` 0.9s/18t, `rest` 1.25s/25t | falls on its back with the body centred on the origin; the server applies the knockback distance |
| `recover` | `recover` | 1.80 | `once` | `standing` 1.62s/32t | starts from the blown_away end pose and stands up at the origin |
| `state_unloaded` | `state_unloaded` | 0.10 | `loop` | - | overlay: empty back frame after the firewood was lost |
| `state_loaded` | `state_loaded` | 0.10 | `loop` | - | overlay: firewood present |

#### `models.yml` 未登録・未使用（26本）
| アニメ名 | 秒 | 再生 | マーカー | 備考 |
|---|---:|---|---|---|
| `idle_look_around` | 4.00 | `loop` | - | - |
| `idle_shiver` | 2.00 | `loop` | - | - |
| `sneak` | 1.40 | `loop` | - | ground speed 0.45 blocks/s |
| `search` | 3.20 | `loop` | - | - |
| `steal` | 1.60 | `hold` | `grab` 0.65s/13t, `loot_in_arms` 1.35s/27t | - |
| `pickup` | 1.10 | `hold` | `grab` 0.5s/10t, `loot_in_arms` 0.9s/18t | - |
| `carry_idle` | 2.00 | `loop` | - | - |
| `carry_walk` | 1.25 | `loop` | - | ground speed 0.58 blocks/s |
| `carry_run` | 0.90 | `loop` | - | ground speed 1.61 blocks/s |
| `escape` | 1.20 | `loop` | - | ground speed 2.60 blocks/s; looks back while laughing |
| `drop_loot` | 1.00 | `hold` | `release` 0.2s/4t, `loot_lands` 0.6s/12t | - |
| `laugh` | 1.60 | `loop` | - | - |
| `shout` | 1.30 | `once` | `voice` 0.45s/9t | - |
| `zunda_stuck` | 2.40 | `loop` | - | green mochi: splats on body and feet, footing slips |
| `stumble` | 1.10 | `once` | - | - |

- **表情オーバーレイ `expr_*`（11本, 各0.10s / `hold`）:** `expr_normal`, `expr_smirk`, `expr_found_loot`, `expr_angry`, `expr_surprised`, `expr_laugh`, `expr_mouth_open`, `expr_mochi_panic`, `expr_hot`, `expr_crying`, `expr_faint`

### `winter_bandit_food`（合計 49 / 使用中 18 / 登録済・未呼出 5 / 未登録 26）

- 隠し部品 (`hidden_until_animated`, 6件): `mochi_feet_right`, `mochi_strand_right`, `zunda_feet_right`, `mochi_feet_left`, `mochi_strand_left`, `zunda_feet_left`
- ロケーター: `mouth_attach` (bone=`head`, pos=`[0.0, 25.11, -3.97]`), `projectile_origin` (bone=`head`, pos=`[0.0, 24.88, -6.27]`), `mouth_target` (bone=`mouth_center`, pos=`[0.0, 24.19, -5.35]`)

#### 登録済・未呼出（5本）
| アニメ名 | models.ymlキー | 秒 | 再生 | マーカー | 備考 |
|---|---|---:|---|---|---|
| `knockback` | `knockback` | 0.90 | `once` | `impact` 0.0s/0t, `recovered` 0.9s/18t | - |
| `blown_away` | `blown_away` | 2.00 | `hold` | `impact` 0.0s/0t, `first_land` 0.9s/18t, `rest` 1.25s/25t | falls on its back with the body centred on the origin; the server applies the knockback distance |
| `recover` | `recover` | 1.80 | `once` | `standing` 1.62s/32t | starts from the blown_away end pose and stands up at the origin |
| `found_food` | `found_food` | 1.80 | `once` | `notice` 0.3s/6t | - |
| `state_unloaded` | `state_unloaded` | 0.10 | `loop` | - | overlay: food was dropped |

#### `models.yml` 未登録・未使用（26本）
| アニメ名 | 秒 | 再生 | マーカー | 備考 |
|---|---:|---|---|---|
| `idle_look_around` | 4.00 | `loop` | - | - |
| `idle_shiver` | 2.00 | `loop` | - | - |
| `sneak` | 1.40 | `loop` | - | ground speed 0.45 blocks/s |
| `search` | 3.20 | `loop` | - | - |
| `steal` | 1.60 | `hold` | `grab` 0.65s/13t, `loot_in_arms` 1.35s/27t | - |
| `pickup` | 1.10 | `hold` | `grab` 0.5s/10t, `loot_in_arms` 0.9s/18t | - |
| `carry_idle` | 2.00 | `loop` | - | - |
| `carry_walk` | 0.95 | `loop` | - | ground speed 0.77 blocks/s |
| `carry_run` | 0.65 | `loop` | - | ground speed 2.11 blocks/s |
| `escape` | 1.20 | `loop` | - | ground speed 2.60 blocks/s; looks back while laughing |
| `drop_loot` | 1.00 | `hold` | `release` 0.2s/4t, `loot_lands` 0.6s/12t | - |
| `laugh` | 1.60 | `loop` | - | - |
| `shout` | 1.30 | `once` | `voice` 0.45s/9t | - |
| `zunda_stuck` | 2.40 | `loop` | - | green mochi: splats on body and feet, footing slips |
| `stumble` | 1.10 | `once` | - | - |

- **表情オーバーレイ `expr_*`（11本, 各0.10s / `hold`）:** `expr_normal`, `expr_smirk`, `expr_found_loot`, `expr_angry`, `expr_surprised`, `expr_laugh`, `expr_mouth_open`, `expr_mochi_panic`, `expr_hot`, `expr_crying`, `expr_faint`

### `yukioni`（合計 75 / 使用中 21 / 登録済・未呼出 13 / 未登録 41）

- 隠し部品 (`hidden_until_animated`, 21件): `snowball`, `snow_pile`, `mound_top`, `mound_right`, `mound_left`, `mound_front`, `mound_back`, `zunda_hand`, `mochi_foot_right`, `mochi_foot_left`, `zunda`, `zunda_face`, `mochi_in_mouth`, `mochi_stretch`, `mochi_stretch_b`, `mochi_tip`, `yakimochi`, `steam`, `blizzard`, `puff_right`, `puff_left`
- ロケーター: `mouth_target` (bone=`head`, pos=`[0.0, 64.0, -31.0]`), `mouth_attach` (bone=`head`, pos=`[0.0, 65.0, -25.0]`), `projectile_origin` (bone=`snowball`, pos=`[0.0, 44.0, 1.0]`)

#### 登録済・未呼出（13本）
| アニメ名 | models.ymlキー | 秒 | 再生 | マーカー | 備考 |
|---|---|---:|---|---|---|
| `spawn_start` | `spawn_start` | 2.00 | `hold` | `rumble` 0.2s/4t | buried under a rising snow mound |
| `spawn_emerge` | `spawn_emerge` | 2.60 | `hold` | `hands_break_snow` 0.6s/12t, `up` 2.0s/40t | - |
| `attack_left` | `attack_left` | 1.90 | `once` | `telegraph` 0.0s/0t, `hit` 0.95s/19t | - |
| `attack_right` | `attack_right` | 1.90 | `once` | `telegraph` 0.0s/0t, `hit` 0.95s/19t | - |
| `attack_sweep` | `attack_sweep` | 2.20 | `once` | `telegraph` 0.0s/0t, `hit` 0.9s/18t, `hit_end` 1.2s/24t | - |
| `stomp` | `stomp` | 1.90 | `once` | `telegraph` 0.0s/0t, `hit` 0.9s/18t | - |
| `roar_loop` | `roar_loop` | 1.20 | `loop` | - | - |
| `roar_end` | `roar_end` | 0.80 | `once` | - | - |
| `mochi_choke_start` | `mochi_choke_start` | 0.60 | `hold` | - | - |
| `mochi_stagger` | `mochi_stagger` | 1.60 | `hold` | - | - |
| `hurt_heavy` | `hurt_heavy` | 1.20 | `once` | - | - |
| `blown_away` | `blown_away` | 4.40 | `once` | `impact` 0.0s/0t, `lands` 1.0s/20t, `up` 4.0s/80t | kagami-mochi cannon; the plugin moves the entity, the clip only tumbles in place |
| `defeat_end` | `defeat_end` | 3.00 | `hold` | `peaceful` 1.2s/24t | final frame: sleeping peacefully; hand over to the spring (risshun) effects here |

#### `models.yml` 未登録・未使用（41本）
| アニメ名 | 秒 | 再生 | マーカー | 備考 |
|---|---:|---|---|---|
| `idle_breathe` | 4.00 | `loop` | - | - |
| `idle_look` | 5.00 | `loop` | - | - |
| `turn_left` | 1.60 | `loop` | - | stepping in place while the entity yaws left |
| `turn_right` | 1.60 | `loop` | - | stepping in place while the entity yaws right |
| `spawn_end` | 1.00 | `once` | - | - |
| `attack_combo` | 3.40 | `once` | `hit_1` 0.75s/15t, `hit_2` 1.45s/29t, `hit_3` 2.65s/53t | - |
| `snow_collect_start` | 1.00 | `hold` | - | - |
| `snow_collect_loop` | 1.40 | `loop` | - | repeat while the ogre gathers |
| `snow_collect_end` | 0.60 | `hold` | `ball_appears` 0.25s/5t | - |
| `snowball_form` | 1.50 | `hold` | `full_size` 1.3s/26t | - |
| `snowball_lift` | 1.50 | `hold` | `overhead` 1.3s/26t | - |
| `snowball_aim` | 1.60 | `loop` | - | hold while turning toward the target |
| `snowball_recover` | 1.10 | `once` | - | - |
| `blizzard_charge` | 2.00 | `hold` | `inhale_start` 0.3s/6t | - |
| `blizzard_release` | 2.60 | `once` | `breath_start` 0.25s/5t, `breath_end` 2.1s/42t | cone from mouth_center toward mouth_forward; sweeps left-right about 22 degrees |
| `rage_start` | 1.40 | `hold` | `rage` 1.05s/21t | - |
| `rage_loop` | 1.60 | `loop` | - | - |
| `rage_end` | 0.90 | `once` | - | - |
| `guard` | 0.50 | `hold` | `guarding` 0.3s/6t | arms cover the mouth: mouth cannot be hit |
| `guard_break` | 1.20 | `once` | `open` 0.45s/9t | arms flung wide; mouth briefly exposed |
| `stagger` | 1.60 | `once` | - | - |
| `knockback` | 1.30 | `once` | - | - |
| `stun_start` | 0.90 | `hold` | - | - |
| `stun_end` | 1.00 | `once` | - | - |
| `zunda_stuck` | 3.00 | `once` | `splat` 0.0s/0t, `clear` 2.55s/51t | - |
| `defeat_kneel` | 1.80 | `hold` | `knees_hit` 1.0s/20t | - |
| `defeat_collapse` | 2.20 | `hold` | `lands` 1.4s/28t | - |

- **表情オーバーレイ `expr_*`（14本, 各0.10s / `hold`）:** `expr_normal`, `expr_intimidate`, `expr_angry`, `expr_mocking`, `expr_laugh`, `expr_roar`, `expr_strain`, `expr_mouth_open`, `expr_mochi_hit`, `expr_panic`, `expr_cheeks`, `expr_faint`, `expr_tired`, `expr_defeated`

### 使用中プロップ内の未使用アニメーション

| プロップ | 使用中の呼び出し | 未使用・フォールバックのみ | 補足 |
|---|---|---|---|
| `giant_snowball` | `spin` (0.80s, `loop`) | `burst` (0.80s, `hold`), `idle` (1.00s, `loop`) | `DefaultDisplayFacade.kt` は `spin ?: idle` を呼ぶのみ。着弾時に `burst` 未再生 |
| `yakimochi` | `idle` (1.60s, `loop`) | `land` (0.45s, `hold`) | 飛翔プロップとして使用。`land` 未再生 |
| `mochi_in_mouth` | `idle` (1.60s, `loop`) | `land` (0.45s, `hold`) | 飛翔プロップとして使用。`land` 未再生 |
| `mochi_foot_splat` | `land` (0.45s, `hold`) | `idle` (1.60s, `loop`) | `land ?: idle` のため `land` 終了後に `idle` へ遷移していない |

### 未使用敵モデルの固有アニメーション概要

#### `winter_bandit_sled`（合計 54本）
- ロケーター: `mouth_attach` (bone=`head`, pos=`[0.0, 25.11, -3.97]`), `projectile_origin` (bone=`head`, pos=`[0.0, 24.88, -6.27]`), `mouth_target` (bone=`mouth_center`, pos=`[0.0, 24.19, -5.35]`), `rope_end` (bone=`rope_tail_end`, pos=`[0.0, 13.5, 14.7]`)
- 固有アニメーション（8本）: `pull_idle` (3.00s/`loop`), `pull_start` (1.10s/`hold`), `pull_walk` (1.30s/`loop`), `pull_run` (0.80s/`loop`), `pull_stop` (1.20s/`hold`), `pull_struggle` (1.00s/`loop`), `release_rope` (0.90s/`hold`), `fall_down` (1.20s/`hold`)
- その他46本は `winter_bandit` と同系統（`idle`〜`defeat`、`expr_*` 11種）。

#### `bandit_sled`（合計 12本）
- ロケーター: `cargo_center` (bone=`sled`, pos=`[0.0, 12.0, 0.0]`), `rope_attach` (bone=`tow_rope`, pos=`[0.0, 8.25, -23.8]`)
| アニメ名 | 秒 | 再生 | マーカー | 備考 |
|---|---:|---|---|---|
| `idle` | 2.00 | `loop` | - | - |
| `move` | 1.20 | `loop` | - | - |
| `move_fast` | 0.80 | `loop` | - | - |
| `shake` | 0.80 | `once` | - | - |
| `brake` | 1.00 | `hold` | `stop` 0.18s/4t | - |
| `hit` | 0.60 | `once` | `impact` 0.0s/0t | - |
| `overturn` | 1.60 | `hold` | `tip` 0.45s/9t, `cargo_leaves` 0.45s/9t, `rest` 1.3s/26t | rolls to the sled's left (-X) |
| `unload` | 1.40 | `hold` | `start` 0.1s/2t, `all_off` 1.3s/26t | cargo thrown to both sides; afterwards hide cargo_* and spawn item drops in game |
| `blown_away` | 1.60 | `hold` | `launch` 0.0s/0t, `land` 1.3s/26t | kagami mochi cannon hit; lands upside down |
| `state_empty` | 0.10 | `loop` | - | overlay |
| `state_some` | 0.10 | `loop` | - | overlay |
| `state_full` | 0.10 | `loop` | - | overlay |

#### `winter_bear`（合計 23本）
- ロケーター: `mouth_target` (bone=`head`, pos=`[0.0, 19.5, -24.5]`), `mouth_attach` (bone=`head`, pos=`[0.0, 20.0, -22.0]`)
| アニメ名 | 秒 | 再生 | マーカー | 備考 |
|---|---:|---|---|---|
| `idle` | 5.20 | `loop` | - | - |
| `idle_sniff` | 3.00 | `loop` | - | - |
| `walk` | 1.50 | `loop` | `step_hind_left` 0.0s/0t, `step_fore_left` 0.4s/8t, `step_hind_right` 0.75s/15t, `step_fore_right` 1.15s/23t | ground speed 0.67 blocks/s |
| `run` | 0.70 | `loop` | `hind_contact` 0.0s/0t, `fore_contact` 0.35s/7t | ground speed 3.72 blocks/s |
| `search_food` | 3.60 | `loop` | `found_face` 2.55s/51t | second half shows the happy 'found it' face |
| `stand_up` | 1.45 | `hold` | `upright` 0.95s/19t | - |
| `roar` | 2.20 | `hold` | `roar_start` 0.7s/14t, `roar_end` 1.75s/35t | from the standing pose (after stand_up) |
| `attack_left` | 1.25 | `once` | `hit` 0.62s/12t | - |
| `attack_right` | 1.25 | `once` | `hit` 0.62s/12t | - |
| `attack_both` | 2.10 | `once` | `takeoff` 0.45s/9t, `hit` 1.25s/25t | - |
| `charge_start` | 1.10 | `hold` | `go` 1.1s/22t | - |
| `charge_loop` | 0.60 | `loop` | - | ground speed 4.63 blocks/s |
| `charge_end` | 1.20 | `once` | `skid_stop` 0.6s/12t | - |
| `hurt` | 0.55 | `once` | - | - |
| `knockback` | 1.00 | `once` | - | - |
| `stumble` | 1.60 | `once` | `chin_hits` 0.55s/11t | - |
| `mochi_stuck` | 2.60 | `loop` | - | stop world movement while this plays |
| `mochi_nose` | 3.20 | `once` | `lands` 0.0s/0t, `flung_off` 2.5s/50t | extra: mochi stuck on the nose; bear sits and paws at it, then flings it off |
| `mochi_mouth_hit` | 3.30 | `once` | `lands` 0.0s/0t, `spit` 2.6s/52t | mochi thrown into the open mouth while roaring |
| `mochi_hot` | 1.00 | `loop` | - | - |
| `zunda_stuck` | 3.00 | `once` | `splat` 0.0s/0t, `flop` 0.95s/19t, `clear` 2.75s/55t | - |
| `blown_away` | 3.80 | `once` | `impact` 0.0s/0t, `lands` 1.3s/26t, `bounce` 1.55s/31t, `up` 3.3s/66t | kagami-mochi cannon; the plugin moves the entity, the clip only tumbles in place |
| `defeat` | 4.40 | `hold` | `sits` 1.7s/34t, `lies_down` 3.0s/60t, `asleep` 3.4s/68t | ends curled asleep; no blood |

---

## 4. `winter_item_models.zip` の詳細

### 4-1. `winter_launcher_two_hand_pose.bbmodel`（未導入）
- **要素数:** 31 / **ボーン数:** 19（`player_root` → `phip_hip` → `pw_waist` → `pc_chest` → 両腕・`rig_launcher` など全身リグ構成）
- **テクスチャ:** `winter_launcher.png` (128x128)
- **アニメーション（3本）:** `idle` (1.0s, `loop`), `walk` (1.0s, `loop`), `fire` (0.4s, `once`)
- **パーツ名:** `launcher_barrel`, `launcher_heat_shield`, `launcher_shield_band_front/back`, `launcher_muzzle`, `launcher_warhead_neck/mochi/tip`, `launcher_rear_band`, `launcher_nozzle_throat/flare`, `launcher_front_sight`, `launcher_sight_mount/scope/lens`, `launcher_grip`, `launcher_support_post/handle` ほかプレイヤー胴・手足
- **注意:** BetterModel でプレイヤーへそのまま適用すると、既存の防寒着装備テクスチャ（`coat_t1` / `coat_t2`）表示と競合する可能性が高い。

### 4-2. `winter_item_resourcepack.zip` とローカル `resourcepack/` の差分（27ファイル）

> タイムスタンプ参考: PR #1 最終コミット `f8de9c2` = `2026-12-24 09:01:07 +0900` / zip 内最新エントリ = `2026-12-24 13:15:36`。
> 上書き前に必ず外観差分（特に `mochi_launcher_3d`）を目視比較すること。

| ファイルパス | zip (bytes) | local (bytes) | 備考 |
|---|---:|---:|---|
| `assets/winter/models/item/karakuri_snowman_kit_3d.json` | 27469 | 27603 | 要素数同一(22)。`thirdperson_*` の `translation.y` 微差 (3.35 vs 3.55) |
| `assets/winter/models/item/kotatsu_trap_3d.json` | 13005 | 13003 | 要素数同一(10)。`thirdperson_*` の `translation.x` 微差 (0.25 vs 1.5) |
| `assets/winter/models/item/mochi_launcher_3d.json` | 23098 | 15847 | **要確認:** zip=18パーツ（バズーカ型）, local=12パーツ（ホッパー型）。`thirdperson_*` も異なる |
| `assets/winter/textures/entity/equipment/humanoid/coat_t1.png` | 662 | 663 | 画素差分あり（サイズ同一） |
| `assets/winter/textures/entity/equipment/humanoid/coat_t2.png` | 617 | 623 | 画素差分あり（サイズ同一） |
| `assets/winter/textures/item/amazake.png` | 274 | 295 | 画素差分あり（サイズ同一） |
| `assets/winter/textures/item/firewood.png` | 343 | 353 | 画素差分あり（サイズ同一） |
| `assets/winter/textures/item/fresh_mochi.png` | 218 | 239 | 画素差分あり（サイズ同一） |
| `assets/winter/textures/item/karakuri_snowman_kit.png` | 434 | 441 | 画素差分あり（サイズ同一） |
| `assets/winter/textures/item/karakuri_snowman_kit_3d.png` | 2495 | 2446 | 画素差分あり（サイズ同一） |
| `assets/winter/textures/item/kotatsu_trap.png` | 340 | 332 | 画素差分あり（サイズ同一） |
| `assets/winter/textures/item/lobby_menu.png` | 322 | 349 | 画素差分あり（サイズ同一） |
| `assets/winter/textures/item/mochi_launcher.png` | 374 | 398 | 画素差分あり（サイズ同一） |
| `assets/winter/textures/item/mochi_launcher_3d.png` | 2619 | 1675 | **要確認:** 上記JSONに対応する128x128テクスチャ（画素差分大） |
| `assets/winter/textures/item/oden.png` | 331 | 342 | 画素差分あり（サイズ同一） |
| `assets/winter/textures/item/repair_kit.png` | 310 | 327 | 画素差分あり（サイズ同一） |
| `assets/winter/textures/item/roasted_mochi.png` | 275 | 290 | 画素差分あり（サイズ同一） |
| `assets/winter/textures/item/roasted_sweet_potato.png` | 271 | 306 | 画素差分あり（サイズ同一） |
| `assets/winter/textures/item/scrap.png` | 342 | 392 | 画素差分あり（サイズ同一） |
| `assets/winter/textures/item/setup_wand.png` | 276 | 325 | 画素差分あり（サイズ同一） |
| `assets/winter/textures/item/snow_vegetable.png` | 369 | 404 | 画素差分あり（サイズ同一） |
| `assets/winter/textures/item/supreme_nabe.png` | 407 | 430 | 画素差分あり（サイズ同一） |
| `assets/winter/textures/item/tonjiru.png` | 376 | 387 | 画素差分あり（サイズ同一） |
| `assets/winter/textures/item/winter_coat_t1.png` | 359 | 383 | 画素差分あり（サイズ同一） |
| `assets/winter/textures/item/winter_coat_t2.png` | 439 | 486 | 画素差分あり（サイズ同一） |
| `assets/winter/textures/item/yaminabe.png` | 403 | 400 | 画素差分あり（サイズ同一） |
| `glyph-overrides.json` | 350 | 339 | JSON内容は実質同一 |

---

## 5. 実装候補と設計方針（優先度順）

`AGENTS.md` の制約（**単一共有スケジューラ集約・毎tickエンティティ個別タスク禁止・`winter_session_id` 一括削除・MVP優先**）を守った実装案です。

### 優先度：高

#### ① 雪鬼の多段演出・吹雪ブレス・ガード駆け引き
- **対象資産:**
  - 出現: `spawn_start` → `spawn_emerge` → `spawn_roar` → `spawn_end`
  - 雪玉投擲: `snow_collect_start/loop/end` → `snowball_form` → `snowball_lift` → `snowball_aim` → `snowball_throw`（`release` 0.55s で発射）＋ `giant_snowball` の `burst`（16tick）
  - 新スキル: `blizzard_charge` → `blizzard_release`（`mouth_center` から `mouth_forward` 方向へコーン状冷気・体温低下）、`rage_start`（HP50%以下でフェーズ2移行）
  - 餅詰まり駆け引き: `guard`（口ガード中は餅詰まり無効）→ `guard_break`（一定ダメージで口露出）
  - 撃破→立春接続: `defeat_start` → `defeat_kneel` → `defeat_collapse` → `defeat_end`（穏やかな寝顔で止めて立春フェードへ）
- **変更対象ファイル:**
  - `src/main/resources/config/models.yml`（未登録アニメのキー追加）
  - `src/main/kotlin/jp/contest/winter/combat/CombatServiceImpl.kt`（`EnemyRuntimeState` に `pendingAnimQueue` 等の遷移キューを追加し、既存10tickループで進行）
  - `src/main/kotlin/jp/contest/winter/display/DefaultDisplayFacade.kt`（`giant_snowball` 着弾時に `burst` 再生→16tick後に `removePropModel`）

#### ② 表情オーバーレイ（`expr_*`）対応
- **対象資産:** `winter_bandit*` 11種、`yukioni` 14種の `expr_*`
- **現状の制約:** `BetterModelBridge.kt` の `playOnTracker` は直前のカスタムアニメを停止して単一 `priority(10)`・`override(true)` で再生する構造。
- **変更対象ファイル:**
  - `src/main/kotlin/jp/contest/winter/display/bettermodel/ModelBridge.kt` / `BetterModelBridge.kt` / `NoOpModelBridge.kt`（`playOverlayAnimation` を追加、`priority(20)`・`override(false)` で顔ボーンだけ重ね再生）
  - `src/main/kotlin/jp/contest/winter/display/bettermodel/AnimationPlaybackTracker.kt`（ベース用とオーバーレイ用の2スロットに分離）
  - `src/main/kotlin/jp/contest/winter/combat/CombatServiceImpl.kt`（開口・餅詰まり・炎上・撃破・怒り時に表情を切り替え）

#### ③ 「ずんだ餅弾」の追加（`zunda_stuck` + `zunda_splat`）
- **対象資産:** 全敵の `zunda_stuck`、`props/zunda_splat.bbmodel`
- **変更対象ファイル:**
  - `src/main/kotlin/jp/contest/winter/api/Ids.kt`（`ItemId` 追加は契約変更のため要合意）または既存弾薬拡張
  - `src/main/kotlin/jp/contest/winter/combat/CombatModels.kt`（`MochiAmmoType.ZUNDA` 追加）
  - `src/main/kotlin/jp/contest/winter/combat/MochiLauncherHandler.kt` / `CombatServiceImpl.kt`（命中時に `zunda_stuck` + 足元 `zunda_splat` を展開、強スロウ・弱体化を付与）
  - `src/main/resources/config/models.yml`（`prop-bindings` と敵 `animations` に `zunda_stuck` を追加）
  - `src/main/resources/config/recipes.yml`（例: `SNOW_VEGETABLE` + `FRESH_MOCHI`）

### 優先度：中

#### ④ 盗む・逃げる泥棒AI ＋ 落下プロップ
- **対象資産:** `winter_bandit_firewood` / `winter_bandit_food` の `steal`, `pickup`, `carry_*`, `escape`, `found_food`, `drop_firewood` / `drop_food`, `state_loaded` / `state_unloaded`、`furoshiki_food`, `loot_sack`, `rice_bale`
- **実装案:** 資材置き場や鍋付近で `steal` → `carry_run` で逃走し、焼き餅弾や餅詰まりで `drop_special` → `state_unloaded` へ移行して足元に落下プロップ（`winter_session_id` 付き）＋回収アイテムを出す。

#### ⑤ `mochi_launcher_3d.json`（18パーツ版）の比較検証と `winter_launcher_two_hand_pose.bbmodel`
- `mochi_launcher_3d.json`（zip版18パーツ vs ローカル版12パーツ）はゲーム内で視認性・一人称/三人称の持ち位置を確認して採否を決める。
- `winter_launcher_two_hand_pose.bbmodel` は防寒着（`coat_t1` / `coat_t2`）装備表示と競合する恐れがあるため、適用前に互換検証を行うこと。

#### ⑥ 吹き飛ばし演出（`blown_away` → `recover`）
- **対象資産:** `blown_away`, `recover`, `knockback`, `stumble`
- **実装案:** 雪上軽トラ突撃や焼き餅弾・将来の鏡餅キャノン命中時にサーバー側で `velocity` を付与しつつ再生。`winter_bandit_firewood/food` の `recover` 1.3s 以降に荷がモデル上で消えるため、そのタイミングで落下アイテムをスポーンする。

### 優先度：低（MVP後・方針準拠）

#### ⑦ ソリ強奪部隊（`winter_bandit_sled` + `bandit_sled`）
- 第2節・正月の特殊ウェーブ向けに、引き手（`rope_end`）と荷台（`rope_attach`）をペア運用。
- 引き手を餅詰まりで止めると `release_rope` → `overturn` → `unload` で大量ドロップするギミック。
- 地形追従・2エンティティ同期が必要なため MVP 後の拡張推奨。

#### ⑧ `mochi_stretched.bbmodel` / `mochi_foot_splat` の `idle` 移行
- `mochi_foot_splat` は `land`（9tick）後に `idle` へ切り替えるだけで自然になる。
- `mochi_stretched` はスケールキーフレームの BetterModel 3.x 実機挙動を確認してから `BlockDisplay` 置換を検討する。

#### ⑨ `winter_bear.bbmodel`（冬熊）
- 裏山の縄張りを守る冬熊に使用。`stand_up` → `roar` の咆哮中に口を狙える。

---

## 6. 他のエージェントが作業する際のチェックリスト
- [ ] `api/` パッケージ（`ItemId` 等）を変更する場合は、影響パッケージを明示して事前合意を取る。
- [ ] `models.yml` に新規アニメーションキーを追加する際は、実ファイル（`assets/bettermodel/` または `docs/models/model_spec.json`）の名前と完全一致させる。
- [ ] プラグインが新規生成するプロップ・Display・落下エンティティには必ず `PdcKeys.SESSION_ID` を付与する。
- [ ] 毎tickのエンティティ個別 `BukkitRunnable` を追加しない（既存の10tick / 2tick共有スケジューラへ集約）。
- [ ] `resourcepack/` を変更した場合は `python3 scripts/validate_rp.py`、コード変更後は `./gradlew build` を通す。
