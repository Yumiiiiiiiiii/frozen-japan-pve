package jp.contest.winter.combat

import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.BlockPos
import jp.contest.winter.api.EnemyType
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.display.bettermodel.ModelConfigLoader
import jp.contest.winter.world.HearthRegion
import org.bukkit.Material
import org.bukkit.configuration.file.YamlConfiguration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.UUID

class BearBehaviorTest {
    private val player = UUID(1, 2)
    private val tuning = BearTuning()
    private val stats = EnemyProfile.WINTER_BEAR.defaults

    private fun chasing() = BearBehavior(tuning).apply {
        notice(player, 0, 10.0, true)
        tick(29)
        tick(73)
        assertEquals(BearAction.RUN, action)
    }

    @Test
    fun `冬熊は登録済みの柵も壊さずこたつに寄らず豆の鬼特効を受けない`() {
        val type = EnemyType.WINTER_BEAR
        assertFalse(type.isBoss)
        assertFalse(KotatsuTrapLogic.isAttractableEnemy(type))
        assertFalse(BeanMachineGunLogic.isOniBonusTarget(type))
        assertEquals(70.0, EnemyProfile.resolve(type, null).defaults.maxHp)
        assertFalse(EnemyBlockBreakRules.canEnemyBreakBlock(
            type, BlockPos(20, 65, 20), Material.OAK_PLANKS, false, 65,
            HearthRegion.defaultFromCenter(AnchorPoint(0.5, 65.0, 0.5)), emptyList(), null,
            isPreRegisteredBarricade = true
        ))
    }

    @Test
    fun `視線と距離で発見し咆哮中だけ口が開く`() {
        val bear = BearBehavior(tuning)
        assertFalse(bear.notice(player, 0, 14.1, true))
        assertFalse(bear.notice(player, 0, 8.0, false))
        assertTrue(bear.notice(player, 0, 14.0, true))
        bear.tick(28)
        assertEquals(BearAction.STAND_UP, bear.action)
        bear.tick(29)
        assertEquals(BearAction.ROAR, bear.action)
        assertFalse(bear.mouthOpen(42))
        assertTrue(bear.mouthOpen(43))
        assertTrue(bear.mouthOpen(64))
        assertFalse(bear.mouthOpen(65))
        bear.react(BearAction.MOCHI_MOUTH_HIT, 64)
        assertFalse(bear.mouthOpen(64))
        bear.tick(129)
        assertEquals(BearAction.MOCHI_MOUTH_HIT, bear.action)
        bear.tick(130)
        assertEquals(BearAction.RUN, bear.action)
        val distant = BearBehavior(tuning)
        assertTrue(distant.notice(player, 0, 70.0, false, attacked = true))
        assertEquals(BearAction.STAND_UP, distant.action)
    }

    @Test
    fun `左右と両手は攻撃ごとの判定時刻に一度だけ届き背後と射程外には当たらない`() {
        val bear = chasing()
        bear.attack(74, 2.0, false)
        assertEquals(BearAction.RUN, bear.action)
        for ((move, hit) in listOf(BearAction.ATTACK_LEFT to 12L, BearAction.ATTACK_RIGHT to 12L, BearAction.ATTACK_BOTH to 25L)) {
            val start = bear.started + 2
            bear.attack(start, 2.0, true)
            assertEquals(move, bear.action)
            assertNull(bear.tick(start + hit - 1))
            assertEquals(move, bear.tick(start + hit))
            assertFalse(bear.lands(2.0, -1.0))
            assertFalse(bear.lands(4.0, 1.0))
            assertTrue(bear.lands(2.0, 1.0))
            assertEquals(move == BearAction.ATTACK_BOTH, bear.lands(3.4, 0.2))
            assertNull(bear.tick(start + hit + 1))
            bear.tick(start + move.ticks)
        }
    }

    @Test
    fun `追跡は歩きより速くダッシュより遅く帰巣と巡回は別の速度になる`() {
        assertTrue((43.0 * stats.runSpeed * stats.runSpeed) > 4.3 && (43.0 * stats.runSpeed * stats.runSpeed) < 5.6)
        assertEquals(5.0, (43.0 * stats.runSpeed * stats.runSpeed), 1e-8)
        assertEquals(2.0, tuning.returnSpeed)
        assertEquals(0.67, (43.0 * stats.walkSpeed * stats.walkSpeed), 1e-8)
        assertEquals(9.0, tuning.chargeSpeed)
        for ((attribute, speed) in listOf(
            tuning.movementSpeed(stats, true) to 5.0,
            tuning.movementSpeed(stats, false, returning = true) to 2.0,
            tuning.movementSpeed(stats, false) to 0.67
        )) assertEquals(speed, 43.0 * attribute * attribute, 1.0e-8)
    }

    @Test
    fun `移動だけを基準速度に合わせて再生し構えと攻撃の尺は変えない`() {
        assertEquals(1.0f, tuning.animationSpeed(BearAction.WALK, false, stats))
        assertEquals(2.2f, tuning.animationSpeed(BearAction.WALK, true, stats))
        assertEquals((5.0 / 3.72).toFloat(), tuning.animationSpeed(BearAction.RUN, false, stats))
        assertEquals((9.0 / 4.63).toFloat(), tuning.animationSpeed(BearAction.CHARGE_LOOP, false, stats))
        val fast = stats.copy(runSpeed = kotlin.math.sqrt(12.0 / 43.0))
        val custom = tuning.copy(chargeSpeed = 0.1, returnSpeed = 1.005)
        assertEquals(2.5f, custom.animationSpeed(BearAction.RUN, false, fast))
        assertEquals(0.5f, custom.animationSpeed(BearAction.CHARGE_LOOP, false, stats))
        assertEquals(1.5f, custom.animationSpeed(BearAction.WALK, true, stats))
        for (action in BearAction.entries) {
            if (action !in setOf(BearAction.WALK, BearAction.RUN, BearAction.CHARGE_LOOP)) {
                assertEquals(1.0f, tuning.animationSpeed(action, false, stats))
            }
        }
    }

    @Test
    fun `突進は2tickごとに通常地面でも空中でも同じ距離を進み最後は16ブロックで止まる`() {
        val bear = chasing()
        bear.attack(80, 8.0, true)
        bear.tick(102)
        val charge = bear.charge
        assertEquals(36L, tuning.chargeTicks)
        repeat(17) { i ->
            assertEquals(0.9, charge.step, 1.0e-8)
            assertEquals(charge.step, charge.impulse(true) * 1.546, 1.0e-8)
            assertEquals(charge.step, charge.impulse(false) * 1.91, 1.0e-8)
            charge.record(charge.step)
            bear.tick(104L + 2 * i)
            assertEquals(BearAction.CHARGE_LOOP, bear.action)
        }
        assertEquals(0.7, charge.step, 1.0e-8)
        charge.record(charge.step)
        bear.tick(138)
        assertTrue(charge.finished)
        assertEquals(BearAction.CHARGE_END, bear.action)
        val fast = BearCharge(12.0)
        repeat(13) { fast.record(fast.step) }
        assertEquals(0.4, fast.step, 1.0e-8)
        fast.record(fast.step)
        assertTrue(fast.finished)
    }

    @Test
    fun `突進は両端で圏外でも線分に触れれば当たり横に避ければ当たらない`() {
        val bear = chasing()
        bear.attack(80, 8.0, true)
        bear.tick(102)
        val from = AnchorPoint(0.0, 65.0, 0.0)
        val to = from.copy(x = bear.charge.step)
        val edge = from.copy(x = 0.45, z = 1.58)
        val charge = bear.charge
        assertTrue(charge.distance(from, from, edge) > tuning.chargeRadius)
        assertTrue(charge.distance(to, to, edge) > tuning.chargeRadius)
        assertFalse(bear.chargeHit(player, charge.distance(from, to, edge.copy(z = 1.61))))
        assertFalse(bear.chargeHit(player, charge.distance(from, to, from.copy(x = 2.6))))
        assertTrue(bear.chargeHit(player, charge.distance(from, to, edge)))
        assertFalse(bear.chargeHit(player, charge.distance(from, to, edge)))
        assertEquals(0.0, charge.distance(from, to.copy(z = 0.9), from.copy(x = 0.45, z = 0.45)), 1.0e-8)
    }

    @Test
    fun `突進の前進量が二回連続で一歩の四分の一を下回ると転倒する`() {
        val bear = chasing()
        bear.attack(80, 8.0, true)
        bear.tick(102)
        for ((i, progress) in listOf(0.2, 0.3, 0.2, 0.0).withIndex()) {
            bear.charge.record(progress)
            bear.tick(104L + 2 * i)
            assertEquals(if (i == 3) BearAction.STUMBLE else BearAction.CHARGE_LOOP, bear.action)
        }
    }

    @Test
    fun `突進は22tickで発進し各人一度だけ命中して壁で転ぶ`() {
        val bear = chasing()
        bear.attack(74, 14.1, true)
        bear.attack(75, 5.9, true)
        assertEquals(BearAction.RUN, bear.action)
        bear.attack(76, 6.0, true)
        bear.tick(97)
        assertEquals(BearAction.CHARGE_START, bear.action)
        assertFalse(bear.chargeHit(player, 1.0))
        bear.tick(98)
        assertFalse(bear.chargeHit(player, 2.0))
        assertTrue(bear.chargeHit(player, 1.0))
        assertFalse(bear.chargeHit(player, 1.0))
        assertTrue(bear.chargeHit(UUID(1, 3), 1.0))
        bear.wall(100)
        assertFalse(bear.chargeHit(UUID(1, 4), 1.0))
        bear.tick(131)
        assertEquals(BearAction.STUMBLE, bear.action)
        bear.tick(132)
        bear.attack(133, 10.0, true)
        assertEquals(BearAction.RUN, bear.action)
        bear.attack(236, 14.0, true)
        bear.tick(258)
        assertTrue(bear.chargeHit(player, 1.0))
        bear.tick(292)
        assertEquals(BearAction.CHARGE_LOOP, bear.action)
        bear.tick(294)
        assertEquals(BearAction.CHARGE_END, bear.action)
    }

    @Test
    fun `縄張り外に留まると帰宅し到着まで再発見しない`() {
        val bear = chasing()
        bear.leash(80, false, 14.0, false)
        bear.leash(135, true, 32.0, false)
        bear.leash(140, true, 32.1, false)
        bear.leash(199, false, 10.0, false)
        assertEquals(player, bear.target)
        bear.leash(200, false, 10.0, false)
        assertTrue(bear.returning)
        assertNull(bear.target)
        assertEquals(BearAction.WALK, bear.action)
        assertFalse(bear.notice(player, 201, 8.0, true))
        bear.leash(205, false, 0.0, true)
        assertTrue(bear.notice(player, 206, 8.0, true))
        assertEquals(BearAction.STAND_UP, bear.action)
    }

    @Test
    fun `縄張り外と帰巣中の攻撃は受け付けず帰着時だけ回復できる`() {
        val bear = chasing()
        assertFalse(bear.canEngage(inMountain = false, fromHome = 4.0))
        assertFalse(bear.canEngage(inMountain = true, fromHome = 32.01))
        assertTrue(bear.canEngage(inMountain = true, fromHome = 32.0))
        assertFalse(bear.leash(80, false, 4.0, false))
        assertFalse(bear.leash(140, false, 4.0, false))
        assertFalse(bear.canEngage(inMountain = true, fromHome = 4.0))
        assertFalse(bear.notice(player, 141, 4.0, visible = false, attacked = true))
        assertTrue(bear.leash(150, false, 4.0, true))
        assertFalse(bear.leash(151, false, 4.0, true))
        assertTrue(bear.canEngage(inMountain = true, fromHome = 4.0))
    }

    @Test
    fun `餅や豆を連射しても硬直が延長されず解除後に両手攻撃まで進む`() {
        val bear = chasing()
        bear.attack(76, 2.0, true)
        bear.tick(101)
        bear.attack(102, 2.0, true)
        bear.tick(127)
        bear.react(BearAction.MOCHI_NOSE, 130)
        for (now in 132L..192L step 2) {
            bear.react(BearAction.ZUNDA_STUCK, now)
            bear.react(BearAction.MOCHI_HOT, now)
            assertFalse(bear.canTakeImpact(false, now))
            assertEquals(130L, bear.started)
        }
        bear.tick(194)
        assertEquals(BearAction.RUN, bear.action)
        bear.react(BearAction.HURT, 195)
        bear.attack(196, 2.0, true)
        bear.react(BearAction.MOCHI_STUCK, 197)
        assertEquals(BearAction.ATTACK_BOTH, bear.tick(221))
        assertFalse(bear.canTakeImpact(true, 238))
        assertTrue(bear.canTakeImpact(true, 239))
    }

    @Test
    fun `共有フックが遅れても通知済みの攻撃で当たり判定を評価できる`() {
        val bear = chasing()
        bear.attack(80, 2.0, true)
        val strike = requireNotNull(bear.tick(108))
        assertEquals(BearAction.RUN, bear.action)
        assertTrue(bear.lands(2.0, 1.0, strike))
        assertNull(bear.tick(110))
    }

    @Test
    fun `冬熊の口ボーンがある場合は頭の高さだけでクリティカルにならない`() {
        assertFalse(CombatLogic.allowsMouthHeightFallback(EnemyType.WINTER_BEAR, hasMouthBone = true))
        assertTrue(CombatLogic.allowsMouthHeightFallback(EnemyType.WINTER_BEAR, hasMouthBone = false))
        assertTrue(CombatLogic.allowsMouthHeightFallback(EnemyType.BANDIT, hasMouthBone = true))
    }

    @Test
    fun `石鉈で12tickごとに交互に殴られても追跡を再開して反撃できる`() {
        val bear = chasing()
        val other = UUID(1, 3)
        var hitAt: Long? = null
        for (now in 80L..120L) {
            if (now % 2L == 0L && bear.tick(now) == BearAction.ATTACK_LEFT) hitAt = now
            if ((now - 80) % 12L == 0L) {
                val attacker = if ((now - 80) % 24L == 0L) player else other
                bear.notice(attacker, now, 2.5, visible = false, attacked = true)
                bear.react(BearAction.HURT, now)
                assertEquals(attacker, bear.target)
                if (now == 80L) assertEquals(BearAction.HURT, bear.action)
                if (now == 92L) assertEquals(BearAction.RUN, bear.action)
            }
            if (now % 5L == 0L) bear.attack(now, 2.5, visible = true, evenMarkerReady = now % 2L == 0L)
            if (now == 100L) assertEquals(BearAction.ATTACK_LEFT, bear.action)
        }
        assertEquals(112L, hitAt)
    }

    @Test
    fun `ひるみは開始から60tick以内の被弾で延長されず解除後は再びひるむ`() {
        val bear = chasing()
        bear.react(BearAction.HURT, 80)
        bear.tick(92)
        for (now in 92L..140L step 12) {
            bear.react(BearAction.HURT, now)
            assertEquals(BearAction.RUN, bear.action)
        }
        bear.react(BearAction.HURT, 141)
        assertEquals(BearAction.HURT, bear.action)
        assertEquals(141L, bear.started)
    }

    @Test
    fun `ひるみ制限中でも警戒と強い攻撃の反応は妨げない`() {
        val bear = BearBehavior(tuning)
        bear.react(BearAction.HURT, 0)
        bear.tick(12)
        bear.notice(player, 13, 40.0, visible = false, attacked = true)
        bear.react(BearAction.HURT, 13)
        assertEquals(player, bear.target)
        assertEquals(BearAction.STAND_UP, bear.action)
        bear.react(BearAction.KNOCKBACK, 14)
        assertEquals(BearAction.KNOCKBACK, bear.action)
        bear.react(BearAction.BLOWN_AWAY, 15)
        assertEquals(BearAction.BLOWN_AWAY, bear.action)
        bear.tick(15 + BearAction.BLOWN_AWAY.ticks)
        bear.react(BearAction.KNOCKBACK, 16 + BearAction.BLOWN_AWAY.ticks)
        assertEquals(false, bear.action.displaced)
    }

    @Test
    fun `ひるみ間隔は0から600の整数を受け付け不正な値は警告して60に戻す`() {
        val key = "winter-bear.hurt-cooldown-ticks"
        val yaml = YamlConfiguration()
        assertEquals(60L, CombatTuning.fromYaml(yaml) { error(it) }.bear.hurtCooldownTicks)
        for (value in listOf(0, 35, 600)) {
            yaml.set(key, value)
            val config = CombatTuning.fromYaml(yaml) { error(it) }.bear
            assertEquals(value.toLong(), config.hurtCooldownTicks)
            val bear = BearBehavior(config)
            bear.react(BearAction.HURT, 0)
            bear.tick(12)
            bear.react(BearAction.HURT, 12)
            assertEquals(if (value == 0) BearAction.HURT else BearAction.IDLE, bear.action)
        }
        for (value in listOf(-1, 601, 1.5, "60", false)) {
            yaml.set(key, value)
            val warnings = mutableListOf<String>()
            val config = CombatTuning.fromYaml(yaml) { warnings.add(it) }.bear
            assertEquals(60L, config.hurtCooldownTicks)
            assertTrue(warnings.single().contains(key))
        }
    }

    @Test
    fun `餅で攻撃を中断し撃退後は報酬の再確定も復帰もしない`() {
        val bear = chasing()
        bear.attack(80, 2.0, true)
        bear.react(BearAction.MOCHI_STUCK, 84)
        assertNull(bear.tick(92))
        assertEquals(BearAction.MOCHI_STUCK, bear.action)
        assertTrue(bear.defeat(100))
        assertFalse(bear.defeat(101))
        bear.react(BearAction.HURT, 102)
        bear.tick(188)
        assertFalse(bear.notice(player, 200, 1.0, true, true))
        assertEquals(BearAction.DEFEAT, bear.action)
        assertEquals(88L, bear.action.ticks)
        assertEquals(100L, bear.started)
    }

    @Test
    fun `出現は開始20秒後からで人数上限と討伐後90秒を守る`() {
        val rules = BearSpawnRules()
        fun check(now: Long, count: Int = 0, stage: SeasonStage = SeasonStage.SHIWASU) =
            rules.check(tuning, stage, now, now, count)
        assertFalse(check(399))
        assertFalse(check(400, 2))
        assertFalse(check(400, stage = SeasonStage.SETSUBUN))
        assertTrue(check(400, 1))
        assertFalse(check(401))
        rules.killed(410, tuning)
        assertFalse(check(2209))
        assertTrue(check(2210, stage = SeasonStage.SHOGATSU))
        assertFalse(rules.inRange(tuning, 17.99, 40.0))
        assertTrue(rules.inRange(tuning, 18.0, 70.0))
        assertFalse(rules.inRange(tuning, 25.0, 70.01))
        assertFalse(rules.inRange(tuning, 25.0, Double.POSITIVE_INFINITY))
    }

    @Test
    fun `旧設定と配布設定の既定値が一致し不正な値だけを警告する`() {
        assertEquals(tuning, CombatTuning.fromYaml(YamlConfiguration()).bear)
        val shipped = YamlConfiguration.loadConfiguration(File("src/main/resources/config/combat.yml"))
        assertEquals(tuning, CombatTuning.fromYaml(shipped) { error(it) }.bear)
        val warnings = mutableListOf<String>()
        val yaml = YamlConfiguration().apply {
            set("winter-bear.stages", listOf("SHOGATSU", "unknown", "RISSHUN"))
            set("winter-bear.hp", -1)
            set("winter-bear.max-concurrent", 4)
            set("winter-bear.run-speed", Double.NaN)
            set("winter-bear.return-speed", "invalid")
            set("winter-bear.charge-min", 20)
            set("winter-bear.swipe-damage", 7.5)
            set("winter-bear.both-damage", 10.5)
            set("winter-bear.unknown", true)
        }
        val result = CombatTuning.fromYaml(yaml) { warnings.add(it) }.bear
        assertEquals(tuning.copy(stages = setOf(SeasonStage.SHOGATSU), bothDamage = 10.5), result)
        assertEquals(9, warnings.size)
        assertTrue(warnings.any { "winter-bear.swipe-damage" in it })
        val legacy = YamlConfiguration().apply {
            set("winter-bear.run-speed", 3.72)
            set("winter-bear.charge-speed", 4.63)
            set("winter-bear.charge-ticks", 64)
        }
        assertEquals(tuning.copy(chargeSpeed = 4.63, chargeTicks = 64),
            CombatTuning.fromYaml(legacy) { assertTrue("winter-bear.run-speed" in it) }.bear)
        legacy.set("winter-bear.run-speed", null)
        legacy.set("winter-bear.return-speed", 1.5)
        assertEquals(1.5, CombatTuning.fromYaml(legacy) { error(it) }.bear.returnSpeed)
    }

    @Test
    fun `旧モデル設定でも専用の動作を解決できる`() {
        val yaml = YamlConfiguration.loadConfiguration(File("src/main/resources/config/models.yml"))
        yaml.set("enemy-bindings.WINTER_BEAR", null)
        for (key in listOf("attack_left", "stumble", "search_food", "zunda_stuck")) {
            yaml.set("enemies.winter_bear.animations.$key", null)
        }
        val model = requireNotNull(ModelConfigLoader.loadFromYaml(yaml).resolveEnemyBinding(EnemyType.WINTER_BEAR))
        for (move in BearAction.entries) assertEquals(move.clip, model.animation(move.clip))
    }
}
