package jp.contest.winter.temp

import jp.contest.winter.api.ItemId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class FoodWarmthTest {
    @Test
    fun `強い耐寒を上書きせず失効後に残っている弱い耐寒へ戻す`() {
        val buffs = FoodWarmth()
        buffs.add(0, 16.0, 10, ItemId.YOSENABE)
        buffs.add(100, 7.0, 30, ItemId.NANAKUSA_GAYU)
        assertEquals(WarmthBuff(16.0, 1L, ItemId.YOSENABE), buffs.strongest(199))
        assertEquals(WarmthBuff(7.0, 500L, ItemId.NANAKUSA_GAYU), buffs.strongest(200))
        assertNull(buffs.strongest(700))
    }

    @Test
    fun `同じ強さは短くならず加算されない`() {
        val buffs = FoodWarmth()
        buffs.add(0, 8.0, 30, ItemId.OMAMORI)
        buffs.add(10, 8.0, 2, null)
        buffs.add(20, Double.POSITIVE_INFINITY, 2, null)
        assertEquals(WarmthBuff(8.0, 570L, ItemId.OMAMORI), buffs.strongest(30))
        buffs.add(40, 8.0, 30, ItemId.OMAMORI)
        assertEquals(WarmthBuff(8.0, 30L, ItemId.OMAMORI), buffs.strongest(610))
        assertNull(buffs.strongest(640))
    }
}
