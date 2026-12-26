package jp.contest.winter.display

/** 火力(大囲炉裏の HP 割合)に応じた炎の段階。上ほど強い。 */
enum class HearthFireTier(
    /** この割合未満になると一つ下の段階へ移る。 */
    val floor: Double,
    val height: Float,
    val width: Float,
    /** 赤い炎に置き換える割合。 */
    val redShare: Float,
    /** 表示する炎の割合。 */
    val flameShare: Float,
    /** 薪の周りの熾火から立つ炎のうち、表示する割合。 */
    val bedShare: Float,
    /** 10tickあたりの火の粉の平均数。 */
    val sparks: Float,
    /** 10tickあたりに煙が出る確率。 */
    val smoke: Float
) {
    ROARING(0.80, 1.20f, 1.08f, 0f, 1f, 1f, 6.0f, 0.20f),
    STEADY(0.50, 1.00f, 1.00f, 0f, 1f, 1f, 4.0f, 0.30f),
    LOW(0.25, 0.74f, 0.86f, 0.5f, 1f, 0.45f, 1.6f, 0.45f),
    WEAK(0.10, 0.52f, 0.68f, 1f, 0.6f, 0f, 0.5f, 0.65f),
    DYING(0.0, 0.34f, 0.50f, 1f, 0.3f, 0f, 0.15f, 0.80f),
    OUT(0.0, 0f, 0f, 1f, 0f, 0f, 0f, 0f)
}

enum class HearthEmbers { HOT, DIM, ASH }

/** ある時点の見た目。 */
data class HearthFireFrame(
    val tier: HearthFireTier,
    /** 段階の基準に対する炎の高さ・幅の倍率(演出を含む)。 */
    val height: Float,
    val width: Float,
    val embers: HearthEmbers,
    val sparks: Float,
    val smoke: Float,
    /** 揺れの大きさの倍率。 */
    val sway: Float,
    /** 大寒波の風下(+X)へ倒れる角度(rad)。 */
    val wind: Float = 0f,
    /** この見た目へ補間する時間。 */
    val blendTicks: Int
)

/**
 * 大囲炉裏の燃え方の状態。Bukkit に依存しないので単体テストできる。
 * 優先順位は 消火 > 雪の命中 > 薪の投入 > 火力どおり。
 */
class HearthFireState {
    var tier: HearthFireTier? = null
        private set
    private var surgeUntil = Long.MIN_VALUE
    private var squashUntil = Long.MIN_VALUE
    private var outSince = Long.MIN_VALUE
    private var ignitedAt = Long.MIN_VALUE

    val isOut: Boolean get() = tier == HearthFireTier.OUT

    /** 薪がくべられた。消えた火は薪の演出では戻さない。 */
    fun feed(now: Long): Boolean {
        if (isOut) return false
        surgeUntil = now + SURGE_TICKS
        return true
    }

    /** 雪の攻撃が命中した。 */
    fun hitBySnow(now: Long): Boolean {
        if (isOut) return false
        squashUntil = now + SQUASH_TICKS
        return true
    }

    fun frame(ratio: Double, now: Long, windy: Boolean = false, calm: Boolean = false): HearthFireFrame {
        val previous = tier
        val next = tierFor(ratio, previous)
        tier = next
        if (next == HearthFireTier.OUT) {
            if (previous != HearthFireTier.OUT) {
                // 最初から消えている場合は、余熱や煙を残さない
                outSince = if (previous == null) now - SMOKE_LINGER_TICKS else now
                surgeUntil = Long.MIN_VALUE
                squashUntil = Long.MIN_VALUE
            }
            val cold = now - outSince
            return HearthFireFrame(
                tier = next,
                height = 0f,
                width = 0f,
                embers = if (cold < EMBER_COOL_TICKS) HearthEmbers.DIM else HearthEmbers.ASH,
                sparks = 0f,
                smoke = if (cold < SMOKE_LINGER_TICKS) 1f else 0f,
                sway = 0f,
                blendTicks = 30
            )
        }
        if (previous == HearthFireTier.OUT) ignitedAt = now

        val squashed = now < squashUntil
        val surging = !squashed && now < surgeUntil
        var height = next.height
        var width = next.width
        var sparks = next.sparks
        var blend = if (previous != null && previous != next) 20 else 10
        if (squashed) {
            height *= 0.35f
            width *= 1.18f
            sparks = 0f
            blend = 4
        } else if (surging) {
            height *= 1.35f
            width *= 1.12f
            sparks = sparks * 2f + 3f
            blend = 6
        }
        // 再点火は火種から育てる
        if (ignitedAt != Long.MIN_VALUE && now - ignitedAt < IGNITE_TICKS) {
            val grown = 0.2f + 0.8f * ((now - ignitedAt).toFloat() / IGNITE_TICKS)
            height *= grown
            width *= grown
            sparks *= grown
        }
        if (calm) height *= 0.85f
        return HearthFireFrame(
            tier = next,
            height = height,
            width = width,
            embers = if (next == HearthFireTier.DYING) HearthEmbers.DIM else HearthEmbers.HOT,
            sparks = sparks,
            smoke = if (squashed) 1f else next.smoke,
            // 弱い火ほど落ち着かない
            sway = (if (windy) 2.4f else if (calm) 0.5f else 1f) * (if (next >= HearthFireTier.WEAK) 1.7f else 1f),
            wind = if (windy) 0.22f else 0f,
            blendTicks = blend
        )
    }

    companion object {
        const val SURGE_TICKS = 40L
        const val SQUASH_TICKS = 20L
        const val IGNITE_TICKS = 40L
        const val EMBER_COOL_TICKS = 100L
        const val SMOKE_LINGER_TICKS = 200L

        /** 回復で一つ上の段階へ戻るには、境目をこれだけ超える必要がある。 */
        const val HYSTERESIS = 0.03

        fun tierFor(ratio: Double, previous: HearthFireTier?): HearthFireTier {
            if (ratio <= 0.0) return HearthFireTier.OUT
            val burning = HearthFireTier.entries.dropLast(1)
            val target = burning.first { ratio >= it.floor }
            if (previous == null || previous == HearthFireTier.OUT || target.ordinal >= previous.ordinal) return target
            return burning.first { ratio >= it.floor + HYSTERESIS || it.ordinal >= previous.ordinal }
        }
    }
}
