package jp.contest.winter.shrine

import java.util.UUID
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

internal data class Weighted<out T>(val value: T, val weight: Double)

internal object ShrineDraw {
    fun <T> pick(pool: List<Weighted<T>>, sample: Double): T {
        val total = pool.sumOf { it.weight }
        var remaining = sample * total
        for ((value, weight) in pool) {
            if (remaining < weight) return value
            remaining -= weight
        }
        return pool.last().value
    }

    fun fortunes(config: ShrineConfig, luck: Double): List<Weighted<ShrineFortune>> =
        config.fortunes.map { Weighted(it, it.baseWeight * it.luckFactor.pow(luck)) }

    fun odds(config: ShrineConfig, luck: Double): List<Pair<ShrineFortune, Double>> {
        val pool = fortunes(config, luck)
        val total = pool.sumOf { it.weight }
        return pool.map { it.value to 100.0 * it.weight / total }
    }

    fun draw(config: ShrineConfig, luck: Double, forcedId: String?, random: Random): ShrineResult? {
        if (config.fortunes.isEmpty()) return null
        val pool = fortunes(config, luck)
        val fortune = if (forcedId == null) pick(pool, random.nextDouble())
        else config.fortunes.firstOrNull { it.id == forcedId } ?: return null
        val prize = pick(fortune.prizes, random.nextDouble())
        val winningSlot = random.nextInt(ShrineWheel.SLOTS)
        val wheel = List(ShrineWheel.SLOTS) { slot ->
            if (slot == winningSlot) prize
            else pick(pick(pool, random.nextDouble()).prizes, random.nextDouble())
        }
        val rarity = 1.0 - pool.first { it.value == fortune }.weight / pool.sumOf { it.weight }
        return ShrineResult(fortune, prize, wheel, winningSlot, rarity)
    }
}

internal data class ShrineResult(
    val fortune: ShrineFortune,
    val prize: ShrineReward,
    val wheel: List<ShrineReward>,
    val winningSlot: Int,
    val rarity: Double
) {
    val celebration = ShrineCelebration.forFortune(fortune, rarity)
}

internal enum class ShrineCelebration {
    JACKPOT, GREAT, GOOD, MODEST, BAD;

    companion object {
        fun forFortune(fortune: ShrineFortune, rarity: Double): ShrineCelebration = when (fortune.id) {
            "daikichi" -> JACKPOT
            "chukichi" -> GREAT
            "shokichi" -> GOOD
            "suekichi" -> MODEST
            "kyo" -> BAD
            else -> when {
                fortune.luckFactor < 0.75 -> BAD
                fortune.luckFactor < 1.0 -> MODEST
                rarity >= 0.94 || fortune.luckFactor >= 2.0 -> JACKPOT
                rarity >= 0.80 || fortune.luckFactor >= 1.4 -> GREAT
                else -> GOOD
            }
        }
    }
}

// 既設の箱でも、結果の静止時間を削らずに一回の演出を9秒以内に収める。
internal class ShrineTiming(spinTicks: Long) {
    val wheelTicks = spinTicks
    val stopAt = WHEEL_START + wheelTicks
    val revealAt = stopAt + 4
    val paperAt = revealAt + 8
    val raisedAt = paperAt + 12
    val flightAt = raisedAt + 2 + 48 // 表示補間の2tickを待ってから静止
    val finishAt = flightAt + 16

    fun remainingSeconds(elapsed: Long) = ((finishAt - elapsed + 19) / 20).coerceAtLeast(0)
    fun progress(elapsed: Long, start: Long, end: Long) =
        ((elapsed - start).toDouble() / (end - start)).coerceIn(0.0, 1.0)

    companion object {
        const val WHEEL_START = 24L
    }
}

internal object ShrineWheel {
    const val SLOTS = 4
    const val SLOT_ANGLE = 2.0 * PI / SLOTS
    const val CENTER_Y = 1.54
    const val Z = 0.24
    const val MARKER_Y = 2.23
    const val MARKER_Z = 0.345
    const val MARKER_SIZE = 0.64f
    const val PRIZE_SIZE = 0.62
    const val PRIZE_X = -0.25
    const val RESULT_Y = 1.60
    const val RESULT_Z = 0.32
    const val PAPER_X = 0.35
    const val PAPER_SCALE_X = 1.16f
    const val PAPER_WIDTH = 14.0 * PAPER_SCALE_X / 40.0 // 太字と背景余白込みの上限
    const val PAPER_HEIGHT = 1.05
    private const val RADIUS_X = 0.485
    private const val RADIUS_Y = 0.39
    private val focusEdge = cos(SLOT_ANGLE / 2)

    data class Pose(val x: Double, val y: Double, val size: Double, val z: Double = Z)

    fun pose(slot: Int, rotation: Double): Pose {
        val angle = rotation + slot * SLOT_ANGLE
        val focus = ((cos(angle) - focusEdge) / (1 - focusEdge)).coerceIn(0.0, 1.0)
        return Pose(RADIUS_X * sin(angle), CENTER_Y + RADIUS_Y * cos(angle), 0.27 + 0.274 * focus * focus)
    }

    fun reveal(slot: Int, winner: Int, progress: Double): Pose {
        val start = pose(slot, rotation(winner, 1.0))
        val t = progress.coerceIn(0.0, 1.0)
        if (slot != winner) return start.copy(size = start.size * (1.0 - t).pow(2))
        val ease = 1.0 - (1.0 - t).pow(2)
        return Pose(PRIZE_X * ease, start.y + (RESULT_Y - start.y) * ease,
            start.size + (PRIZE_SIZE - start.size) * ease, Z + (RESULT_Z - Z) * ease)
    }

    fun paperBottom(progress: Double): Double =
        ShrineModel.GRATE_Y + (RESULT_Y - PAPER_HEIGHT / 2 - ShrineModel.GRATE_Y) * progress

    fun flightSize(progress: Double, eyeDistance: Double): Double =
        minOf(PRIZE_SIZE * (1 - progress.coerceIn(0.0, 1.0)).pow(2), 0.24 * eyeDistance).coerceAtLeast(0.005)

    fun rotation(winningSlot: Int, progress: Double, wheelTicks: Long = 64L): Double {
        val stop = (2 * SLOTS + (SLOTS - winningSlot) % SLOTS) * SLOT_ANGLE
        // 短い回転設定では開始位置を進め、2tickの直線補間で隣の品を横切らないようにする。
        val sweep = minOf(stop, wheelTicks * 0.275)
        return stop - sweep * (1.0 - progress.coerceIn(0.0, 1.0)).pow(2)
    }

    fun pitch(progress: Double): Float = (0.75 + 0.9 * (1.0 - progress.coerceIn(0.0, 1.0)).pow(2)).toFloat()
}

internal fun shrineFrontYaw(playerYaw: Float): Float {
    val quarterTurn = (playerYaw / 90f).roundToInt() + 2
    return (Math.floorMod(quarterTurn + 2, 4) - 2) * 90f
}

internal class ShrineSpinState<T> {
    data class Pending<T>(val owner: UUID, val startedAt: Long, val value: T)

    var pending: Pending<T>? = null
        private set

    fun start(owner: UUID, now: Long, value: T): Boolean {
        if (pending != null) return false
        pending = Pending(owner, now, value)
        return true
    }

    // 先に取り出して、通常完了と中断のどちらからも同じ景品を二度渡さない。
    fun take(): Pending<T>? = pending.also { pending = null }
}

internal class ShrineInputGate {
    private val lastClick = mutableMapOf<UUID, Long>()
    private val cooldownUntil = mutableMapOf<UUID, Long>()

    fun acceptClick(player: UUID, now: Long): Boolean {
        val previous = lastClick[player]
        if (previous != null && now - previous <= 1) return false
        lastClick[player] = now
        return true
    }

    fun isCoolingDown(player: UUID, now: Long): Boolean = now < (cooldownUntil[player] ?: now)

    fun startCooldown(player: UUID, now: Long, duration: Long) {
        cooldownUntil.values.removeIf { it <= now }
        cooldownUntil[player] = now + duration
    }

    fun forget(player: UUID, now: Long) {
        lastClick.remove(player)
        if (!isCoolingDown(player, now)) cooldownUntil.remove(player)
    }

    fun reset() {
        lastClick.clear()
        cooldownUntil.clear()
    }
}
