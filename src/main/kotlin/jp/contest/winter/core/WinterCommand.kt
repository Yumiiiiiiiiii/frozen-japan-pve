package jp.contest.winter.core

import com.mojang.brigadier.Command
import com.mojang.brigadier.LiteralMessage
import com.mojang.brigadier.arguments.DoubleArgumentType
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.LongArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.context.CommandContext
import io.papermc.paper.command.brigadier.CommandSourceStack
import io.papermc.paper.command.brigadier.Commands
import io.papermc.paper.dialog.Dialog
import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.EnemyType
import jp.contest.winter.api.FadeStyle
import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.api.SkillId
import jp.contest.winter.api.ThawSource
import jp.contest.winter.api.TimePreset
import jp.contest.winter.api.ToastPriority
import jp.contest.winter.api.WinterServices
import jp.contest.winter.api.ZoneId
import jp.contest.winter.combat.AllySummonService
import jp.contest.winter.combat.AllyType
import jp.contest.winter.combat.CombatServiceImpl
import jp.contest.winter.combat.KotatsuTrapService
import jp.contest.winter.cooking.MochiUsuStation
import jp.contest.winter.cooking.NabeStationService
import jp.contest.winter.display.HearthVisualService
import jp.contest.winter.display.bettermodel.BetterModelAssetDeployer
import jp.contest.winter.display.bettermodel.ModelBridge
import jp.contest.winter.display.bettermodel.ModelConfig
import jp.contest.winter.world.HearthRegion
import jp.contest.winter.world.HearthTemplateManager
import jp.contest.winter.resourcepack.ResourcePackService
import jp.contest.winter.setup.MapConfigManager
import jp.contest.winter.setup.SetupDialog
import jp.contest.winter.setup.PointKind
import jp.contest.winter.setup.coordinates
import jp.contest.winter.shrine.ShrineBoxStation
import jp.contest.winter.combat.GateChoice
import jp.contest.winter.setup.SetupWandController
import jp.contest.winter.setup.WorldEditSelectionBridge
import jp.contest.winter.setup.WorldEditSelectionResult
import jp.contest.winter.skill.SkillServiceImpl
import jp.contest.winter.temp.TemperatureServiceImpl
import jp.contest.winter.ui.dialog.DialogService
import jp.contest.winter.ui.dialog.DialogTestScreens
import jp.contest.winter.ui.hud.HudServiceImpl
import jp.contest.winter.world.BaseDefenseServiceImpl
import jp.contest.winter.world.CaveGeneratorService
import jp.contest.winter.world.SnowVehicleService
import jp.contest.winter.world.VehicleBalance
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.attribute.Attribute
import org.bukkit.block.BlockFace
import org.bukkit.entity.Player

object WinterCommand {

    private val miniMessage = MiniMessage.miniMessage()

    fun register(
        commands: Commands,
        services: WinterServices,
        sessionImpl: SessionServiceImpl,
        baseDefenseImpl: BaseDefenseServiceImpl,
        temperatureImpl: TemperatureServiceImpl,
        hudImpl: HudServiceImpl,
        sleepController: SleepController,
        skillImpl: SkillServiceImpl,
        nabeStationService: NabeStationService,
        mochiUsuStation: MochiUsuStation,
        shrineBoxStation: ShrineBoxStation,
        dialogService: DialogService,
        mapConfigManager: MapConfigManager,
        setupWandController: SetupWandController,
        setupDialog: SetupDialog,
        combatImpl: CombatServiceImpl,
        resourcePackService: ResourcePackService,
        kotatsuTrapService: KotatsuTrapService,
        allySummonService: AllySummonService,
        snowVehicleService: SnowVehicleService,
        modelBridge: ModelBridge,
        modelConfig: ModelConfig,
        modelAssetDeployer: BetterModelAssetDeployer,
        requestBetterModelReload: () -> Boolean,
        hearthVisualService: HearthVisualService,
        hearthTemplateManager: HearthTemplateManager,
        caveGenerator: CaveGeneratorService,
        itemCatalog: ItemCatalog,
        lobbyVoteService: LobbyVoteService? = null
    ) {
        fun openItemCatalog(ctx: CommandContext<CommandSourceStack>): Int = runAsPlayer(ctx) { player ->
            itemCatalog.open(player)
            Command.SINGLE_SUCCESS
        }
        val modelCommand = ModelDebugCommand.buildSubcommand(
            modelBridgeProvider = { modelBridge },
            modelConfigProvider = { modelConfig },
            onEntityAttached = { entity, modelId ->
                combatImpl.syncAttachedModelOverride(entity, modelId)
            }
        ).then(
            Commands.literal("deploy")
                .requires { WinterPermissions.hasAdmin(it) }
                .executes { ctx ->
                    val sender = ctx.source.sender
                    val result = modelAssetDeployer.deploy(force = true)
                    sender.sendMessage(Component.text(result.summary()))
                    if (result.changedModelIds.isNotEmpty()) {
                        val message = if (requestBetterModelReload()) {
                            "BetterModel にモデルの再読み込みを要求しました。"
                        } else {
                            "BetterModel の再読み込みを要求できませんでした。BetterModel の稼働状況を確認してください。"
                        }
                        sender.sendMessage(Component.text(message))
                    }
                    if (result.error || result.failedFiles > 0) 0 else Command.SINGLE_SUCCESS
                }
        )

        val root = Commands.literal("winter")
            .then(modelCommand)
            .then(
                Commands.literal("status")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .executes { ctx -> showStatus(ctx, services, baseDefenseImpl) }
            )
            .then(
                Commands.literal("result")
                    .executes { ctx -> openDialogWith(ctx, dialogService::openLatestResult) }
            )
            .then(
                Commands.literal("giveup")
                    .executes { ctx ->
                        val player = requirePlayer(ctx) ?: return@executes 0
                        val vote = lobbyVoteService ?: run {
                            player.sendMessage(miniMessage.deserialize("<gray>投票サービスが利用できません。</gray>"))
                            return@executes 0
                        }
                        vote.handleGiveUpVote(player)
                        Command.SINGLE_SUCCESS
                    }
            )
            .then(
                Commands.literal("start")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .executes { ctx -> startWithPreset(ctx, sessionImpl, null) }
                    .then(Commands.literal("quick").executes { ctx -> startWithPreset(ctx, sessionImpl, TimePreset.QUICK) })
                    .then(Commands.literal("standard").executes { ctx -> startWithPreset(ctx, sessionImpl, TimePreset.STANDARD) })
                    .then(Commands.literal("long").executes { ctx -> startWithPreset(ctx, sessionImpl, TimePreset.LONG) })
            )
            .then(
                Commands.literal("stop")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .executes { ctx ->
                        val blocked = sessionImpl.tryStopSession()
                        if (blocked != null) {
                            ctx.source.sender.sendMessage(miniMessage.deserialize("<yellow>$blocked</yellow>"))
                            0
                        } else {
                            ctx.source.sender.sendMessage(miniMessage.deserialize("<yellow>セッションを停止し、状態をリセットしました。</yellow>"))
                            Command.SINGLE_SUCCESS
                        }
                    }
            )
            .then(
                Commands.literal("stage")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .then(Commands.literal("shiwasu").executes { ctx -> forceStage(ctx, sessionImpl, SeasonStage.SHIWASU, FadeStyle.BLACKOUT) })
                    .then(Commands.literal("shogatsu").executes { ctx -> forceStage(ctx, sessionImpl, SeasonStage.SHOGATSU, FadeStyle.BLACKOUT) })
                    .then(Commands.literal("setsubun").executes { ctx -> forceStage(ctx, sessionImpl, SeasonStage.SETSUBUN, FadeStyle.BLACKOUT) })
                    .then(Commands.literal("risshun").executes { ctx -> forceStage(ctx, sessionImpl, SeasonStage.RISSHUN, FadeStyle.WHITEOUT) })
            )
            .then(
                Commands.literal("sleep")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .then(
                        Commands.literal("toggle")
                            .executes { ctx ->
                                val player = ctx.source.sender as? Player ?: run {
                                    ctx.source.sender.sendMessage(miniMessage.deserialize("<red>プレイヤーのみ実行できます。</red>"))
                                    return@executes 0
                                }
                                sleepController.toggleSleep(player)
                                Command.SINGLE_SUCCESS
                            }
                    )
                    .then(
                        Commands.literal("force")
                            .executes { ctx ->
                                sessionImpl.forceAdvanceStage()
                                ctx.source.sender.sendMessage(miniMessage.deserialize("<aqua>就寝遷移を強制実行しました。</aqua>"))
                                Command.SINGLE_SUCCESS
                            }
                    )
            )
            .then(
                Commands.literal("hearth")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .then(
                        Commands.literal("set")
                            .then(
                                Commands.argument("amount", DoubleArgumentType.doubleArg(0.0))
                                    .executes { ctx ->
                                        val amount = DoubleArgumentType.getDouble(ctx, "amount")
                                        baseDefenseImpl.setHearthHp(amount)
                                        ctx.source.sender.sendMessage(
                                            miniMessage.deserialize("<green>大囲炉裏HPを設定:</green> ${baseDefenseImpl.hearthHp.toInt()} / ${baseDefenseImpl.hearthMaxHp.toInt()}")
                                        )
                                        Command.SINGLE_SUCCESS
                                    }
                            )
                    )
                    .then(
                        Commands.literal("damage")
                            .then(
                                Commands.argument("amount", DoubleArgumentType.doubleArg(0.0))
                                    .executes { ctx ->
                                        val amount = DoubleArgumentType.getDouble(ctx, "amount")
                                        baseDefenseImpl.damageHearth(amount, "debug_command")
                                        ctx.source.sender.sendMessage(
                                            miniMessage.deserialize("<red>大囲炉裏ダメージ:</red> -$amount → ${baseDefenseImpl.hearthHp.toInt()} / ${baseDefenseImpl.hearthMaxHp.toInt()}")
                                        )
                                        Command.SINGLE_SUCCESS
                                    }
                            )
                    )
                    .then(
                        Commands.literal("heal")
                            .then(
                                Commands.argument("amount", DoubleArgumentType.doubleArg(0.0))
                                    .executes { ctx ->
                                        val amount = DoubleArgumentType.getDouble(ctx, "amount")
                                        baseDefenseImpl.healHearth(amount)
                                        ctx.source.sender.sendMessage(
                                            miniMessage.deserialize("<green>大囲炉裏回復:</green> +$amount → ${baseDefenseImpl.hearthHp.toInt()} / ${baseDefenseImpl.hearthMaxHp.toInt()}")
                                        )
                                        Command.SINGLE_SUCCESS
                                    }
                            )
                    )
                    .then(
                        Commands.literal("level")
                            .then(
                                Commands.argument("lv", IntegerArgumentType.integer(1, 4))
                                    .executes { ctx ->
                                        val lv = IntegerArgumentType.getInteger(ctx, "lv")
                                        val spec = baseDefenseImpl.setHearthLevelDebug(lv)
                                        ctx.source.sender.sendMessage(
                                            miniMessage.deserialize(
                                                "<gold>[Hearth]</gold> 大囲炉裏を <yellow>Lv.${spec.level}「${spec.displayName}」</yellow> に設定しました " +
                                                    "<gray>(HP ${baseDefenseImpl.hearthHp.toInt()}/${baseDefenseImpl.hearthMaxHp.toInt()})</gray>"
                                            )
                                        )
                                        Command.SINGLE_SUCCESS
                                    }
                            )
                    )
                    .then(
                        Commands.literal("status")
                            .executes { ctx ->
                                val r = baseDefenseImpl.hearthRegion
                                val spec = baseDefenseImpl.currentLevelSpec
                                val mode = if (mapConfigManager.explicitHearthRegion != null) "明示設定" else "自動フォールバック(3×2×3)"
                                val req = baseDefenseImpl.getRequiredCostsForNextLevel()
                                val done = baseDefenseImpl.hearthUpgradeTracker.getDeliveredSnapshot()
                                val progressText = if (req.isEmpty()) {
                                    "最大レベル到達"
                                } else {
                                    req.entries.joinToString(", ") { (cat, n) -> "${cat.displayName} ${done[cat] ?: 0}/$n" }
                                }
                                val tplLevels = hearthTemplateManager.savedLevels().joinToString(", ") { "Lv.$it" }.ifBlank { "なし" }
                                ctx.source.sender.sendMessage(
                                    miniMessage.deserialize(
                                        "<gold><bold>[大囲炉裏ステータス]</bold></gold>\n" +
                                            "<gray>領域:</gray> <white>${r.formatRange()}</white> (${r.formatSize()} / $mode)\n" +
                                            "<gray>レベル:</gray> <yellow>Lv.${spec.level}「${spec.displayName}」</yellow> / " +
                                            "<gray>HP:</gray> <green>${baseDefenseImpl.hearthHp.toInt()}/${baseDefenseImpl.hearthMaxHp.toInt()}</green>\n" +
                                            "<gray>熱源:</gray> 半径+${spec.heatRadiusBonus}m / 半径内耐寒+${spec.heatRadiusResistBonus}℃ / 町全域耐寒+${spec.townWideResistBonus}℃ / 完全防寒=${spec.townWideColdImmunity}\n" +
                                            "<gray>恩恵:</gray> 自然回復${spec.passiveRegenPerSec}/s / 修復速度×${spec.autoRepairSpeedMultiplier} / 解凍×${spec.thawSpeedMultiplier} / 味方減衰×${spec.allyWarmthDecayMultiplier}\n" +
                                            "<gray>次Lv進捗:</gray> <white>$progressText</white>\n" +
                                            "<gray>保存済テンプレート:</gray> <aqua>$tplLevels</aqua>"
                                    )
                                )
                                Command.SINGLE_SUCCESS
                            }
                    )
                    .then(
                        Commands.literal("reload")
                            .executes { ctx ->
                                val cfg = baseDefenseImpl.reloadHearthUpgrades(notify = true)
                                hearthTemplateManager.load()
                                services.mapStage.getWorld(sessionImpl.currentStage)?.let { w ->
                                    hearthVisualService.rebuildInWorld(w, sessionImpl.sessionId, applyTemplate = false)
                                }
                                val tplCount = hearthTemplateManager.savedLevels().size
                                ctx.source.sender.sendMessage(
                                    miniMessage.deserialize(
                                        "<green>[Hearth]</green> hearth-upgrades.yml を再読み込みしました " +
                                            "<gray>(レベル数: ${cfg.levels.size} / 除外アイテム: ${cfg.ignoreRightClickItems.size}件 / テンプレート: ${tplCount}件 / Text高さ: +${cfg.visual.textHeightOffset}m)</gray>"
                                    )
                                )
                                Command.SINGLE_SUCCESS
                            }
                    )
                    .then(
                        Commands.literal("clearblocks")
                            .executes { ctx ->
                                val cleared = hearthVisualService.clearRegionBlocksAcrossStageWorlds()
                                ctx.source.sender.sendMessage(
                                    miniMessage.deserialize(
                                        "<green>[Hearth]</green> 全ステージワールドの HearthRegion 内ブロックを <white>${cleared}個</white> クリアし、DisplayEntity 大囲炉裏を再描画しました。"
                                    )
                                )
                                Command.SINGLE_SUCCESS
                            }
                    )
            )
            .then(
                Commands.literal("repair")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .then(
                        Commands.literal("add")
                            .then(
                                Commands.argument("amount", IntegerArgumentType.integer(1))
                                    .executes { ctx ->
                                        val amount = IntegerArgumentType.getInteger(ctx, "amount")
                                        val total = baseDefenseImpl.addRepairMaterial(amount)
                                        ctx.source.sender.sendMessage(
                                            miniMessage.deserialize("<green>修復資材を追加:</green> +$amount (合計: $total)")
                                        )
                                        Command.SINGLE_SUCCESS
                                    }
                            )
                    )
                    .then(
                        Commands.literal("break")
                            .then(
                                Commands.argument("count", IntegerArgumentType.integer(1))
                                    .executes { ctx ->
                                        val count = IntegerArgumentType.getInteger(ctx, "count")
                                        val broken = baseDefenseImpl.breakRandomBlocks(count)
                                        ctx.source.sender.sendMessage(
                                            miniMessage.deserialize("<red>破壊テスト:</red> ${broken}個破壊 (現在の破損数: ${baseDefenseImpl.getBrokenBlocks().size} / 登録数: ${baseDefenseImpl.registeredBlockCount()})")
                                        )
                                        Command.SINGLE_SUCCESS
                                    }
                            )
                    )
            )
            .then(
                Commands.literal("boss")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .then(
                        Commands.literal("defeat")
                            .executes { ctx ->
                                sessionImpl.onSnowOniDefeated()
                                ctx.source.sender.sendMessage(miniMessage.deserialize("<gold>雪鬼撃破イベントを通知しました。</gold>"))
                                Command.SINGLE_SUCCESS
                            }
                    )
            )
            .then(
                Commands.literal("spawn")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .then(debugSpawnType("winter_bear", combatImpl, EnemyType.WINTER_BEAR))
                    .then(debugSpawnType("bandit", combatImpl, EnemyType.BANDIT))
                    .then(debugSpawnType("snow_oni", combatImpl, EnemyType.SNOW_ONI))
                    .then(debugSpawnType("oni_minion", combatImpl, EnemyType.ONI_MINION))
            )
            .then(
                Commands.literal("trap")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .then(
                        Commands.literal("clear")
                            .executes { ctx ->
                                val count = kotatsuTrapService.clearAll()
                                ctx.source.sender.sendMessage(
                                    miniMessage.deserialize("<yellow>[Trap]</yellow> 設置中の魔性のこたつを一括撤去しました（撤去数: <white>$count</white>）。")
                                )
                                Command.SINGLE_SUCCESS
                            }
                    )
            )
            .then(
                Commands.literal("summon")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .then(
                        Commands.literal("snowman")
                            .executes { ctx ->
                                val player = requirePlayer(ctx) ?: return@executes 0
                                if (allySummonService.summon(AllyType.SNOWMAN, player.location, player) != null) {
                                    Command.SINGLE_SUCCESS
                                } else {
                                    0
                                }
                            }
                    )
                    .then(
                        Commands.literal("dog")
                            .executes { ctx ->
                                val player = requirePlayer(ctx) ?: return@executes 0
                                if (allySummonService.summon(AllyType.DOG, player.location, player) != null) {
                                    Command.SINGLE_SUCCESS
                                } else {
                                    0
                                }
                            }
                    )
                    .then(
                        Commands.literal("clear")
                            .executes { ctx ->
                                val count = allySummonService.clearAll()
                                ctx.source.sender.sendMessage(
                                    miniMessage.deserialize("<yellow>[Summon]</yellow> 稼働中の味方NPCを一括解除しました（解除数: <white>$count</white>）。")
                                )
                                Command.SINGLE_SUCCESS
                            }
                    )
                    .then(
                        Commands.literal("extend")
                            .executes { ctx ->
                                val count = allySummonService.extendAllWarmth(60)
                                ctx.source.sender.sendMessage(
                                    miniMessage.deserialize("<green>[Summon]</green> 稼働中の味方 <white>${count}体</white> の温かさタイマーを +60秒 延長しました。")
                                )
                                Command.SINGLE_SUCCESS
                            }
                            .then(
                                Commands.argument("seconds", IntegerArgumentType.integer(1, 300))
                                    .executes { ctx ->
                                        val sec = IntegerArgumentType.getInteger(ctx, "seconds")
                                        val count = allySummonService.extendAllWarmth(sec)
                                        ctx.source.sender.sendMessage(
                                            miniMessage.deserialize("<green>[Summon]</green> 稼働中の味方 <white>${count}体</white> の温かさタイマーを +${sec}秒 延長しました。")
                                        )
                                        Command.SINGLE_SUCCESS
                                    }
                            )
                    )
            )
            .then(
                Commands.literal("enemy")
                    .requires { it.sender.isOp || it.sender.hasPermission("winter.admin") }
                    .then(Commands.literal("reload").executes { ctx ->
                        val sender = ctx.source.sender
                        combatImpl.reloadEnemySettings { sender.sendMessage(Component.text(it)) }
                        Command.SINGLE_SUCCESS
                    })
                    .then(Commands.literal("knockback").executes { ctx -> debugEnemyImpact(ctx, combatImpl, false) })
                    .then(Commands.literal("blowaway").executes { ctx -> debugEnemyImpact(ctx, combatImpl, true) })
            )
            .then(
                Commands.literal("combat")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .then(
                        Commands.literal("clear")
                            .executes { ctx ->
                                val count = combatImpl.clearAllCombatEntities()
                                ctx.source.sender.sendMessage(
                                    miniMessage.deserialize("<yellow>戦闘エンティティ・伸びる餅を一括掃除しました（削除数: $count）。</yellow>")
                                )
                                Command.SINGLE_SUCCESS
                            }
                    )
                    .then(
                        Commands.literal("status")
                            .executes { ctx -> showCombatStatus(ctx, combatImpl) }
                    )
                    .then(
                        Commands.literal("forceopen")
                            .executes { ctx ->
                                val player = requirePlayer(ctx) ?: return@executes 0
                                val count = combatImpl.forceOpenNearbyEnemies(player.location)
                                player.sendMessage(
                                    miniMessage.deserialize(
                                        "<yellow>[Combat]</yellow> 周囲の野盗／雪鬼 <white>${count}体</white> を強制的に 5 秒間 MOUTH_OPEN にしました。"
                                    )
                                )
                                Command.SINGLE_SUCCESS
                            }
                    )
            )
            .then(
                Commands.literal("temp")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .then(
                        Commands.literal("reset")
                            .executes { ctx ->
                                temperatureImpl.setDebugTempOverride(null)
                                ctx.source.sender.sendMessage(miniMessage.deserialize("<green>実効気温の上書きを解除しました。</green>"))
                                Command.SINGLE_SUCCESS
                            }
                    )
                    .then(
                        Commands.argument("value", DoubleArgumentType.doubleArg(-100.0, 100.0))
                            .executes { ctx ->
                                val value = DoubleArgumentType.getDouble(ctx, "value")
                                temperatureImpl.setDebugTempOverride(value)
                                (ctx.source.sender as? Player)?.let { hudImpl.attachPlayer(it) }
                                ctx.source.sender.sendMessage(
                                    miniMessage.deserialize("<aqua>実効気温を固定:</aqua> <white>${value}℃</white>")
                                )
                                Command.SINGLE_SUCCESS
                            }
                    )
            )
            .then(
                Commands.literal("bodytemp")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .then(
                        Commands.argument("value", DoubleArgumentType.doubleArg(0.0, 100.0))
                            .executes { ctx ->
                                val target = resolveTargetPlayer(ctx, null) ?: return@executes 0
                                val value = DoubleArgumentType.getDouble(ctx, "value")
                                hudImpl.attachPlayer(target)
                                temperatureImpl.setDebugBodyTemperature(target.uniqueId, value)
                                ctx.source.sender.sendMessage(
                                    miniMessage.deserialize("<aqua>${target.name} の体温を設定:</aqua> <white>${value}</white>")
                                )
                                Command.SINGLE_SUCCESS
                            }
                            .then(
                                Commands.argument("player", StringArgumentType.word())
                                    .executes { ctx ->
                                        val name = StringArgumentType.getString(ctx, "player")
                                        val target = resolveTargetPlayer(ctx, name) ?: return@executes 0
                                        val value = DoubleArgumentType.getDouble(ctx, "value")
                                        hudImpl.attachPlayer(target)
                                        temperatureImpl.setDebugBodyTemperature(target.uniqueId, value)
                                        ctx.source.sender.sendMessage(
                                            miniMessage.deserialize("<aqua>${target.name} の体温を設定:</aqua> <white>${value}</white>")
                                        )
                                        Command.SINGLE_SUCCESS
                                    }
                            )
                    )
            )
            .then(
                Commands.literal("freeze")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .executes { ctx ->
                        val target = resolveTargetPlayer(ctx, null) ?: return@executes 0
                        hudImpl.attachPlayer(target)
                        temperatureImpl.freezePlayer(target)
                        ctx.source.sender.sendMessage(miniMessage.deserialize("<aqua>${target.name} を氷漬けにしました。</aqua>"))
                        Command.SINGLE_SUCCESS
                    }
                    .then(
                        Commands.argument("player", StringArgumentType.word())
                            .executes { ctx ->
                                val target = resolveTargetPlayer(ctx, StringArgumentType.getString(ctx, "player")) ?: return@executes 0
                                hudImpl.attachPlayer(target)
                                temperatureImpl.freezePlayer(target)
                                ctx.source.sender.sendMessage(miniMessage.deserialize("<aqua>${target.name} を氷漬けにしました。</aqua>"))
                                Command.SINGLE_SUCCESS
                            }
                    )
            )
            .then(
                Commands.literal("thaw")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .executes { ctx ->
                        val target = resolveTargetPlayer(ctx, null) ?: return@executes 0
                        val thawed = temperatureImpl.contributeThaw(target.uniqueId, 100.0, ThawSource.ADMIN_FORCE, null)
                        val msg = if (thawed) "<green>${target.name} を解凍しました。</green>" else "<gray>${target.name} は氷漬けではありません。</gray>"
                        ctx.source.sender.sendMessage(miniMessage.deserialize(msg))
                        Command.SINGLE_SUCCESS
                    }
                    .then(
                        Commands.argument("player", StringArgumentType.word())
                            .executes { ctx ->
                                val target = resolveTargetPlayer(ctx, StringArgumentType.getString(ctx, "player")) ?: return@executes 0
                                val thawed = temperatureImpl.contributeThaw(target.uniqueId, 100.0, ThawSource.ADMIN_FORCE, null)
                                val msg = if (thawed) "<green>${target.name} を解凍しました。</green>" else "<gray>${target.name} は氷漬けではありません。</gray>"
                                ctx.source.sender.sendMessage(miniMessage.deserialize(msg))
                                Command.SINGLE_SUCCESS
                            }
                    )
            )
            .then(
                Commands.literal("rescue")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .executes { ctx ->
                        val target = resolveTargetPlayer(ctx, null) ?: return@executes 0
                        val rescued = temperatureImpl.triggerRescue(target)
                        val msg = if (rescued) "<yellow>${target.name} に町内会レスキューを実行しました。</yellow>" else "<gray>${target.name} は氷漬けではありません。</gray>"
                        ctx.source.sender.sendMessage(miniMessage.deserialize(msg))
                        Command.SINGLE_SUCCESS
                    }
                    .then(
                        Commands.argument("player", StringArgumentType.word())
                            .executes { ctx ->
                                val target = resolveTargetPlayer(ctx, StringArgumentType.getString(ctx, "player")) ?: return@executes 0
                                val rescued = temperatureImpl.triggerRescue(target)
                                val msg = if (rescued) "<yellow>${target.name} に町内会レスキューを実行しました。</yellow>" else "<gray>${target.name} は氷漬けではありません。</gray>"
                                ctx.source.sender.sendMessage(miniMessage.deserialize(msg))
                                Command.SINGLE_SUCCESS
                            }
                    )
            )
            .then(
                Commands.literal("buff")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .then(
                        Commands.literal("cold")
                            .then(
                                Commands.argument("bonus", DoubleArgumentType.doubleArg(0.5, 100.0))
                                    .then(
                                        Commands.argument("seconds", IntegerArgumentType.integer(1, 3600))
                                            .executes { ctx ->
                                                val target = resolveTargetPlayer(ctx, null) ?: return@executes 0
                                                val bonus = DoubleArgumentType.getDouble(ctx, "bonus")
                                                val seconds = IntegerArgumentType.getInteger(ctx, "seconds")
                                                temperatureImpl.addWarmthBuff(target.uniqueId, bonus, seconds, null)
                                                ctx.source.sender.sendMessage(
                                                    miniMessage.deserialize("<green>${target.name} に耐寒バフ +${bonus}℃ (${seconds}秒) を付与しました。</green>")
                                                )
                                                Command.SINGLE_SUCCESS
                                            }
                                            .then(
                                                Commands.argument("player", StringArgumentType.word())
                                                    .executes { ctx ->
                                                        val target = resolveTargetPlayer(ctx, StringArgumentType.getString(ctx, "player")) ?: return@executes 0
                                                        val bonus = DoubleArgumentType.getDouble(ctx, "bonus")
                                                        val seconds = IntegerArgumentType.getInteger(ctx, "seconds")
                                                        temperatureImpl.addWarmthBuff(target.uniqueId, bonus, seconds, null)
                                                        ctx.source.sender.sendMessage(
                                                            miniMessage.deserialize("<green>${target.name} に耐寒バフ +${bonus}℃ (${seconds}秒) を付与しました。</green>")
                                                        )
                                                        Command.SINGLE_SUCCESS
                                                    }
                                            )
                                    )
                            )
                    )
            )
            .then(
                Commands.literal("toast")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .then(
                        Commands.literal("critical")
                            .then(
                                Commands.argument("message", StringArgumentType.greedyString())
                                    .executes { ctx -> sendDebugToast(ctx, hudImpl, ToastPriority.CRITICAL) }
                            )
                    )
                    .then(
                        Commands.literal("event")
                            .then(
                                Commands.argument("message", StringArgumentType.greedyString())
                                    .executes { ctx -> sendDebugToast(ctx, hudImpl, ToastPriority.EVENT) }
                            )
                    )
                    .then(
                        Commands.literal("info")
                            .then(
                                Commands.argument("message", StringArgumentType.greedyString())
                                    .executes { ctx -> sendDebugToast(ctx, hudImpl, ToastPriority.INFO) }
                            )
                    )
            )
            .then(
                Commands.literal("dialogtest")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .then(Commands.literal("hub")
                        .executes { ctx ->
                            DialogTestScreens.verifyHub(skillImpl.getRecipes(SkillId.COOKING))
                            ctx.source.sender.sendMessage(Component.text("全Canvas画面の生成成功（固定・通常ホバー）"))
                            Command.SINGLE_SUCCESS
                        })
                    .then(
                        Commands.literal("basic")
                            .executes { ctx -> openDialog(ctx, DialogTestScreens.createBasicDialog()) }
                    )
                    .then(
                        Commands.literal("input")
                            .executes { ctx -> openDialog(ctx, DialogTestScreens.createInputDialog()) }
                    )
                    .then(
                        Commands.literal("item")
                            .executes { ctx -> openDialog(ctx, DialogTestScreens.createItemDialog()) }
                    )
            )
            .then(
                Commands.literal("items")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .executes(::openItemCatalog)
            )
            .then(
                Commands.literal("give")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .executes(::openItemCatalog)
                    .then(Commands.literal("gui").executes(::openItemCatalog))
                    .then(
                        Commands.argument("itemId", StringArgumentType.word())
                            .suggests { _, builder ->
                                val input = builder.remainingLowerCase
                                ItemCatalog.entries.forEach { item ->
                                    if (item.key.startsWith(input)) {
                                        builder.suggest(item.key, LiteralMessage(item.displayName))
                                    }
                                }
                                builder.buildFuture()
                            }
                            .executes { ctx -> giveCustomItem(ctx, skillImpl, 1) }
                            .then(
                                Commands.argument("amount", IntegerArgumentType.integer(1, 64))
                                    .executes { ctx ->
                                        val amount = IntegerArgumentType.getInteger(ctx, "amount")
                                        giveCustomItem(ctx, skillImpl, amount)
                                    }
                            )
                    )
            )
            .then(
                Commands.literal("skill")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .then(
                        Commands.literal("cooking")
                            .then(
                                Commands.literal("add")
                                    .then(
                                        Commands.argument("exp", IntegerArgumentType.integer(1, 10000))
                                            .executes { ctx ->
                                                addSkillExpDebug(ctx, skillImpl, SkillId.COOKING)
                                            }
                                    )
                            )
                    )
                    .then(
                        Commands.literal("tech")
                            .then(
                                Commands.literal("add")
                                    .then(
                                        Commands.argument("exp", IntegerArgumentType.integer(1, 10000))
                                            .executes { ctx ->
                                                addSkillExpDebug(ctx, skillImpl, SkillId.TECH)
                                            }
                                    )
                            )
                    )
            )
            .then(
                Commands.literal("negotiate")
                    .requires { src -> src.sender.hasPermission(WinterPermissions.UI) || WinterPermissions.hasAdmin(src) }
                    .executes { ctx ->
                        if (!ctx.source.sender.hasPermission(WinterPermissions.UI)) {
                            ctx.source.sender.sendMessage(miniMessage.deserialize("<red>この操作には ${WinterPermissions.UI} 権限が必要です。</red>"))
                            return@executes 0
                        }
                        openDialogWith(ctx) { dialogService.openGateNegotiation(it) }
                    }
                    .then(Commands.literal("status")
                        .requires { WinterPermissions.hasAdmin(it) }
                        .executes { ctx ->
                        val enabled = if (mapConfigManager.gateNegotiationEnabled) "ON" else "OFF"
                        val status = combatImpl.gateStatus().label
                        val result = when (combatImpl.gateNegotiation.choice) {
                            GateChoice.OFFER_FOOD -> "（懐柔）"
                            GateChoice.INTIMIDATE -> "（正面突破）"
                            GateChoice.THROW_MOCHI -> "（先制奇襲）"
                            null -> ""
                        }
                        ctx.source.sender.sendMessage(miniMessage.deserialize("<gold>門前交渉イベント：$enabled</gold> ／ $status$result"))
                        Command.SINGLE_SUCCESS
                    })
                    .then(gateToggle("enable", true, mapConfigManager))
                    .then(gateToggle("disable", false, mapConfigManager))
                    .then(Commands.literal("reset")
                        .requires { WinterPermissions.hasAdmin(it) }
                        .executes { ctx ->
                            combatImpl.resetGateNegotiation()
                            ctx.source.sender.sendMessage(miniMessage.deserialize("<yellow>門前交渉の進行状況を初期化しました。</yellow>"))
                            Command.SINGLE_SUCCESS
                        }
                    )
            )
            .then(
                Commands.literal("recipes")
                    .executes { ctx -> openDialogWith(ctx) { dialogService.openRecipes(it) } }
            )
            .then(
                Commands.literal("ui")
                    .then(Commands.literal("height")
                        .then(Commands.argument("pixels", IntegerArgumentType.integer(240, 1080)).executes { ctx ->
                            openDialogWith(ctx) { dialogService.uiHeight(it, IntegerArgumentType.getInteger(ctx, "pixels")) }
                        }))
                    .then(Commands.literal("shader")
                        .then(Commands.literal("on").executes { ctx -> openDialogWith(ctx) { dialogService.uiShader(it, true) } })
                        .then(Commands.literal("off").executes { ctx -> openDialogWith(ctx) { dialogService.uiShader(it, false) } }))
                    .then(Commands.literal("click")
                        .then(Commands.argument("screenId", StringArgumentType.word())
                            .then(Commands.argument("actionId", StringArgumentType.word()).executes { ctx ->
                                openDialogWith(ctx) {
                                    dialogService.uiClick(it, StringArgumentType.getString(ctx, "screenId"),
                                        StringArgumentType.getString(ctx, "actionId"))
                                }
                            })))
            )
            .then(
                Commands.literal("dialog")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .executes { ctx -> openDialogWith(ctx) { dialogService.openGallery(it, hudImpl::preview) } }
                    .then(Commands.literal("hub").executes { ctx -> openDialogWith(ctx, dialogService::openRecipeCraft) })
                    .then(Commands.literal("craft").executes { ctx -> openDialogWith(ctx, dialogService::openRecipeCraft) })
                    .then(Commands.literal("result")
                        .executes { ctx -> openDialogWith(ctx) { dialogService.openResultPreview(it, GamePhase.CLEAR) } }
                        .then(Commands.literal("clear")
                            .executes { ctx -> openDialogWith(ctx) { dialogService.openResultPreview(it, GamePhase.CLEAR) } })
                        .then(Commands.literal("failed")
                            .executes { ctx -> openDialogWith(ctx) { dialogService.openResultPreview(it, GamePhase.FAILED) } })
                    )
                    .then(Commands.literal("negotiate")
                        .executes { ctx -> openDialogWith(ctx) { dialogService.openGateNegotiation(it, debug = true) } }
                    )
                    .then(Commands.literal("lobby").executes { ctx -> openDialogWith(ctx) { dialogService.openLobby(it) } })
                    .then(Commands.literal("custom").executes { ctx -> openDialogWith(ctx) { dialogService.openCustomConfig(it) } })
                    .then(Commands.literal("base").executes { ctx -> openDialogWith(ctx) { dialogService.openBaseDashboard(it) } })
                    .then(Commands.literal("cold").executes { ctx -> openDialogWith(ctx) { dialogService.openColdDiagnosis(it) } })
                    .then(Commands.literal("recipes").executes { ctx -> openDialogWith(ctx) { dialogService.openRecipes(it) } })
                    .then(Commands.literal("recipe").executes { ctx -> openDialogWith(ctx) { dialogService.openRecipeCraft(it) } })
                    .then(Commands.literal("ally").executes { ctx -> openDialogWith(ctx) { dialogService.openAllySummon(it) } })
                    .then(Commands.literal("hud")
                        .executes { ctx -> openDialogWith(ctx, hudImpl::preview) })
                    .then(Commands.literal("sos").executes { ctx -> openDialogWith(ctx) { dialogService.openFrozenSos(it) } })
            )
            .then(
                Commands.literal("nabe")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .then(
                        Commands.literal("spawn")
                            .executes { ctx ->
                                val player = ctx.source.sender as? Player ?: run {
                                    ctx.source.sender.sendMessage(miniMessage.deserialize("<red>プレイヤーのみ実行できます。</red>"))
                                    return@executes 0
                                }
                                nabeStationService.spawnAll(player.world, sessionImpl.sessionId)
                                ctx.source.sender.sendMessage(miniMessage.deserialize("<green>大鍋ステーションを配置しました。</green>"))
                                Command.SINGLE_SUCCESS
                            }
                    )
                    .then(
                        Commands.literal("reset")
                            .executes { ctx ->
                                nabeStationService.resetAll()
                                ctx.source.sender.sendMessage(miniMessage.deserialize("<yellow>大鍋ステーションを初期化しました。</yellow>"))
                                Command.SINGLE_SUCCESS
                            }
                    )
                    .then(
                        Commands.literal("complete")
                            .executes { ctx ->
                                val ok = nabeStationService.forceComplete()
                                val msg = if (ok) "<gold>大鍋を即完成させました！</gold>" else "<gray>すでに完成済みか鍋が未配置です。</gray>"
                                ctx.source.sender.sendMessage(miniMessage.deserialize(msg))
                                Command.SINGLE_SUCCESS
                            }
                    )
            )
            .then(
                Commands.literal("debug")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .then(
                        Commands.literal("shrine")
                            .then(
                                Commands.literal("spin")
                                    .executes { ctx ->
                                        val player = requirePlayer(ctx) ?: return@executes 0
                                        if (shrineBoxStation.debugSpin(player)) Command.SINGLE_SUCCESS else 0
                                    }
                                    .then(Commands.argument("fortune", StringArgumentType.word()).executes { ctx ->
                                        val player = requirePlayer(ctx) ?: return@executes 0
                                        val fortune = StringArgumentType.getString(ctx, "fortune")
                                        if (shrineBoxStation.debugSpin(player, fortune)) Command.SINGLE_SUCCESS else 0
                                    })
                            )
                            .then(Commands.literal("reload").executes { ctx ->
                                shrineBoxStation.reload()
                                ctx.source.sender.sendMessage(Component.text("賽銭箱の設定を再読込しました。"))
                                Command.SINGLE_SUCCESS
                            })
                    )
            )
            .then(
                Commands.literal("usu")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .then(Commands.literal("spawn").executes { ctx ->
                        val player = requirePlayer(ctx) ?: return@executes 0
                        if (!mochiUsuStation.spawn(player.world, sessionImpl.sessionId)) {
                            player.sendMessage(miniMessage.deserialize("<red>先に /winter setup set mochi_usu で臼の座標を登録してください。</red>"))
                            return@executes 0
                        }
                        player.sendMessage(miniMessage.deserialize("<green>餅つき臼を配置しました。</green>"))
                        Command.SINGLE_SUCCESS
                    })
                    .then(Commands.literal("reset").executes { ctx ->
                        mochiUsuStation.reset()
                        ctx.source.sender.sendMessage(miniMessage.deserialize("<yellow>餅つき臼を初期化しました。</yellow>"))
                        Command.SINGLE_SUCCESS
                    })
                    .then(Commands.literal("complete").executes { ctx ->
                        if (!mochiUsuStation.forceComplete()) {
                            ctx.source.sender.sendMessage(miniMessage.deserialize("<gray>すでに完成済みか臼が未配置です。</gray>"))
                            return@executes 0
                        }
                        ctx.source.sender.sendMessage(miniMessage.deserialize("<gold>餅を完成させました！</gold>"))
                        Command.SINGLE_SUCCESS
                    })
            )
            .then(
                Commands.literal("lobby")
                    .executes { ctx -> openDialogWith(ctx) { dialogService.openLobby(it) } }
            )
            .then(
                Commands.literal("rp")
                    .then(
                        Commands.literal("apply")
                            .requires { it.sender.hasPermission(WinterPermissions.RP_APPLY) }
                            .executes { ctx ->
                                val p = requirePlayer(ctx) ?: return@executes 0
                                val sent = resourcePackService.sendToPlayer(p)
                                if (sent) {
                                    p.sendMessage(miniMessage.deserialize("<aqua>[ResourcePack]</aqua> リソースパックの適用リクエストを送信しました。"))
                                } else {
                                    p.sendMessage(miniMessage.deserialize("<gray>[ResourcePack]</gray> 現在配信可能なリソースパックはありません。"))
                                }
                                Command.SINGLE_SUCCESS
                            }
                    )
                    .then(
                        Commands.literal("status")
                            .requires { WinterPermissions.hasAdmin(it) }
                            .executes { ctx -> showResourcePackStatus(ctx, resourcePackService) }
                    )
                    .then(
                        Commands.literal("reload")
                            .requires { WinterPermissions.hasAdmin(it) }
                            .executes { ctx ->
                                val sender = ctx.source.sender
                                sender.sendMessage(miniMessage.deserialize("<yellow>[ResourcePack]</yellow> 設定を再読込し、SHA-1を確認しています..."))
                                resourcePackService.reloadAsync(broadcastToOnline = true).thenAccept { result ->
                                    val msg = buildString {
                                        append("<green>[ResourcePack]</green> 再読込完了: ")
                                        append("<white>有効 ${result.loadedCount}件</white>")
                                        append(" / <gray>スキップ ${result.skippedCount}件</gray>")
                                        if (result.removedPackIds.isNotEmpty()) {
                                            append(" / <yellow>解除 ${result.removedPackIds.size}件</yellow>")
                                        }
                                        append(" / <aqua>配信対象 ${result.pushedPlayerCount}人</aqua>")
                                        if (result.errors.isNotEmpty()) {
                                            append("\n<red>エラー (${result.errors.size}件):</red>\n")
                                            append(result.errors.joinToString("\n") { "<red>- $it</red>" })
                                        }
                                    }
                                    sender.sendMessage(miniMessage.deserialize(msg))
                                }
                                Command.SINGLE_SUCCESS
                            }
                    )
                    .then(
                        Commands.literal("push")
                            .requires { WinterPermissions.hasAdmin(it) }
                            .executes { ctx ->
                                val count = resourcePackService.sendToAllOnline()
                                ctx.source.sender.sendMessage(
                                    miniMessage.deserialize("<aqua>[ResourcePack]</aqua> オンライン <white>${count}人</white> へ同時配信しました。")
                                )
                                Command.SINGLE_SUCCESS
                            }
                            .then(
                                Commands.argument("player", StringArgumentType.word())
                                    .executes { ctx ->
                                        val arg = StringArgumentType.getString(ctx, "player")
                                        if (arg == "*" || arg.equals("all", ignoreCase = true)) {
                                            val count = resourcePackService.sendToAllOnline()
                                            ctx.source.sender.sendMessage(
                                                miniMessage.deserialize("<aqua>[ResourcePack]</aqua> オンライン <white>${count}人</white> へ同時配信しました。")
                                            )
                                            return@executes Command.SINGLE_SUCCESS
                                        }
                                        val target = resolveTargetPlayer(ctx, arg) ?: return@executes 0
                                        val sent = resourcePackService.sendToPlayer(target)
                                        val msg = if (sent) {
                                            "<aqua>[ResourcePack]</aqua> <white>${target.name}</white> へ同時配信しました。"
                                        } else {
                                            "<gray>[ResourcePack]</gray> 配信可能な有効パックがありません。"
                                        }
                                        ctx.source.sender.sendMessage(miniMessage.deserialize(msg))
                                        Command.SINGLE_SUCCESS
                                    }
                            )
                    )
                    .then(
                        Commands.literal("clear")
                            .requires { WinterPermissions.hasAdmin(it) }
                            .executes { ctx ->
                                val count = resourcePackService.clearFromAllOnline()
                                ctx.source.sender.sendMessage(
                                    miniMessage.deserialize("<yellow>[ResourcePack]</yellow> オンライン <white>${count}人</white> から管理パックを解除しました。")
                                )
                                Command.SINGLE_SUCCESS
                            }
                            .then(
                                Commands.argument("player", StringArgumentType.word())
                                    .executes { ctx ->
                                        val arg = StringArgumentType.getString(ctx, "player")
                                        if (arg == "*" || arg.equals("all", ignoreCase = true)) {
                                            val count = resourcePackService.clearFromAllOnline()
                                            ctx.source.sender.sendMessage(
                                                miniMessage.deserialize("<yellow>[ResourcePack]</yellow> オンライン <white>${count}人</white> から管理パックを解除しました。")
                                            )
                                            return@executes Command.SINGLE_SUCCESS
                                        }
                                        val target = resolveTargetPlayer(ctx, arg) ?: return@executes 0
                                        val removed = resourcePackService.clearFromPlayer(target)
                                        ctx.source.sender.sendMessage(
                                            miniMessage.deserialize("<yellow>[ResourcePack]</yellow> <white>${target.name}</white> から管理パック ${removed}件 を解除しました。")
                                        )
                                        Command.SINGLE_SUCCESS
                                    }
                            )
                    )
            )
            .then(
                Commands.literal("setup")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .executes { ctx -> openDialogWith(ctx) { setupDialog.openMain(it) } }
                    .then(stageSetup(mapConfigManager) {
                        sessionImpl.phase == jp.contest.winter.api.GamePhase.LOBBY && !caveGenerator.busy
                    })
                    .then(Commands.literal("generate").then(caveGeneration(caveGenerator)))
                    .then(Commands.literal("undo").then(
                        Commands.literal("cave").executes { ctx -> runAsPlayer(ctx, caveGenerator::undo) }
                    ))
                    .then(Commands.literal("sync").then(
                        Commands.literal("cave").executes { ctx -> runAsPlayer(ctx) { caveGenerator.sync(it) } }
                            .then(Commands.literal("force").executes { ctx -> runAsPlayer(ctx) { caveGenerator.sync(it, force = true) } })
                    ))
                    .then(Commands.literal("visualize").apply {
                        executes { ctx -> openDialogWith(ctx) { setupWandController.visualize(it) } }
                        for (mode in listOf("on", "off", "toggle")) {
                            then(Commands.literal(mode).executes { ctx ->
                                openDialogWith(ctx) { setupWandController.visualize(it, mode) }
                            })
                        }
                    })
                    .then(pointCommand("list", mapConfigManager)
                        .then(Commands.literal("cave").executes { caveGenerator.listCaves(it.source.sender) }))
                    .then(pointCommand("remove", mapConfigManager))
                    .then(
                        pointCommand("clear", mapConfigManager).then(
                            Commands.literal("hearth_region")
                                .executes { ctx ->
                                    val p = requirePlayer(ctx) ?: return@executes 0
                                    mapConfigManager.clearHearthRegion(p.world)
                                    p.sendMessage(
                                        miniMessage.deserialize("<yellow>[Setup]</yellow> 大囲炉裏領域をリセットしました（hearthCenter 基準 3×2×3 自動フォールバック）。")
                                    )
                                    Command.SINGLE_SUCCESS
                                }
                        )
                    )
                    .then(
                        Commands.literal("capture")
                            .then(
                                Commands.literal("hearth_lv")
                                    .then(
                                        Commands.argument("lv", IntegerArgumentType.integer(1, 4))
                                            .executes { ctx ->
                                                val p = requirePlayer(ctx) ?: return@executes 0
                                                val lv = IntegerArgumentType.getInteger(ctx, "lv")
                                                val targetRegion = mapConfigManager.at(p.location).shift(mapConfigManager.hearthRegion)
                                                val tpl = hearthTemplateManager.captureFromWorld(p.world, lv, targetRegion)
                                                p.sendMessage(
                                                    miniMessage.deserialize(
                                                        "<green>[Setup]</green> 大囲炉裏 <yellow>Lv.$lv</yellow> テンプレートを保存しました " +
                                                            "<gray>(サイズ: ${tpl.formatSize()} / ブロック数: ${tpl.blocks.size})</gray>"
                                                    )
                                                )
                                                Command.SINGLE_SUCCESS
                                            }
                                            .then(
                                                Commands.literal("we")
                                                    .executes { ctx ->
                                                        val p = requirePlayer(ctx) ?: return@executes 0
                                                        val lv = IntegerArgumentType.getInteger(ctx, "lv")
                                                        val weResult = WorldEditSelectionBridge.readSelection(p)
                                                        if (weResult !is WorldEditSelectionResult.Selected) {
                                                            val detail = miniMessage.escapeTags(
                                                                WorldEditSelectionBridge.buildMissingSelectionMessage(weResult)
                                                            )
                                                            p.sendMessage(miniMessage.deserialize("<red>$detail</red>"))
                                                            return@executes 0
                                                        }
                                                        val captureRegion = HearthRegion.fromBox(weResult.box)
                                                        val tpl = hearthTemplateManager.captureFromWorld(p.world, lv, captureRegion)
                                                        val targetRegion = mapConfigManager.at(p.location).shift(mapConfigManager.hearthRegion)
                                                        val sizeNote = if (tpl.sizeX != targetRegion.sizeX || tpl.sizeY != targetRegion.sizeY || tpl.sizeZ != targetRegion.sizeZ) {
                                                            "\n<yellow>⚠ サイズ差あり: テンプレート ${tpl.formatSize()} vs 大囲炉裏領域 ${targetRegion.formatSize()}。" +
                                                                "適用時は底面中央（minY揃え・X/Z中央揃え）で配置されます（同サイズ推奨）。</yellow>"
                                                        } else {
                                                            ""
                                                        }
                                                        p.sendMessage(
                                                            miniMessage.deserialize(
                                                                "<green>[Setup]</green> WorldEdit選択範囲から大囲炉裏 <yellow>Lv.$lv</yellow> テンプレートを保存しました " +
                                                                    "<gray>(サイズ: ${tpl.formatSize()} / ブロック数: ${tpl.blocks.size})</gray>$sizeNote"
                                                            )
                                                        )
                                                        Command.SINGLE_SUCCESS
                                                    }
                                            )
                                    )
                            )
                    )
                    .then(
                        Commands.literal("wand")
                            .executes { ctx ->
                                val p = requirePlayer(ctx) ?: return@executes 0
                                setupWandController.giveWand(p)
                                Command.SINGLE_SUCCESS
                            }
                    )
                    .then(
                        Commands.literal("set")
                            .then(Commands.literal("hearth").executes { ctx -> setupSetStation(ctx, setupDialog, mapConfigManager, "hearth") })
                            .then(
                                Commands.literal("hearth_region")
                                    .executes { ctx -> setupSetHearthRegion(ctx, setupWandController, mapConfigManager, forceConfirm = false) }
                                    .then(
                                        Commands.literal("confirm")
                                            .executes { ctx -> setupSetHearthRegion(ctx, setupWandController, mapConfigManager, forceConfirm = true) }
                                    )
                            )
                            .then(Commands.literal("hearth_pos1").executes { ctx -> setupSetHearthPos(ctx, setupDialog, mapConfigManager, isPos1 = true) })
                            .then(Commands.literal("hearth_pos2").executes { ctx -> setupSetHearthPos(ctx, setupDialog, mapConfigManager, isPos1 = false) })
                            .then(Commands.literal("nabe").executes { ctx -> setupSetStation(ctx, setupDialog, mapConfigManager, "nabe") })
                            .then(Commands.literal("mochi_usu").executes { ctx -> setupSetStation(ctx, setupDialog, mapConfigManager, "mochi_usu") })
                            .then(Commands.literal("shrine_box").executes { ctx -> setupSetStation(ctx, setupDialog, mapConfigManager, "shrine_box") })
                            .then(Commands.literal("repair").executes { ctx -> setupSetStation(ctx, setupDialog, mapConfigManager, "repair") })
                            .then(Commands.literal("dashboard").executes { ctx -> setupSetStation(ctx, setupDialog, mapConfigManager, "dashboard") })
                            .then(Commands.literal("garage").executes { ctx -> setupSetStation(ctx, setupDialog, mapConfigManager, "garage") })
                            .then(Commands.literal("thermometer").executes { ctx -> setupSetStation(ctx, setupDialog, mapConfigManager, "thermometer") })
                            .then(Commands.literal("lobby").executes { ctx -> setupSetStation(ctx, setupDialog, mapConfigManager, "lobby") })
                            .then(Commands.literal("base_spawn").executes { ctx -> setupSetStation(ctx, setupDialog, mapConfigManager, "base_spawn") })
                    )
                    .then(
                        Commands.literal("add")
                            .then(Commands.literal("nabe").executes { ctx -> setupAddPoint(ctx, setupDialog, mapConfigManager, "nabe") })
                            .then(Commands.literal("mochi_usu").executes { ctx -> setupAddPoint(ctx, setupDialog, mapConfigManager, "mochi_usu") })
                            .then(Commands.literal("shrine_box").executes { ctx -> setupAddPoint(ctx, setupDialog, mapConfigManager, "shrine_box") })
                            .then(Commands.literal("futon").executes { ctx -> setupAddPoint(ctx, setupDialog, mapConfigManager, "futon") })
                            .then(Commands.literal("enemy_waypoint").executes { ctx -> setupAddPoint(ctx, setupDialog, mapConfigManager, "enemy_waypoint") })
                            .then(Commands.literal("bear_spawn").executes { ctx -> setupAddPoint(ctx, setupDialog, mapConfigManager, "bear_spawn") })
                            .then(Commands.literal("bandit_spawn").executes { ctx -> setupAddPoint(ctx, setupDialog, mapConfigManager, "bandit_spawn") })
                            .then(Commands.literal("oni_spawn").executes { ctx -> setupAddPoint(ctx, setupDialog, mapConfigManager, "oni_spawn") })
                    )
                    .then(
                        Commands.literal("zone").apply {
                            ZoneId.entries.forEach { zone ->
                                then(Commands.literal(zone.name.lowercase()).executes { ctx ->
                                    setupSetZone(ctx, setupWandController, mapConfigManager, zone)
                                })
                            }
                        }
                    )
                    .then(
                        Commands.literal("destructible")
                            .then(
                                Commands.literal("add")
                                    .then(
                                        Commands.argument("name", StringArgumentType.word())
                                            .executes { ctx ->
                                                val p = requirePlayer(ctx) ?: return@executes 0
                                                val resolved = resolveSelectionOrNotify(p, setupWandController) ?: return@executes 0
                                                val name = StringArgumentType.getString(ctx, "name")
                                                mapConfigManager.addDestructibleRegion(name, mapConfigManager.localBox(p.location, resolved.box))
                                                val rangeText = WorldEditSelectionBridge.formatBox(resolved.box)
                                                val providerLabel = miniMessage.escapeTags(resolved.providerLabel)
                                                p.sendMessage(
                                                    miniMessage.deserialize(
                                                        "<green>[Setup]</green> 破壊エリア <yellow>${miniMessage.escapeTags(name)}</yellow> を登録しました。" +
                                                            " <gray>(取得元: $providerLabel / 範囲: $rangeText)</gray>"
                                                    )
                                                )
                                                Command.SINGLE_SUCCESS
                                            }
                                    )
                            )
                            .then(
                                Commands.literal("remove")
                                    .then(
                                        Commands.argument("name", StringArgumentType.word())
                                            .executes { ctx ->
                                                val name = StringArgumentType.getString(ctx, "name")
                                                val ok = mapConfigManager.removeDestructibleRegion(name)
                                                val msg = if (ok) "<yellow>[Setup]</yellow> 破壊エリア $name を削除しました。" else "<red>該当エリアが見つかりません: $name</red>"
                                                ctx.source.sender.sendMessage(miniMessage.deserialize(msg))
                                                Command.SINGLE_SUCCESS
                                            }
                                    )
                            )
                            .then(
                                Commands.literal("preview")
                                    .executes { ctx ->
                                        val p = requirePlayer(ctx) ?: return@executes 0
                                        setupWandController.previewDestructibles(p)
                                        Command.SINGLE_SUCCESS
                                    }
                            )
                    )
                    .then(
                        Commands.literal("world")
                            .then(Commands.literal("shiwasu").executes { ctx -> setupSetWorld(ctx, mapConfigManager, SeasonStage.SHIWASU) })
                            .then(Commands.literal("shogatsu").executes { ctx -> setupSetWorld(ctx, mapConfigManager, SeasonStage.SHOGATSU) })
                            .then(Commands.literal("setsubun").executes { ctx -> setupSetWorld(ctx, mapConfigManager, SeasonStage.SETSUBUN) })
                            .then(Commands.literal("risshun").executes { ctx -> setupSetWorld(ctx, mapConfigManager, SeasonStage.RISSHUN) })
                            .then(
                                Commands.literal("all_here")
                                    .executes { ctx ->
                                        val p = requirePlayer(ctx) ?: return@executes 0
                                        mapConfigManager.setAllWorlds(p.world.name)
                                        p.sendMessage(miniMessage.deserialize("<gold>[Setup]</gold> 全4節を <white>${p.world.name}</white> に一括設定しました！"))
                                        Command.SINGLE_SUCCESS
                                    }
                            )
                    )
            )
            .then(
                Commands.literal("vehicle")
                    .requires { WinterPermissions.hasAdmin(it) }
                    .then(
                        Commands.literal("spawn")
                            .executes { ctx ->
                                val player = requirePlayer(ctx) ?: return@executes 0
                                val anchor = setupDialog.rawTarget(player)
                                val loc = anchor.toLocation(player.world)
                                if (snowVehicleService.spawnVehicle(loc, player) != null) Command.SINGLE_SUCCESS else 0
                            }
                            .then(
                                Commands.literal("garage")
                                    .executes { ctx ->
                                        val player = requirePlayer(ctx) ?: return@executes 0
                                        val anchor = snowVehicleService.resolveGarageSpawnAnchor()
                                        val loc = anchor.toLocation(player.world)
                                        if (snowVehicleService.spawnVehicle(loc, player) != null) Command.SINGLE_SUCCESS else 0
                                    }
                            )
                    )
                    .then(
                        Commands.literal("clear")
                            .executes { ctx ->
                                val count = snowVehicleService.clearAll()
                                ctx.source.sender.sendMessage(
                                    miniMessage.deserialize("<yellow>[Vehicle]</yellow> 稼働中の雪上軽トラを一括撤去しました（撤去数: <white>$count</white>）。")
                                )
                                Command.SINGLE_SUCCESS
                            }
                    )
                    .then(
                        Commands.literal("status")
                            .executes { ctx ->
                                val list = snowVehicleService.getAllStates()
                                val garage = mapConfigManager.garageAnchor?.let(mapConfigManager.placement::shift)
                                val garageText = if (garage != null) {
                                    "<green>(${garage.x.toInt()}, ${garage.y.toInt()}, ${garage.z.toInt()})</green>"
                                } else {
                                    "<gray>未設定（拠点スポーン付近を使用）</gray>"
                                }
                                val sb = StringBuilder()
                                sb.append("<aqua><bold>[雪上軽トラ ステータス]</bold></aqua>\n")
                                sb.append("<gray>車庫アンカー:</gray> $garageText / <gray>稼働数:</gray> <white>${list.size}</white>\n")
                                if (list.isEmpty()) {
                                    sb.append("<gray>現在稼働中の車両はありません。</gray>")
                                } else {
                                    list.forEachIndexed { idx, v ->
                                        val driverText = v.driverId?.let { Bukkit.getPlayer(it)?.name ?: "乗車中" } ?: "無人"
                                        val passengerText = v.passengerId?.let { Bukkit.getPlayer(it)?.name ?: "乗車中" } ?: "空席"
                                        sb.append(
                                            "<white>#${idx + 1}</white> <gray>(${v.x.toInt()},${v.y.toInt()},${v.z.toInt()}) " +
                                                "速度:${v.speedKmh()}km/h 荷台:${v.cargoUsedSlots()}/${VehicleBalance.CARGO_INVENTORY_SIZE}枠 運転:$driverText 助手:$passengerText</gray>\n"
                                        )
                                    }
                                }
                                ctx.source.sender.sendMessage(miniMessage.deserialize(sb.toString().trimEnd()))
                                Command.SINGLE_SUCCESS
                            }
                    )
            )
            .build()

        commands.register(root, "極寒ニッポン防衛記 コマンド")
    }

    private fun gateToggle(command: String, enabled: Boolean, configManager: MapConfigManager) =
        Commands.literal(command)
            .requires { WinterPermissions.hasAdmin(it) }
            .executes { ctx ->
                val sender = ctx.source.sender
                if (!configManager.setGateNegotiationEnabled(enabled)) {
                    sender.sendMessage(miniMessage.deserialize("<red>門前交渉イベントの設定を保存できませんでした。</red>"))
                    return@executes 0
                }
                val state = if (enabled) "ON" else "OFF"
                sender.sendMessage(miniMessage.deserialize("<gold>門前交渉イベント：$state</gold>（設定を保存しました）"))
                Command.SINGLE_SUCCESS
            }

    private fun startWithPreset(
        ctx: CommandContext<CommandSourceStack>,
        sessionImpl: SessionServiceImpl,
        preset: TimePreset?
    ): Int {
        if (preset != null) {
            sessionImpl.selectPreset(preset)
        }
        val started = sessionImpl.startSession(ctx.source.sender as? Player)
        if (!started) {
            ctx.source.sender.sendMessage(miniMessage.deserialize("<red>セッションを開始できません。進行状況とサーバーログを確認してください。</red>"))
            return 0
        }
        return Command.SINGLE_SUCCESS
    }

    private fun forceStage(
        ctx: CommandContext<CommandSourceStack>,
        sessionImpl: SessionServiceImpl,
        stage: SeasonStage,
        fadeStyle: FadeStyle
    ): Int {
        if (sessionImpl.phase != GamePhase.ACTIVE && sessionImpl.phase != GamePhase.TRANSITIONING) {
            if (startWithPreset(ctx, sessionImpl, null) == 0) return 0
            if (stage == SeasonStage.SHIWASU) {
                ctx.source.sender.sendMessage(
                    miniMessage.deserialize("<aqua>セッションを開始しました:</aqua> <yellow>${stage.displayName}</yellow>")
                )
                return Command.SINGLE_SUCCESS
            }
        }
        sessionImpl.transitionToStage(stage, fadeStyle, isTimeoutForced = false)
        ctx.source.sender.sendMessage(
            miniMessage.deserialize("<aqua>ステージ遷移を開始:</aqua> <yellow>${stage.displayName}</yellow> ($fadeStyle)")
        )
        return Command.SINGLE_SUCCESS
    }

    private fun showStatus(
        ctx: CommandContext<CommandSourceStack>,
        services: WinterServices,
        baseDefenseImpl: BaseDefenseServiceImpl
    ): Int {
        val sender = ctx.source.sender
        val session = services.session
        val sleep = session.getSleepStatus()
        val remainingText = session.remainingSeconds?.let { "${it}秒" } ?: "無制限"
        val phaseText = when {
            (session as? SessionServiceImpl)?.isRecovering == true -> "RECOVERING"
            (session as? SessionServiceImpl)?.isEmptyPaused == true -> "EMPTY_PAUSED"
            else -> session.phase.name
        }
        val weapons = services.weaponRegistry.getAll().joinToString(", ") { it.weaponItemId.displayName }

        sender.sendMessage(
            miniMessage.deserialize(
                "<gold><bold>[極寒ニッポン防衛記 ステータス]</bold></gold>\n" +
                    "<gray>セッションID:</gray> <white>${session.sessionId}</white>\n" +
                    "<gray>フェーズ:</gray> <aqua>$phaseText</aqua> / <gray>ステージ:</gray> <yellow>${session.currentStage.displayName}</yellow> <gray>(残り: $remainingText)</gray>\n" +
                    "<gray>プリセット:</gray> <white>${session.selectedPreset.displayName}</white> / <gray>就寝:</gray> <white>${sleep.sleepingCount}/${sleep.requiredCount}</white>\n" +
                    "<gray>大囲炉裏HP:</gray> <green>${baseDefenseImpl.hearthHp.toInt()}</green> / ${baseDefenseImpl.hearthMaxHp.toInt()}\n" +
                    "<gray>破損ブロック:</gray> <white>${baseDefenseImpl.getBrokenBlocks().size} / ${baseDefenseImpl.registeredBlockCount()}</white> <gray>(資材: ${baseDefenseImpl.repairMaterialPool})</gray>\n" +
                    "<gray>登録武器:</gray> <white>${weapons.ifBlank { "なし" }}</white>"
            )
        )
        return Command.SINGLE_SUCCESS
    }

    private fun openDialog(ctx: CommandContext<CommandSourceStack>, dialog: Dialog): Int {
        val sender = ctx.source.sender
        if (sender !is Player) {
            sender.sendMessage(miniMessage.deserialize("<red>このコマンドはプレイヤーのみ実行できます。</red>"))
            return 0
        }
        sender.showDialog(dialog)
        return Command.SINGLE_SUCCESS
    }

    private fun openDialogWith(ctx: CommandContext<CommandSourceStack>, opener: (Player) -> Unit): Int =
        runAsPlayer(ctx) { player ->
            opener(player)
            Command.SINGLE_SUCCESS
        }

    private fun runAsPlayer(ctx: CommandContext<CommandSourceStack>, action: (Player) -> Int): Int {
        val sender = ctx.source.sender
        if (sender !is Player) {
            sender.sendMessage(miniMessage.deserialize("<red>このコマンドはプレイヤーのみ実行できます。</red>"))
            return 0
        }
        return action(sender)
    }

    private fun giveCustomItem(
        ctx: CommandContext<CommandSourceStack>,
        skillImpl: SkillServiceImpl,
        amount: Int
    ): Int {
        val player = ctx.source.sender as? Player ?: run {
            ctx.source.sender.sendMessage(miniMessage.deserialize("<red>プレイヤーのみ実行できます。</red>"))
            return 0
        }
        val raw = StringArgumentType.getString(ctx, "itemId").trim().lowercase()
        if (raw == "yaminabe") {
            player.inventory.addItem(skillImpl.createYaminabe(amount))
            player.sendMessage(miniMessage.deserialize("<dark_purple>温かい闇鍋</dark_purple> ×$amount を付与しました。"))
            return Command.SINGLE_SUCCESS
        }
        val itemId = ItemId.fromKey(raw) ?: runCatching { ItemId.valueOf(raw.uppercase()) }.getOrNull()
        if (itemId == null) {
            val validKeys = ItemCatalog.entries.joinToString(", ") { it.key }
            player.sendMessage(miniMessage.deserialize("<red>不明なアイテムID: $raw</red>\n<gray>有効: $validKeys</gray>"))
            return 0
        }
        player.inventory.addItem(skillImpl.createItem(itemId, amount))
        player.sendMessage(miniMessage.deserialize("<green>${itemId.displayName}</green> ×$amount を付与しました。"))
        return Command.SINGLE_SUCCESS
    }

    private fun addSkillExpDebug(
        ctx: CommandContext<CommandSourceStack>,
        skillImpl: SkillServiceImpl,
        skillId: SkillId
    ): Int {
        val player = ctx.source.sender as? Player ?: run {
            ctx.source.sender.sendMessage(miniMessage.deserialize("<red>プレイヤーのみ実行できます。</red>"))
            return 0
        }
        val exp = IntegerArgumentType.getInteger(ctx, "exp")
        val updated = skillImpl.addSkillExp(player, skillId, exp)
        player.sendMessage(
            miniMessage.deserialize(
                "<gold>${skillId.displayName}</gold> EXP +$exp → " +
                    "<white>Lv.${updated.level} (${updated.currentExp}/${updated.nextLevelExp})</white>"
            )
        )
        return Command.SINGLE_SUCCESS
    }

    private fun requirePlayer(ctx: CommandContext<CommandSourceStack>): Player? {
        val player = ctx.source.sender as? Player
        if (player == null) {
            ctx.source.sender.sendMessage(miniMessage.deserialize("<red>プレイヤーのみ実行できます。</red>"))
        }
        return player
    }

    private fun stageSetup(manager: MapConfigManager, available: () -> Boolean): com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> {
        fun info(ctx: CommandContext<CommandSourceStack>): Int {
            val sender = ctx.source.sender
            manager.reference?.let { sender.sendMessage(Component.text("師走の基準原点 (${it.x}, ${it.y}, ${it.z})")) }
            for (stage in SeasonStage.entries) {
                val p = manager.mapper[stage]
                val shared = SeasonStage.entries.any { it != stage && manager.mapper[it].worldName == p.worldName }
                sender.sendMessage(Component.text("${stage.displayName} ${p.worldName} (${p.offsetX}, ${p.offsetY}, ${p.offsetZ}) " +
                    if (shared) "同一ワールド配置" else "単独配置"))
            }
            manager.pairs().forEach { (text, warning) ->
                sender.sendMessage(Component.text(if (warning) "⚠ 警告 $text" else text))
            }
            return 1
        }
        fun checkSetup(ctx: CommandContext<CommandSourceStack>): Boolean {
            if (available()) return true
            ctx.source.sender.sendMessage(Component.text("試合中・洞窟処理中は変更できません。"))
            return false
        }
        val root = Commands.literal("stage").then(Commands.literal("info").executes(::info))
        val origin = Commands.literal("origin")
        val offset = Commands.literal("offset")
        val tp = Commands.literal("tp")
        val names = SeasonStage.entries.associateBy { it.name.lowercase() } +
            mapOf("shiwatsu" to SeasonStage.SHIWASU, "setsbun" to SeasonStage.SETSUBUN)
        for ((name, stage) in names) {
            origin.then(Commands.literal(name).executes { ctx ->
                val player = requirePlayer(ctx) ?: return@executes 0
                if (!checkSetup(ctx)) return@executes 0
                val pos = jp.contest.winter.api.BlockPos.from(player.location)
                val base = if (stage == SeasonStage.SHIWASU) pos else manager.reference
                if (base == null) {
                    player.sendMessage(Component.text("先に /winter setup stage origin shiwasu を実行してください。"))
                    return@executes 0
                }
                manager.configure(stage, player.world.name, pos.copy(x = pos.x-base.x, y = pos.y-base.y, z = pos.z-base.z), base)
                info(ctx)
            })
            tp.then(Commands.literal(name).executes { ctx ->
                val player = requirePlayer(ctx) ?: return@executes 0
                if (!checkSetup(ctx)) return@executes 0
                val world = Bukkit.getWorld(manager.mapper[stage].worldName)
                if (world == null) {
                    player.sendMessage(Component.text("対象ワールドが未ロードです。"))
                    return@executes 0
                }
                val point = manager.mapper.toStagePoint(manager.hearthRegion.safeRespawnPoint(), stage)
                player.teleportAsync(point.toLocation(world))
                1
            })
            val dz = Commands.argument("dz", IntegerArgumentType.integer(-60000000, 60000000)).executes { ctx ->
                if (!checkSetup(ctx)) return@executes 0
                fun int(key: String) = IntegerArgumentType.getInteger(ctx, key)
                manager.configure(stage, StringArgumentType.getString(ctx, "world"),
                    jp.contest.winter.api.BlockPos(int("dx"), int("dy"), int("dz")))
                info(ctx)
            }
            val dy = Commands.argument("dy", IntegerArgumentType.integer(-4096, 4096)).then(dz)
            val dx = Commands.argument("dx", IntegerArgumentType.integer(-60000000, 60000000)).then(dy)
            offset.then(Commands.literal(name).then(Commands.argument("world", StringArgumentType.string()).then(dx)))
        }
        return root.then(origin).then(offset).then(tp)
    }

    private fun setupSetHearthPos(
        ctx: CommandContext<CommandSourceStack>,
        setupDialog: SetupDialog,
        mapConfigManager: MapConfigManager,
        isPos1: Boolean
    ): Int {
        val p = requirePlayer(ctx) ?: return 0
        val anchor = setupDialog.rawTarget(p)
        val pos = anchor.toBlockPos()
        if (isPos1) {
            mapConfigManager.setHearthPos1(p.uniqueId, pos)
            p.sendMessage(miniMessage.deserialize("<yellow>[Setup]</yellow> hearth_pos1 を <white>(${pos.x}, ${pos.y}, ${pos.z})</white> に設定しました。"))
        } else {
            mapConfigManager.setHearthPos2(p.uniqueId, pos)
            p.sendMessage(miniMessage.deserialize("<aqua>[Setup]</aqua> hearth_pos2 を <white>(${pos.x}, ${pos.y}, ${pos.z})</white> に設定しました。"))
        }
        val manual = mapConfigManager.getHearthManualSelection(p.uniqueId)
        if (manual != null) {
            p.sendMessage(
                miniMessage.deserialize(
                    "<green>2点揃いました:</green> ${manual.formatRange()} (${manual.formatSize()}) — " +
                        "<white>/winter setup set hearth_region</white> で確定保存できます。"
                )
            )
        }
        return Command.SINGLE_SUCCESS
    }

    private fun setupSetHearthRegion(
        ctx: CommandContext<CommandSourceStack>,
        wandController: SetupWandController,
        mapConfigManager: MapConfigManager,
        forceConfirm: Boolean
    ): Int {
        val p = requirePlayer(ctx) ?: return 0
        if (forceConfirm) {
            val pending = mapConfigManager.consumePendingOversizeHearth(p.uniqueId)
            if (pending != null) {
                mapConfigManager.setHearthRegion(pending, p.world)
                p.sendMessage(
                    miniMessage.deserialize(
                        "<gold>[Setup]</gold> 大囲炉裏領域を確定保存しました: <white>${pending.formatRange()}</white> " +
                            "<gray>(サイズ: ${pending.formatSize()})</gray>"
                    )
                )
                return Command.SINGLE_SUCCESS
            }
        }
        val weResult = WorldEditSelectionBridge.readSelection(p)
        val manualBox = mapConfigManager.getHearthManualSelection(p.uniqueId)?.toBoundingBox3i()
        val wandBox = wandController.getSelectionBox(p.uniqueId)
        val resolved = WorldEditSelectionBridge.resolveZoneSelection(manualBox ?: wandBox, weResult) ?: run {
            val detail = miniMessage.escapeTags(WorldEditSelectionBridge.buildMissingSelectionMessage(weResult))
            p.sendMessage(
                miniMessage.deserialize(
                    "<red>$detail</red>\n<gray>手動指定フォールバック: /winter setup set hearth_pos1 と hearth_pos2 を指定してください。</gray>"
                )
            )
            return 0
        }
        val region = HearthRegion.fromBox(mapConfigManager.localBox(p.location, resolved.box))
        val providerLabel = miniMessage.escapeTags(resolved.providerLabel)
        if (region.isOversized() && !forceConfirm) {
            val confirmed = mapConfigManager.consumePendingOversizeHearth(p.uniqueId, region)
            if (confirmed == null) {
                mapConfigManager.markPendingOversizeHearth(p.uniqueId, region)
                p.sendMessage(
                    miniMessage.deserialize(
                        "<red><bold>⚠ 過大な領域サイズ警告:</bold></red> ${region.formatRange()} (${region.formatSize()} / 一辺 ${HearthRegion.OVERSIZE_WARN_THRESHOLD} ブロック超)\n" +
                            "<yellow>誤登録でないことを確認した上で、30秒以内に <white>/winter setup set hearth_region confirm</white> を実行してください。</yellow>"
                    )
                )
                return Command.SINGLE_SUCCESS
            }
        }
        mapConfigManager.setHearthRegion(region, p.world)
        p.sendMessage(
            miniMessage.deserialize(
                "<green>[Setup]</green> 大囲炉裏領域を保存しました: <white>${region.formatRange()}</white> " +
                    "<gray>(サイズ: ${region.formatSize()} / 取得元: $providerLabel)</gray>"
            )
        )
        return Command.SINGLE_SUCCESS
    }

    private fun setupSetStation(
        ctx: CommandContext<CommandSourceStack>,
        setupDialog: SetupDialog,
        mapConfigManager: MapConfigManager,
        target: String
    ): Int {
        val p = requirePlayer(ctx) ?: return 0
        if (target == PointKind.SHRINE.key) {
            return if (setupDialog.placeShrineBox(p, replaceFirst = true)) Command.SINGLE_SUCCESS else 0
        }
        val anchor = setupDialog.resolveTargetAnchor(p)
        when (target) {
            "hearth" -> mapConfigManager.setHearth(anchor, p.world)
            "nabe" -> mapConfigManager.setNabe(anchor, p.world)
            "mochi_usu" -> mapConfigManager.setMochiUsu(anchor, p.world)
            "repair" -> mapConfigManager.setRepairDepot(anchor, p.world)
            "dashboard" -> mapConfigManager.setDashboard(anchor, p.world)
            "garage" -> mapConfigManager.setGarage(anchor, p.world)
            "thermometer" -> mapConfigManager.setThermometer(anchor, p.world)
            "lobby" -> mapConfigManager.setLobbySpawn(setupDialog.rawTarget(p))
            "base_spawn" -> mapConfigManager.setBaseSpawn(anchor)
        }
        p.sendMessage(
            miniMessage.deserialize(
                "<green>[Setup]</green> $target を <white>(${anchor.x.toInt()}, ${anchor.y.toInt()}, ${anchor.z.toInt()})</white> に保存＆即時配置しました。"
            )
        )
        return Command.SINGLE_SUCCESS
    }

    private fun caveGeneration(service: CaveGeneratorService) = Commands.literal("cave").apply {
        fun run(ctx: CommandContext<CommandSourceStack>, args: Int, force: Boolean) = runAsPlayer(ctx) { player ->
            val length = if (args > 0) IntegerArgumentType.getInteger(ctx, "length") else 60
            if (args == 2) service.generate(player, length, LongArgumentType.getLong(ctx, "seed"), force)
            else service.generate(player, length, force = force)
        }
        fun force(args: Int) = Commands.literal("force").executes { run(it, args, true) }
        executes { run(it, 0, false) }
        then(force(0))
        then(Commands.argument("length", IntegerArgumentType.integer())
            .executes { run(it, 1, false) }.then(force(1))
            .then(Commands.argument("seed", LongArgumentType.longArg())
                .executes { run(it, 2, false) }.then(force(2))))
    }

    private fun pointCommand(action: String, manager: MapConfigManager) = Commands.literal(action).apply {
        for (kind in PointKind.entries) {
            val target = Commands.literal(kind.key)
            when (action) {
                "list" -> target.executes { ctx ->
                    val sender = ctx.source.sender
                    val points = manager.points(kind)
                    sender.sendMessage(miniMessage.deserialize("<gold>${kind.label}（${points.size}件）</gold>"))
                    points.forEachIndexed { i, point ->
                        val reason = if (!kind.isEnemySpawn) null else
                            manager.spawnExclusion(kind, point, (sender as? Player)?.world)
                        val warning = reason?.let { " <red>[警告: $it]</red>" }.orEmpty()
                        sender.sendMessage(miniMessage.deserialize("#${i + 1} ${point.coordinates()}$warning"))
                    }
                    Command.SINGLE_SUCCESS
                }
                "remove" -> target.then(Commands.argument("index", IntegerArgumentType.integer(1)).executes { ctx ->
                    val player = requirePlayer(ctx) ?: return@executes 0
                    val index = IntegerArgumentType.getInteger(ctx, "index")
                    if (index > manager.points(kind).size) {
                        player.sendMessage(miniMessage.deserialize("<red>番号が範囲外です。/winter setup list ${kind.key}</red>"))
                        return@executes 0
                    }
                    manager.removePoints(kind, index, player.world)
                    player.sendMessage(miniMessage.deserialize("<green>${kind.label} #$index を削除しました。</green>"))
                    Command.SINGLE_SUCCESS
                })
                "clear" -> target.executes { ctx ->
                    val player = requirePlayer(ctx) ?: return@executes 0
                    manager.removePoints(kind, null, player.world)
                    player.sendMessage(miniMessage.deserialize("<green>${kind.label}を全件削除しました。</green>"))
                    Command.SINGLE_SUCCESS
                }
            }
            then(target)
        }
    }

    private fun debugEnemyImpact(ctx: CommandContext<CommandSourceStack>, combat: CombatServiceImpl, blowaway: Boolean): Int {
        val player = requirePlayer(ctx) ?: return 0
        val applied = combat.debugEnemyImpact(player, blowaway)
        player.sendMessage(miniMessage.deserialize(
            if (applied) "<green>敵にノックバックを適用しました。</green>"
            else "<yellow>付近に適用可能な敵がいません。</yellow>"
        ))
        return if (applied) Command.SINGLE_SUCCESS else 0
    }

    private fun setupAddPoint(
        ctx: CommandContext<CommandSourceStack>,
        setupDialog: SetupDialog,
        mapConfigManager: MapConfigManager,
        target: String
    ): Int {
        val p = requirePlayer(ctx) ?: return 0
        if (target == PointKind.SHRINE.key) {
            return if (setupDialog.placeShrineBox(p, replaceFirst = false)) Command.SINGLE_SUCCESS else 0
        } else if (target == "nabe" || target == "mochi_usu") {
            val kind = PointKind.entries.first { it.key == target }
            val loc = mapConfigManager.local(p.location)
            val point = AnchorPoint(loc.x, loc.y, loc.z, loc.yaw)
            if (!mapConfigManager.addCookingStation(kind, point, p.world)) {
                p.sendMessage(miniMessage.deserialize("<red>この位置にはすでに設備があります。</red>"))
                return 0
            }
            p.sendMessage(miniMessage.deserialize("<green>${kind.label}を追加しました ${point.coordinates()}</green>"))
        } else if (target == "futon") {
            val anchor = setupDialog.resolveTargetAnchor(p)
            mapConfigManager.addFuton(anchor, p.world)
            p.sendMessage(miniMessage.deserialize("<green>布団を追加しました ${anchor.coordinates()}</green>"))
        } else if (target == PointKind.ENEMY_WAYPOINT.key) {
            val loc = mapConfigManager.local(p.location)
            mapConfigManager.addSpawn(PointKind.ENEMY_WAYPOINT, AnchorPoint(loc.x, loc.y, loc.z, loc.yaw))
            p.sendMessage(miniMessage.deserialize("<green>敵の中継地点を登録しました。</green>"))
        } else {
            setupDialog.addSpawn(p, PointKind.entries.first { it.key == target })
        }
        return Command.SINGLE_SUCCESS
    }

    private fun resolveSelectionOrNotify(
        player: Player,
        wandController: SetupWandController
    ): jp.contest.winter.setup.ResolvedSelection? {
        val wandBox = wandController.getSelectionBox(player.uniqueId)
        val weResult = WorldEditSelectionBridge.readSelection(player)
        return WorldEditSelectionBridge.resolveZoneSelection(wandBox, weResult) ?: run {
            val detail = miniMessage.escapeTags(WorldEditSelectionBridge.buildMissingSelectionMessage(weResult))
            player.sendMessage(miniMessage.deserialize("<red>$detail</red>"))
            null
        }
    }

    private fun setupSetZone(
        ctx: CommandContext<CommandSourceStack>,
        wandController: SetupWandController,
        mapConfigManager: MapConfigManager,
        zoneId: ZoneId
    ): Int {
        val p = requirePlayer(ctx) ?: return 0
        val resolved = resolveSelectionOrNotify(p, wandController) ?: return 0
        mapConfigManager.setZone(zoneId, mapConfigManager.localBox(p.location, resolved.box))
        val rangeText = WorldEditSelectionBridge.formatBox(resolved.box)
        val providerLabel = miniMessage.escapeTags(resolved.providerLabel)
        p.sendMessage(
            miniMessage.deserialize(
                "<green>[Setup]</green> ゾーン <aqua>${zoneId.displayName}</aqua> を保存しました。" +
                    " <gray>(取得元: $providerLabel / 範囲: $rangeText)</gray>"
            )
        )
        return Command.SINGLE_SUCCESS
    }

    private fun setupSetWorld(
        ctx: CommandContext<CommandSourceStack>,
        mapConfigManager: MapConfigManager,
        stage: SeasonStage
    ): Int {
        val p = requirePlayer(ctx) ?: return 0
        mapConfigManager.setWorld(stage, p.world.name)
        p.sendMessage(miniMessage.deserialize("<green>[Setup]</green> ${stage.displayName} → <white>${p.world.name}</white> に設定しました。"))
        return Command.SINGLE_SUCCESS
    }

    private fun resolveTargetPlayer(ctx: CommandContext<CommandSourceStack>, playerName: String?): Player? {
        if (playerName != null) {
            val found = Bukkit.getPlayerExact(playerName)
            if (found == null) {
                ctx.source.sender.sendMessage(miniMessage.deserialize("<red>プレイヤー '$playerName' が見つかりません。</red>"))
            }
            return found
        }
        val sender = ctx.source.sender
        if (sender is Player) return sender
        sender.sendMessage(miniMessage.deserialize("<red>コンソールから実行する場合はプレイヤー名を指定してください。</red>"))
        return null
    }

    private fun debugSpawnType(name: String, combat: CombatServiceImpl, type: EnemyType) =
        Commands.literal(name)
            .executes { ctx -> debugSpawnEnemy(ctx, combat, type, random = false) }
            .then(Commands.literal("random").executes { ctx -> debugSpawnEnemy(ctx, combat, type, random = true) })

    private fun debugSpawnLocation(player: Player): Location {
        val current = player.location
        val target = player.getTargetBlockExact(16) ?: return current
        if (target.y + 2 >= player.world.maxHeight) return current
        val feet = target.getRelative(BlockFace.UP)
        val head = feet.getRelative(BlockFace.UP)
        if (!feet.isPassable || feet.isLiquid || !head.isPassable || head.isLiquid) return current
        return feet.location.add(0.5, 0.0, 0.5).apply { yaw = current.yaw }
    }

    private fun debugSpawnEnemy(
        ctx: CommandContext<CommandSourceStack>,
        combatImpl: CombatServiceImpl,
        type: EnemyType,
        random: Boolean
    ): Int {
        val player = requirePlayer(ctx) ?: return 0
        val entity = if (random) combatImpl.spawnRegistered(type, player.world)
            else combatImpl.spawnDebugAt(type, debugSpawnLocation(player))
        if (entity == null) {
            val message = if (random) "有効な登録スポーン地点がありません" else "敵の召喚に失敗しました"
            player.sendMessage(miniMessage.deserialize("<red>$message: ${type.displayName}</red>"))
            return 0
        }
        val spawnLoc = entity.location
        val maxHp = entity.getAttribute(Attribute.MAX_HEALTH)?.value?.toInt() ?: entity.health.toInt()
        player.sendMessage(
            miniMessage.deserialize(
                "<green>[召喚]</green> <yellow>${type.displayName}</yellow> " +
                    "<gray>(HP: ${maxHp} / 座標: ${spawnLoc.blockX}, ${spawnLoc.blockY}, ${spawnLoc.blockZ})</gray>"
            )
        )
        return Command.SINGLE_SUCCESS
    }

    private fun showCombatStatus(
        ctx: CommandContext<CommandSourceStack>,
        combatImpl: CombatServiceImpl
    ): Int {
        val snap = combatImpl.getCombatStatusSnapshot()
        val spawningText = if (snap.spawningActive) "<green>稼働中</green>" else "<gray>停止中</gray>"
        val bossText = if (snap.snowOniHp != null && snap.snowOniMaxHp != null) {
            "<aqua>${snap.snowOniHp.toInt()} / ${snap.snowOniMaxHp.toInt()}</aqua>"
        } else {
            "<gray>未出現</gray>"
        }
        ctx.source.sender.sendMessage(
            miniMessage.deserialize(
                "<gold><bold>[戦闘ステータス]</bold></gold>\n" +
                    "<gray>ステージ:</gray> <yellow>${snap.activeStage.displayName}</yellow> / <gray>湧き:</gray> $spawningText <gray>(圧力Lv.${snap.escalationTier})</gray>\n" +
                    "<gray>敵数:</gray> <white>合計 ${snap.totalEnemies}</white> <gray>(野盗: ${snap.banditCount} / 雪鬼: ${snap.snowOniCount} / 子分: ${snap.minionCount} / 冬熊: ${snap.bearCount})</gray>\n" +
                    "<gray>雪鬼HP:</gray> $bossText\n" +
                    "<gray>伸びる餅稼働数:</gray> <white>${snap.activeStretchingMochiCount}</white>"
            )
        )
        return Command.SINGLE_SUCCESS
    }

    private fun sendDebugToast(
        ctx: CommandContext<CommandSourceStack>,
        hudImpl: HudServiceImpl,
        priority: ToastPriority
    ): Int {
        val raw = StringArgumentType.getString(ctx, "message")
        (ctx.source.sender as? Player)?.let { hudImpl.attachPlayer(it) }
        hudImpl.pushToast(miniMessage.deserialize(raw), priority, 70L)
        ctx.source.sender.sendMessage(
            miniMessage.deserialize("<green>トースト通知を送信:</green> <gray>[${priority.name}]</gray> $raw")
        )
        return Command.SINGLE_SUCCESS
    }

    private fun showResourcePackStatus(
        ctx: CommandContext<CommandSourceStack>,
        resourcePackService: ResourcePackService
    ): Int {
        val snap = resourcePackService.getStatusSnapshot()
        val enabledText = if (snap.enabled) "<green>有効</green>" else "<gray>無効</gray>"
        val joinText = if (snap.sendOnJoin) "<green>ON</green>" else "<gray>OFF</gray>"
        val replaceText = if (snap.replaceExisting) "<yellow>置換</yellow>" else "<green>追加</green>"
        val requiredText = if (snap.required) "<red>必須</red>" else "<gray>任意</gray>"
        val reloadText = if (snap.isReloading) " <yellow>(再読込中)</yellow>" else ""

        val sb = StringBuilder()
        sb.append("<gold><bold>[リソースパック配信ステータス]</bold></gold>$reloadText\n")
        sb.append("<gray>配信:</gray> $enabledText / <gray>参加時:</gray> $joinText / <gray>方式:</gray> $replaceText / <gray>適用:</gray> $requiredText\n")
        sb.append("<gray>有効パック (${snap.activePacks.size}件):</gray>\n")
        if (snap.activePacks.isEmpty()) {
            sb.append("  <gray>なし（config/resourcepacks.yml を設定し /winter rp reload）</gray>")
        } else {
            snap.activePacks.forEachIndexed { idx, pack ->
                sb.append("  <white>${idx + 1}. ${pack.id}</white> ")
                sb.append("<gray>[${pack.sha1.take(8)} / ${pack.hashSource.label}]</gray> ")
                sb.append("<aqua>${pack.uri}</aqua>\n")
            }
        }
        if (snap.statusCounts.isNotEmpty()) {
            val summary = snap.statusCounts.entries.joinToString(", ") { "${it.key.name}:${it.value}" }
            sb.append("<gray>クライアント応答:</gray> <white>$summary</white>\n")
        }
        if (snap.lastErrors.isNotEmpty()) {
            sb.append("<red>直近エラー (${snap.lastErrors.size}件):</red>\n")
            snap.lastErrors.forEach { sb.append("  <red>- $it</red>\n") }
        }
        ctx.source.sender.sendMessage(miniMessage.deserialize(sb.toString().trimEnd()))
        return Command.SINGLE_SUCCESS
    }
}
