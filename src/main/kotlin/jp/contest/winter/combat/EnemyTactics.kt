package jp.contest.winter.combat

import jp.contest.winter.api.AnchorPoint
import java.util.UUID
import kotlin.math.hypot

internal object EnemyTactics {
    const val ACTION_STEP = 2L
    const val ROUTE_SPLIT = 24.0
    const val MARCH_PATH_SPEED = 1.10
    const val DISCOVERY_RANGE = 18.0
    const val CHASE_RANGE = 24.0
    const val LOST_SIGHT_TICKS = 80L
    const val DISCOVERY_SOUND_TICKS = 80L
    const val FLINCH_IMMUNITY_TICKS = 80L
    const val BOSS_FLINCH_IMMUNITY_TICKS = 140L
    const val ROASTED_FLINCH_TICKS = 8L
    const val BOSS_BLOWAWAY_TICKS = 240L
    const val SHOCKWAVE_COOLDOWN_MS = 6_000L
    const val STALL_DISTANCE = 0.45
    const val BEAN_WINDOW_TICKS = 50L

    fun routeTarget(from: AnchorPoint, to: AnchorPoint, step: Double = 22.0): AnchorPoint {
        val dx = to.x - from.x
        val dz = to.z - from.z
        val distance = hypot(dx, dz)
        if (distance < ROUTE_SPLIT) return to
        return AnchorPoint(from.x + dx * step / distance, from.y, from.z + dz * step / distance)
    }

    fun waypoints(from: AnchorPoint, goal: AnchorPoint, points: List<AnchorPoint>, visited: Set<AnchorPoint>): List<AnchorPoint> {
        fun distance(a: AnchorPoint, b: AnchorPoint) = hypot(a.x - b.x, a.z - b.z)
        val remaining = distance(from, goal)
        return points.filter { it !in visited && distance(it, goal) < remaining }
            .sortedBy { distance(it, from) }
    }
}

internal enum class EnemyTravel(val animation: String) { MARCHING("walk"), CHASING_PLAYER("run") }

internal class EnemyPursuit {
    var target: UUID? = null
        private set
    private var visibleAt = 0L
    val travel get() = if (target == null) EnemyTravel.MARCHING else EnemyTravel.CHASING_PLAYER

    fun acquire(player: UUID, now: Long, distance: Double, visible: Boolean, attacked: Boolean = false): Boolean {
        if (!attacked && (!visible || distance > EnemyTactics.DISCOVERY_RANGE)) return false
        target = player
        visibleAt = now
        return true
    }

    fun retain(now: Long, distance: Double, visible: Boolean): Boolean {
        if (target == null) return false
        if (visible) visibleAt = now
        if (distance > EnemyTactics.CHASE_RANGE || now - visibleAt >= EnemyTactics.LOST_SIGHT_TICKS) target = null
        return target != null
    }
}

internal enum class StallRecovery(val ticks: Long) { JUMP(40), DETOUR(80), WARP(140) }

internal class EnemyStall {
    private var anchor: AnchorPoint? = null
    private var ticks = 0L

    fun sample(point: AnchorPoint, moving: Boolean, delta: Long = CombatBalance.AI_TICK_INTERVAL): StallRecovery? {
        val previous = anchor
        if (!moving || previous == null || hypot(point.x - previous.x, point.z - previous.z) >= EnemyTactics.STALL_DISTANCE) {
            anchor = point.takeIf { moving }
            ticks = 0L
            return null
        }
        val before = ticks
        ticks += delta
        return StallRecovery.entries.lastOrNull { before < it.ticks && ticks >= it.ticks }
    }

    fun retryWarp() {
        ticks = StallRecovery.WARP.ticks - CombatBalance.AI_TICK_INTERVAL
    }
}

// 基準尺とヒットフレームはモデル仕様書の hit マーカーに一致。実効 duration / hitTick は高速化後の値。
internal enum class EnemyStrike(
    val animation: String,
    val duration: Long,
    val hitTick: Long,
    val modelDuration: Long,
    val modelHitTick: Long
) {
    LIGHT("attack", 12, 6, 22, 11),
    HEAVY("attack_heavy", 20, 11, 38, 21),
    LEFT("attack_left", 20, 10, 38, 19),
    RIGHT("attack_right", 20, 10, 38, 19),
    SWEEP("attack_sweep", 22, 9, 44, 18),
    STOMP("stomp", 20, 9, 38, 18);

    val animationSpeed: Float
        get() = (modelDuration.toFloat() / duration.toFloat()).coerceIn(0.5f, 4.0f)
}

internal enum class StrikePhase { WINDUP, RECOVERY, FINISHED }

internal class EnemyActionClock(private val boss: Boolean) {
    var state = EnemyActionState.NORMAL
        private set
    var strikePhase = StrikePhase.FINISHED
        private set

    private var started = 0L
    var endsAtTick = 0L
        private set
    private var strike: EnemyStrike? = null
    private var nextBlowaway = 0L
    var flinchImmunityUntilTick = 0L
        private set
    private var beanHits = 0
    private var firstBeanAt = 0L

    fun set(next: EnemyActionState) {
        state = next
        strike = null
        strikePhase = StrikePhase.FINISHED
    }

    fun attack(move: EnemyStrike, now: Long) {
        set(EnemyActionState.ATTACKING)
        strike = move
        strikePhase = StrikePhase.WINDUP
        started = now
        endsAtTick = now + move.duration
    }

    fun resistsFlinch(now: Long): Boolean = now < flinchImmunityUntilTick ||
        state == EnemyActionState.ATTACKING && (boss || strike?.let { now - started >= it.hitTick } == true)

    fun impact(now: Long, blownAway: Boolean, flinchTicks: Long = if (boss) 26L else 18L): Boolean {
        if (state == EnemyActionState.MOUTH_STUFFED_STUN || state == EnemyActionState.BLOWN_AWAY ||
            state == EnemyActionState.RECOVERING || (!blownAway && state == EnemyActionState.KNOCKBACK) ||
            (!blownAway && state == EnemyActionState.JUMPING)) return false
        if (!blownAway && resistsFlinch(now)) return false
        if (blownAway) {
            if (boss && now < nextBlowaway) return false
            startBlownAway(now)
        } else {
            set(EnemyActionState.KNOCKBACK)
            endsAtTick = now + flinchTicks
            flinchImmunityUntilTick = now + if (boss) EnemyTactics.BOSS_FLINCH_IMMUNITY_TICKS else EnemyTactics.FLINCH_IMMUNITY_TICKS
        }
        return true
    }

    fun shockwave(now: Long): Boolean {
        val playBlownAway = !boss || (now >= nextBlowaway && state != EnemyActionState.BLOWN_AWAY)
        if (playBlownAway) {
            startBlownAway(now)
        } else {
            set(EnemyActionState.KNOCKBACK)
            endsAtTick = now + MochiShockwave.STEERING_LOCK_TICKS
        }
        return playBlownAway
    }

    private fun startBlownAway(now: Long) {
        if (boss) nextBlowaway = now + EnemyTactics.BOSS_BLOWAWAY_TICKS
        set(EnemyActionState.BLOWN_AWAY)
        endsAtTick = now + if (boss) 88L else 40L
    }

    fun stuffMouth() = set(EnemyActionState.MOUTH_STUFFED_STUN)

    fun roastedHit(now: Long, damageAndCanFlinch: () -> Boolean): Boolean =
        damageAndCanFlinch() && impact(now, blownAway = false, flinchTicks = EnemyTactics.ROASTED_FLINCH_TICKS)

    fun beanImpact(now: Long): Boolean {
        if (beanHits == 0 || now - firstBeanAt >= EnemyTactics.BEAN_WINDOW_TICKS) {
            firstBeanAt = now
            beanHits = 0
        }
        beanHits++
        if (beanHits < if (boss) 20 else 10) return false
        beanHits = 0
        return impact(now, false)
    }

    // 共有周期がヒットフレームをまたいだときも、判定は一度だけ行う。
    fun tick(now: Long, hit: () -> Unit = {}) {
        val move = strike
        if (move != null && strikePhase == StrikePhase.WINDUP && now - started >= move.hitTick) {
            strikePhase = StrikePhase.RECOVERY
            hit()
        }
        if (now < endsAtTick) return
        when (state) {
            EnemyActionState.BLOWN_AWAY -> {
                set(if (boss) EnemyActionState.NORMAL else EnemyActionState.RECOVERING)
                endsAtTick = now + 36L
            }
            EnemyActionState.ATTACKING, EnemyActionState.KNOCKBACK, EnemyActionState.RECOVERING ->
                set(EnemyActionState.NORMAL)
            else -> Unit
        }
    }
}
