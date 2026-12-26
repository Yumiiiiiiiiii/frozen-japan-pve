package jp.contest.winter.combat

import kotlin.math.ceil

internal data class PlayerCountScaler(
    val waveSizePerExtraPlayer: Double = 1.5,
    val intervalReductionPerPlayer: Double = 0.10,
    val minIntervalMultiplier: Double = 0.55,
    val maxConcurrentBase: Int = 10,
    val maxConcurrentPerExtraPlayer: Int = 2,
    val maxConcurrentHardCap: Int = 22,
    val minionExtraPerTwoPlayers: Int = 1
) {
    fun extraPlayers(playerCount: Int): Int = playerCount.coerceAtLeast(1) - 1

    fun waveSize(base: Int, playerCount: Int): Int =
        (base + ceil(extraPlayers(playerCount) * waveSizePerExtraPlayer)).toInt()

    fun intervalMultiplier(playerCount: Int): Double =
        (1.0 - extraPlayers(playerCount) * intervalReductionPerPlayer).coerceAtLeast(minIntervalMultiplier)

    fun intervalTicks(base: Long, playerCount: Int): Long =
        ceil(Math.nextDown(base * intervalMultiplier(playerCount))).toLong().coerceAtLeast(1L)

    fun concurrentLimit(playerCount: Int): Int =
        (maxConcurrentBase + extraPlayers(playerCount).toLong() * maxConcurrentPerExtraPlayer)
            .coerceAtMost(maxConcurrentHardCap.toLong()).toInt()

    fun summonCount(base: Int, playerCount: Int): Int =
        (base + extraPlayers(playerCount).toLong() / 2 * minionExtraPerTwoPlayers)
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}
