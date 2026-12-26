package jp.contest.winter.world

import jp.contest.winter.api.*
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.util.UUID

class StageCoordinateMapperTest {
    private val stages = SeasonStage.entries
    private val shared = StageCoordinateMapper(stages.associateWith { StagePlacement("winter", it.ordinal * 1000) })
    private val origin = AnchorPoint(-3.25, 65.125, 8.75, -157f, 43f)

    private fun world(name: String): World {
        val id = UUID.randomUUID()
        return Proxy.newProxyInstance(World::class.java.classLoader, arrayOf(World::class.java)) { proxy, method, args ->
            when (method.name) {
                "getName" -> name
                "getUID" -> id
                "equals" -> proxy === args?.first()
                "hashCode" -> id.hashCode()
                "toString" -> name
                else -> error(method.name)
            }
        } as World
    }

    @Test fun locationRoundTripAndBlackoutPreserveRotation() {
        val world = world("winter")
        val placements = stages.associateWith { StagePlacement("winter", it.ordinal * 1000, -it.ordinal * 4, it.ordinal * -371) }
        val mapper = StageCoordinateMapper(placements) { world }
        for (from in stages) for (to in stages) {
            val start = mapper.toStageLocation(origin, from)!!
            val end = mapper.translate(start, from, to)!!
            assertEquals(mapper.toStageLocation(origin, to), end)
            assertEquals(origin.toLocation(world), mapper.toBasePos(end, to))
            assertEquals(start, mapper.translate(end, to, from))
            assertNull(mapper.toBasePos(origin.toLocation(world("other")), to))
        }
    }

    @Test fun legacyWorldsOnlyChangeWorld() {
        val worlds = stages.associate { it.worldName to world(it.worldName) }
        val mapper = StageCoordinateMapper(emptyMap(), worlds::get)
        for (stage in stages) {
            val start = origin.toLocation(worlds.getValue(stages.first().worldName))
            val end = mapper.translate(start, stages.first(), stage)!!
            assertEquals(origin.toLocation(worlds.getValue(stage.worldName)), end)
            assertEquals(end, mapper.toBasePos(end, stage))
        }
        assertTrue(mapper.pairs(emptyList()).isEmpty())
    }

    @Test fun zonesHearthAndHarvestFollowFourCopies() {
        val world = world("winter")
        val hearth = HearthRegion(-2, 63, -2, 2, 65, 2)
        val zones = listOf(ZoneId.BASE_TOWN, ZoneId.BRIDGE_RIVER, ZoneId.CITY, ZoneId.MOUNTAIN)
            .mapIndexed { i, zone -> zone to BoundingBox3i(i*10, 60, 0, i*10+9, 70, 9) }.toMap()
        val cave = CaveArea(BoundingBox3i(50, 55, -5, 100, 70, 5), AnchorPoint(50.0, 65.0, 0.0),
            AnchorPoint(100.0, 65.0, 0.0), 5.0, setOf(world.uid))
        val service = HarvestableBlockService(HarvestableBlockRule.ores())
        for (stage in stages) {
            fun local(p: AnchorPoint) = shared.toBasePos(shared.toStageLocation(p, stage, world)!!, stage)!!
            for ((zone, box) in zones) {
                val point = AnchorPoint(box.minX + 0.5, 65.0, 2.5)
                assertEquals(zone, resolveMapZone(zones, local(point), cave))
                assertTrue(shared.toStageRegion(box, stage).contains(shared.toStageLocation(point, stage, world)!!))
            }
            val actual = shared.toStageLocation(origin, stage, world)!!
            assertEquals(stage, shared.nearest(actual, origin))
            assertEquals(hearth.distanceToSurface(local(origin)), shared[stage].shift(hearth).distanceToSurface(actual), 1e-9)
            for ((x, layer) in listOf(50.0 to CaveLayer.ENTRANCE, 75.0 to CaveLayer.MIDDLE, 100.0 to CaveLayer.GEOTHERMAL)) {
                val point = AnchorPoint(x, 65.0, 0.0)
                val pos = local(point)
                val zone = resolveMapZone(zones, pos, cave)
                assertEquals(ZoneId.CAVE, zone)
                assertEquals(layer, cave.climateAt(pos)?.layer)
                assertEquals(cave.climateAt(point.toLocation(world)), cave.climateAt(pos))
                assertEquals(HarvestBreak.HARVEST, service.breakDecision(Material.IRON_ORE, zone, false, false))
                assertEquals(HarvestBreak.PROTECT, service.breakDecision(Material.MAGMA_BLOCK, zone, true, false))
            }
        }
    }

    @Test fun distancesAndOverlaps() {
        val near = StageCoordinateMapper(stages.associateWith { StagePlacement("winter", it.ordinal * 299) })
        assertEquals(3, near.pairs(emptyList()).count { it.second })
        assertFalse(shared.pairs(emptyList()).any { it.second })
        assertEquals(3, shared.pairs(listOf(BoundingBox3i(0, 0, 0, 1000, 5, 10))).count { it.second })
    }

    @Test fun caveAndRepairLocationsMoveOnlyOnce() {
        val plan = CaveTerrainPlanner.plan(CaveParameters(origin, 40, 123))
        val bedrock = Material.BEDROCK.name.lowercase()
        val shell = plan.blocks.filterValues { it == bedrock }.keys
        assertTrue(shell.isNotEmpty())
        val dedicated = StageCoordinateMapper(emptyMap())
        val queue = RepairQueueModel<String>()
        queue.register(plan.core, "stone")
        queue.breakBlock(plan.core)
        for (stage in stages) {
            val moved = plan.placed(shared[stage])
            assertEquals(plan.parameters, moved.parameters)
            assertEquals(plan.blocks.size, moved.blocks.size)
            assertEquals(shared.toStageRegion(plan.bounds, stage), moved.bounds)
            assertEquals(shared.toStageRegion(plan.caveBounds, stage), moved.caveBounds)
            assertEquals(shell.mapTo(hashSetOf(), shared[stage]::shift), moved.blocks.filterValues { it == bedrock }.keys)
            assertEquals(plan, plan.placed(dedicated[stage]))
            assertEquals(setOf(moved.core), queue.getBrokenBlocks())
            assertEquals(plan.blocks.entries.first().value, moved.blocks[shared[stage].shift(plan.blocks.keys.first())])
            queue.move(StagePlacement("winter", 1000))
        }
    }
}
