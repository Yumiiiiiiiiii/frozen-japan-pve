package jp.contest.winter.combat

import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.SeasonStage
import java.util.UUID
import kotlin.math.sqrt

/** docs/models/ANIMATION_LIST.md の冬熊専用の尺とマーカー。 */
internal enum class BearAction(val ticks: Long, val hit: Long? = null) {
    IDLE(104), IDLE_SNIFF(60), SEARCH_FOOD(72), WALK(120), RUN(0),
    STAND_UP(29), ROAR(44),
    ATTACK_LEFT(25, 12), ATTACK_RIGHT(25, 12), ATTACK_BOTH(42, 25),
    CHARGE_START(22), CHARGE_LOOP(0), CHARGE_END(24), STUMBLE(32),
    HURT(11), KNOCKBACK(20), BLOWN_AWAY(76),
    MOCHI_STUCK(52), MOCHI_NOSE(64), MOCHI_MOUTH_HIT(66), MOCHI_HOT(40), ZUNDA_STUCK(60),
    DEFEAT(88);

    val clip get() = name.lowercase()
    val roaming get() = this == IDLE || this == IDLE_SNIFF || this == SEARCH_FOOD || this == WALK
    val displaced get() = this == KNOCKBACK || this == BLOWN_AWAY
}

/** 突進は2tickごとに実際の前進量を確認し、最後の一歩だけ残り距離に合わせる。 */
internal class BearCharge(speed: Double) {
    private val stride = speed * EnemyTactics.ACTION_STEP / 20.0
    private var remaining = 16.0
    private var stalled = 0
    val step get() = minOf(stride, remaining)
    val finished get() = remaining < 1.0e-4
    val blocked get() = stalled >= 2

    // 初速 v と、摩擦で減速した次のtickの速度 v × 抵抗係数の合計を一歩分にする。
    fun impulse(onGround: Boolean) = step / (1.0 + if (onGround) 0.6 * 0.91 else 0.91)

    fun record(forward: Double) {
        stalled = if (forward < step * 0.25) stalled + 1 else 0
        remaining = (remaining - forward.coerceAtLeast(0.0)).coerceAtLeast(0.0)
    }

    /** 実際に通った線分上の最近点を求め、始点の後ろ・終点の先には延長しない。 */
    fun distance(from: AnchorPoint, to: AnchorPoint, point: AnchorPoint): Double {
        val dx = to.x - from.x
        val dy = to.y - from.y
        val dz = to.z - from.z
        val x = point.x - from.x
        val y = point.y - from.y
        val z = point.z - from.z
        val lengthSq = dx * dx + dy * dy + dz * dz
        val t = if (lengthSq == 0.0) 0.0 else ((x * dx + y * dy + z * dz) / lengthSq).coerceIn(0.0, 1.0)
        val rx = x - t * dx
        val ry = y - t * dy
        val rz = z - t * dz
        return sqrt(rx * rx + ry * ry + rz * rz)
    }
}

internal class BearBehavior(private val tuning: BearTuning) {
    var action = BearAction.IDLE
        private set
    var started = 0L
        private set
    var target: UUID? = null
        private set
    var returning = false
        private set
    var returnStarted = 0L
        private set
    private var outsideSince: Long? = null
    private var warned = false
    private var sequence = 0
    private var hitDone = false
    private var nextCharge = 0L
    private var hurtBlockedThrough = Long.MIN_VALUE
    private var nextInterruption = 0L
    private val charged = mutableSetOf<UUID>()
    var charge = BearCharge(tuning.chargeSpeed)
        private set

    val defeated get() = action == BearAction.DEFEAT
    fun mouthOpen(now: Long) = action == BearAction.ROAR && now - started in 14L..35L

    fun canEngage(inMountain: Boolean, fromHome: Double) =
        !defeated && !returning && withinLeash(inMountain, fromHome)

    private fun withinLeash(inMountain: Boolean, fromHome: Double) =
        inMountain && fromHome <= tuning.leashRange

    private fun enter(next: BearAction, now: Long) {
        action = next
        started = now
        hitDone = false
        if (next == BearAction.CHARGE_LOOP) {
            charged.clear()
            charge = BearCharge(tuning.chargeSpeed)
        }
    }

    fun notice(id: UUID, now: Long, distance: Double, visible: Boolean, attacked: Boolean = false): Boolean {
        if (defeated || returning || (!attacked && (!visible || distance > tuning.noticeRange))) return false
        if (target != id) outsideSince = null
        target = id
        returning = false
        if (action.roaming) enter(if (warned) BearAction.RUN else BearAction.STAND_UP, now)
        return true
    }

    fun leash(now: Long, inMountain: Boolean, fromHome: Double, atHome: Boolean): Boolean {
        if (defeated) return false
        if (target != null) {
            if (withinLeash(inMountain, fromHome)) {
                outsideSince = null
                return false
            }
            val since = outsideSince ?: now.also { outsideSince = it }
            if (now - since < tuning.leashTicks) return false
            target = null
            warned = false
            returning = true
            returnStarted = now
            outsideSince = null
            if (!action.displaced && !stunned()) enter(BearAction.WALK, now)
        }
        if (returning && atHome) {
            returning = false
            if (action == BearAction.WALK) enter(BearAction.IDLE, now)
            return true
        }
        return false
    }

    fun roam(now: Long, next: BearAction) {
        if (action.roaming && next.roaming && !returning && now - started >= action.ticks) enter(next, now)
    }

    fun attack(now: Long, distance: Double, visible: Boolean, evenMarkerReady: Boolean = true) {
        if (action != BearAction.RUN || !visible || outsideSince != null) return
        if (distance in tuning.chargeMin..tuning.chargeMax && now >= nextCharge && evenMarkerReady) {
            nextCharge = now + tuning.chargeCooldown
            enter(BearAction.CHARGE_START, now)
            return
        }
        val move = when (sequence % 3) {
            0 -> BearAction.ATTACK_LEFT
            1 -> BearAction.ATTACK_RIGHT
            else -> BearAction.ATTACK_BOTH
        }
        val both = move == BearAction.ATTACK_BOTH
        if (!both && !evenMarkerReady) return
        if (distance <= (if (both) tuning.bothRange else tuning.swipeRange)) {
            sequence++
            enter(move, now)
        }
    }

    fun lands(distance: Double, dot: Double, move: BearAction = action): Boolean = when (move) {
        BearAction.ATTACK_LEFT, BearAction.ATTACK_RIGHT -> distance <= tuning.swipeRange && dot >= 0.55
        BearAction.ATTACK_BOTH -> distance <= tuning.bothRange && dot >= 0.0
        else -> false
    }

    fun chargeHit(id: UUID, distance: Double) =
        action == BearAction.CHARGE_LOOP && distance <= tuning.chargeRadius && charged.add(id)

    fun wall(now: Long) {
        if (action == BearAction.CHARGE_LOOP) enter(BearAction.STUMBLE, now)
    }

    fun stunned() = action == BearAction.STUMBLE || action == BearAction.MOCHI_MOUTH_HIT ||
        action == BearAction.MOCHI_STUCK || action == BearAction.MOCHI_NOSE || action == BearAction.ZUNDA_STUCK

    // のけぞり中でも、より強い吹き飛ばしには一度だけ移れる。
    fun canTakeImpact(blownAway: Boolean, now: Long) = !defeated && !returning && action != BearAction.MOCHI_MOUTH_HIT &&
        ((blownAway && action == BearAction.KNOCKBACK) ||
            (now >= nextInterruption && !action.displaced && (blownAway || !stunned())))

    fun react(next: BearAction, now: Long) {
        if (defeated || returning || action == BearAction.MOCHI_MOUTH_HIT) return
        if (next == BearAction.HURT) {
            if ((!action.roaming && action != BearAction.RUN) || now <= hurtBlockedThrough || now < nextInterruption) return
            if (tuning.hurtCooldownTicks > 0) hurtBlockedThrough = now + tuning.hurtCooldownTicks
        }
        if (action.displaced && !(action == BearAction.KNOCKBACK && next == BearAction.BLOWN_AWAY)) return
        val mochi = next == BearAction.MOCHI_STUCK || next == BearAction.MOCHI_NOSE ||
            next == BearAction.MOCHI_HOT || next == BearAction.ZUNDA_STUCK
        if (next.displaced && !canTakeImpact(next == BearAction.BLOWN_AWAY, now)) return
        if (mochi && (stunned() || now < nextInterruption)) return
        // 連射や異なる弾種を重ねても、解除後に両手攻撃の判定まで進める時間を確保する。
        if (next.displaced || mochi || next == BearAction.MOCHI_MOUTH_HIT) nextInterruption = now + next.ticks + 45L
        if (next == BearAction.MOCHI_MOUTH_HIT) warned = true
        enter(next, now)
    }

    /** 判定は共有フックがマーカーに達した時の一度だけ。割り込みで古い攻撃は消える。 */
    fun tick(now: Long): BearAction? {
        val elapsed = now - started
        val hit = action.hit
        val strike = if (hit != null && elapsed >= hit && !hitDone) action.also { hitDone = true } else null
        if (defeated || action.roaming || action == BearAction.RUN) return null
        if (action == BearAction.CHARGE_LOOP) {
            if (charge.blocked) {
                wall(now)
                return null
            }
            if (!charge.finished && elapsed < tuning.chargeTicks) return null
        } else if (elapsed < action.ticks) return strike
        val next = when (action) {
            BearAction.STAND_UP -> BearAction.ROAR
            BearAction.ROAR -> BearAction.RUN.also { warned = true }
            BearAction.CHARGE_START -> BearAction.CHARGE_LOOP
            BearAction.CHARGE_LOOP -> BearAction.CHARGE_END
            else -> when {
                returning -> BearAction.WALK
                target == null -> BearAction.IDLE
                !warned -> BearAction.STAND_UP
                else -> BearAction.RUN
            }
        }
        enter(next, now)
        return strike
    }

    fun defeat(now: Long): Boolean {
        if (defeated) return false
        target = null
        enter(BearAction.DEFEAT, now)
        return true
    }
}

internal class BearSpawnRules {
    private var nextCheck = 0L
    private var respawnAt = 0L

    fun killed(now: Long, tuning: BearTuning) {
        respawnAt = now + tuning.respawnSeconds * 20
    }

    fun check(tuning: BearTuning, stage: SeasonStage, elapsed: Long, now: Long, count: Int): Boolean {
        if (stage !in tuning.stages || elapsed < tuning.firstSeconds * 20 || now < nextCheck ||
            now < respawnAt || count >= tuning.maxConcurrent || count >= BearTuning.HARD_CAP) return false
        nextCheck = now + tuning.checkSeconds * 20
        return true
    }

    fun inRange(tuning: BearTuning, nearestPlayer: Double, nearestMountainDefender: Double) =
        nearestPlayer >= tuning.spawnMin && nearestMountainDefender in tuning.spawnMin..tuning.spawnMax
}
