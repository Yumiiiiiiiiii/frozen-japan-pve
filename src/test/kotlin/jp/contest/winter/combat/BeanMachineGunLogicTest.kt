package jp.contest.winter.combat

import jp.contest.winter.api.EnemyType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.math.sqrt

class BeanMachineGunLogicTest {

    @Test
    fun `burst window extends cleanly fires every 2 ticks and stops on empty ammo`() {
        val tracker = BeanBurstTracker()
        val player = UUID.randomUUID()

        assertFalse(tracker.isActive(player))
        assertTrue(tracker.tick(2L).isEmpty())

        // 1クリック短押し（6tick延長）で 2tick ごとに 3 発発射
        tracker.trigger(player, extensionTicks = 6L)
        assertTrue(tracker.isActive(player))
        assertEquals(listOf(player), tracker.tick(2L))
        assertEquals(4L, tracker.remainingTicks(player))
        assertEquals(listOf(player), tracker.tick(2L))
        assertEquals(2L, tracker.remainingTicks(player))
        assertEquals(listOf(player), tracker.tick(2L))
        assertFalse(tracker.isActive(player))
        assertTrue(tracker.tick(2L).isEmpty())

        // バニラ右クリック長押し（4tick間隔）でもウィンドウ延長により途切れない
        tracker.trigger(player, extensionTicks = 6L)
        assertEquals(listOf(player), tracker.tick(2L)) // t=0 (rem 6->4)
        assertEquals(listOf(player), tracker.tick(2L)) // t=2 (rem 4->2)
        tracker.trigger(player, extensionTicks = 6L) // t=4 で再延長 (rem=6)
        assertEquals(listOf(player), tracker.tick(2L)) // t=4 (rem 6->4)
        assertEquals(listOf(player), tracker.tick(2L)) // t=6 (rem 4->2)
        assertEquals(listOf(player), tracker.tick(2L)) // t=8 (rem 2->0)
        assertFalse(tracker.isActive(player))

        // 弾切れ時の強制停止
        tracker.trigger(player, extensionTicks = 6L)
        tracker.stop(player)
        assertFalse(tracker.isActive(player))
        assertTrue(tracker.tick(2L).isEmpty())
    }

    @Test
    fun `damage calculation applies 1_5x oni bonus to snow oni and minions only`() {
        assertEquals(1.8, BeanMachineGunLogic.computeDamage(EnemyType.BANDIT), 1.0e-6)
        assertEquals(2.7, BeanMachineGunLogic.computeDamage(EnemyType.SNOW_ONI), 1.0e-6)
        assertEquals(2.7, BeanMachineGunLogic.computeDamage(EnemyType.ONI_MINION), 1.0e-6)
        assertEquals(0.0, BeanMachineGunLogic.computeDamage(null), 1.0e-6)

        assertFalse(BeanMachineGunLogic.isOniBonusTarget(EnemyType.BANDIT))
        assertTrue(BeanMachineGunLogic.isOniBonusTarget(EnemyType.SNOW_ONI))
        assertTrue(BeanMachineGunLogic.isOniBonusTarget(EnemyType.ONI_MINION))
        assertFalse(BeanMachineGunLogic.isOniBonusTarget(null))
    }

    @Test
    fun `friendly fire is disabled`() {
        assertTrue(BeanMachineGunLogic.canDamageTarget(EnemyType.BANDIT, isPlayer = false, isAllyNpc = false))
        assertTrue(BeanMachineGunLogic.canDamageTarget(EnemyType.SNOW_ONI, isPlayer = false, isAllyNpc = false))
        assertFalse(BeanMachineGunLogic.canDamageTarget(EnemyType.BANDIT, isPlayer = true, isAllyNpc = false))
        assertFalse(BeanMachineGunLogic.canDamageTarget(EnemyType.BANDIT, isPlayer = false, isAllyNpc = true))
        assertFalse(BeanMachineGunLogic.canDamageTarget(null, isPlayer = false, isAllyNpc = false))
        assertFalse(BeanMachineGunLogic.canDamageTarget(null, isPlayer = true, isAllyNpc = false))
    }

    @Test
    fun `spread produces normalized direction vectors and handles zero vector safely`() {
        val (nx, ny, nz) = BeanMachineGunLogic.applySpread(0.0, 0.0, 1.0, 2.5, 1.0, -1.0)
        val len = sqrt(nx * nx + ny * ny + nz * nz)
        assertEquals(1.0, len, 1.0e-6)
        assertTrue(nx != 0.0 && ny != 0.0)

        val (zx, zy, zz) = BeanMachineGunLogic.applySpread(0.0, 0.0, 0.0, 2.5, 0.5, -0.5)
        assertEquals(1.0, sqrt(zx * zx + zy * zy + zz * zz), 1.0e-6)
    }
}
