package jp.contest.winter.ui.dialog

import io.papermc.paper.registry.data.dialog.ActionButton
import io.papermc.paper.registry.data.dialog.action.DialogAction
import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.SessionService
import jp.contest.winter.api.TimePreset
import jp.contest.winter.core.LobbyVoteSnapshot
import jp.contest.winter.core.RecoveryLockCoordinator
import jp.contest.winter.setup.SetupValidationReport
import jp.contest.winter.ui.engine.Overlay
import jp.contest.winter.ui.engine.UiClickRouter
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.entity.Player

internal object LobbyDialog {
    fun show(
        router: UiClickRouter, player: Player, session: SessionService,
        gateEnabled: Boolean, onToggleGate: (Player) -> Unit,
        validateBeforeStart: () -> SetupValidationReport,
        onOpenCustom: (Player) -> Unit, onReopen: (Player) -> Unit,
        isRecovering: Boolean = false,
        voteSnapshot: LobbyVoteSnapshot? = null,
        onVotePreset: (Player, TimePreset) -> Unit = { p, preset ->
            session.selectPreset(preset)
            onReopen(p)
        },
        onToggleReady: (Player) -> Unit = { actor ->
            val report = validateBeforeStart()
            if (!report.isReady) actor.sendMessage("開始不可 /winter setup で設定してください。 " + report.errors.joinToString(" / "))
            else if (!session.startSession(actor)) actor.sendMessage("セッションを開始できませんでした。")
        }
    ) {
        val entry = session.activePresetEntry
        fun duration(seconds: Int) = "%02d:%02d".format(seconds / 60, seconds % 60)
        val counts = voteSnapshot?.presetCounts ?: emptyMap()
        val quickV = counts[TimePreset.QUICK] ?: 0
        val stdV = counts[TimePreset.STANDARD] ?: 0
        val longV = counts[TimePreset.LONG] ?: 0
        val customV = counts[TimePreset.CUSTOM] ?: 0
        val selected = voteSnapshot?.myPresetVote
            ?: counts.entries.maxByOrNull { it.value }?.takeIf { it.value > 0 }?.key
            ?: session.selectedPreset
        val topLine = if (voteSnapshot != null) {
            "サクッと[${quickV}票]  標準[${stdV}票]  じっくり[${longV}票]  カスタム[${customV}票]"
        } else {
            "選択中  ${session.selectedPreset.displayName}"
        }
        val readyLine = when {
            isRecovering -> "マップ修復中... 完了まで待機"
            voteSnapshot == null -> "師走 ${duration(entry.shiwasuSeconds)}   正月 ${duration(entry.shogatsuSeconds)}"
            voteSnapshot.countdownSeconds != null ->
                "開始まで ${voteSnapshot.countdownSeconds}秒  準備OK ${voteSnapshot.readyCount}/${voteSnapshot.eligibleCount}人"
            voteSnapshot.eligibleCount >= 3 ->
                "準備OK ${voteSnapshot.readyCount}/${voteSnapshot.eligibleCount}人 (${voteSnapshot.requiredReadyCount}人で開始)"
            else -> "準備OK ${voteSnapshot.readyCount}/${voteSnapshot.eligibleCount}人"
        }
        val fields = listOf(
            Overlay(9, 20, topLine),
            Overlay(11, 20, readyLine, color = if (isRecovering) 0x94391d else 0x4A3423),
            Overlay(11, 207, "門前交渉  ${if (gateEnabled) "ON" else "OFF"}",
                color = if (gateEnabled) 0x166847 else 0x94391d)
        )
        val tips = mapOf(
            "quick" to "サクッと [$quickV 票]",
            "standard" to "標準 [$stdV 票]",
            "long" to "じっくり [$longV 票]",
            "custom" to "カスタム [$customV 票]",
            "gate" to "門前交渉 ON:${voteSnapshot?.gateVotesOn ?: 0} / OFF:${voteSnapshot?.gateVotesOff ?: 0}",
            "start" to if (isRecovering) RecoveryLockCoordinator.RECOVERY_LOCK_MESSAGE else "出撃準備OKを投票"
        )
        val readyBtnText = when {
            isRecovering -> Component.text("マップ修復中...", NamedTextColor.YELLOW)
            voteSnapshot == null || voteSnapshot.eligibleCount <= 1 ->
                if (voteSnapshot?.isReady == true) Component.text("✓ カウント解除", NamedTextColor.GRAY)
                else Component.text("ゲーム開始（5秒カウント）", NamedTextColor.GREEN)
            voteSnapshot.isReady ->
                Component.text("✓ 準備OK解除 (${voteSnapshot.readyCount}/${voteSnapshot.eligibleCount})", NamedTextColor.GRAY)
            else ->
                Component.text("出撃準備OK 投票 (${voteSnapshot.readyCount}/${voteSnapshot.eligibleCount})", NamedTextColor.GREEN)
        }
        val readyBtn = ActionButton.builder(readyBtnText)
            .width(170)
            .action(DialogAction.customClick({ _, audience ->
                val actor = audience as? Player ?: return@customClick
                if (isRecovering) {
                    actor.sendMessage(RecoveryLockCoordinator.RECOVERY_LOCK_MESSAGE)
                } else {
                    onToggleReady(actor)
                    onReopen(actor)
                }
            }, DialogLayout.freshOptions()))
            .build()

        router.show(player, "lobby", "極寒ニッポン防衛記", fields, tips,
            selectedAction = selected.name.lowercase(),
            extraButtons = listOf(readyBtn)) { actor, action ->
            if (session.phase != GamePhase.LOBBY) {
                actor.sendMessage("試合中はロビー設定を変更できません。")
            } else when (action) {
                "gate" -> {
                    onToggleGate(actor)
                    onReopen(actor)
                }
                "custom" -> onOpenCustom(actor)
                "start" -> {
                    if (isRecovering) {
                        actor.sendMessage(RecoveryLockCoordinator.RECOVERY_LOCK_MESSAGE)
                    } else {
                        onToggleReady(actor)
                        onReopen(actor)
                    }
                }
                else -> {
                    onVotePreset(actor, TimePreset.valueOf(action.uppercase()))
                    onReopen(actor)
                }
            }
        }
    }
}
