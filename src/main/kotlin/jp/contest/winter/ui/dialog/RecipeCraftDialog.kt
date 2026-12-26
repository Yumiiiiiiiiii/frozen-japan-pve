package jp.contest.winter.ui.dialog

import jp.contest.winter.ui.engine.CanvasDialogBuilder
import io.papermc.paper.dialog.Dialog
import io.papermc.paper.registry.data.dialog.ActionButton
import io.papermc.paper.registry.data.dialog.DialogBase
import io.papermc.paper.registry.data.dialog.action.DialogAction
import io.papermc.paper.registry.data.dialog.body.DialogBody
import io.papermc.paper.registry.data.dialog.type.DialogType
import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.ItemCategory
import jp.contest.winter.api.SessionService
import jp.contest.winter.api.SkillId
import jp.contest.winter.api.TemperatureService
import jp.contest.winter.skill.CraftCheckResult
import jp.contest.winter.skill.CraftingLogic
import jp.contest.winter.skill.SkillServiceImpl
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.entity.Player

/**
 * スキル進捗＆レシピ・技術クラフト図鑑 Dialog（DialogBody.item プレビュー付き）。
 */
object RecipeCraftDialog {
    private val mm = MiniMessage.miniMessage()

    fun create(
        player: Player,
        session: SessionService,
        skill: SkillServiceImpl,
        temperature: TemperatureService,
        onReopen: (Player) -> Unit,
        onBackToBase: (Player) -> Unit
    ): Dialog {
        val cookProg = skill.getSkillProgress(player.uniqueId, SkillId.COOKING)
        val techProg = skill.getSkillProgress(player.uniqueId, SkillId.TECH)
        val counts = skill.buildInventoryItemCounts(player)
        val cookingCounts = skill.buildInventoryItemCounts(player, SkillId.COOKING)
        val sessionId = session.sessionId
        fun canCraft(p: Player): Boolean = p.isOnline && !p.isDead && p.gameMode != GameMode.SPECTATOR &&
            p.hasPermission("winter.ui") && p.uniqueId == player.uniqueId && session.sessionId == sessionId &&
            p.uniqueId in session.getParticipants()

        val bodies = mutableListOf<DialogBody>()
        bodies.add(CanvasDialogBuilder.banner("冬囲い工房　・　レシピ図鑑",
            "料理 Lv.${cookProg.level}　${cookProg.currentExp}/${cookProg.nextLevelExp} EXP",
            "技術 Lv.${techProg.level}　${techProg.currentExp}/${techProg.nextLevelExp} EXP"))


        // 料理レシピ（大鍋用：チーム内最大料理Lvで解放判定）
        val teamCookLevel = maxOf(
            cookProg.level,
            session.getParticipants()
                .filter { Bukkit.getPlayer(it) != null }
                .maxOfOrNull { skill.getSkillLevel(it, SkillId.COOKING) } ?: 1
        )
        bodies.add(
            DialogBody.plainMessage(
                mm.deserialize("<yellow><bold>― 料理レシピ（大鍋・チーム最大料理Lv.${teamCookLevel}） ―</bold></yellow>")
            )
        )
        val actionButtons = mutableListOf<ActionButton>()
        for (ext in skill.getExtendedRecipes(SkillId.COOKING)) {
            val r = ext.entry
            val ingText = r.ingredients.entries.joinToString(" + ") { (id, cnt) -> "${id.displayName}×$cnt" }
            val unlocked = teamCookLevel >= r.requiredLevel
            val lockTag = if (unlocked) "<green>[解放済]</green>" else "<gray>[要Lv.${r.requiredLevel}]</gray>"
            val preview = skill.createItem(r.resultItem, r.resultAmount)
            bodies.add(
                DialogBody.item(preview)
                    .description(
                        DialogBody.plainMessage(
                            mm.deserialize(
                                "$lockTag <gold>${r.resultItem.displayName}</gold> ×${r.resultAmount}\n" +
                                    "<gray>材料: $ingText</gray>"
                            )
                        )
                    )
                    .showDecorations(true)
                    .showTooltip(true)
                    .width(16)
                    .height(16)
                    .build()
            )
            if (r.resultItem.category == ItemCategory.AMMO) {
                val status = CraftingLogic.checkCraft(cookProg.level, cookingCounts, r)
                val btnColor = if (status == CraftCheckResult.OK) "<green>" else "<gray>"
                val closeColor = if (status == CraftCheckResult.OK) "</green>" else "</gray>"
                actionButtons.add(
                    ActionButton.builder(mm.deserialize("${btnColor}作成: ${r.resultItem.displayName}${closeColor}"))
                        .tooltip(mm.deserialize("<gray>$ingText</gray>"))
                        .width(DialogLayout.BUTTON_WIDTH_MEDIUM)
                        .action(
                            DialogAction.customClick(
                                { _, audience ->
                                    val p = audience as? Player ?: return@customClick
                                    if (session.phase != GamePhase.ACTIVE) {
                                        p.sendMessage(mm.deserialize("<gray>試合中のみクラフトできます。</gray>"))
                                        return@customClick
                                    }
                                    if (temperature.isFrozen(p.uniqueId)) {
                                        p.sendMessage(mm.deserialize("<aqua>氷漬け中のためクラフトできません。</aqua>"))
                                        return@customClick
                                    }
                                    if (!canCraft(p)) return@customClick
                                    val outcome = skill.craftCookingRecipe(p, r.id)
                                    val tag = if (outcome.success) "<green>[作成成功]</green>" else "<red>[作成不可]</red>"
                                    p.sendMessage(mm.deserialize("$tag ${outcome.message}"))
                                    onReopen(p)
                                },
                                DialogLayout.freshOptions()
                            )
                        )
                        .build()
                )
            }
        }

        // 技術レシピ（その場でクラフト可能）
        bodies.add(DialogBody.plainMessage(mm.deserialize("<aqua><bold>― 技術クラフト ―</bold></aqua>")))
        for (ext in skill.getExtendedRecipes(SkillId.TECH)) {
            val r = ext.entry
            val ingText = r.ingredients.entries.joinToString(" + ") { (id, cnt) -> "${id.displayName}×$cnt" }
            val status = CraftingLogic.checkCraft(techProg.level, counts, r)
            val statusBadge = when (status) {
                CraftCheckResult.OK -> "<green>[作成可]</green>"
                CraftCheckResult.INSUFFICIENT_LEVEL -> "<red>[要Lv.${r.requiredLevel}]</red>"
                CraftCheckResult.MISSING_INGREDIENTS -> "<gray>[素材不足]</gray>"
            }
            val preview = skill.createItem(r.resultItem, r.resultAmount)
            val descLine = if (r.description.isNotBlank()) "\n<dark_gray>${r.description}</dark_gray>" else ""
            bodies.add(
                DialogBody.item(preview)
                    .description(
                        DialogBody.plainMessage(
                            mm.deserialize(
                                "$statusBadge <aqua>${r.resultItem.displayName}</aqua> ×${r.resultAmount}\n" +
                                    "<gray>必要: $ingText</gray>$descLine"
                            )
                        )
                    )
                    .showDecorations(true)
                    .showTooltip(true)
                    .width(16)
                    .height(16)
                    .build()
            )

            val btnColor = if (status == CraftCheckResult.OK) "<green>" else "<gray>"
            val closeColor = if (status == CraftCheckResult.OK) "</green>" else "</gray>"
            actionButtons.add(
                ActionButton.builder(mm.deserialize("${btnColor}作成: ${r.resultItem.displayName}${closeColor}"))
                    .tooltip(mm.deserialize("<gray>$ingText</gray>"))
                    .width(DialogLayout.BUTTON_WIDTH_MEDIUM)
                    .action(
                        DialogAction.customClick(
                            { _, audience ->
                                val p = audience as? Player ?: return@customClick
                                if (session.phase != GamePhase.ACTIVE) {
                                    p.sendMessage(mm.deserialize("<gray>試合中のみクラフトできます。</gray>"))
                                    return@customClick
                                }
                                if (temperature.isFrozen(p.uniqueId)) {
                                    p.sendMessage(mm.deserialize("<aqua>氷漬け中のためクラフトできません。</aqua>"))
                                    return@customClick
                                }
                                if (!canCraft(p)) return@customClick
                                val outcome = skill.craftTechRecipe(p, r.id)
                                val tag = if (outcome.success) "<green>[クラフト成功]</green>" else "<red>[作成不可]</red>"
                                p.sendMessage(mm.deserialize("$tag ${outcome.message}"))
                                onReopen(p)
                            },
                            DialogLayout.freshOptions()
                        )
                    )
                    .build()
            )
        }

        actionButtons.add(
            ActionButton.builder(mm.deserialize("<gray>拠点管理盤へ</gray>"))
                .width(DialogLayout.BUTTON_WIDTH_MEDIUM)
                .action(
                    DialogAction.customClick(
                        { _, audience ->
                            val p = audience as? Player ?: return@customClick
                            onBackToBase(p)
                        },
                        DialogLayout.freshOptions()
                    )
                )
                .build()
        )

        val closeBtn = ActionButton.builder(mm.deserialize("<gray>閉じる</gray>"))
            .width(DialogLayout.BUTTON_WIDTH_SMALL)
            .build()

        return Dialog.create { builder ->
            builder.empty()
                .base(
                    DialogBase.builder(mm.deserialize("<gold><bold>【スキル＆レシピ・クラフト図鑑】</bold></gold>"))
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(bodies)
                        .build()
                )
                .type(
                    DialogType.multiAction(actionButtons)
                        .exitAction(closeBtn)
                        .columns(DialogLayout.COLUMNS_TWO)
                        .build()
                )
        }
    }
}
