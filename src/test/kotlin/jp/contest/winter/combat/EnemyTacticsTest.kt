package jp.contest.winter.combat

import com.google.gson.JsonParser
import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.setup.PointKind
import jp.contest.winter.setup.SpawnPoints
import org.bukkit.configuration.file.YamlConfiguration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.UUID

class EnemyTacticsTest {
    private fun point(x: Double, z: Double = 0.0) = AnchorPoint(x, 65.0, z)

    @Test
    fun routeSplitsLongDistancesAndOrdersForwardWaypoints() {
        val origin = point(0.0)
        val goal = point(60.0, 80.0)
        val intermediate = EnemyTactics.routeTarget(origin, goal)
        assertEquals(22.0, kotlin.math.hypot(intermediate.x, intermediate.z), 0.001)
        assertEquals(13.2, intermediate.x, 0.001)
        assertEquals(point(23.9), EnemyTactics.routeTarget(origin, point(23.9)))
        assertEquals(point(22.0), EnemyTactics.routeTarget(origin, point(24.0)))

        val first = point(12.0)
        val second = point(25.0)
        val third = point(38.0)
        val behind = point(-5.0)
        val anchors = listOf(third, behind, second, first)
        assertEquals(listOf(first, second, third), EnemyTactics.waypoints(origin, point(50.0), anchors, emptySet()))
        assertEquals(listOf(second, third), EnemyTactics.waypoints(first, point(50.0), anchors, setOf(first)))
        assertEquals(listOf(third), EnemyTactics.waypoints(second, point(50.0), anchors, setOf(first, second)))
    }

    @Test
    fun stagesOfStallRecoveryIgnoreStunAndResetOnProgress() {
        val stall = EnemyStall()
        val origin = point(0.0)
        assertNull(stall.sample(origin, moving = true))
        repeat(3) { assertNull(stall.sample(origin, moving = true)) }
        assertEquals(StallRecovery.JUMP, stall.sample(origin, moving = true))
        repeat(3) { assertNull(stall.sample(origin, moving = true)) }
        assertEquals(StallRecovery.DETOUR, stall.sample(origin, moving = true))
        repeat(5) { assertNull(stall.sample(origin, moving = true)) }
        assertEquals(StallRecovery.WARP, stall.sample(origin, moving = true))

        repeat(15) { assertNull(stall.sample(origin, moving = false)) }
        repeat(4) { assertNull(stall.sample(origin, moving = true)) }
        assertNull(stall.sample(point(0.45), moving = true))
        repeat(3) { assertNull(stall.sample(point(0.45), moving = true)) }
        assertEquals(StallRecovery.JUMP, stall.sample(point(0.45), moving = true))
    }

    @Test
    fun pursuitRequiresDiscoveryAndReturnsToMarchOnDistanceOrSightTimeout() {
        val pursuit = EnemyPursuit()
        val target = UUID.randomUUID()
        assertFalse(pursuit.acquire(target, 0, 18.01, visible = true))
        assertFalse(pursuit.acquire(target, 0, 10.0, visible = false))
        assertEquals("walk", pursuit.travel.animation)
        assertTrue(pursuit.acquire(target, 0, 18.0, visible = true))
        assertEquals(EnemyTravel.CHASING_PLAYER, pursuit.travel)
        assertEquals("run", pursuit.travel.animation)
        assertTrue(pursuit.retain(79, 24.0, visible = false))
        assertFalse(pursuit.retain(80, 24.0, visible = false))
        assertEquals(EnemyTravel.MARCHING, pursuit.travel)
        assertTrue(pursuit.acquire(target, 81, 23.0, visible = false, attacked = true))
        assertFalse(pursuit.retain(82, 24.01, visible = true))
        assertEquals("walk", pursuit.travel.animation)
    }

    @Test
    fun blowawayRecoversAndBossHasResistance() {
        val bandit = EnemyActionClock(boss = false)
        assertTrue(bandit.impact(0, blownAway = true))
        bandit.tick(39)
        assertEquals(EnemyActionState.BLOWN_AWAY, bandit.state)
        bandit.tick(40)
        assertEquals(EnemyActionState.RECOVERING, bandit.state)
        assertFalse(bandit.impact(41, blownAway = false))
        bandit.tick(75)
        assertEquals(EnemyActionState.RECOVERING, bandit.state)
        bandit.tick(76)
        assertEquals(EnemyActionState.NORMAL, bandit.state)

        val boss = EnemyActionClock(boss = true)
        assertTrue(boss.impact(0, blownAway = true))
        boss.tick(88)
        assertEquals(EnemyActionState.NORMAL, boss.state)
        assertFalse(boss.impact(239, blownAway = true))
        assertTrue(boss.impact(240, blownAway = true))
        boss.set(EnemyActionState.MOUTH_STUFFED_STUN)
        assertFalse(boss.impact(500, blownAway = true))
        assertFalse(boss.impact(500, blownAway = false))
    }

    @Test
    fun beanBarrageStaggersOnlyWithinWindow() {
        val bandit = EnemyActionClock(boss = false)
        repeat(9) { assertFalse(bandit.beanImpact(it * 2L)) }
        assertTrue(bandit.beanImpact(18))
        assertEquals(EnemyActionState.KNOCKBACK, bandit.state)
        bandit.tick(36)
        assertEquals(EnemyActionState.NORMAL, bandit.state)

        val boss = EnemyActionClock(boss = true)
        repeat(19) { assertFalse(boss.beanImpact(it * 2L)) }
        assertTrue(boss.beanImpact(38))
        boss.tick(64)
        assertEquals(EnemyActionState.NORMAL, boss.state)
        repeat(19) { assertFalse(boss.beanImpact(100L + it * 2)) }
        assertFalse(boss.beanImpact(150L))
    }

    @Test
    fun attackHitsOnceOnFrameAndKnockbackCancelsWindup() {
        val enemy = EnemyActionClock(boss = false)
        var hits = 0
        val hit = { hits++; Unit }
        enemy.attack(EnemyStrike.LIGHT, 100)
        enemy.tick(105, hit)
        assertEquals(0, hits)
        assertEquals(StrikePhase.WINDUP, enemy.strikePhase)
        enemy.tick(106, hit)
        enemy.tick(107, hit)
        assertEquals(1, hits)
        assertEquals(StrikePhase.RECOVERY, enemy.strikePhase)
        enemy.tick(112, hit)
        assertEquals(EnemyActionState.NORMAL, enemy.state)

        enemy.attack(EnemyStrike.HEAVY, 112)
        assertTrue(enemy.impact(120, blownAway = false))
        enemy.tick(123, hit)
        enemy.tick(132, hit)
        enemy.tick(138, hit)
        assertEquals(1, hits)
        assertEquals(EnemyActionState.NORMAL, enemy.state)
        assertFalse(enemy.impact(199, blownAway = false))
        assertTrue(enemy.impact(200, blownAway = false))
    }

    @Test
    fun `焼き餅の初撃は怯ませて耐性中の追撃はダメージを通し攻撃を維持する`() {
        val clock = EnemyActionClock(boss = false)
        var health = 30
        val hit = { health -= 5; health > 0 }
        assertTrue(clock.roastedHit(0, hit))
        assertEquals(EnemyActionState.KNOCKBACK, clock.state)
        assertEquals(80L, clock.flinchImmunityUntilTick)
        clock.tick(8)
        clock.attack(EnemyStrike.HEAVY, 10)
        assertFalse(clock.roastedHit(11, hit))
        assertFalse(clock.roastedHit(12, hit))
        assertEquals(15, health)
        assertEquals(EnemyActionState.ATTACKING, clock.state)
        var strikes = 0
        clock.tick(21) { strikes++ }
        assertEquals(1, strikes)
        clock.tick(30)
        assertTrue(clock.roastedHit(80, hit))
    }

    @Test
    fun `雪鬼の攻撃中と野盗の攻撃後半を守り切り札は怯み耐性を貫通する`() {
        val boss = EnemyActionClock(boss = true)
        boss.attack(EnemyStrike.LEFT, 0)
        assertFalse(boss.impact(1, blownAway = false))
        boss.tick(20)
        assertTrue(boss.impact(21, blownAway = false))
        assertEquals(161L, boss.flinchImmunityUntilTick)
        assertTrue(boss.shockwave(22))
        assertEquals(EnemyActionState.BLOWN_AWAY, boss.state)
        boss.tick(110)
        boss.set(EnemyActionState.MOUTH_OPEN)
        assertTrue(boss.resistsFlinch(111))
        boss.stuffMouth()
        assertEquals(EnemyActionState.MOUTH_STUFFED_STUN, boss.state)

        val bandit = EnemyActionClock(boss = false)
        bandit.attack(EnemyStrike.LIGHT, 0)
        assertFalse(bandit.impact(6, blownAway = false))
        var strikes = 0
        bandit.tick(6) { strikes++ }
        assertEquals(1, strikes)
    }

    @Test
    fun strikeTimingsMatchModelHitMarkers() {
        val spec = File("docs/models/model_spec.json").reader(Charsets.UTF_8).use {
            JsonParser.parseReader(it).asJsonObject.getAsJsonArray("models")
        }
        for (model in spec.map { it.asJsonObject }) {
            val strikes = when (model["id"].asString) {
                "winter_bandit", "winter_bandit_food", "winter_bandit_firewood" ->
                    listOf(EnemyStrike.LIGHT, EnemyStrike.HEAVY)
                "yukioni" -> listOf(EnemyStrike.LEFT, EnemyStrike.RIGHT, EnemyStrike.SWEEP, EnemyStrike.STOMP)
                else -> continue
            }
            val animations = model.getAsJsonArray("animations").associateBy { it.asJsonObject["name"].asString }
            for (strike in strikes) {
                val animation = animations.getValue(strike.animation).asJsonObject
                assertEquals(animation["ticks"].asLong, strike.modelDuration)
                assertEquals(animation["markers"].asJsonObject["hit"].asJsonObject["ticks"].asLong, strike.modelHitTick)
                assertTrue(strike.duration < strike.modelDuration)
                assertTrue(strike.hitTick < strike.modelHitTick)
                assertTrue(strike.animationSpeed > 1.0f)
            }
        }
    }

    @Test
    fun waypointsSurviveSaveAndLoadWithoutSpawnSection() {
        val config = YamlConfiguration()
        config.set("enemy-waypoints", listOf(mapOf("x" to 1.5, "y" to 65.0, "z" to 7.5)))
        val points = SpawnPoints.read(config)
        assertEquals(listOf(point(1.5, 7.5)), points.waypoints)
        val empty = points.replace(PointKind.ENEMY_WAYPOINT, emptyList())
        empty.save(config)
        assertTrue(SpawnPoints.read(config).waypoints.isEmpty())
        points.save(config)
        assertEquals(points, SpawnPoints.read(config))
    }
}
