package jp.contest.winter.temp

import java.util.UUID

internal class HandWarmerEffects {
    private val expiresAt = mutableMapOf<UUID, Int>()

    fun refresh(player: UUID, now: Int) {
        expiresAt[player] = now + DURATION_TICKS
    }

    fun secondsRemaining(player: UUID, now: Int): Int {
        val expiry = expiresAt[player] ?: return 0
        return ((expiry - now).coerceAtLeast(0) + 19) / 20
    }

    fun bonus(player: UUID, now: Int) = if (secondsRemaining(player, now) > 0) RESISTANCE_C else 0.0
    fun expire(now: Int) = expiresAt.entries.removeIf { it.value - now <= 0 }
    fun activatedThisTick(player: UUID, now: Int) = expiresAt[player] == now + DURATION_TICKS
    fun remove(player: UUID) = expiresAt.remove(player)
    fun clear() = expiresAt.clear()

    companion object {
        fun canActivate(dead: Boolean, spectator: Boolean, frozen: Boolean, downed: Boolean) =
            !dead && !spectator && !frozen && !downed

        const val RESISTANCE_C = 12.0
        private const val DURATION_TICKS = 60 * 20
    }
}
