package jp.contest.winter.world

import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.BlockPos
import jp.contest.winter.api.BoundingBox3i
import org.bukkit.Material
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

internal data class CaveParameters(val origin: AnchorPoint, val length: Int, val seed: Long)

internal enum class CaveOre { COAL, IRON, GEOTHERMAL }

internal data class CaveVein(val ore: CaveOre, val blocks: List<BlockPos>)

internal data class CaveGenerationPlan(
    val parameters: CaveParameters,
    val bounds: BoundingBox3i,
    val caveBounds: BoundingBox3i,
    val core: BlockPos,
    val radius: Double,
    val blocks: Map<BlockPos, String>,
    val paths: List<List<BlockPos>>,
    val veins: List<CaveVein>
)

// Undo と同期用の parameters は常に基準座標のまま保持する。
internal fun CaveGenerationPlan.placed(p: StagePlacement) = if (!p.shifted) this else copy(
    bounds = p.shift(bounds), caveBounds = p.shift(caveBounds), core = p.shift(core), blocks = blocks.mapKeys { p.shift(it.key) },
    paths = paths.map { it.map(p::shift) }, veins = veins.map { it.copy(blocks = it.blocks.map(p::shift)) }
)

internal fun BoundingBox3i.protectionConflict(regions: Map<String, BoundingBox3i>) =
    regions.entries.firstOrNull { overlaps(it.value) }?.key

private fun BoundingBox3i.overlaps(other: BoundingBox3i) =
    minX <= other.maxX && maxX >= other.minX &&
        minY <= other.maxY && maxY >= other.minY &&
        minZ <= other.maxZ && maxZ >= other.minZ

/** Bukkit のワールド状態に依存しない、季節間で共通の地形計画。 */
internal object CaveTerrainPlanner {
    private const val RADIUS = 9.5
    private const val AIR = "air"
    private const val ENTRANCE_CLEARANCE = 3.0
    private val bedrock = Material.BEDROCK.name.lowercase()
    private val surroundingOffsets = buildList {
        for (x in -1..1) for (y in -1..1) for (z in -1..1) {
            if (x != 0 || y != 0 || z != 0) add(BlockPos(x, y, z))
        }
    }
    private data class Column(val x: Int, val z: Int) {
        fun at(y: Int) = BlockPos(x, y, z)
    }

    private data class Section(val feet: Int, val height: Int, val distance: Double)
    private fun BlockPos.offset(x: Int = 0, y: Int = 0, z: Int = 0) = BlockPos(this.x + x, this.y + y, this.z + z)
    private fun BlockPos.column() = Column(x, z)
    private fun BlockPos.sides() = listOf(offset(x = 1), offset(x = -1), offset(z = 1), offset(z = -1))
    private fun BlockPos.neighbors() = sides() + listOf(offset(y = 1), offset(y = -1))
    private fun Set<BlockPos>.bounds() = BoundingBox3i(
        minOf { it.x }, minOf { it.y }, minOf { it.z },
        maxOf { it.x }, maxOf { it.y }, maxOf { it.z }
    )

    fun plan(parameters: CaveParameters): CaveGenerationPlan {
        val (origin, length, seed) = parameters
        require(length in 35..90 && origin.yaw.isFinite())
        val random = Random(seed)
        val phase = random.nextDouble(2 * PI)
        val drift = random.nextDouble(2 * PI)
        val drop = random.nextInt(6, 11)
        val start = origin.toBlockPos()
        val angle = origin.yaw * PI / 180
        val fx = -sin(angle)
        val fz = cos(angle)
        fun column(along: Double, side: Double) = Column(
            start.x + (fx * along + fz * side).roundToInt(),
            start.z + (fz * along - fx * side).roundToInt()
        )
        fun axial(x: Int, z: Int) = (x - start.x) * fx + (z - start.z) * fz
        fun meander(distance: Double): Double {
            val weight = ((distance - 8) / 8).coerceIn(0.0, 1.0)
            return weight * (2.5 * sin(distance * 0.16 + phase) + 0.8 * sin(distance * 0.43 + drift))
        }
        fun feet(distance: Double) =
            start.y - (drop * ((distance - 8) / (length - 16)).coerceIn(0.0, 1.0)).roundToInt()
        val core = column(length.toDouble(), meander(length.toDouble())).at(feet(length.toDouble()))
        fun coreDistance(x: Int, z: Int) = sqrt(((x - core.x) * (x - core.x) + (z - core.z) * (z - core.z)).toDouble())

        val sections = linkedMapOf<Column, Section>()
        fun stamp(along: Double, side: Double, y: Int, width: Double, height: Double, entrance: Boolean = false) {
            val x = start.x + fx * along + fz * side
            val z = start.z + fz * along - fx * side
            for (dx in -3..3) for (dz in -3..3) {
                val key = Column(x.roundToInt() + dx, z.roundToInt() + dz)
                val distance = sqrt((key.x - x) * (key.x - x) + (key.z - z) * (key.z - z))
                if (distance > width || axial(key.x, key.z) < -3.72) continue
                if (distance >= (sections[key]?.distance ?: Double.MAX_VALUE)) continue
                val arch = sqrt(1 - 0.68 * (distance / width) * (distance / width))
                val uneven = if (entrance) 0.0 else 0.35 * sin(key.x * 2.1 + key.z * 1.7 + phase)
                sections[key] = Section(y, (height * arch + uneven).roundToInt().coerceAtLeast(3), distance)
            }
        }

        val centerlines = mutableListOf<List<Column>>()
        val main = mutableListOf<Column>()
        for (step in -12..(length - 2) * 4) {
            val distance = step / 4.0
            val side = meander(distance)
            val entrance = distance <= 8
            val width = if (entrance) 3.0 else 2.625 + 0.375 * sin(distance * 0.31 + phase)
            val height = if (entrance) 4.5 else 4.5 + 0.7 * sin(distance * 0.28 + drift)
            stamp(distance, side, feet(distance), width, height, entrance)
            main.add(column(distance, side))
        }
        main.add(core.column())
        centerlines.add(main)

        val branchCount = random.nextInt(1, 3)
        repeat(branchCount) { index ->
            val junction = if (index == 0) 8 + (length - 8) * 0.23 else 8 + (length - 8) * 0.54
            val sign = if ((index == 0) == (seed and 1L == 0L)) 1 else -1
            val branch = mutableListOf<Column>()
            for (step in 0..random.nextInt(10, 15) * 4) {
                val distance = step / 4.0
                val along = junction + distance * 0.24
                val side = meander(junction) + sign * distance * 0.97
                stamp(along, side, feet(junction), 2.3, 4.0)
                branch.add(column(along, side))
            }
            centerlines.add(branch)
        }

        for (dx in -9..9) for (dz in -9..9) {
            val key = Column(core.x + dx, core.z + dz)
            val distance = coreDistance(key.x, key.z)
            if (distance <= 8.8) {
                val height = (8 * sqrt(1 - 0.80 * (distance / 9) * (distance / 9))).roundToInt()
                sections[key] = Section(core.y, height, 0.0)
            }
        }

        val paths = centerlines.map { line ->
            val route = mutableListOf<BlockPos>()
            fun walk(key: Column) {
                val section = sections.getValue(key)
                route.add(key.at(section.feet))
            }
            for (key in line) {
                var previous = route.lastOrNull()?.column()
                if (key == previous) continue
                while (previous != null && abs(key.x - previous.x) + abs(key.z - previous.z) > 1) {
                    val next = listOf(
                        Column(previous.x + (key.x - previous.x).coerceIn(-1, 1), previous.z),
                        Column(previous.x, previous.z + (key.z - previous.z).coerceIn(-1, 1))
                    ).filter { it != previous && it in sections }.minBy { abs(it.x - key.x) + abs(it.z - key.z) }
                    walk(next)
                    previous = next
                }
                walk(key)
            }
            route.toList()
        }
        val reserved = paths.flatten().flatMapTo(hashSetOf()) { feetPos ->
            (0..2).map { feetPos.offset(y = it) }
        }
        val floors = sections.mapTo(hashSetOf()) { (key, section) -> key.at(section.feet - 1) }
        val routeFloors = paths.flatten().mapTo(hashSetOf()) { it.offset(y = -1) }

        val blocks = linkedMapOf<BlockPos, String>()
        val interior = hashSetOf<BlockPos>()
        val wallCandidates = linkedSetOf<BlockPos>()
        val frozen = listOf("stone", "andesite", "cobblestone", "packed_ice", "snow_block")
        val rock = listOf("stone", "andesite", "tuff", "cobbled_deepslate", "deepslate", "blue_ice")
        val hot = listOf("deepslate", "tuff", "basalt", "blackstone")
        for ((key, section) in sections) {
            val along = axial(key.x, key.z)
            val floorPos = key.at(section.feet - 1)
            val floor = if (random.nextInt(9) == 0) "gravel" else if (random.nextBoolean()) "stone" else "andesite"
            blocks[floorPos.offset(y = -1)] = "stone"
            blocks[floorPos] = floor
            for (dy in 0 until section.height) {
                val pos = key.at(section.feet + dy)
                blocks[pos] = AIR
                interior.add(pos)
                if (along >= 0) wallCandidates.addAll(pos.neighbors())
            }
        }
        for (pos in wallCandidates) {
            if (pos in blocks || axial(pos.x, pos.z) < 0) continue
            val along = axial(pos.x, pos.z)
            val palette = when {
                coreDistance(pos.x, pos.z) <= RADIUS + 1 && pos.y >= core.y - 1 -> hot
                along < 10 -> frozen
                along < 22 && random.nextDouble() < (22 - along) / 12 -> frozen
                else -> rock
            }
            blocks[pos] = palette.random(random)
        }
        val surface = sections.keys.filter { axial(it.x, it.z) <= 5.0 }
        for (key in surface) {
            val pos = key.at(sections.getValue(key).feet)
            if (pos !in reserved && random.nextInt(9) == 0) blocks[pos] = "snow[layers=1]"
        }

        fun decorate(pos: BlockPos, data: String, extend: Boolean = false) {
            if (pos !in reserved && pos !in floors && (extend || pos in blocks)) {
                blocks[pos] = data
                interior.add(pos)
            }
        }
        for (distance in (listOf(0, 8) + (17 until length - 10 step 9))) {
            val side = meander(distance.toDouble())
            val y = feet(distance.toDouble())
            for (edge in listOf(-1, 1)) {
                val post = column(distance.toDouble(), side + edge * 3).at(y)
                blocks.putIfAbsent(post.offset(y = -1), "stone")
                for (dy in 0..3) {
                    val timber = post.offset(y = dy)
                    decorate(timber, "spruce_log[axis=y]", extend = true)
                }
                val trim = column(distance.toDouble(), side + edge * 2).at(y)
                decorate(trim.offset(y = 3), if (distance == 0) "spruce_stairs[half=top]" else "spruce_fence")
                if (distance == 0) decorate(post.offset(x = fx.roundToInt() * -1, z = fz.roundToInt() * -1), "spruce_fence")
            }
            for (across in -3..3) {
                val beam = column(distance.toDouble(), side + across).at(y + 4)
                val timber = if (abs(across) == 3) "spruce_slab[type=top]" else "spruce_log[axis=${if (abs(fz) >= abs(fx)) "x" else "z"}]"
                decorate(beam, timber, extend = true)
            }
            val lamp = column(distance.toDouble(), side).at(y + 3)
            if (blocks[lamp.offset(y = 1)]?.startsWith("spruce_log") == true) decorate(lamp, "lantern[hanging=true]")
        }
        for ((key, section) in sections) {
            val tip = key.at(section.feet + section.height - 1)
            if (axial(key.x, key.z) > 8 && blocks[tip] == AIR && blocks[tip.offset(y = 1)]?.let { it != AIR } == true &&
                random.nextInt(28) == 0) {
                decorate(tip, listOf("pointed_dripstone[vertical_direction=down]", "packed_ice", "blue_ice").random(random))
            }
        }

        val centerSide = meander(length.toDouble())
        val pool = column(length + 4.0, centerSide + 2)
        for (dx in -3..3) for (dz in -3..3) {
            val key = Column(pool.x + dx, pool.z + dz)
            if (sections[key]?.feet != core.y || coreDistance(key.x, key.z) > 7.8 || dx * dx + dz * dz > 10) continue
            val pos = key.at(core.y - 1)
            if (pos in routeFloors) continue
            if (dx * dx + dz * dz <= 5) {
                blocks[pos] = "water[level=0]"
                interior.add(pos)
                blocks[pos.offset(y = -1)] = listOf("magma_block", "soul_sand", "shroomlight").random(random)
            } else {
                blocks[pos] = if (random.nextBoolean()) "cobbled_deepslate" else "mossy_cobblestone"
            }
        }
        for ((along, side) in listOf(-3.0 to -5.0, -3.0 to 5.0, 3.0 to -5.0, 6.0 to 1.0)) {
            val pos = column(length + along, centerSide + side).at(core.y)
            if (blocks[pos] == AIR && blocks[pos.offset(y = -1)] != "water[level=0]") decorate(pos, "lantern")
        }

        val veins = mutableListOf<CaveVein>()
        val available = wallCandidates.filterTo(linkedSetOf()) { pos ->
            pos !in floors && (blocks[pos] in frozen || blocks[pos] in rock || blocks[pos] in hot)
        }.filterTo(linkedSetOf()) { pos ->
            pos.sides().any { side ->
                val floor = sections[side.column()]?.feet
                floor != null && pos.y in floor..floor + 3 && blocks[side] == AIR
            }
        }
        fun placeVeins(ore: CaveOre, count: Int, eligible: (BlockPos) -> Boolean) {
            val candidates = available.filter(eligible).shuffled(random)
            val remaining = candidates.toMutableSet()
            var placed = 0
            for (first in candidates) {
                if (first !in remaining) continue
                val cluster = mutableListOf(first)
                val size = random.nextInt(2, 5)
                while (cluster.size < size) {
                    val next = cluster.flatMap { it.neighbors() }.distinct()
                        .filter { it in remaining && it !in cluster }.randomOrNull(random) ?: break
                    cluster.add(next)
                }
                if (cluster.size < 2) continue
                veins.add(CaveVein(ore, cluster.toList()))
                for ((index, pos) in cluster.withIndex()) {
                    val deep = axial(pos.x, pos.z) > length * 0.53
                    blocks[pos] = when (ore) {
                        CaveOre.COAL -> if (deep) "deepslate_coal_ore" else "coal_ore"
                        CaveOre.IRON -> if (deep) "deepslate_iron_ore" else "iron_ore"
                        CaveOre.GEOTHERMAL -> if (index == 0) "magma_block" else "deepslate_gold_ore"
                    }
                    val separated = listOf(pos) + pos.neighbors()
                    remaining.removeAll(separated.toSet())
                    available.removeAll(separated.toSet())
                }
                if (ore == CaveOre.GEOTHERMAL && placed % 2 == 0) {
                    val exposed = first.sides().firstOrNull {
                        blocks[it] == AIR && sections[it.column()]?.feet == it.y
                    }
                    exposed?.offset(y = -1)?.let { if (blocks[it] != "water[level=0]") blocks[it] = "shroomlight" }
                }
                if (++placed == count) return
            }
            error("露出した岩肌が不足しています: ${ore.name} $placed/$count")
        }
        placeVeins(CaveOre.GEOTHERMAL, random.nextInt(5, 8)) { coreDistance(it.x, it.z) <= RADIUS }
        val coalCount = random.nextInt(10, 15)
        val ironCount = random.nextInt(8, 13)
        val branches = paths.drop(1)
        for (branch in branches) {
            val end = branch.last()
            fun inBranch(pos: BlockPos): Boolean =
                abs(pos.x - end.x) + abs(pos.z - end.z) <= 6 && coreDistance(pos.x, pos.z) > RADIUS
            placeVeins(CaveOre.COAL, 1, ::inBranch)
            placeVeins(CaveOre.IRON, 1, ::inBranch)
        }
        placeVeins(CaveOre.COAL, coalCount - branches.size) {
            axial(it.x, it.z) in 3.0..(length - 10.0) && coreDistance(it.x, it.z) > RADIUS
        }
        placeVeins(CaveOre.IRON, ironCount - branches.size) {
            axial(it.x, it.z) in 10.0..(length - 9.0) && coreDistance(it.x, it.z) > RADIUS
        }

        fun behindEntrance(pos: BlockPos) = axial(pos.x, pos.z) > ENTRANCE_CLEARANCE
        // 岩盤が内側に露出しないよう、内装・水面を含む空間の周囲に岩肌を補う。
        for (pos in interior) for (delta in surroundingOffsets) {
            val adjacent = pos.offset(delta.x, delta.y, delta.z)
            if (behindEntrance(adjacent)) blocks.putIfAbsent(adjacent, "stone")
        }
        val caveBounds = blocks.keys.bounds()
        val lining = blocks.keys.filter { it !in interior }
        // 坑門と前庭を開けたまま、内壁の外側を斜めも含めて覆う。
        for (pos in lining) for (delta in surroundingOffsets) {
            val adjacent = pos.offset(delta.x, delta.y, delta.z)
            if (behindEntrance(adjacent)) blocks.putIfAbsent(adjacent, bedrock)
        }
        return CaveGenerationPlan(parameters, blocks.keys.bounds(), caveBounds, core, RADIUS, blocks.toMap(), paths, veins.toList())
    }
}
