package jp.contest.winter.setup

import io.papermc.paper.dialog.Dialog
import io.papermc.paper.registry.data.dialog.ActionButton
import io.papermc.paper.registry.data.dialog.DialogBase
import io.papermc.paper.registry.data.dialog.action.DialogAction
import io.papermc.paper.registry.data.dialog.body.DialogBody
import io.papermc.paper.registry.data.dialog.type.DialogType
import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.shrine.shrineFrontYaw
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.api.ZoneId
import jp.contest.winter.world.HearthRegion
import jp.contest.winter.ui.dialog.DialogLayout
import jp.contest.winter.ui.hud.UiGlyphs
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Sound
import org.bukkit.entity.Player
import kotlin.math.floor

/**
 * 管理者向けゲーム内セットアップ Dialog（設備配置・ワンド・ゾーン・破壊エリア・4ワールド割当・可視化・検証）。
 */
class SetupDialog(
    private val configManager: MapConfigManager,
    private val wandController: SetupWandController
) {
    private val mm = MiniMessage.miniMessage()

    private fun hasAdmin(player: Player): Boolean =
        player.isOp || player.hasPermission("winter.admin")

    fun resolveTargetAnchor(player: Player) = configManager.at(player.location).local(rawTarget(player))

    fun rawTarget(player: Player): AnchorPoint {
        val targetBlock = player.getTargetBlockExact(6)
        return if (targetBlock != null && !targetBlock.type.isAir) {
            AnchorPoint(
                x = targetBlock.x + 0.5,
                y = targetBlock.y + 1.0,
                z = targetBlock.z + 0.5,
                yaw = player.location.yaw,
                pitch = 0f
            )
        } else {
            val loc = player.location
            AnchorPoint(
                x = floor(loc.x) + 0.5,
                y = loc.y,
                z = floor(loc.z) + 0.5,
                yaw = loc.yaw,
                pitch = 0f
            )
        }
    }

    private fun fmt(a: AnchorPoint?): String =
        if (a == null) "<gray>[未設定]</gray>"
        else "<green>(${a.x.toInt()},${a.y.toInt()},${a.z.toInt()})</green>"

    fun addSpawn(player: Player, kind: PointKind) {
        val loc = configManager.local(player.location)
        val point = AnchorPoint(loc.x, loc.y, loc.z, loc.yaw).centered()
        val reason = configManager.spawnExclusion(kind, point, player.world)
        configManager.addSpawn(kind, point)
        player.sendMessage(mm.deserialize("<green>${kind.label}を登録しました ${point.coordinates()}</green>"))
        if (reason != null) player.sendMessage(mm.deserialize("<red>[警告: $reason] スポーンから除外されます。</red>"))
    }

    fun placeShrineBox(player: Player, replaceFirst: Boolean): Boolean {
        val anchor = resolveTargetAnchor(player).copy(yaw = shrineFrontYaw(player.location.yaw))
        if (!configManager.placeShrineBox(anchor, player.world, replaceFirst)) {
            player.sendMessage(mm.deserialize("<red>この位置にはすでに設備があります。</red>"))
            return false
        }
        notifySaved(player, "賽銭箱", anchor)
        return true
    }

    private fun spawnSummary(player: Player, kind: PointKind): String {
        val points = configManager.points(kind)
        if (kind == PointKind.BEAR && points.isEmpty()) return "冬熊 0件（自然出現なし）"
        val reasons = points.mapNotNull { configManager.spawnExclusion(kind, it, player.world) }
        val warnings = reasons.groupingBy { it }.eachCount().entries.joinToString(" ") { (reason, n) -> "$reason ${n}件" }
        val empty = if (points.size == reasons.size) " 有効地点なし" else ""
        return "${kind.label} ${points.size}件 <red>$warnings$empty</red>"
    }

    fun openMain(player: Player) {
        if (!hasAdmin(player)) {
            player.sendMessage(mm.deserialize("<red>管理者権限（OP または winter.admin）が必要です。</red>"))
            return
        }
        val report = configManager.validate()
        val summary = if (report.isReady) {
            "<green>✔ 必須設定は完了しています</green>"
        } else {
            "<red>⚠ 未設定の必須項目が ${report.errors.size} 件あります</red>"
        }

        val header = Component.empty()
            .append(UiGlyphs.glyph(UiGlyphs.ICON_FLAME))
            .append(mm.deserialize(" <gold><bold>【マップ・設備セットアップ】</bold></gold>"))

        val buttons = listOf(
            btn("<gold>スポーン地点の可視化：${if (wandController.visualizer.enabled(player)) "ON" else "OFF"}</gold>",
                "<gray>足元リングと柱を3分間表示</gray>") { wandController.visualize(it) },
            btn("<gold>設備の座標設定</gold>", "<gray>鍋・大囲炉裏・管理盤・温度計・布団等</gray>") { p -> openStations(p) },
            btn("<yellow>範囲選択ワンドを受取る</yellow>", "<gray>左クリック pos1 / 右クリック pos2</gray>") { p ->
                wandController.giveWand(p)
            },
            btn("<aqua>ゾーン＆破壊エリア登録</aqua>", "<gray>WorldEdit またはワンドの選択範囲を温度ゾーン/修復範囲として保存</gray>") { p -> openRegions(p) },
            btn("<light_purple>4ワールド割当</light_purple>", "<gray>師走・正月・節分・立春のワールド設定</gray>") { p -> openWorlds(p) },
            btn("<green>全設定ポイント可視化</green>", "<gray>10秒間パーティクル＆ラベル表示</gray>") { p ->
                wandController.previewAllPoints(p)
            },
            btn("<white>設定チェック実行</white>", "<gray>不足している必須・推奨項目を一覧表示</gray>") { p ->
                sendValidationReport(p)
            },
            btn(
                "<gold>門前交渉イベント：${if (configManager.gateNegotiationEnabled) "ON" else "OFF"}</gold>",
                "<gray>クリックで設定を切り替えて保存します</gray>"
            ) { p ->
                if (!configManager.setGateNegotiationEnabled(!configManager.gateNegotiationEnabled)) {
                    p.sendMessage(mm.deserialize("<red>門前交渉イベントの設定を保存できませんでした。</red>"))
                }
                openMain(p)
            }
        )

        val closeBtn = ActionButton.builder(mm.deserialize("<gray>閉じる</gray>"))
            .width(DialogLayout.BUTTON_WIDTH_SMALL)
            .build()

        player.showDialog(
            Dialog.create { builder ->
                builder.empty()
                    .base(
                        DialogBase.builder(header)
                            .canCloseWithEscape(true)
                            .pause(false)
                            .afterAction(DialogBase.DialogAfterAction.CLOSE)
                            .body(
                                listOf(
                                    DialogBody.plainMessage(
                                        mm.deserialize(
                                            "$summary\n${spawnSummary(player, PointKind.BANDIT)}\n${spawnSummary(player, PointKind.ONI)}\n${spawnSummary(player, PointKind.BEAR)}\n" +
                                                "<gray>現在ワールド: ${player.world.name}\n敵は足元、設備は視線先または足元に登録します。</gray>"
                                        )
                                    )
                                )
                            )
                            .build()
                    )
                    .type(
                        DialogType.multiAction(buttons)
                            .exitAction(closeBtn)
                            .columns(DialogLayout.COLUMNS_TWO)
                            .build()
                    )
            }
        )
    }

    private fun confirmClear(player: Player, kind: PointKind) {
        val points = configManager.points(kind)
        val buttons = listOf(
            btn("<red>全削除する</red>", "元に戻せません") { p ->
                if (points == configManager.points(kind)) configManager.removePoints(kind, null, p.world)
                else p.sendMessage(Component.text("登録内容が変わったため中止しました。"))
                openStations(p)
            },
            btn("キャンセル", "設備設定に戻る") { openStations(it) }
        )
        player.showDialog(Dialog.create { builder ->
            builder.empty().base(DialogBase.builder(Component.text("${kind.label} ${points.size}件を全削除しますか？"))
                .canCloseWithEscape(true).pause(false).afterAction(DialogBase.DialogAfterAction.CLOSE).build())
                .type(DialogType.multiAction(buttons).columns(DialogLayout.COLUMNS_TWO).build())
        })
    }

    fun openStations(player: Player) {
        if (!hasAdmin(player)) return
        val a = configManager.currentConfig.mapAnchors
        val nabe = a.nabePots.firstOrNull()?.point
        val thermo = a.gateThermometers.firstOrNull()?.point
        val baseSpawn = a.playerSpawns.firstOrNull()

        val region = configManager.hearthRegion
        val regionLabel = if (configManager.explicitHearthRegion != null) {
            "<green>${region.formatSize()}</green> <gray>${region.formatRange()}</gray>"
        } else {
            "<yellow>${region.formatSize()} (自動フォールバック)</yellow> <gray>${region.formatRange()}</gray>"
        }
        val buttons = listOf(
            btn("<gold>大囲炉裏</gold> ${fmt(a.hearth)}", "<gray>ここを大囲炉裏の中心に設定</gray>") { p ->
                val loc = resolveTargetAnchor(p)
                configManager.setHearth(loc, p.world)
                notifySaved(p, "大囲炉裏", loc)
                openStations(p)
            },
            btn("<gold>WorldEditから大囲炉裏領域を設定</gold>", "<gray>現在の領域: ${region.formatSize()} / 選択範囲を登録</gray>") { p ->
                tryRegisterHearthRegionFromSelection(p) { openStations(it) }
            },
            btn("<gold>調理鍋 (Nabe)</gold> ${fmt(nabe)}", "<gray>即座に鍋を配置・再生成</gray>") { p ->
                val loc = resolveTargetAnchor(p)
                configManager.setNabe(loc, p.world)
                notifySaved(p, "調理鍋", loc)
                openStations(p)
            },
            btn("<gold>餅つき臼</gold> ${fmt(configManager.mochiUsuAnchor)}", "<gray>即座に臼を配置・再生成</gray>") { p ->
                val loc = resolveTargetAnchor(p)
                configManager.setMochiUsu(loc, p.world)
                notifySaved(p, "餅つき臼", loc)
                openStations(p)
            },
            btn("<gold>賽銭箱</gold> ${fmt(configManager.shrineBoxes.firstOrNull())}", "<gray>見ている場所に賽銭箱を配置</gray>") { p ->
                placeShrineBox(p, replaceFirst = true)
                openStations(p)
            },
            btn("<yellow>修復資材置き場</yellow> ${fmt(a.repairDepot)}", "<gray>資材納品ポイントを配置</gray>") { p ->
                val loc = resolveTargetAnchor(p)
                configManager.setRepairDepot(loc, p.world)
                notifySaved(p, "修復資材置き場", loc)
                openStations(p)
            },
            btn("<aqua>拠点管理盤</aqua> ${fmt(configManager.dashboardAnchor)}", "<gray>専用管理盤 Interaction を配置</gray>") { p ->
                val loc = resolveTargetAnchor(p)
                configManager.setDashboard(loc, p.world)
                notifySaved(p, "拠点管理盤", loc)
                openStations(p)
            },
            btn("<aqua>拠点車庫 (Garage)</aqua> ${fmt(configManager.garageAnchor)}", "<gray>雪上軽トラの召喚・駐車車庫を設定</gray>") { p ->
                val loc = resolveTargetAnchor(p)
                configManager.setGarage(loc, p.world)
                notifySaved(p, "拠点車庫", loc)
                openStations(p)
            },
            btn("<aqua>ゲート温度計</aqua> ${fmt(thermo)}", "<gray>耐寒診断 Interaction を配置</gray>") { p ->
                val loc = resolveTargetAnchor(p)
                configManager.setThermometer(loc, p.world)
                notifySaved(p, "ゲート温度計", loc)
                openStations(p)
            },
            btn("<white>ロビー待機所</white> ${fmt(a.lobbySpawn)}", "<gray>ロビースポーンを設定</gray>") { p ->
                val loc = rawTarget(p)
                configManager.setLobbySpawn(loc)
                notifySaved(p, "ロビー待機所", loc)
                openStations(p)
            },
            btn("<green>拠点スポーン</green> ${fmt(baseSpawn)}", "<gray>試合開始スポーンを設定</gray>") { p ->
                val loc = resolveTargetAnchor(p)
                configManager.setBaseSpawn(loc)
                notifySaved(p, "拠点スポーン", loc)
                openStations(p)
            },
            btn("<light_purple>布団を追加</light_purple> <gray>(${a.futons.size}個)</gray>", "<gray>就寝 Interaction を追加</gray>") { p ->
                val loc = resolveTargetAnchor(p)
                configManager.addFuton(loc, p.world)
                notifySaved(p, "布団を追加", loc)
                openStations(p)
            },
            btn("<red>野盗スポーン追加</red> (${configManager.spawns.bandits.size}件)", "足元を登録") { p ->
                addSpawn(p, PointKind.BANDIT)
                openStations(p)
            },
            btn("<light_purple>雪鬼スポーン追加</light_purple> (${configManager.spawns.oni.size}件)", "足元を登録") { p ->
                addSpawn(p, PointKind.ONI)
                openStations(p)
            },
            btn("<green>冬熊スポーン追加</green> (${configManager.spawns.bears.size}件)", "裏山の足元を登録") { p ->
                addSpawn(p, PointKind.BEAR)
                openStations(p)
            },
            *PointKind.entries.map { kind ->
                btn("<red>${kind.label}を全削除…</red>", "確認画面を開きます") { p -> confirmClear(p, kind) }
            }.toTypedArray(),
            btn("<gray>← 戻る</gray>", "<gray>セットアップメニューへ戻る</gray>") { p -> openMain(p) }
        )

        val closeBtn = ActionButton.builder(mm.deserialize("<gray>閉じる</gray>"))
            .width(DialogLayout.BUTTON_WIDTH_SMALL)
            .build()

        player.showDialog(
            Dialog.create { builder ->
                builder.empty()
                    .base(
                        DialogBase.builder(mm.deserialize("<gold><bold>【設備の座標設定】</bold></gold>"))
                            .canCloseWithEscape(true)
                            .pause(false)
                            .afterAction(DialogBase.DialogAfterAction.CLOSE)
                            .body(
                                listOf(
                                    DialogBody.plainMessage(
                                        mm.deserialize(
                                            "<gray>大囲炉裏領域:</gray> $regionLabel\n" +
                                                "<gray>ボタンを押すと見ているブロック上（なければ足元）へ即時配置・保存されます。</gray>"
                                        )
                                    )
                                )
                            )
                            .build()
                    )
                    .type(
                        DialogType.multiAction(buttons)
                            .exitAction(closeBtn)
                            .columns(DialogLayout.COLUMNS_TWO)
                            .build()
                    )
            }
        )
    }

    private fun resolveSelectionOrNotify(player: Player): ResolvedSelection? {
        val wandBox = wandController.getSelectionBox(player.uniqueId)
        val weResult = WorldEditSelectionBridge.readSelection(player)
        return WorldEditSelectionBridge.resolveZoneSelection(wandBox, weResult) ?: run {
            val detail = mm.escapeTags(WorldEditSelectionBridge.buildMissingSelectionMessage(weResult))
            player.sendMessage(mm.deserialize("<red>$detail</red>"))
            null
        }
    }

    fun openRegions(player: Player) {
        if (!hasAdmin(player)) return
        val wandBox = wandController.getSelectionBox(player.uniqueId)
        val weResult = WorldEditSelectionBridge.readSelection(player)
        val resolved = WorldEditSelectionBridge.resolveZoneSelection(wandBox, weResult)
        val selText = if (resolved != null) {
            val rangeText = WorldEditSelectionBridge.formatBox(resolved.box)
            val providerLabel = mm.escapeTags(resolved.providerLabel)
            "<green>$rangeText</green> <gray>(取得元: $providerLabel)</gray>"
        } else {
            val hint = mm.escapeTags(WorldEditSelectionBridge.buildMissingSelectionMessage(weResult))
            "<yellow>$hint</yellow>"
        }

        fun zoneBtn(zone: ZoneId): ActionButton =
            btn("<aqua>${zone.displayName} (${zone.name})</aqua>", "<gray>選択範囲を温度ゾーンとして保存</gray>") { p ->
                val sel = resolveSelectionOrNotify(p)
                if (sel != null) {
                    configManager.setZone(zone, configManager.localBox(p.location, sel.box))
                    val rangeText = WorldEditSelectionBridge.formatBox(sel.box)
                    val providerLabel = mm.escapeTags(sel.providerLabel)
                    p.playSound(p.location, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.2f)
                    p.sendMessage(
                        mm.deserialize(
                            "<green>[Setup]</green> ゾーン <aqua>${zone.displayName}</aqua> を保存しました。" +
                                " <gray>(取得元: $providerLabel / 範囲: $rangeText)</gray>"
                        )
                    )
                }
                openRegions(p)
            }

        val hearthRegion = configManager.hearthRegion
        val hearthRegionInfo = if (configManager.explicitHearthRegion != null) {
            "<green>${hearthRegion.formatRange()}</green> <gray>(${hearthRegion.formatSize()})</gray>"
        } else {
            "<yellow>${hearthRegion.formatRange()}</yellow> <gray>(${hearthRegion.formatSize()} / 自動3×2×3)</gray>"
        }

        val buttons = listOf(
            btn("<gold>WorldEdit選択範囲から大囲炉裏領域を設定</gold>", "<gray>大囲炉裏の複数ブロック領域を保存（未選択時はワンド/pos1-pos2）</gray>") { p ->
                tryRegisterHearthRegionFromSelection(p) { openRegions(it) }
            },
            btn("<red>大囲炉裏領域をリセット</red>", "<gray>明示設定を削除し hearthCenter 基準 3×2×3 に戻す</gray>") { p ->
                configManager.clearHearthRegion(p.world)
                p.playSound(p.location, Sound.BLOCK_NOTE_BLOCK_BASS, 0.8f, 1.0f)
                p.sendMessage(mm.deserialize("<yellow>[Setup]</yellow> 大囲炉裏領域をリセットしました（3×2×3 自動フォールバック）。"))
                openRegions(p)
            },
            zoneBtn(ZoneId.MOUNTAIN),
            zoneBtn(ZoneId.BASE_TOWN),
            zoneBtn(ZoneId.BRIDGE_RIVER),
            zoneBtn(ZoneId.CITY),
            zoneBtn(ZoneId.CAVE),
            btn("<gold>破壊エリアを追加</gold> <gray>(${configManager.namedDestructibles.size}件)</gray>", "<gray>選択範囲を自動修復対象に追加</gray>") { p ->
                val sel = resolveSelectionOrNotify(p)
                if (sel != null) {
                    val name = "area_${configManager.namedDestructibles.size + 1}"
                    configManager.addDestructibleRegion(name, configManager.localBox(p.location, sel.box))
                    val rangeText = WorldEditSelectionBridge.formatBox(sel.box)
                    val providerLabel = mm.escapeTags(sel.providerLabel)
                    p.playSound(p.location, Sound.BLOCK_WOOD_PLACE, 0.8f, 1.2f)
                    p.sendMessage(
                        mm.deserialize(
                            "<green>[Setup]</green> 破壊エリア <yellow>$name</yellow> を追加しました。" +
                                " <gray>(取得元: $providerLabel / 範囲: $rangeText)</gray>"
                        )
                    )
                }
                openRegions(p)
            },
            btn("<yellow>破壊エリア可視化 (10秒)</yellow>", "<gray>登録済み破壊エリアをパーティクル表示</gray>") { p ->
                wandController.previewDestructibles(p)
            },
            btn("<gray>← 戻る</gray>", "<gray>セットアップメニューへ戻る</gray>") { p -> openMain(p) }
        )

        val closeBtn = ActionButton.builder(mm.deserialize("<gray>閉じる</gray>"))
            .width(DialogLayout.BUTTON_WIDTH_SMALL)
            .build()

        player.showDialog(
            Dialog.create { builder ->
                builder.empty()
                    .base(
                        DialogBase.builder(mm.deserialize("<aqua><bold>【ゾーン＆破壊エリア登録】</bold></aqua>"))
                            .canCloseWithEscape(true)
                            .pause(false)
                            .afterAction(DialogBase.DialogAfterAction.CLOSE)
                            .body(
                                listOf(
                                    DialogBody.plainMessage(
                                        mm.deserialize(
                                            "<gray>現在の選択範囲:</gray> $selText\n" +
                                                "<gray>大囲炉裏領域:</gray> $hearthRegionInfo"
                                        )
                                    )
                                )
                            )
                            .build()
                    )
                    .type(
                        DialogType.multiAction(buttons)
                            .exitAction(closeBtn)
                            .columns(DialogLayout.COLUMNS_TWO)
                            .build()
                    )
            }
        )
    }

    fun openWorlds(player: Player) {
        if (!hasAdmin(player)) return
        val worlds = configManager.currentConfig.mapAnchors.worlds

        fun stageBtn(stage: SeasonStage): ActionButton {
            val current = worlds[stage] ?: stage.worldName
            return btn("<aqua>${stage.displayName}</aqua> <gray>[$current]</gray>", "<gray>現在ワールド '${player.world.name}' を割当</gray>") { p ->
                configManager.setWorld(stage, p.world.name)
                p.playSound(p.location, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.3f)
                p.sendMessage(mm.deserialize("<green>[Setup]</green> ${stage.displayName} → <white>${p.world.name}</white> に設定しました。"))
                openWorlds(p)
            }
        }

        val buttons = listOf(
            stageBtn(SeasonStage.SHIWASU),
            stageBtn(SeasonStage.SHOGATSU),
            stageBtn(SeasonStage.SETSUBUN),
            stageBtn(SeasonStage.RISSHUN),
            btn("<gold><bold>全4節を現在ワールドに一括設定</bold></gold>", "<gray>1ワールドでテストする場合に最適</gray>") { p ->
                configManager.setAllWorlds(p.world.name)
                p.playSound(p.location, Sound.BLOCK_BELL_USE, 0.8f, 1.25f)
                p.sendMessage(mm.deserialize("<gold>[Setup]</gold> 全4節を <white>${p.world.name}</white> に一括設定しました！"))
                openWorlds(p)
            },
            btn("<gray>← 戻る</gray>", "<gray>セットアップメニューへ戻る</gray>") { p -> openMain(p) }
        )

        val closeBtn = ActionButton.builder(mm.deserialize("<gray>閉じる</gray>"))
            .width(DialogLayout.BUTTON_WIDTH_SMALL)
            .build()

        player.showDialog(
            Dialog.create { builder ->
                builder.empty()
                    .base(
                        DialogBase.builder(mm.deserialize("<light_purple><bold>【4ワールド割当】</bold></light_purple>"))
                            .canCloseWithEscape(true)
                            .pause(false)
                            .afterAction(DialogBase.DialogAfterAction.CLOSE)
                            .body(
                                listOf(
                                    DialogBody.plainMessage(
                                        mm.deserialize("<gray>現在いるワールド:</gray> <white><bold>${player.world.name}</bold></white>")
                                    )
                                )
                            )
                            .build()
                    )
                    .type(
                        DialogType.multiAction(buttons)
                            .exitAction(closeBtn)
                            .columns(DialogLayout.COLUMNS_TWO)
                            .build()
                    )
            }
        )
    }

    fun sendValidationReport(player: Player) {
        val report = configManager.validate()
        if (report.isReady && report.warnings.isEmpty()) {
            player.sendMessage(mm.deserialize("<green><bold>[設定チェック OK]</bold></green> すべての必須・推奨項目が揃っています！"))
            return
        }
        val sb = StringBuilder()
        sb.append(
            if (report.isReady) "<yellow><bold>[設定チェック: 開始可能]</bold></yellow>\n"
            else "<red><bold>[設定チェック: 不足あり]</bold></red>\n"
        )
        report.errors.forEach { sb.append("<red>✖ [必須] $it</red>\n") }
        report.warnings.forEach { sb.append("<yellow>△ [推奨] $it</yellow>\n") }
        player.sendMessage(mm.deserialize(sb.toString().trimEnd()))
    }

    private fun tryRegisterHearthRegionFromSelection(player: Player, onDone: (Player) -> Unit) {
        val weResult = WorldEditSelectionBridge.readSelection(player)
        val manualBox = configManager.getHearthManualSelection(player.uniqueId)?.toBoundingBox3i()
        val wandBox = wandController.getSelectionBox(player.uniqueId)
        val resolved = WorldEditSelectionBridge.resolveZoneSelection(manualBox ?: wandBox, weResult)
        if (resolved == null) {
            val detail = mm.escapeTags(WorldEditSelectionBridge.buildMissingSelectionMessage(weResult))
            player.sendMessage(
                mm.deserialize(
                    "<red>$detail</red>\n<gray>または /winter setup set hearth_pos1 / hearth_pos2 で2点指定できます。</gray>"
                )
            )
            onDone(player)
            return
        }
        val region = HearthRegion.fromBox(configManager.localBox(player.location, resolved.box))
        val providerLabel = mm.escapeTags(resolved.providerLabel)
        if (region.isOversized()) {
            confirmOversizeHearthRegion(player, region, providerLabel, onDone)
            return
        }
        configManager.setHearthRegion(region, player.world)
        player.playSound(player.location, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.85f, 1.25f)
        player.sendMessage(
            mm.deserialize(
                "<green>[Setup]</green> 大囲炉裏領域を保存しました: <white>${region.formatRange()}</white> " +
                    "<gray>(サイズ: ${region.formatSize()} / 取得元: $providerLabel)</gray>"
            )
        )
        onDone(player)
    }

    private fun confirmOversizeHearthRegion(
        player: Player,
        region: HearthRegion,
        providerLabel: String,
        onDone: (Player) -> Unit
    ) {
        val confirmBtn = ActionButton.builder(mm.deserialize("<red><bold>このまま登録する</bold></red>"))
            .width(DialogLayout.BUTTON_WIDTH_MEDIUM)
            .action(
                DialogAction.customClick(
                    { _, audience ->
                        val p = audience as? Player ?: return@customClick
                        configManager.setHearthRegion(region, p.world)
                        p.playSound(p.location, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.85f, 1.1f)
                        p.sendMessage(
                            mm.deserialize(
                                "<gold>[Setup]</gold> 大型の大囲炉裏領域を登録しました: <white>${region.formatRange()}</white> " +
                                    "<gray>(サイズ: ${region.formatSize()} / 取得元: $providerLabel)</gray>"
                            )
                        )
                        onDone(p)
                    },
                    DialogLayout.freshOptions()
                )
            )
            .build()
        val cancelBtn = ActionButton.builder(mm.deserialize("<gray>キャンセル</gray>"))
            .width(DialogLayout.BUTTON_WIDTH_SMALL)
            .action(
                DialogAction.customClick(
                    { _, audience ->
                        (audience as? Player)?.let(onDone)
                    },
                    DialogLayout.freshOptions()
                )
            )
            .build()
        player.showDialog(
            Dialog.create { builder ->
                builder.empty()
                    .base(
                        DialogBase.builder(mm.deserialize("<red><bold>⚠ 過大な領域サイズの確認</bold></red>"))
                            .canCloseWithEscape(true)
                            .pause(false)
                            .afterAction(DialogBase.DialogAfterAction.CLOSE)
                            .body(
                                listOf(
                                    DialogBody.plainMessage(
                                        mm.deserialize(
                                            "<yellow>選択された大囲炉裏領域のサイズが大きすぎます（一辺 ${HearthRegion.OVERSIZE_WARN_THRESHOLD} ブロック超）。</yellow>\n" +
                                                "<white>範囲: ${region.formatRange()}</white>\n" +
                                                "<white>サイズ: ${region.formatSize()}</white> <gray>(取得元: $providerLabel)</gray>\n" +
                                                "<gray>誤選択でないか確認してください。</gray>"
                                        )
                                    )
                                )
                            )
                            .build()
                    )
                    .type(DialogType.confirmation(confirmBtn, cancelBtn))
            }
        )
    }

    private fun notifySaved(player: Player, label: String, anchor: AnchorPoint) {
        player.playSound(player.location, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.85f, 1.3f)
        player.sendMessage(
            mm.deserialize("<green>[Setup]</green> $label を <white>(${anchor.x.toInt()}, ${anchor.y.toInt()}, ${anchor.z.toInt()})</white> に保存＆即時配置しました。")
        )
    }

    private fun btn(label: String, tooltip: String, onClick: (Player) -> Unit): ActionButton =
        ActionButton.builder(mm.deserialize(label))
            .tooltip(mm.deserialize(tooltip))
            .width(DialogLayout.BUTTON_WIDTH_WIDE)
            .action(
                DialogAction.customClick(
                    { _, audience ->
                        val p = audience as? Player ?: return@customClick
                        if (!hasAdmin(p)) {
                            p.sendMessage(mm.deserialize("<red>管理者権限が必要です。</red>"))
                            return@customClick
                        }
                        if (!wandController.available()) {
                            p.sendMessage(Component.text("セットアップはロビーで操作してください。"))
                            return@customClick
                        }
                        onClick(p)
                    },
                    DialogLayout.freshOptions()
                )
            )
            .build()
}
