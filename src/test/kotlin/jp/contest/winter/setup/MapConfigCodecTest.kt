package jp.contest.winter.setup

import jp.contest.winter.combat.bearTerritory
import org.bukkit.Location
import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.BoundingBox3i
import jp.contest.winter.api.EnemyType
import kotlin.random.Random
import jp.contest.winter.api.EnemySpawnAnchors
import jp.contest.winter.api.GameConfig
import jp.contest.winter.api.MapAnchorsConfig
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.api.StationAnchor
import jp.contest.winter.api.StationType
import jp.contest.winter.api.ZoneId
import org.bukkit.configuration.file.YamlConfiguration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MapConfigCodecTest {
    @Test fun legacyOffsetsAndSharedWorldRoundTrip() {
        val yaml = YamlConfiguration()
        val anchors = sampleAnchors()
        MapConfigCodec.writeMapAnchors(yaml, anchors, null)
        assertTrue(MapConfigCodec.readOffsets(yaml).values.all { it == jp.contest.winter.api.BlockPos(0, 0, 0) })
        val reference = jp.contest.winter.api.BlockPos(-11, 71, 35)
        val offsets = SeasonStage.entries.associateWith { jp.contest.winter.api.BlockPos(it.ordinal*1000, -it.ordinal, it.ordinal*50) }
        MapConfigCodec.writeOffsets(yaml, reference, offsets)
        val loaded = YamlConfiguration().apply { loadFromString(yaml.saveToString()) }
        assertEquals(reference, MapConfigCodec.readReference(loaded))
        assertEquals(offsets, MapConfigCodec.readOffsets(loaded))
        assertEquals(anchors.worlds, GameConfig.parseMapAnchors(loaded).worlds)
        assertEquals(anchors.hearth, GameConfig.parseMapAnchors(loaded).hearth)
    }


    private fun sampleAnchors(): MapAnchorsConfig = MapAnchorsConfig(
        worlds = SeasonStage.entries.associateWith { "test_world" },
        lobbySpawn = AnchorPoint(10.5, 70.0, 10.5, 90f, 0f),
        playerSpawns = listOf(AnchorPoint(0.5, 65.0, 4.5, 180f, 0f)),
        hearth = AnchorPoint(0.5, 65.0, 0.5, 0f, 0f),
        repairDepot = AnchorPoint(5.5, 65.0, -3.5, 90f, 0f),
        nabePots = listOf(StationAnchor("nabe_main", StationType.NABE_POT, AnchorPoint(-3.5, 65.0, 0.5, 90f, 0f))),
        gateThermometers = listOf(StationAnchor("gate_north", StationType.GATE_THERMOMETER, AnchorPoint(0.5, 65.0, -16.5, 0f, 0f))),
        futons = listOf(StationAnchor("futon_1", StationType.FUTON, AnchorPoint(-6.5, 65.0, -5.5, 0f, 0f))),
        barricadeRegions = listOf(BoundingBox3i.of(-5, 65, 10, 5, 67, 12)),
        zones = mapOf(
            ZoneId.BASE_TOWN to BoundingBox3i.of(-20, 60, -20, 20, 90, 20),
            ZoneId.MOUNTAIN to BoundingBox3i.of(-50, 60, -100, 50, 120, -21)
        ),
        enemySpawns = EnemySpawnAnchors(
            cityBandits = listOf(AnchorPoint(10.5, 65.0, 40.5)),
            raidBandits = listOf(AnchorPoint(4.5, 65.0, 30.5)),
            snowOniBoss = AnchorPoint(0.5, 65.0, 50.5),
            oniMinions = listOf(AnchorPoint(3.5, 65.0, 50.5))
        )
    )

    @Test
    fun `map anchors and optional stations round trip through yaml`() {
        val original = sampleAnchors()
        val dashboard = AnchorPoint(2.5, 65.0, -2.5, 180f, 0f)
        val garage = AnchorPoint(8.5, 65.0, 6.5, 90f, 0f)
        val mochiUsu = AnchorPoint(-6.5, 65.0, 2.5, -90f, 0f)
        val shrines = listOf(AnchorPoint(-78.5, 109.0, -31.5, -90f), AnchorPoint(9.5, 65.0, -4.5, 180f))

        val yaml = YamlConfiguration()
        MapConfigCodec.writeMapAnchors(
            yaml, original, dashboard, forceLoadChunkRadius = 3, garageAnchor = garage, mochiUsuAnchor = mochiUsu,
            shrineBoxes = shrines
        )
        val raw = yaml.saveToString()

        val reloadedYaml = YamlConfiguration().apply { loadFromString(raw) }
        val reloaded = GameConfig.parseMapAnchors(reloadedYaml)
        val reloadedDashboard = MapConfigCodec.readDashboardAnchor(reloadedYaml)
        val reloadedGarage = MapConfigCodec.readGarageAnchor(reloadedYaml)

        assertEquals(original.worlds, reloaded.worlds)
        assertEquals(original.lobbySpawn, reloaded.lobbySpawn)
        assertEquals(original.nabePots.first().point, reloaded.nabePots.first().point)
        assertEquals(original.zones[ZoneId.MOUNTAIN], reloaded.zones[ZoneId.MOUNTAIN])
        assertEquals(dashboard, reloadedDashboard)
        assertEquals(garage, reloadedGarage)
        assertEquals(mochiUsu, MapConfigCodec.readMochiUsuAnchor(reloadedYaml))
        assertEquals(shrines, MapConfigCodec.readShrineBoxes(reloadedYaml))
        assertEquals(shrines, SpawnPoints().points(PointKind.SHRINE, reloaded, shrineBoxes = shrines))
        assertEquals(3, reloadedYaml.getInt("force-load-chunk-radius"))
    }

    @Test
    fun `賽銭箱は省略可能で不正または重複した座標を読み飛ばす`() {
        val yaml = YamlConfiguration()
        val warnings = mutableListOf<String>()
        assertTrue(MapConfigCodec.readShrineBoxes(yaml) { warnings += it }.isEmpty())
        assertTrue(warnings.isEmpty())
        yaml.loadFromString("""
            stations:
              shrine-boxes:
                - {x: -78.5, y: 109, z: -31.5, yaw: -90}
                - {x: -78.2, y: 109, z: -31.5}
                - {x: -78.5, z: -29.5}
                - {x: -78.5, y: 109, z: -29.5, yaw: .nan}
                - false
        """.trimIndent())
        assertEquals(listOf(AnchorPoint(-78.5, 109.0, -31.5, -90f)), MapConfigCodec.readShrineBoxes(yaml) { warnings += it })
        assertEquals(4, warnings.size)
    }

    @Test
    fun `named destructibles round trip through yaml`() {
        val regions = listOf(
            NamedDestructibleRegion("north_fence", BoundingBox3i.of(-4, 65, -10, 4, 67, -10)),
            NamedDestructibleRegion("south_gate", BoundingBox3i.of(-2, 65, 15, 2, 68, 16))
        )
        val yaml = YamlConfiguration()
        MapConfigCodec.writeNamedDestructibles(yaml, regions)
        val raw = yaml.saveToString()

        val reloadedYaml = YamlConfiguration().apply { loadFromString(raw) }
        val reloaded = MapConfigCodec.readNamedDestructibles(reloadedYaml)

        assertEquals(regions, reloaded)
    }

    @Test
    fun `validateSetup flags missing required anchors`() {
        val missingNabe = sampleAnchors().copy(nabePots = emptyList(), playerSpawns = emptyList())
        val report = MapConfigCodec.validateSetup(missingNabe) { it == "test_world" }
        assertFalse(report.isReady)
        assertEquals(2, report.errors.size)

        val validReport = MapConfigCodec.validateSetup(sampleAnchors()) { it == "test_world" }
        assertTrue(validReport.isReady)
        assertTrue(validReport.errors.isEmpty())
        assertTrue(validReport.warnings.isEmpty())
    }

    @Test
    fun `missing points never use zones hearth or default boss`() {
        val empty = SpawnPoints.read(YamlConfiguration())
        val map = sampleAnchors()
        EnemyType.entries.forEach { assertEquals(null, empty.valid(it, map).drawSpawn()) }
        assertEquals(2, empty.warnings(map).size)
    }

    @Test
    fun `seeded draws only use centered registrations preserving height`() {
        val input = listOf(AnchorPoint(-10.2, 64.25, 46.1), AnchorPoint(71.9, 80.0, 42.0))
        val points = SpawnPoints().replace(PointKind.BANDIT, input).replace(PointKind.ONI, input)
            .replace(PointKind.BEAR, listOf(AnchorPoint(-10.2, 64.25, -46.1), AnchorPoint(31.9, 80.0, -42.0)))
        val expected = setOf(AnchorPoint(-10.5, 64.25, 46.5), AnchorPoint(71.5, 80.0, 42.5))
        val bears = setOf(AnchorPoint(-10.5, 64.25, -46.5), AnchorPoint(31.5, 80.0, -41.5))
        val random = Random(923)
        for (type in EnemyType.entries) {
            val valid = points.valid(type, sampleAnchors())
            val drawn = List(100) { valid.drawSpawn(random) }.toSet()
            assertEquals(if (type == EnemyType.WINTER_BEAR) bears else expected, drawn)
        }
    }

    @Test
    fun `冬熊の登録地点は裏山だけを許し拠点と安全半径を除外して保存する`() {
        val map = sampleAnchors()
        val mountain = AnchorPoint(0.5, 65.0, -50.5, 90f)
        val outside = AnchorPoint(60.5, 65.0, 0.5)
        val points = SpawnPoints().replace(PointKind.BEAR, listOf(mountain, outside))
        val yaml = YamlConfiguration()
        points.save(yaml)
        val loaded = SpawnPoints.read(YamlConfiguration().apply { loadFromString(yaml.saveToString()) })
        assertEquals(points, loaded)
        assertEquals(listOf(mountain), loaded.valid(EnemyType.WINTER_BEAR, map))
        assertTrue(loaded.copy(radius = 60.0).valid(EnemyType.WINTER_BEAR, map).isEmpty())
        val overlap = map.copy(zones = map.zones + (ZoneId.BASE_TOWN to map.zones.getValue(ZoneId.MOUNTAIN)))
        assertTrue(loaded.valid(EnemyType.WINTER_BEAR, overlap).isEmpty())
        val cave = map.copy(zones = map.zones + (ZoneId.CAVE to map.zones.getValue(ZoneId.MOUNTAIN)))
        assertTrue(loaded.valid(EnemyType.WINTER_BEAR, cave).isEmpty())
        val here = Location(null, mountain.x, mountain.y, mountain.z)
        assertTrue(map.bearTerritory(here, ZoneId.MOUNTAIN))
        assertFalse(map.bearTerritory(here, ZoneId.CAVE))
        assertFalse(overlap.bearTerritory(here, ZoneId.MOUNTAIN))
        assertTrue(SpawnPoints.read(YamlConfiguration()).bears.isEmpty())
        val warnings = mutableListOf<String>()
        yaml.set("enemy-spawns.bear_spawn", listOf("bad", mapOf("x" to 1), MapConfigCodec.anchorToMap(mountain)))
        assertEquals(listOf(mountain), SpawnPoints.read(yaml) { warnings.add(it) }.bears)
        assertEquals(2, warnings.size)
    }

    @Test
    fun `base and horizontal radius boundary and mountain are excluded before minion selection`() {
        val blocked = listOf(AnchorPoint(20.5, 65.0, 20.5), AnchorPoint(16.5, 120.0, 0.5), AnchorPoint(0.5, 65.0, -50.5))
        val outside = AnchorPoint(60.5, 65.0, 0.5)
        val map = sampleAnchors()
        val points = SpawnPoints(blocked, blocked + outside)
        assertTrue(points.valid(EnemyType.BANDIT, map).isEmpty())
        assertEquals(listOf(outside), points.valid(EnemyType.SNOW_ONI, map))
        assertEquals(listOf(outside), points.valid(EnemyType.ONI_MINION, map))
        val bandit = outside.copy(x = 40.5)
        assertEquals(listOf(bandit), points.copy(bandits = blocked + bandit).valid(EnemyType.ONI_MINION, map))
        assertTrue(points.copy(radius = 60.0).valid(EnemyType.ONI_MINION, map).isEmpty())
    }

    @Test
    fun `legacy lists migrate once and removal and clearing survive yaml reload`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
        val file = dir.resolve("anchors.yml").toFile()
        val map = sampleAnchors()
        val yaml = YamlConfiguration()
        yaml.set("enemy-spawns.city-bandits", map.enemySpawns.cityBandits.map(MapConfigCodec::anchorToMap))
        yaml.set("enemy-spawns.raid-bandits", (map.enemySpawns.cityBandits + map.enemySpawns.raidBandits).map(MapConfigCodec::anchorToMap))
        yaml.createSection("enemy-spawns.snow-oni-boss", MapConfigCodec.anchorToMap(map.enemySpawns.snowOniBoss))
        val legacy = SpawnPoints.read(yaml)
        assertEquals(2, legacy.bandits.size)
        assertEquals(listOf(map.enemySpawns.snowOniBoss), legacy.oni)
        fun reload(points: SpawnPoints, anchors: MapAnchorsConfig): Pair<SpawnPoints, MapAnchorsConfig> {
            MapConfigCodec.writeMapAnchors(yaml, anchors, null)
            points.save(yaml)
            yaml.save(file)
            val loaded = YamlConfiguration.loadConfiguration(file)
            return SpawnPoints.read(loaded) to GameConfig.parseMapAnchors(loaded)
        }
        val added = legacy.copy(oni = legacy.oni + legacy.bandits, radius = 22.0)
        val (removed, after) = reload(added.copy(bandits = added.bandits.removePoint(1),
            oni = added.oni.removePoint(2)), map.copy(futons = map.futons.removePoint(1)))
        assertEquals(listOf(legacy.bandits.last()), removed.bandits)
        assertEquals(legacy.oni + legacy.bandits.last(), removed.oni)
        assertTrue(after.futons.isEmpty())
        val (cleared, _) = reload(removed.copy(bandits = removed.bandits.removePoint(null),
            oni = removed.oni.removePoint(null)), after)
        assertEquals(SpawnPoints(radius = 22.0), cleared)
    }
}
