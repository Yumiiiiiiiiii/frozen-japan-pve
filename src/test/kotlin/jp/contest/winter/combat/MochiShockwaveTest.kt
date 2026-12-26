package jp.contest.winter.combat

import org.bukkit.util.BoundingBox
import org.bukkit.util.Vector
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class MochiShockwaveTest {
    @Test
    fun `選択中を優先して全種類から残弾を探す`() {
        val stock = mutableMapOf(MochiAmmoType.FRESH to 1, MochiAmmoType.ROASTED to 1, MochiAmmoType.ZUNDA to 1)
        for (ammo in MochiAmmoType.entries) {
            assertEquals(ammo, MochiShockwave.selectAmmo(ammo) { stock.getValue(it) })
        }
        stock[MochiAmmoType.ROASTED] = 0
        assertEquals(MochiAmmoType.FRESH, MochiShockwave.selectAmmo(MochiAmmoType.ROASTED) { stock.getValue(it) })
        stock[MochiAmmoType.FRESH] = 0
        assertEquals(MochiAmmoType.ZUNDA, MochiShockwave.selectAmmo(MochiAmmoType.ROASTED) { stock.getValue(it) })
        stock[MochiAmmoType.ZUNDA] = 0
        assertNull(MochiShockwave.selectAmmo(MochiAmmoType.ROASTED) { stock.getValue(it) })
    }

    @Test
    fun `使用した餅の種類で効果と雪鬼に与える速度が変わる`() {
        val fresh = MochiShockwave.forAmmo(MochiAmmoType.FRESH)
        val roasted = MochiShockwave.forAmmo(MochiAmmoType.ROASTED)
        val zunda = MochiShockwave.forAmmo(MochiAmmoType.ZUNDA)
        assertEquals(40, fresh.landingSlowTicks)
        assertEquals(6.0, roasted.fireDamage)
        assertEquals(60, zunda.zundaTicks)
        assertEquals(0, roasted.landingSlowTicks)
        assertEquals(0.0, zunda.fireDamage)
        assertEquals(0, fresh.zundaTicks)
        val forward = Vector(0.0, 0.0, 1.0)
        assertEquals(Vector(0.0, 0.68, 2.2), roasted.velocity(forward))
        assertEquals(roasted.velocity(forward), zunda.velocity(forward))
        assertEquals(2.53, fresh.velocity(forward).z, 1e-6)
        assertEquals(0.782, fresh.velocity(forward).y, 1e-6)
    }

    @Test
    fun `巨体の端が射程や扇の境界に重なれば当たる`() {
        val eye = Vector(0.0, 1.6, 0.0)
        val forward = Vector(0.0, 0.0, 1.0)
        assertTrue(MochiShockwave.intersects(eye, forward, BoundingBox(-1.0, 0.0, 6.1, 1.0, 5.0, 8.1)))
        assertTrue(MochiShockwave.intersects(eye, forward, BoundingBox(2.7, 0.0, 1.0, 4.0, 5.0, 2.5)))
        assertFalse(MochiShockwave.intersects(eye, forward, BoundingBox(3.1, 0.0, 1.0, 4.0, 5.0, 2.5)))
        assertFalse(MochiShockwave.intersects(eye, forward, BoundingBox(-1.0, 0.0, -4.0, 1.0, 5.0, -2.0)))
    }

    @Test
    fun `雪鬼のアニメ再生待ちでも16tickの吹き飛ばしを適用する`() {
        val clock = EnemyActionClock(boss = true)
        assertTrue(clock.shockwave(0))
        clock.tick(88)
        clock.attack(EnemyStrike.LEFT, 110)
        assertFalse(clock.shockwave(120))
        assertEquals(EnemyActionState.KNOCKBACK, clock.state)
        clock.tick(135)
        assertEquals(EnemyActionState.KNOCKBACK, clock.state)
        clock.tick(136)
        assertEquals(EnemyActionState.NORMAL, clock.state)
        assertTrue(clock.shockwave(240))
    }
}
