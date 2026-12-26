package jp.contest.winter.ui.dialog

import io.papermc.paper.datacomponent.DataComponentTypes
import io.papermc.paper.dialog.Dialog
import io.papermc.paper.registry.data.dialog.ActionButton
import io.papermc.paper.registry.data.dialog.DialogBase
import io.papermc.paper.registry.data.dialog.action.DialogAction
import io.papermc.paper.registry.data.dialog.body.DialogBody
import io.papermc.paper.registry.data.dialog.input.DialogInput
import io.papermc.paper.registry.data.dialog.type.DialogType
import jp.contest.winter.ui.engine.CanvasDialogBuilder
import jp.contest.winter.api.RecipeEntry
import jp.contest.winter.ui.engine.RecipeBook
import jp.contest.winter.ui.engine.Overlay
import jp.contest.winter.ui.engine.screens
import jp.contest.winter.ui.engine.withSelection
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Material
import org.bukkit.inventory.ItemStack

object DialogTestScreens {

    private val mm = MiniMessage.miniMessage()

    // サーバーコンソールでも Paper のビルダーと ItemStack の変換を検証できる。
    fun verifyHub(recipes: List<RecipeEntry>) {
        for (screen in screens.values) {
            for (shader in listOf(true, false)) {
                val fields = when (screen.id) {
                    "lobby" -> listOf(Overlay(9, 20, "選択中  標準    参加予定 1人"),
                        Overlay(9, 207, "門前交渉  OFF"), Overlay(11, 20, "師走 08:00    正月 10:00    節分 無制限"))
                    "frozen_sos" -> listOf(Overlay(6, 11, part = "thaw_13"), Overlay(8, 78, "10.1m"))
                    "result", "defeat" -> listOf(Overlay(5, 108, "MVP   Matchaan"), Overlay(10, 34, "01:21"))
                    else -> listOf(Overlay(5, 84, "-23℃"))
                }
                val actions = when (screen.id) {
                    "craft", "ally", "recipes", "recipes2" -> screen.buttons.filter { it.hover != null }.map { it.id }
                    "lobby" -> jp.contest.winter.api.TimePreset.entries.map { it.name.lowercase() }
                    else -> listOf(null)
                }
                for (action in actions) {
                    val values = if (screen.id == "craft") {
                        listOf(Overlay(5, 17, screen.buttons.single { it.id == action }.label))
                    } else if (screen.id in RecipeBook.pages) {
                        val button = screen.buttons.single { it.id == action }
                        val recipe = recipes.firstOrNull { it.id.equals(button.hover, true) }
                        RecipeBook.fields(screen, button.label, recipe, emptyMap(), 2, false, RecipeBook.potRequired)
                    } else fields
                    CanvasDialogBuilder.build(screen.withSelection(action), values, emptyMap(), shader, "",
                        keepOpen = screen.slots.isNotEmpty() || screen.id == "lobby")
                }
            }
        }
    }

    /**
     * パターン1: basic
     * タイトル + MiniMessage本文 + ActionButton 2つ（クリック時にチャットへ反応を返すコールバック付き）
     */
    fun createBasicDialog(): Dialog {
        val buttonA = ActionButton.builder(mm.deserialize("<gold>標準モード</gold>"))
            .tooltip(mm.deserialize("<gray>クリックしてチャットへ通知</gray>"))
            .width(140)
            .action(
                DialogAction.customClick(
                    { _, audience ->
                        audience.sendMessage(mm.deserialize("<green>[DialogTest]</green> 「標準モード」が選択されました。"))
                    },
                    DialogLayout.freshOptions()
                )
            )
            .build()

        val buttonB = ActionButton.builder(mm.deserialize("<aqua>サクッとモード</aqua>"))
            .tooltip(mm.deserialize("<gray>クリックしてチャットへ通知</gray>"))
            .width(140)
            .action(
                DialogAction.customClick(
                    { _, audience ->
                        audience.sendMessage(mm.deserialize("<aqua>[DialogTest]</aqua> 「サクッとモード」が選択されました。"))
                    },
                    DialogLayout.freshOptions()
                )
            )
            .build()

        val closeButton = ActionButton.builder(mm.deserialize("<gray>閉じる</gray>"))
            .width(100)
            .build()

        return Dialog.create { builder ->
            builder.empty()
                .base(
                    DialogBase.builder(mm.deserialize("<bold><yellow>Dialog 検証: basic</yellow></bold>"))
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(
                            listOf(
                                DialogBody.plainMessage(
                                    mm.deserialize(
                                        "<white>MiniMessage 本文の表示テストです。</white>\n" +
                                            "<gray>下の2つのボタンをクリックしてチャット反応を確認してください。</gray>"
                                    )
                                )
                            )
                        )
                        .build()
                )
                .type(
                    DialogType.multiAction(listOf(buttonA, buttonB))
                        .exitAction(closeButton)
                        .columns(2)
                        .build()
                )
        }
    }

    /**
     * パターン2: input
     * スライダー入力（NumberRangeDialogInput）+ 確定ボタン（入力値をチャットへ表示）
     */
    fun createInputDialog(): Dialog {
        val timeSlider = DialogInput.numberRange(
            "prep_minutes",
            mm.deserialize("<yellow>準備時間（分）</yellow>"),
            1.0f,
            10.0f
        )
            .width(200)
            .initial(3.0f)
            .step(1.0f)
            .build()

        val confirmButton = ActionButton.builder(mm.deserialize("<green>確定</green>"))
            .tooltip(mm.deserialize("<gray>現在の入力値をチャットへ表示</gray>"))
            .width(140)
            .action(
                DialogAction.customClick(
                    { view, audience ->
                        val value = view.getFloat("prep_minutes")
                        audience.sendMessage(
                            mm.deserialize("<green>[DialogTest]</green> 入力された準備時間: <yellow>${value ?: "取得失敗"}</yellow> 分")
                        )
                    },
                    DialogLayout.freshOptions()
                )
            )
            .build()

        val cancelButton = ActionButton.builder(mm.deserialize("<gray>キャンセル</gray>"))
            .width(120)
            .build()

        return Dialog.create { builder ->
            builder.empty()
                .base(
                    DialogBase.builder(mm.deserialize("<bold><aqua>Dialog 検証: input</aqua></bold>"))
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(
                            listOf(
                                DialogBody.plainMessage(
                                    mm.deserialize("<white>スライダーを動かして「確定」を押してください。</white>")
                                )
                            )
                        )
                        .inputs(listOf(timeSlider))
                        .build()
                )
                .type(DialogType.confirmation(confirmButton, cancelButton))
        }
    }

    /**
     * パターン3: item
     * DialogBody.item によるカスタム名付きアイテムのプレビュー表示
     */
    fun createItemDialog(): Dialog {
        val previewItem = ItemStack.of(Material.MUSHROOM_STEW)
        previewItem.setData(
            DataComponentTypes.CUSTOM_NAME,
            mm.deserialize("<gold>特製・極寒みそ鍋</gold>")
        )

        val itemBody = DialogBody.item(previewItem)
            .description(
                DialogBody.plainMessage(
                    mm.deserialize(
                        "<yellow>特製・極寒みそ鍋</yellow>\n" +
                            "<gray>耐寒 +15℃ / 大囲炉裏の周りで効果上昇</gray>"
                    )
                )
            )
            .showDecorations(true)
            .showTooltip(true)
            .width(16)
            .height(16)
            .build()

        val closeButton = ActionButton.builder(mm.deserialize("<gray>閉じる</gray>"))
            .width(120)
            .build()

        return Dialog.create { builder ->
            builder.empty()
                .base(
                    DialogBase.builder(mm.deserialize("<bold><gold>Dialog 検証: item</gold></bold>"))
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(listOf(itemBody))
                        .build()
                )
                .type(DialogType.notice(closeButton))
        }
    }
}
