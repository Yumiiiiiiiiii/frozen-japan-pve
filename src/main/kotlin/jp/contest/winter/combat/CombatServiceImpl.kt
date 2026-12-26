package jp.contest.winter.combat

import jp.contest.winter.world.stageDelta
import io.papermc.paper.event.entity.EntityKnockbackEvent

import jp.contest.winter.api.BossHud
import net.kyori.adventure.text.Component
import com.destroystokyo.paper.event.entity.EntityPathfindEvent
import com.destroystokyo.paper.entity.ai.VanillaGoal
import io.papermc.paper.event.entity.EntityMoveEvent
import org.bukkit.event.entity.EntityChangeBlockEvent
import org.bukkit.event.entity.EntityTeleportEvent
import org.bukkit.event.entity.EntityPortalEvent
import org.bukkit.event.entity.PlayerLeashEntityEvent
import org.bukkit.event.vehicle.VehicleEnterEvent
import org.bukkit.event.world.EntitiesUnloadEvent
import jp.contest.winter.core.SessionDrops

import jp.contest.winter.core.SessionStatsTracker

import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.setup.SpawnPoints
import jp.contest.winter.setup.drawSpawn
import jp.contest.winter.api.BaseDefenseService
import jp.contest.winter.api.BlockPos
import jp.contest.winter.api.CombatService
import jp.contest.winter.api.EnemyFactory
import jp.contest.winter.api.EnemyType
import jp.contest.winter.api.GameConfig
import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.HudService
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.MapStageService
import jp.contest.winter.api.PdcKeys
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.api.SessionService
import jp.contest.winter.api.TemperatureService
import jp.contest.winter.api.ToastPriority
import jp.contest.winter.api.ZoneId
import jp.contest.winter.display.DefaultDisplayFacade
import jp.contest.winter.display.MochiStretchMath
import jp.contest.winter.display.bettermodel.EnemyModelDefinition
import jp.contest.winter.display.bettermodel.ModelBridge
import jp.contest.winter.display.bettermodel.ModelConfig
import jp.contest.winter.display.bettermodel.NoOpModelBridge
import jp.contest.winter.skill.SkillServiceImpl
import jp.contest.winter.world.MapStageServiceImpl
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.Difficulty
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.attribute.Attribute
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.damage.DamageSource
import org.bukkit.damage.DamageType
import org.bukkit.entity.Entity
import org.bukkit.entity.Enemy
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import org.bukkit.entity.PolarBear
import org.bukkit.entity.Projectile
import org.bukkit.entity.Snowball
import org.bukkit.inventory.ItemStack
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.CreatureSpawnEvent
import org.bukkit.event.entity.EntityCombustByBlockEvent
import org.bukkit.event.entity.EntityCombustByEntityEvent
import org.bukkit.event.entity.EntityCombustEvent
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityDeathEvent
import org.bukkit.event.entity.EntityTargetLivingEntityEvent
import org.bukkit.event.entity.ProjectileHitEvent
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import org.bukkit.scheduler.BukkitTask
import org.bukkit.util.Vector
import java.util.UUID
import java.util.concurrent.CompletableFuture
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 敵Factory管理・ステージ別ウェーブ湧き制御・敵AI・飛び道具命中処理を統括するサービス。
 * AI・湧き処理は単一の 10tick 共有スケジューラへ集約する。
 */
class CombatServiceImpl(
    private val plugin: JavaPlugin,
    private val configProvider: () -> GameConfig,
    private val sessionService: SessionService,
    private val mapStageService: MapStageService,
    private val baseDefenseService: BaseDefenseService,
    private val temperatureService: TemperatureService,
    private val skillService: SkillServiceImpl,
    private val hudService: HudService,
    private val displayFacade: DefaultDisplayFacade,
    private val spawnPoints: () -> SpawnPoints,
    private val onSnowOniDefeated: () -> Unit
) : CombatService, Listener {

    private val config: GameConfig get() = configProvider()
    private val mm = MiniMessage.miniMessage()
    internal var stats: SessionStatsTracker? = null
    internal val gateNegotiation = GateNegotiation(enabled = true)

    private data class Survivor(val type: EnemyType, val point: AnchorPoint, val home: AnchorPoint, val hp: Double)

    private data class EnemyRuntimeState(
        val type: EnemyType,
        val homeLocation: Location,
        val profile: EnemyProfile = EnemyProfile.resolve(type, null),
        var desiredModel: EnemyModelDefinition? = null,
        /** この個体でモデルを表示できなかったことがある。 */
        var modelFellBack: Boolean = false,
        val modelAttach: EnemyModelAttachState = EnemyModelAttachState(),
        var lastNameplate: String? = null,
        var boulderCooldownTicks: Long = CombatBalance.SNOW_ONI_BOULDER_INITIAL_COOLDOWN_TICKS,
        var summonCooldownTicks: Long = CombatBalance.SNOW_ONI_SUMMON_INITIAL_COOLDOWN_TICKS,
        var stateRemainingTicks: Long = 0L,
        var mouthOpenCooldownTicks: Long = when (type) {
            EnemyType.WINTER_BEAR -> 0L
            EnemyType.SNOW_ONI -> CombatBalance.SNOW_ONI_MOUTH_OPEN_INITIAL_TICKS
            EnemyType.BANDIT, EnemyType.ONI_MINION -> Random.nextLong(
                CombatBalance.BANDIT_MOUTH_OPEN_INITIAL_MIN_TICKS,
                CombatBalance.BANDIT_MOUTH_OPEN_INITIAL_MAX_TICKS + 1L
            )
        },
        var pendingOniSkill: SnowOniWindupSkill? = null,
        var pendingOniTargetLoc: Location? = null,
        var modelDef: EnemyModelDefinition? = null,
        var oneShotAnimTicks: Long = 0L,
        var moving: Boolean = false,
        var idleTicks: Long = 0L,
        var skillHoldUntilTick: Long = 0L,
        var mouthOpenElapsedTicks: Long = 0L,
        var mouthStuffedElapsedTicks: Long = 0L,
        var zundaStuckGraceTicks: Long = 0L,
        var nextAttackReadyTick: Long = 0L,
        var quickThrowFireTick: Long? = null,
        var quickThrowTargetLoc: Location? = null,
        var nextCrushTick: Long = 0L,
        var nextHurtSoundTick: Long = 0L,
        var nextFootstepSoundTick: Long = 0L,
        var jumpCooldownTicks: Long = CombatBalance.SNOW_ONI_JUMP_INITIAL_COOLDOWN_TICKS,
        var assaultJumpCooldownTicks: Long = CombatBalance.SNOW_ONI_ASSAULT_JUMP_COOLDOWN_TICKS,
        var jumpPhaseTicks: Long = 0L,
        var jumpWindupRemainingTicks: Long = 0L,
        var jumpDirX: Double = 0.0,
        var jumpDirZ: Double = 0.0,
        var jumpHorizSpeed: Double = 0.0,
        var jumpLaunchVy: Double = 0.0,
        var stallTicks: Long = 0L,
        var lastProgressX: Double = Double.NaN,
        var lastProgressZ: Double = Double.NaN
    ) {
        val clock = EnemyActionClock(type == EnemyType.SNOW_ONI)
        var bear: BearController? = null
        val pursuit = EnemyPursuit()
        val navigation = EnemyNavigation(type)
        var nextDiscoverySound = 0L
        var strikeSequence = 0
        var pendingStrike: PendingStrike? = null
        var pendingImpulse: Vector? = null
        var landingSlowTicks = 0
        var landingCheckTick = 0L
        var shockwaveZundaUntilTick = 0L
        var shockwaveZundaOwner: UUID? = null
        var actionState: EnemyActionState
            get() = clock.state
            set(value) { clock.set(value) }
    }

    private sealed interface StrikeTarget {
        data class Defender(val id: UUID) : StrikeTarget
        data class Barrier(val pos: BlockPos) : StrikeTarget
        data object Hearth : StrikeTarget
    }

    private data class PendingStrike(
        val move: EnemyStrike, val target: StrikeTarget, val facing: Vector, val attackBase: Boolean
    )

    private var pausedAtTick: Long? = null
    private var pausedTicks = 0L
    private val combatTick: Long get() = (pausedAtTick ?: Bukkit.getCurrentTick().toLong()) - pausedTicks

    private data class PausedMotion(val ai: Boolean, val gravity: Boolean, val velocity: Vector)
    private val pausedMobs = mutableMapOf<UUID, PausedMotion>()
    private val isPaused: Boolean get() = pausedAtTick != null

    internal fun setSessionPaused(paused: Boolean) {
        if (paused == isPaused) return
        if (paused) {
            pausedAtTick = Bukkit.getCurrentTick().toLong()
            for ((id, state) in enemyRuntimeStates) {
                val mob = Bukkit.getEntity(id) as? Mob ?: continue
                pausedMobs[id] = PausedMotion(mob.hasAI(), mob.hasGravity(), mob.velocity)
                state.navigation.stop(mob)
                mob.setAI(false)
                mob.setGravity(false)
                mob.velocity = Vector()
            }
        } else {
            pausedTicks += Bukkit.getCurrentTick().toLong() - checkNotNull(pausedAtTick)
            pausedAtTick = null
            for ((id, motion) in pausedMobs) {
                val mob = Bukkit.getEntity(id) as? Mob ?: continue
                mob.setAI(motion.ai)
                mob.setGravity(motion.gravity)
                mob.velocity = motion.velocity
            }
            pausedMobs.clear()
        }
    }
    private var synchronizedStriker: UUID? = null
    private var weaponDamageProvokes: Boolean? = null
    private val combatKnockbackCauses = setOf(
        EntityKnockbackEvent.Cause.DAMAGE, EntityKnockbackEvent.Cause.ENTITY_ATTACK, EntityKnockbackEvent.Cause.SWEEP_ATTACK
    )
    internal fun isAttributedWeaponDamage(): Boolean = weaponDamageProvokes != null

    private fun nextBanditMouthOpenInterval(): Long = Random.nextLong(
        combatTuning.banditMouthOpenIntervalMinTicks,
        combatTuning.banditMouthOpenIntervalMaxTicks + 1L
    )

    private fun nextSnowOniMouthOpenInterval(): Long = Random.nextLong(
        combatTuning.snowOniMouthOpenIntervalMinTicks,
        combatTuning.snowOniMouthOpenIntervalMaxTicks + 1L
    )

    private fun protectedStationAnchors(): List<AnchorPoint> = buildList {
        config.mapAnchors.nabePots.forEach { add(it.point) }
        addAll(mochiUsusProvider())
        addAll(shrineBoxesProvider())
    }

    private val factories = linkedMapOf<EnemyType, EnemyFactory>()
    private val enemyRuntimeStates = mutableMapOf<UUID, EnemyRuntimeState>()
    var combatTuning: CombatTuning = CombatTuning.DEFAULT
    private val bearSpawner = BearSpawner(
        { combatTuning.bear }, hudService, ::livingParticipant, ::inBearTerritory,
        { createEnemy(EnemyType.WINTER_BEAR, it) }
    )
    private data class DefeatedBear(val session: String, val killer: UUID?, val until: Long)
    private val defeatedBears = mutableMapOf<UUID, DefeatedBear>()
    private val blockBreakHits = mutableMapOf<BlockPos, Int>()
    private val zundaZoneTracker = ZundaZoneTracker(CombatBalance.ZUNDA_ZONE_MAX_CONCURRENT)
    private val zundaDustOptions = Particle.DustOptions(Color.fromRGB(0x88E040), 1.15f)

    private var aiTask: BukkitTask? = null
    var baseDefenseImpl: jp.contest.winter.world.BaseDefenseServiceImpl? = null
    var mochiUsusProvider: () -> List<AnchorPoint> = { emptyList() }
    var shrineBoxesProvider: () -> List<AnchorPoint> = { emptyList() }
    var kotatsuTrapService: KotatsuTrapService? = null
    var allySummonService: AllySummonService? = null
    var isDownedProvider: (UUID) -> Boolean = { false }
    var modelBridge: ModelBridge = NoOpModelBridge
    var modelConfig: ModelConfig = ModelConfig.EMPTY
    var hearthRegionProvider: () -> jp.contest.winter.world.HearthRegion = {
        jp.contest.winter.world.HearthRegion.defaultFromCenter(config.mapAnchors.hearth)
    }
    private val hearthRegion: jp.contest.winter.world.HearthRegion
        get() = hearthRegionProvider()
    private var spawningActive: Boolean = false
    private var activeSpawningStage: SeasonStage = SeasonStage.SHIWASU
    private var initialPlayerCount = 1
    internal var activePlayerCountProvider: () -> Int = { initialPlayerCount }
    private val activePlayerCount get() = activePlayerCountProvider().coerceAtLeast(1)
    private var lastWaveTick: Long? = null
    private var stageElapsedTicks: Long = 0L
    private var nextWaveTick: Long = 20L
    private var lastAnnouncedEscalationTier: Int = 0
    private var snowOniSpawnedThisStage: Boolean = false
    private var nextSpawnWarningTick = 0L
    private var pendingSpawnStats: EnemyStats? = null
    private var enemySettings = EnemySettings()
    private val warnedModelFallbacks = mutableSetOf<String>()

    init {
        registerEnemyFactory(EnemyType.WINTER_BEAR, WinterBearEnemyFactory { pendingSpawnStats ?: EnemyProfile.WINTER_BEAR.defaults })
        registerEnemyFactory(EnemyType.BANDIT, BanditEnemyFactory { pendingSpawnStats ?: EnemyProfile.BANDIT.defaults })
        registerEnemyFactory(EnemyType.SNOW_ONI, SnowOniEnemyFactory({ pendingSpawnStats ?: EnemyProfile.SNOW_ONI.defaults }, { combatTuning }))
        registerEnemyFactory(EnemyType.ONI_MINION, OniMinionEnemyFactory { pendingSpawnStats ?: EnemyProfile.ONI_MINION.defaults })
    }

    override fun onEnable() {
        mapStageService.registerBlackoutHook(
            id = "winter_combat_cleanup",
            priority = 120
        ) { from, to, targetWorld ->
            stopSpawning()
            val delta = mapStageService.stageDelta(from, to)
            val survivors = if (to == SeasonStage.RISSHUN) emptyList() else
                mapStageService.getWorld(from)?.livingEntities.orEmpty().mapNotNull { mob ->
                    val type = resolveEnemyType(mob) ?: return@mapNotNull null
                    if (mob.isDead || mob.persistentDataContainer.get(PdcKeys.SESSION_ID, PersistentDataType.STRING) != sessionService.sessionId)
                        return@mapNotNull null
                    val loc = mob.location
                    val point = AnchorPoint(loc.x, loc.y, loc.z, loc.yaw, loc.pitch)
                    val home = enemyRuntimeStates[mob.uniqueId]?.homeLocation?.toAnchor() ?: point
                    Survivor(type, delta.shift(point), delta.shift(home), mob.health)
                }
            val preservedZones = if (to != SeasonStage.RISSHUN) {
                zundaZoneTracker.migrateWorld(targetWorld.name, delta)
            } else {
                zundaZoneTracker.clear()
                emptyList()
            }
            if (to != SeasonStage.RISSHUN) {
                defeatedBears.keys.toList().forEach { finishBear(it, targetWorld) }
            }
            clearAllCombatEntities(sessionService.sessionId, clearZones = (to == SeasonStage.RISSHUN), clearDrops = false)
            survivors.forEach { (type, point, home, hp) ->
                createEnemy(type, point.toLocation(targetWorld), mode = SpawnMode.STAGE_TRANSFER, home = home)?.let {
                    it.health = minOf(it.health, hp)
                }
            }
            preservedZones.forEach { zone ->
                val loc = Location(targetWorld, zone.x, zone.y, zone.z)
                displayFacade.spawnZundaZoneVisual(zone.id, loc, zone.radius, zone.sessionId)
            }
        }
        displayFacade.addTwoTickHook(::tickEnemyActions)
        startAiScheduler()
        reloadEnemySettings(plugin.logger::info)
    }

    override fun onDisable() {
        displayFacade.removeTwoTickHook(::tickEnemyActions)
        stopAiScheduler()
        stopSpawning()
        mapStageService.unregisterBlackoutHook("winter_combat_cleanup")
        clearAllCombatEntities()
    }

    private fun startAiScheduler() {
        stopAiScheduler()
        aiTask = Bukkit.getScheduler().runTaskTimer(
            plugin,
            Runnable { tickCombatLoop() },
            CombatBalance.AI_TICK_INTERVAL,
            CombatBalance.AI_TICK_INTERVAL
        )
    }

    private fun stopAiScheduler() {
        aiTask?.cancel()
        aiTask = null
    }

    override fun registerEnemyFactory(type: EnemyType, factory: EnemyFactory) {
        factories[type] = factory
    }

    override fun spawnEnemy(type: EnemyType, location: Location): LivingEntity? {
        if (!allowsIndividualSpawn()) return null
        val point = candidates(type).firstOrNull {
            it.x == location.x && it.y == location.y && it.z == location.z
        } ?: return null
        return createEnemy(type, point.toLocation(location.world ?: return null))
    }

    fun spawnRegistered(type: EnemyType, world: World): LivingEntity? {
        if (!allowsIndividualSpawn()) return null
        val point = candidates(type).drawSpawn() ?: return null
        return createEnemy(type, point.toLocation(world))
    }

    internal fun spawnDebugAt(type: EnemyType, location: Location): LivingEntity? =
        if (allowsIndividualSpawn()) createEnemy(type, location, mode = SpawnMode.DEBUG) else null

    private fun allowsIndividualSpawn(): Boolean =
        !isPaused && (sessionService.phase != GamePhase.ACTIVE ||
            getActiveEnemyCount() < enemySettings.spawning.concurrentLimit(activePlayerCount))

    private data class SpawnChunk(val worldId: UUID, val x: Int, val z: Int)
    private val loadingSpawnChunks = mutableSetOf<SpawnChunk>()

    private fun isSpawnChunkReady(world: World, location: Location): Boolean {
        val key = SpawnChunk(world.uid, location.blockX shr 4, location.blockZ shr 4)
        if (world.isChunkLoaded(key.x, key.z)) return true
        if (loadingSpawnChunks.add(key)) {
            val sessionId = sessionService.sessionId
            val stage = sessionService.currentStage
            val mainThread = Bukkit.getScheduler().getMainThreadExecutor(plugin)
            world.getChunkAtAsync(key.x, key.z).whenCompleteAsync({ _, error ->
                loadingSpawnChunks.remove(key)
                if (error == null && !isPaused && spawningActive && sessionService.sessionId == sessionId &&
                    sessionService.phase == GamePhase.ACTIVE && sessionService.currentStage == stage &&
                    mapStageService.getWorld(stage) == world
                ) {
                    (mapStageService as? MapStageServiceImpl)?.retainLoadedSpawnChunk(world, key.x, key.z)
                }
            }, mainThread)
        }
        return false
    }

    private fun inBearTerritory(point: Location) =
        config.mapAnchors.bearTerritory(point, mapStageService.resolveZone(point))

    private fun bearCount() = defeatedBears.size + enemyRuntimeStates.values.count { it.bear != null }

    private fun livingParticipant(player: Player) =
        player.uniqueId in sessionService.getParticipants() && !player.isDead &&
            player.gameMode != GameMode.CREATIVE && player.gameMode != GameMode.SPECTATOR &&
            !temperatureService.isFrozen(player.uniqueId) && !isDownedProvider(player.uniqueId)

    /** 賽銭箱の凶。通常出現の待ち時間とは独立し、裏山と安全半径の制約は守る。 */
    fun spawnBearNear(location: Location): LivingEntity? {
        if (sessionService.phase != GamePhase.ACTIVE || !location.isWorldLoaded ||
            location.world != mapStageService.getWorld(sessionService.currentStage) ||
            bearCount() >= BearTuning.HARD_CAP) return null
        val bear = bearSpawner.near(location) ?: return null
        enemyRuntimeStates[bear.uniqueId]?.bear?.let { controller ->
            val origin = bear.location
            bear.world.players.filter(controller::canEngage).minByOrNull { it.location.distanceSquared(origin) }?.let {
                controller.provoke(it, combatTick)
            }
        }
        return bear
    }

    private enum class SpawnMode { NORMAL, STAGE_TRANSFER, DEBUG }

    private fun createEnemy(
        type: EnemyType,
        location: Location,
        mode: SpawnMode = SpawnMode.NORMAL,
        home: AnchorPoint? = null
    ): LivingEntity? {
        val bear = type == EnemyType.WINTER_BEAR
        val enforceSpawnExclusion = mode != SpawnMode.DEBUG && (mode == SpawnMode.NORMAL || bear)
        if (enforceSpawnExclusion &&
            spawnPoints().exclusion(location.toAnchor(), config.mapAnchors, hearthRegion, bear) != null) {
            return null
        }
        if (!location.isWorldLoaded) return null
        if (bear && ((enforceSpawnExclusion && !inBearTerritory(location)) || bearCount() >= BearTuning.HARD_CAP)) {
            return null
        }
        val factory = factories[type] ?: return null
        val world = location.world ?: return null
        if (!isSpawnChunkReady(world, location)) return null
        if (world.difficulty == Difficulty.PEACEFUL) {
            world.difficulty = Difficulty.NORMAL
            plugin.logger.info("[CombatService] 敵スポーン保護のためワールド '${world.name}' の難易度を NORMAL に変更しました。")
        }
        val spawnLoc = location.clone()
        val extraPlayers = enemySettings.spawning.extraPlayers(activePlayerCount)
        // モデルが未ロードでも抽選済みの個体種とステータスを維持する。
        val modelDef = modelConfig.resolveEnemyBinding(type)
        val profile = EnemyProfile.resolve(type, modelDef?.modelId)
        val parameters = spawnStats(profile)
        val entity = try {
            pendingSpawnStats = parameters
            factory.spawn(spawnLoc, sessionService.sessionId, parameters.hpMultiplier(extraPlayers))
        } finally {
            pendingSpawnStats = null
        }
        entity.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionService.sessionId)
        entity.persistentDataContainer.set(PdcKeys.ENEMY_TYPE, PersistentDataType.STRING, type.name)
        modelDef?.let {
            entity.persistentDataContainer.set(CombatBalance.KEY_ENEMY_MODEL, PersistentDataType.STRING, it.modelId)
        }
        configureUndeadDaylightImmunity(entity)
        if (type == EnemyType.SNOW_ONI) {
            entity.isSilent = true
        }
        if (entity is Mob) {
            // 冬熊は全ゴールを外し、他の敵は泳ぎだけを残す。
            val goals = Bukkit.getMobGoals()
            goals.getAllGoals(entity).filter { bear || it.key != VanillaGoal.FLOAT }.forEach { goals.removeGoal(entity, it) }
        }
        if (type == EnemyType.SNOW_ONI) {
            entity.world.playSound(entity.location, Sound.BLOCK_NOTE_BLOCK_BASEDRUM, 1.0f, 0.5f)
            entity.world.playSound(entity.location, Sound.ITEM_TRIDENT_THUNDER, 0.55f, 0.65f)
        }
        val state = EnemyRuntimeState(
            type = type,
            homeLocation = home?.toLocation(world) ?: Location(world, spawnLoc.x, spawnLoc.y, spawnLoc.z),
            profile = profile,
            desiredModel = modelDef
        )
        enemyRuntimeStates[entity.uniqueId] = state
        updateNameplate(entity, type)
        if (bear && entity is Mob) {
            state.bear = BearController(
                entity, state.homeLocation, combatTuning.bear, { enemySettings[state.profile] }, state.navigation,
                ::inBearTerritory, { it.world == entity.world && livingParticipant(it) },
                { clip, speed -> playEnemyStateAnim(entity, state, clip, forceRestart = true, speed = speed) },
                { open ->
                    if (open) displayFacade.showEnemyAlertPlate(
                        entity, mm.deserialize("<yellow><bold>咆哮！ 口を狙え！</bold></yellow>"),
                        sessionService.sessionId, maxDurationTicks = 22, visualHeightHint = 3.0 * enemySettings[state.profile].scale
                    ) else displayFacade.removeEnemyAlertPlate(entity.uniqueId)
                },
                { player, amount -> damageFromEnemy(player, amount, entity) }
            )
        }
        return entity
    }

    private fun spawnStats(profile: EnemyProfile): EnemyStats {
        val stats = enemySettings[profile]
        // ひるみ制限を無効にした場合は従来どおり押し戻し軽減も解除する。
        return if (profile == EnemyProfile.WINTER_BEAR && combatTuning.bear.hurtCooldownTicks == 0L)
            stats.copy(knockbackResistance = 0.0) else stats
    }

    private var pendingEnemySettings: Pair<CompletableFuture<Result<String>>, (String) -> Unit>? = null

    fun reloadEnemySettings(report: (String) -> Unit) {
        if (pendingEnemySettings != null) {
            report("敵パラメータを読み込み中です。")
            return
        }
        val file = plugin.dataFolder.toPath().resolve(EnemySettings.FILE_NAME)
        val resources = javaClass.classLoader
        val read = CompletableFuture<Result<String>>()
        pendingEnemySettings = read to report
        Bukkit.getScheduler().runTaskAsynchronously(plugin, Runnable {
            read.complete(runCatching { EnemySettings.read(file, resources) })
        })
    }

    private fun applyPendingEnemySettings() {
        val (read, report) = pendingEnemySettings ?: return
        val result = read.getNow(null) ?: return
        pendingEnemySettings = null
        result.mapCatching { contents ->
            val yaml = YamlConfiguration()
            yaml.loadFromString(contents)
            EnemySettings.parse(yaml)
        }.onSuccess { loaded ->
            enemySettings = loaded
            for ((id, state) in enemyRuntimeStates) {
                val mob = Bukkit.getEntity(id) as? LivingEntity ?: continue
                if (mob.isDead || !mob.isValid) continue
                val parameters = spawnStats(state.profile)
                parameters.applyNonHealthAttributes(mob)
                state.modelDef?.let {
                    modelBridge.updateEntityScale(id, parameters.scale.toFloat())
                    applyModelHitbox(mob, state, it)
                }
                state.bear?.refreshMovement()
                displayFacade.removeEnemyNameplate(id)
                state.lastNameplate = null
            }
            report("enemies.yml を読み込み、敵パラメータを反映しました。")
        }.onFailure {
            report("enemies.yml の読み込みに失敗しました。現在の設定を維持します。 ${it.message}")
        }
    }

    private fun bossPlayerDamage(specialDamage: Double): Double =
        specialDamage * enemySettings[EnemyProfile.SNOW_ONI].attackDamage / EnemyProfile.SNOW_ONI.defaults.attackDamage

    private fun bossHearthDamage(specialDamage: Double): Double =
        specialDamage * enemySettings[EnemyProfile.SNOW_ONI].hearthDamage / EnemyProfile.SNOW_ONI.defaults.hearthDamage

    private fun applyModelHitbox(mob: LivingEntity, state: EnemyRuntimeState, def: EnemyModelDefinition) {
        val parameters = enemySettings[state.profile]
        val hitboxScale = def.entityScaleOverride?.let { it * parameters.scale / def.scale }
            ?: parameters.fallbackScale
        mob.getAttribute(Attribute.SCALE)?.baseValue = hitboxScale.coerceIn(0.0625, 16.0)
    }

    /**
     * チャンクが一時的に非アクティブになると実行状態は破棄される。
     * 敵が戻ったときは、本体に記録した個体種から作り直す。
     */
    private fun restoredRuntimeState(entity: LivingEntity, type: EnemyType): EnemyRuntimeState {
        val modelId = entity.persistentDataContainer.get(CombatBalance.KEY_ENEMY_MODEL, PersistentDataType.STRING)
        return EnemyRuntimeState(
            type = type,
            homeLocation = entity.location.clone(),
            profile = EnemyProfile.resolve(type, modelId),
            desiredModel = modelId?.let { modelConfig.enemies[it] }
        )
    }

    private fun updateEnemyModel(mob: LivingEntity, state: EnemyRuntimeState) {
        val attached = state.modelDef
        if (attached != null) {
            if (modelBridge.hasEntityModel(mob.uniqueId)) return
            modelBridge.detachModel(mob)
            state.modelDef = null
            state.oneShotAnimTicks = 0
            mob.getAttribute(Attribute.SCALE)?.baseValue = enemySettings[state.profile].fallbackScale
            displayFacade.removeEnemyNameplate(mob.uniqueId)
            state.lastNameplate = null
            state.modelAttach.lost()
        }
        if (!state.modelAttach.ready(2L)) return
        val def = state.desiredModel
        if (def == null || !modelBridge.isAvailable) {
            state.modelAttach.giveUp()
            warnModelFallback(mob, state, if (def == null) "モデル定義が無い(models.yml を確認)" else "BetterModel が利用できない")
            return
        }
        if (!tryAttachEnemyModel(modelBridge, mob, def.modelId, enemySettings[state.profile].scale.toFloat())) {
            val loaded = modelBridge.isModelLoaded(def.modelId)
            state.modelAttach.failed(loaded)
            if (!loaded) warnModelFallback(mob, state, "BetterModel に未読込(1秒ごとに再確認)")
            else if (state.modelAttach.givenUp) {
                warnModelFallback(mob, state, "適用に${EnemyModelAttachState.MAX_FAILURES}回失敗したため打ち切り")
            }
            return
        }
        if (state.modelFellBack) {
            state.modelFellBack = false
            plugin.logger.info("敵モデル '${def.modelId}' の再適用に成功しました(uuid=${mob.uniqueId})。")
        }
        state.modelAttach.succeeded()
        state.modelDef = def
        applyModelHitbox(mob, state, def)
        displayFacade.removeEnemyNameplate(mob.uniqueId)
        state.lastNameplate = null
        state.bear?.let {
            it.playCurrentAnimation()
            return
        }
        val spawn = def.animation("spawn")
        if (spawn != null && modelBridge.playAnimation(mob, spawn)) {
            state.oneShotAnimTicks = EnemyAnimationTiming.protectTicks(40L, modelBridge.animationTicks(mob, spawn), 1.0f)
        } else {
            def.animation("idle")?.let { modelBridge.playAnimation(mob, it, loop = true) }
        }
    }

    private fun warnModelFallback(mob: LivingEntity, state: EnemyRuntimeState, reason: String) {
        val modelId = state.desiredModel?.modelId
        val key = modelId ?: state.type.name
        state.modelFellBack = true
        if (warnedModelFallbacks.add("$key|$reason")) {
            plugin.logger.warning(
                "敵モデル '$key' を表示できないため、バニラ表示を使用します。理由=$reason, uuid=${mob.uniqueId}, " +
                    "読込済み=${modelId != null && modelBridge.isModelLoaded(modelId)}, " +
                    "Tracker=${modelBridge.hasEntityModel(mob.uniqueId)}"
            )
        }
    }

    /** 管理コマンドで適用したモデルへアニメーション・当たり判定を同期する。 */
    fun syncAttachedModelOverride(entity: Entity, modelId: String) {
        val state = enemyRuntimeStates[entity.uniqueId] ?: return
        val definition = modelConfig.enemies[modelId]
        state.desiredModel = definition
        state.modelDef = definition
        state.modelAttach.succeeded()
        state.oneShotAnimTicks = 0L
        displayFacade.removeEnemyNameplate(entity.uniqueId)
        state.lastNameplate = null
        if (entity is LivingEntity && definition != null) {
            applyModelHitbox(entity, state, definition)
            state.bear?.let {
                it.playCurrentAnimation()
                return
            }
            definition.animation("idle")?.let {
                modelBridge.playAnimation(entity, it, loop = true, forceRestart = true)
            }
        }
    }

    private fun playEnemyStateAnim(
        entity: LivingEntity,
        state: EnemyRuntimeState,
        stateKey: String,
        loop: Boolean? = null,
        forceRestart: Boolean = false,
        protectTicks: Long = 0L,
        speed: Float = 1.0f
    ) {
        val def = state.modelDef ?: return
        val animName = def.animation(stateKey) ?: return
        if (!modelBridge.playAnimation(entity, animName, loop = loop, forceRestart = forceRestart, speed = speed)) return
        WeaponDebug.trace { "[Anim] t=$combatTick ${state.type} $animName speed=$speed" }
        if (protectTicks > 0L) {
            state.oneShotAnimTicks =
                EnemyAnimationTiming.protectTicks(protectTicks, modelBridge.animationTicks(entity, animName), speed)
        }
    }

    private fun resolveMouthFxLocation(mob: Mob, state: EnemyRuntimeState): Location {
        val boneName = state.modelDef?.mouthBone
        if (boneName != null) {
            modelBridge.getBoneWorldLocation(mob, boneName)?.let { return it }
        }
        return mob.eyeLocation.clone().add(mob.eyeLocation.direction.multiply(mob.width * 0.45))
    }

    override fun startStageSpawning(stage: SeasonStage, playerCount: Int) {
        gateNegotiation.syncSession(sessionService.sessionId)
        gateNegotiation.leaveStage()
        stageElapsedTicks = 0L
        lastAnnouncedEscalationTier = 0
        snowOniSpawnedThisStage = false
        blockBreakHits.clear()

        if (stage == SeasonStage.RISSHUN) {
            spawningActive = false
            clearAllCombatEntities(sessionService.sessionId)
            return
        }

        bearSpawner.start(sessionService.sessionId)
        activeSpawningStage = stage
        if (stage == SeasonStage.SHOGATSU) gateNegotiation.enterShogatsu(stageElapsedTicks)
        initialPlayerCount = playerCount.coerceAtLeast(1)
        lastWaveTick = null
        spawningActive = true
        nextSpawnWarningTick = 0L
        nextWaveTick = when (stage) {
            SeasonStage.SHIWASU -> 20L
            SeasonStage.SHOGATSU -> 30L
            SeasonStage.SETSUBUN -> 30L
            SeasonStage.RISSHUN -> 0L
        }
    }

    override fun stopSpawning() {
        spawningActive = false
        gateNegotiation.leaveStage()
    }

    private fun isShogatsuRaidActive(): Boolean =
        spawningActive && activeSpawningStage == SeasonStage.SHOGATSU &&
            sessionService.phase == GamePhase.ACTIVE && sessionService.currentStage == SeasonStage.SHOGATSU

    internal fun gateRound(player: Player): Long? =
        gateNegotiation.openRound.takeIf {
            isShogatsuRaidActive() && player.uniqueId in sessionService.getParticipants()
        }

    internal fun gateStatus(): GateStatus {
        gateNegotiation.syncSession(sessionService.sessionId)
        return gateNegotiation.status
    }

    internal fun setGateNegotiationEnabled(enabled: Boolean) {
        val cancelled = gateNegotiation.setEnabled(enabled)
        if (cancelled && isShogatsuRaidActive()) {
            stats?.gateResult(GateStatus.CANCELLED.label)
            announceGate("<yellow>門前交渉は中止。通常通り、野盗の襲撃が始まります。</yellow>")
        }
    }

    internal fun resetGateNegotiation() {
        gateNegotiation.syncSession(sessionService.sessionId)
        gateNegotiation.reset()
        if (isShogatsuRaidActive()) {
            gateNegotiation.enterShogatsu(stageElapsedTicks)
            if (gateNegotiation.enabled) {
                nextWaveTick = min(nextWaveTick, stageElapsedTicks + GateNegotiation.START_DELAY)
            }
        }
    }

    internal fun selectGateChoice(
        player: Player,
        round: Long,
        choice: GateChoice,
        consume: () -> Boolean
    ): GateSelection {
        if (gateRound(player) != round) return GateSelection.CLOSED
        val result = gateNegotiation.select(round, choice, stageElapsedTicks, consume)
        if (result != GateSelection.ACCEPTED) return result
        stats?.gateResult(when (choice) {
            GateChoice.OFFER_FOOD -> "料理を振る舞い、襲撃を遅らせた"
            GateChoice.INTIMIDATE -> "威嚇により野盗が増援を呼んだ"
            GateChoice.THROW_MOCHI -> "頭目に餅が命中し、先陣を足止め"
        })
        when (choice) {
            GateChoice.OFFER_FOOD -> announceGate("<gold>頭目は料理を受け取った。襲撃が35秒遅れ、襲撃開始から60秒間、野盗の柵破壊が弱まります。</gold>")
            GateChoice.INTIMIDATE -> announceGate("<gold>威嚇に応じ、野盗が増員して襲撃開始！ 正月の野盗から強化資材が多く手に入ります。</gold>")
            GateChoice.THROW_MOCHI -> announceGate(
                "<gold>べちっ！ 餅が頭目の顔面に直撃！ 最初の野盗一団は足が鈍り、口を開けた状態で接近します。</gold>",
                Sound.ENTITY_SLIME_SQUISH
            )
        }
        return result
    }

    private fun announceGate(message: String, sound: Sound? = null) {
        hudService.pushToast(mm.deserialize(message), ToastPriority.EVENT, 100L)
        if (sound != null) {
            val participants = sessionService.getParticipants()
            for (player in Bukkit.getOnlinePlayers()) {
                if (player.uniqueId in participants) player.playSound(player.location, sound, 1.0f, 0.85f)
            }
        }
    }

    override fun isBossAlive(): Boolean = getActiveEnemyCount(EnemyType.SNOW_ONI) > 0

    override fun getActiveEnemyCount(type: EnemyType?): Int {
        var count = 0
        for (world in Bukkit.getWorlds()) {
            for (entity in world.livingEntities) {
                if (entity.isDead) continue
                val enemyType = resolveEnemyType(entity) ?: continue
                if (type == null || enemyType == type) {
                    count++
                }
            }
        }
        return count
    }

    override fun despawnAllEnemies(sessionId: String?): Int {
        var removed = 0
        for ((id, bear) in defeatedBears.toMap()) {
            if (sessionId == null || sessionId == bear.session) {
                finishBear(id)
                removed++
            }
        }
        for (world in Bukkit.getWorlds()) {
            for (entity in world.livingEntities) {
                val pdc = entity.persistentDataContainer
                if (!pdc.has(PdcKeys.ENEMY_TYPE, PersistentDataType.STRING)) continue
                if (sessionId != null) {
                    val taggedSession = pdc.get(PdcKeys.SESSION_ID, PersistentDataType.STRING)
                    if (taggedSession != sessionId) continue
                }
                enemyRuntimeStates.remove(entity.uniqueId)
                displayFacade.removeEnemyNameplate(entity.uniqueId)
                modelBridge.detachModel(entity.uniqueId)
                entity.remove()
                removed++
            }
        }
        if (sessionId == null) {
            enemyRuntimeStates.clear()
        }
        blockBreakHits.clear()
        return removed
    }

    /**
     * 設置物を残したまま、セッション内の全敵・戦闘飛び道具・伸びるお餅 Display・敵ドロップアイテムを一括削除する。
     */
    fun clearAllCombatEntities(sessionId: String? = null, clearZones: Boolean = true, clearDrops: Boolean = true): Int {
        var removed = despawnAllEnemies(sessionId)
        for (world in Bukkit.getWorlds()) {
            for (entity in world.entities) {
                if (entity !is Projectile) continue
                val pdc = entity.persistentDataContainer
                if (!pdc.has(PdcKeys.PROJECTILE_ID, PersistentDataType.STRING)) continue
                if (sessionId != null) {
                    val taggedSession = pdc.get(PdcKeys.SESSION_ID, PersistentDataType.STRING)
                    if (taggedSession != sessionId) continue
                }
                displayFacade.removeProjectileDisplay(entity.uniqueId)
                entity.remove()
                removed++
            }
        }
        if (clearZones) {
            zundaZoneTracker.clear().forEach { displayFacade.removeZundaZoneVisual(it.id) }
        }
        if (clearDrops) removed += clearDroppedEnemyItems(sessionId)
        removed += displayFacade.clearCombatDisplays(sessionId)
        return removed
    }

    /**
     * 敵がドロップしてワールドに残っているアイテムを一括削除する。
     */
    fun clearDroppedEnemyItems(sessionId: String? = null): Int =
        Bukkit.getWorlds().sumOf { SessionDrops.clearEnemyDrops(it, sessionId) }

    private fun dropEnemyItem(world: World, location: Location, item: ItemStack) =
        SessionDrops.dropEnemyItem(world, location, item, sessionService.sessionId)

    fun getCombatStatusSnapshot(): CombatStatusSnapshot {
        var bears = 0
        var bandits = 0
        var snowOnis = 0
        var minions = 0
        var bossHp: Double? = null
        var bossMaxHp: Double? = null

        for (world in Bukkit.getWorlds()) {
            for (entity in world.livingEntities) {
                if (entity.isDead) continue
                when (resolveEnemyType(entity)) {
                    EnemyType.WINTER_BEAR -> bears++
                    EnemyType.BANDIT -> bandits++
                    EnemyType.SNOW_ONI -> {
                        snowOnis++
                        if (bossHp == null) {
                            bossHp = entity.health
                            bossMaxHp = entity.getAttribute(Attribute.MAX_HEALTH)?.value
                                ?: enemySettings[EnemyProfile.SNOW_ONI].maxHp
                        }
                    }
                    EnemyType.ONI_MINION -> minions++
                    null -> Unit
                }
            }
        }

        val elapsedSeconds = (stageElapsedTicks / 20L).toInt()
        val plan = CombatLogic.computeStageSpawnPlan(
            stage = sessionService.currentStage,
            playerCount = activePlayerCount,
            elapsedSeconds = elapsedSeconds,
            raidGraceSeconds = sessionService.activePresetEntry.raidGraceSeconds,
            scaling = config.presets.playerScaling
        )
        return CombatStatusSnapshot(
            activeStage = sessionService.currentStage,
            spawningActive = spawningActive,
            escalationTier = plan.escalationTier,
            totalEnemies = bandits + snowOnis + minions + bears,
            bearCount = bears,
            banditCount = bandits,
            snowOniCount = snowOnis,
            minionCount = minions,
            snowOniHp = bossHp,
            snowOniMaxHp = bossMaxHp,
            activeStretchingMochiCount = displayFacade.getActiveStretchingMochiCount()
        )
    }

    private fun tickCombatLoop() {
        applyPendingEnemySettings()
        if (isPaused) return
        if (sessionService.phase == GamePhase.ACTIVE) {
            val activeWorld = mapStageService.getWorld(sessionService.currentStage)
            val activeEnemies = if (activeWorld != null) {
                activeWorld.livingEntities.filter { !it.isDead && resolveEnemyType(it) != null }
            } else {
                emptyList()
            }
            tickWaveSpawning(activeWorld, activeEnemies)
            if (spawningActive && activeWorld != null && activeSpawningStage == sessionService.currentStage) {
                bearSpawner.check(activeWorld, activeSpawningStage, stageElapsedTicks, combatTick,
                    activeEnemies.filter { enemyRuntimeStates[it.uniqueId]?.bear != null }) {
                    spawnPoints().valid(EnemyType.WINTER_BEAR, config.mapAnchors, hearthRegion)
                }
            }
            kotatsuTrapService?.tickTraps(CombatBalance.AI_TICK_INTERVAL)
            allySummonService?.tickAllies(CombatBalance.AI_TICK_INTERVAL, activeEnemies)
            tickZundaZones(activeWorld, activeEnemies)
            tickEnemyAi(activeWorld, activeEnemies, allowBaseAttack = true)
            return
        }

        // ロビー等の非ACTIVEフェーズでもデバッグ召喚された敵の状態タイマー（開口5秒・餅詰まり・プレート消去・アニメ）を進める
        val debugEnemies = buildList {
            for (world in Bukkit.getWorlds()) {
                for (entity in world.livingEntities) {
                    if (!entity.isDead && resolveEnemyType(entity) != null) {
                        add(entity)
                    }
                }
            }
        }
        if (!zundaZoneTracker.isEmpty() || debugEnemies.isNotEmpty()) {
            val debugWorld = debugEnemies.firstOrNull()?.world
                ?: zundaZoneTracker.activeZones().firstOrNull()?.let { Bukkit.getWorld(it.worldName) }
            tickZundaZones(debugWorld, debugEnemies)
        }
        if (debugEnemies.isNotEmpty()) {
            tickEnemyAi(debugEnemies.first().world, debugEnemies, allowBaseAttack = false)
        }
    }

    private fun spawnZundaZone(center: Location, ownerId: UUID?, sessionId: String) {
        val world = center.world ?: return
        val ground = resolveGroundAnchor(center)
        val (zone, evicted) = zundaZoneTracker.addZone(
            worldName = world.name,
            x = ground.x,
            y = ground.y,
            z = ground.z,
            radius = CombatBalance.ZUNDA_ZONE_RADIUS,
            maxYDiff = CombatBalance.ZUNDA_ZONE_MAX_Y_DIFF,
            durationTicks = CombatBalance.ZUNDA_ZONE_DURATION_TICKS,
            ownerId = ownerId,
            sessionId = sessionId
        )
        evicted.forEach { displayFacade.removeZundaZoneVisual(it.id) }
        displayFacade.spawnZundaZoneVisual(zone.id, ground, zone.radius, sessionId)

        world.playSound(ground, Sound.ENTITY_SLIME_SQUISH, 1.0f, 0.95f)
        world.playSound(ground, Sound.BLOCK_SLIME_BLOCK_BREAK, 0.9f, 1.15f)
        world.spawnParticle(Particle.DUST, ground.clone().add(0.0, 0.25, 0.0), 22, 1.4, 0.2, 1.4, 0.0, zundaDustOptions)
        world.spawnParticle(Particle.ITEM_SLIME, ground.clone().add(0.0, 0.25, 0.0), 18, 1.3, 0.25, 1.3, 0.08)
    }

    private fun tickZundaZones(activeWorld: World?, activeEnemies: List<LivingEntity>) {
        val now = combatTick
        if (zundaZoneTracker.isEmpty() && enemyRuntimeStates.values.none { now < it.shockwaveZundaUntilTick }) {
            enemyRuntimeStates.values.forEach { state ->
                if (state.zundaStuckGraceTicks > 0L) {
                    state.zundaStuckGraceTicks = (state.zundaStuckGraceTicks - CombatBalance.AI_TICK_INTERVAL).coerceAtLeast(0L)
                }
            }
            return
        }
        val expired = zundaZoneTracker.tick(CombatBalance.AI_TICK_INTERVAL)
        expired.forEach { displayFacade.removeZundaZoneVisual(it.id) }

        // 稼働中ゾーンの軽量地面パーティクル再生
        for (zone in zundaZoneTracker.activeZones()) {
            val world = if (activeWorld != null && activeWorld.name == zone.worldName) {
                activeWorld
            } else {
                Bukkit.getWorld(zone.worldName)
            } ?: continue
            val center = Location(world, zone.x, zone.y + 0.15, zone.z)
            world.spawnParticle(Particle.DUST, center, 6, zone.radius * 0.48, 0.08, zone.radius * 0.48, 0.0, zundaDustOptions)
            world.spawnParticle(Particle.ITEM_SLIME, center, 3, zone.radius * 0.42, 0.08, zone.radius * 0.42, 0.02)
        }

        // ゾーン内の敵へ足止め＋DoT＋zunda_stuck猶予タイマー適用
        for (entity in activeEnemies) {
            if (entity.isDead || !entity.isValid) continue
            val type = resolveEnemyType(entity) ?: continue
            val state = enemyRuntimeStates[entity.uniqueId] ?: continue
            val loc = entity.location
            val containing = zundaZoneTracker.findContainingZone(loc.world.name, loc.x, loc.y, loc.z)
            val splashed = now < state.shockwaveZundaUntilTick
            val ownerId = if (splashed) state.shockwaveZundaOwner else containing?.ownerId
            val owner = ownerId?.let(Bukkit::getPlayer)?.takeIf { it.isOnline }
            if ((containing != null || splashed) &&
                state.bear?.let { owner != null && it.canEngage(owner) } != false) {
                applyZundaSlow(entity, state)
                if (type != EnemyType.SNOW_ONI && !isEnemyDisplaced(entity.uniqueId)) {
                    val v = entity.velocity
                    entity.velocity = Vector(v.x * 0.35, v.y, v.z * 0.35)
                }
                if (owner != null) {
                    damageEnemy(entity, zundaDotDamage(type), owner, provoke = false)
                } else {
                    damageEnemy(entity, zundaDotDamage(type), null, provoke = false)
                }
                if (entity.isValid && !entity.isDead) {
                    updateNameplate(entity, type)
                    val fxLoc = loc.clone().add(0.0, entity.height * 0.35, 0.0)
                    loc.world.playSound(fxLoc, Sound.ENTITY_SLIME_SQUISH_SMALL, 0.35f, 1.25f)
                    loc.world.spawnParticle(Particle.ITEM_SLIME, fxLoc, 3, 0.25, 0.2, 0.25, 0.02)
                }
            } else if (state.zundaStuckGraceTicks > 0L) {
                state.zundaStuckGraceTicks = (state.zundaStuckGraceTicks - CombatBalance.AI_TICK_INTERVAL).coerceAtLeast(0L)
            }
        }
    }

    private fun applyZundaSlow(entity: LivingEntity, state: EnemyRuntimeState) {
        state.zundaStuckGraceTicks = CombatBalance.ZUNDA_EXIT_GRACE_TICKS
        val amplifier = if (state.type == EnemyType.SNOW_ONI) 2 else 4
        entity.addPotionEffect(PotionEffect(PotionEffectType.SLOWNESS, 25, amplifier, false, false, false))
    }

    private fun zundaDotDamage(type: EnemyType): Double = if (type == EnemyType.SNOW_ONI) {
        CombatBalance.ZUNDA_ZONE_DOT_DAMAGE_BOSS
    } else {
        CombatBalance.ZUNDA_ZONE_DOT_DAMAGE_NORMAL
    }

    private fun countInSnapshot(enemies: List<LivingEntity>, type: EnemyType): Int =
        enemies.count { !it.isDead && resolveEnemyType(it) == type }

    private fun tickWaveSpawning(activeWorld: World?, activeEnemies: List<LivingEntity>) {
        if (!spawningActive || sessionService.phase != GamePhase.ACTIVE) return
        val shogatsuRaid = isShogatsuRaidActive()
        val world = mapStageService.getWorld(activeSpawningStage)
        if (world == null && !shogatsuRaid) return
        stageElapsedTicks += CombatBalance.AI_TICK_INTERVAL
        if (shogatsuRaid) {
            when (gateNegotiation.advance(stageElapsedTicks)) {
                GateStatus.OPEN -> {
                    stats?.gateResult("交渉未成立")
                    announceGate(
                        "<gold>門前に吹雪の野盗の頭目が現れた！拠点管理盤または /winter negotiate で交渉せよ！</gold>",
                        Sound.BLOCK_BELL_RESONATE
                    )
                }
                GateStatus.TIMED_OUT -> {
                    stats?.gateResult(GateStatus.TIMED_OUT.label)
                    announceGate("<yellow>交渉時間切れ。通常通り、野盗の襲撃が始まります。</yellow>")
                }
                else -> Unit
            }
            if (!gateNegotiation.allowsWave(stageElapsedTicks)) return
        }
        if (world == null) return
        val useSnapshot = activeWorld == world

        val players = activePlayerCount
        val scaler = enemySettings.spawning
        val elapsedSeconds = (stageElapsedTicks / 20L).toInt()
        val plan = CombatLogic.computeStageSpawnPlan(
            stage = activeSpawningStage,
            playerCount = 1,
            elapsedSeconds = elapsedSeconds,
            raidGraceSeconds = sessionService.activePresetEntry.raidGraceSeconds,
            scaling = config.presets.playerScaling.copy(minPlayers = 1)
        )

        // 第3節: 雪鬼ボス出現（1体のみ）
        if (activeSpawningStage == SeasonStage.SETSUBUN && !snowOniSpawnedThisStage && stageElapsedTicks >= 20L) {
            val spawned = spawnRegistered(EnemyType.SNOW_ONI, world)
            if (spawned != null) {
                snowOniSpawnedThisStage = true
                val bossLoc = spawned.location
                plugin.logger.info(
                    "[CombatService] 雪鬼出現: loc=(${bossLoc.blockX},${bossLoc.blockY},${bossLoc.blockZ}) world=${world.name}"
                )
                hudService.pushToast(
                    mm.deserialize("<aqua><bold>極寒の元凶『雪鬼』が現れた！</bold></aqua>"),
                    ToastPriority.CRITICAL,
                    100L
                )
                for (player in Bukkit.getOnlinePlayers()) {
                    player.playSound(player.location, Sound.ENTITY_WARDEN_ROAR, 1.0f, 0.75f)
                    player.playSound(player.location, Sound.ENTITY_WITHER_SPAWN, 0.65f, 0.8f)
                }
            }
        }

        val waveDue = lastWaveTick?.let { it + scaler.intervalTicks(plan.waveIntervalTicks, players) } ?: nextWaveTick
        if (stageElapsedTicks < waveDue) return
        lastWaveTick = stageElapsedTicks
        val available = (scaler.concurrentLimit(players) - getActiveEnemyCount()).coerceAtLeast(0)
        if (available == 0) return

        when (activeSpawningStage) {
            SeasonStage.SHIWASU -> {
                val safeLocs = candidates(EnemyType.BANDIT)
                if (safeLocs.isEmpty()) return
                val toSpawn = min(scaler.waveSize(plan.waveBanditCount, players), available)
                if (toSpawn > 0) {
                    var spawnedCount = 0
                    var lastLoc: Location? = null
                    repeat(toSpawn) {
                        val loc = safeLocs.drawSpawn()?.toLocation(world) ?: return@repeat
                        if (createEnemy(EnemyType.BANDIT, loc) != null) {
                            spawnedCount++
                            lastLoc = loc
                        }
                    }
                    lastLoc?.let {
                        plugin.logger.info("[CombatService] ウェーブ出現: stage=SHIWASU type=BANDIT count=$spawnedCount loc=(${it.blockX},${it.blockY},${it.blockZ})")
                    }
                }
            }
            SeasonStage.SHOGATSU -> {
                val safeLocs = candidates(EnemyType.BANDIT)
                if (safeLocs.isEmpty()) return
                val extraBandits = if (gateNegotiation.bonusBandits) 1 else 0
                val toSpawn = min(scaler.waveSize(plan.waveBanditCount + extraBandits, players), available)
                val ambush = gateNegotiation.firstWaveAmbush
                if (toSpawn > 0) {
                    var spawnedCount = 0
                    var lastLoc: Location? = null
                    repeat(toSpawn) {
                        val loc = safeLocs.drawSpawn()?.toLocation(world) ?: return@repeat
                        val enemy = createEnemy(EnemyType.BANDIT, loc)
                        if (enemy != null) {
                            spawnedCount++
                            lastLoc = loc
                            if (ambush && enemy is Mob) {
                                enemyRuntimeStates[enemy.uniqueId]?.let {
                                    enterMouthOpen(enemy, EnemyType.BANDIT, it, durationTicks = 70L)
                                }
                            }
                        }
                    }
                    lastLoc?.let {
                        plugin.logger.info("[CombatService] ウェーブ出現: stage=SHOGATSU type=BANDIT count=$spawnedCount loc=(${it.blockX},${it.blockY},${it.blockZ})")
                    }
                    if (spawnedCount > 0) {
                        gateNegotiation.markFirstWaveSpawned()
                        hudService.pushToast(
                            mm.deserialize("<yellow>野盗の一団が接近！（${spawnedCount}体）</yellow>"),
                            ToastPriority.EVENT,
                            70L
                        )
                        for (player in world.players) {
                            player.playSound(player.location, Sound.EVENT_RAID_HORN, 0.8f, 1.1f)
                        }
                    }
                }
            }
            SeasonStage.SETSUBUN -> {
                val bossAlive = if (useSnapshot) countInSnapshot(activeEnemies, EnemyType.SNOW_ONI) > 0 else isBossAlive()
                if (!bossAlive) return
                if (plan.escalationTier > lastAnnouncedEscalationTier) {
                    lastAnnouncedEscalationTier = plan.escalationTier
                    hudService.pushToast(
                        mm.deserialize("<gold>吹雪が激化し、敵の攻勢が強まっている！（圧力 Lv.${plan.escalationTier}）</gold>"),
                        ToastPriority.EVENT,
                        70L
                    )
                }

                val banditLocs = candidates(EnemyType.BANDIT)
                val minionLocs = candidates(EnemyType.ONI_MINION)
                val total = min(scaler.waveSize(plan.waveBanditCount + plan.waveMinionCount, players), available)
                val minionShare = when {
                    minionLocs.isEmpty() -> 0
                    banditLocs.isEmpty() -> min(plan.waveMinionCount, total)
                    else -> min(plan.waveMinionCount, total / 2)
                }
                val banditsToSpawn = total - minionShare
                if (banditLocs.isNotEmpty() && banditsToSpawn > 0) {
                    var spawned = 0
                    repeat(banditsToSpawn) {
                        val loc = banditLocs.drawSpawn()?.toLocation(world) ?: return@repeat
                        if (createEnemy(EnemyType.BANDIT, loc) != null) spawned++
                    }
                    if (spawned > 0) plugin.logger.info("[CombatService] ウェーブ出現: stage=SETSUBUN type=BANDIT count=$spawned")
                }

                if (minionShare > 0) {
                    var spawned = 0
                    repeat(minionShare) {
                        val loc = minionLocs.drawSpawn()?.toLocation(world) ?: return@repeat
                        if (createEnemy(EnemyType.ONI_MINION, loc) != null) spawned++
                    }
                    if (spawned > 0) plugin.logger.info("[CombatService] ウェーブ出現: stage=SETSUBUN type=ONI_MINION count=$spawned")
                }
            }
            SeasonStage.RISSHUN -> Unit
        }
    }

    private fun tickEnemyAi(
        activeWorld: World?,
        activeEnemies: List<LivingEntity>,
        allowBaseAttack: Boolean = true
    ) {
        // 死去・消滅した敵のランタイム状態を掃除
        val stale = enemyRuntimeStates.keys.filter { uuid ->
            val entity = Bukkit.getEntity(uuid)
            entity == null || !entity.isValid || entity.isDead
        }
        for (id in stale) {
            if (enemyRuntimeStates[id]?.bear != null) forgetBear(id)
            else enemyRuntimeStates.remove(id)
        }

        val currentStage = sessionService.currentStage
        val world = activeWorld ?: return
        val hearthLoc = config.mapAnchors.hearth.toLocation(world)
        if (activeEnemies.isEmpty()) return
        val pathBudget = EnemyPathBudget()
        val start = ((combatTick / CombatBalance.AI_TICK_INTERVAL) % activeEnemies.size).toInt()
        for (offset in activeEnemies.indices) {
            val entity = activeEnemies[(start + offset) % activeEnemies.size]
            if (entity.isDead) continue
            val type = resolveEnemyType(entity) ?: continue
            val state = enemyRuntimeStates.getOrPut(entity.uniqueId) {
                restoredRuntimeState(entity, type)
            }

            if (type == EnemyType.SNOW_ONI && !entity.isSilent) {
                entity.isSilent = true
            }
            val intentionalBurnUntil = entity.persistentDataContainer.get(
                CombatBalance.KEY_INTENTIONAL_BURN_UNTIL,
                PersistentDataType.LONG
            ) ?: Long.MIN_VALUE
            if (CombatLogic.shouldExtinguishEnemyFire(
                    hasSessionId = entity.persistentDataContainer.has(PdcKeys.SESSION_ID, PersistentDataType.STRING),
                    currentFireTicks = entity.fireTicks,
                    intentionalBurnUntilTick = intentionalBurnUntil,
                    currentTick = combatTick
                )
            ) {
                entity.fireTicks = 0
            }

            val mob = entity as? Mob ?: continue
            if (type == EnemyType.WINTER_BEAR) {
                if (state.bear?.think(combatTick, pathBudget, state.zundaStuckGraceTicks > 0L, allowBaseAttack) != true) {
                    removeBear(entity)
                }
                continue
            }
            if (state.oneShotAnimTicks > 0L) {
                state.oneShotAnimTicks = (state.oneShotAnimTicks - CombatBalance.AI_TICK_INTERVAL).coerceAtLeast(0L)
            }

            if (kotatsuTrapService?.isEnemySleeping(mob.uniqueId) == true) {
                state.navigation.stop(mob)
                playEnemyStateAnim(mob, state, "stun", loop = true)
                continue
            }

            if (allowBaseAttack &&
                (state.actionState == EnemyActionState.NORMAL || state.actionState == EnemyActionState.ATTACKING)) {
                state.mouthOpenCooldownTicks -= CombatBalance.AI_TICK_INTERVAL
                state.boulderCooldownTicks -= CombatBalance.AI_TICK_INTERVAL
                state.summonCooldownTicks -= CombatBalance.AI_TICK_INTERVAL
                state.jumpCooldownTicks = (state.jumpCooldownTicks - CombatBalance.AI_TICK_INTERVAL).coerceAtLeast(0L)
                state.assaultJumpCooldownTicks = (state.assaultJumpCooldownTicks - CombatBalance.AI_TICK_INTERVAL).coerceAtLeast(0L)
            }
            if (state.actionState != EnemyActionState.NORMAL &&
                state.actionState != EnemyActionState.MOUTH_STUFFED_STUN && state.actionState != EnemyActionState.MOUTH_OPEN) continue

            if (state.actionState == EnemyActionState.MOUTH_STUFFED_STUN) {
                state.stateRemainingTicks -= CombatBalance.AI_TICK_INTERVAL
                state.mouthStuffedElapsedTicks += CombatBalance.AI_TICK_INTERVAL
                mob.target = null
                mob.pathfinder.stopPathfinding()
                val v = mob.velocity
                mob.velocity = Vector(0.0, v.y, 0.0)
                mob.addPotionEffect(PotionEffect(PotionEffectType.SLOWNESS, 15, 6, false, false, false))
                mob.addPotionEffect(PotionEffect(PotionEffectType.WEAKNESS, 15, 4, false, false, false))

                // 吐き出す動作（1秒）が最後まで見える時間を残して始める
                if (state.stateRemainingTicks <= 20L) {
                    playEnemyStateAnim(mob, state, "mochi_spit", loop = null)
                } else if (type == EnemyType.SNOW_ONI && state.mouthStuffedElapsedTicks == 10L && state.modelDef?.animation("mochi_cheeks_expand") != null) {
                    playEnemyStateAnim(mob, state, "mochi_cheeks_expand", loop = null)
                } else if (state.mouthStuffedElapsedTicks >= (if (type == EnemyType.SNOW_ONI) 20L else 10L)) {
                    playEnemyStateAnim(mob, state, "mochi_choke_loop", loop = true)
                }

                val faceLoc = resolveMouthFxLocation(mob, state)
                mob.world.playSound(faceLoc, Sound.ENTITY_SLIME_SQUISH, 0.55f, 1.4f)
                mob.world.spawnParticle(Particle.CLOUD, faceLoc, 3, 0.25, 0.18, 0.25, 0.02)
                mob.world.spawnParticle(Particle.SNOWFLAKE, faceLoc, 4, 0.28, 0.22, 0.28, 0.03)

                if (state.stateRemainingTicks <= 0L) {
                    state.actionState = EnemyActionState.NORMAL
                    state.stateRemainingTicks = 0L
                    state.mouthStuffedElapsedTicks = 0L
                    state.mouthOpenCooldownTicks = nextBanditMouthOpenInterval()
                    displayFacade.removeMochiCheeks(mob.uniqueId)
                    playEnemyStateAnim(mob, state, "mochi_recover", loop = null, forceRestart = true, protectTicks = 20L)
                    state.skillHoldUntilTick = combatTick + state.oneShotAnimTicks
                }
                continue
            }

            if (state.actionState == EnemyActionState.MOUTH_OPEN) {
                state.stateRemainingTicks -= CombatBalance.AI_TICK_INTERVAL
                state.mouthOpenElapsedTicks += CombatBalance.AI_TICK_INTERVAL
                mob.target = null
                mob.pathfinder.stopPathfinding()
                findNearestDefender(mob.location, 32.0)?.let { faceLocation(mob, it.location) }
                val openStartTicks = if (type == EnemyType.SNOW_ONI) 20L else 10L
                if (state.mouthOpenElapsedTicks >= openStartTicks) {
                    playEnemyStateAnim(mob, state, "mouth_open_loop", loop = true)
                }
                val mouthLoc = resolveMouthFxLocation(mob, state)
                mob.world.spawnParticle(
                    if (type == EnemyType.SNOW_ONI) Particle.SNOWFLAKE else Particle.CLOUD,
                    mouthLoc,
                    4,
                    0.2,
                    0.15,
                    0.2,
                    0.02
                )

                if (state.stateRemainingTicks <= 0L) {
                    state.actionState = EnemyActionState.NORMAL
                    state.stateRemainingTicks = 0L
                    state.mouthOpenElapsedTicks = 0L
                    displayFacade.removeEnemyAlertPlate(mob.uniqueId)
                    if (type == EnemyType.SNOW_ONI) {
                        val skill = state.pendingOniSkill
                        val pendingTarget = state.pendingOniTargetLoc
                        state.pendingOniSkill = null
                        state.pendingOniTargetLoc = null
                        when (skill) {
                            SnowOniWindupSkill.BOULDER -> {
                                val speed = EnemyAnimationTiming.WINDUP_THROW_SPEED
                                playEnemyStateAnim(mob, state, "snowball_throw", loop = null, forceRestart = true, protectTicks = 20L, speed = speed)
                                // 雪玉は、手を離れる瞬間に出す
                                state.quickThrowTargetLoc = pendingTarget ?: hearthLoc.clone().add(0.0, 1.0, 0.0)
                                state.quickThrowFireTick = combatTick + EnemyAnimationTiming.releaseDelay(speed)
                            }
                            SnowOniWindupSkill.SUMMON -> {
                                playEnemyStateAnim(mob, state, "roar_start", loop = null, forceRestart = true, protectTicks = 20L)
                                summonOniMinions(mob)
                            }
                            null -> playEnemyStateAnim(mob, state, "mouth_open_end", loop = null, forceRestart = true, protectTicks = 10L)
                        }
                    } else {
                        playEnemyStateAnim(mob, state, "mouth_open_end", loop = null, forceRestart = true, protectTicks = 10L)
                        state.mouthOpenCooldownTicks = nextBanditMouthOpenInterval()
                    }
                }
                continue
            }

            if (!allowBaseAttack) {
                playLocomotion(mob, state)
                continue
            }

            when (type) {
                EnemyType.WINTER_BEAR -> continue
                EnemyType.BANDIT, EnemyType.ONI_MINION -> {
                    if (kotatsuTrapService?.tryAttractOrCapture(mob, type) { destination ->
                            steerSmallEnemy(mob, state, destination, emptyList(), 1.15, pathBudget)
                        } == true) {
                        state.navigation.stall.sample(mob.location.toAnchor(), moving = false)
                        continue
                    }
                    if (type == EnemyType.BANDIT) {
                        if (state.mouthOpenCooldownTicks <= 0L && findNearestDefender(mob.location, 24.0) != null) {
                            enterMouthOpen(mob, type, state, combatTuning.banditMouthOpenDurationTicks)
                            continue
                        }
                    }
                }
                EnemyType.SNOW_ONI -> {
                    kotatsuTrapService?.checkAndSmashBySnowOni(mob)
                    tickSnowOniSkills(mob, state)
                    if (state.actionState != EnemyActionState.NORMAL) continue
                    // 投げ終わるまではその場で投擲モーションを見せる（足が滑らず、途中で別の攻撃もしない）
                    if (state.quickThrowFireTick != null) {
                        holdEnemy(mob, state)
                        continue
                    }
                }
            }
            advanceEnemy(mob, state, pathBudget, attackBase = type != EnemyType.BANDIT || currentStage != SeasonStage.SHIWASU)
            if (state.actionState == EnemyActionState.NORMAL) playLocomotion(mob, state)
        }
    }

    private val DEATH_TICKS = 20L

    private fun playLocomotion(mob: Mob, state: EnemyRuntimeState) {
        if (state.oneShotAnimTicks > 0L) return
        val slowed = isMovementRestricted(mob, state)
        val key = when {
            state.zundaStuckGraceTicks > 0L && state.modelDef?.animation("zunda_stuck") != null -> "zunda_stuck"
            slowed && state.modelDef?.animation("mochi_stuck") != null -> "mochi_stuck"
            state.pursuit.travel == EnemyTravel.CHASING_PLAYER && !slowed -> state.pursuit.travel.animation
            state.navigation.isSteeringDirectly || mob.pathfinder.hasPath() -> EnemyTravel.MARCHING.animation
            else -> "idle"
        }
        if (key == "idle") {
            state.idleTicks += CombatBalance.AI_TICK_INTERVAL
            if (state.moving && state.idleTicks < EnemyAnimationTiming.IDLE_SETTLE_TICKS) return
        } else {
            state.idleTicks = 0L
        }
        state.moving = key != "idle"
        playEnemyStateAnim(mob, state, key, loop = true)
    }

    private fun tickSnowOniSkills(mob: Mob, state: EnemyRuntimeState) {
        // 投擲中と、着地・餅からの復帰の動作中は、次の技を始めない
        if (state.quickThrowFireTick != null || combatTick < state.skillHoldUntilTick) return
        val region = hearthRegion
        val surfaceTarget = region.nearestSurfacePoint(mob.location).toLocation(mob.world)
        val canOpenMouth = state.mouthOpenCooldownTicks <= 0L

        // パターン1: 大囲炉裏・防衛プレイヤーへの高速巨大雪塊投擲
        // 開口クールダウン完了時のみ咆哮開口（妨害チャンス）、それ以外は素早く通常投擲する。
        if (state.boulderCooldownTicks <= 0L) {
            val hearthDist = region.distanceToSurface(mob.location)
            val nearestDefender = findNearestDefender(mob.location, 32.0)
            if (hearthDist <= 46.0 || nearestDefender != null) {
                state.boulderCooldownTicks = combatTuning.snowOniBoulderCooldownTicks
                val aimDefender = nearestDefender != null &&
                    nearestDefender.location.distanceSquared(mob.location) <= 26.0 * 26.0 &&
                    Random.nextDouble() < 0.50
                val targetLoc = if (aimDefender) {
                    nearestDefender.location.clone().add(0.0, 1.0, 0.0)
                } else {
                    surfaceTarget.clone().add(0.0, 1.0, 0.0)
                }
                if (canOpenMouth) {
                    state.mouthOpenCooldownTicks = nextSnowOniMouthOpenInterval()
                    enterMouthOpen(
                        mob = mob,
                        type = EnemyType.SNOW_ONI,
                        state = state,
                        durationTicks = combatTuning.snowOniMouthOpenDurationTicks,
                        skill = SnowOniWindupSkill.BOULDER,
                        targetLoc = targetLoc
                    )
                } else {
                    faceLocation(mob, targetLoc)
                    val speed = EnemyAnimationTiming.speedToFit(
                        EnemyAnimationTiming.SNOWBALL_RELEASE_TICKS,
                        EnemyAnimationTiming.SNOWBALL_RELEASE_TICKS,
                        combatTuning.snowOniBoulderWindupTicks
                    )
                    playEnemyStateAnim(mob, state, "snowball_throw", loop = null, forceRestart = true, protectTicks = combatTuning.snowOniBoulderWindupTicks, speed = speed)
                    mob.world.playSound(mob.location, Sound.ENTITY_IRON_GOLEM_ATTACK, 0.9f, 0.65f)
                    state.quickThrowTargetLoc = targetLoc
                    state.quickThrowFireTick = combatTick + combatTuning.snowOniBoulderWindupTicks
                }
                return
            }
        }

        // パターン3: 一定間隔で子分召喚（開口クールダウン完了時のみ咆哮開口）
        if (state.summonCooldownTicks <= 0L) {
            state.summonCooldownTicks = combatTuning.snowOniSummonCooldownTicks
            if (oniSummonCount() > 0) {
                if (canOpenMouth) {
                    state.mouthOpenCooldownTicks = nextSnowOniMouthOpenInterval()
                    enterMouthOpen(
                        mob = mob,
                        type = EnemyType.SNOW_ONI,
                        state = state,
                        durationTicks = combatTuning.snowOniMouthOpenDurationTicks,
                        skill = SnowOniWindupSkill.SUMMON
                    )
                } else {
                    playEnemyStateAnim(mob, state, "roar_start", loop = null, forceRestart = true, protectTicks = 16L, speed = 1.4f)
                    summonOniMinions(mob)
                }
                return
            }
        }
    }

    private fun oniSummonCount(): Int {
        val players = activePlayerCount
        val scaler = enemySettings.spawning
        val available = (scaler.concurrentLimit(players) - getActiveEnemyCount()).coerceAtLeast(0)
        return min(scaler.summonCount(1, players), available)
    }

    private fun summonOniMinions(mob: Mob) {
        val summonCount = oniSummonCount()
        if (summonCount <= 0) return
        val world = mob.world
        world.playSound(mob.location, Sound.ENTITY_EVOKER_PREPARE_SUMMON, 0.95f, 1.2f)
        world.spawnParticle(Particle.SNOWFLAKE, mob.location.clone().add(0.0, 1.5, 0.0), 30, 1.2, 0.9, 1.2, 0.05)
        repeat(summonCount) { idx ->
            val angle = 2.0 * Math.PI * idx / summonCount
            val spawnLoc = mob.location.clone().add(Math.cos(angle) * 2.0, 0.0, Math.sin(angle) * 2.0)
            if (isSpawnChunkReady(world, spawnLoc) &&
                spawnLoc.block.type.isAir && spawnLoc.clone().add(0.0, 1.0, 0.0).block.type.isAir
            ) {
                createEnemy(EnemyType.ONI_MINION, spawnLoc)
            }
        }
    }

    private fun enterMouthOpen(
        mob: Mob,
        type: EnemyType,
        state: EnemyRuntimeState,
        durationTicks: Long,
        skill: SnowOniWindupSkill? = null,
        targetLoc: Location? = null
    ) {
        if (type == EnemyType.WINTER_BEAR) return
        holdEnemy(mob, state)
        state.pendingStrike = null
        state.quickThrowFireTick = null
        state.quickThrowTargetLoc = null
        state.actionState = EnemyActionState.MOUTH_OPEN
        state.stateRemainingTicks = durationTicks
        state.mouthOpenElapsedTicks = 0L
        state.pendingOniSkill = skill
        state.pendingOniTargetLoc = targetLoc
        mob.target = null
        mob.pathfinder.stopPathfinding()
        mob.addPotionEffect(PotionEffect(PotionEffectType.SLOWNESS, durationTicks.toInt() + 10, 4, false, false, false))
        findNearestDefender(mob.location, 32.0)?.let { faceLocation(mob, it.location) }
        playEnemyStateAnim(mob, state, "mouth_open_start", loop = null, forceRestart = true, protectTicks = 12L)

        val plateText = when (type) {
            EnemyType.WINTER_BEAR -> return
            EnemyType.BANDIT -> mm.deserialize("<yellow><bold>[あーん！ 今だ口を狙え！]</bold></yellow>")
            EnemyType.SNOW_ONI -> when (skill) {
                SnowOniWindupSkill.BOULDER -> mm.deserialize("<yellow><bold>[咆哮！ 雪塊投擲！ 口を狙って阻止せよ！]</bold></yellow>")
                SnowOniWindupSkill.SUMMON -> mm.deserialize("<yellow><bold>[咆哮！ 子分召喚！ 口を狙って阻止せよ！]</bold></yellow>")
                null -> mm.deserialize("<aqua><bold>[咆哮！ 今だ口を狙え！]</bold></aqua>")
            }
            EnemyType.ONI_MINION -> mm.deserialize("<yellow><bold>[あーん！ 今だ口を狙え！]</bold></yellow>")
        }
        displayFacade.showEnemyAlertPlate(
            target = mob,
            text = plateText,
            sessionId = sessionService.sessionId,
            maxDurationTicks = durationTicks.toInt() + 10,
            visualHeightHint = if (type == EnemyType.SNOW_ONI) mob.height else mob.height
        )

        val mouthLoc = resolveMouthFxLocation(mob, state)
        if (type == EnemyType.SNOW_ONI) {
            mob.world.playSound(mob.location, Sound.BLOCK_NOTE_BLOCK_BASEDRUM, 1.0f, 0.48f)
            mob.world.playSound(mob.location, Sound.ENTITY_WARDEN_ROAR, 0.85f, 0.85f)
            mob.world.spawnParticle(Particle.SNOWFLAKE, mouthLoc, 24, 0.9, 0.6, 0.9, 0.06)
        } else {
            mob.world.playSound(mob.location, Sound.ENTITY_VINDICATOR_CELEBRATE, 0.9f, 1.35f)
            mob.world.spawnParticle(Particle.CLOUD, mouthLoc, 8, 0.25, 0.2, 0.25, 0.03)
        }
    }

    /**
     * 周囲の野盗・雪鬼を強制的に MOUTH_OPEN 状態へ移行させる（デバッグコマンド用）。
     */
    fun forceOpenNearbyEnemies(
        origin: Location,
        radius: Double = 32.0,
        durationTicks: Long = CombatBalance.FORCE_OPEN_DURATION_TICKS
    ): Int {
        val world = origin.world ?: return 0
        val radiusSq = radius * radius
        var count = 0
        for (entity in world.livingEntities) {
            if (entity.isDead) continue
            val type = resolveEnemyType(entity) ?: continue
            if (type != EnemyType.BANDIT && type != EnemyType.SNOW_ONI) continue
            if (entity.location.distanceSquared(origin) > radiusSq) continue
            val mob = entity as? Mob ?: continue
            if (kotatsuTrapService?.isEnemySleeping(mob.uniqueId) == true) continue
            val state = enemyRuntimeStates.getOrPut(entity.uniqueId) {
                restoredRuntimeState(entity, type)
            }
            if (state.actionState != EnemyActionState.NORMAL && state.actionState != EnemyActionState.MOUTH_OPEN) continue
            enterMouthOpen(mob, type, state, durationTicks)
            count++
        }
        return count
    }

    private fun throwSnowBoulder(boss: Mob, targetLoc: Location) {
        val startOrigin = boss.location.clone().add(0.0, (boss.height * 0.55).coerceAtLeast(1.5), 0.0)
        val raw = targetLoc.toVector().subtract(startOrigin.toVector())
        val dist = raw.length()
        if (!dist.isFinite() || dist < 0.25) return

        val dir = raw.clone().multiply(1.0 / dist)
        val forwardOffset = boss.width * 0.65 + 1.0
        val launchPos = startOrigin.clone().add(dir.multiply(forwardOffset))
        val aimRaw = targetLoc.toVector().subtract(launchPos.toVector())
        val aimDist = aimRaw.length()
        if (!aimDist.isFinite() || aimDist < 0.25) return
        val horizDist = sqrt(aimRaw.x * aimRaw.x + aimRaw.z * aimRaw.z)
        val boulderSpeed = combatTuning.snowOniBoulderSpeed
        val velocity = aimRaw.multiply(boulderSpeed / aimDist)
            .add(Vector(0.0, min(0.24, horizDist * (0.015 / boulderSpeed)), 0.0))

        WeaponDebug.trace { "[Anim] t=$combatTick SNOW_ONI boulder-spawn" }
        boss.swingMainHand()
        boss.world.playSound(boss.location, Sound.ENTITY_IRON_GOLEM_ATTACK, 1.0f, 0.65f)
        boss.world.playSound(boss.location, Sound.BLOCK_NOTE_BLOCK_BASEDRUM, 0.9f, 0.55f)

        val boulder = boss.world.spawn(launchPos, Snowball::class.java) { proj ->
            proj.shooter = boss
            proj.item = org.bukkit.inventory.ItemStack.of(Material.PACKED_ICE)
            proj.velocity = velocity
            // 見た目は雪玉モデルだけにする（バニラの氷塊が重なって二重に見えないように）
            proj.isVisibleByDefault = false
            proj.persistentDataContainer.set(
                PdcKeys.SESSION_ID,
                PersistentDataType.STRING,
                sessionService.sessionId
            )
            proj.persistentDataContainer.set(
                PdcKeys.PROJECTILE_ID,
                PersistentDataType.STRING,
                CombatBalance.PROJECTILE_ONI_BOULDER
            )
        }
        displayFacade.attachProjectileDisplay(
            projectile = boulder,
            blockData = Material.PACKED_ICE.createBlockData(),
            scale = 1.35f,
            sessionId = sessionService.sessionId,
            trailSnow = true,
            modelBindingKey = "oni_snow_boulder"
        )
    }


    private fun eligibleDefender(player: Player, mob: Mob): Boolean =
        player.world == mob.world && !player.isDead && player.gameMode != GameMode.CREATIVE &&
            player.gameMode != GameMode.SPECTATOR &&
            !temperatureService.isFrozen(player.uniqueId) &&
            !isDownedProvider(player.uniqueId) &&
            !(resolveEnemyType(mob) == EnemyType.BANDIT && sessionService.currentStage == SeasonStage.SHIWASU &&
                mapStageService.resolveZone(player.location) != ZoneId.CITY)

    private fun acquireDefender(mob: Mob, state: EnemyRuntimeState, player: Player, attacked: Boolean) {
        state.bear?.let {
            if (attacked) it.provoke(player, combatTick)
            return
        }
        if (!eligibleDefender(player, mob)) return
        val previous = state.pursuit.target
        if (!state.pursuit.acquire(player.uniqueId, combatTick, mob.location.distance(player.location),
                attacked || mob.hasLineOfSight(player), attacked)) return
        if (previous != player.uniqueId) state.navigation.replan()
        if (previous == null && combatTick >= state.nextDiscoverySound) {
            state.nextDiscoverySound = combatTick + EnemyTactics.DISCOVERY_SOUND_TICKS
            mob.world.playSound(mob.location, Sound.ENTITY_VINDICATOR_CELEBRATE, 0.65f, 1.5f)
        }
    }

    private fun updatePursuit(mob: Mob, state: EnemyRuntimeState): Player? {
        val tracked = state.pursuit.target?.let(Bukkit::getPlayer)
        if (tracked != null && eligibleDefender(tracked, mob) &&
            state.pursuit.retain(combatTick, mob.location.distance(tracked.location), mob.hasLineOfSight(tracked))) {
            return tracked
        }
        state.pursuit.retain(combatTick, Double.POSITIVE_INFINITY, false)
        val origin = mob.location
        val found = mob.world.players.asSequence()
            .filter { eligibleDefender(it, mob) && it.location.distanceSquared(origin) <= EnemyTactics.DISCOVERY_RANGE * EnemyTactics.DISCOVERY_RANGE }
            .sortedBy { it.location.distanceSquared(origin) }
            .firstOrNull(mob::hasLineOfSight)
        if (found != null) acquireDefender(mob, state, found, attacked = false)
        return found
    }

    private fun advanceEnemy(mob: Mob, state: EnemyRuntimeState, pathBudget: EnemyPathBudget, attackBase: Boolean) {
        val type = state.type
        if (type == EnemyType.WINTER_BEAR) return
        val boss = type == EnemyType.SNOW_ONI
        val player = updatePursuit(mob, state)
        val here = mob.location
        val surface = hearthRegion.nearestSurfacePoint(here).toLocation(mob.world)
        val range = if (boss) combatTuning.snowOniHearthMeleeRange else if (type == EnemyType.BANDIT) 2.2 else 2.0
        val playerRange = if (boss) combatTuning.snowOniPlayerMeleeRange else 2.6
        val canAttackNow = combatTick >= state.nextAttackReadyTick
        if (canAttackNow && player != null && here.distanceSquared(player.location) <= playerRange * playerRange && mob.hasLineOfSight(player)) {
            val move = if (boss) selectOniStrike(mob, state, here.distanceSquared(player.location)) else EnemyStrike.LIGHT
            startStrike(mob, state, move, StrikeTarget.Defender(player.uniqueId), player.location, attackBase)
            return
        }
        if (canAttackNow && player == null && attackBase && hearthRegion.distanceToSurface(here) <= range) {
            val block = findBlockingObstacle(mob, surface, boss)
            val target = block?.let { StrikeTarget.Barrier(it) } ?: StrikeTarget.Hearth
            val aim = block?.toLocation(mob.world)?.add(0.5, 0.5, 0.5) ?: surface
            startStrike(mob, state, if (boss) EnemyStrike.SWEEP else EnemyStrike.HEAVY, target, aim, true)
            return
        }
        val goal = when {
            player != null -> player.location
            !attackBase -> state.homeLocation
            boss -> surface
            hearthRegion.horizontalDistanceToSurface(here.x, here.z) >= EnemyTactics.ROUTE_SPLIT -> surface
            else -> hearthRegion.nearestOuterApproachPoint(here.x, here.y, here.z,
                outwardOffset = 0.75).toLocation(mob.world)
        }
        if (!attackBase && player == null && here.distanceSquared(goal) <= 4.0) {
            state.navigation.stop(mob)
            return
        }
        val slowed = isMovementRestricted(mob, state)
        val running = player != null && !slowed
        val pathSpeed = if (running) 1.05 else EnemyTactics.MARCH_PATH_SPEED
        val parameters = enemySettings[state.profile]
        val moveSpeed = if (running) parameters.runSpeed else parameters.walkSpeed
        mob.getAttribute(Attribute.MOVEMENT_SPEED)?.baseValue = moveSpeed
        if (boss && !slowed && combatTick >= state.nextFootstepSoundTick) {
            state.nextFootstepSoundTick = combatTick + 16L
            mob.world.playSound(here, Sound.BLOCK_NOTE_BLOCK_BASEDRUM, 0.65f, 0.48f)
            mob.world.playSound(here, Sound.BLOCK_DEEPSLATE_STEP, 0.75f, 0.55f)
        }
        val stalled = state.navigation.stall.sample(here.toAnchor(), moving = !slowed)
        if (boss) {
            if (attackBase && canAttackNow && (stalled == StallRecovery.DETOUR || stalled == StallRecovery.WARP)) {
                val block = findBlockingObstacle(mob, goal, checkUpper = true)
                if (block != null) {
                    val aim = block.toLocation(mob.world).add(0.5, 0.5, 0.5)
                    startStrike(mob, state, EnemyStrike.SWEEP, StrikeTarget.Barrier(block), aim, true)
                    return
                }
            }
            if (slowed || player == null && attackBase && hearthRegion.distanceToSurface(here) <= range) {
                state.navigation.stop(mob)
                return
            }
            faceLocation(mob, goal)
            state.navigation.steer(mob, goal, emptyList(), moveSpeed, combatTick, pathBudget,
                jump = stalled == StallRecovery.JUMP)
            return
        }
        val routes = if (attackBase && player == null) spawnPoints().waypoints else emptyList()
        val direction = EnemyNavigation.forward(here, goal)
        when (stalled) {
            StallRecovery.JUMP -> {
                if (direction != null && mob.isOnGround) {
                    val side = if (Random.nextBoolean()) 0.22 else -0.22
                    mob.velocity = Vector(direction.x * 0.30 - direction.z * side, 0.42, direction.z * 0.30 + direction.x * side)
                }
                state.navigation.replan()
            }
            StallRecovery.DETOUR -> {
                val block = if (attackBase) findBlockingObstacle(mob, goal, checkUpper = false) else null
                if (block != null && canAttackNow) {
                    val aim = block.toLocation(mob.world).add(0.5, 0.5, 0.5)
                    startStrike(mob, state, EnemyStrike.HEAVY, StrikeTarget.Barrier(block), aim, true)
                    return
                }
                if (direction != null && state.navigation.detour(mob, direction, moveSpeed * pathSpeed)) return
                state.navigation.replan()
            }
            StallRecovery.WARP -> {
                val town = config.mapAnchors.zones[ZoneId.BASE_TOWN]
                if (state.navigation.warp(mob, goal) { town?.contains(it.blockX, it.blockY, it.blockZ) == true }) {
                    mob.world.spawnParticle(Particle.SNOWFLAKE, here, 18, 0.6, 0.5, 0.6, 0.08)
                    mob.world.spawnParticle(Particle.CLOUD, mob.location, 12, 0.5, 0.5, 0.5, 0.05)
                } else {
                    state.navigation.stall.retryWarp()
                    if (direction != null && state.navigation.detour(mob, direction, moveSpeed * pathSpeed)) return
                    state.navigation.replan()
                }
            }
            null -> Unit
        }
        // 拠点内や門前で障害物に阻まれている場合は近距離破壊を即座に継続する
        if (attackBase && canAttackNow && player == null && !mob.pathfinder.hasPath()) {
            val block = findBlockingObstacle(mob, goal, checkUpper = false)
            if (block != null) {
                val aim = block.toLocation(mob.world).add(0.5, 0.5, 0.5)
                startStrike(mob, state, EnemyStrike.HEAVY, StrikeTarget.Barrier(block), aim, true)
                return
            }
        }
        steerSmallEnemy(mob, state, goal, routes, pathSpeed, pathBudget)
    }

    private fun steerSmallEnemy(
        mob: Mob, state: EnemyRuntimeState, goal: Location, routes: List<AnchorPoint>,
        speed: Double, budget: EnemyPathBudget
    ) {
        state.navigation.steer(mob, goal, routes, speed, combatTick, budget,
            followRange = mob.getAttribute(Attribute.FOLLOW_RANGE))
    }

    private fun selectOniStrike(mob: Mob, state: EnemyRuntimeState, distanceSquared: Double): EnemyStrike {
        val origin = mob.location
        val nearby = mob.world.players.filter { eligibleDefender(it, mob) && mob.hasLineOfSight(it) }
        val close = nearby.count { it.location.distanceSquared(origin) <= 25.0 }
        val gathered = nearby.count { it.location.distanceSquared(origin) <= 42.25 }
        val sequence = state.strikeSequence++
        if (close >= 2 && sequence % 3 == 0 && distanceSquared <= 25.0) return EnemyStrike.STOMP
        if (distanceSquared > 4.5 * 4.5) return EnemyStrike.SWEEP
        if ((gathered >= 2 || sequence % 4 == 3) && sequence % 2 == 1) return EnemyStrike.SWEEP
        return if (sequence % 2 == 0) EnemyStrike.LEFT else EnemyStrike.RIGHT
    }

    private fun isMovementRestricted(mob: Mob, state: EnemyRuntimeState) =
        state.zundaStuckGraceTicks > 0 || mob.hasPotionEffect(PotionEffectType.SLOWNESS)

    private fun startStrike(
        mob: Mob, state: EnemyRuntimeState, move: EnemyStrike, target: StrikeTarget, aim: Location, attackBase: Boolean
    ) {
        holdEnemy(mob, state)
        faceLocation(mob, aim)
        val forward = mob.location.apply { pitch = 0f }.direction
        state.pendingStrike = PendingStrike(move, target, forward, attackBase)
        state.clock.attack(move, combatTick)
        val clipTicks = state.modelDef?.animation(move.animation)?.let { modelBridge.animationTicks(mob, it) }
        val speed = EnemyAnimationTiming.speedToFit(clipTicks, move.modelDuration, move.duration)
        playEnemyStateAnim(mob, state, move.animation, forceRestart = true, speed = speed)
        val boss = state.type == EnemyType.SNOW_ONI
        if (boss) {
            mob.world.playSound(mob.location, Sound.BLOCK_NOTE_BLOCK_BASEDRUM, 0.9f, 0.55f)
            mob.world.playSound(mob.location, Sound.ENTITY_IRON_GOLEM_ATTACK, 0.85f, 0.65f)
        } else {
            mob.world.playSound(mob.location, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 0.8f, 1.55f)
        }
        mob.world.spawnParticle(Particle.SNOWFLAKE, mob.location, if (boss) 28 else 8,
            if (boss) 2.2 else 0.55, 0.22, if (boss) 2.2 else 0.55, 0.03)
    }

    private fun meleeCooldown(state: EnemyRuntimeState): Long = if (state.type == EnemyType.SNOW_ONI) {
        combatTuning.snowOniMeleeCooldownTicks
    } else {
        combatTuning.banditMeleeCooldownTicks
    }

    private fun holdEnemy(mob: Mob, state: EnemyRuntimeState) {
        state.navigation.stop(mob)
        mob.target = null
        mob.getAttribute(Attribute.MOVEMENT_SPEED)?.baseValue = enemySettings[state.profile].walkSpeed
        mob.velocity = Vector(0.0, mob.velocity.y, 0.0)
    }

    private fun landsInArc(mob: Mob, facing: Vector, point: Location, range: Double, cosine: Double): Boolean {
        val origin = mob.location
        if (origin.distanceSquared(point) > range * range) return false
        return EnemyNavigation.forward(origin, point)?.dot(facing)?.let { it >= cosine } ?: true
    }

    private fun strikeHit(mob: Mob, state: EnemyRuntimeState, strike: PendingStrike) {
        if (state.type == EnemyType.WINTER_BEAR) return
        mob.swingMainHand()
        val move = strike.move
        val boss = state.type == EnemyType.SNOW_ONI
        val target = strike.target
        val area = move == EnemyStrike.STOMP || move == EnemyStrike.SWEEP
        val victims = if (area && target !is StrikeTarget.Barrier) mob.world.players
            else listOfNotNull((target as? StrikeTarget.Defender)?.id?.let(Bukkit::getPlayer))
        val range = when (move) {
            EnemyStrike.STOMP -> combatTuning.snowOniReachStomp
            EnemyStrike.SWEEP -> combatTuning.snowOniReachSweep
            EnemyStrike.LEFT, EnemyStrike.RIGHT -> combatTuning.snowOniReachLeftRight
            else -> 2.6
        }
        val cosine = when (move) {
            EnemyStrike.SWEEP -> 0.25
            EnemyStrike.STOMP -> -1.0
            else -> 0.70
        }
        for (victim in victims) {
            if (!eligibleDefender(victim, mob) || !mob.hasLineOfSight(victim) ||
                !landsInArc(mob, strike.facing, victim.location, range, cosine)) continue
            val damage = when (move) {
                EnemyStrike.SWEEP -> bossPlayerDamage(combatTuning.snowOniAttackDamageSweep)
                EnemyStrike.STOMP -> bossPlayerDamage(combatTuning.snowOniAttackDamageStomp)
                else -> enemySettings[state.profile].attackDamage
            }
            val previousHealth = victim.health + victim.absorptionAmount
            damageFromEnemy(victim, damage, mob)
            if (victim.health + victim.absorptionAmount >= previousHealth) continue
            if (boss && !victim.isDead) {
                val push = EnemyNavigation.forward(mob.location, victim.location) ?: strike.facing.clone()
                victim.velocity = push.multiply(if (area) 0.36 else 0.52).setY(if (area) 0.28 else 0.20)
            }
            playStrikeImpact(victim.location.add(0.0, 0.85, 0.0))
        }

        if (target is StrikeTarget.Barrier) {
            val block = target.pos
            val point = block.toLocation(mob.world).add(0.5, 0.5, 0.5)
            val obstacleRange = if (boss) combatTuning.snowOniReachObstacleHit else 2.8
            if (landsInArc(mob, strike.facing, point, obstacleRange, 0.40) &&
                canEnemyBreakAt(mob.world, state.type, block, mob.location.blockY)) {
                hitBarricade(mob, state.type, block, point)
            }
        }
        if (strike.attackBase && (target == StrikeTarget.Hearth || (move == EnemyStrike.SWEEP && target is StrikeTarget.Defender))) {
            val surface = hearthRegion.nearestSurfacePoint(mob.location).toLocation(mob.world)
            val hearthRange = if (boss) combatTuning.snowOniHearthMeleeRange else if (state.type == EnemyType.BANDIT) 2.2 else 2.0
            if (hearthRegion.distanceToSurface(mob.location) <= hearthRange &&
                (move != EnemyStrike.SWEEP || landsInArc(mob, strike.facing, surface, combatTuning.snowOniHearthMeleeRange + 0.5, cosine))) {
                val damage = when (move) {
                    EnemyStrike.SWEEP -> bossHearthDamage(combatTuning.snowOniHearthDamageSweep)
                    EnemyStrike.STOMP -> bossHearthDamage(combatTuning.snowOniHearthDamageStomp)
                    else -> enemySettings[state.profile].hearthDamage
                }
                baseDefenseService.damageHearth(damage, state.type.name.lowercase())
                playStrikeImpact(surface.add(0.0, 0.8, 0.0))
            }
        }
        if (move == EnemyStrike.STOMP) {
            mob.world.spawnParticle(Particle.CLOUD, mob.location, 36, 2.8, 0.2, 2.8, 0.14)
            mob.world.playSound(mob.location, Sound.BLOCK_NOTE_BLOCK_BASEDRUM, 1.0f, 0.42f)
            mob.world.playSound(mob.location, Sound.BLOCK_DEEPSLATE_BREAK, 1.0f, 0.55f)
        }
    }

    private fun damageFromEnemy(target: LivingEntity, damage: Double, source: Entity) {
        val previous = synchronizedStriker
        synchronizedStriker = source.uniqueId
        try {
            target.damage(damage, source)
        } finally {
            synchronizedStriker = previous
        }
    }

    private fun playStrikeImpact(point: Location) {
        point.world.spawnParticle(Particle.CRIT, point, 7, 0.3, 0.25, 0.3, 0.05)
        point.world.playSound(point, Sound.ENTITY_PLAYER_ATTACK_STRONG, 0.85f, 0.8f)
    }

    private fun canEnemyBreakAt(
        world: World,
        type: EnemyType,
        pos: BlockPos,
        enemyFeetY: Int,
        block: org.bukkit.block.Block = world.getBlockAt(pos.x, pos.y, pos.z),
        stationAnchors: List<AnchorPoint> = protectedStationAnchors()
    ): Boolean {
        return EnemyBlockBreakRules.canEnemyBreakBlock(
            enemyType = type,
            pos = pos,
            material = block.type,
            isPassable = block.isPassable,
            enemyFeetY = enemyFeetY,
            hearthRegion = hearthRegion,
            protectedStationAnchors = stationAnchors,
            baseTownZone = config.mapAnchors.zones[ZoneId.BASE_TOWN],
            isPreRegisteredBarricade = baseDefenseService.isDestructibleBlock(pos)
        )
    }

    private fun breakBlockViaService(
        world: World,
        pos: BlockPos,
        silentEffect: Boolean = false,
        reserveBlocks: (Int) -> Boolean = { true }
    ): Boolean {
        val impl = baseDefenseImpl
        if (impl != null) {
            val inTown = config.mapAnchors.zones[ZoneId.BASE_TOWN]?.contains(pos.x, pos.y, pos.z) == true
            val trackQueue = inTown || baseDefenseService.isDestructibleBlock(pos)
            return impl.breakBlockDynamic(world, pos, trackInRepairQueue = trackQueue, silentEffect, reserveBlocks)
        }
        return reserveBlocks(1) && baseDefenseService.markBlockBroken(pos)
    }

    private fun hitBarricade(mob: Mob, type: EnemyType, pos: BlockPos, point: Location) {
        val threshold = when (type) {
            EnemyType.WINTER_BEAR -> return
            EnemyType.BANDIT -> combatTuning.banditBlockHitsToBreak *
                if (isShogatsuRaidActive() && gateNegotiation.weakFenceAttacks(stageElapsedTicks)) 2 else 1
            EnemyType.ONI_MINION -> combatTuning.oniMinionBlockHitsToBreak
            EnemyType.SNOW_ONI -> 1
        }
        val hits = (blockBreakHits[pos] ?: 0) + 1
        if (hits >= threshold) {
            blockBreakHits.remove(pos)
            if (type == EnemyType.SNOW_ONI) {
                val world = mob.world
                val feetY = mob.location.blockY
                val budget = SnowOniBreakBudget(combatTuning.snowOniCrushMaxBlocksPerStep)
                val reserve = budget::reserve
                breakBlockViaService(world, pos, silentEffect = true, reserveBlocks = reserve)
                val anchors = protectedStationAnchors()
                neighbors@ for (dx in -1..1) for (dy in 0..3) for (dz in -1..1) {
                    if (budget.remaining == 0) break@neighbors
                    val neighbor = BlockPos(pos.x + dx, pos.y + dy, pos.z + dz)
                    if (neighbor != pos && canEnemyBreakAt(world, type, neighbor, feetY, stationAnchors = anchors)) {
                        breakBlockViaService(world, neighbor, silentEffect = true, reserveBlocks = reserve)
                    }
                }
            } else {
                breakBlockViaService(mob.world, pos)
            }
        } else {
            blockBreakHits[pos] = hits
        }
        if (type == EnemyType.SNOW_ONI) {
            mob.world.playSound(point, Sound.BLOCK_DEEPSLATE_BREAK, 1.0f, 0.55f)
        } else {
            mob.world.playSound(point, Sound.ENTITY_ZOMBIE_ATTACK_WOODEN_DOOR, 0.75f, 1.0f)
        }
        mob.world.spawnParticle(Particle.CRIT, point, 4, 0.2, 0.2, 0.2, 0.05)
    }

    private fun measureColumnStepRise(world: World, bx: Int, feetY: Int, bz: Int, maxHeight: Int): Int {
        val sampleCount = (maxHeight + 3).coerceAtLeast(5)
        val mats = ArrayList<Material>(sampleCount)
        val passable = ArrayList<Boolean>(sampleCount)
        for (dy in 0 until sampleCount) {
            val block = world.getBlockAt(bx, feetY + dy, bz)
            mats.add(block.type)
            passable.add(block.isPassable)
        }
        return SnowOniMovementLogic.computeClimbableStepRise(
            columnMaterials = mats,
            columnPassable = passable,
            maxStepBlocks = combatTuning.snowOniMaxStepClimbBlocks
        )
    }

    private fun crushSnowOniObstacles(mob: Mob, state: EnemyRuntimeState, here: Location) {
        val now = combatTick
        if (now < state.nextCrushTick) return
        state.nextCrushTick = now + combatTuning.snowOniCrushIntervalTicks
        val world = mob.world
        val feetY = here.blockY
        val targetLoc = state.pursuit.target?.let(Bukkit::getPlayer)?.takeIf { eligibleDefender(it, mob) }?.location
            ?: hearthRegion.nearestSurfacePoint(here).toLocation(world)
        val dir = EnemyNavigation.forward(here, targetLoc)
            ?: here.direction.setY(0.0).takeIf { it.lengthSquared() > 1.0e-6 }?.normalize()
            ?: return
        val latX = -dir.z
        val latZ = dir.x
        val halfWidth = mob.width * 0.5 + combatTuning.snowOniCrushWidthMargin
        val maxFwd = mob.width * 0.5 + combatTuning.snowOniCrushForwardReach
        val minFwd = -mob.width * 0.45
        val maxHeight = kotlin.math.ceil(mob.height).toInt().coerceAtLeast(3)
        val isJumping = state.actionState == EnemyActionState.JUMPING
        val allowStalledWallCrush = state.stallTicks >= combatTuning.snowOniCrushStallTicks

        val candidates = ArrayList<BlockPos>()
        val columns = HashSet<BlockPos>()
        val anchors = protectedStationAnchors()
        var fwd = minFwd
        while (fwd <= maxFwd) {
            var lat = -halfWidth
            while (lat <= halfWidth) {
                val bx = kotlin.math.floor(here.x + dir.x * fwd + latX * lat).toInt()
                val bz = kotlin.math.floor(here.z + dir.z * fwd + latZ * lat).toInt()
                lat += 0.9
                if (!world.isChunkLoaded(bx shr 4, bz shr 4) || !columns.add(BlockPos(bx, feetY, bz))) continue
                val stepRise = measureColumnStepRise(world, bx, feetY, bz, maxHeight)
                for (dy in 0..maxHeight) {
                    val pos = BlockPos(bx, feetY + dy, bz)
                    val block = world.getBlockAt(pos.x, pos.y, pos.z)
                    if (!canEnemyBreakAt(world, EnemyType.SNOW_ONI, pos, feetY, block, anchors)) continue

                    // 1〜2ブロックの自然に歩いて登れる段差は絶対に破壊しない
                    if (stepRise > 0 && dy < stepRise) continue

                    val isStructural = SnowOniMovementLogic.isStructuralBarrierMaterial(block.type)
                    val isOverhead = if (stepRise > 0) dy >= stepRise + 2 else dy >= 3
                    val shouldBreak = when {
                        isJumping -> dy >= 2 && (isOverhead || isStructural)
                        isStructural -> fwd <= mob.width * 0.5 + 0.85
                        isOverhead -> true
                        allowStalledWallCrush -> stepRise == 0
                        else -> false
                    }
                    if (shouldBreak) {
                        candidates.add(pos)
                    }
                }
            }
            fwd += 0.9
        }
        if (candidates.isEmpty()) return

        val budget = SnowOniBreakBudget(combatTuning.snowOniCrushMaxBlocksPerStep)
        val reserve = budget::reserve
        var lastBroken: BlockPos? = null
        var lastBrokenData: org.bukkit.block.data.BlockData? = null
        for (pos in candidates) {
            if (budget.remaining == 0) break
            val block = world.getBlockAt(pos.x, pos.y, pos.z)
            val data = block.blockData
            if (breakBlockViaService(world, pos, silentEffect = true, reserveBlocks = reserve)) {
                lastBrokenData = data
                lastBroken = pos
            }
        }
        val center = lastBroken?.toLocation(world)?.add(0.5, 0.5, 0.5) ?: return
        world.spawnParticle(Particle.BLOCK, center, 22, 1.1, 1.0, 1.1, 0.12, checkNotNull(lastBrokenData))
        world.playSound(center, Sound.BLOCK_DEEPSLATE_BREAK, 1.0f, 0.52f)
        state.navigation.replan()
    }

    private fun tryStartSnowOniBigJump(mob: Mob, state: EnemyRuntimeState, here: Location): Boolean {
        // 投げかけの雪玉は投げ終えてから跳ぶ（投擲モーションが途中で消えるのを防ぐ）
        if (state.quickThrowFireTick != null) return false
        val terrainReady = state.jumpCooldownTicks <= 0L
        val assaultReady = state.assaultJumpCooldownTicks <= 0L
        if (!terrainReady && !assaultReady) return false
        if (state.actionState != EnemyActionState.NORMAL || !mob.isOnGround || isMovementRestricted(mob, state)) {
            return false
        }
        val world = mob.world
        val trackedPlayer = state.pursuit.target?.let(Bukkit::getPlayer)?.takeIf { eligibleDefender(it, mob) }
        val targetLoc = trackedPlayer?.location
            ?: hearthRegion.nearestOuterApproachPoint(here.x, here.y, here.z, outwardOffset = 2.4).toLocation(world)
        val dx = targetLoc.x - here.x
        val dy = targetLoc.y - here.y
        val dz = targetLoc.z - here.z
        val dist = sqrt(dx * dx + dz * dz)
        if (dist < combatTuning.snowOniJumpMinTargetDistance) return false

        // 頭上2ブロックが破壊不能天井なら跳躍しない
        val ceilY = here.blockY + kotlin.math.ceil(mob.height).toInt() + 1
        val ceiling = world.getBlockAt(here.blockX, ceilY, here.blockZ).type
        if (ceiling != Material.AIR && EnemyBlockBreakRules.isUnbreakableMaterial(ceiling)) {
            return false
        }

        var detectedRise = 0
        if (terrainReady) {
            val dirX = dx / dist
            val dirZ = dz / dist
            for (fwd in listOf(1.6, 2.6, 3.6, 4.4)) {
                val bx = kotlin.math.floor(here.x + dirX * fwd).toInt()
                val bz = kotlin.math.floor(here.z + dirZ * fwd).toInt()
                if (!world.isChunkLoaded(bx shr 4, bz shr 4)) continue
                val rise = measureColumnStepRise(world, bx, here.blockY, bz, combatTuning.snowOniJumpMaxHeightBlocks + 2)
                if (rise > detectedRise) detectedRise = rise
            }
        }

        val canTerrainJump = terrainReady && (
            detectedRise in 2..combatTuning.snowOniJumpMaxHeightBlocks ||
                dy >= 2.0 ||
                state.stallTicks >= 8L
            )
        val canAssaultJump = assaultReady &&
            dist in 11.0..combatTuning.snowOniJumpMaxTargetDistance

        if (!canTerrainJump && !canAssaultJump) return false

        val obstacleRise = if (canTerrainJump) maxOf(detectedRise, if (state.stallTicks >= 8L) 3 else 2) else 2
        val trajectory = SnowOniMovementLogic.computeBigJumpTrajectory(dx, dy, dz, obstacleRise) ?: return false

        holdEnemy(mob, state)
        state.pendingStrike = null
        state.quickThrowFireTick = null
        state.quickThrowTargetLoc = null
        state.actionState = EnemyActionState.JUMPING
        state.jumpWindupRemainingTicks = combatTuning.snowOniJumpWindupTicks
        state.jumpPhaseTicks = 0L
        state.jumpDirX = trajectory.dirX
        state.jumpDirZ = trajectory.dirZ
        state.jumpHorizSpeed = trajectory.horizontalSpeed
        state.jumpLaunchVy = trajectory.launchVy
        state.stallTicks = 0L
        if (canTerrainJump) {
            state.jumpCooldownTicks = combatTuning.snowOniJumpCooldownTicks
        }
        if (canAssaultJump) {
            state.assaultJumpCooldownTicks = combatTuning.snowOniAssaultJumpCooldownTicks
        }

        faceLocation(mob, targetLoc)
        playEnemyStateAnim(mob, state, "jump_start", loop = null, forceRestart = true, protectTicks = combatTuning.snowOniJumpWindupTicks + 4L, speed = 1.6f)
        world.playSound(here, Sound.BLOCK_NOTE_BLOCK_BASEDRUM, 1.0f, 0.45f)
        world.spawnParticle(Particle.CLOUD, here, 18, 1.4, 0.25, 1.4, 0.08)
        world.spawnParticle(Particle.SNOWFLAKE, here, 16, 1.5, 0.35, 1.5, 0.06)
        return true
    }

    private fun tickSnowOniJump(mob: Mob, state: EnemyRuntimeState) {
        val world = mob.world
        mob.fallDistance = 0f

        if (state.jumpWindupRemainingTicks > 0L) {
            state.jumpWindupRemainingTicks = (state.jumpWindupRemainingTicks - 2L).coerceAtLeast(0L)
            mob.velocity = Vector(0.0, mob.velocity.y.coerceAtMost(0.0), 0.0)
            if (state.jumpWindupRemainingTicks == 0L) {
                mob.velocity = Vector(
                    state.jumpDirX * state.jumpHorizSpeed,
                    state.jumpLaunchVy,
                    state.jumpDirZ * state.jumpHorizSpeed
                )
                playEnemyStateAnim(mob, state, "jump_air", loop = null, forceRestart = true, protectTicks = 24L, speed = 1.15f)
                val here = mob.location
                world.playSound(here, Sound.ENTITY_BREEZE_WIND_BURST, 1.0f, 0.65f)
                world.playSound(here, Sound.BLOCK_NOTE_BLOCK_BASEDRUM, 1.0f, 0.60f)
                world.spawnParticle(Particle.CLOUD, here, 24, 1.6, 0.3, 1.6, 0.12)
            }
            return
        }

        state.jumpPhaseTicks += 2L
        val center = mob.location
        crushSnowOniObstacles(mob, state, center)

        // 上昇〜頂点付近は壁側面接触で失速しないよう水平速度を維持（大囲炉裏直前まで）
        val velocity = mob.velocity
        if ((state.jumpPhaseTicks <= 16L || velocity.y > -0.05) && hearthRegion.distanceToSurface(center) > 2.2) {
            mob.velocity = Vector(
                state.jumpDirX * state.jumpHorizSpeed,
                velocity.y,
                state.jumpDirZ * state.jumpHorizSpeed
            )
        }

        val landed = (state.jumpPhaseTicks >= 6L && mob.isOnGround) || state.jumpPhaseTicks >= 40L
        if (!landed) return

        // 着地衝撃波
        mob.fallDistance = 0f
        state.actionState = EnemyActionState.NORMAL
        state.jumpPhaseTicks = 0L
        state.oneShotAnimTicks = 0L
        state.nextAttackReadyTick = combatTick + combatTuning.snowOniMeleeCooldownTicks
        state.navigation.replan()

        playEnemyStateAnim(mob, state, "jump_land", loop = null, forceRestart = true, protectTicks = 16L, speed = 1.6f)
        state.skillHoldUntilTick = combatTick + state.oneShotAnimTicks
        world.playSound(center, Sound.BLOCK_NOTE_BLOCK_BASEDRUM, 1.0f, 0.40f)
        world.playSound(center, Sound.BLOCK_DEEPSLATE_BREAK, 1.0f, 0.50f)
        world.spawnParticle(Particle.CLOUD, center, 40, 2.8, 0.25, 2.8, 0.15)
        world.spawnParticle(Particle.SNOWFLAKE, center, 36, 2.6, 0.55, 2.6, 0.12)

        val groundMat = world.getBlockAt(center.blockX, center.blockY - 1, center.blockZ)
        if (!groundMat.type.isAir) {
            world.spawnParticle(Particle.BLOCK, center, 24, 2.0, 0.3, 2.0, 0.15, groundMat.blockData)
        }

        kotatsuTrapService?.checkAndSmashBySnowOni(mob)
        val radius = combatTuning.snowOniJumpLandRadius
        val radiusSq = radius * radius
        for (player in world.getNearbyPlayers(center, radius)) {
            if (!eligibleDefender(player, mob)) continue
            val playerLocation = player.location
            if (playerLocation.distanceSquared(center) > radiusSq) continue
            val prev = player.health + player.absorptionAmount
            damageFromEnemy(player, bossPlayerDamage(combatTuning.snowOniJumpLandDamage), mob)
            if (player.health + player.absorptionAmount < prev && !player.isDead) {
                val push = EnemyNavigation.forward(center, playerLocation) ?: Vector(state.jumpDirX, 0.0, state.jumpDirZ)
                player.velocity = push.multiply(0.55).setY(0.38)
            }
        }
    }

    internal fun tickEnemyActions() {
        val phase = sessionService.phase
        if (phase != GamePhase.TRANSITIONING && defeatedBears.isNotEmpty()) {
            for ((id, bear) in defeatedBears.toMap()) {
                if (combatTick >= bear.until) finishBear(id, natural = true)
            }
        }
        if (isPaused || enemyRuntimeStates.isEmpty()) return
        val activeGame = phase == GamePhase.ACTIVE
        for ((id, state) in enemyRuntimeStates.toList()) {
            val entity = Bukkit.getEntity(id) as? LivingEntity ?: continue
            if (!entity.isValid || entity.isDead) continue
            updateEnemyModel(entity, state)
            updateNameplate(entity, state.type)
            displayFacade.alignEnemyNameplate(entity)
            val mob = entity as? Mob ?: continue
            if (state.landingSlowTicks > 0 && combatTick >= state.landingCheckTick &&
                (mob.isOnGround || mob.isInWater)) {
                mob.addPotionEffect(PotionEffect(PotionEffectType.SLOWNESS, state.landingSlowTicks, 1, false, false, false))
                state.landingSlowTicks = 0
            }
            if (state.type == EnemyType.WINTER_BEAR) {
                state.clock.tick(combatTick)
                state.pendingImpulse?.let {
                    if (state.bear?.brain?.action?.displaced == true) mob.velocity = it
                    state.pendingImpulse = null
                }
                state.bear?.tick(combatTick, activeGame)
                continue
            }
            if (kotatsuTrapService?.isEnemySleeping(id) == true) {
                state.pendingStrike = null
                state.pendingImpulse = null
                state.quickThrowFireTick = null
                state.quickThrowTargetLoc = null
                state.jumpWindupRemainingTicks = 0L
                state.jumpPhaseTicks = 0L
                state.actionState = EnemyActionState.NORMAL
                continue
            }

            // 雪鬼の通常高速雪塊投擲（開口なし）
            val fireTick = state.quickThrowFireTick
            if (fireTick != null && combatTick >= fireTick) {
                val targetLoc = state.quickThrowTargetLoc
                state.quickThrowFireTick = null
                state.quickThrowTargetLoc = null
                if (state.actionState == EnemyActionState.NORMAL && targetLoc != null) {
                    throwSnowBoulder(mob, targetLoc)
                }
            }

            // 雪鬼の大ジャンプ進行
            if (state.type == EnemyType.SNOW_ONI && state.actionState == EnemyActionState.JUMPING) {
                tickSnowOniJump(mob, state)
                continue
            }

            // 雪鬼の段差登り優先・賢い障害物粉砕＆大ジャンプ発動（共有2tickフック内）
            if (activeGame && state.type == EnemyType.SNOW_ONI &&
                (state.actionState == EnemyActionState.NORMAL || state.actionState == EnemyActionState.ATTACKING)) {
                val here = mob.location
                if (state.actionState == EnemyActionState.NORMAL && !isMovementRestricted(mob, state)) {
                    if (!state.lastProgressX.isNaN()) {
                        val moveSq = (here.x - state.lastProgressX) * (here.x - state.lastProgressX) +
                            (here.z - state.lastProgressZ) * (here.z - state.lastProgressZ)
                        state.stallTicks = if (moveSq < 0.04) (state.stallTicks + 2L).coerceAtMost(80L) else 0L
                    }
                    state.lastProgressX = here.x
                    state.lastProgressZ = here.z
                } else {
                    state.stallTicks = 0L
                }

                if (tryStartSnowOniBigJump(mob, state, here)) {
                    continue
                }
                crushSnowOniObstacles(mob, state, here)

                if (state.actionState == EnemyActionState.NORMAL && !isMovementRestricted(mob, state)) {
                    state.navigation.tickDirect(mob)
                }
            }

            val before = state.actionState
            if (before == EnemyActionState.NORMAL || before == EnemyActionState.MOUTH_OPEN ||
                before == EnemyActionState.MOUTH_STUFFED_STUN) continue
            state.pendingImpulse?.let {
                mob.velocity = it
                state.pendingImpulse = null
            }
            if (before == EnemyActionState.ATTACKING || before == EnemyActionState.RECOVERING) {
                holdEnemy(mob, state)
            }
            state.clock.tick(combatTick) {
                state.pendingStrike?.let {
                    state.nextAttackReadyTick = state.clock.endsAtTick + meleeCooldown(state)
                    strikeHit(mob, state, it)
                }
            }
            if (state.actionState != before) {
                state.pendingStrike = null
                when (state.actionState) {
                    EnemyActionState.RECOVERING -> playEnemyStateAnim(mob, state, "recover", forceRestart = true)
                    EnemyActionState.NORMAL -> {
                        state.oneShotAnimTicks = 0L
                        if (before != EnemyActionState.ATTACKING) state.navigation.replan()
                        playLocomotion(mob, state)
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun canReceiveImpact(mob: Mob) =
        mob.isValid && !mob.isDead && mob.health > 0.0 && mob.uniqueId !in defeatedBears && kotatsuTrapService?.isEnemySleeping(mob.uniqueId) != true

    private fun applyImpact(
        mob: Mob, state: EnemyRuntimeState, origin: Location, blownAway: Boolean, deferVelocity: Boolean = false,
        shockwave: MochiShockwave? = null, fallbackDirection: Vector = Vector(0.0, 0.0, 1.0)
    ) {
        holdEnemy(mob, state)
        state.pendingStrike = null
        state.quickThrowFireTick = null
        state.quickThrowTargetLoc = null
        state.pendingOniSkill = null
        state.pendingOniTargetLoc = null
        if (state.stateRemainingTicks > 0L && state.mouthStuffedElapsedTicks == 0L) {
            state.mouthOpenCooldownTicks = if (state.type == EnemyType.SNOW_ONI) {
                nextSnowOniMouthOpenInterval()
            } else {
                nextBanditMouthOpenInterval()
            }
        }
        state.mouthOpenElapsedTicks = 0L
        state.mouthStuffedElapsedTicks = 0L
        state.stateRemainingTicks = 0L
        if (state.bear == null) state.mouthOpenCooldownTicks = nextBanditMouthOpenInterval()
        state.oneShotAnimTicks = 0L
        displayFacade.removeEnemyAlertPlate(mob.uniqueId)
        val direction = EnemyNavigation.forward(origin, mob.location) ?: fallbackDirection.clone()
        val boss = state.type == EnemyType.SNOW_ONI
        val scale = if (boss) { if (blownAway) 0.75 else 0.60 } else 1.0
        val impulse = shockwave?.velocity(direction) ?: direction.multiply((if (blownAway) 1.45 else 0.85) * scale)
            .setY((if (blownAway) 0.48 else 0.28) * scale)
        state.pendingImpulse = impulse.takeIf { deferVelocity }
        if (!deferVelocity) mob.velocity = impulse
        faceLocation(mob, origin)
        state.bear?.let {
            it.react(if (blownAway) BearAction.BLOWN_AWAY else BearAction.KNOCKBACK, combatTick)
            return
        }
        playEnemyStateAnim(mob, state, if (blownAway) "blown_away" else "knockback", forceRestart = true)
    }

    internal fun applyEnemyImpact(target: LivingEntity, origin: Location, blownAway: Boolean): Boolean {
        val mob = target as? Mob ?: return false
        val state = enemyRuntimeStates[mob.uniqueId] ?: return false
        if (!canReceiveImpact(mob) || state.bear?.brain?.canTakeImpact(blownAway, combatTick) == false ||
            !state.clock.impact(combatTick, blownAway)) return false
        applyImpact(mob, state, origin, blownAway)
        return true
    }

    internal fun debugEnemyImpact(player: Player, blownAway: Boolean): Boolean {
        val eye = player.eyeLocation
        val aimed = player.world.rayTraceEntities(eye, eye.direction, 24.0, 0.25) {
            resolveEnemyType(it) != null
        }?.hitEntity as? LivingEntity
        val closest = aimed ?: player.world.getNearbyLivingEntities(player.location, 24.0)
            .filter { resolveEnemyType(it) != null && !it.isDead }
            .minByOrNull { it.location.distanceSquared(player.location) } ?: return false
        return applyEnemyImpact(closest, player.location, blownAway)
    }

    internal fun applyShockwave(player: Player, ammo: MochiAmmoType) {
        val effect = MochiShockwave.forAmmo(ammo)
        val eye = player.eyeLocation
        val forward = eye.clone().apply { pitch = 0f }.direction
        val origin = player.location
        val world = player.world
        val range = MochiShockwave.RANGE
        val eyeVector = eye.toVector()
        val fireSource = if (effect.fireDamage > 0.0) {
            DamageSource.builder(DamageType.IN_FIRE).withCausingEntity(player).build()
        } else null
        var zundaCenter: Location? = null
        var closestZundaHit = Double.POSITIVE_INFINITY
        for (target in world.getNearbyLivingEntities(eye, range)) {
            val mob = target as? Mob ?: continue
            val state = enemyRuntimeStates[mob.uniqueId] ?: continue
            if (!canReceiveImpact(mob) || !MochiShockwave.intersects(eyeVector, forward, mob.boundingBox) ||
                !player.hasLineOfSight(mob)) continue
            acquireDefender(mob, state, player, attacked = true)

            if (fireSource != null) {
                igniteWithMochi(mob)
                val loot = when (state.profile) {
                    EnemyProfile.BANDIT_FIREWOOD -> ItemId.FIREWOOD
                    EnemyProfile.BANDIT_FOOD -> ItemId.SNOW_VEGETABLE
                    else -> null
                }
                if (loot != null) dropEnemyItem(world, mob.location, skillService.createItem(loot, 1))
                mob.noDamageTicks = 0
                mob.damage(effect.fireDamage, fireSource)
            }
            if (effect.zundaTicks > 0) {
                val feet = mob.location
                val distance = origin.distanceSquared(feet)
                if (distance < closestZundaHit) {
                    zundaCenter = feet
                    closestZundaHit = distance
                }
                state.shockwaveZundaUntilTick = combatTick + effect.zundaTicks
                state.shockwaveZundaOwner = player.uniqueId
                applyZundaSlow(mob, state)
                damageEnemy(mob, zundaDotDamage(state.type), player, provoke = false)
            }
            if (!canReceiveImpact(mob)) continue

            val playBlownAway = state.clock.shockwave(combatTick)
            applyImpact(mob, state, origin, playBlownAway, shockwave = effect, fallbackDirection = forward)
            if (effect.landingSlowTicks > 0) {
                state.landingSlowTicks = effect.landingSlowTicks
                state.landingCheckTick = combatTick + 4L
            }
            if (effect.zundaTicks > 0) {
                playEnemyStateAnim(mob, state, "zunda_stuck", loop = true, forceRestart = true)
            }
        }
        if (effect.zundaTicks > 0) {
            val center = zundaCenter ?: origin.clone().add(forward.clone().multiply(MochiShockwave.ZUNDA_DISTANCE))
            val loadedCenter = center.takeIf { world.isChunkLoaded(it.blockX shr 4, it.blockZ shr 4) } ?: origin
            spawnZundaZone(loadedCenter, player.uniqueId, sessionService.sessionId)
        }
        playShockwaveEffects(origin, forward, effect)
    }

    private fun playShockwaveEffects(origin: Location, forward: Vector, effect: MochiShockwave) {
        val world = origin.world
        val center = origin.clone().add(0.0, 0.8, 0.0)
        when (effect) {
            MochiShockwave.FRESH -> {
                val ring = center.clone().add(forward.clone().multiply(2.7))
                for (point in 0 until 24) {
                    val angle = point * Math.PI / 12.0
                    val loc = ring.clone().add(kotlin.math.cos(angle) * 2.0, 0.0, kotlin.math.sin(angle) * 2.0)
                    world.spawnParticle(Particle.CLOUD, loc, 2, 0.1, 0.1, 0.1, 0.03)
                }
                world.playSound(origin, Sound.ENTITY_GENERIC_EXPLODE, 0.8f, 0.65f)
                world.playSound(origin, Sound.BLOCK_NOTE_BLOCK_BASEDRUM, 1.0f, 0.55f)
            }
            MochiShockwave.ROASTED -> {
                val side = Vector(-forward.z, 0.0, forward.x)
                for (step in 1..5) for (ray in -2..2) {
                    val loc = center.clone().add(forward.clone().multiply(step.toDouble()))
                        .add(side.clone().multiply(ray * step * 0.21))
                    world.spawnParticle(Particle.FLAME, loc, 3, 0.18, 0.18, 0.18, 0.08)
                    world.spawnParticle(Particle.LAVA, loc, 1, 0.12, 0.12, 0.12, 0.02)
                }
                world.playSound(origin, Sound.ENTITY_BLAZE_SHOOT, 0.9f, 0.75f)
                world.playSound(origin, Sound.BLOCK_FIRE_AMBIENT, 0.8f, 1.25f)
            }
            MochiShockwave.ZUNDA -> {
                val splash = center.add(forward.clone().multiply(1.5))
                world.spawnParticle(Particle.DUST, splash, 30, 0.8, 0.35, 0.8, 0.0, zundaDustOptions)
                world.spawnParticle(Particle.ITEM_SLIME, splash, 24, 0.7, 0.3, 0.7, 0.12)
                world.playSound(origin, Sound.ENTITY_SLIME_SQUISH, 0.9f, 1.25f)
            }
        }
    }

    private fun igniteWithMochi(target: LivingEntity) {
        target.persistentDataContainer.set(
            CombatBalance.KEY_INTENTIONAL_BURN_UNTIL,
            PersistentDataType.LONG,
            combatTick + 50L
        )
        target.fireTicks = maxOf(target.fireTicks, 40)
    }

    internal fun isEnemyDisplaced(id: UUID): Boolean {
        if (id in defeatedBears) return true
        enemyRuntimeStates[id]?.bear?.let { return it.brain.action.displaced || it.brain.stunned() }
        val action = enemyRuntimeStates[id]?.actionState
        return action == EnemyActionState.KNOCKBACK ||
            action == EnemyActionState.BLOWN_AWAY ||
            action == EnemyActionState.JUMPING
    }

    internal fun damageEnemy(target: LivingEntity, damage: Double, player: Player?, provoke: Boolean = true) {
        if (player == null) {
            target.damage(damage)
            return
        }
        val previous = weaponDamageProvokes
        weaponDamageProvokes = provoke
        try {
            target.damage(damage, player)
        } finally {
            weaponDamageProvokes = previous
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPlayerHitEnemy(event: EntityDamageByEntityEvent) {
        val mob = event.entity as? Mob ?: return
        val state = enemyRuntimeStates[mob.uniqueId] ?: return
        val player = ((event.damager as? Projectile)?.shooter ?: event.damager) as? Player ?: return
        if (event.finalDamage <= 0.0) return
        if (weaponDamageProvokes != false || state.bear != null) acquireDefender(mob, state, player, attacked = true)
        val directMelee = event.damager == player && event.cause == org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_ATTACK
        if (weaponDamageProvokes == null && directMelee && (player.isSprinting || event.damage >= 6.0) &&
            canReceiveImpact(mob) && state.bear?.brain?.canTakeImpact(false, combatTick) != false &&
            state.clock.impact(combatTick, blownAway = false)) {
            applyImpact(mob, state, player.location, blownAway = false, deferVelocity = true)
        } else if (weaponDamageProvokes == null) {
            state.bear?.react(BearAction.HURT, combatTick)
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onEnemyKnockback(event: EntityKnockbackEvent) {
        val state = enemyRuntimeStates[event.entity.uniqueId] ?: return
        if (state.actionState == EnemyActionState.BLOWN_AWAY || state.actionState == EnemyActionState.KNOCKBACK ||
            state.clock.resistsFlinch(combatTick) && event.cause in combatKnockbackCauses) {
            event.isCancelled = true
        }
    }

    private fun findBlockingObstacle(mob: Mob, goalLoc: Location, checkUpper: Boolean): BlockPos? {
        val dx = goalLoc.x - mob.location.x
        val dz = goalLoc.z - mob.location.z
        val horizLen = sqrt(dx * dx + dz * dz)
        if (!horizLen.isFinite() || horizLen < 1.0e-3) return null

        val dirX = dx / horizLen
        val dirZ = dz / horizLen
        val feetY = mob.location.blockY
        val type = if (checkUpper) EnemyType.SNOW_ONI else (resolveEnemyType(mob) ?: EnemyType.BANDIT)
        val maxY = if (checkUpper) kotlin.math.ceil(mob.height).toInt().coerceAtLeast(3) else 1
        val yLevels = (0..maxY).toList()

        val candidates = if (checkUpper) {
            buildList {
                for (fwd in listOf(1.6, 2.8, 4.0)) {
                    for (lat in listOf(0.0, -1.8, 1.8)) {
                        add(Pair(dirX * fwd - dirZ * lat, dirZ * fwd + dirX * lat))
                    }
                }
            }
        } else {
            listOf(
                Pair(dirX * 1.0, dirZ * 1.0),
                Pair(dirX * 1.8, dirZ * 1.8),
                Pair(dirX * 1.0 - dirZ * 0.7, dirZ * 1.0 + dirX * 0.7),
                Pair(dirX * 1.0 + dirZ * 0.7, dirZ * 1.0 - dirX * 0.7)
            )
        }
        for ((ox, oz) in candidates) {
            val bx = kotlin.math.floor(mob.location.x + ox).toInt()
            val bz = kotlin.math.floor(mob.location.z + oz).toInt()
            if (!mob.world.isChunkLoaded(bx shr 4, bz shr 4)) continue
            for (dy in yLevels) {
                val pos = BlockPos(bx, feetY + dy, bz)
                if (canEnemyBreakAt(mob.world, type, pos, feetY)) {
                    return pos
                }
            }
        }
        return null
    }

    private fun findNearestDefender(origin: Location, maxRange: Double): Player? {
        val world = origin.world ?: return null
        val maxSq = maxRange * maxRange
        return world.players
            .filter { p ->
                !p.isDead &&
                    p.gameMode != GameMode.CREATIVE &&
                    p.gameMode != GameMode.SPECTATOR &&
                    !temperatureService.isFrozen(p.uniqueId) &&
                    !isDownedProvider(p.uniqueId) &&
                    p.location.distanceSquared(origin) <= maxSq
            }
            .minByOrNull { it.location.distanceSquared(origin) }
    }

    private fun faceLocation(mob: Mob, target: Location) {
        val dx = target.x - mob.location.x
        val dz = target.z - mob.location.z
        if (abs(dx) < 1.0e-4 && abs(dz) < 1.0e-4) return
        val yaw = Math.toDegrees(kotlin.math.atan2(-dx, dz)).toFloat()
        mob.setRotation(yaw, mob.location.pitch)
    }

    private fun candidates(type: EnemyType): List<AnchorPoint> {
        val points = spawnPoints()
        val map = config.mapAnchors
        val region = hearthRegion
        if (stageElapsedTicks >= nextSpawnWarningTick) {
            nextSpawnWarningTick = stageElapsedTicks + 1200L
            points.warnings(map, region).forEach { plugin.logger.warning("[CombatService] $it") }
        }
        return points.valid(type, map, region)
    }

    private fun resolveGroundAnchor(loc: Location): Location {
        val world = loc.world ?: return loc.clone()
        val bx = loc.blockX
        val bz = loc.blockZ
        var y = loc.blockY
        val minY = (y - 3).coerceAtLeast(world.minHeight)
        while (y > minY && world.getBlockAt(bx, y - 1, bz).type.isAir) {
            y--
        }
        return Location(world, loc.x, y.toDouble() + 0.08, loc.z, 0f, 0f)
    }

    private fun resolveEnemyType(entity: Entity?): EnemyType? {
        if (entity == null) return null
        val raw = entity.persistentDataContainer.get(PdcKeys.ENEMY_TYPE, PersistentDataType.STRING) ?: return null
        return runCatching { EnemyType.valueOf(raw) }.getOrNull()
    }

    private val nameplateText = MiniMessage.miniMessage()

    /** 名前札を実際の体力に合わせる。体力が同じで札が残っていれば何もしない。 */
    private fun updateNameplate(entity: LivingEntity, type: EnemyType) {
        if (entity.uniqueId in defeatedBears) return
        val state = enemyRuntimeStates[entity.uniqueId] ?: return
        if (!entity.isValid || entity.isDead) return
        val health = entity.health
        val maxHealth = entity.getAttribute(Attribute.MAX_HEALTH)?.value ?: enemySettings[state.profile].maxHp
        val key = "$health/$maxHealth"
        if (key == state.lastNameplate && displayFacade.hasEnemyNameplate(entity)) return
        state.lastNameplate = key
        // ベースモブとモデルで共通の名前札を表示する。
        entity.customName(Component.text(EnemyNameplates.name(type)))
        entity.isCustomNameVisible = false
        val style = EnemyNameplates.style(type)
        displayFacade.showEnemyNameplate(
            target = entity,
            text = nameplateText.deserialize(EnemyNameplates.formatMiniMessage(type, health, maxHealth)),
            sessionId = sessionService.sessionId,
            height = state.modelDef?.let { def ->
                EnemyNameplates.modelHeight(def.modelId)?.let { it * enemySettings[state.profile].scale / def.scale }
            } ?: (entity.height + 0.35),
            scale = style.scale,
            viewRange = style.viewRange,
            heightBlocks = style.heightBlocks
        )
    }

    /** ボスバー用の雪鬼の体力。現在のセッションに生きている雪鬼がいなければ null。 */
    fun snowOniHud(): BossHud? {
        for ((id, state) in enemyRuntimeStates) {
            if (state.type != EnemyType.SNOW_ONI) continue
            val boss = Bukkit.getEntity(id) as? LivingEntity ?: continue
            if (!boss.isValid || boss.isDead) continue
            val sid = boss.persistentDataContainer.get(PdcKeys.SESSION_ID, PersistentDataType.STRING)
            if (sid != sessionService.sessionId) continue
            val maxHealth = boss.getAttribute(Attribute.MAX_HEALTH)?.value ?: continue
            return BossHud(boss.health, maxHealth)
        }
        return null
    }

    // ---- イベントハンドラ ----

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onBearMove(event: EntityMoveEvent) {
        if (enemyRuntimeStates[event.entity.uniqueId]?.bear == null) return
        val to = event.to
        val from = event.from
        if (from.blockX == to.blockX && from.blockY == to.blockY && from.blockZ == to.blockZ) return
        if (!inBearTerritory(to)) event.isCancelled = true
    }

    @EventHandler(ignoreCancelled = true)
    fun onBearChangeBlock(event: EntityChangeBlockEvent) {
        if (enemyRuntimeStates[event.entity.uniqueId]?.bear != null) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onEnemyPathfind(event: EntityPathfindEvent) {
        // ブロック更新に伴う Paper の自動再探索も次の AI サイクルで処理する。
        val entity = event.entity
        val state = enemyRuntimeStates[entity.uniqueId]
        if (state == null && resolveEnemyType(entity) == null) return
        if (state?.navigation?.consumePathRequest() != true) event.isCancelled = true
    }

    @EventHandler(ignoreCancelled = true)
    fun onBearLeash(event: PlayerLeashEntityEvent) {
        if (event.entity.uniqueId in defeatedBears || enemyRuntimeStates[event.entity.uniqueId]?.bear != null) {
            event.isCancelled = true
        }
    }

    @EventHandler(ignoreCancelled = true)
    fun onBearTeleport(event: EntityTeleportEvent) {
        if (event.entity.uniqueId in defeatedBears || enemyRuntimeStates[event.entity.uniqueId]?.bear != null) {
            event.isCancelled = true
        }
    }

    @EventHandler(ignoreCancelled = true)
    fun onBearPortal(event: EntityPortalEvent) = onBearTeleport(event)

    @EventHandler(ignoreCancelled = true)
    fun onBearVehicleEnter(event: VehicleEnterEvent) {
        if (event.entered.uniqueId in defeatedBears || enemyRuntimeStates[event.entered.uniqueId]?.bear != null) {
            event.isCancelled = true
        }
    }

    @EventHandler
    fun onBearUnload(event: EntitiesUnloadEvent) {
        for (entity in event.entities) {
            if (enemyRuntimeStates[entity.uniqueId]?.bear != null) removeBear(entity)
            if (entity.uniqueId in defeatedBears) {
                modelBridge.detachModel(entity.uniqueId)
                entity.remove()
            }
        }
    }

    private fun removeBear(entity: Entity) {
        forgetBear(entity.uniqueId)
        entity.remove()
    }

    private fun forgetBear(id: UUID) {
        enemyRuntimeStates.remove(id)
        modelBridge.detachModel(id)
        displayFacade.removeEnemyNameplate(id)
        displayFacade.removeEnemyAlertPlate(id)
        displayFacade.removeMochiCheeks(id)
    }

    // バニラの死亡処理に渡す前に戦闘対象から外し、撃退演出だけを残す。
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onBearDamage(event: EntityDamageEvent) {
        val mob = event.entity as? Mob ?: return
        val id = mob.uniqueId
        if (id in defeatedBears) {
            event.isCancelled = true
            return
        }
        val state = enemyRuntimeStates[id] ?: return
        val bear = state.bear ?: return
        val attacker = (event as? EntityDamageByEntityEvent)?.damager
        val player = ((attacker as? Projectile)?.shooter ?: attacker) as? Player
        val active = sessionService.phase == GamePhase.ACTIVE &&
            mob.world == mapStageService.getWorld(sessionService.currentStage)
        if (bear.brain.returning || sessionService.phase == GamePhase.TRANSITIONING ||
            (active && player != null && !bear.canEngage(player))) {
            event.isCancelled = true
            return
        }
        if (event.finalDamage < mob.health) return
        event.isCancelled = true
        if (!bear.defeat(combatTick)) return
        val killer = player?.uniqueId?.takeIf { active }
        val sid = mob.persistentDataContainer.get(PdcKeys.SESSION_ID, PersistentDataType.STRING) ?: sessionService.sessionId
        defeatedBears[id] = DefeatedBear(sid, killer, combatTick + BearAction.DEFEAT.ticks)
        if (killer != null) stats?.enemyDefeated(sid, EnemyType.WINTER_BEAR, killer)
        bearSpawner.killed(combatTick)
        enemyRuntimeStates.remove(id)
        mob.persistentDataContainer.remove(PdcKeys.ENEMY_TYPE)
        state.navigation.stop(mob)
        if (mob is PolarBear) mob.isStanding = false
        mob.setAI(false)
        mob.isInvulnerable = true
        mob.isCollidable = false
        mob.velocity = Vector()
        mob.fireTicks = 0
        mob.isCustomNameVisible = false
        mob.customName(null)
        displayFacade.removeEnemyNameplate(id)
        displayFacade.removeEnemyAlertPlate(id)
        displayFacade.removeMochiCheeks(id)
        kotatsuTrapService?.onEnemyRemoved(id)
    }

    private fun finishBear(id: UUID, nextWorld: World? = null, natural: Boolean = false) {
        val bear = defeatedBears.remove(id) ?: return
        val entity = Bukkit.getEntity(id)?.takeIf { it.isValid }
        val loc = entity?.location
        forgetBear(id)
        entity?.remove()

        val session = sessionService
        if (bear.killer == null || bear.session != session.sessionId) return
        val recipients = if (nextWorld != null || entity == null) {
            session.getParticipants().sortedBy { it != bear.killer }.mapNotNull { Bukkit.getPlayer(it) }
        } else emptyList()
        if (nextWorld != null) {
            // 暗転中に持てない分は移行先の囲炉裏へ置く。
            dropBearLoot(hearthRegion.safeRespawnPoint().toLocation(nextWorld), recipients)
        } else if (natural && session.phase == GamePhase.ACTIVE) {
            if (loc != null) dropBearLoot(loc)
            else {
                val world = mapStageService.getWorld(session.currentStage) ?: return
                dropBearLoot(hearthRegion.safeRespawnPoint().toLocation(world), recipients)
            }
        }
    }

    private fun dropBearLoot(loc: Location, recipients: List<Player> = emptyList()) {
        val world = loc.world ?: return
        fun give(item: ItemId, count: Int) {
            var stack = skillService.createItem(item, count)
            for (recipient in recipients) {
                stack = recipient.inventory.addItem(stack).values.firstOrNull() ?: return
            }
            SessionDrops.drop(world, loc, stack, sessionService.sessionId)
        }
        give(ItemId.BEAR_MEAT, Random.nextInt(2, 4))
        if (Random.nextDouble() < 0.40) give(ItemId.WILD_MUSHROOM, Random.nextInt(1, 3))
        if (Random.nextDouble() < 0.30) give(ItemId.OLD_COIN, 1)
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onEnemyDamage(event: EntityDamageEvent) {
        if (isPaused && resolveEnemyType(event.entity) != null) {
            event.isCancelled = true
            return
        }
        if (event.cause == EntityDamageEvent.DamageCause.FALL &&
            resolveEnemyType(event.entity) == EnemyType.SNOW_ONI
        ) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onEntityCombust(event: EntityCombustEvent) {
        val entity = event.entity
        if (resolveEnemyType(entity) == null) return
        val hasSessionId = entity.persistentDataContainer.has(PdcKeys.SESSION_ID, PersistentDataType.STRING)
        val intentionalBurnUntil = entity.persistentDataContainer.get(
            CombatBalance.KEY_INTENTIONAL_BURN_UNTIL,
            PersistentDataType.LONG
        ) ?: Long.MIN_VALUE
        val hasIntentionalBurn = combatTick <= intentionalBurnUntil
        if (CombatLogic.shouldCancelEnemyCombust(
                hasSessionId = hasSessionId,
                isCombustByBlock = event is EntityCombustByBlockEvent,
                isCombustByEntity = event is EntityCombustByEntityEvent,
                hasIntentionalBurnFlag = hasIntentionalBurn
            )
        ) {
            event.isCancelled = true
            entity.fireTicks = 0
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    fun onCreatureSpawn(event: CreatureSpawnEvent) {
        if (event.spawnReason == CreatureSpawnEvent.SpawnReason.CUSTOM || event.entity !is Enemy) return
        if (sessionService.phase != GamePhase.ACTIVE && sessionService.phase != GamePhase.TRANSITIONING) return
        val world = event.entity.world
        if (world.name in config.mapAnchors.worlds.values || world == mapStageService.getWorld(sessionService.currentStage)) {
            event.isCancelled = true
        }
    }

    @EventHandler(ignoreCancelled = true)
    fun onEnemyTarget(event: EntityTargetLivingEntityEvent) {
        if (resolveEnemyType(event.entity) != null && event.target != null) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onEntityDamageByEntity(event: EntityDamageByEntityEvent) {
        val damager = event.damager
        val projId = damager.persistentDataContainer.get(PdcKeys.PROJECTILE_ID, PersistentDataType.STRING)
        val attackerEntity = (damager as? Projectile)?.shooter as? Entity ?: damager
        val attackerType = resolveEnemyType(attackerEntity)
        val victimType = resolveEnemyType(event.entity)
        if (isPaused && (attackerType != null || projId != null)) {
            event.isCancelled = true
            return
        }

        // 敵同士のダメージ・雪塊誤爆を完全防止
        if (CombatLogic.isFriendlyEnemyPair(attackerType, victimType) ||
            (projId == CombatBalance.PROJECTILE_ONI_BOULDER && victimType != null)
        ) {
            event.isCancelled = true
            return
        }

        // カスタム飛び道具は ProjectileHitEvent 側でダメージ＆演出を一元処理
        if (projId == CombatBalance.PROJECTILE_MOCHI ||
            projId == CombatBalance.PROJECTILE_BEAN ||
            projId == CombatBalance.PROJECTILE_ONI_BOULDER
        ) {
            event.isCancelled = true
            return
        }

        if (attackerType != null && attackerEntity.uniqueId != synchronizedStriker) {
            event.isCancelled = true
            return
        }

        val livingVictim = event.entity as? LivingEntity
        if (victimType != null && livingVictim != null && attackerEntity is Player) {
            kotatsuTrapService?.onEnemyDamagedByPlayer(livingVictim, event.finalDamage)
            if (victimType == EnemyType.SNOW_ONI && combatTick >= (enemyRuntimeStates[livingVictim.uniqueId]?.nextHurtSoundTick ?: 0L)) {
                enemyRuntimeStates[livingVictim.uniqueId]?.nextHurtSoundTick = combatTick + 4L
                livingVictim.world.playSound(livingVictim.location, Sound.BLOCK_GLASS_HIT, 0.8f, 0.65f)
                livingVictim.world.playSound(livingVictim.location, Sound.BLOCK_NOTE_BLOCK_BASEDRUM, 0.65f, 0.62f)
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun recordSnowOniDamage(event: EntityDamageByEntityEvent) {
        val boss = event.entity as? LivingEntity ?: return
        if (resolveEnemyType(boss) != EnemyType.SNOW_ONI) return
        val attacker = ((event.damager as? Projectile)?.shooter ?: event.damager) as? Player ?: return
        val sid = boss.persistentDataContainer.get(PdcKeys.SESSION_ID, PersistentDataType.STRING)
        stats?.damageBoss(sid, attacker.uniqueId, event.finalDamage.coerceAtMost(boss.health))
    }

    @EventHandler
    fun onProjectileHit(event: ProjectileHitEvent) {
        val proj = event.entity
        val projId = proj.persistentDataContainer.get(PdcKeys.PROJECTILE_ID, PersistentDataType.STRING) ?: return
        displayFacade.removeProjectileDisplay(proj.uniqueId)
        if (isPaused) {
            proj.remove()
            return
        }

        when (projId) {
            CombatBalance.PROJECTILE_MOCHI -> handleMochiProjectileHit(proj, event.hitEntity)
            CombatBalance.PROJECTILE_BEAN -> handleBeanProjectileHit(proj, event.hitEntity)
            CombatBalance.PROJECTILE_ONI_BOULDER -> handleOniBoulderHit(proj, event)
        }
    }

    private fun handleBeanProjectileHit(proj: Projectile, hitEntity: Entity?) {
        val impactLoc = proj.location
        val world = impactLoc.world
        val shooter = proj.shooter as? Player

        val target = hitEntity as? LivingEntity
        val targetType = resolveEnemyType(target)
        if (target != null && targetType != null && !target.isDead &&
            enemyRuntimeStates[target.uniqueId]?.bear?.let { shooter != null && it.canEngage(shooter) } != false &&
            BeanMachineGunLogic.canDamageTarget(targetType, isPlayer = target is Player, isAllyNpc = false)) {
            val damage = BeanMachineGunLogic.computeDamage(targetType)
            val isOniBonus = BeanMachineGunLogic.isOniBonusTarget(targetType)

            // 高速連射した豆がバニラ無敵時間で消えずに連続ヒットするよう短縮する
            target.noDamageTicks = 0
            if (shooter != null) {
                damageEnemy(target, damage, shooter)
                kotatsuTrapService?.onEnemyDamagedByPlayer(target, damage)
            } else {
                target.damage(damage)
            }
            if (target.isValid && !target.isDead) {
                val mob = target as? Mob
                val state = enemyRuntimeStates[target.uniqueId]
                if (mob != null && state != null && canReceiveImpact(mob) &&
                    state.bear?.brain?.canTakeImpact(false, combatTick) != false && state.clock.beanImpact(combatTick)) {
                    applyImpact(mob, state, shooter?.location ?: impactLoc.clone().subtract(proj.velocity), blownAway = false)
                } else {
                    state?.bear?.react(BearAction.HURT, combatTick)
                }
                target.noDamageTicks = CombatBalance.BEAN_HIT_NO_DAMAGE_TICKS
                updateNameplate(target, targetType)
            }

            if (isOniBonus) {
                world?.playSound(impactLoc, Sound.BLOCK_NOTE_BLOCK_CHIME, 0.45f, 1.8f)
                world?.spawnParticle(
                    Particle.DUST,
                    impactLoc,
                    5,
                    0.22,
                    0.22,
                    0.22,
                    0.0,
                    Particle.DustOptions(Color.fromRGB(0xFFD54F), 1.0f)
                )
                world?.spawnParticle(
                    Particle.DUST,
                    impactLoc,
                    4,
                    0.18,
                    0.18,
                    0.18,
                    0.0,
                    Particle.DustOptions(Color.fromRGB(0xFFFFFF), 0.9f)
                )
                world?.spawnParticle(Particle.WAX_ON, impactLoc, 2, 0.16, 0.16, 0.16, 0.02)
            } else {
                world?.playSound(impactLoc, Sound.BLOCK_WOOD_HIT, 0.4f, 1.6f)
                world?.spawnParticle(
                    Particle.DUST,
                    impactLoc,
                    3,
                    0.14,
                    0.14,
                    0.14,
                    0.0,
                    Particle.DustOptions(Color.fromRGB(0xE8C060), 0.8f)
                )
            }
        } else {
            world?.playSound(impactLoc, Sound.BLOCK_WOOD_HIT, 0.25f, 1.8f)
            world?.spawnParticle(
                Particle.DUST,
                impactLoc,
                2,
                0.08,
                0.08,
                0.08,
                0.0,
                Particle.DustOptions(Color.fromRGB(0xE8C060), 0.7f)
            )
        }
        proj.remove()
    }

    private fun handleMochiProjectileHit(proj: Projectile, hitEntity: Entity?) {
        val impactLoc = proj.location
        val world = impactLoc.world
        val shooter = proj.shooter as? Player
        val shooterRaw = proj.persistentDataContainer.get(
            CombatBalance.KEY_MOCHI_SHOOTER_TYPE,
            PersistentDataType.STRING
        )
        val shooterType = shooterRaw?.let { runCatching { MochiShooterType.valueOf(it) }.getOrNull() }
            ?: if (shooter != null) MochiShooterType.PLAYER else MochiShooterType.ALLY_TURRET

        val ammoRaw = proj.persistentDataContainer.get(
            CombatBalance.KEY_MOCHI_AMMO_TYPE,
            PersistentDataType.STRING
        )
        val ammoType = ammoRaw?.let { runCatching { MochiAmmoType.valueOf(it) }.getOrNull() }
            ?: MochiAmmoType.FRESH
        val sid = proj.persistentDataContainer.get(PdcKeys.SESSION_ID, PersistentDataType.STRING)
            ?: sessionService.sessionId

        // ずんだ餅弾：敵・地面どちらに命中しても広範囲ずんだエリアを展開（餅詰まりクリティカル／大技キャンセルなし）
        if (ammoType == MochiAmmoType.ZUNDA) {
            val zoneCenter = hitEntity?.location ?: impactLoc
            spawnZundaZone(zoneCenter, shooter?.uniqueId, sid)

            val target = hitEntity as? LivingEntity
            val targetType = resolveEnemyType(target)
            if (target != null && targetType != null && !target.isDead) {
                val directDamage = if (targetType == EnemyType.SNOW_ONI) {
                    CombatBalance.ZUNDA_MOCHI_DIRECT_DAMAGE_BOSS
                } else {
                    CombatBalance.ZUNDA_MOCHI_DIRECT_DAMAGE_NORMAL
                }
                val bear = enemyRuntimeStates[target.uniqueId]?.bear
                if (bear != null && (shooter == null || !bear.canEngage(shooter))) {
                    proj.remove()
                    return
                }
                bear?.react(BearAction.ZUNDA_STUCK, combatTick)
                if (shooter != null) {
                    damageEnemy(target, directDamage, shooter)
                    kotatsuTrapService?.onEnemyDamagedByPlayer(target, directDamage)
                } else {
                    target.damage(directDamage)
                }
                if (target.isValid && !target.isDead) {
                    updateNameplate(target, targetType)
                }
            }
            proj.remove()
            return
        }

        world?.playSound(impactLoc, Sound.ENTITY_SLIME_SQUISH, 0.85f, 1.25f)
        world?.spawnParticle(
            Particle.BLOCK,
            impactLoc,
            12,
            0.22,
            0.22,
            0.22,
            0.06,
            Material.SNOW_BLOCK.createBlockData()
        )

        val target = hitEntity as? LivingEntity
        val targetType = resolveEnemyType(target)
        if (target != null && targetType != null && !target.isDead) {
            var damage = if (shooterType == MochiShooterType.ALLY_TURRET) {
                AllySummonBalance.ALLY_TURRET_DAMAGE
            } else {
                when (ammoType) {
                    MochiAmmoType.ROASTED -> if (targetType == EnemyType.SNOW_ONI) {
                        CombatBalance.ROASTED_MOCHI_DAMAGE_BOSS
                    } else {
                        CombatBalance.ROASTED_MOCHI_DAMAGE_NORMAL
                    }
                    MochiAmmoType.FRESH, MochiAmmoType.ZUNDA -> if (targetType == EnemyType.SNOW_ONI) {
                        CombatBalance.MOCHI_DAMAGE_BOSS
                    } else {
                        CombatBalance.MOCHI_DAMAGE_NORMAL
                    }
                }
            }

            val state = enemyRuntimeStates[target.uniqueId]
            if (state?.bear?.let { shooterType != MochiShooterType.PLAYER || shooter == null || !it.canEngage(shooter) } == true) {
                proj.remove()
                return
            }
            val lookDir = target.eyeLocation.direction
            val mouthBoneName = state?.modelDef?.mouthBone
            val mouthBoneLoc = if (mouthBoneName != null) {
                modelBridge.getBoneWorldLocation(target, mouthBoneName)
            } else {
                null
            }
            val bear = state?.bear
            val open = bear?.brain?.mouthOpen(combatTick) ?: (state?.actionState == EnemyActionState.MOUTH_OPEN)
            val isCrit = shooterType == MochiShooterType.PLAYER && (bear == null || ammoType == MochiAmmoType.FRESH) && (
                (mouthBoneLoc != null && CombatLogic.isMouthStuffCritHitAtBone(
                    isMouthOpen = open,
                    shooterType = shooterType,
                    boneX = mouthBoneLoc.x,
                    boneY = mouthBoneLoc.y,
                    boneZ = mouthBoneLoc.z,
                    hitRadius = state?.modelDef?.mouthHitRadius ?: 0.85,
                    impactX = impactLoc.x,
                    impactY = impactLoc.y,
                    impactZ = impactLoc.z,
                    entityLookX = lookDir.x,
                    entityLookZ = lookDir.z,
                    projectileVelX = proj.velocity.x,
                    projectileVelY = proj.velocity.y,
                    projectileVelZ = proj.velocity.z,
                    ammoType = ammoType
                )) || (CombatLogic.allowsMouthHeightFallback(targetType, mouthBoneLoc != null) && CombatLogic.isMouthStuffCritHit(
                    isMouthOpen = open,
                    shooterType = shooterType,
                    hitY = impactLoc.y,
                    entityY = target.location.y,
                    entityHeight = target.height,
                    entityLookX = lookDir.x,
                    entityLookZ = lookDir.z,
                    projectileVelX = proj.velocity.x,
                    projectileVelZ = proj.velocity.z,
                    ammoType = ammoType
                ))
            )

            if (isCrit && state != null) {
                displayFacade.removeEnemyAlertPlate(target.uniqueId)
                val faceLoc = mouthBoneLoc ?: target.eyeLocation.clone().add(0.0, -target.height * 0.1, 0.0)
                when (targetType) {
                    EnemyType.WINTER_BEAR -> {
                        stats?.mochiCritical(sid, shooter?.uniqueId, cancelled = false)
                        damage += CombatBalance.BANDIT_STUFFED_BONUS_DAMAGE
                        bear?.react(BearAction.MOCHI_MOUTH_HIT, combatTick)
                        if (state.modelDef == null) {
                            displayFacade.attachMochiCheeks(target, BearAction.MOCHI_MOUTH_HIT.ticks.toInt(), sid)
                        }
                        target.world.spawnParticle(Particle.CLOUD, faceLoc, 16, 0.4, 0.3, 0.4, 0.06)
                        target.world.spawnParticle(Particle.SNOWFLAKE, faceLoc, 14, 0.4, 0.3, 0.4, 0.08)
                        target.world.playSound(faceLoc, Sound.ENTITY_PLAYER_ATTACK_CRIT, 1.0f, 1.15f)
                        target.world.playSound(faceLoc, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.9f, 1.35f)
                        shooter?.sendActionBar(mm.deserialize("<gold><bold>【餅詰まりクリティカル！】</bold></gold> <yellow>冬熊がひるんだ！</yellow>"))
                    }
                    EnemyType.BANDIT -> {
                        stats?.mochiCritical(sid, shooter?.uniqueId, cancelled = false)
                        damage += CombatBalance.BANDIT_STUFFED_BONUS_DAMAGE
                        state.clock.stuffMouth()
                        state.stateRemainingTicks = CombatBalance.BANDIT_STUFFED_STUN_TICKS
                        state.mouthStuffedElapsedTicks = 0L
                        if (state.modelDef == null) {
                            displayFacade.attachMochiCheeks(target, CombatBalance.BANDIT_STUFFED_STUN_TICKS.toInt(), sid)
                        } else {
                            playEnemyStateAnim(target, state, "mochi_mouth_hit", loop = null, forceRestart = true, protectTicks = 20L)
                        }

                        // 確定で強化用・盗品ボーナスをドロップ
                        val targetWorld = target.world
                        dropEnemyItem(targetWorld, target.location, skillService.createItem(ItemId.SCRAP, 1))
                        val bonusItem = if (Random.nextBoolean()) ItemId.FIREWOOD else ItemId.SNOW_VEGETABLE
                        dropEnemyItem(targetWorld, target.location, skillService.createItem(bonusItem, 1))

                        targetWorld.spawnParticle(Particle.CLOUD, faceLoc, 16, 0.4, 0.3, 0.4, 0.06)
                        targetWorld.spawnParticle(Particle.SNOWFLAKE, faceLoc, 14, 0.4, 0.3, 0.4, 0.08)
                        targetWorld.playSound(faceLoc, Sound.ENTITY_PLAYER_ATTACK_CRIT, 1.0f, 1.15f)
                        targetWorld.playSound(faceLoc, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.9f, 1.35f)
                        shooter?.sendActionBar(
                            mm.deserialize("<gold><bold>【餅詰まりクリティカル！】</bold></gold> <yellow>野盗が4秒スタン＆盗品ドロップ！</yellow>")
                        )
                    }
                    EnemyType.SNOW_ONI -> {
                        stats?.mochiCritical(sid, shooter?.uniqueId, cancelled = state.pendingOniSkill != null)
                        damage += CombatBalance.SNOW_ONI_CANCEL_BONUS_DAMAGE
                        state.pendingOniSkill = null
                        state.pendingOniTargetLoc = null
                        state.clock.stuffMouth()
                        state.stateRemainingTicks = CombatBalance.SNOW_ONI_CANCEL_STUN_TICKS
                        state.mouthStuffedElapsedTicks = 0L
                        if (state.modelDef == null) {
                            displayFacade.attachMochiCheeks(target, CombatBalance.SNOW_ONI_CANCEL_STUN_TICKS.toInt(), sid)
                        } else {
                            playEnemyStateAnim(target, state, "mochi_mouth_hit", loop = null, forceRestart = true, protectTicks = 12L)
                        }

                        val targetWorld = target.world
                        targetWorld.spawnParticle(Particle.CLOUD, faceLoc, 28, 0.9, 0.6, 0.9, 0.1)
                        targetWorld.spawnParticle(Particle.TOTEM_OF_UNDYING, faceLoc, 24, 0.9, 0.7, 0.9, 0.18)
                        targetWorld.playSound(faceLoc, Sound.ENTITY_PLAYER_ATTACK_CRIT, 1.0f, 0.85f)
                        targetWorld.playSound(faceLoc, Sound.BLOCK_BELL_USE, 1.0f, 1.25f)
                        hudService.pushToast(
                            mm.deserialize("<gold><bold>雪鬼の口にお餅を詰めた！大技キャンセル！</bold></gold>"),
                            ToastPriority.EVENT,
                            80L
                        )
                        shooter?.sendActionBar(
                            mm.deserialize("<gold><bold>【大技キャンセル！】</bold></gold> <aqua>雪鬼が2.5秒怯んだ！</aqua>")
                        )
                    }
                    EnemyType.ONI_MINION -> Unit
                }
            }

            if (ammoType == MochiAmmoType.ROASTED) {
                val targetWorld = target.world
                val fxLoc = target.location.clone().add(0.0, target.height * 0.5, 0.0)
                targetWorld.spawnParticle(Particle.FLAME, fxLoc, 14, 0.35, 0.35, 0.35, 0.04)
                targetWorld.spawnParticle(Particle.SMOKE, fxLoc, 10, 0.3, 0.3, 0.3, 0.03)
                targetWorld.playSound(fxLoc, Sound.BLOCK_FIRE_EXTINGUISH, 0.75f, 1.3f)
                igniteWithMochi(target)
                if (targetType == EnemyType.BANDIT) {
                    val droppedMat = listOf(ItemId.SCRAP, ItemId.FIREWOOD, ItemId.SNOW_VEGETABLE).random()
                    dropEnemyItem(targetWorld, target.location, skillService.createItem(droppedMat, 1))
                }
                bear?.react(BearAction.MOCHI_HOT, combatTick)
            } else if (bear != null) {
                if (!isCrit) {
                    val high = impactLoc.y >= target.location.y + target.height * CombatBalance.HEAD_HIT_HEIGHT_RATIO
                    bear.react(if (high) BearAction.MOCHI_NOSE else BearAction.MOCHI_STUCK, combatTick)
                }
            } else if (state != null && state.actionState == EnemyActionState.NORMAL &&
                !state.clock.resistsFlinch(combatTick) && state.oneShotAnimTicks <= 0L) {
                playEnemyStateAnim(target, state, "hurt", loop = null, forceRestart = true, protectTicks = 10L)
            }

            val dealDamage = {
                damageEnemy(target, damage, shooter)
                if (shooter != null) kotatsuTrapService?.onEnemyDamagedByPlayer(target, damage)
            }
            if (ammoType == MochiAmmoType.ROASTED && target is Mob && state != null) {
                val flinched = state.clock.roastedHit(combatTick) {
                    target.noDamageTicks = 0
                    dealDamage()
                    canReceiveImpact(target)
                }
                if (flinched) {
                    val origin = shooter?.location ?: impactLoc.clone().subtract(proj.velocity)
                    applyImpact(target, state, origin, blownAway = false)
                }
            } else {
                dealDamage()
            }
            updateNameplate(target, targetType)
            if (target.uniqueId in defeatedBears) {
                proj.remove()
                return
            }
            if (ammoType == MochiAmmoType.ROASTED && bear == null) {
                applyEnemyImpact(target, shooter?.location ?: impactLoc.clone().subtract(proj.velocity), blownAway = false)
            }

            if (bear == null && ammoType == MochiAmmoType.FRESH && !target.isDead && target.health > 0.0 &&
                (isCrit || state?.clock?.resistsFlinch(combatTick) != true) &&
                kotatsuTrapService?.isEnemySleeping(target.uniqueId) != true) {
                val anchor = resolveGroundAnchor(target.location)
                if (targetType == EnemyType.SNOW_ONI) {
                    if (displayFacade.canApplyMochiToBoss(target.uniqueId)) {
                        displayFacade.recordBossMochiApplied(target.uniqueId)
                        displayFacade.spawnStretchingMochi(anchor, target, MochiStretchMath.BOSS_TETHER_TICKS, sid)
                    } else {
                        target.world.playSound(target.location, Sound.BLOCK_SLIME_BLOCK_HIT, 0.7f, 0.65f)
                    }
                } else {
                    displayFacade.spawnStretchingMochi(anchor, target, MochiStretchMath.NORMAL_TETHER_TICKS, sid)
                }
            }
        }
        proj.remove()
    }

    private fun handleOniBoulderHit(proj: Projectile, event: ProjectileHitEvent) {
        val impactLoc = event.hitEntity?.location
            ?: event.hitBlock?.location?.add(0.5, 0.5, 0.5)
            ?: proj.location
        val world = impactLoc.world
        if (world != null) {
            world.spawnParticle(Particle.SNOWFLAKE, impactLoc, 28, 0.8, 0.6, 0.8, 0.06)
            world.spawnParticle(
                Particle.BLOCK,
                impactLoc,
                22,
                0.6,
                0.5,
                0.6,
                0.08,
                Material.PACKED_ICE.createBlockData()
            )
            world.playSound(impactLoc, Sound.BLOCK_GLASS_BREAK, 1.0f, 0.75f)
            world.playSound(impactLoc, Sound.ENTITY_GENERIC_EXPLODE, 0.45f, 1.35f)

            kotatsuTrapService?.checkAndSmashByOniBoulder(impactLoc)
            if (hearthRegion.distanceToSurface(impactLoc) <= combatTuning.snowOniBoulderHearthHitRadius) {
                baseDefenseService.damageHearth(bossHearthDamage(combatTuning.snowOniBoulderHearthDamage), "snow_oni_boulder")
            }

            val shooter = proj.shooter as? LivingEntity
            val damage = bossPlayerDamage(combatTuning.snowOniBoulderPlayerDamage)
            val splashRadiusSq = combatTuning.snowOniBoulderSplashRadius * combatTuning.snowOniBoulderSplashRadius
            for (player in world.players) {
                if (player.isDead ||
                    player.gameMode == GameMode.CREATIVE ||
                    player.gameMode == GameMode.SPECTATOR ||
                    temperatureService.isFrozen(player.uniqueId) ||
                    isDownedProvider(player.uniqueId)
                ) {
                    continue
                }
                val directHit = player == event.hitEntity
                if (directHit || player.location.distanceSquared(impactLoc) <= splashRadiusSq) {
                    if (shooter != null) {
                        damageFromEnemy(player, damage, shooter)
                    } else {
                        player.damage(damage)
                    }
                    val nextTemp = temperatureService.getBodyTemperature(player.uniqueId) -
                        combatTuning.snowOniBoulderBodyTempDrop
                    temperatureService.setBodyTemperature(player.uniqueId, nextTemp)
                    player.freezeTicks = (player.freezeTicks + 80).coerceAtMost(160)
                    player.sendMessage(
                        mm.deserialize(
                            "<aqua>❄ 雪鬼の極寒雪塊を受けた！</aqua> " +
                                "<red>(体温 -${combatTuning.snowOniBoulderBodyTempDrop.toInt()}%)</red>"
                        )
                    )
                }
            }
        }
        proj.remove()
    }

    @EventHandler(ignoreCancelled = true)
    fun onEntityDeath(event: EntityDeathEvent) {
        val entity = event.entity
        if (entity.uniqueId in defeatedBears) {
            event.drops.clear()
            event.droppedExp = 0
            return
        }
        val type = resolveEnemyType(entity) ?: return
        // 撃退済みの冬熊と同様、報酬処理の前に敵タグを外して二重付与を防ぐ。
        entity.persistentDataContainer.remove(PdcKeys.ENEMY_TYPE)
        if (type != EnemyType.WINTER_BEAR) {
            stats?.enemyDefeated(entity.persistentDataContainer.get(PdcKeys.SESSION_ID, PersistentDataType.STRING), type, entity.killer?.uniqueId)
        }

        event.drops.clear()
        event.droppedExp = 0
        val deadState = enemyRuntimeStates.remove(entity.uniqueId)
        if (deadState?.modelDef != null && modelBridge.hasEntityModel(entity.uniqueId)) {
            // トラッカーは死亡モーションの終了後、エンティティ消滅時に破棄する。
            val clipTicks = deadState.modelDef?.animation("defeat")?.let { modelBridge.animationTicks(entity, it) }
            val speed = EnemyAnimationTiming.speedToFit(clipTicks, DEATH_TICKS, DEATH_TICKS)
            playEnemyStateAnim(entity, deadState, "defeat", loop = null, forceRestart = true, speed = speed)
        }
        kotatsuTrapService?.onEnemyRemoved(entity.uniqueId)
        displayFacade.removeEnemyAlertPlate(entity.uniqueId)
        displayFacade.removeEnemyNameplate(entity.uniqueId)
        displayFacade.removeMochiCheeks(entity.uniqueId)

        val loc = entity.location
        val world = loc.world ?: return

        when (type) {
            EnemyType.WINTER_BEAR -> bearSpawner.killed(combatTick)
            EnemyType.BANDIT -> {
                val bonus = isShogatsuRaidActive() && gateNegotiation.bonusBandits &&
                    entity.persistentDataContainer.get(PdcKeys.SESSION_ID, PersistentDataType.STRING) == sessionService.sessionId &&
                    mapStageService.getWorld(SeasonStage.SHOGATSU) == world
                val scrapCount = if (bonus) {
                    if (Random.nextDouble() < 0.9) 4 else 2
                } else {
                    if (Random.nextDouble() < 0.5) 2 else 1
                }
                dropEnemyItem(world, loc, skillService.createItem(ItemId.SCRAP, scrapCount))
                if (Random.nextDouble() < if (bonus) 0.95 else 0.65) {
                    dropEnemyItem(world, loc, skillService.createItem(ItemId.FIREWOOD, if (bonus) 3 else 1))
                }
                if (Random.nextDouble() < 0.45) {
                    dropEnemyItem(world, loc, skillService.createItem(ItemId.SNOW_VEGETABLE, 1))
                }
                if (Random.nextDouble() < 0.30) {
                    dropEnemyItem(world, loc, skillService.createItem(ItemId.FRESH_MOCHI, 2))
                }
                if (Random.nextDouble() < 0.25) {
                    SessionDrops.drop(world, loc, skillService.createItem(ItemId.RIVER_FISH, 1), sessionService.sessionId)
                }
                if (Random.nextDouble() < 0.25) {
                    SessionDrops.drop(world, loc, skillService.createItem(ItemId.RICE, 1), sessionService.sessionId)
                }
                if (Random.nextDouble() < 0.45) {
                    SessionDrops.drop(world, loc, skillService.createItem(ItemId.OLD_COIN, 1), sessionService.sessionId)
                }
            }
            EnemyType.ONI_MINION -> {
                if (Random.nextDouble() < 0.50) {
                    dropEnemyItem(world, loc, skillService.createItem(ItemId.FRESH_MOCHI, 2))
                }
                if (Random.nextDouble() < 0.40) {
                    dropEnemyItem(world, loc, skillService.createItem(ItemId.FIREWOOD, 1))
                }
            }
            EnemyType.SNOW_ONI -> {
                val burst = loc.clone().add(0.0, 1.5, 0.0)
                world.spawnParticle(Particle.TOTEM_OF_UNDYING, burst, 60, 1.4, 1.2, 1.4, 0.25)
                world.spawnParticle(Particle.SNOWFLAKE, burst, 50, 1.8, 1.4, 1.8, 0.08)
                world.spawnParticle(Particle.END_ROD, burst, 35, 1.2, 1.2, 1.2, 0.12)
                for (player in Bukkit.getOnlinePlayers()) {
                    player.playSound(player.location, Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.9f, 1.0f)
                    player.playSound(player.location, Sound.ENTITY_WITHER_DEATH, 0.8f, 1.2f)
                }
                stopSpawning()
                onSnowOniDefeated()
            }
        }
    }
}
