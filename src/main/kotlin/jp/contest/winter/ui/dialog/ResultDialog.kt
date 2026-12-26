package jp.contest.winter.ui.dialog

import jp.contest.winter.ui.engine.CanvasDialogBuilder
import io.papermc.paper.dialog.Dialog
import io.papermc.paper.registry.data.dialog.ActionButton
import io.papermc.paper.registry.data.dialog.DialogBase
import io.papermc.paper.registry.data.dialog.action.DialogAction
import io.papermc.paper.registry.data.dialog.type.DialogType
import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.PresetEntry
import jp.contest.winter.api.TimePreset
import jp.contest.winter.core.ContributionAward
import jp.contest.winter.core.ContributionTitle
import jp.contest.winter.core.PlayerContribution
import jp.contest.winter.core.SessionResultSnapshot
import jp.contest.winter.ui.engine.Overlay
import jp.contest.winter.ui.engine.UiClickRouter
import net.kyori.adventure.text.Component
import org.bukkit.entity.Player
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

internal enum class ResultAction(val label: String) {
    LOBBY("ロビーへ戻る（終了投票）"),
    REPLAY("同じ設定で再戦投票")
}

internal object ResultDialog {
    fun show(
        router: UiClickRouter,
        player: Player,
        result: SessionResultSnapshot,
        onAction: ((Player, ResultAction) -> Unit)?,
        returnVotes: Int = 0,
        returnRequired: Int = 1,
        autoReturnSeconds: Int? = null,
        isRecovering: Boolean = false
    ) = with(result) {
        val screen = if (outcome == GamePhase.CLEAR) "result" else "defeat"
        val elapsed = "%02d:%02d".format(elapsedSeconds / 60, elapsedSeconds % 60)
        val awards = awards()
        val fields = mutableListOf(
            Overlay(6, 35, rank?.let { "RANK ${it.name}" } ?: "  惜敗"),
            Overlay(5, 108, "MVP   ${awards.mvp?.name ?: "該当なし"}"),
            Overlay(10, 108, "討伐 ${bandits + oniMinions + snowOni}体   救助 ${rescues}回"),
            Overlay(11, 108, "大囲炉裏 ${hearthHp.roundToInt()}/${hearthMaxHp.roundToInt()}"),
            Overlay(10, 34, elapsed),
            Overlay(11, 20, "${preset.displayName}  ${players.size}人")
        )
        awards.titles.forEachIndexed { i, award ->
            fields += Overlay(6 + i, 108, "${award.title.label} ${award.player.name}")
        }
        val details = listOfNotNull(
            "討伐  野盗 $bandits  子分 $oniMinions  雪鬼 $snowOni",
            "餅詰まり $mochiCriticals  大技阻止 $bossCancels",
            "自動修復 $autoRepairs  納品 $repairMaterials",
            "鍋 $nabeCompleted  餅つき $mochiCompleted  救助 $rescues",
            gateResult
        ) + if (players.size == 1) awards.titles.map(::soloAchievement) else emptyList()
        val autoSuffix = autoReturnSeconds?.let { " (自動帰還 ${it}秒)" }.orEmpty()
        val voteText = when {
            isRecovering -> "現在マップを修復中です。完了までお待ちください"
            returnRequired <= 1 -> "ロビーへ戻る$autoSuffix"
            else -> "ロビー帰還投票: $returnVotes/$returnRequired$autoSuffix"
        }
        val extraButtons = if (onAction != null) {
            val label = when {
                isRecovering -> "マップ修復中..."
                returnRequired <= 1 -> "ロビーへ戻る$autoSuffix"
                else -> "ロビーへ戻る（終了投票: $returnVotes/$returnRequired）$autoSuffix"
            }
            listOf(button(label) { actor -> onAction(actor, ResultAction.LOBBY) })
        } else emptyList()

        router.show(
            player, screen, "", fields,
            mapOf("visit" to details.joinToString("\n"), "replay" to voteText, "lobby" to voteText),
            extraButtons = extraButtons
        ) { actor, id ->
            when {
                id == "visit" -> actor.closeDialog()
                onAction == null -> actor.sendMessage("プレビュー表示のため操作できません。")
                else -> onAction(actor, ResultAction.valueOf(id.uppercase()))
            }
        }
    }

    fun confirm(action: ResultAction, onConfirm: (Player) -> Unit): Dialog = Dialog.create { builder ->
        builder.empty().base(
            DialogBase.builder(Component.text(action.label))
                .canCloseWithEscape(true)
                .pause(false)
                .afterAction(DialogBase.DialogAfterAction.CLOSE)
                .body(listOf(CanvasDialogBuilder.banner("全員の試合を終了します", "全員がロビーに戻り、現在の試合を片付けます。")))
                .build()
        ).type(DialogType.confirmation(button("実行する", onConfirm), ActionButton.builder(Component.text("キャンセル")).build()))
    }

    private fun button(label: String, handle: (Player) -> Unit): ActionButton =
        ActionButton.builder(Component.text(label)).width(145).action(
            DialogAction.customClick({ _, audience -> (audience as? Player)?.let(handle) }, DialogLayout.freshOptions())
        ).build()

    private fun soloAchievement(award: ContributionAward): String = with(award.player) {
        when (award.title) {
            ContributionTitle.MOCHI -> "餅詰まり ${mochiCriticals}回・大技阻止 ${bossCancels}回"
            ContributionTitle.COOKING -> "調理と餅つき ${cookingActions}手"
            ContributionTitle.COMMUNITY -> "救助 ${rescues}回・納品 ${repairMaterials}点"
            ContributionTitle.BOSS -> String.format(Locale.ROOT, "雪鬼に %.1f ダメージ", bossDamage)
        }
    }

    fun sample(outcome: GamePhase): SessionResultSnapshot = SessionResultSnapshot(
        sessionId = "preview",
        outcome = outcome,
        elapsedSeconds = 512,
        preset = TimePreset.STANDARD,
        presetEntry = PresetEntry(480, 600, 90, 120.0, 1.0, 1.0),
        hearthHp = if (outcome == GamePhase.CLEAR) 114.0 else 0.0,
        hearthMaxHp = 120.0,
        bandits = 26,
        oniMinions = 13,
        snowOni = if (outcome == GamePhase.CLEAR) 1 else 0,
        mochiCriticals = 11,
        bossCancels = 3,
        nabeCompleted = 7,
        mochiCompleted = 4,
        rescues = 5,
        autoRepairs = 18,
        repairMaterials = 42,
        gateResult = "料理を振る舞い、襲撃を遅らせた",
        players = listOf(
            PlayerContribution(UUID(0, 1), "Mochi", mochiCriticals = 11, bossCancels = 3, bossDamage = 78.0),
            PlayerContribution(UUID(0, 2), "Sakura", cookingActions = 37, rescues = 2, repairMaterials = 24),
            PlayerContribution(UUID(0, 3), "Yuki", rescues = 3, repairMaterials = 18, bossDamage = 163.0)
        )
    )
}
