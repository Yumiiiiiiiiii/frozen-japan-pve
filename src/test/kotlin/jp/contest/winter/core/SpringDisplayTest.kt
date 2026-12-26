package jp.contest.winter.core

import jp.contest.winter.api.BlockPos
import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.world.HearthBlockTemplate
import jp.contest.winter.world.HearthRegion
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SpringDisplayTest {
    @Test fun `立春クリアだけが掃除後に常設設備を一度表示しチャンクを維持する`() {
        for (stage in SeasonStage.entries) for (phase in GamePhase.entries) {
            val calls = mutableListOf<String>()
            finishSessionScene(phase, stage, { calls.add("掃除") }, { calls.add("表示") }, { calls.add("解放") })
            val expected = if (stage == SeasonStage.RISSHUN && phase == GamePhase.CLEAR) "表示" else "解放"
            assertEquals(listOf("掃除", expected), calls, "$phase/$stage")
        }
    }

    @Test fun `停止と再戦で立春表示を終了する`() {
        assertTrue(springDisplay(GamePhase.CLEAR, SeasonStage.RISSHUN))
        assertFalse(springDisplay(GamePhase.LOBBY, SeasonStage.SHIWASU))
        assertFalse(springDisplay(GamePhase.ACTIVE, SeasonStage.SHIWASU))
        assertFalse(springDisplay(GamePhase.TRANSITIONING, SeasonStage.RISSHUN))
    }

    @Test fun `最終レベルのテンプレートを春の座標に底面中央揃えで表示し空気は除く`() {
        val region = HearthRegion(3000, 72, -5, 3004, 75, -1)
        val stone = "minecraft:stone"
        val template = HearthBlockTemplate(4, 3, 2, 3, mapOf("0,0,0" to "minecraft:air", "2,1,2" to stone))
        assertEquals(listOf(BlockPos(3003, 73, -2) to stone), template.displayParts(region))
        assertEquals(4, template.level)
        val large = HearthBlockTemplate(4, 17, 1, 17, (0..256).associate { "${it%17},0,${it/17}" to stone })
        assertTrue(large.displayParts(region).isEmpty())
    }
}
