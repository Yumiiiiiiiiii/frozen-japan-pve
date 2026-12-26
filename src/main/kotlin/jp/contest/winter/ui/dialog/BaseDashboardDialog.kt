package jp.contest.winter.ui.dialog

import jp.contest.winter.ui.engine.CanvasDialogBuilder
import jp.contest.winter.ui.engine.UiClickRouter
import io.papermc.paper.dialog.Dialog
import io.papermc.paper.registry.data.dialog.ActionButton
import io.papermc.paper.registry.data.dialog.DialogBase
import io.papermc.paper.registry.data.dialog.action.DialogAction
import io.papermc.paper.registry.data.dialog.type.DialogType
import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.SessionService
import jp.contest.winter.api.TemperatureService
import jp.contest.winter.skill.ItemFactory
import jp.contest.winter.skill.SkillServiceImpl
import jp.contest.winter.ui.hud.HudLayout
import jp.contest.winter.world.BaseDefenseServiceImpl
import jp.contest.winter.world.DeliveryOutcome
import jp.contest.winter.world.HearthCostCategory
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Sound
import org.bukkit.entity.Player
import kotlin.math.roundToInt

/**
 * 拠点管理盤 Dialog（モック準拠: 大囲炉裏HP / 外気温 / 修復資材 / 就寝状況＋アクションボタン）。
 */
object BaseDashboardDialog {
    private val mm = MiniMessage.miniMessage()

    fun create(
        player: Player,
        session: SessionService,
        baseDefense: BaseDefenseServiceImpl,
        temperature: TemperatureService,
        skill: SkillServiceImpl,
        onOpenCold: (Player) -> Unit,
        onOpenRecipe: (Player) -> Unit,
        onOpenAllySummon: (Player) -> Unit,
        onSummonVehicleAtGarage: (Player) -> Unit = {},
        onReopen: (Player) -> Unit,
        onOpenNegotiation: ((Player) -> Unit)? = null,
        onGiveUpVote: ((Player) -> Unit)? = null,
        giveUpVotes: Int = 0,
        giveUpRequired: Int = 1,
        allyCounts: Pair<Int, Int> = 0 to 0
    ): Dialog {
        val hp = baseDefense.hearthHp.roundToInt()
        val maxHp = baseDefense.hearthMaxHp.roundToInt().coerceAtLeast(1)
        val hpRatio = (baseDefense.hearthHp / baseDefense.hearthMaxHp.coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
        val hpBadge = when {
            hpRatio >= 0.6 -> "安定"
            hpRatio >= 0.3 -> "注意"
            else -> "危険"
        }

        val stage = session.currentStage
        val ambientC = temperature.getAmbientTemperature(player.location, stage).roundToInt()
        val remainingText = session.remainingSeconds?.let { sec ->
            "残り %02d:%02d".format(sec / 60, sec % 60)
        } ?: if (stage.hasTimeLimit) "--:--" else "∞ ボス戦"

        val pool = baseDefense.repairMaterialPool
        val broken = baseDefense.getBrokenBlocks().size
        val sleep = session.getSleepStatus()
        val levelSpec = baseDefense.currentLevelSpec
        val nextCosts = baseDefense.getRequiredCostsForNextLevel()
        val progressLine = if (nextCosts.isEmpty()) {
            if (levelSpec.townWideColdImmunity) "Lv.${levelSpec.level} ${levelSpec.displayName}（町全域・完全防寒中）"
            else "Lv.${levelSpec.level} 最大強化到達"
        } else {
            val done = baseDefense.hearthUpgradeTracker.getDeliveredSnapshot()
            "次Lv.${levelSpec.level + 1}: " + nextCosts.entries.joinToString(" ") { (cat, req) ->
                "${cat.displayName}${done[cat] ?: 0}/$req"
            }
        }

        val header = Component.text("山麓の町")
        val body = CanvasDialogBuilder.banner("拠点管理　・　防衛と就寝",
            "大囲炉裏 Lv.${levelSpec.level} $hp/$maxHp $hpBadge",
            "${levelSpec.displayName}　外気 $ambientC℃ $remainingText",
            "修復資材 $pool/${HudLayout.REPAIR_POOL_DISPLAY_CAP}　破損 $broken 箇所",
            "就寝 ${sleep.sleepingCount}/${sleep.requiredCount}人　全員就寝で次節へ",
            "雪だるま ${allyCounts.first}/2　救助犬 ${allyCounts.second}/1",
            progressLine,
            gauge = "hp_${(hpRatio * 20).roundToInt()}"
        )

        val depositBtn = ActionButton.builder(mm.deserialize("<gold>資材を納品</gold>"))
            .tooltip(mm.deserialize("<gray>手持ちの薪・スクラップ・応急修復材を一括納品</gray>"))
            .width(DialogLayout.BUTTON_WIDTH_MEDIUM)
            .action(
                DialogAction.customClick(
                    { _, audience ->
                        val p = audience as? Player ?: return@customClick
                        if (session.phase != GamePhase.ACTIVE) {
                            p.sendMessage(mm.deserialize("<gray>試合中のみ操作できます。</gray>"))
                            return@customClick
                        }
                        if (temperature.isFrozen(p.uniqueId)) {
                            p.sendMessage(mm.deserialize("<aqua>氷漬け中のため操作できません。</aqua>"))
                            return@customClick
                        }
                        val firewood = skill.countItem(p, ItemId.FIREWOOD)
                        val scrap = skill.countItem(p, ItemId.SCRAP)
                        val kit = skill.countItem(p, ItemId.REPAIR_KIT)
                        val totalPoints = firewood * 2 + scrap * 2 + kit * 5
                        if (totalPoints <= 0) {
                            p.sendMessage(mm.deserialize("<gray>納品できる資材（薪・スクラップ・応急修復材）がありません。</gray>"))
                        } else {
                            skill.consumeItem(p, ItemId.FIREWOOD, firewood)
                            skill.consumeItem(p, ItemId.SCRAP, scrap)
                            skill.consumeItem(p, ItemId.REPAIR_KIT, kit)
                            val newPool = baseDefense.addRepairMaterial(totalPoints, p.uniqueId)
                            p.playSound(p.location, Sound.BLOCK_WOOD_PLACE, 0.9f, 1.15f)
                            p.sendMessage(
                                mm.deserialize("<green>[納品完了]</green> 修復資材 <white>+$totalPoints</white>（合計: $newPool）")
                            )
                        }
                        onReopen(p)
                    },
                    DialogLayout.freshOptions()
                )
            )
            .build()

        val coldBtn = ActionButton.builder(mm.deserialize("<aqua>耐寒診断</aqua>"))
            .tooltip(mm.deserialize("<gray>現在地の気温と耐寒内訳を診断</gray>"))
            .width(DialogLayout.BUTTON_WIDTH_MEDIUM)
            .action(
                DialogAction.customClick(
                    { _, audience ->
                        val p = audience as? Player ?: return@customClick
                        onOpenCold(p)
                    },
                    DialogLayout.freshOptions()
                )
            )
            .build()

        val recipeBtn = ActionButton.builder(mm.deserialize("<yellow>レシピ＆クラフト</yellow>"))
            .tooltip(mm.deserialize("<gray>スキルLv・料理レシピ・技術クラフト一覧</gray>"))
            .width(DialogLayout.BUTTON_WIDTH_MEDIUM)
            .action(
                DialogAction.customClick(
                    { _, audience ->
                        val p = audience as? Player ?: return@customClick
                        onOpenRecipe(p)
                    },
                    DialogLayout.freshOptions()
                )
            )
            .build()

        val nextLevelNum = (levelSpec.level + 1).coerceAtMost(baseDefense.hearthUpgradeConfig.maxLevel)
        val upgradeTooltip = if (nextCosts.isEmpty()) {
            "<gray>大囲炉裏は最大レベルです（${levelSpec.displayName}）</gray>"
        } else {
            val parts = nextCosts.entries.joinToString(" / ") { (cat, req) ->
                val cur = baseDefense.hearthUpgradeTracker.getDelivered(cat)
                "${cat.displayName} $cur/$req"
            }
            "<gray>手持ちの対象素材を次Lv.$nextLevelNum へ分割納品します\n$parts</gray>"
        }
        val upgradeBtn = ActionButton.builder(mm.deserialize("<red>大囲炉裏へ納品・強化</red>"))
            .tooltip(mm.deserialize(upgradeTooltip))
            .width(DialogLayout.BUTTON_WIDTH_MEDIUM)
            .action(
                DialogAction.customClick(
                    { _, audience ->
                        val p = audience as? Player ?: return@customClick
                        if (session.phase != GamePhase.ACTIVE) {
                            p.sendMessage(mm.deserialize("<gray>試合中のみ操作できます。</gray>"))
                            return@customClick
                        }
                        if (temperature.isFrozen(p.uniqueId)) {
                            p.sendMessage(mm.deserialize("<aqua>氷漬け中のため強化できません。</aqua>"))
                            return@customClick
                        }
                        val message = deliverAllMatchingFromInventory(p, baseDefense, skill)
                        p.sendMessage(mm.deserialize(message))
                        onReopen(p)
                    },
                    DialogLayout.freshOptions()
                )
            )
            .build()

        val summonBtn = ActionButton.builder(mm.deserialize("<green>味方召喚</green>"))
            .tooltip(mm.deserialize("<gray>カラクリ雪だるま（最大2体）・救助犬（最大1体）を召喚</gray>"))
            .width(DialogLayout.BUTTON_WIDTH_MEDIUM)
            .action(
                DialogAction.customClick(
                    { _, audience ->
                        val p = audience as? Player ?: return@customClick
                        onOpenAllySummon(p)
                    },
                    DialogLayout.freshOptions()
                )
            )
            .build()

        val garageBtn = ActionButton.builder(mm.deserialize("<aqua>車庫へ軽トラ配備</aqua>"))
            .tooltip(mm.deserialize("<gray>車両アイテム所持 または 技術Lv.2＋薪×3・スクラップ×5 で車庫へ配備</gray>"))
            .width(DialogLayout.BUTTON_WIDTH_MEDIUM)
            .action(
                DialogAction.customClick(
                    { _, audience ->
                        val p = audience as? Player ?: return@customClick
                        if (session.phase != GamePhase.ACTIVE) {
                            p.sendMessage(mm.deserialize("<gray>試合中のみ操作できます。</gray>"))
                            return@customClick
                        }
                        onSummonVehicleAtGarage(p)
                        onReopen(p)
                    },
                    DialogLayout.freshOptions()
                )
            )
            .build()

        val closeBtn = ActionButton.builder(Component.text("閉じる", NamedTextColor.GRAY))
            .width(DialogLayout.BUTTON_WIDTH_SMALL)
            .build()

        val buttons = buildList {
            if (onOpenNegotiation != null) {
                add(ActionButton.builder(mm.deserialize("<gold><bold>【発生中】野盗と門前交渉</bold></gold>"))
                    .width(DialogLayout.BUTTON_WIDTH_MEDIUM)
                    .action(DialogAction.customClick(
                        { _, audience -> (audience as? Player)?.let(onOpenNegotiation) },
                        DialogLayout.freshOptions()
                    ))
                    .build())
            }
            addAll(listOf(depositBtn, coldBtn, recipeBtn, upgradeBtn, summonBtn, garageBtn))
            if (onGiveUpVote != null && (session.phase == GamePhase.ACTIVE || session.phase == GamePhase.TRANSITIONING)) {
                val label = if (giveUpRequired <= 1) "<red>試合終了（ロビーへ戻る）</red>"
                else "<red>ゲーム終了投票 ($giveUpVotes/$giveUpRequired)</red>"
                add(ActionButton.builder(mm.deserialize(label))
                    .tooltip(mm.deserialize("<gray>参加者の過半数が賛成すると安全に試合を終了してロビーへ戻ります</gray>"))
                    .width(DialogLayout.BUTTON_WIDTH_MEDIUM)
                    .action(DialogAction.customClick(
                        { _, audience -> (audience as? Player)?.let(onGiveUpVote) },
                        DialogLayout.freshOptions()
                    ))
                    .build())
            }
        }
        return Dialog.create { builder ->
            builder.empty()
                .base(
                    DialogBase.builder(header)
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(listOf(body))
                        .build()
                )
                .type(
                    DialogType.multiAction(buttons)
                        .exitAction(closeBtn)
                        .columns(DialogLayout.COLUMNS_TWO)
                        .build()
                )
        }
    }

    internal fun deliverAllMatchingFromInventory(
        player: Player,
        baseDefense: BaseDefenseServiceImpl,
        skill: SkillServiceImpl,
        binchotanOnly: Boolean = false
    ): String {
        val required = baseDefense.getRequiredCostsForNextLevel()
        val inv = player.inventory
        var totalDelivered = 0
        var leveledUpTo: Int? = null

        for (slot in 0 until inv.size) {
            if (leveledUpTo != null) break
            val stack = inv.getItem(slot) ?: continue
            if (stack.type.isAir) continue
            val itemId = skill.identifyItem(stack)
            if (itemId == ItemId.BINCHOTAN) {
                val delivery = baseDefense.deliverBinchotan(player, stack.amount)
                if (delivery.consumed > 0) {
                    stack.amount -= delivery.consumed
                    inv.setItem(slot, stack.takeIf { it.amount > 0 })
                    totalDelivered += delivery.consumed
                    leveledUpTo = delivery.newLevel
                }
                continue
            }
            if (binchotanOnly) continue
            val currentReq = baseDefense.getRequiredCostsForNextLevel()
            if (currentReq.isEmpty()) continue
            val isYaminabe = ItemFactory.isYaminabe(stack)
            val category = HearthCostCategory.resolveMatchingCategory(
                itemId = itemId,
                material = stack.type,
                isYaminabe = isYaminabe,
                neededCosts = currentReq,
                delivered = baseDefense.hearthUpgradeTracker.getDeliveredSnapshot()
            ) ?: continue

            val remaining = baseDefense.hearthUpgradeTracker.remainingFor(category, currentReq)
            if (remaining <= 0) continue

            val outcome = baseDefense.deliverUpgradeMaterial(category, stack.amount)
            when (outcome) {
                is DeliveryOutcome.Delivered -> {
                    if (outcome.remainedInHand <= 0) inv.setItem(slot, null) else stack.amount = outcome.remainedInHand
                    totalDelivered += outcome.consumed
                }
                is DeliveryOutcome.LeveledUp -> {
                    if (outcome.remainedInHand <= 0) inv.setItem(slot, null) else stack.amount = outcome.remainedInHand
                    totalDelivered += outcome.consumed
                    leveledUpTo = outcome.newLevel
                }
                else -> Unit
            }
        }

        if (leveledUpTo != null) {
            val spec = baseDefense.currentLevelSpec
            return "<gold><bold>[大囲炉裏 強化完了]</bold></gold> Lv.<yellow>$leveledUpTo</yellow>「${spec.displayName}」に上昇！"
        }
        if (totalDelivered > 0) {
            player.playSound(player.location, Sound.ITEM_FIRECHARGE_USE, 0.7f, 1.15f)
            val remainSummary = baseDefense.getRequiredCostsForNextLevel().entries.joinToString(", ") { (cat, req) ->
                val cur = baseDefense.hearthUpgradeTracker.getDelivered(cat)
                "${cat.displayName} $cur/$req"
            }
            return "<green>[分割納品]</green> 素材 <white>$totalDelivered</white>個を納品しました。<gray>($remainSummary)</gray>"
        }
        if (binchotanOnly) return ""
        if (required.isEmpty()) {
            return "<gold>大囲炉裏はすでに最大レベル（Lv.${baseDefense.currentHearthLevel}）です。</gold>"
        }
        val needSummary = required.entries.joinToString(", ") { (cat, req) ->
            val cur = baseDefense.hearthUpgradeTracker.getDelivered(cat)
            "${cat.displayName} $cur/$req"
        }
        return "<gray>納品できる不足素材がありません。必要: $needSummary</gray>"
    }
}
