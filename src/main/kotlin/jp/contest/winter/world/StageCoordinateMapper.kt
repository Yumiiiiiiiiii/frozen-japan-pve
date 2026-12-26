package jp.contest.winter.world

import jp.contest.winter.api.*
import org.bukkit.Location
import org.bukkit.World
import kotlin.math.hypot

data class StagePlacement(val worldName: String, val offsetX: Int = 0, val offsetY: Int = 0, val offsetZ: Int = 0) {
    fun shift(p: AnchorPoint) = p.copy(x = p.x + offsetX, y = p.y + offsetY, z = p.z + offsetZ)
    fun shift(p: BlockPos) = BlockPos(p.x + offsetX, p.y + offsetY, p.z + offsetZ)
    fun shift(b: BoundingBox3i) = BoundingBox3i(
        b.minX + offsetX, b.minY + offsetY, b.minZ + offsetZ,
        b.maxX + offsetX, b.maxY + offsetY, b.maxZ + offsetZ
    )
    fun shift(h: HearthRegion) = HearthRegion(
        h.minX + offsetX, h.minY + offsetY, h.minZ + offsetZ,
        h.maxX + offsetX, h.maxY + offsetY, h.maxZ + offsetZ
    )
    fun relativeTo(p: StagePlacement) = StagePlacement(worldName, offsetX - p.offsetX, offsetY - p.offsetY, offsetZ - p.offsetZ)
    fun local(p: AnchorPoint) = p.copy(x = p.x - offsetX, y = p.y - offsetY, z = p.z - offsetZ)
    fun horizontal(p: StagePlacement) = hypot(offsetX.toDouble() - p.offsetX, offsetZ.toDouble() - p.offsetZ)
    fun caveKey(world: java.util.UUID) = "$world:$offsetX:$offsetY:$offsetZ"
    val shifted get() = offsetX != 0 || offsetY != 0 || offsetZ != 0

    // セットアップ・保存用の設定とは別に、実座標を扱うサービス用の読み取り専用設定を作る。
    fun project(config: GameConfig): GameConfig {
        if (!shifted) return config
        fun stations(list: List<StationAnchor>) = list.map { it.copy(point = shift(it.point)) }
        val a = config.mapAnchors
        val e = a.enemySpawns
        return config.copy(mapAnchors = a.copy(
            playerSpawns = a.playerSpawns.map(::shift), hearth = shift(a.hearth), repairDepot = shift(a.repairDepot),
            nabePots = stations(a.nabePots), gateThermometers = stations(a.gateThermometers), futons = stations(a.futons),
            barricadeRegions = a.barricadeRegions.map(::shift), zones = a.zones.mapValues { shift(it.value) },
            enemySpawns = EnemySpawnAnchors(e.cityBandits.map(::shift), e.raidBandits.map(::shift),
                shift(e.snowOniBoss), e.oniMinions.map(::shift))
        ))
    }
}

class StageCoordinateMapper(
    private val placements: Map<SeasonStage, StagePlacement>,
    private val world: (String) -> World? = { org.bukkit.Bukkit.getWorld(it) }
) {
    operator fun get(stage: SeasonStage) = placements[stage] ?: StagePlacement(stage.worldName)
    fun toStagePoint(basePos: AnchorPoint, stage: SeasonStage) = this[stage].shift(basePos)
    fun toStageLocation(basePos: AnchorPoint, stage: SeasonStage, target: World? = world(this[stage].worldName)) =
        target?.let { toStagePoint(basePos, stage).toLocation(it) }
    fun toStageLocation(basePos: BlockPos, stage: SeasonStage) =
        world(this[stage].worldName)?.let { this[stage].shift(basePos).toLocation(it) }
    fun toStageRegion(baseAabb: BoundingBox3i, stage: SeasonStage) = this[stage].shift(baseAabb)
    fun toBasePos(point: AnchorPoint, worldName: String, stage: SeasonStage) =
        this[stage].takeIf { it.worldName == worldName }?.local(point)
    fun toBasePos(location: Location, stage: SeasonStage): Location? {
        val p = this[stage]
        if (location.world?.name != p.worldName) return null
        return location.clone().subtract(p.offsetX.toDouble(), p.offsetY.toDouble(), p.offsetZ.toDouble())
    }
    fun delta(from: SeasonStage, to: SeasonStage) = this[to].relativeTo(this[from])
    fun translate(point: AnchorPoint, from: SeasonStage, to: SeasonStage) = delta(from, to).shift(point)
    fun translate(location: Location, from: SeasonStage, to: SeasonStage, target: World? = world(this[to].worldName)): Location? {
        target ?: return null
        val d = delta(from, to)
        return Location(target, location.x + d.offsetX, location.y + d.offsetY, location.z + d.offsetZ, location.yaw, location.pitch)
    }

    fun nearest(loc: Location, origin: AnchorPoint): SeasonStage? =
        SeasonStage.entries.filter { this[it].worldName == loc.world?.name }.minByOrNull {
            val p = this[it].shift(origin)
            val x = loc.x - p.x
            val y = loc.y - p.y
            val z = loc.z - p.z
            x*x + y*y + z*z
        }

    fun pairs(areas: List<BoundingBox3i>): List<Pair<String, Boolean>> = buildList {
        for (a in SeasonStage.entries) for (b in SeasonStage.entries.drop(a.ordinal + 1)) {
            if (this@StageCoordinateMapper[a].worldName != this@StageCoordinateMapper[b].worldName) continue
            val distance = this@StageCoordinateMapper[a].horizontal(this@StageCoordinateMapper[b])
            val other = areas.map { toStageRegion(it, b) }.withIndex().associate { it.index.toString() to it.value }
            val overlap = areas.any { toStageRegion(it, a).protectionConflict(other) != null }
            val reason = if (overlap) " 領域重複" else if (distance < 300) " 近接" else ""
            add("${a.displayName} / ${b.displayName} 同一ワールド 水平距離 %.1f%s".format(distance, reason) to reason.isNotEmpty())
        }
    }
}

internal fun MapStageService.stageDelta(from: SeasonStage, to: SeasonStage) =
    (this as? MapStageServiceImpl)?.mapper?.delta(from, to) ?: StagePlacement(to.worldName)
