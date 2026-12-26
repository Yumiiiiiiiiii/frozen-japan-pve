package jp.contest.winter.ui.dialog

import io.papermc.paper.dialog.Dialog
import io.papermc.paper.registry.data.dialog.ActionButton
import io.papermc.paper.registry.data.dialog.DialogBase
import io.papermc.paper.registry.data.dialog.action.DialogAction
import io.papermc.paper.registry.data.dialog.body.DialogBody
import io.papermc.paper.registry.data.dialog.type.DialogType
import jp.contest.winter.shrine.ShrineConfig
import jp.contest.winter.shrine.ShrineDraw
import jp.contest.winter.shrine.ShrineOffering
import jp.contest.winter.shrine.ShrineOfferingLogic
import jp.contest.winter.shrine.ShrineSlot
import jp.contest.winter.shrine.displayName
import jp.contest.winter.shrine.stack
import jp.contest.winter.skill.SkillServiceImpl
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.entity.Player
import java.util.Locale
import kotlin.math.roundToInt

internal object ShrineDialog {
    fun stars(luck: Double): String {
        if (luck == 0.0) return "－"
        val halves = (luck * 2).roundToInt().coerceIn(1, 6)
        return "★".repeat(halves / 2) + if (halves % 2 == 1) "☆" else ""
    }

    fun rows(config: ShrineConfig, slots: List<ShrineSlot>): List<Pair<ShrineOffering, Int>> =
        config.offerings.map { it to ShrineOfferingLogic.held(slots, it.item) }
            .sortedByDescending { (offering, held) -> held >= offering.amount }

    private fun chance(percent: Double): String = when {
        percent < 0.1 -> "0.1%未満"
        percent == percent.toInt().toDouble() -> "${percent.toInt()}%"
        else -> String.format(Locale.ROOT, "%.1f%%", percent)
    }

    fun create(
        config: ShrineConfig, skills: SkillServiceImpl, slots: List<ShrineSlot>,
        offer: (Player, ShrineOffering) -> Unit
    ): Dialog {
        val body = mutableListOf<DialogBody>()
        val buttons = mutableListOf<ActionButton>()
        body += DialogBody.plainMessage(
            Component.text("お供えを選んで抽選。品ごとの確率はボタンにカーソルを合わせて確認できます。", NamedTextColor.GRAY),
            300
        )
        val base = Component.text().append(Component.text("基本確率　", NamedTextColor.WHITE))
        ShrineDraw.odds(config, 0.0).forEachIndexed { index, (fortune, percent) ->
            if (index > 0) base.append(Component.text(" / ", NamedTextColor.GRAY))
            base.append(Component.text("${fortune.name} ${chance(percent)}", fortune.colour))
        }
        body += DialogBody.plainMessage(base.build(), 320)
        body += DialogBody.plainMessage(Component.text("お供え物　所持/必要　運気（☆は半分）", NamedTextColor.GRAY))
        for ((offering, held) in rows(config, slots)) {
            val missing = offering.amount - held
            val colour = if (missing > 0) NamedTextColor.RED else NamedTextColor.GREEN
            val name = offering.item.displayName()
            val description = name.append(Component.text("　$held/${offering.amount}", colour))
                .append(Component.text("　${stars(offering.luck)}", NamedTextColor.GOLD))
            body += DialogBody.item(offering.item.stack(skills))
                .description(DialogBody.plainMessage(description, 190))
                .showDecorations(true).showTooltip(true).width(16).height(16).build()

            val action = if (missing > 0) " あと${missing}個" else " ×${offering.amount}を奉納"
            val tooltip = Component.text().append(description)
                .append(Component.text("　運気 ${offering.luck}", NamedTextColor.GOLD))
            if (missing > 0) tooltip.append(Component.newline())
                .append(Component.text("あと${missing}個必要です。", NamedTextColor.RED))
            for ((fortune, percent) in ShrineDraw.odds(config, offering.luck)) {
                tooltip.append(Component.newline()).append(Component.text("${fortune.name}　${chance(percent)}", fortune.colour))
            }
            buttons += ActionButton.builder(name.append(Component.text(action, colour)))
                .width(DialogLayout.BUTTON_WIDTH_MEDIUM)
                .tooltip(tooltip.build())
                .action(DialogAction.customClick({ _, audience ->
                    if (audience is Player) offer(audience, offering)
                }, DialogLayout.freshOptions()))
                .build()
        }
        val close = ActionButton.builder(Component.text("閉じる")).width(DialogLayout.BUTTON_WIDTH_SMALL).build()
        return Dialog.create { builder ->
            builder.empty().base(
                DialogBase.builder(Component.text("賽銭箱　おみくじ", NamedTextColor.GOLD))
                    .canCloseWithEscape(true).pause(false)
                    .afterAction(DialogBase.DialogAfterAction.CLOSE)
                    .body(body).build()
            ).type(DialogType.multiAction(buttons).exitAction(close).columns(DialogLayout.COLUMNS_TWO).build())
        }
    }
}
