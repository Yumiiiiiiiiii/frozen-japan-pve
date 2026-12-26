package jp.contest.winter.combat

import jp.contest.winter.core.springDisplay
import jp.contest.winter.world.stageDelta
import io.papermc.paper.entity.TeleportFlag
import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.EnemyType
import jp.contest.winter.api.HudService
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.MapStageService
import jp.contest.winter.api.SessionService
import jp.contest.winter.api.TemperatureService
import jp.contest.winter.api.ToastPriority
import jp.contest.winter.api.WinterService
import jp.contest.winter.display.DefaultDisplayFacade
import jp.contest.winter.display.KotatsuView
import jp.contest.winter.skill.SkillServiceImpl
import jp.contest.winter.world.ChunkTicketRegistry
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.block.BlockFace
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import org.bukkit.util.Vector
import java.util.UUID
import kotlin.math.abs
import kotlin.math.atan2

/**
 * 魔性のこたつトラップの設置・状態管理・敵誘引・寝落ち拘束・4ワールド切替同期を統括するサービス。
 * 周期更新は [CombatServiceImpl] の共有 10tick スケジューラから [tickTraps] を呼び出す。
 */
class KotatsuTrapService(
    private val sessionProvider: () -> SessionService,
    private val mapStageService: MapStageService,
    private val temperatureService: TemperatureService,
    private val skillService: SkillServiceImpl,
    private val hudService: HudService,
    private val displayFacade: DefaultDisplayFacade
) : WinterService, Listener {

    private val mm = MiniMessage.miniMessage()
    private val states = linkedMapOf<String, KotatsuTrapState>()
    private val views = linkedMapOf<String, KotatsuView>()
    private var tickAccumulator: Long = 0L
    private var trapCounter: Int = 0
    var chunkTickets: ChunkTicketRegistry? = null

    override fun onEnable() {
        mapStageService.registerBlackoutHook(
            id = "winter_kotatsu_sync",
            priority = 55
        ) { from, to, targetWorld ->
            if (to == jp.contest.winter.api.SeasonStage.RISSHUN) clearAll()
            else respawnAllInWorld(targetWorld, sessionProvider().sessionId, mapStageService.stageDelta(from, to))
        }
    }

    override fun onDisable() {
        mapStageService.unregisterBlackoutHook("winter_kotatsu_sync")
        clearAll()
    }

    private fun respawnAllInWorld(targetWorld: World, sessionId: String, delta: jp.contest.winter.world.StagePlacement) {
        for ((trapId, state) in states) {
            for (enemyId in state.sleepingEnemies.keys.toList()) {
                displayFacade.removeEnemyAlertPlate(enemyId)
            }
            state.sleepingEnemies.clear()
            state.seatAssignments.clear()
            state.cooldowns.clear()
            state.anchor = delta.shift(state.anchor)
            state.worldName = targetWorld.name
            chunkTickets?.hold("kotatsu:$trapId", targetWorld, state.anchor.x, state.anchor.z, 2.0)
            views[trapId]?.spawn(targetWorld, sessionId, state)
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onBlockPlace(event: BlockPlaceEvent) {
        if (skillService.identifyItem(event.itemInHand) == ItemId.KOTATSU_TRAP) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    fun onPlaceInteract(event: PlayerInteractEvent) {
        val hand = event.hand ?: return
        if (hand != EquipmentSlot.HAND && hand != EquipmentSlot.OFF_HAND) return
        // 両手持ち中などでオフハンドの使用が止められている
        if (hand == EquipmentSlot.OFF_HAND && event.useItemInHand() == Event.Result.DENY) return
        if (event.action != Action.RIGHT_CLICK_BLOCK) return
        val item = event.item ?: return
        if (skillService.identifyItem(item) != ItemId.KOTATSU_TRAP) return

        event.isCancelled = true
        if (sessionProvider().springDisplay) return
        val player = event.player
        if (temperatureService.isFrozen(player.uniqueId)) {
            val msg = mm.deserialize("<aqua>氷漬け中は設置できません</aqua>")
            player.sendActionBar(msg)
            player.sendMessage(msg)
            return
        }

        if (!KotatsuTrapLogic.canPlaceTrap(states.size)) {
            player.playSound(player.location, Sound.ENTITY_VILLAGER_NO, 0.9f, 0.9f)
            val msg = mm.deserialize("<red>魔性のこたつの同時設置上限（${KotatsuTrapBalance.MAX_ACTIVE_TRAPS_PER_TEAM}台）に達しています！</red>")
            player.sendActionBar(msg)
            player.sendMessage(msg)
            hudService.pushToast(
                mm.deserialize("<yellow>こたつ上限（${KotatsuTrapBalance.MAX_ACTIVE_TRAPS_PER_TEAM}台）のため設置できません</yellow>"),
                ToastPriority.INFO,
                50L
            )
            return
        }

        val clicked = event.clickedBlock ?: return
        val targetBlock = if (clicked.isPassable) {
            clicked
        } else {
            clicked.getRelative(event.blockFace)
        }
        val belowBlock = targetBlock.getRelative(BlockFace.DOWN)
        val hasSupport = belowBlock.type.isSolid || !belowBlock.isPassable || belowBlock.type == Material.SNOW
        if (!hasSupport || !targetBlock.isPassable) {
            player.playSound(player.location, Sound.ENTITY_VILLAGER_NO, 0.8f, 1.0f)
            val msg = mm.deserialize("<yellow>平らな地面の上に設置してください</yellow>")
            player.sendActionBar(msg)
            player.sendMessage(msg)
            return
        }

        val anchor = AnchorPoint(
            x = targetBlock.x + 0.5,
            y = targetBlock.y.toDouble(),
            z = targetBlock.z + 0.5
        )
        val trapId = "kotatsu_${++trapCounter}_${System.currentTimeMillis() % 10000}"
        val state = KotatsuTrapState(
            trapId = trapId,
            anchor = anchor,
            worldName = targetBlock.world.name
        )
        val view = KotatsuView(trapId)
        val sessionId = sessionProvider().sessionId

        states[trapId] = state
        views[trapId] = view
        chunkTickets?.hold("kotatsu:$trapId", targetBlock.world, anchor.x, anchor.z, 2.0)
        view.spawn(targetBlock.world, sessionId, state)

        if (player.gameMode != GameMode.CREATIVE) {
            if (item.amount <= 1) {
                if (hand == EquipmentSlot.HAND) {
                    player.inventory.setItemInMainHand(null)
                } else {
                    player.inventory.setItemInOffHand(null)
                }
            } else {
                item.amount -= 1
            }
        }

        val placeLoc = anchor.toLocation(targetBlock.world).add(0.0, 0.4, 0.0)
        targetBlock.world.playSound(placeLoc, Sound.BLOCK_WOOD_PLACE, 0.95f, 0.9f)
        targetBlock.world.playSound(placeLoc, Sound.BLOCK_WOOL_PLACE, 0.95f, 1.05f)
        targetBlock.world.spawnParticle(Particle.CLOUD, placeLoc, 10, 0.45, 0.2, 0.45, 0.03)
        val placedMsg = mm.deserialize(
            "<red><bold>魔性のこたつ</bold></red> <gold>を設置しました！</gold> " +
                "<gray>(${states.size}/${KotatsuTrapBalance.MAX_ACTIVE_TRAPS_PER_TEAM})</gray>"
        )
        player.sendActionBar(placedMsg)
        player.sendMessage(placedMsg)
    }

    /**
     * 共有 10tick スケジューラから呼び出されるトラップ更新処理。
     */
    fun tickTraps(deltaTicks: Long = CombatBalance.AI_TICK_INTERVAL) {
        if (states.isEmpty()) return
        tickAccumulator += deltaTicks
        val playPeriodicFx = (tickAccumulator % 20L) == 0L

        val iterator = states.entries.iterator()
        while (iterator.hasNext()) {
            val (trapId, state) = iterator.next()
            val view = views[trapId]
            val world = state.worldName.takeIf { it.isNotBlank() }?.let { Bukkit.getWorld(it) }
                ?: mapStageService.getWorld(sessionProvider().currentStage)
                ?: continue

            // 1. 死亡・消滅した敵の寝落ち枠を掃除
            val deadIds = state.sleepingEnemies.keys.filter { enemyId ->
                val e = Bukkit.getEntity(enemyId)
                e == null || !e.isValid || e.isDead
            }
            for (deadId in deadIds) {
                displayFacade.removeEnemyAlertPlate(deadId)
                state.sleepingEnemies.remove(deadId)
                state.seatAssignments.remove(deadId)
            }

            // 2. 残り時間・クールダウン・寝落ち時間進行
            val tickResult = KotatsuTrapLogic.tickTrap(state, deltaTicks)
            for (wokeId in tickResult.wokeEnemyIds) {
                onEnemyWokeVisuals(wokeId)
            }

            // 3. 寝落ち中の敵を座席に固定＆心地よいSE
            val trapLoc = state.anchor.toLocation(world)
            for ((enemyId, _) in state.sleepingEnemies) {
                val mob = Bukkit.getEntity(enemyId) as? Mob ?: continue
                if (mob.world != world) continue
                mob.target = null
                mob.pathfinder.stopPathfinding()
                val slot = state.seatAssignments[enemyId] ?: 0
                val (ox, oz) = KotatsuTrapLogic.computeSeatOffset(slot)
                val seatLoc = Location(world, trapLoc.x + ox, trapLoc.y, trapLoc.z + oz)
                if (mob.location.distanceSquared(seatLoc) > 0.36) {
                    mob.teleport(seatLoc.apply {
                        yaw = computeYawToward(this, trapLoc)
                        pitch = 12f
                    }, TeleportFlag.EntityState.RETAIN_PASSENGERS)
                } else {
                    mob.setRotation(computeYawToward(mob.location, trapLoc), 12f)
                }
                mob.velocity = Vector(0.0, mob.velocity.y.coerceAtMost(0.0), 0.0)
                mob.addPotionEffect(PotionEffect(PotionEffectType.SLOWNESS, 20, 6, false, false, false))
                mob.addPotionEffect(PotionEffect(PotionEffectType.WEAKNESS, 20, 4, false, false, false))

                if (playPeriodicFx) {
                    val headLoc = mob.eyeLocation.clone().add(0.0, 0.25, 0.0)
                    world.spawnParticle(Particle.CLOUD, headLoc, 2, 0.15, 0.1, 0.15, 0.01)
                    world.playSound(headLoc, Sound.BLOCK_CAMPFIRE_CRACKLE, 0.35f, 1.1f)
                    world.playSound(headLoc, Sound.ENTITY_CAT_PURREOW, 0.2f, 0.85f)
                }
            }

            if (playPeriodicFx) {
                view?.spawnWarmthParticles(world, state)
            }

            // 4. 寿命・耐久切れで消滅 or ダーティ更新
            if (tickResult.expired) {
                view?.playExpireEffects(world, state, destroyedByOni = false)
                view?.despawn()
                views.remove(trapId)
                chunkTickets?.release("kotatsu:$trapId")
                iterator.remove()
            } else {
                view?.updateStatusIfDirty(state)
            }
        }
    }

    fun isEnemySleeping(enemyId: UUID): Boolean =
        states.values.any { enemyId in it.sleepingEnemies }

    internal fun tryAttractOrCapture(mob: Mob, type: EnemyType, steer: (Location) -> Unit): Boolean {
        if (!KotatsuTrapLogic.isAttractableEnemy(type)) return false
        if (states.isEmpty()) return false
        val world = mob.world

        var bestTrap: KotatsuTrapState? = null
        var bestDist = Double.MAX_VALUE
        var bestLoc: Location? = null

        for (state in states.values) {
            if (state.worldName.isNotBlank() && state.worldName != world.name) continue
            val loc = state.anchor.toLocation(world)
            val dist = mob.location.distance(loc)
            if (KotatsuTrapLogic.canAttract(state, mob.uniqueId, type, dist) && dist < bestDist) {
                bestDist = dist
                bestTrap = state
                bestLoc = loc
            }
        }

        val trap = bestTrap ?: return false
        val trapLoc = bestLoc ?: return false

        if (KotatsuTrapLogic.tryCaptureToSleep(trap, mob.uniqueId, type, bestDist)) {
            // 伸びるお餅拘束が残っていると2tickゴム引き戻しと座席固定が競合するため解除する
            displayFacade.removeStretchingMochi(mob.uniqueId)
            val slot = trap.seatAssignments[mob.uniqueId] ?: 0
            val (ox, oz) = KotatsuTrapLogic.computeSeatOffset(slot)
            val seatLoc = Location(world, trapLoc.x + ox, trapLoc.y, trapLoc.z + oz)
            seatLoc.yaw = computeYawToward(seatLoc, trapLoc)
            seatLoc.pitch = 12f
            mob.teleport(seatLoc, TeleportFlag.EntityState.RETAIN_PASSENGERS)
            mob.target = null
            mob.pathfinder.stopPathfinding()
            mob.velocity = Vector(0.0, 0.0, 0.0)
            mob.addPotionEffect(PotionEffect(PotionEffectType.SLOWNESS, 25, 6, false, false, false))
            mob.addPotionEffect(PotionEffect(PotionEffectType.WEAKNESS, 25, 4, false, false, false))

            displayFacade.showEnemyAlertPlate(
                mob,
                mm.deserialize("<aqua><italic>Zzz...</italic></aqua>"),
                sessionProvider().sessionId
            )
            world.playSound(seatLoc, Sound.BLOCK_WOOL_PLACE, 0.7f, 1.2f)
            world.spawnParticle(Particle.HEART, seatLoc.clone().add(0.0, 1.2, 0.0), 3, 0.25, 0.2, 0.25, 0.02)
            views[trap.trapId]?.updateStatusIfDirty(trap)
            return true
        }

        mob.target = null
        steer(trapLoc)
        return true
    }

    fun checkAndSmashBySnowOni(mob: Mob): Boolean {
        if (states.isEmpty()) return false
        return smashTrapsNear(mob.location, KotatsuTrapBalance.SNOW_ONI_SMASH_RADIUS)
    }

    fun checkAndSmashByOniBoulder(impactLoc: Location): Boolean {
        if (states.isEmpty()) return false
        return smashTrapsNear(impactLoc, KotatsuTrapBalance.SNOW_ONI_SMASH_RADIUS)
    }

    private fun smashTrapsNear(origin: Location, radius: Double): Boolean {
        val world = origin.world ?: return false
        var smashedAny = false
        val iterator = states.entries.iterator()
        while (iterator.hasNext()) {
            val (trapId, state) = iterator.next()
            if (state.worldName.isNotBlank() && state.worldName != world.name) continue
            val trapLoc = state.anchor.toLocation(world)
            if (origin.distance(trapLoc) <= radius) {
                for (enemyId in state.sleepingEnemies.keys.toList()) {
                    onEnemyWokeVisuals(enemyId)
                }
                state.sleepingEnemies.clear()
                state.seatAssignments.clear()
                views[trapId]?.playExpireEffects(world, state, destroyedByOni = true)
                views[trapId]?.despawn()
                views.remove(trapId)
                chunkTickets?.release("kotatsu:$trapId")
                iterator.remove()
                smashedAny = true
            }
        }
        if (smashedAny) {
            hudService.pushToast(
                mm.deserialize("<red><bold>雪鬼が魔性のこたつを一撃で吹き飛ばした！</bold></red>"),
                ToastPriority.EVENT,
                70L
            )
        }
        return smashedAny
    }

    fun onEnemyDamagedByPlayer(target: LivingEntity, damage: Double) {
        if (!KotatsuTrapLogic.shouldWakeOnDamage(damage)) return
        val enemyId = target.uniqueId
        for ((trapId, state) in states) {
            if (KotatsuTrapLogic.wakeEnemy(state, enemyId, applyCooldown = true)) {
                onEnemyWokeVisuals(enemyId, startled = true)
                views[trapId]?.updateStatusIfDirty(state)
                break
            }
        }
    }

    fun onEnemyRemoved(enemyId: UUID) {
        displayFacade.removeEnemyAlertPlate(enemyId)
        for ((trapId, state) in states) {
            val removed = state.sleepingEnemies.remove(enemyId) != null
            state.seatAssignments.remove(enemyId)
            state.cooldowns.remove(enemyId)
            if (removed) {
                views[trapId]?.updateStatusIfDirty(state)
            }
        }
    }

    fun getWarmthBonusAt(location: Location): Double {
        if (states.isEmpty()) return 0.0
        val world = location.world ?: return 0.0
        var maxBonus = 0.0
        for (state in states.values) {
            if (state.worldName.isNotBlank() && state.worldName != world.name) continue
            val trapLoc = state.anchor.toLocation(world)
            val bonus = KotatsuTrapLogic.calculateWarmthBonus(location.distance(trapLoc))
            if (bonus > maxBonus) {
                maxBonus = bonus
            }
        }
        return maxBonus
    }

    fun getActiveTrapCount(): Int = states.size

    fun clearAll(): Int {
        val count = states.size
        for (state in states.values) {
            for (enemyId in state.sleepingEnemies.keys.toList()) {
                displayFacade.removeEnemyAlertPlate(enemyId)
            }
            state.sleepingEnemies.clear()
            state.seatAssignments.clear()
            state.cooldowns.clear()
        }
        for (trapId in states.keys) {
            chunkTickets?.release("kotatsu:$trapId")
        }
        views.values.forEach { it.despawn() }
        views.clear()
        states.clear()
        return count
    }

    private fun onEnemyWokeVisuals(enemyId: UUID, startled: Boolean = false) {
        displayFacade.removeEnemyAlertPlate(enemyId)
        val entity = Bukkit.getEntity(enemyId) as? LivingEntity ?: return
        entity.removePotionEffect(PotionEffectType.SLOWNESS)
        entity.removePotionEffect(PotionEffectType.WEAKNESS)
        if (startled) {
            entity.velocity = Vector(0.0, 0.32, 0.0)
            entity.world.playSound(entity.location, Sound.ENTITY_VILLAGER_NO, 0.7f, 1.35f)
            entity.world.spawnParticle(Particle.CRIT, entity.eyeLocation, 6, 0.25, 0.2, 0.25, 0.05)
        }
    }

    private fun computeYawToward(from: Location, to: Location): Float {
        val dx = to.x - from.x
        val dz = to.z - from.z
        if (abs(dx) < 1.0e-4 && abs(dz) < 1.0e-4) return from.yaw
        return Math.toDegrees(atan2(-dx, dz)).toFloat()
    }
}
