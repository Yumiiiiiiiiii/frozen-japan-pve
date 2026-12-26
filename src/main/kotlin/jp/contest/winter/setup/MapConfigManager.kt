package jp.contest.winter.setup

import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.BoundingBox3i
import jp.contest.winter.api.GameConfig
import jp.contest.winter.api.MapAnchorsConfig
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.api.StationAnchor
import jp.contest.winter.api.StationType
import jp.contest.winter.api.ZoneId
import jp.contest.winter.api.BlockPos
import jp.contest.winter.world.HearthRegion
import jp.contest.winter.world.CaveGenerationPlan
import jp.contest.winter.world.CaveParameters
import org.bukkit.Bukkit
import java.util.UUID
import jp.contest.winter.world.CaveArea
import jp.contest.winter.world.zoneAt
import jp.contest.winter.world.StageCoordinateMapper
import jp.contest.winter.world.StagePlacement
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.configuration.InvalidConfigurationException
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.plugin.java.JavaPlugin
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.logging.Level

/**
 * ゲーム内セットアップからの設定変更をメモリへ即時反映し、
 * YAML ファイル（`map-anchors.yml` / `destructibles.yml` / `presets.yml`）へ永続化するマネージャ。
 */
class MapConfigManager(private val plugin: JavaPlugin) {
    private companion object {
        const val GATE_NEGOTIATION_ENABLED = "events.gate-negotiation.enabled"
        val DEFAULT_FIRST_SPAWN = AnchorPoint(0.5, 65.0, 4.5, yaw = 180f)
        val LEGACY_DUMMY_EXTRA_SPAWNS = setOf(
            Triple(3.5, 65.0, 3.5),
            Triple(-2.5, 65.0, 3.5),
            Triple(3.5, 65.0, -2.5),
            Triple(-2.5, 65.0, -2.5)
        )
    }

    internal fun sanitizePlayerSpawns(
        spawns: List<AnchorPoint>,
        hearth: AnchorPoint,
        baseTown: BoundingBox3i?
    ): List<AnchorPoint> {
        if (spawns.size <= 1) return spawns
        val primary = spawns.first()
        val firstChanged = Triple(primary.x, primary.y, primary.z) != Triple(DEFAULT_FIRST_SPAWN.x, DEFAULT_FIRST_SPAWN.y, DEFAULT_FIRST_SPAWN.z)
        val hearthMoved = kotlin.math.hypot(hearth.x - 0.5, hearth.z - 0.5) > 16.0
        val cleaned = buildList {
            add(primary)
            for (extra in spawns.drop(1)) {
                val key = Triple(extra.x, extra.y, extra.z)
                val isLegacyDummy = (firstChanged || hearthMoved) && key in LEGACY_DUMMY_EXTRA_SPAWNS
                val farFromPrimary = kotlin.math.hypot(extra.x - primary.x, extra.z - primary.z) > 64.0
                val farFromHearth = kotlin.math.hypot(extra.x - hearth.x, extra.z - hearth.z) > 64.0
                val outsideTown = baseTown != null && !baseTown.contains(extra.toBlockPos().x, extra.toBlockPos().y, extra.toBlockPos().z)
                if (isLegacyDummy || (farFromPrimary && farFromHearth && outsideTown)) continue
                add(extra)
            }
        }
        return cleaned
    }

    var currentConfig: GameConfig = GameConfig.load(plugin)
        private set

    private val anchorYaml = YamlConfiguration.loadConfiguration(anchorsFile())
    var spawns = SpawnPoints.read(anchorYaml, plugin.logger::warning)
        private set

    var dashboardAnchor: AnchorPoint? = null
        private set

    var garageAnchor: AnchorPoint? = null
        private set

    val mochiUsuAnchor get() = mochiUsus.firstOrNull()
    var mochiUsus = emptyList<AnchorPoint>()
        private set
    var shrineBoxes = emptyList<AnchorPoint>()
        private set
    var logRespawnSeconds = 25
        private set

    var explicitHearthRegion: HearthRegion? = null
        private set

    internal var caves = emptyList<CaveAnchors>()
        private set
    private var manualCave: CaveArea? = null
    private val caveCache = mutableMapOf<String, List<CaveArea>>()

    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val offsets = MapConfigCodec.readOffsets(anchorYaml).toMutableMap()
    var reference = MapConfigCodec.readReference(anchorYaml)
        private set

    private fun placements() = StageCoordinateMapper(offsets.mapValues { (stage, d) ->
        StagePlacement(currentConfig.mapAnchors.worlds[stage] ?: stage.worldName, d.x, d.y, d.z)
    })
    var mapper = placements()
        private set
    var activeStage: () -> SeasonStage = { SeasonStage.SHIWASU }
    val placement get() = mapper[activeStage()]
    private var cachedSource: GameConfig? = null
    private var cachedPlacement: StagePlacement? = null
    private lateinit var projected: GameConfig
    val runtime: GameConfig get() {
        val p = placement
        if (cachedSource !== currentConfig || cachedPlacement != p) {
            projected = p.project(currentConfig)
            cachedSource = currentConfig
            cachedPlacement = p
        }
        return projected
    }

    private var spawnCache: Triple<StagePlacement, SpawnPoints, SpawnPoints>? = null
    val runtimeSpawns: SpawnPoints get() {
        val p = placement
        if (!p.shifted) return spawns
        spawnCache?.let { if (it.first == p && it.second === spawns) return it.third }
        val points = spawns.run {
            copy(
                bandits = bandits.map(p::shift),
                oni = oni.map(p::shift),
                waypoints = waypoints.map(p::shift),
                bears = bears.map(p::shift)
            )
        }
        spawnCache = Triple(p, spawns, points)
        return points
    }

    fun nearest(location: Location) = mapper.nearest(location,
        reference?.let { AnchorPoint(it.x.toDouble(), it.y.toDouble(), it.z.toDouble()) } ?: currentConfig.mapAnchors.hearth)
    fun at(location: Location) = nearest(location)?.let { mapper[it] } ?: StagePlacement(location.world?.name.orEmpty())
    fun localBox(location: Location, box: BoundingBox3i) = StagePlacement("").relativeTo(at(location)).shift(box)
    fun local(location: Location) = nearest(location)?.let { mapper.toBasePos(location, it) } ?: location
    fun base(location: Location) = mapper.toBasePos(location, activeStage())
        ?: location.takeIf { Bukkit.getWorld(placement.worldName) == null && !placement.shifted }
    internal fun localCaves(id: UUID, at: StagePlacement = placement): List<CaveArea> {
        val key = at.caveKey(id)
        return caveCache.getOrPut(key) {
            caves.asReversed().filter { it.placements.isEmpty() || key in it.placements }.map { it.area } +
                listOfNotNull(manualCave?.takeIf { it.appliesTo(id) })
        }
    }

    internal fun zoneAt(location: Location) = base(location)?.let { local ->
        val area = location.world?.uid?.let { id -> localCaves(id).firstOrNull { it.contains(local) } }
        currentConfig.zoneAt(local, area)
    }
    internal fun allLocalRegions(): List<BoundingBox3i> = currentConfig.mapAnchors.run {
        zones.values + barricadeRegions + namedDestructibles.map { it.box } +
            hearthRegion.toBoundingBox3i() + caves.map { it.bounds } + listOfNotNull(manualCave?.bounds)
    }

    fun pairs() = mapper.pairs(allLocalRegions())

    fun configure(stage: SeasonStage, world: String, offset: BlockPos, origin: BlockPos? = null) {
        if (origin != null) reference = origin
        offsets[stage] = offset
        setWorld(stage, world)
    }

    private fun persistAnchors() = persist(anchorsFile(), anchorYaml)

    private fun persist(target: File, yaml: YamlConfiguration) {
        val content = yaml.saveToString()
        val file = target.toPath()
        writer.execute {
            try {
                Files.createDirectories(file.parent)
                val temp = Files.createTempFile(file.parent, "anchors-", ".yml")
                try {
                    Files.writeString(temp, content)
                    Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } finally {
                    Files.deleteIfExists(temp)
                }
            } catch (e: Exception) {
                plugin.logger.log(Level.SEVERE, "ステージ設定の保存に失敗しました", e)
            }
        }
    }

    fun close() {
        writer.shutdown()
        writer.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)
    }


    val hearthRegion: HearthRegion
        get() = explicitHearthRegion ?: HearthRegion.defaultFromCenter(currentConfig.mapAnchors.hearth)

    private val hearthPos1Map = mutableMapOf<UUID, BlockPos>()
    private val hearthPos2Map = mutableMapOf<UUID, BlockPos>()
    private val pendingOversizeHearth = mutableMapOf<UUID, Pair<HearthRegion, Long>>()

    var namedDestructibles: MutableList<NamedDestructibleRegion> = mutableListOf()
        private set

    var forceLoadChunkRadius: Int = 2
        private set

    var onSpawnsChanged: (() -> Unit)? = null
    var onConfigChanged: ((World?) -> Unit)? = null
    var onGateNegotiationChanged: ((Boolean) -> Unit)? = null
    var gateNegotiationEnabled: Boolean =
        YamlConfiguration.loadConfiguration(presetsFile()).getBoolean(GATE_NEGOTIATION_ENABLED, true)
        private set

    init {
        loadExtras()
    }

    private fun anchorsFile(): File = File(plugin.dataFolder, GameConfig.MAP_ANCHORS_RESOURCE_PATH)
    private fun destructiblesFile(): File = File(plugin.dataFolder, "config/destructibles.yml")
    private fun presetsFile(): File = File(plugin.dataFolder, GameConfig.PRESETS_RESOURCE_PATH)

    private var destructiblesYaml = YamlConfiguration()
    internal fun destructibles() = jp.contest.winter.world.DestructiblesConfig.parse(
        destructiblesYaml, runtime.mapAnchors.barricadeRegions, placement
    )

    private fun loadExtras() {
        val af = anchorsFile()
        if (af.exists()) {
            val yaml = anchorYaml
            caves = MapConfigCodec.readCaves(yaml)
            if (caves.isEmpty()) manualCave = MapConfigCodec.readCaveArea(yaml)
            dashboardAnchor = MapConfigCodec.readDashboardAnchor(yaml)
            garageAnchor = MapConfigCodec.readGarageAnchor(yaml)
            mochiUsus = MapConfigCodec.readStations(yaml, "mochi_usu", "mochi-usus")
            shrineBoxes = MapConfigCodec.readShrineBoxes(yaml, plugin.logger::warning)
            logRespawnSeconds = yaml.getInt("harvest.log-respawn-seconds", 25).coerceAtLeast(1)
            val extra = MapConfigCodec.readStations(yaml, "nabe", "nabe-stations").map {
                StationAnchor("nabe_${UUID.randomUUID()}", StationType.NABE_POT, it)
            }
            val ids = mutableSetOf<String>()
            val anchors = currentConfig.mapAnchors
            val merged = (extra + anchors.nabePots).distinctBy { it.point.toBlockPos() }.map {
                if (ids.add(it.id)) it else it.copy(id = "nabe_${UUID.randomUUID()}")
            }
            val cleanedSpawns = sanitizePlayerSpawns(anchors.playerSpawns, anchors.hearth, anchors.zones[ZoneId.BASE_TOWN])
            if (cleanedSpawns.size != anchors.playerSpawns.size) {
                plugin.logger.info(
                    "[MapConfigManager] 旧デフォルト/異常な初期スポーン座標を自動除外しました (${anchors.playerSpawns.size} -> ${cleanedSpawns.size}件)"
                )
            }
            currentConfig = currentConfig.copy(mapAnchors = anchors.copy(nabePots = merged, playerSpawns = cleanedSpawns))
            explicitHearthRegion = MapConfigCodec.readHearthRegion(yaml)
            forceLoadChunkRadius = yaml.getInt("force-load-chunk-radius", 2).coerceIn(0, 6)
        }
        val df = destructiblesFile()
        if (!df.exists() && plugin.getResource("config/destructibles.yml") != null) {
            df.parentFile?.mkdirs()
            plugin.saveResource("config/destructibles.yml", false)
        }
        if (df.exists()) {
            destructiblesYaml = YamlConfiguration.loadConfiguration(df)
            namedDestructibles = MapConfigCodec.readNamedDestructibles(destructiblesYaml)
        }
    }

    private fun updateAnchors(targetWorld: World? = null, transform: (MapAnchorsConfig) -> MapAnchorsConfig) {
        val next = transform(currentConfig.mapAnchors)
        currentConfig = currentConfig.copy(mapAnchors = next)
        mapper = placements()
        saveAnchors()
        onConfigChanged?.invoke(targetWorld)
    }

    fun saveAnchors() {
        val yaml = anchorYaml
        MapConfigCodec.writeOffsets(yaml, reference, offsets)
        MapConfigCodec.writeMapAnchors(
            yaml,
            currentConfig.mapAnchors,
            dashboardAnchor,
            forceLoadChunkRadius,
            garageAnchor,
            hearthRegion = explicitHearthRegion,
            mochiUsus = mochiUsus,
            shrineBoxes = shrineBoxes
        )
        spawns.save(yaml)
        persistAnchors()
    }

    fun saveDestructibles() {
        MapConfigCodec.writeNamedDestructibles(destructiblesYaml, namedDestructibles)
        persist(destructiblesFile(), destructiblesYaml)
    }

    internal fun registerCave(plan: CaveGenerationPlan, world: UUID, key: String) =
        saveCaves(caves.register(plan, world, key))

    internal fun removeCaveWorld(parameters: CaveParameters, world: UUID, key: String) {
        val remaining = caves.mapNotNull { if (it.parameters == parameters) it.withoutPlacement(world, key) else it }
        if (remaining != caves) saveCaves(remaining)
    }

    private fun saveCaves(next: List<CaveAnchors>) {
        MapConfigCodec.writeCaves(anchorYaml, next)
        persistAnchors()
        caves = next
        manualCave = null
        caveCache.clear()
    }

    fun savePresets() {
        val file = presetsFile()
        file.parentFile?.mkdirs()
        val yaml = if (file.exists()) YamlConfiguration.loadConfiguration(file) else YamlConfiguration()
        MapConfigCodec.writePresets(yaml, currentConfig.presets)
        yaml.set(GATE_NEGOTIATION_ENABLED, gateNegotiationEnabled)
        yaml.save(file)
    }

    fun setGateNegotiationEnabled(enabled: Boolean): Boolean {
        val file = presetsFile()
        try {
            Files.createDirectories(file.parentFile.toPath())
            val yaml = YamlConfiguration()
            if (file.exists()) yaml.load(file)
            yaml.set(GATE_NEGOTIATION_ENABLED, enabled)
            val temporary = Files.createTempFile(file.parentFile.toPath(), "presets-", ".yml")
            try {
                yaml.save(temporary.toFile())
                Files.move(temporary, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(temporary)
            }
        } catch (exception: IOException) {
            plugin.logger.log(Level.WARNING, "門前交渉イベントの設定を保存できませんでした。", exception)
            return false
        } catch (exception: InvalidConfigurationException) {
            plugin.logger.log(Level.WARNING, "presets.yml の構文エラーのため門前交渉イベントの設定を保存できませんでした。", exception)
            return false
        }
        gateNegotiationEnabled = enabled
        onGateNegotiationChanged?.invoke(enabled)
        return true
    }

    fun setHearth(anchor: AnchorPoint, world: World) =
        updateAnchors(world) { it.copy(hearth = anchor) }

    fun setNabe(anchor: AnchorPoint, world: World) =
        updateAnchors(world) { anchors ->
            val first = StationAnchor(anchors.nabePots.firstOrNull()?.id ?: "nabe_main", StationType.NABE_POT, anchor)
            val pots = (listOf(first) + anchors.nabePots.drop(1)).distinctBy { it.point.toBlockPos() }
            anchors.copy(nabePots = pots)
        }

    fun setRepairDepot(anchor: AnchorPoint, world: World) =
        updateAnchors(world) { it.copy(repairDepot = anchor) }

    fun setDashboard(anchor: AnchorPoint, world: World) {
        dashboardAnchor = anchor
        saveAnchors()
        onConfigChanged?.invoke(world)
    }

    fun setGarage(anchor: AnchorPoint, world: World) {
        garageAnchor = anchor
        saveAnchors()
        onConfigChanged?.invoke(world)
    }

    fun setMochiUsu(anchor: AnchorPoint, world: World) {
        mochiUsus = (listOf(anchor) + mochiUsus.drop(1)).distinctBy { it.toBlockPos() }
        saveAnchors()
        onConfigChanged?.invoke(world)
    }

    fun setHearthRegion(region: HearthRegion, world: World?) {
        explicitHearthRegion = region
        val bottomCenter = region.bottomCenter()
        updateAnchors(world) { it.copy(hearth = bottomCenter) }
    }

    fun clearHearthRegion(world: World?) {
        explicitHearthRegion = null
        saveAnchors()
        onConfigChanged?.invoke(world)
    }

    fun setHearthPos1(playerId: UUID, pos: BlockPos) {
        hearthPos1Map[playerId] = pos
    }

    fun setHearthPos2(playerId: UUID, pos: BlockPos) {
        hearthPos2Map[playerId] = pos
    }

    fun getHearthManualSelection(playerId: UUID): HearthRegion? {
        val p1 = hearthPos1Map[playerId] ?: return null
        val p2 = hearthPos2Map[playerId] ?: return null
        return HearthRegion.of(p1.x, p1.y, p1.z, p2.x, p2.y, p2.z)
    }

    fun clearHearthManualSelection(playerId: UUID) {
        hearthPos1Map.remove(playerId)
        hearthPos2Map.remove(playerId)
    }

    fun markPendingOversizeHearth(playerId: UUID, region: HearthRegion) {
        pendingOversizeHearth[playerId] = region to (System.currentTimeMillis() + 30_000L)
    }

    fun consumePendingOversizeHearth(playerId: UUID, candidate: HearthRegion? = null): HearthRegion? {
        val entry = pendingOversizeHearth[playerId] ?: return null
        val (region, expiresAt) = entry
        if (System.currentTimeMillis() > expiresAt) {
            pendingOversizeHearth.remove(playerId)
            return null
        }
        if (candidate != null && candidate != region) {
            return null
        }
        pendingOversizeHearth.remove(playerId)
        return region
    }

    fun setThermometer(anchor: AnchorPoint, world: World) =
        updateAnchors(world) { anchors ->
            val list = anchors.gateThermometers.toMutableList()
            val idx = list.indexOfFirst { it.id == "gate_north" }
            val updated = StationAnchor("gate_north", StationType.GATE_THERMOMETER, anchor)
            if (idx >= 0) list[idx] = updated else list.add(0, updated)
            anchors.copy(gateThermometers = list)
        }

    fun setLobbySpawn(anchor: AnchorPoint) =
        updateAnchors(null) { it.copy(lobbySpawn = anchor) }

    fun setBaseSpawn(anchor: AnchorPoint) =
        updateAnchors(null) { anchors ->
            anchors.copy(playerSpawns = listOf(anchor))
        }

    fun addFuton(anchor: AnchorPoint, world: World) =
        updateAnchors(world) { anchors ->
            val list = anchors.futons.toMutableList()
            val nextId = generateSequence(1) { it + 1 }.map { "futon_$it" }.first { id -> list.none { it.id == id } }
            list.add(StationAnchor(nextId, StationType.FUTON, anchor))
            anchors.copy(futons = list)
        }

    internal fun spawnExclusion(kind: PointKind, point: AnchorPoint, world: World?): String? {
        val bear = kind == PointKind.BEAR
        if (bear && world != null) {
            val loc = point.toLocation(world)
            if (caves.any { it.area.contains(loc) } || manualCave?.contains(loc) == true) return "洞窟内NG"
        }
        return spawns.exclusion(point, currentConfig.mapAnchors, hearthRegion, bear)
    }

    fun points(kind: PointKind) = spawns.points(kind, currentConfig.mapAnchors, mochiUsus, shrineBoxes)

    fun placeShrineBox(point: AnchorPoint, world: World, replaceFirst: Boolean): Boolean {
        val kept = if (replaceFirst) shrineBoxes.drop(1) else shrineBoxes
        if ((points(PointKind.NABE) + mochiUsus + kept).any { it.toBlockPos() == point.toBlockPos() }) return false
        shrineBoxes = if (replaceFirst) listOf(point) + kept else kept + point
        updateAnchors(world) { it }
        return true
    }

    fun addCookingStation(kind: PointKind, point: AnchorPoint, world: World): Boolean {
        if ((points(PointKind.NABE) + mochiUsus + shrineBoxes).any { it.toBlockPos() == point.toBlockPos() }) return false
        updateAnchors(world) {
            if (kind == PointKind.NABE) {
                val pot = StationAnchor("nabe_${UUID.randomUUID()}", StationType.NABE_POT, point)
                it.copy(nabePots = it.nabePots + pot)
            } else {
                mochiUsus = mochiUsus + point
                it
            }
        }
        return true
    }

    fun addSpawn(kind: PointKind, anchor: AnchorPoint) {
        saveSpawns(spawns.replace(kind, points(kind) + anchor))
    }

    private fun saveSpawns(next: SpawnPoints) {
        next.save(anchorYaml)
        persistAnchors()
        spawns = next
        onSpawnsChanged?.invoke()
    }

    fun removePoints(kind: PointKind, index: Int?, world: World) {
        if (kind == PointKind.NABE) {
            updateAnchors(world) { it.copy(nabePots = it.nabePots.removePoint(index)) }
        } else if (kind == PointKind.MOCHI_USU) {
            mochiUsus = mochiUsus.removePoint(index)
            updateAnchors(world) { it }
        } else if (kind == PointKind.SHRINE) {
            shrineBoxes = shrineBoxes.removePoint(index)
            updateAnchors(world) { it }
        } else if (kind == PointKind.FUTON) {
            updateAnchors(world) { it.copy(futons = it.futons.removePoint(index)) }
        } else {
            saveSpawns(spawns.replace(kind, points(kind).removePoint(index)))
        }
    }

    fun setZone(zoneId: ZoneId, box: BoundingBox3i) =
        updateAnchors(null) { anchors ->
            val map = anchors.zones.toMutableMap()
            map[zoneId] = box
            anchors.copy(zones = map)
        }

    fun addDestructibleRegion(name: String, box: BoundingBox3i): Boolean {
        val clean = name.trim()
        if (clean.isEmpty()) return false
        namedDestructibles.removeAll { it.name.equals(clean, ignoreCase = true) }
        namedDestructibles.add(NamedDestructibleRegion(clean, box))
        saveDestructibles()
        onConfigChanged?.invoke(null)
        return true
    }

    fun removeDestructibleRegion(name: String): Boolean {
        val removed = namedDestructibles.removeAll { it.name.equals(name.trim(), ignoreCase = true) }
        if (removed) {
            saveDestructibles()
            onConfigChanged?.invoke(null)
        }
        return removed
    }

    fun setWorld(stage: SeasonStage, worldName: String) =
        updateAnchors(null) { anchors ->
            val map = anchors.worlds.toMutableMap()
            map[stage] = worldName
            anchors.copy(worlds = map)
        }

    fun setAllWorlds(worldName: String) =
        updateAnchors(null) { anchors ->
            val map = SeasonStage.entries.associateWith { worldName }
            anchors.copy(worlds = map)
        }

    fun validate(): SetupValidationReport {
        val report = MapConfigCodec.validateSetup(currentConfig.mapAnchors) { worldName ->
            Bukkit.getWorld(worldName) != null
        }
        return report.copy(warnings = report.warnings + pairs().filter { it.second }.map { it.first } + spawns.warnings(currentConfig.mapAnchors, hearthRegion))
    }
}
