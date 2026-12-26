package jp.contest.winter.combat

import jp.contest.winter.core.springDisplay
import jp.contest.winter.world.stageDelta
import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.EnemyType
import jp.contest.winter.api.GameConfig
import jp.contest.winter.api.HudService
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.MapStageService
import jp.contest.winter.api.PdcKeys
import jp.contest.winter.api.SessionService
import jp.contest.winter.api.ToastPriority
import jp.contest.winter.api.WinterService
import jp.contest.winter.display.AllyPdcKeys
import jp.contest.winter.display.AllyView
import jp.contest.winter.display.DefaultDisplayFacade
import jp.contest.winter.display.KarakuriSnowmanView
import jp.contest.winter.display.RescueDogView
import jp.contest.winter.skill.ItemFactory
import jp.contest.winter.skill.SkillServiceImpl
import jp.contest.winter.temp.TemperatureServiceImpl
import jp.contest.winter.world.BaseDefenseServiceImpl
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
import org.bukkit.entity.Item
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import org.bukkit.entity.Snowball
import org.bukkit.entity.Wolf
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.block.EntityBlockFormEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityTargetEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import org.bukkit.util.Vector
import java.util.UUID
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * 味方NPC召喚システム（「カラクリ雪だるま」「町内会の救助犬」）統括サービス。
 * - メモリ上で位置・種類・残り温かさタイマーを保持し、4ワールド切替時の onBlackout で新ワールドへ再生成する。
 * - AI・温かさ減衰・自動砲撃は [CombatServiceImpl] の 10tick 共有スケジューラから [tickAllies] を呼ぶ。
 * - 救助犬の装飾・頭上 TextDisplay 追従は [DefaultDisplayFacade] の 2tick 共有タスクから [syncTwoTickFollowers] を呼ぶ。
 */
class AllySummonService(
    private val configProvider: () -> GameConfig,
    private val sessionProvider: () -> SessionService,
    private val mapStageService: MapStageService,
    private val baseDefenseService: BaseDefenseServiceImpl,
    private val temperatureService: TemperatureServiceImpl,
    private val skillService: SkillServiceImpl,
    private val hudService: HudService,
    private val displayFacade: DefaultDisplayFacade
) : WinterService, Listener {

    private val mm = MiniMessage.miniMessage()
    private val states = linkedMapOf<String, AllyState>()
    private val views = linkedMapOf<String, AllyView>()
    private var allyCounter: Int = 0

    var isSleepingInKotatsuProvider: (UUID) -> Boolean = { false }
    var downedService: jp.contest.winter.temp.PlayerDownedService? = null
    var chunkTickets: ChunkTicketRegistry? = null

    override fun onEnable() {
        displayFacade.twoTickFollowerHook = { syncTwoTickFollowers() }
        mapStageService.registerBlackoutHook(
            id = "winter_ally_sync",
            priority = 58
        ) { from, to, targetWorld ->
            if (to == jp.contest.winter.api.SeasonStage.RISSHUN) clearAll()
            else respawnAllInWorld(targetWorld, sessionProvider().sessionId, mapStageService.stageDelta(from, to))
        }
    }

    override fun onDisable() {
        if (displayFacade.twoTickFollowerHook != null) {
            displayFacade.twoTickFollowerHook = null
        }
        mapStageService.unregisterBlackoutHook("winter_ally_sync")
        clearAll()
    }

    private fun respawnAllInWorld(targetWorld: World, sessionId: String, delta: jp.contest.winter.world.StagePlacement) {
        for ((allyId, state) in states) {
            val view = views[allyId]
            // 救助犬は移動中の最新座標を引き継ぐ
            val baseEntity = view?.getBaseEntity()
            if (state.type == AllyType.DOG && baseEntity != null && baseEntity.isValid) {
                val loc = baseEntity.location
                state.anchor = AnchorPoint(loc.x, loc.y, loc.z, loc.yaw, 0f)
            }
            state.anchor = delta.shift(state.anchor)
            state.worldName = targetWorld.name
            chunkTickets?.hold("ally:$allyId", targetWorld, state.anchor.x, state.anchor.z, 2.0)
            view?.spawn(targetWorld, sessionId, state)
        }
    }

    fun getActiveCount(type: AllyType): Int = states.values.count { it.type == type }

    fun getActiveCounts(): Pair<Int, Int> =
        getActiveCount(AllyType.SNOWMAN) to getActiveCount(AllyType.DOG)

    fun getActiveStates(type: AllyType? = null): List<AllyState> =
        if (type == null) states.values.toList() else states.values.filter { it.type == type }

    fun summon(type: AllyType, location: Location, summoner: Player? = null): AllyState? {
        val (snowmen, dogs) = getActiveCounts()
        if (!AllySummonLogic.canSummon(type, snowmen, dogs)) {
            summoner?.playSound(summoner.location, Sound.ENTITY_VILLAGER_NO, 0.9f, 0.9f)
            summoner?.sendMessage(
                mm.deserialize("<red>${type.displayName} は同時稼働上限（最大 ${type.maxActive}体）に達しています！</red>")
            )
            return null
        }

        val world = location.world ?: mapStageService.getWorld(sessionProvider().currentStage) ?: return null
        val safeLoc = snapToSafeGround(location, world)
        val anchor = AnchorPoint(safeLoc.x, safeLoc.y, safeLoc.z, safeLoc.yaw, 0f)
        val allyId = "${type.key}_${++allyCounter}_${System.currentTimeMillis() % 10000}"
        val state = AllyState(
            allyId = allyId,
            type = type,
            anchor = anchor,
            worldName = world.name,
            summonerId = summoner?.uniqueId
        )
        val view: AllyView = when (type) {
            AllyType.SNOWMAN -> KarakuriSnowmanView(allyId)
            AllyType.DOG -> RescueDogView(allyId, displayFacade.modelBridge, displayFacade.modelConfig.resolveBoundProp("rescue_dog"))
        }

        states[allyId] = state
        views[allyId] = view
        chunkTickets?.hold("ally:$allyId", world, anchor.x, anchor.z, 2.0)
        view.spawn(world, sessionProvider().sessionId, state)

        val fxLoc = safeLoc.clone().add(0.0, 0.8, 0.0)
        if (type == AllyType.SNOWMAN) {
            world.spawnParticle(Particle.SNOWFLAKE, fxLoc, 18, 0.45, 0.5, 0.45, 0.05)
            world.playSound(fxLoc, Sound.BLOCK_SNOW_PLACE, 1.0f, 1.0f)
            world.playSound(fxLoc, Sound.BLOCK_ANVIL_PLACE, 0.6f, 1.4f)
        } else {
            world.spawnParticle(Particle.HEART, fxLoc, 6, 0.35, 0.3, 0.35, 0.02)
            world.playSound(fxLoc, Sound.ENTITY_WOLF_AMBIENT, 1.0f, 1.1f)
        }

        hudService.pushToast(
            mm.deserialize("<green><bold>${type.displayName} が合流した！</bold></green>"),
            ToastPriority.INFO,
            55L
        )
        summoner?.sendMessage(
            mm.deserialize(
                "<green>[味方召喚]</green> <aqua>${type.displayName}</aqua> を召喚しました " +
                    "<gray>(温かさ ${type.initialWarmthSeconds}秒 / 稼働 ${getActiveCount(type)}/${type.maxActive})</gray>"
            )
        )
        hudService.tickUpdate()
        return state
    }

    fun trySummonWithMaterials(player: Player, type: AllyType, location: Location): Boolean {
        if (temperatureService.isFrozen(player.uniqueId)) {
            player.sendMessage(mm.deserialize("<aqua>氷漬け中のため召喚できません。</aqua>"))
            return false
        }
        val (snowmen, dogs) = getActiveCounts()
        if (!AllySummonLogic.canSummon(type, snowmen, dogs)) {
            player.playSound(player.location, Sound.ENTITY_VILLAGER_NO, 0.9f, 0.9f)
            player.sendMessage(
                mm.deserialize("<red>${type.displayName} は同時稼働上限（最大 ${type.maxActive}体）に達しています！</red>")
            )
            return false
        }

        val cost = AllySummonBalance.costFor(type)
        val missing = cost.entries.filter { (item, need) -> skillService.countItem(player, item) < need }
        if (missing.isNotEmpty()) {
            val missingText = missing.joinToString("・") { (item, need) -> "${item.displayName}×$need" }
            player.playSound(player.location, Sound.ENTITY_VILLAGER_NO, 0.9f, 1.0f)
            player.sendMessage(mm.deserialize("<red>素材不足です（必要: $missingText）</red>"))
            return false
        }

        for ((item, need) in cost) {
            if (!skillService.consumeItem(player, item, need)) {
                player.sendMessage(mm.deserialize("<red>素材の消費に失敗しました。</red>"))
                return false
            }
        }
        return summon(type, location, player) != null
    }

    fun tryCreateKitWithMaterials(player: Player, type: AllyType): Boolean {
        if (temperatureService.isFrozen(player.uniqueId)) {
            player.sendMessage(mm.deserialize("<aqua>氷漬け中のため作成できません。</aqua>"))
            return false
        }
        val cost = AllySummonBalance.costFor(type)
        val missing = cost.entries.filter { (item, need) -> skillService.countItem(player, item) < need }
        if (missing.isNotEmpty()) {
            val missingText = missing.joinToString("・") { (item, need) -> "${item.displayName}×$need" }
            player.playSound(player.location, Sound.ENTITY_VILLAGER_NO, 0.9f, 1.0f)
            player.sendMessage(mm.deserialize("<red>素材不足です（必要: $missingText）</red>"))
            return false
        }
        for ((item, need) in cost) {
            if (!skillService.consumeItem(player, item, need)) {
                player.sendMessage(mm.deserialize("<red>素材の消費に失敗しました。</red>"))
                return false
            }
        }
        val kitItemId = AllySummonBalance.kitItemFor(type)
        val created = skillService.createItem(kitItemId, 1)
        val leftovers = player.inventory.addItem(created)
        leftovers.values.forEach { player.world.dropItemNaturally(player.location, it) }
        player.playSound(player.location, Sound.BLOCK_ANVIL_USE, 0.7f, 1.3f)
        player.sendMessage(
            mm.deserialize("<green>[キット作成]</green> <aqua>${kitItemId.displayName}</aqua> を作成しました。設置したい場所で右クリックしてください！")
        )
        return true
    }

    fun extendAllWarmth(extraSeconds: Int = 60): Int {
        if (states.isEmpty()) return 0
        val addTicks = extraSeconds.coerceAtLeast(1) * 20.0
        var extended = 0
        for ((allyId, state) in states) {
            state.warmthTicks = (state.warmthTicks + addTicks).coerceAtMost(state.maxWarmthTicks)
            val view = views[allyId]
            view?.updateStatusIfDirty(state)
            view?.getBaseEntity()?.let { entity ->
                val fxLoc = entity.location.clone().add(0.0, 1.2, 0.0)
                entity.world.spawnParticle(Particle.HEART, fxLoc, 4, 0.3, 0.25, 0.3, 0.02)
                entity.world.spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, fxLoc, 3, 0.25, 0.2, 0.25, 0.01)
            }
            extended++
        }
        return extended
    }

    fun clearAll(): Int {
        val count = states.size
        for (allyId in states.keys) {
            chunkTickets?.release("ally:$allyId")
        }
        views.values.forEach { it.despawn() }
        views.clear()
        states.clear()
        hudService.tickUpdate()
        return count
    }

    fun syncTwoTickFollowers() {
        if (views.isEmpty()) return
        for (view in views.values) {
            if (view is RescueDogView) {
                view.syncFollowPositions()
            }
        }
    }

    /**
     * CombatServiceImpl の 10tick 共有スケジューラから呼び出される味方更新処理。
     * [sharedEnemies] が渡された場合は world.livingEntities の再走査を省略して共有スナップショットを使う。
     */
    fun tickAllies(
        deltaTicks: Long = CombatBalance.AI_TICK_INTERVAL,
        sharedEnemies: List<LivingEntity>? = null
    ) {
        if (states.isEmpty()) return
        val stage = sessionProvider().currentStage
        var countsChanged = false

        val iterator = states.entries.iterator()
        while (iterator.hasNext()) {
            val (allyId, state) = iterator.next()
            val view = views[allyId]
            val world = state.worldName.takeIf { it.isNotBlank() }?.let { Bukkit.getWorld(it) }
                ?: mapStageService.getWorld(stage)
                ?: continue

            // 温かさ減衰＆寒さによる自動帰還（大囲炉裏レベルの軽減倍率を反映）
            val allyDecayMult = baseDefenseService.currentLevelSpec.allyWarmthDecayMultiplier
            if (AllySummonLogic.tickWarmth(state, stage, deltaTicks, allyDecayMult)) {
                val loc = view?.getBaseEntity()?.location ?: state.anchor.toLocation(world)
                world.spawnParticle(Particle.SNOWFLAKE, loc.clone().add(0.0, 1.0, 0.0), 16, 0.4, 0.4, 0.4, 0.04)
                world.spawnParticle(Particle.CLOUD, loc.clone().add(0.0, 0.8, 0.0), 10, 0.35, 0.3, 0.35, 0.02)
                world.playSound(loc, Sound.BLOCK_SNOW_BREAK, 0.9f, 0.9f)
                view?.despawn()
                views.remove(allyId)
                chunkTickets?.release("ally:$allyId")
                iterator.remove()
                countsChanged = true

                hudService.pushToast(
                    mm.deserialize("<aqua>${state.type.displayName} は寒くなって帰還した！</aqua>"),
                    ToastPriority.INFO,
                    60L
                )
                Bukkit.getOnlinePlayers().forEach { p ->
                    p.sendMessage(mm.deserialize("<aqua>[味方帰還]</aqua> ${state.type.displayName} は寒くなって帰還した！"))
                }
                continue
            }

            when (state.type) {
                AllyType.SNOWMAN -> {
                    val snowmanView = view as? KarakuriSnowmanView
                    if (snowmanView != null) {
                        tickKarakuriSnowman(state, snowmanView, world, deltaTicks, sharedEnemies)
                    }
                }
                AllyType.DOG -> {
                    val dogView = view as? RescueDogView
                    if (dogView != null) {
                        tickRescueDog(state, dogView, world, deltaTicks, sharedEnemies)
                    }
                }
            }

            view?.updateStatusIfDirty(state)
        }

        if (countsChanged) {
            hudService.tickUpdate()
        }
    }

    private fun tickKarakuriSnowman(
        state: AllyState,
        view: KarakuriSnowmanView,
        world: World,
        deltaTicks: Long,
        sharedEnemies: List<LivingEntity>?
    ) {
        state.fireCooldownTicks -= deltaTicks
        if (state.fireCooldownTicks > 0L) return

        val turretLoc = state.anchor.toLocation(world)
        val hearthRegion = baseDefenseService.hearthRegion
        val entityMap = mutableMapOf<UUID, LivingEntity>()
        val candidates = mutableListOf<SnowmanTargetCandidate>()

        val scanList = sharedEnemies ?: world.livingEntities
        for (entity in scanList) {
            if (entity.isDead || entity.world != world) continue
            val enemyType = resolveEnemyType(entity) ?: continue
            val distToTurret = entity.location.distance(turretLoc)
            if (distToTurret > AllySummonBalance.SNOWMAN_RANGE) continue
            entityMap[entity.uniqueId] = entity
            val distToHearth = hearthRegion.distanceToSurface(entity.location)
            candidates.add(
                SnowmanTargetCandidate(
                    entityId = entity.uniqueId,
                    type = enemyType,
                    distanceToTurret = distToTurret,
                    distanceSqToHearth = distToHearth * distToHearth,
                    isSleepingInKotatsu = isSleepingInKotatsuProvider(entity.uniqueId)
                )
            )
        }

        val targetCandidate = AllySummonLogic.selectSnowmanTarget(candidates) ?: run {
            state.fireCooldownTicks = 10L
            return
        }
        val target = entityMap[targetCandidate.entityId] ?: return

        state.fireCooldownTicks = AllySummonBalance.SNOWMAN_FIRE_INTERVAL_TICKS
        val yaw = computeYawToward(turretLoc, target.location)
        state.anchor = state.anchor.copy(yaw = yaw)
        view.advanceGearSpin(yaw)

        val origin = turretLoc.clone().add(0.0, 1.12, 0.0)
        // 敵の胴体を狙って発射（頭部・開口クリティカルは発動させない）
        val aimY = AllySummonLogic.computeTorsoAimY(target.location.y, target.height)
        val aimPos = Location(world, target.location.x, aimY, target.location.z)
        val raw = aimPos.toVector().subtract(origin.toVector())
        val dist = raw.length()
        if (!dist.isFinite() || dist < 0.25) return

        val velocity = raw.multiply(AllySummonBalance.SNOWMAN_PROJECTILE_SPEED / dist)
            .add(Vector(0.0, (dist * 0.008).coerceAtMost(0.14), 0.0))

        val sessionId = sessionProvider().sessionId
        val launchLoc = origin.clone().add(raw.clone().normalize().multiply(0.65))
        val snowball = world.spawn(launchLoc, Snowball::class.java) { proj ->
            proj.item = ItemFactory.createItem(ItemId.FRESH_MOCHI)
            proj.velocity = velocity
            proj.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
            proj.persistentDataContainer.set(PdcKeys.PROJECTILE_ID, PersistentDataType.STRING, CombatBalance.PROJECTILE_MOCHI)
            proj.persistentDataContainer.set(
                CombatBalance.KEY_MOCHI_SHOOTER_TYPE,
                PersistentDataType.STRING,
                MochiShooterType.ALLY_TURRET.name
            )
            proj.persistentDataContainer.set(
                CombatBalance.KEY_MOCHI_AMMO_TYPE,
                PersistentDataType.STRING,
                MochiAmmoType.FRESH.name
            )
        }
        displayFacade.attachProjectileDisplay(
            projectile = snowball,
            blockData = Material.WHITE_CONCRETE.createBlockData(),
            scale = 0.26f,
            sessionId = sessionId,
            trailSnow = true,
            trailFlame = false
        )
        world.playSound(origin, Sound.ENTITY_SNOW_GOLEM_SHOOT, 0.85f, 1.25f)
        world.spawnParticle(Particle.CLOUD, launchLoc, 3, 0.08, 0.08, 0.08, 0.01)
    }

    private fun tickRescueDog(
        state: AllyState,
        view: RescueDogView,
        world: World,
        deltaTicks: Long,
        sharedEnemies: List<LivingEntity>?
    ) {
        val wolf = view.getBaseEntity() as? Wolf ?: return
        if (!wolf.isValid || wolf.isDead) return
        if (wolf.isSitting) {
            wolf.isSitting = false
        }
        val dogLoc = wolf.location
        state.anchor = AnchorPoint(dogLoc.x, dogLoc.y, dogLoc.z, dogLoc.yaw, 0f)
        chunkTickets?.hold("ally:${state.allyId}", world, dogLoc.x, dogLoc.z, 2.0)
        state.barkCooldownTicks = (state.barkCooldownTicks - deltaTicks).coerceAtLeast(0L)

        // 1. 氷漬け・ダウン中の味方候補
        val frozenCandidates = world.players
            .filter { p ->
                !p.isDead &&
                    p.gameMode != GameMode.SPECTATOR &&
                    (temperatureService.isFrozen(p.uniqueId) || downedService?.isDowned(p.uniqueId) == true)
            }
            .map { p ->
                FrozenPlayerCandidate(
                    playerId = p.uniqueId,
                    distanceToDog = p.location.distance(dogLoc)
                )
            }

        // 2. ドロップ資材候補
        val dropEntities = mutableMapOf<UUID, Item>()
        val dropCandidates = mutableListOf<DroppedResourceCandidate>()
        for (itemEntity in world.getEntitiesByClass(Item::class.java)) {
            if (!itemEntity.isValid || itemEntity.isDead) continue
            val itemId = skillService.identifyItem(itemEntity.itemStack) ?: continue
            val pts = AllySummonLogic.repairPointsForDrop(itemId)
            if (pts <= 0) continue
            val dist = itemEntity.location.distance(dogLoc)
            if (dist > AllySummonBalance.DOG_DROP_SEARCH_RADIUS) continue
            dropEntities[itemEntity.uniqueId] = itemEntity
            dropCandidates.add(
                DroppedResourceCandidate(
                    itemEntityId = itemEntity.uniqueId,
                    itemId = itemId,
                    repairPoints = pts,
                    distanceToDog = dist
                )
            )
        }

        // 3. 周囲 20m 以内の敵
        val scoutSq = AllySummonBalance.DOG_SCOUT_RADIUS * AllySummonBalance.DOG_SCOUT_RADIUS
        val scanList = sharedEnemies ?: world.livingEntities
        val nearbyEnemies = scanList.filter { entity ->
            !entity.isDead &&
                entity.world == world &&
                resolveEnemyType(entity) != null &&
                entity.location.distanceSquared(dogLoc) <= scoutSq
        }

        view.rescuing = false
        view.hurrying = false
        when (
            val action = AllySummonLogic.decideDogAction(
                frozenPlayers = frozenCandidates,
                droppedResources = dropCandidates,
                nearbyEnemyCountWithinScout = nearbyEnemies.size,
                barkCooldownTicks = state.barkCooldownTicks
            )
        ) {
            is DogAction.RescueFrozenPlayer -> {
                val targetPlayer = Bukkit.getPlayer(action.playerId) ?: return
                if (action.distance <= AllySummonBalance.DOG_RESCUE_REACH) {
                    wolf.pathfinder.stopPathfinding()
                    view.rescuing = true
                    val fxLoc = targetPlayer.location.clone().add(0.0, 1.0, 0.0)
                    world.playSound(dogLoc, Sound.ENTITY_WOLF_AMBIENT, 1.0f, 1.15f)
                    world.spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, fxLoc, 6, 0.35, 0.3, 0.35, 0.015)
                    world.spawnParticle(Particle.HEART, fxLoc.clone().add(0.0, 0.4, 0.0), 3, 0.25, 0.2, 0.25, 0.02)
                    if (downedService?.isDowned(targetPlayer.uniqueId) == true) {
                        downedService?.contributeDogRevive(
                            targetId = targetPlayer.uniqueId,
                            amount = jp.contest.winter.temp.DownedBalance.DOG_REVIVE_PER_10TICKS,
                            summonerId = state.summonerId
                        )
                    } else {
                        temperatureService.contributeDogThaw(
                            targetId = targetPlayer.uniqueId,
                            amount = AllySummonBalance.DOG_THAW_AMOUNT_PER_10TICKS,
                            summonerId = state.summonerId
                        )
                    }
                } else {
                    view.hurrying = true
                    wolf.pathfinder.moveTo(targetPlayer.location, AllySummonBalance.DOG_MOVE_SPEED_RESCUE)
                }
            }
            is DogAction.FetchResource -> {
                val itemEntity = dropEntities[action.itemEntityId] ?: return
                if (action.distance <= AllySummonBalance.DOG_PICKUP_REACH) {
                    val stack = itemEntity.itemStack
                    val itemId = skillService.identifyItem(stack)
                    val totalPoints = AllySummonLogic.repairPointsForDrop(itemId) * stack.amount.coerceAtLeast(1)
                    itemEntity.remove()
                    view.playOnce("happy", 28)
                    if (totalPoints > 0) {
                        val totalPool = baseDefenseService.addRepairMaterial(totalPoints, state.summonerId)
                        world.playSound(dogLoc, Sound.ENTITY_ITEM_PICKUP, 0.85f, 1.3f)
                        world.playSound(dogLoc, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f, 1.4f)
                        world.spawnParticle(Particle.HEART, dogLoc.clone().add(0.0, 1.0, 0.0), 2, 0.2, 0.15, 0.2, 0.01)
                        val itemName = itemId?.displayName ?: "資材"
                        for (p in world.players) {
                            p.sendActionBar(
                                mm.deserialize(
                                    "<gold>救助犬</gold> <green>が ${itemName}×${stack.amount} を自動回収納品！</green> " +
                                        "<gray>(資材 +$totalPoints / 合計: $totalPool)</gray>"
                                )
                            )
                        }
                    }
                } else {
                    view.hurrying = true
                    wolf.pathfinder.moveTo(itemEntity.location, AllySummonBalance.DOG_MOVE_SPEED_FETCH)
                }
            }
            DogAction.ScoutBark -> {
                state.barkCooldownTicks = AllySummonBalance.DOG_BARK_INTERVAL_TICKS
                view.playOnce("bark", 16)
                world.playSound(dogLoc, Sound.ENTITY_WOLF_AMBIENT, 1.0f, 0.85f)
                world.playSound(dogLoc, Sound.ENTITY_WOLF_AMBIENT, 0.9f, 1.25f)
                world.spawnParticle(Particle.NOTE, dogLoc.clone().add(0.0, 1.3, 0.0), 5, 0.4, 0.3, 0.4, 0.1)
                for (enemy in nearbyEnemies) {
                    enemy.addPotionEffect(
                        PotionEffect(
                            PotionEffectType.GLOWING,
                            AllySummonBalance.DOG_GLOW_DURATION_TICKS,
                            0,
                            false,
                            false,
                            true
                        )
                    )
                }
                for (p in world.players) {
                    p.sendActionBar(
                        mm.deserialize("<gold>ワン！救助犬の索敵吠え！</gold> <yellow>周囲の敵 ${nearbyEnemies.size}体 が4秒間発光</yellow>")
                    )
                }
            }
            DogAction.Patrol -> {
                val waypoints = buildPatrolWaypoints(world)
                if (waypoints.isEmpty()) return
                val dest = waypoints[state.patrolIndex % waypoints.size]
                if (dogLoc.distanceSquared(dest) <= 4.0) {
                    state.patrolIndex = (state.patrolIndex + 1) % waypoints.size
                } else {
                    wolf.pathfinder.moveTo(dest, AllySummonBalance.DOG_MOVE_SPEED_PATROL)
                }
            }
        }
    }

    private fun buildPatrolWaypoints(world: World): List<Location> {
        val anchors = configProvider().mapAnchors
        val region = baseDefenseService.hearthRegion
        val points = mutableListOf<Location>()
        val c = region.center()
        points.add(Location(world, region.boxMaxX + 2.0, region.minY.toDouble(), region.boxMaxZ + 2.0))
        points.add(Location(world, region.boxMinX - 2.0, region.minY.toDouble(), region.boxMaxZ + 2.0))
        anchors.gateThermometers.firstOrNull()?.point?.toLocation(world)?.let { points.add(it) }
        if (points.isEmpty()) points.add(Location(world, c.x, region.minY.toDouble(), region.boxMaxZ + 2.0))
        return points
    }

    private fun resolveEnemyType(entity: LivingEntity): EnemyType? {
        val raw = entity.persistentDataContainer.get(PdcKeys.ENEMY_TYPE, PersistentDataType.STRING) ?: return null
        return runCatching { EnemyType.valueOf(raw) }.getOrNull()
    }

    private fun computeYawToward(from: Location, to: Location): Float {
        val dx = to.x - from.x
        val dz = to.z - from.z
        if (abs(dx) < 1.0e-4 && abs(dz) < 1.0e-4) return from.yaw
        return Math.toDegrees(atan2(-dx, dz)).toFloat()
    }

    private fun snapToSafeGround(loc: Location, world: World): Location {
        val bx = loc.blockX
        val bz = loc.blockZ
        val startY = loc.blockY.coerceIn(world.minHeight + 2, world.maxHeight - 3)
        fun isStandable(y: Int): Boolean {
            val below = world.getBlockAt(bx, y - 1, bz)
            val feet = world.getBlockAt(bx, y, bz)
            val head = world.getBlockAt(bx, y + 1, bz)
            return below.type.isSolid && feet.isPassable && head.isPassable
        }
        if (isStandable(startY)) return Location(world, loc.x, startY.toDouble(), loc.z, loc.yaw, 0f)
        for (delta in 1..6) {
            if (startY + delta < world.maxHeight - 3 && isStandable(startY + delta)) {
                return Location(world, loc.x, (startY + delta).toDouble(), loc.z, loc.yaw, 0f)
            }
            if (startY - delta > world.minHeight + 1 && isStandable(startY - delta)) {
                return Location(world, loc.x, (startY - delta).toDouble(), loc.z, loc.yaw, 0f)
            }
        }
        return Location(world, loc.x, loc.y, loc.z, loc.yaw, 0f)
    }

    // ---- イベントハンドラ ----

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onBlockPlace(event: BlockPlaceEvent) {
        if (skillService.identifyItem(event.itemInHand) == ItemId.KARAKURI_SNOWMAN_KIT) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    fun onUseKitItem(event: PlayerInteractEvent) {
        val hand = event.hand ?: return
        if (hand != EquipmentSlot.HAND && hand != EquipmentSlot.OFF_HAND) return
        // 両手持ち中などでオフハンドの使用が止められている
        if (hand == EquipmentSlot.OFF_HAND && event.useItemInHand() == Event.Result.DENY) return
        if (event.action != Action.RIGHT_CLICK_AIR && event.action != Action.RIGHT_CLICK_BLOCK) return
        val item = event.item ?: return
        val itemId = skillService.identifyItem(item)
        val allyType = when (itemId) {
            ItemId.KARAKURI_SNOWMAN_KIT -> AllyType.SNOWMAN
            ItemId.RESCUE_DOG_WHISTLE -> AllyType.DOG
            else -> return
        }

        event.isCancelled = true
        if (sessionProvider().springDisplay) return
        val player = event.player
        if (temperatureService.isFrozen(player.uniqueId)) {
            player.sendMessage(mm.deserialize("<aqua>氷漬け中は召喚できません。</aqua>"))
            return
        }

        val spawnLoc = if (event.action == Action.RIGHT_CLICK_BLOCK && event.clickedBlock != null) {
            val clicked = event.clickedBlock!!
            val targetBlock = if (clicked.isPassable) clicked else clicked.getRelative(event.blockFace)
            val below = targetBlock.getRelative(BlockFace.DOWN)
            if (!below.type.isSolid && below.isPassable) {
                player.location.clone()
            } else {
                Location(targetBlock.world, targetBlock.x + 0.5, targetBlock.y.toDouble(), targetBlock.z + 0.5, player.location.yaw, 0f)
            }
        } else {
            player.location.clone()
        }

        val summoned = summon(allyType, spawnLoc, player) ?: return
        if (player.gameMode != GameMode.CREATIVE && summoned.allyId.isNotBlank()) {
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
    }

    @EventHandler(priority = EventPriority.HIGH)
    fun onInteractAlly(event: PlayerInteractEntityEvent) {
        val allyId = event.rightClicked.persistentDataContainer.get(AllyPdcKeys.ALLY_ID, PersistentDataType.STRING)
            ?: return
        // オフハンドパケットによるバニラのお座り・誤操作を防止するため両手ともキャンセル
        event.isCancelled = true
        if (event.hand != EquipmentSlot.HAND) return

        val state = states[allyId] ?: return
        val player = event.player
        if (temperatureService.isFrozen(player.uniqueId)) return

        val held = player.inventory.itemInMainHand
        val itemId = if (held.type.isAir) null else skillService.identifyItem(held)
        val isYaminabe = if (held.type.isAir) false else ItemFactory.isYaminabe(held)
        val qualityTier = if (held.type.isAir) 1 else ItemFactory.getQualityTier(held)

        val result = AllySummonLogic.tryFeedWarmItem(state, itemId, isYaminabe, qualityTier)
        if (!result.consumed) {
            player.sendActionBar(
                mm.deserialize(
                    "<aqua>${state.type.displayName}</aqua> <gray>残り ${result.newRemainingSeconds}秒</gray>" +
                        (result.rejectedReason?.let { " | <yellow>$it</yellow>" } ?: "")
                )
            )
            return
        }

        if (player.gameMode != GameMode.CREATIVE) {
            if (held.amount <= 1) {
                player.inventory.setItemInMainHand(null)
            } else {
                held.amount -= 1
            }
        }

        val view = views[allyId]
        view?.updateStatusIfDirty(state)
        val fxLoc = (view?.getBaseEntity()?.location ?: event.rightClicked.location).clone().add(0.0, 1.15, 0.0)
        fxLoc.world?.spawnParticle(Particle.HEART, fxLoc, 6, 0.35, 0.3, 0.35, 0.02)
        fxLoc.world?.spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, fxLoc, 6, 0.3, 0.25, 0.3, 0.015)
        if (state.type == AllyType.DOG) {
            fxLoc.world?.playSound(fxLoc, Sound.ENTITY_WOLF_AMBIENT, 1.0f, 1.35f)
        } else {
            fxLoc.world?.playSound(fxLoc, Sound.ENTITY_VILLAGER_YES, 0.9f, 1.25f)
        }
        fxLoc.world?.playSound(fxLoc, Sound.ENTITY_PLAYER_LEVELUP, 0.45f, 1.5f)
        player.sendActionBar(
            mm.deserialize(
                "<gold>差し入れ成功！</gold> <aqua>${state.type.displayName}</aqua> " +
                    "<green>温かさ +${result.addedSeconds}秒</green> <gray>(残り ${result.newRemainingSeconds}秒)</gray>"
            )
        )
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    fun onAllyDamage(event: EntityDamageEvent) {
        if (event.entity.persistentDataContainer.has(AllyPdcKeys.ALLY_ID, PersistentDataType.STRING)) {
            event.isCancelled = true
        }
    }

    @EventHandler(ignoreCancelled = true)
    fun onSnowmanBlockForm(event: EntityBlockFormEvent) {
        if (event.entity.persistentDataContainer.has(AllyPdcKeys.ALLY_ID, PersistentDataType.STRING)) {
            event.isCancelled = true
        }
    }

    @EventHandler(ignoreCancelled = true)
    fun onAllyOrEnemyTarget(event: EntityTargetEvent) {
        if (event.entity.persistentDataContainer.has(AllyPdcKeys.ALLY_ID, PersistentDataType.STRING)) {
            event.isCancelled = true
            return
        }
        val target = event.target ?: return
        if (target.persistentDataContainer.has(AllyPdcKeys.ALLY_ID, PersistentDataType.STRING)) {
            event.isCancelled = true
        }
    }
}
