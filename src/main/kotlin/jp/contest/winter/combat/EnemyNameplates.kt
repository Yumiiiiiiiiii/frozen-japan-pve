package jp.contest.winter.combat

import jp.contest.winter.api.EnemyType
import jp.contest.winter.api.HealthText
import kotlin.math.ceil

/** 敵の頭上に出す名前札の文面と寸法。表示そのものは DisplayFacade が行う。 */
object EnemyNameplates {
    private const val GAUGE_CELLS = 5

    /** [scale] は文字の大きさ、[viewRange] は見える距離(×64ブロック)。 */
    data class Style(val scale: Float, val viewRange: Float, val lines: Int) {
        /** 札そのものの高さ(ブロック)。文字1行は等倍で約 0.25。 */
        val heightBlocks: Double get() = lines * 0.25 * scale
    }

    fun style(type: EnemyType): Style = when (type) {
        EnemyType.SNOW_ONI -> Style(scale = 4.0f, viewRange = 2.0f, lines = 2)
        EnemyType.BANDIT, EnemyType.ONI_MINION, EnemyType.WINTER_BEAR -> Style(scale = 1.0f, viewRange = 0.5f, lines = 2)
    }

    /** モデルの頭・角・背負い荷より上になる高さ(足元から)。null はバニラの当たり判定を使う。 */
    fun modelHeight(modelId: String?): Double? = when (modelId) {
        "winter_bandit", "winter_bandit_sled" -> 2.55
        "winter_bandit_firewood" -> 2.75
        "winter_bandit_food" -> 2.65
        // 冬熊の耳先は stand_up で約3.16、roar で約3.34ブロックまで上がる。
        "winter_bear" -> 3.6
        "oni_minion" -> 1.95
        "yukioni" -> 10.1
        else -> null
    }

    fun name(type: EnemyType): String = when (type) {
        EnemyType.BANDIT -> "吹雪の野盗"
        EnemyType.WINTER_BEAR -> "冬熊"
        EnemyType.ONI_MINION -> "雪鬼の子分"
        EnemyType.SNOW_ONI -> "❄ 雪鬼 ❄"
    }

    fun formatMiniMessage(type: EnemyType, hp: Double, maxHp: Double): String {
        val current = HealthText.number(HealthText.current(hp, maxHp))
        val max = HealthText.number(HealthText.max(maxHp))
        // 集団で重ならないよう2行に収め、通常の敵はゲージと数値を1行にする。野盗・冬熊・雪鬼の数値は瀕死だけ赤
        val numberColor = if (HealthText.ratio(hp, maxHp) <= 0.25f) "#ff8f85" else "#ffffff"
        return when (type) {
            EnemyType.BANDIT, EnemyType.WINTER_BEAR -> "<#ffc24a><bold>${name(type)}</bold></#ffc24a>\n" +
                "${gauge(hp, maxHp)} <$numberColor>$current/$max</$numberColor>"
            EnemyType.ONI_MINION -> "<#7fdcff><bold>${name(type)}</bold></#7fdcff>\n${gauge(hp, maxHp)} <#ffa29a>$current/$max</#ffa29a>"
            EnemyType.SNOW_ONI -> "<#bdeeff><bold>${name(type)}</bold></#bdeeff>\n<#ff5a4d>♥</#ff5a4d> <$numberColor>$current / $max</$numberColor>"
        }
    }

    private fun gauge(hp: Double, maxHp: Double): String {
        val filled = ceil(HealthText.ratio(hp, maxHp) * GAUGE_CELLS - 0.001f).toInt().coerceIn(0, GAUGE_CELLS)
        return "<#ff5a4d>${"■".repeat(filled)}</#ff5a4d><#9aa3b5>${"■".repeat(GAUGE_CELLS - filled)}</#9aa3b5>"
    }
}
