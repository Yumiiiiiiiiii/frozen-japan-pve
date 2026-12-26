package jp.contest.winter.combat

import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.EnemyType
import java.util.UUID
import kotlin.math.cos
import kotlin.math.sin

/**
 * 魔性のこたつトラップのバランス調整定数。
 */
object KotatsuTrapBalance {
    const val MAX_ACTIVE_TRAPS_PER_TEAM: Int = 3
    const val ATTRACT_RADIUS: Double = 7.5
    const val SLEEP_CAPTURE_RADIUS: Double = 2.2
    const val MAX_SLEEPING_PER_TRAP: Int = 3
    const val SLEEP_DURATION_TICKS: Long = 180L // 9秒
    const val WAKE_DAMAGE_THRESHOLD: Double = 2.0
    const val REATTRACT_COOLDOWN_TICKS: Long = 140L // 7秒
    const val TRAP_LIFETIME_TICKS: Long = 1200L // 60秒
    const val MAX_TOTAL_CAPTURES: Int = 5
    const val SNOW_ONI_SMASH_RADIUS: Double = 3.2
    const val WARMTH_RADIUS: Double = 4.5
    const val WARMTH_BONUS_C: Double = 4.0
    const val SEAT_RING_RADIUS: Double = 1.15
}

/**
 * メモリ上で保持する魔性のこたつトラップの状態。
 * 見た目（KotatsuView）から分離し、4ワールド切替時も座標・残り時間・耐久をそのまま保持する。
 */
data class KotatsuTrapState(
    val trapId: String,
    val anchor: AnchorPoint,
    var worldName: String = "",
    var remainingTicks: Long = KotatsuTrapBalance.TRAP_LIFETIME_TICKS,
    var remainingDurability: Int = KotatsuTrapBalance.MAX_TOTAL_CAPTURES,
    val sleepingEnemies: LinkedHashMap<UUID, Long> = linkedMapOf(),
    val seatAssignments: MutableMap<UUID, Int> = mutableMapOf(),
    val cooldowns: MutableMap<UUID, Long> = mutableMapOf()
) {
    fun remainingSeconds(): Int = ((remainingTicks + 19L) / 20L).toInt().coerceAtLeast(0)

    fun renderDirtyKey(): String = "${remainingSeconds()}|$remainingDurability|${sleepingEnemies.size}"
}

/**
 * トラップの1周期更新結果。
 */
data class KotatsuTickResult(
    val wokeEnemyIds: List<UUID>,
    val expired: Boolean
)

/**
 * 魔性のこたつトラップの純粋ロジック（JUnit 5 単体テスト対象）。
 */
object KotatsuTrapLogic {

    fun canPlaceTrap(
        currentCount: Int,
        maxTraps: Int = KotatsuTrapBalance.MAX_ACTIVE_TRAPS_PER_TEAM
    ): Boolean = currentCount < maxTraps

    fun isAttractableEnemy(type: EnemyType): Boolean = when (type) {
        EnemyType.BANDIT, EnemyType.ONI_MINION -> true
        EnemyType.SNOW_ONI, EnemyType.WINTER_BEAR -> false
    }

    fun isSnowOniSmashRange(type: EnemyType, distance: Double): Boolean =
        type == EnemyType.SNOW_ONI && distance.isFinite() && distance <= KotatsuTrapBalance.SNOW_ONI_SMASH_RADIUS

    fun canAttract(
        trap: KotatsuTrapState,
        enemyId: UUID,
        type: EnemyType,
        distance: Double
    ): Boolean {
        if (!isAttractableEnemy(type)) return false
        if (!distance.isFinite() || distance > KotatsuTrapBalance.ATTRACT_RADIUS) return false
        if (trap.remainingTicks <= 0L) return false
        if (trap.remainingDurability <= 0) return false
        if (enemyId in trap.sleepingEnemies) return false
        if (trap.sleepingEnemies.size >= KotatsuTrapBalance.MAX_SLEEPING_PER_TRAP) return false
        if ((trap.cooldowns[enemyId] ?: 0L) > 0L) return false
        return true
    }

    fun tryCaptureToSleep(
        trap: KotatsuTrapState,
        enemyId: UUID,
        type: EnemyType,
        distance: Double
    ): Boolean {
        if (!distance.isFinite() || distance > KotatsuTrapBalance.SLEEP_CAPTURE_RADIUS) return false
        if (!canAttract(trap, enemyId, type, distance)) return false

        val usedSlots = trap.seatAssignments.values.toSet()
        val slot = (0 until KotatsuTrapBalance.MAX_SLEEPING_PER_TRAP).firstOrNull { it !in usedSlots } ?: return false

        trap.sleepingEnemies[enemyId] = KotatsuTrapBalance.SLEEP_DURATION_TICKS
        trap.seatAssignments[enemyId] = slot
        trap.remainingDurability = (trap.remainingDurability - 1).coerceAtLeast(0)
        return true
    }

    fun wakeEnemy(
        trap: KotatsuTrapState,
        enemyId: UUID,
        applyCooldown: Boolean = true
    ): Boolean {
        val removed = trap.sleepingEnemies.remove(enemyId) != null
        trap.seatAssignments.remove(enemyId)
        if (removed && applyCooldown) {
            trap.cooldowns[enemyId] = KotatsuTrapBalance.REATTRACT_COOLDOWN_TICKS
        }
        return removed
    }

    fun shouldWakeOnDamage(damage: Double): Boolean =
        damage.isFinite() && damage >= KotatsuTrapBalance.WAKE_DAMAGE_THRESHOLD

    fun tickTrap(trap: KotatsuTrapState, deltaTicks: Long): KotatsuTickResult {
        val safeDelta = deltaTicks.coerceAtLeast(0L)
        trap.remainingTicks = (trap.remainingTicks - safeDelta).coerceAtLeast(0L)

        val cdIter = trap.cooldowns.entries.iterator()
        while (cdIter.hasNext()) {
            val entry = cdIter.next()
            val next = entry.value - safeDelta
            if (next <= 0L) {
                cdIter.remove()
            } else {
                entry.setValue(next)
            }
        }

        val wokeIds = mutableListOf<UUID>()
        val sleepSnapshot = trap.sleepingEnemies.entries.toList()
        for ((enemyId, remaining) in sleepSnapshot) {
            val next = remaining - safeDelta
            if (next <= 0L) {
                wokeIds.add(enemyId)
                wakeEnemy(trap, enemyId, applyCooldown = true)
            } else {
                trap.sleepingEnemies[enemyId] = next
            }
        }

        val expired = trap.remainingTicks <= 0L ||
            (trap.remainingDurability <= 0 && trap.sleepingEnemies.isEmpty())

        if (expired && trap.sleepingEnemies.isNotEmpty()) {
            val remainingIds = trap.sleepingEnemies.keys.toList()
            for (enemyId in remainingIds) {
                wokeIds.add(enemyId)
                wakeEnemy(trap, enemyId, applyCooldown = true)
            }
        }

        return KotatsuTickResult(wokeEnemyIds = wokeIds, expired = expired)
    }

    fun computeSeatOffset(slotIndex: Int): Pair<Double, Double> {
        val normalized = ((slotIndex % KotatsuTrapBalance.MAX_SLEEPING_PER_TRAP) +
            KotatsuTrapBalance.MAX_SLEEPING_PER_TRAP) % KotatsuTrapBalance.MAX_SLEEPING_PER_TRAP
        val angle = (Math.PI * 2.0 * normalized) / KotatsuTrapBalance.MAX_SLEEPING_PER_TRAP
        return Pair(
            cos(angle) * KotatsuTrapBalance.SEAT_RING_RADIUS,
            sin(angle) * KotatsuTrapBalance.SEAT_RING_RADIUS
        )
    }

    fun calculateWarmthBonus(distance: Double): Double {
        if (!distance.isFinite() || distance < 0.0 || distance > KotatsuTrapBalance.WARMTH_RADIUS) return 0.0
        val factor = (1.0 - distance / KotatsuTrapBalance.WARMTH_RADIUS).coerceIn(0.0, 1.0)
        return KotatsuTrapBalance.WARMTH_BONUS_C * factor
    }
}
