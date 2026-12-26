package jp.contest.winter.world

import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.FadeStyle
import jp.contest.winter.api.GameConfig
import jp.contest.winter.api.HudService
import jp.contest.winter.api.MapStageService
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.api.ZoneId
import org.bukkit.Bukkit
import org.bukkit.Difficulty
import org.bukkit.GameRules
import org.bukkit.Location
import org.bukkit.Particle
import org.bukkit.World
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask
import java.io.File
import kotlin.math.floor

/**
 * 4ワールドシームレス切替・チャンク常時ロード・暗転/白転フェード演出・環境制御。
 */
class MapStageServiceImpl(
    private val plugin: JavaPlugin,
    private val configProvider: () -> GameConfig,
    private val hudService: HudService,
    private val enemyPoints: () -> List<AnchorPoint>
) : MapStageService {

    private val config: GameConfig get() = configProvider()

    private data class HookEntry(
        val id: String,
        val priority: Int,
        val hook: (from: SeasonStage, to: SeasonStage, targetWorld: World) -> Unit
    )

    private val blackoutHooks = mutableListOf<HookEntry>()
    private val preTeleportHooks = linkedMapOf<String, () -> Unit>()
    private val warnedMissingWorlds = mutableSetOf<String>()
    private val forceLoadedChunks = linkedMapOf<String, MutableSet<Pair<Int, Int>>>()

    private var forceLoadChunkRadius: Int = 2
    private var cherryParticleTask: BukkitTask? = null
    private var pendingBlackoutTask: BukkitTask? = null

    var activeStage: SeasonStage = SeasonStage.SHIWASU
        internal set

    var isTransitioning: Boolean = false
        private set

    /**
     * 暗転完了直後・テレポート直前に呼ばれる内部フック（例: 就寝騎乗解除）。
     */
    var preTeleportHook: (() -> Unit)? = null

    /**
     * ワールド切替で旧ワールドから離脱する直前に旧ワールド名を通知するフック（モデルトラッカー破棄用）。
     */
    var onWorldLeaving: ((String) -> Unit)? = null

    /**
     * 強制移行時の未就寝者送還などで特定プレイヤーの移動先を上書きする一時コールバック。
     */
    var participantTeleportOverride: ((Player, World) -> Location?)? = null
    internal var transitionPlayers: () -> Collection<Player> = { Bukkit.getOnlinePlayers() }
    private var blackoutPaused = false
    private var deferredBlackout: Runnable? = null

    internal fun setBlackoutPaused(paused: Boolean) {
        blackoutPaused = paused
        if (!paused) {
            val resume = deferredBlackout
            deferredBlackout = null
            resume?.run()
        }
    }

    override fun onEnable() {
        val anchorsFile = File(plugin.dataFolder, GameConfig.MAP_ANCHORS_RESOURCE_PATH)
        if (anchorsFile.exists()) {
            val yaml = YamlConfiguration.loadConfiguration(anchorsFile)
            forceLoadChunkRadius = yaml.getInt("force-load-chunk-radius", 2).coerceIn(0, 6)
        }
    }

    override fun onDisable() {
        cancelPendingTransition()
        stopCherryParticles()
        releaseAllForceLoadedChunks()
        isTransitioning = false
    }

    fun onConfigReloaded() {
        warnedMissingWorlds.clear()
    }

    /**
     * 暗転フェード中（遅延実行待ち）の遷移を破棄する。
     * 敗北・強制終了が暗転待機中に起きた場合に、終了済み試合が次ワールドで再開するのを防ぐ。
     * @return 待機中の遷移を破棄した場合 true
     */
    fun cancelPendingTransition(): Boolean {
        if (pendingBlackoutTask == null && deferredBlackout == null) return false
        pendingBlackoutTask?.cancel()
        pendingBlackoutTask = null
        deferredBlackout = null
        participantTeleportOverride = null
        isTransitioning = false
        return true
    }

    fun getDedicatedWorld(stage: SeasonStage): World? {
        val worldName = config.mapAnchors.worlds[stage] ?: stage.worldName
        return Bukkit.getWorld(worldName)
    }

    private fun resolveFallbackWorld(): World? {
        val activeOnlineWorld = Bukkit.getOnlinePlayers().firstOrNull()?.world
        return activeOnlineWorld ?: Bukkit.getWorlds().firstOrNull()
    }

    override fun getWorld(stage: SeasonStage): World? {
        val dedicated = getDedicatedWorld(stage)
        if (dedicated != null) return dedicated

        val worldName = config.mapAnchors.worlds[stage] ?: stage.worldName
        val fallback = resolveFallbackWorld()
        if (fallback != null && warnedMissingWorlds.add(worldName)) {
            plugin.logger.warning(
                "[MapStageService] ワールド '$worldName' が未ロードのため、" +
                    "フォールバックワールド '${fallback.name}' で安全モード実行します。"
            )
        }
        return fallback
    }

    override fun resolveSameCoordinates(location: Location, targetStage: SeasonStage): Location? {
        val targetWorld = getWorld(targetStage) ?: return null
        return Location(targetWorld, location.x, location.y, location.z, location.yaw, location.pitch)
    }

    override fun resolveAnchor(anchor: AnchorPoint, stage: SeasonStage): Location? {
        val targetWorld = getWorld(stage) ?: return null
        return anchor.toLocation(targetWorld)
    }

    internal var zoneProvider: ((Location) -> ZoneId?)? = null

    override fun resolveZone(location: Location): ZoneId =
        (zoneProvider?.invoke(location) ?: config.zoneAt(location)) ?: ZoneId.BASE_TOWN

    override fun registerBlackoutHook(
        id: String,
        priority: Int,
        hook: (from: SeasonStage, to: SeasonStage, targetWorld: World) -> Unit
    ) {
        blackoutHooks.removeAll { it.id == id }
        blackoutHooks.add(HookEntry(id, priority, hook))
        blackoutHooks.sortByDescending { it.priority }
    }

    override fun unregisterBlackoutHook(id: String) {
        blackoutHooks.removeAll { it.id == id }
    }

    fun registerPreTeleportHook(id: String, hook: () -> Unit) {
        preTeleportHooks[id] = hook
    }

    fun unregisterPreTeleportHook(id: String) {
        preTeleportHooks.remove(id)
    }

    fun updateForceLoadedChunks(targetWorld: World) {
        val hearth = config.mapAnchors.hearth
        val centerChunkX = floor(hearth.x).toInt() shr 4
        val centerChunkZ = floor(hearth.z).toInt() shr 4

        // 旧ワールド側のフォースロードを解除（同一ワールドなら維持）
        val iterator = forceLoadedChunks.entries.iterator()
        while (iterator.hasNext()) {
            val (worldName, chunks) = iterator.next()
            if (worldName != targetWorld.name) {
                val oldWorld = Bukkit.getWorld(worldName)
                if (oldWorld != null) {
                    chunks.forEach { (cx, cz) -> oldWorld.setChunkForceLoaded(cx, cz, false) }
                }
                iterator.remove()
            }
        }

        val owned = forceLoadedChunks.getOrPut(targetWorld.name) { linkedSetOf() }
        for (cx in (centerChunkX - forceLoadChunkRadius)..(centerChunkX + forceLoadChunkRadius)) {
            for (cz in (centerChunkZ - forceLoadChunkRadius)..(centerChunkZ + forceLoadChunkRadius)) {
                if (owned.add(cx to cz)) {
                    targetWorld.setChunkForceLoaded(cx, cz, true)
                }
            }
        }

        val anchors = config.mapAnchors
        val extraPoints = buildList {
            anchors.nabePots.forEach { add(it.point) }
            add(anchors.repairDepot)
            anchors.gateThermometers.forEach { add(it.point) }
            anchors.futons.forEach { add(it.point) }
            addAll(enemyPoints())
        }
        for (pt in extraPoints) {
            val dx = pt.x - hearth.x
            val dz = pt.z - hearth.z
            if (dx * dx + dz * dz > 200.0 * 200.0) continue
            val cx = floor(pt.x).toInt() shr 4
            val cz = floor(pt.z).toInt() shr 4
            if (owned.add(cx to cz)) {
                targetWorld.setChunkForceLoaded(cx, cz, true)
            }
        }
    }

    internal fun retainLoadedSpawnChunk(world: World, x: Int, z: Int) {
        if (!world.isChunkLoaded(x, z) || world.isChunkForceLoaded(x, z)) return
        world.setChunkForceLoaded(x, z, true)
        forceLoadedChunks.getOrPut(world.name) { linkedSetOf() }.add(x to z)
    }

    fun releaseAllForceLoadedChunks() {
        for ((worldName, chunks) in forceLoadedChunks) {
            val world = Bukkit.getWorld(worldName) ?: continue
            chunks.forEach { (cx, cz) -> world.setChunkForceLoaded(cx, cz, false) }
        }
        forceLoadedChunks.clear()
    }

    fun clearWeather(world: World) {
        world.setStorm(false)
        world.isThundering = false
        world.clearWeatherDuration = 20 * 600
    }

    fun clearAllWorldsWeather() {
        val worlds = linkedSetOf<World>()
        SeasonStage.entries.forEach { stage ->
            getDedicatedWorld(stage)?.let { worlds.add(it) }
        }
        Bukkit.getOnlinePlayers().forEach { worlds.add(it.world) }
        if (worlds.isEmpty()) {
            worlds.addAll(Bukkit.getWorlds())
        }
        worlds.forEach { clearWeather(it) }
    }

    fun applyWorldEnvironment(world: World, stage: SeasonStage) {
        world.setGameRule(GameRules.SPAWN_MOBS, false)
        world.setGameRule(GameRules.SPAWN_PATROLS, false)
        world.setGameRule(GameRules.ADVANCE_TIME, false)
        world.setGameRule(GameRules.ADVANCE_WEATHER, false)
        if (stage != SeasonStage.RISSHUN && world.difficulty == Difficulty.PEACEFUL) {
            world.difficulty = Difficulty.NORMAL
            plugin.logger.info("[MapStageService] 敵スポーン保護のためワールド '${world.name}' の難易度を NORMAL に変更しました。")
        }
        if (stage.isNight) {
            world.time = 18000L
            world.setStorm(true)
            stopCherryParticles()
        } else {
            world.time = 1000L
            clearWeather(world)
            startCherryParticles(world)
        }
    }

    private fun startCherryParticles(world: World) {
        stopCherryParticles()
        val hearth = config.mapAnchors.hearth
        cherryParticleTask = Bukkit.getScheduler().runTaskTimer(
            plugin,
            Runnable {
                val hearthLoc = hearth.toLocation(world).add(0.0, 5.0, 0.0)
                world.spawnParticle(Particle.CHERRY_LEAVES, hearthLoc, 10, 8.0, 3.0, 8.0, 0.02)
                for (player in world.players) {
                    val pLoc = player.location.add(0.0, 4.0, 0.0)
                    world.spawnParticle(Particle.CHERRY_LEAVES, pLoc, 6, 5.0, 2.0, 5.0, 0.02)
                }
            },
            10L,
            10L
        )
    }

    fun stopCherryParticles() {
        cherryParticleTask?.cancel()
        cherryParticleTask = null
    }

    override fun transitionTo(
        targetStage: SeasonStage,
        fadeStyle: FadeStyle,
        onBlackout: ((World) -> Unit)?,
        onComplete: (() -> Unit)?
    ) {
        if (isTransitioning) {
            plugin.logger.warning("[MapStageService] 遷移中のため重複呼び出し（-> $targetStage）をスキップしました。")
            return
        }
        isTransitioning = true

        val executeBlackout = Runnable {
            pendingBlackoutTask = null
            try {
                preTeleportHook?.invoke()
                preTeleportHooks.values.toList().forEach { it.invoke() }

                val targetWorld = getWorld(targetStage)
                if (targetWorld != null) {
                    val fromStage = activeStage
                    val oldWorld = getWorld(fromStage)
                    if (oldWorld != null && oldWorld.name != targetWorld.name) {
                        onWorldLeaving?.invoke(oldWorld.name)
                    }
                    updateForceLoadedChunks(targetWorld)
                    applyWorldEnvironment(targetWorld, targetStage)

                    val override = participantTeleportOverride
                    for (player in transitionPlayers()) {
                        val savedVelocity = player.velocity.clone()
                        val customDest = override?.invoke(player, targetWorld)
                        val destination = customDest ?: Location(
                            targetWorld,
                            player.location.x,
                            player.location.y,
                            player.location.z,
                            player.location.yaw,
                            player.location.pitch
                        )
                        if (player.world != destination.world || destination.distanceSquared(player.location) > 0.01) {
                            player.teleport(destination)
                            player.velocity = savedVelocity
                        }
                    }

                    // 先にステージ状態を確定させ、各 blackoutHook が新ステージを参照できるようにする
                    onBlackout?.invoke(targetWorld)
                    activeStage = targetStage
                    blackoutHooks.forEach { it.hook(fromStage, targetStage, targetWorld) }
                }
            } finally {
                participantTeleportOverride = null
                isTransitioning = false
                onComplete?.invoke()
            }
        }

        if (fadeStyle == FadeStyle.INSTANT) {
            executeBlackout.run()
            return
        }

        val fadeInTicks = 10
        val stayTicks = fadeStayTicks
        val fadeOutTicks = fadeExitTicks
        hudService.playScreenFade(transitionPlayers(), fadeStyle, fadeInTicks, stayTicks, fadeOutTicks)
        pendingBlackoutTask = Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            pendingBlackoutTask = null
            if (blackoutPaused) deferredBlackout = executeBlackout else executeBlackout.run()
        }, fadeInTicks.toLong())
    }

    private val fadeStayTicks = 20
    private val fadeExitTicks = 10
    internal val fadeTicksAfterBlackout: Long get() = fadeStayTicks.toLong() + fadeExitTicks
}


internal fun GameConfig.zoneAt(location: Location, cave: CaveArea? = null): ZoneId? =
    resolveMapZone(mapAnchors.zones, location, cave)
