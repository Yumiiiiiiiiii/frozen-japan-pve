package jp.contest.winter.ui.hud

import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.key.Key
import jp.contest.winter.ui.engine.SpaceEncoder
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.format.TextColor

/**
 * カスタムフォント HUD 4スロットのピクセル配置・色・更新間隔定数。
 * 背景の寸法は ui-src/hud、配置は HudServiceImpl で調整する。
 */
object HudLayout {
    // ---- BossBar 共通設定（リソースパックで透明化した白バーを使用） ----
    val BOSSBAR_COLOR: BossBar.Color = BossBar.Color.WHITE
    val BOSSBAR_OVERLAY: BossBar.Overlay = BossBar.Overlay.PROGRESS
    const val BOSSBAR_PROGRESS: Float = 0.0f

    const val ACTIONBAR_REFRESH_INTERVAL_TICKS: Long = 20L
    const val REPAIR_POOL_DISPLAY_CAP: Int = 50
    const val HUD_TICK_INTERVAL: Long = 5L

    val textFont: Key = Key.key("winter:ui_text")
    val topCenterTextFont: Key = Key.key("winter:ui_top_text")

    private val spaceFont = Key.key("winter:ui_space")

    // 中央揃えされる行では、旧パックやフォント設定に左右されない固定幅の空白を送る。
    internal fun appendText(line: TextComponent.Builder, text: String, color: Int, font: Key = textFont): Int {
        var start = 0
        var width = 0
        while (start < text.length) {
            val blank = text[start] == ' ' || text[start] == '　'
            var end = start + 1
            while (end < text.length && (text[end] == ' ' || text[end] == '　') == blank) end++
            val run = text.substring(start, end)
            val advance = estimateTextWidthPx(run)
            if (blank) line.append(Component.text(SpaceEncoder.encode(advance)).font(spaceFont))
            else line.append(Component.text(run, TextColor.color(color)).font(font))
            width += advance
            start = end
        }
        return width
    }

    // 26.3 のビットマップ・unihex フォントと専用の温度単位の送り幅。
    // Dialog は行単位で中央揃えされるため、送りの差は背景の継ぎ目にも現れる。
    fun estimateTextWidthPx(text: String): Int = text.sumOf { ch ->
        when (ch) {
            '!', '\'', ',', '.', ':', ';', 'i', '|' -> 2
            '`', 'l' -> 3
            ' ', '"', '(', ')', '*', 'I', '[', ']', 't', '{', '}' -> 4
            '<', '>', 'f', 'k' -> 5
            '@', '~' -> 7
            '×' -> 6
            '∞', '…' -> 8
            '✓' -> 4 // 26.3 の unihex: 7 ドットを半分に切り捨て、送りに 1px 加算。
            '℃' -> 11
            else -> if (ch.code < 128) 6 else 9
        }
    }
}
