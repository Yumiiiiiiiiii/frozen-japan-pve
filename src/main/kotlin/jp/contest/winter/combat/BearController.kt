package jp.contest.winter.combat

import jp.contest.winter.api.ZoneId
import jp.contest.winter.api.MapAnchorsConfig
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.attribute.Attribute
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import org.bukkit.entity.PolarBear
import org.bukkit.util.Vector
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.random.Random

internal fun MapAnchorsConfig.bearTerritory(point: Location, zone: ZoneId?) =
    zone != ZoneId.CAVE && zones[ZoneId.MOUNTAIN]?.contains(point) == true &&
        zones[ZoneId.BASE_TOWN]?.contains(point) != true

/** 経路探索は通常敵と同じ予算で行い、突進中だけ直進させる。 */
internal class BearController(
    private val mob: Mob,
    private val home: Location,
    private val tuning: BearTuning,
    private val stats: () -> EnemyStats,
    private val navigation: EnemyNavigation,
    private val territory: (Location) -> Boolean,
    private val defender: (Player) -> Boolean,
    private val animate: (String, Float) -> Unit,
    private val alert: (Boolean) -> Unit,
    private val damage: (Player, Double) -> Unit
) {
    val brain = BearBehavior(tuning)
    private var facing = Vector(0.0, 0.0, 1.0)
    private var lockedTarget: UUID? = null
    private var destination: Location? = null
    private var played: BearAction? = null
    private var playedAt = -1L
    private var lastHook = -1L
    private var open = false
    private var nextSnow = 0L
    private var nextFootstep = 0L
    private var inZunda = false
    private var lastChargePoint: Location? = null
    private val snowDust by lazy { Material.SNOW_BLOCK.createBlockData() }

    fun canEngage(player: Player): Boolean {
        if (!defender(player)) return false
        val location = player.location
        return brain.canEngage(territory(location), location.distance(home))
    }

    fun provoke(player: Player, now: Long) {
        if (!canEngage(player)) return
        brain.notice(player.uniqueId, now, 0.0, visible = false, attacked = true)
        sync(now)
    }

    fun react(action: BearAction, now: Long) {
        brain.react(action, now)
        sync(now)
    }

    fun defeat(now: Long): Boolean {
        if (!brain.defeat(now)) return false
        sync(now)
        return true
    }

    fun think(now: Long, budget: EnemyPathBudget, zunda: Boolean, active: Boolean): Boolean {
        if (brain.defeated) return true
        if (!active) {
            navigation.stop(mob)
            return true
        }
        if (zunda && !inZunda && brain.action != BearAction.ZUNDA_STUCK) react(BearAction.ZUNDA_STUCK, now)
        inZunda = zunda
        val here = mob.location
        val tracked = brain.target?.let(Bukkit::getPlayer)?.takeIf(defender)
        val trackedLocation = tracked?.location
        val inside = trackedLocation != null && territory(trackedLocation)
        val fromHome = trackedLocation?.distance(home) ?: Double.POSITIVE_INFINITY
        val atHome = here.distanceSquared(home) < 4.0
        if (brain.leash(now, inside, fromHome, atHome)) {
            mob.getAttribute(Attribute.MAX_HEALTH)?.let { mob.health = it.value }
        }
        if (brain.returning && now - brain.returnStarted >= 800) return false
        if (!brain.returning && (tracked == null || !inside || fromHome > tuning.leashRange)) {
            val nearest = mob.world.players.asSequence().filter(defender)
                .map { it to it.location }
                .filter { (_, point) -> territory(point) && point.distanceSquared(home) <= tuning.leashRange * tuning.leashRange }
                .filter { (player, point) -> point.distanceSquared(here) <= tuning.noticeRange * tuning.noticeRange && mob.hasLineOfSight(player) }
                .minByOrNull { (_, point) -> point.distanceSquared(here) }
            if (nearest != null) brain.notice(nearest.first.uniqueId, now, here.distance(nearest.second), true)
        }
        if (!zunda && brain.action == BearAction.RUN && tracked != null && trackedLocation != null && inside && fromHome <= tuning.leashRange) {
            // 左右と突進は2tickフックに合わせ、両手の25tick目はこの5tick周期でも拾う。
            brain.attack(now, here.distance(trackedLocation), mob.hasLineOfSight(tracked),
                evenMarkerReady = lastHook >= 0 && (now - lastHook) % 2L == 0L)
        }
        if (brain.target == null && !brain.returning && brain.action.roaming && now - brain.started >= brain.action.ticks) {
            val next = listOf(BearAction.IDLE, BearAction.IDLE_SNIFF, BearAction.SEARCH_FOOD, BearAction.WALK).random()
            brain.roam(now, next)
        }
        sync(now)
        val goal = when {
            brain.action == BearAction.RUN && inside && fromHome <= tuning.leashRange -> trackedLocation
            brain.action == BearAction.WALK && brain.returning -> home
            brain.action == BearAction.WALK -> destination
            else -> null
        }
        if (goal == null || here.distanceSquared(goal) < 1.0 || !territory(goal)) {
            navigation.stop(mob)
        } else {
            mob.getAttribute(Attribute.MOVEMENT_SPEED)?.baseValue =
                tuning.movementSpeed(stats(), brain.action == BearAction.RUN, brain.returning)
            navigation.steer(mob, goal, emptyList(), 1.0, now, budget, followRange = mob.getAttribute(Attribute.FOLLOW_RANGE))
        }
        if (brain.action == BearAction.ATTACK_BOTH) brain.tick(now)?.let(::strike)
        return true
    }

    fun tick(now: Long, active: Boolean) {
        lastHook = now
        // 終了・転倒へ移る前に、直前の2tickで通った最後の区間も判定する。
        if (active && brain.action == BearAction.CHARGE_LOOP) {
            lastChargePoint?.let { previous ->
                val here = mob.location
                sweep(previous, here)
                brain.charge.record((here.x - previous.x) * facing.x + (here.z - previous.z) * facing.z)
            }
        }
        val hit = brain.tick(now)
        sync(now)
        if (brain.defeated) return
        if (active && hit != null) strike(hit)
        if (brain.action == BearAction.CHARGE_LOOP && active) charge(now)
        else if (!brain.action.displaced && !brain.action.roaming && brain.action != BearAction.RUN) stop()
        if (active) movementEffects(now)
    }

    private fun stop() {
        navigation.stop(mob)
        mob.velocity = Vector(0.0, mob.velocity.y, 0.0)
    }

    fun playCurrentAnimation() {
        // 初回の再生は直後の sync に任せ、再接続時だけ現在の動作を復元する。
        if (played == null) return
        animate(brain.action.clip, tuning.animationSpeed(brain.action, brain.returning, stats()))
    }

    fun refreshMovement() {
        if (brain.action != BearAction.WALK && brain.action != BearAction.RUN) return
        mob.getAttribute(Attribute.MOVEMENT_SPEED)?.baseValue =
            tuning.movementSpeed(stats(), brain.action == BearAction.RUN, brain.returning)
        playCurrentAnimation()
    }

    private fun sync(now: Long) {
        val action = brain.action
        if (played != action || playedAt != brain.started) {
            played = action
            playedAt = brain.started
            if (action != BearAction.RUN && action != BearAction.WALK && !action.displaced) stop()
            if (action == BearAction.WALK && !brain.returning) {
                val angle = Random.nextDouble(2 * Math.PI)
                val radius = Random.nextDouble() * minOf(tuning.roamRadius, tuning.leashRange)
                destination = home.clone().add(cos(angle) * radius, 0.0, sin(angle) * radius).takeIf(territory) ?: home
            }
            if (action == BearAction.STAND_UP || action == BearAction.ROAR ||
                action == BearAction.CHARGE_START || action.hit != null) {
                lockedTarget = brain.target
                val target = lockedTarget?.let(Bukkit::getPlayer)
                if (target != null) facing = EnemyNavigation.forward(mob.location, target.location) ?: facing
                mob.setRotation(mob.location.setDirection(facing).yaw, 0f)
            }
            if (action == BearAction.CHARGE_LOOP) lastChargePoint = null
            when (action) {
                BearAction.CHARGE_START -> mob.world.playSound(mob.location, Sound.ENTITY_POLAR_BEAR_WARNING, 1f, 0.5f)
                BearAction.STUMBLE -> impact(mob.location, 20, 0.55f)
                BearAction.DEFEAT -> impact(mob.location, 26, 0.6f)
                else -> Unit
            }
            if (mob is PolarBear) mob.isStanding = action == BearAction.STAND_UP || action == BearAction.ROAR
            playCurrentAnimation()
        }
        if (open != brain.mouthOpen(now)) {
            open = brain.mouthOpen(now)
            alert(open)
            if (open) mob.world.playSound(mob.location, Sound.ENTITY_POLAR_BEAR_WARNING, 1.0f, 0.7f)
        }
    }

    private fun strike(action: BearAction) {
        val both = action == BearAction.ATTACK_BOTH
        val origin = mob.location
        if (both) impact(origin.clone().add(facing.clone().multiply(1.3)), 24, 0.65f)
        for (player in mob.world.players) {
            if (!both && player.uniqueId != lockedTarget) continue
            val point = player.location
            val dot = EnemyNavigation.forward(origin, point)?.dot(facing) ?: 1.0
            if (!brain.lands(origin.distance(point), dot, action) || !canHit(player)) continue
            hit(player, if (both) tuning.bothDamage else stats().attackDamage, if (both) 0.7 else 0.0)
        }
    }

    private fun canHit(player: Player) = canEngage(player) && mob.hasLineOfSight(player)

    private fun impact(at: Location, count: Int, pitch: Float) {
        val world = mob.world
        world.playSound(at, Sound.BLOCK_NOTE_BLOCK_BASEDRUM, 1f, pitch)
        world.spawnParticle(Particle.SNOWFLAKE, at.clone().add(0.0, 0.25, 0.0), count, 0.65, 0.18, 0.65, 0.08)
    }

    private fun movementEffects(now: Long) {
        val action = brain.action
        if (action == BearAction.CHARGE_START || action == BearAction.CHARGE_LOOP) {
            if (now >= nextSnow) {
                nextSnow = now + 4L
                val feet = mob.location.subtract(facing.clone().multiply(0.8)).add(0.0, 0.18, 0.0)
                if (action == BearAction.CHARGE_START) {
                    mob.world.spawnParticle(Particle.BLOCK, feet, 6, 0.38, 0.08, 0.38, 0.1, snowDust)
                } else {
                    mob.world.spawnParticle(Particle.SNOWFLAKE, feet, 8, 0.42, 0.22, 0.42, 0.17)
                }
            }
        }
        if (now < nextFootstep || !mob.isOnGround ||
            (action != BearAction.WALK && action != BearAction.RUN && action != BearAction.CHARGE_LOOP)) return
        val velocity = mob.velocity
        if (velocity.x * velocity.x + velocity.z * velocity.z < 0.0004) return
        nextFootstep = now + if (action == BearAction.WALK) 14L else 6L
        mob.world.playSound(mob.location, Sound.BLOCK_SNOW_STEP, 0.85f, 0.65f)
    }

    private fun hit(player: Player, amount: Double, push: Double) {
        val before = player.health + player.absorptionAmount
        damage(player, amount)
        if (player.isDead || player.health + player.absorptionAmount >= before) return
        if (push > 0) player.velocity = facing.clone().multiply(push).setY(0.32)
        player.world.spawnParticle(Particle.CRIT, player.location.add(0.0, 0.85, 0.0), 7, 0.3, 0.25, 0.3, 0.05)
    }

    private fun charge(now: Long) {
        val here = mob.location
        if (lastChargePoint == null) sweep(here, here)
        if (!clearAhead(here, brain.charge.step)) {
            brain.wall(now)
            sync(now)
            return
        }
        lastChargePoint = here
        mob.setRotation(here.setDirection(facing).yaw, 0f)
        mob.velocity = facing.clone().multiply(brain.charge.impulse(mob.isOnGround)).setY(mob.velocity.y)
    }

    // 一段の上りは許し、次の一歩を体幅ごと調べて斜めの壁や未読込チャンクも避ける。
    private fun clearAhead(here: Location, step: Double): Boolean {
        val half = mob.width / 2
        val samples = ceil(step / 0.3).toInt().coerceAtLeast(1)
        val y = floor(here.y + 1.05).toInt()
        val world = mob.world
        if (y !in world.minHeight until world.maxHeight) return false
        for (i in 1..samples) {
            val ahead = here.clone().add(facing.clone().multiply(step * i / samples))
            if (!territory(ahead)) return false
            for (x in floor(ahead.x - half).toInt()..floor(ahead.x + half).toInt()) {
                for (z in floor(ahead.z - half).toInt()..floor(ahead.z + half).toInt()) {
                    if (!world.isChunkLoaded(x shr 4, z shr 4) || !world.getBlockAt(x, y, z).isPassable) return false
                }
            }
        }
        return true
    }

    private fun sweep(previous: Location, here: Location) {
        val from = previous.toAnchor()
        val to = here.toAnchor()
        for (player in mob.world.players) {
            val distance = brain.charge.distance(from, to, player.location.toAnchor())
            if (distance <= tuning.chargeRadius && canHit(player) && brain.chargeHit(player.uniqueId, distance)) {
                hit(player, tuning.chargeDamage, 0.95)
            }
        }
    }
}
