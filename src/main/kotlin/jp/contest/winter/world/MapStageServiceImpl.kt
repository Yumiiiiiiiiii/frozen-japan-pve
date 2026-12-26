package jp.contest.winter.world

import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.BoundingBox3i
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
import jp.contest.winter.api.PdcKeys
import org.bukkit.persistence.PersistentDataType
import org.bukkit.entity.Player
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask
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
    private val permanentForceLoadedChunks = linkedMapOf<String, MutableSet<Pair<Int, Int>>>()
    private val transientForceLoadedChunks = linkedMapOf<String, MutableSet<Pair<Int, Int>>>()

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
    internal lateinit var tickets: ChunkTicketRegistry
    private val held = mutableSetOf<String>()

    private fun releasePreloads() {
        held.forEach { tickets.release(it) }
        held.clear()
    }

    internal fun setBlackoutPaused(paused: Boolean) {
        blackoutPaused = paused
    }

    internal lateinit var mapperProvider: () -> StageCoordinateMapper
    internal val mapper get() = mapperProvider()
    internal var extraAnchors: () -> List<AnchorPoint> = { emptyList() }
    internal var extraRegions: () -> List<BoundingBox3i> = { emptyList() }
    internal var movingAnchors: () -> List<AnchorPoint> = { emptyList() }
    internal var sessionId: () -> String = { "" }
    internal var radius: () -> Int = { 2 }
    override fun onEnable() { forceLoadChunkRadius = radius() }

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
        if (pendingBlackoutTask == null) return false
        pendingBlackoutTask?.cancel()
        pendingBlackoutTask = null
        releasePreloads()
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
        if (mapper[stage].shifted) {
            if (warnedMissingWorlds.add(worldName)) plugin.logger.warning("${stage.displayName}の配置先 $worldName が未ロードです。")
            return null
        }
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
        return mapper.translate(location, activeStage, targetStage, targetWorld)
    }

    override fun resolveAnchor(anchor: AnchorPoint, stage: SeasonStage): Location? {
        val targetWorld = getWorld(stage) ?: return null
        return mapper.toStageLocation(anchor, stage, targetWorld)
    }

    internal var zoneProvider: ((Location) -> ZoneId?)? = null

    override fun resolveZone(location: Location): ZoneId =
        (zoneProvider ?: { loc: Location -> config.zoneAt(loc) })(location) ?: ZoneId.BASE_TOWN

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

    private fun computeAllMapChunksByWorld(): Map<World, Set<Pair<Int, Int>>> {
        val anchors = config.mapAnchors
        val baseRegions = anchors.zones.values + anchors.barricadeRegions + extraRegions()
        val basePoints = buildList {
            add(anchors.hearth)
            add(anchors.repairDepot)
            addAll(anchors.playerSpawns)
            (anchors.nabePots + anchors.gateThermometers + anchors.futons).forEach { add(it.point) }
            addAll(extraAnchors())
            addAll(enemyPoints())
            addAll(anchors.enemySpawns.cityBandits)
            addAll(anchors.enemySpawns.raidBandits)
            add(anchors.enemySpawns.snowOniBoss)
            addAll(anchors.enemySpawns.oniMinions)
        }
        val byWorld = linkedMapOf<World, MutableSet<Pair<Int, Int>>>()
        for (stage in SeasonStage.entries) {
            val world = getDedicatedWorld(stage) ?: (if (!mapper[stage].shifted) getWorld(stage) else null) ?: continue
            val stageRegions = baseRegions.map { mapper.toStageRegion(it, stage) }
            val stagePoints = basePoints.map { mapper.toStagePoint(it, stage) }
            val stageHearth = mapper.toStagePoint(anchors.hearth, stage)
            val chunks = MapChunkCoverage.computeStageChunks(
                regions = stageRegions,
                points = stagePoints,
                hearth = stageHearth,
                hearthChunkRadius = forceLoadChunkRadius
            )
            val target = byWorld.getOrPut(world) { linkedSetOf() }
            target.addAll(chunks)
            if (stage == SeasonStage.SHIWASU) {
                target.addAll(MapChunkCoverage.chunksAroundPoint(anchors.lobbySpawn, 1))
            }
        }
        return byWorld
    }

    /**
     * 全4ステージおよびロビーの全マップ領域チャンクを常時フォースロード状態に同期する。
     */
    fun syncAllMapForceLoadedChunks() {
        val desiredByWorld = computeAllMapChunksByWorld()
        val desiredNames = desiredByWorld.keys.mapTo(mutableSetOf()) { it.name }

        // 不要になったワールド分の旧常時ロードを解除
        for ((worldName, oldChunks) in permanentForceLoadedChunks.toMap()) {
            if (worldName in desiredNames) continue
            val world = Bukkit.getWorld(worldName)
            if (world != null) {
                oldChunks.forEach { (cx, cz) -> world.setChunkForceLoaded(cx, cz, false) }
            }
            permanentForceLoadedChunks.remove(worldName)
        }

        for ((world, desiredChunks) in desiredByWorld) {
            val previous = permanentForceLoadedChunks.getOrPut(world.name) { linkedSetOf() }
            val toRemove = previous - desiredChunks
            for ((cx, cz) in toRemove) {
                world.setChunkForceLoaded(cx, cz, false)
            }
            previous.removeAll(toRemove)

            var addedCount = 0
            for (coord in desiredChunks) {
                val (cx, cz) = coord
                if (!world.isChunkForceLoaded(cx, cz)) {
                    world.setChunkForceLoaded(cx, cz, true)
                    addedCount++
                }
                previous.add(coord)
                if (!world.isChunkLoaded(cx, cz)) {
                    world.getChunkAtAsync(cx, cz, true)
                }
            }
            if (addedCount > 0) {
                plugin.logger.info("[MapStageService] ワールド '${world.name}' の全マップチャンクを常時ロード設定しました（追加: ${addedCount} / 合計: ${previous.size}）。")
            }
        }
    }

    fun updateForceLoadedChunks(targetWorld: World) {
        syncAllMapForceLoadedChunks()
    }

    internal fun retainLoadedSpawnChunk(world: World, x: Int, z: Int) {
        val coord = x to z
        if (permanentForceLoadedChunks[world.name]?.contains(coord) == true) return
        if (!world.isChunkLoaded(x, z) || world.isChunkForceLoaded(x, z)) return
        world.setChunkForceLoaded(x, z, true)
        transientForceLoadedChunks.getOrPut(world.name) { linkedSetOf() }.add(coord)
    }

    /**
     * 戦闘中に動的に追加保持された一時チャンクのみを解放する（常時ロードの全マップチャンクは維持）。
     */
    fun releaseTransientForceLoadedChunks() {
        for ((worldName, chunks) in transientForceLoadedChunks) {
            val world = Bukkit.getWorld(worldName) ?: continue
            val permanent = permanentForceLoadedChunks[worldName].orEmpty()
            chunks.forEach { coord ->
                if (coord !in permanent) {
                    world.setChunkForceLoaded(coord.first, coord.second, false)
                }
            }
        }
        transientForceLoadedChunks.clear()
    }

    fun releaseAllForceLoadedChunks() {
        releaseTransientForceLoadedChunks()
        for ((worldName, chunks) in permanentForceLoadedChunks) {
            val world = Bukkit.getWorld(worldName) ?: continue
            chunks.forEach { (cx, cz) -> world.setChunkForceLoaded(cx, cz, false) }
        }
        permanentForceLoadedChunks.clear()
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
        val hearth = mapper.toStagePoint(config.mapAnchors.hearth, activeStage)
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
        val target = getWorld(targetStage) ?: run {
            participantTeleportOverride = null
            onComplete?.invoke()
            return
        }
        val source = getWorld(activeStage)
        val sid = sessionId()
        val from = activeStage
        fun destination(player: Player) = participantTeleportOverride?.invoke(player, target)
            ?: checkNotNull(mapper.translate(player.location, from, targetStage, target))
        fun movingEntities() = source?.entities.orEmpty().filter {
            it !is Player &&
                it.persistentDataContainer.get(PdcKeys.SESSION_ID, PersistentDataType.STRING) == sid
        }
        isTransitioning = true

        val executeBlackout = Runnable {
            pendingBlackoutTask = null
            try {
                val targetWorld = target
                if (Bukkit.getWorld(target.uid) === target) {
                    preTeleportHook?.invoke()
                    preTeleportHooks.values.toList().forEach { it.invoke() }
                    val fromStage = activeStage
                    val oldWorld = getWorld(fromStage)
                    if (oldWorld != null) {
                        onWorldLeaving?.invoke(oldWorld.name)
                    }
                    // 同一ワールドで新規生成した表示まで消さないよう旧個体だけを記録する。
                    val previous = movingEntities()
                    previous.filterIsInstance<org.bukkit.entity.Item>().forEach { item ->
                        val dest = checkNotNull(mapper.translate(item.location, from, targetStage, targetWorld))
                        if (!item.teleport(dest)) {
                            val replacement = targetWorld.dropItem(dest, item.itemStack)
                            jp.contest.winter.core.SessionDrops.mark(replacement, sid)
                            replacement.pickupDelay = item.pickupDelay
                            item.remove()
                        }
                    }
                    activeStage = targetStage
                    updateForceLoadedChunks(targetWorld)
                    applyWorldEnvironment(targetWorld, targetStage)

                    for (player in transitionPlayers()) {
                        val savedVelocity = player.velocity.clone()
                        val destination = destination(player)
                        if (player.world != destination.world || destination.distanceSquared(player.location) > 0.0) {
                            player.teleport(destination)
                            player.velocity = savedVelocity
                        }
                    }

                    // 先にステージ状態を確定させ、各 blackoutHook が新ステージを参照できるようにする
                    onBlackout?.invoke(targetWorld)
                    blackoutHooks.forEach { it.hook(fromStage, targetStage, targetWorld) }
                    previous.filter { it.isValid && (it is org.bukkit.entity.Display || it is org.bukkit.entity.Interaction) }
                        .forEach { it.remove() }
                }
            } finally {
                releasePreloads()
                participantTeleportOverride = null
                isTransitioning = false
                onComplete?.invoke()
            }
        }

        // フェード中も移動するため、確定直前に移動先を再確認する。
        val loads = mutableMapOf<Pair<Int, Int>, java.util.concurrent.CompletableFuture<org.bukkit.Chunk>>()
        val fixed = permanentForceLoadedChunks[target.name].orEmpty()
        val hearth = mapper.toStagePoint(config.mapAnchors.hearth, targetStage).toLocation(target)
        fun ready(): Boolean {
            val required = fixed.toMutableSet()
            fun around(loc: Location, r: Int) {
                val x = loc.blockX shr 4
                val z = loc.blockZ shr 4
                for (cx in x-r..x+r) for (cz in z-r..z+r) required.add(cx to cz)
            }
            around(hearth, 1)
            transitionPlayers().forEach { around(destination(it), 1) }
            movingEntities().forEach { around(checkNotNull(mapper.translate(it.location, from, targetStage, target)), 0) }
            movingAnchors().forEach { around(mapper.translate(it, from, targetStage).toLocation(target), 1) }
            for (key in required) {
                val (x, z) = key
                if (target.isChunkLoaded(x, z) && loads[key]?.isDone != false) {
                    val owner = "stage-preload:$x:$z"
                    if (held.add(owner)) tickets.hold(owner, target, x * 16.0 + 8, z * 16.0 + 8, 0.0)
                } else {
                    val load = loads[key]
                    if (load == null || load.isDone && !load.isCompletedExceptionally)
                        loads[key] = target.getChunkAtAsync(x, z, true)
                }
            }
            return required.all { (x, z) -> target.isChunkLoaded(x, z) && loads[x to z]?.isDone != false }
        }
        fun preload(): Boolean = try {
            ready()
        } catch (e: Exception) {
            plugin.logger.log(java.util.logging.Level.SEVERE, "遷移先の読み込みを中断しました", e)
            pendingBlackoutTask?.cancel()
            pendingBlackoutTask = null
            releasePreloads()
            isTransitioning = false
            participantTeleportOverride = null
            onComplete?.invoke()
            false
        }
        val instant = fadeStyle == FadeStyle.INSTANT
        val white = fadeStyle == FadeStyle.WHITEOUT
        val spring = SpringFade()
        val initialReady = preload()
        if (!isTransitioning) return
        if (white && spring.startIfReady(initialReady && !blackoutPaused)) {
            hudService.playScreenFade(transitionPlayers(), fadeStyle, SpringFade.IN, SpringFade.STAY, SpringFade.OUT)
        } else if (fadeStyle == FadeStyle.BLACKOUT) {
            hudService.playScreenFade(transitionPlayers(), fadeStyle, 10, fadeStayTicks, fadeExitTicks)
        }
        if (initialReady && instant && !blackoutPaused) {
            executeBlackout.run()
            return
        }
        var elapsed = 0
        pendingBlackoutTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            if (blackoutPaused) return@Runnable
            elapsed += 5
            if (elapsed > 600 || Bukkit.getWorld(target.uid) !== target || loads.values.any { it.isCompletedExceptionally }) {
                plugin.logger.severe("遷移先チャンクの読み込みに失敗しました。移動を中止します。")
                cancelPendingTransition()
                onComplete?.invoke()
            } else if (preload()) {
                // 白転は移動先を確保した時点で一度だけ送る。復旧の進捗で白画面を延長しない。
                if (white && spring.startIfReady(true)) {
                    hudService.playScreenFade(transitionPlayers(), fadeStyle, SpringFade.IN, SpringFade.STAY, SpringFade.OUT)
                    return@Runnable
                }
                pendingBlackoutTask?.cancel()
                executeBlackout.run()
            } else if (isTransitioning && fadeStyle == FadeStyle.BLACKOUT && elapsed % 15 == 0) {
                hudService.playScreenFade(transitionPlayers(), fadeStyle, 0, fadeStayTicks, fadeExitTicks)
            }
        }, when { instant -> 1L; white -> SpringFade.IN.toLong(); else -> 10L }, 5L)
    }

    private val fadeStayTicks = 20
    private val fadeExitTicks = 10
    internal fun fadeTicksAfterBlackout(style: FadeStyle): Long = when (style) {
        FadeStyle.INSTANT -> 0L
        FadeStyle.WHITEOUT -> (SpringFade.STAY + SpringFade.OUT).toLong()
        FadeStyle.BLACKOUT -> fadeStayTicks.toLong() + fadeExitTicks
    }
}

internal class SpringFade {
    companion object {
        const val IN = 5
        const val STAY = 5
        const val OUT = 5
    }

    private var started = false
    fun startIfReady(ready: Boolean): Boolean {
        if (!ready || started) return false
        started = true
        return true
    }
}


internal fun GameConfig.zoneAt(location: Location, cave: CaveArea? = null): ZoneId? =
    resolveMapZone(mapAnchors.zones, location, cave)
