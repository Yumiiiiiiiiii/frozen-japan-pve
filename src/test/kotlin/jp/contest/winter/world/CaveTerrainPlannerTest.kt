package jp.contest.winter.world

import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.BlockPos
import jp.contest.winter.api.BoundingBox3i
import jp.contest.winter.setup.CaveAnchors
import jp.contest.winter.setup.MapConfigCodec
import org.bukkit.Material
import org.bukkit.configuration.file.YamlConfiguration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class CaveTerrainPlannerTest {
    private val parameters = CaveParameters(AnchorPoint(-14.4, 100.0, -120.2, 45f), 60, 463711)
    private val bedrock = Material.BEDROCK.name.lowercase()

    @Test
    fun `同じ条件と YAML 再読込で同一の洞窟を再現する`() {
        val first = CaveTerrainPlanner.plan(parameters)
        assertEquals(first, CaveTerrainPlanner.plan(parameters))
        val yaml = YamlConfiguration()
        val anchors = CaveAnchors(parameters, first.caveBounds, first.core, first.radius, setOf(UUID.randomUUID()))
        MapConfigCodec.writeCave(yaml, anchors)
        val saved = YamlConfiguration().also { it.loadFromString(yaml.saveToString()) }
        assertEquals(anchors, MapConfigCodec.readCave(saved))
        assertEquals(first, CaveTerrainPlanner.plan(checkNotNull(MapConfigCodec.readCave(saved)).parameters))
        assertEquals(parameters.origin.x, saved.getDouble("cave-entrance.x"))
    }

    @Test
    fun `入口の前を平らに整地し木組の下に広い開口を残す`() {
        val origin = parameters.origin.copy(yaw = 0f).toBlockPos()
        val plan = CaveTerrainPlanner.plan(parameters.copy(origin = parameters.origin.copy(yaw = 0f)))
        fun block(dx: Int, dy: Int, dz: Int) = plan.blocks[BlockPos(origin.x + dx, origin.y + dy, origin.z + dz)]
        for (z in -3..0) for (x in -2..2) {
            assertTrue(block(x, -1, z) in listOf("stone", "andesite", "gravel"))
            assertTrue(block(x, 0, z) in listOf("air", "snow[layers=1]"))
            for (y in 1..2) assertEquals("air", block(x, y, z))
        }
        assertEquals("spruce_log[axis=y]", block(-3, 0, 0))
        assertEquals("spruce_log[axis=y]", block(3, 0, 0))
        assertEquals("lantern[hanging=true]", block(0, 3, 0))
        assertEquals("spruce_log[axis=x]", block(0, 4, 0))
        assertTrue(plan.blocks.none { (pos, data) -> pos.z <= origin.z + 3 && data == bedrock })
    }

    @Test
    fun `入口を除いて壁を掘っても外側へ抜けられず岩盤が室内に露出しない`() {
        val offsets = buildList {
            for (x in -1..1) for (y in -1..1) for (z in -1..1) {
                if (x != 0 || y != 0 || z != 0) add(BlockPos(x, y, z))
            }
        }
        val faces = offsets.filter { abs(it.x) + abs(it.y) + abs(it.z) == 1 }
        fun BlockPos.move(by: BlockPos) = BlockPos(x + by.x, y + by.y, z + by.z)
        for (length in listOf(35, 60, 90)) for (yaw in listOf(0f, 45f, -137f)) {
            val config = parameters.copy(length = length, origin = parameters.origin.copy(yaw = yaw))
            val plan = CaveTerrainPlanner.plan(config)
            val origin = config.origin.toBlockPos()
            val angle = Math.toRadians(yaw.toDouble())
            fun behindEntrance(pos: BlockPos) =
                -(pos.x - origin.x) * sin(angle) + (pos.z - origin.z) * cos(angle) > 3.0

            val shell = plan.blocks.filterValues { it == bedrock }.keys
            assertTrue(shell.isNotEmpty(), "$config")
            assertTrue(shell.all(::behindEntrance), "$config")
            assertTrue(shell.all { plan.bounds.contains(it.x, it.y, it.z) }, "$config")
            val open = plan.blocks.filterValues { it == "air" || it == "water[level=0]" }.keys
            for (pos in open) {
                assertTrue(offsets.none { pos.move(it) in shell }, "$config $pos")
            }

            // 岩盤以外をすべて通過可能とみなし、入口の除外範囲への移動だけを止める。
            val visited = open.filterTo(hashSetOf(), ::behindEntrance)
            val queue = ArrayDeque(visited)
            while (queue.isNotEmpty()) {
                val pos = queue.removeFirst()
                assertTrue(pos in plan.blocks, "$config 外殻の穴: $pos")
                for (face in faces) {
                    val next = pos.move(face)
                    if (behindEntrance(next) && next !in shell && visited.add(next)) queue.addLast(next)
                }
            }
        }
    }

    @Test
    fun `入口から最奥と横穴へ一段以内で往復でき鉱脈は露出している`() {
        for (length in listOf(35, 60, 90)) {
            for (yaw in listOf(0f, 21f, 45f, 91f, -137f)) {
                for (seed in listOf(0L, -41L, 213L, Long.MIN_VALUE)) {
                    val config = parameters.copy(origin = parameters.origin.copy(yaw = yaw), length = length, seed = seed)
                    val plan = CaveTerrainPlanner.plan(config)
                    val start = config.origin.toBlockPos()
                    assertTrue(plan.paths.size in 2..3)
                    assertTrue(plan.paths.first().any { it == start })
                    assertTrue(start.y - plan.core.y in 6..10)
                    for (path in plan.paths) {
                        for (feet in path) {
                            val floor = plan.blocks[feet.copy(y = feet.y - 1)]
                            assertTrue(floor in listOf("stone", "andesite", "gravel", "shroomlight"), "$config $feet $floor")
                            for (height in 0..2) assertEquals("air", plan.blocks[feet.copy(y = feet.y + height)], "$config $feet")
                        }
                        path.zipWithNext().forEach { (a, b) ->
                            assertEquals(1, abs(a.x - b.x) + abs(a.z - b.z))
                            assertTrue(abs(a.y - b.y) <= 1, "$config $a $b")
                        }
                    }
                    val veins = plan.veins.groupBy { it.ore }
                    assertTrue(veins.getValue(CaveOre.COAL).size in 10..14)
                    assertTrue(veins.getValue(CaveOre.IRON).size in 8..12)
                    assertTrue(veins.getValue(CaveOre.GEOTHERMAL).size in 5..7)
                    for (branch in plan.paths.drop(1)) {
                        val end = branch.last()
                        for (ore in listOf(CaveOre.COAL, CaveOre.IRON)) {
                            assertTrue(veins.getValue(ore).any { vein ->
                                vein.blocks.all { abs(it.x - end.x) + abs(it.z - end.z) <= 6 }
                            })
                        }
                    }
                    for (vein in plan.veins) {
                        assertTrue(vein.blocks.size in 2..4)
                        val connected = hashSetOf(vein.blocks.first())
                        repeat(vein.blocks.size) {
                            connected.addAll(vein.blocks.filter { block ->
                                connected.any { abs(it.x - block.x) + abs(it.y - block.y) + abs(it.z - block.z) == 1 }
                            })
                        }
                        assertEquals(vein.blocks.toSet(), connected)
                        for (pos in vein.blocks) {
                            val dx = pos.x - plan.core.x
                            val dz = pos.z - plan.core.z
                            assertEquals(vein.ore == CaveOre.GEOTHERMAL, dx * dx + dz * dz <= plan.radius * plan.radius)
                            val sides = listOf(pos.copy(x = pos.x + 1), pos.copy(x = pos.x - 1),
                                pos.copy(z = pos.z + 1), pos.copy(z = pos.z - 1))
                            assertTrue(sides.any { side ->
                                plan.blocks[side] == "air" && (1..4).any { depth ->
                                    plan.blocks[side.copy(y = side.y - depth)] in listOf("stone", "andesite", "gravel", "shroomlight")
                                }
                            }, "$config $pos")
                        }
                    }
                    assertTrue(plan.blocks.keys.all { plan.bounds.contains(it.x, it.y, it.z) })
                    assertTrue("water[level=0]" in plan.blocks.values)
                }
            }
        }
    }

    @Test
    fun `ブロック境界を含め保護区域との重なりを拒否する`() {
        val plan = CaveTerrainPlanner.plan(parameters)
        val bounds = plan.bounds
        val shellPos = plan.blocks.entries.first { (pos, data) ->
            data == bedrock && !plan.caveBounds.contains(pos.x, pos.y, pos.z)
        }.key
        val shellOnly = BoundingBox3i(shellPos.x, shellPos.y, shellPos.z, shellPos.x, shellPos.y, shellPos.z)
        val touching = BoundingBox3i(bounds.maxX, bounds.minY, bounds.minZ, bounds.maxX + 5, bounds.maxY, bounds.maxZ)
        for (name in listOf("BASE_TOWN", "BRIDGE_RIVER", "CITY", "HearthRegion")) {
            assertEquals(name, bounds.protectionConflict(mapOf(name to touching)))
            assertEquals(name, bounds.protectionConflict(mapOf(name to shellOnly)))
            assertNull(plan.caveBounds.protectionConflict(mapOf(name to shellOnly)))
        }
        val separated = touching.copy(minX = touching.minX + 1)
        assertNull(bounds.protectionConflict(mapOf("BASE_TOWN" to separated)))
    }

    @Test
    fun `ワールド別の Undo をファイルから読み直して全ブロックデータを復元する`(@TempDir directory: Path) {
        val plan = CaveTerrainPlanner.plan(parameters)
        val world = UUID.randomUUID()
        val other = UUID.randomUUID()
        val originals = plan.blocks.keys.withIndex().associate { (index, pos) ->
            pos to when (index % 4) {
                0 -> "minecraft:spruce_log[axis=z]"
                1 -> "minecraft:snow[layers=3]"
                2 -> "minecraft:water[level=5]"
                else -> "minecraft:air"
            }
        }
        val store = CaveUndoStore(directory)
        store.write(world, CaveUndoSnapshot(parameters, originals))
        store.write(other, CaveUndoSnapshot(parameters, originals.mapValues { "minecraft:tuff" }))
        val snapshot = checkNotNull(CaveUndoStore(directory).read(world))
        val terrain = plan.blocks.toMutableMap()
        val shell = terrain.filterValues { it == bedrock }.keys
        assertTrue(shell.isNotEmpty())
        assertTrue(snapshot.blocks.keys.containsAll(shell))
        assertFalse(terrain == originals)
        snapshot.blocks.forEach { (pos, data) -> terrain[pos] = data }
        assertEquals(originals, terrain)
        assertTrue(shell.none { terrain[it] == bedrock })
        assertEquals(plan.bounds, snapshot.bounds)
        store.remove(world)
        assertNull(store.read(world))
        assertTrue(checkNotNull(store.read(other)).blocks.values.all { it == "minecraft:tuff" })
    }
}
