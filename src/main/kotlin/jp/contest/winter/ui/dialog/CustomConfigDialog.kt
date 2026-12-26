package jp.contest.winter.ui.dialog

import jp.contest.winter.ui.engine.CanvasDialogBuilder
import io.papermc.paper.dialog.Dialog
import io.papermc.paper.registry.data.dialog.ActionButton
import io.papermc.paper.registry.data.dialog.DialogBase
import io.papermc.paper.registry.data.dialog.action.DialogAction
import io.papermc.paper.registry.data.dialog.input.DialogInput
import io.papermc.paper.registry.data.dialog.type.DialogType
import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.PresetEntry
import jp.contest.winter.api.SessionService
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.entity.Player
import kotlin.math.roundToInt

/**
 * カスタム時間・倍率設定 Dialog（NumberRange スライダー入力）。
 */
object CustomConfigDialog {
    private val mm = MiniMessage.miniMessage()

    fun create(
        session: SessionService,
        gateEnabled: Boolean,
        draft: PresetEntry?,
        onToggleGate: (Player, PresetEntry) -> Unit,
        onBackToLobby: (Player) -> Unit,
        onApplyCustom: (Player, PresetEntry) -> Unit = { _, entry -> session.applyCustomSettings(entry) }
    ): Dialog {
        val current = draft ?: session.activePresetEntry

        val shiwasuSlider = DialogInput.numberRange(
            "shiwasu_min",
            mm.deserialize("<#FFFBF2>第1節【師走】制限時間（分）</#FFFBF2>"),
            2.0f,
            15.0f
        )
            .width(DialogLayout.SLIDER_WIDTH)
            .initial((current.shiwasuSeconds / 60f).coerceIn(2.0f, 15.0f))
            .step(1.0f)
            .build()

        val shogatsuSlider = DialogInput.numberRange(
            "shogatsu_min",
            mm.deserialize("<#FFFBF2>第2節【正月】制限時間（分）</#FFFBF2>"),
            2.0f,
            20.0f
        )
            .width(DialogLayout.SLIDER_WIDTH)
            .initial((current.shogatsuSeconds / 60f).coerceIn(2.0f, 20.0f))
            .step(1.0f)
            .build()

        val coldSlider = DialogInput.numberRange(
            "cold_mult",
            mm.deserialize("<#7CC3E8>寒さ厳しさ倍率</#7CC3E8>"),
            0.5f,
            2.0f
        )
            .width(DialogLayout.SLIDER_WIDTH)
            .initial(current.coldSeverityMultiplier.toFloat().coerceIn(0.5f, 2.0f))
            .step(0.1f)
            .build()

        val applyBtn = ActionButton.builder(mm.deserialize("<#3DC48C><bold>適用して戻る</bold></#3DC48C>"))
            .tooltip(mm.deserialize("<gray>カスタム設定を反映しロビーへ戻ります</gray>"))
            .width(DialogLayout.BUTTON_WIDTH_MEDIUM)
            .action(
                DialogAction.customClick(
                    { view, audience ->
                        val player = audience as? Player ?: return@customClick
                        if (session.phase != GamePhase.LOBBY) {
                            player.sendMessage(mm.deserialize("<red>試合進行中のため変更できません。</red>"))
                            return@customClick
                        }
                        val shiwasuMin = view.getFloat("shiwasu_min")?.roundToInt() ?: (current.shiwasuSeconds / 60)
                        val shogatsuMin = view.getFloat("shogatsu_min")?.roundToInt() ?: (current.shogatsuSeconds / 60)
                        val coldMult = view.getFloat("cold_mult")?.toDouble() ?: current.coldSeverityMultiplier

                        val customEntry = PresetEntry(
                            shiwasuSeconds = (shiwasuMin * 60).coerceAtLeast(120),
                            shogatsuSeconds = (shogatsuMin * 60).coerceAtLeast(120),
                            raidGraceSeconds = current.raidGraceSeconds,
                            hearthMaxHp = current.hearthMaxHp,
                            fuelDecayMultiplier = current.fuelDecayMultiplier,
                            coldSeverityMultiplier = coldMult.coerceIn(0.5, 2.0)
                        )
                        onApplyCustom(player, customEntry)
                        player.sendMessage(
                            mm.deserialize(
                                "<#FFAB76>[カスタム]</#FFAB76> 師走:${shiwasuMin}分 / 正月:${shogatsuMin}分 / 寒さ:${"%.1f".format(coldMult)}倍"
                            )
                        )
                        onBackToLobby(player)
                    },
                    DialogLayout.freshOptions()
                )
            )
            .build()

        val cancelBtn = ActionButton.builder(mm.deserialize("<gray>戻る</gray>"))
            .width(DialogLayout.BUTTON_WIDTH_SMALL)
            .action(
                DialogAction.customClick(
                    { _, audience ->
                        val player = audience as? Player ?: return@customClick
                        onBackToLobby(player)
                    },
                    DialogLayout.freshOptions()
                )
            )
            .build()

        val toggleBtn = ActionButton.builder(mm.deserialize(
            "<#FFD24C>門前交渉イベント：${if (gateEnabled) "ON" else "OFF"}</#FFD24C>"
        ))
            .tooltip(mm.deserialize("<gray>クリックで設定を切り替えて保存します</gray>"))
            .width(DialogLayout.BUTTON_WIDTH_WIDE)
            .action(DialogAction.customClick(
                { view, audience ->
                    val player = audience as? Player ?: return@customClick
                    onToggleGate(player, current.copy(
                        shiwasuSeconds = view.getFloat("shiwasu_min")?.roundToInt()?.times(60) ?: current.shiwasuSeconds,
                        shogatsuSeconds = view.getFloat("shogatsu_min")?.roundToInt()?.times(60) ?: current.shogatsuSeconds,
                        coldSeverityMultiplier = view.getFloat("cold_mult")?.toDouble() ?: current.coldSeverityMultiplier
                    ))
                },
                DialogLayout.freshOptions()
            ))
            .build()

        return Dialog.create { builder ->
            builder.empty()
                .base(
                    DialogBase.builder(mm.deserialize("<#FFAB76>冬支度　カスタム設定</#FFAB76>"))
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(listOf(CanvasDialogBuilder.banner("時間・難易度の調整",
                            "各スライダーを調整して「適用して戻る」を選択")))
                        .inputs(listOf(shiwasuSlider, shogatsuSlider, coldSlider))
                        .build()
                )
                .type(DialogType.multiAction(listOf(applyBtn, toggleBtn)).exitAction(cancelBtn).columns(1).build())
        }
    }
}
