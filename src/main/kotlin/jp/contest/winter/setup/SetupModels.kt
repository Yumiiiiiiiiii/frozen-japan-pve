package jp.contest.winter.setup

import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.BlockPos
import jp.contest.winter.api.BoundingBox3i
import jp.contest.winter.api.MapAnchorsConfig
import jp.contest.winter.api.PresetsConfig
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.api.StationAnchor
import jp.contest.winter.api.TimePreset
import jp.contest.winter.api.ZoneId
import jp.contest.winter.world.HearthRegion
import jp.contest.winter.world.CaveParameters
import jp.contest.winter.world.CaveArea
import org.bukkit.configuration.file.YamlConfiguration
import java.util.UUID

internal data class CaveAnchors(
    val parameters: CaveParameters,
    val bounds: BoundingBox3i,
    val core: BlockPos,
    val radius: Double,
    val worlds: Set<UUID>,
    val placements: Set<String> = worlds.mapTo(mutableSetOf()) { "$it:0:0:0" }
) {
    val area = CaveArea(bounds, parameters.origin, AnchorPoint(core.x + 0.5, core.y.toDouble(), core.z + 0.5), radius, worlds)

    fun withoutPlacement(world: UUID, key: String): CaveAnchors? {
        if (key !in placements) return this
        val remaining = placements - key
        if (remaining.isEmpty()) return null
        val ids = if (remaining.any { it.startsWith("$world:") }) worlds else worlds - world
        return copy(worlds = ids, placements = remaining)
    }
}

internal fun List<CaveAnchors>.register(plan: jp.contest.winter.world.CaveGenerationPlan, world: UUID, key: String): List<CaveAnchors> {
    val same = firstOrNull { it.parameters == plan.parameters }
    val others = mapNotNull {
        when {
            it.parameters == plan.parameters -> null
            it.parameters.origin.toBlockPos() == plan.parameters.origin.toBlockPos() -> it.withoutPlacement(world, key)
            else -> it
        }
    }
    return others + CaveAnchors(plan.parameters, plan.caveBounds, plan.core, plan.radius,
        same?.worlds.orEmpty() + world, same?.placements.orEmpty() + key)
}

/**
 * 名前付きの破壊可能・自動修復領域（`destructibles.yml` 永続化対象）。
 */
data class NamedDestructibleRegion(
    val name: String,
    val box: BoundingBox3i
)

/**
 * セットアップ必須項目・推奨項目の検証レポート。
 */
data class SetupValidationReport(
    val errors: List<String>,
    val warnings: List<String>
) {
    val isReady: Boolean
        get() = errors.isEmpty()
}

/**
 * `map-anchors.yml` / `destructibles.yml` / `presets.yml` の読み書きと検証ロジック（単体テスト対象）。
 */
object MapConfigCodec {
    internal fun readOffsets(yaml: YamlConfiguration) = SeasonStage.entries.associateWith {
        val path = "stage-offsets.$it"
        BlockPos(yaml.getInt("$path.x"), yaml.getInt("$path.y"), yaml.getInt("$path.z"))
    }

    internal fun readReference(yaml: YamlConfiguration) = yaml.getConfigurationSection("stage-reference-origin")?.run {
        BlockPos(getInt("x"), getInt("y"), getInt("z"))
    }

    internal fun writeOffsets(yaml: YamlConfiguration, reference: BlockPos?, offsets: Map<SeasonStage, BlockPos>) {
        fun writePos(path: String, pos: BlockPos) {
            yaml.set("$path.x", pos.x)
            yaml.set("$path.y", pos.y)
            yaml.set("$path.z", pos.z)
        }
        reference?.let { writePos("stage-reference-origin", it) }
        offsets.forEach { (stage, pos) -> writePos("stage-offsets.$stage", pos) }
    }


    // 最新の1件は従来のキーにも残し、以前の設定をそのまま読み込めるようにする。
    internal fun readCaves(yaml: YamlConfiguration): List<CaveAnchors> = buildList {
        val history = yaml.getConfigurationSection("cave-history")
        history?.getKeys(false)?.forEach { key ->
            history.getConfigurationSection(key)?.let(::readCave)?.let(::add)
        }
        readCave(yaml)?.let(::add)
    }

    internal fun writeCaves(yaml: YamlConfiguration, caves: List<CaveAnchors>) {
        yaml.set("cave-history", null)
        caves.dropLast(1).forEachIndexed { index, cave ->
            writeCave(yaml.createSection("cave-history.$index"), cave)
        }
        writeCave(yaml, caves.lastOrNull())
    }

    internal fun writeCave(yaml: org.bukkit.configuration.ConfigurationSection, cave: CaveAnchors?) {
        if (cave == null) {
            for (key in listOf("cave-generation", "cave-region", "cave-entrance", "cave-geothermal-core")) yaml.set(key, null)
            return
        }
        val (origin, length, seed) = cave.parameters
        writeAnchor(yaml, "cave-generation.origin", origin)
        yaml.set("cave-generation.length", length)
        yaml.set("cave-generation.seed", seed)
        yaml.set("cave-generation.worlds", cave.worlds.map(UUID::toString))
        yaml.set("cave-generation.placements", cave.placements.toList())
        writeBox(yaml, "cave-region", cave.bounds)
        writeAnchor(yaml, "cave-entrance", origin)
        yaml.set("cave-geothermal-core.x", cave.core.x + 0.5)
        yaml.set("cave-geothermal-core.y", cave.core.y)
        yaml.set("cave-geothermal-core.z", cave.core.z + 0.5)
        yaml.set("cave-geothermal-core.radius", cave.radius)
    }

    internal fun readCaveArea(yaml: YamlConfiguration): CaveArea? {
        val region = yaml.getConfigurationSection("cave-region") ?: return null
        val axes = listOf("x", "y", "z")
        if (axes.any { !region.isInt("min-$it") || !region.isInt("max-$it") }) return null
        fun point(key: String): AnchorPoint? {
            val section = yaml.getConfigurationSection(key) ?: return null
            if (axes.any { (section.get(it) as? Number)?.toDouble()?.isFinite() != true }) return null
            return AnchorPoint(section.getDouble("x"), section.getDouble("y"), section.getDouble("z"))
        }
        val bounds = BoundingBox3i.of(
            region.getInt("min-x"), region.getInt("min-y"), region.getInt("min-z"),
            region.getInt("max-x"), region.getInt("max-y"), region.getInt("max-z")
        )
        val radius = yaml.getDouble("cave-geothermal-core.radius")
        val worldIds = yaml.getStringList("cave-generation.worlds")
        val worlds = worldIds.mapNotNull { runCatching { UUID.fromString(it) }.getOrNull() }.toSet()
        if (worldIds.isNotEmpty() && worlds.isEmpty()) return null
        return CaveArea(bounds, point("cave-entrance"), point("cave-geothermal-core"),
            radius.takeIf { it.isFinite() && it > 0.0 } ?: 0.0, worlds)
    }

    internal fun readCave(yaml: org.bukkit.configuration.ConfigurationSection): CaveAnchors? {
        val origin = yaml.getConfigurationSection("cave-generation.origin") ?: return null
        val region = yaml.getConfigurationSection("cave-region") ?: return null
        val core = yaml.getConfigurationSection("cave-geothermal-core") ?: return null
        val length = yaml.getInt("cave-generation.length")
        if (length !in 35..90 || !yaml.contains("cave-generation.seed")) return null
        val anchor = AnchorPoint(origin.getDouble("x"), origin.getDouble("y"), origin.getDouble("z"), origin.getDouble("yaw").toFloat())
        val bounds = BoundingBox3i.of(
            region.getInt("min-x"), region.getInt("min-y"), region.getInt("min-z"),
            region.getInt("max-x"), region.getInt("max-y"), region.getInt("max-z")
        )
        val corePos = AnchorPoint(core.getDouble("x"), core.getDouble("y"), core.getDouble("z")).toBlockPos()
        val worlds = yaml.getStringList("cave-generation.worlds").mapNotNull {
            runCatching { UUID.fromString(it) }.getOrNull()
        }.toSet()
        return CaveAnchors(
            CaveParameters(anchor, length, yaml.getLong("cave-generation.seed")),
            bounds, corePos, core.getDouble("radius"), worlds,
            yaml.getStringList("cave-generation.placements").toSet().ifEmpty { worlds.map { "$it:0:0:0" }.toSet() }
        )
    }

    fun writeMapAnchors(
        yaml: YamlConfiguration,
        anchors: MapAnchorsConfig,
        dashboardAnchor: AnchorPoint?,
        forceLoadChunkRadius: Int = 2,
        garageAnchor: AnchorPoint? = null,
        mochiUsuAnchor: AnchorPoint? = null,
        hearthRegion: HearthRegion? = null,
        mochiUsus: List<AnchorPoint> = listOfNotNull(mochiUsuAnchor),
        shrineBoxes: List<AnchorPoint> = emptyList()
    ) {
        yaml.set("worlds", null)
        SeasonStage.entries.forEach { stage ->
            yaml.set("worlds.${stage.name}", anchors.worlds[stage] ?: stage.worldName)
        }
        yaml.set("force-load-chunk-radius", forceLoadChunkRadius.coerceIn(0, 6))

        writeAnchor(yaml, "lobby-spawn", anchors.lobbySpawn)
        yaml.set("player-spawns", anchors.playerSpawns.map(::anchorToMap))

        writeAnchor(yaml, "stations.hearth", anchors.hearth)
        writeAnchor(yaml, "stations.repair-depot", anchors.repairDepot)
        if (dashboardAnchor != null) {
            writeAnchor(yaml, "stations.base-dashboard", dashboardAnchor)
        } else {
            yaml.set("stations.base-dashboard", null)
        }
        if (garageAnchor != null) {
            writeAnchor(yaml, "stations.garage", garageAnchor)
        } else {
            yaml.set("stations.garage", null)
        }
        for (key in listOf("nabe", "mochi_usu")) {
            if (yaml.contains("$key.x") && yaml.contains("$key.z")) yaml.set(key, null)
        }
        yaml.set("stations.mochi_usu", null)
        yaml.set("stations.nabe", null)
        yaml.set("stations.nabe-stations", null)
        yaml.set("stations.mochi-usus", mochiUsus.map(::anchorToMap))
        yaml.set("stations.shrine-boxes", shrineBoxes.map(::anchorToMap))
        if (hearthRegion != null) {
            yaml.set("hearth-region.pos1.x", hearthRegion.minX)
            yaml.set("hearth-region.pos1.y", hearthRegion.minY)
            yaml.set("hearth-region.pos1.z", hearthRegion.minZ)
            yaml.set("hearth-region.pos2.x", hearthRegion.maxX)
            yaml.set("hearth-region.pos2.y", hearthRegion.maxY)
            yaml.set("hearth-region.pos2.z", hearthRegion.maxZ)
        } else {
            yaml.set("hearth-region", null)
        }
        yaml.set("stations.nabe-pots", anchors.nabePots.map(::stationToMap))
        yaml.set("stations.gate-thermometers", anchors.gateThermometers.map(::stationToMap))
        yaml.set("stations.futons", anchors.futons.map(::stationToMap))

        yaml.set("barricade-regions", anchors.barricadeRegions.map(::boxToMap))

        yaml.set("zones", null)
        ZoneId.entries.forEach { zone ->
            val box = anchors.zones[zone] ?: return@forEach
            writeBox(yaml, "zones.${zone.name}", box)
        }
    }

    fun readDashboardAnchor(yaml: YamlConfiguration): AnchorPoint? {
        val sec = yaml.getConfigurationSection("stations.base-dashboard") ?: return null
        return AnchorPoint(
            x = sec.getDouble("x", 0.0),
            y = sec.getDouble("y", 65.0),
            z = sec.getDouble("z", 0.0),
            yaw = sec.getDouble("yaw", 0.0).toFloat(),
            pitch = sec.getDouble("pitch", 0.0).toFloat()
        )
    }

    fun readGarageAnchor(yaml: YamlConfiguration): AnchorPoint? {
        val sec = yaml.getConfigurationSection("stations.garage") ?: return null
        return AnchorPoint(
            x = sec.getDouble("x", 0.0),
            y = sec.getDouble("y", 65.0),
            z = sec.getDouble("z", 0.0),
            yaw = sec.getDouble("yaw", 0.0).toFloat(),
            pitch = sec.getDouble("pitch", 0.0).toFloat()
        )
    }

    fun readMochiUsuAnchor(yaml: YamlConfiguration) = readStations(yaml, "mochi_usu", "mochi-usus").firstOrNull()

    fun readShrineBoxes(yaml: YamlConfiguration, warn: (String) -> Unit = {}): List<AnchorPoint> {
        val key = "stations.shrine-boxes"
        if (!yaml.contains(key)) return emptyList()
        val entries = yaml.getList(key) ?: run {
            warn("$key は座標の一覧を指定してください")
            return emptyList()
        }
        val occupied = mutableSetOf<BlockPos>()
        return entries.mapIndexedNotNull { index, entry ->
            val row = entry as? Map<*, *>
            fun coordinate(name: String, limit: Double, default: Double? = null): Double? {
                val value = row?.get(name)
                return if (value == null && row?.containsKey(name) == false) default
                else (value as? Number)?.toDouble()?.takeIf { it.isFinite() && it in -limit..limit }
            }
            val x = coordinate("x", 30_000_000.0)
            val y = coordinate("y", 30_000_000.0)
            val z = coordinate("z", 30_000_000.0)
            val yaw = coordinate("yaw", 360.0, 0.0)
            val pitch = coordinate("pitch", 90.0, 0.0)
            val point = if (x == null || y == null || z == null || yaw == null || pitch == null) null
            else AnchorPoint(x, y, z, yaw.toFloat(), pitch.toFloat())
            if (point != null && occupied.add(point.toBlockPos())) point else {
                warn("$key[${index + 1}] の座標が不正か重複しているため除外しました")
                null
            }
        }
    }

    fun readStations(yaml: YamlConfiguration, single: String, plural: String): List<AnchorPoint> {
        val legacy = (yaml.getConfigurationSection("stations.$single") ?: yaml.getConfigurationSection(single))
            ?.getValues(false)
        return (listOfNotNull(legacy) + yaml.getMapList("stations.$plural")).mapNotNull { row ->
            fun number(key: String) = (row[key] as? Number)?.toDouble()?.takeIf { it.isFinite() }
            AnchorPoint(number("x") ?: return@mapNotNull null, number("y") ?: 65.0,
                number("z") ?: return@mapNotNull null, number("yaw")?.toFloat() ?: 0f,
                number("pitch")?.toFloat() ?: 0f)
        }.distinctBy { it.toBlockPos() }
    }

    fun readHearthRegion(yaml: YamlConfiguration): HearthRegion? {
        val sec = yaml.getConfigurationSection("hearth-region")
            ?: yaml.getConfigurationSection("stations.hearth-region")
            ?: return null
        val p1 = sec.getConfigurationSection("pos1")
        val p2 = sec.getConfigurationSection("pos2")
        if (p1 != null && p2 != null) {
            return HearthRegion.of(
                p1.getInt("x"),
                p1.getInt("y"),
                p1.getInt("z"),
                p2.getInt("x"),
                p2.getInt("y"),
                p2.getInt("z")
            )
        }
        if (sec.contains("min-x") && sec.contains("max-x")) {
            return HearthRegion.of(
                sec.getInt("min-x"),
                sec.getInt("min-y"),
                sec.getInt("min-z"),
                sec.getInt("max-x"),
                sec.getInt("max-y"),
                sec.getInt("max-z")
            )
        }
        return null
    }

    fun readNamedDestructibles(yaml: YamlConfiguration): MutableList<NamedDestructibleRegion> {
        val list = mutableListOf<NamedDestructibleRegion>()
        yaml.getMapList("regions").forEachIndexed { idx, map ->
            val name = map["name"]?.toString()?.takeIf { it.isNotBlank() } ?: "region_${idx + 1}"
            val box = BoundingBox3i.of(
                map.intOf("min-x", 0),
                map.intOf("min-y", 0),
                map.intOf("min-z", 0),
                map.intOf("max-x", 0),
                map.intOf("max-y", 0),
                map.intOf("max-z", 0)
            )
            list.add(NamedDestructibleRegion(name, box))
        }
        return list
    }

    fun writeNamedDestructibles(yaml: YamlConfiguration, regions: List<NamedDestructibleRegion>) {
        val serialized = regions.map { reg ->
            linkedMapOf<String, Any>(
                "name" to reg.name,
                "min-x" to reg.box.minX,
                "min-y" to reg.box.minY,
                "min-z" to reg.box.minZ,
                "max-x" to reg.box.maxX,
                "max-y" to reg.box.maxY,
                "max-z" to reg.box.maxZ
            )
        }
        yaml.set("regions", serialized)
    }

    fun writePresets(yaml: YamlConfiguration, presets: PresetsConfig) {
        yaml.set("default-preset", presets.defaultPreset.name)
        TimePreset.entries.forEach { preset ->
            val entry = presets.presets[preset] ?: return@forEach
            val base = "presets.${preset.name}"
            yaml.set("$base.shiwasu-seconds", entry.shiwasuSeconds)
            yaml.set("$base.shogatsu-seconds", entry.shogatsuSeconds)
            yaml.set("$base.raid-grace-seconds", entry.raidGraceSeconds)
            yaml.set("$base.hearth-max-hp", entry.hearthMaxHp)
            yaml.set("$base.fuel-decay-multiplier", entry.fuelDecayMultiplier)
            yaml.set("$base.cold-severity-multiplier", entry.coldSeverityMultiplier)
        }
    }

    fun validateSetup(
        anchors: MapAnchorsConfig,
        worldExists: (String) -> Boolean
    ): SetupValidationReport {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        if (anchors.nabePots.isEmpty()) {
            errors.add("調理鍋（nabe-pots）が未設定です")
        }
        if (anchors.playerSpawns.isEmpty()) {
            errors.add("拠点スポーン（player-spawns）が未設定です")
        }
        if (anchors.futons.isEmpty()) {
            warnings.add("布団（futons）が未設定です（就寝は /winter sleep toggle またはベッドで可能）")
        }
        if (anchors.gateThermometers.isEmpty()) {
            warnings.add("ゲート温度計（gate-thermometers）が未設定です")
        }
        if (anchors.zones.isEmpty()) {
            warnings.add("温度ゾーンが未設定です（全座標が BASE_TOWN 扱いになります）")
        }

        val missingWorlds = SeasonStage.entries
            .map { it to (anchors.worlds[it] ?: it.worldName) }
            .filter { (_, name) -> !worldExists(name) }
        if (missingWorlds.isNotEmpty()) {
            val detail = missingWorlds.joinToString(", ") { (stage, name) -> "${stage.displayName}=$name" }
            warnings.add("未ロードのワールドがあります（フォールバックで動作）: $detail")
        }

        return SetupValidationReport(errors = errors, warnings = warnings)
    }

    private fun writeAnchor(yaml: org.bukkit.configuration.ConfigurationSection, path: String, a: AnchorPoint) {
        yaml.set("$path.x", a.x)
        yaml.set("$path.y", a.y)
        yaml.set("$path.z", a.z)
        yaml.set("$path.yaw", a.yaw.toDouble())
        yaml.set("$path.pitch", a.pitch.toDouble())
    }

    internal fun anchorToMap(a: AnchorPoint): Map<String, Any> = linkedMapOf(
        "x" to a.x,
        "y" to a.y,
        "z" to a.z,
        "yaw" to a.yaw.toDouble(),
        "pitch" to a.pitch.toDouble()
    )

    private fun stationToMap(s: StationAnchor): Map<String, Any> = linkedMapOf(
        "id" to s.id,
        "x" to s.point.x,
        "y" to s.point.y,
        "z" to s.point.z,
        "yaw" to s.point.yaw.toDouble(),
        "pitch" to s.point.pitch.toDouble()
    )

    private fun writeBox(yaml: org.bukkit.configuration.ConfigurationSection, path: String, b: BoundingBox3i) {
        yaml.set("$path.min-x", b.minX)
        yaml.set("$path.min-y", b.minY)
        yaml.set("$path.min-z", b.minZ)
        yaml.set("$path.max-x", b.maxX)
        yaml.set("$path.max-y", b.maxY)
        yaml.set("$path.max-z", b.maxZ)
    }

    private fun boxToMap(b: BoundingBox3i): Map<String, Any> = linkedMapOf(
        "min-x" to b.minX,
        "min-y" to b.minY,
        "min-z" to b.minZ,
        "max-x" to b.maxX,
        "max-y" to b.maxY,
        "max-z" to b.maxZ
    )

    private fun Map<*, *>.intOf(key: String, default: Int): Int =
        (this[key] as? Number)?.toInt() ?: this[key]?.toString()?.toIntOrNull() ?: default
}
