package jp.contest.winter.combat

import jp.contest.winter.api.BossHud
import jp.contest.winter.api.EnemyType
import jp.contest.winter.api.HealthText
import jp.contest.winter.ui.hud.BossPlate
import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EnemyHealthDisplayTest {
    @Test
    fun `a living enemy never shows zero`() {
        assertEquals(1, HealthText.current(0.2, 180.0))
        assertEquals("0.1%", HealthText.percent(0.02, 180.0))
        assertEquals("99.9%", HealthText.percent(179.99, 180.0))
        assertEquals("100.0%", HealthText.percent(180.0, 180.0))
        assertEquals("0.0%", HealthText.percent(0.0, 180.0))
    }

    @Test
    fun `broken values stay inside the gauge`() {
        assertEquals(0f, HealthText.ratio(Double.NaN, 180.0))
        assertEquals(0f, HealthText.ratio(10.0, 0.0))
        assertEquals(1f, HealthText.ratio(500.0, 180.0))
        assertEquals(0f, HealthText.ratio(-5.0, 180.0))
        assertEquals(1, HealthText.max(Double.POSITIVE_INFINITY))
    }

    @Test
    fun `large numbers are grouped`() {
        assertEquals("8,450 / 10,000 HP", BossPlate.healthLabel(BossHud(8449.5, 10000.0)))
        assertTrue(EnemyNameplates.formatMiniMessage(EnemyType.SNOW_ONI, 8450.0, 10000.0).contains("8,450 / 10,000"))
    }

    @Test
    fun `winter bear shows its name above a five cell gauge and rounded health`() {
        val type = EnemyType.WINTER_BEAR
        assertEquals("冬熊", EnemyNameplates.name(type))
        val text = MiniMessage.miniMessage().deserialize(EnemyNameplates.formatMiniMessage(type, 34.5, 70.0))
        val plain = PlainTextComponentSerializer.plainText().serialize(text)
        assertEquals("冬熊\n■■■■■ 35/70", plain)
        assertEquals(plain.lines().size, EnemyNameplates.style(type).lines)
    }

    @Test
    fun `winter bear nameplate clears the ears during stand up and roar`() {
        val height = requireNotNull(EnemyNameplates.modelHeight("winter_bear"))
        assertEquals(3.6, height)
    }

    @Test
    fun `gauge colour follows the remaining health`() {
        assertEquals(BossBar.Color.BLUE, BossPlate.color(1f))
        assertEquals(BossBar.Color.GREEN, BossPlate.color(0.75f))
        assertEquals(BossBar.Color.YELLOW, BossPlate.color(0.5f))
        assertEquals(BossBar.Color.RED, BossPlate.color(0.25f))
    }

    @Test
    fun `boss bar and nameplate read the same numbers`() {
        val plain = PlainTextComponentSerializer.plainText().serialize(BossPlate.name(BossHud(45.0, 180.0)))
        assertTrue("45/180HP" in plain.replace(Regex("[^0-9A-Z/]"), ""), plain)
        assertTrue("45 / 180" in EnemyNameplates.formatMiniMessage(EnemyType.SNOW_ONI, 45.0, 180.0).replace(Regex("<[^>]+>"), ""))
    }
}
