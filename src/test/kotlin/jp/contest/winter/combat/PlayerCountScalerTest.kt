package jp.contest.winter.combat

import org.bukkit.configuration.file.YamlConfiguration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PlayerCountScalerTest {
    @Test
    fun `参加者1人から10人までのウェーブと雪鬼の召喚を計算する`() {
        val scaler = PlayerCountScaler()
        val counts = listOf(1, 3, 5, 10)
        assertEquals(listOf(3, 6, 9, 17), counts.map { scaler.waveSize(3, it) })
        assertEquals(listOf(100L, 80L, 60L, 55L), counts.map { scaler.intervalTicks(100, it) })
        assertEquals(0.55, scaler.intervalMultiplier(10))
        assertEquals(listOf(10, 14, 18, 22), counts.map(scaler::concurrentLimit))
        assertEquals(listOf(1, 2, 3, 5), counts.map { scaler.summonCount(1, it) })
        assertEquals(5, scaler.waveSize(3, 2))
        assertEquals(10, scaler.concurrentLimit(0))
        assertEquals(3.25, EnemyProfile.BANDIT.defaults.hpMultiplier(scaler.extraPlayers(10)))
    }

    @Test
    fun `敵設定の再読込と同じパーサーで人数倍率を反映する`() {
        val yaml = YamlConfiguration()
        yaml.loadFromString(
            """
            spawning-scaling:
              wave-size-per-extra-player: 2.5
              spawn-interval-reduction-per-player: 0.3
              min-spawn-interval-multiplier: 0.4
              max-concurrent-base: 6
              max-concurrent-per-extra-player: 3
              max-concurrent-hard-cap: 9
              snow-oni-minion-extra-per-two-players: 2
            """.trimIndent()
        )
        val scaler = EnemySettings.parse(yaml).spawning
        assertEquals(8, scaler.waveSize(3, 3))
        assertEquals(40L, scaler.intervalTicks(100, 3))
        assertEquals(9, scaler.concurrentLimit(3))
        assertEquals(3, scaler.summonCount(1, 3))
    }
}
