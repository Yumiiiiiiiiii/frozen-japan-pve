package jp.contest.winter.setup

import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.EnemyType
import jp.contest.winter.api.MapAnchorsConfig
import jp.contest.winter.api.ZoneId
import jp.contest.winter.world.HearthRegion
import org.bukkit.configuration.file.YamlConfiguration
import kotlin.math.floor
import kotlin.random.Random

enum class PointKind(val key: String, val label: String) {
    NABE("nabe", "大鍋"), MOCHI_USU("mochi_usu", "餅つき臼"),
    BANDIT("bandit_spawn", "野盗"), ONI("oni_spawn", "雪鬼"), FUTON("futon", "布団"),
    BEAR("bear_spawn", "冬熊"),
    ENEMY_WAYPOINT("enemy_waypoint", "敵の中継地点"), SHRINE("shrine_box", "賽銭箱");

    val isEnemySpawn get() = this == BANDIT || this == ONI || this == BEAR
}

fun AnchorPoint.centered() = copy(x = floor(x) + 0.5, z = floor(z) + 0.5)
fun AnchorPoint.coordinates() = "($x, $y, $z)"

data class SpawnPoints(
    val bandits: List<AnchorPoint> = emptyList(),
    val oni: List<AnchorPoint> = emptyList(),
    val radius: Double = 16.0,
    val waypoints: List<AnchorPoint> = emptyList(),
    val bears: List<AnchorPoint> = emptyList()
) {
    fun points(
        kind: PointKind,
        map: MapAnchorsConfig,
        mochiUsus: List<AnchorPoint> = emptyList(),
        shrineBoxes: List<AnchorPoint> = emptyList()
    ) = when (kind) {
        PointKind.BANDIT -> bandits
        PointKind.ONI -> oni
        PointKind.BEAR -> bears
        PointKind.ENEMY_WAYPOINT -> waypoints
        PointKind.NABE -> map.nabePots.map { it.point }
        PointKind.MOCHI_USU -> mochiUsus
        PointKind.SHRINE -> shrineBoxes
        PointKind.FUTON -> map.futons.map { it.point }
    }

    fun exclusion(
        point: AnchorPoint,
        map: MapAnchorsConfig,
        hearthRegion: HearthRegion = HearthRegion.defaultFromCenter(map.hearth),
        bear: Boolean = false
    ): String? {
        val pos = point.toBlockPos()
        fun inside(zone: ZoneId) = map.zones[zone]?.contains(pos.x, pos.y, pos.z) == true
        val horizDistToHearthSurface = hearthRegion.horizontalDistanceToSurface(point.x, point.z)
        return when {
            inside(ZoneId.BASE_TOWN) || horizDistToHearthSurface <= radius -> "拠点内NG"
            bear && inside(ZoneId.CAVE) -> "洞窟内NG"
            bear && !inside(ZoneId.MOUNTAIN) -> "裏山のみ"
            !bear && inside(ZoneId.MOUNTAIN) -> "山側NG"
            else -> null
        }
    }

    fun valid(
        type: EnemyType,
        map: MapAnchorsConfig,
        hearthRegion: HearthRegion = HearthRegion.defaultFromCenter(map.hearth)
    ): List<AnchorPoint> {
        fun allowed(points: List<AnchorPoint>) = points.filter { exclusion(it, map, hearthRegion, type == EnemyType.WINTER_BEAR) == null }
        return when (type) {
            EnemyType.WINTER_BEAR -> allowed(bears)
            EnemyType.BANDIT -> allowed(bandits)
            EnemyType.SNOW_ONI -> allowed(oni)
            EnemyType.ONI_MINION -> allowed(bandits).ifEmpty { allowed(oni) }
        }
    }

    fun warnings(
        map: MapAnchorsConfig,
        hearthRegion: HearthRegion = HearthRegion.defaultFromCenter(map.hearth)
    ) = buildList {
        for (kind in PointKind.entries.filter { it.isEnemySpawn }) {
            val list = points(kind, map)
            if (kind == PointKind.BEAR && list.isEmpty()) continue
            val excluded = list.mapIndexedNotNull { i, p ->
                exclusion(p, map, hearthRegion, kind == PointKind.BEAR)?.let { "#${i + 1} ${p.coordinates()} $it" }
            }
            if (excluded.isNotEmpty()) add("${kind.label}スポーン除外 ${excluded.joinToString()} /winter setup list ${kind.key}")
            if (excluded.size == list.size) add("${kind.label}の有効地点がありません。/winter setup add ${kind.key}")
        }
    }

    fun replace(kind: PointKind, points: List<AnchorPoint>): SpawnPoints {
        val normalized = points.map { it.centered() }.distinctBy { Triple(it.x, it.y, it.z) }
        return when (kind) {
            PointKind.BANDIT -> copy(bandits = normalized)
            PointKind.BEAR -> copy(bears = normalized)
            PointKind.ONI -> copy(oni = normalized)
            PointKind.ENEMY_WAYPOINT -> copy(waypoints = normalized)
            PointKind.NABE, PointKind.MOCHI_USU, PointKind.FUTON, PointKind.SHRINE -> error("設備として保存します")
        }
    }

    fun save(yaml: YamlConfiguration) {
        val path = "enemy-spawns"
        yaml.set("enemy-waypoints", waypoints.map(MapConfigCodec::anchorToMap))
        yaml.set("$path.safe-radius", radius)
        yaml.set("$path.bandit_spawn", bandits.map(MapConfigCodec::anchorToMap))
        yaml.set("$path.bear_spawn", bears.map(MapConfigCodec::anchorToMap))
        yaml.set("$path.oni_spawn", oni.map(MapConfigCodec::anchorToMap))
        for (old in listOf("city-bandits", "raid-bandits", "snow-oni-boss", "oni-minions")) {
            yaml.set("$path.$old", null)
        }
    }

    companion object {
        fun read(yaml: YamlConfiguration, warn: (String) -> Unit = {}): SpawnPoints {
            val section = yaml.getConfigurationSection("enemy-spawns") ?: YamlConfiguration()
            fun parse(row: Map<*, *>): AnchorPoint? {
                fun number(key: String) = (row[key] as? Number)?.toDouble()?.takeIf { it.isFinite() }
                return AnchorPoint(number("x") ?: return null, number("y") ?: return null,
                    number("z") ?: return null, number("yaw")?.toFloat() ?: 0f, number("pitch")?.toFloat() ?: 0f)
            }
            fun list(key: String) = section.getMapList(key).mapNotNull(::parse)
            val raw = section.get("bear_spawn")
            if (raw != null && raw !is List<*>) warn("enemy-spawns.bear_spawn は座標のリストで指定してください")
            val bears = (raw as? List<*>).orEmpty().mapIndexedNotNull { index, row ->
                val point = if (row !is Map<*, *>) null else parse(row)?.takeIf {
                    it.x in -3.0e7..3.0e7 && it.z in -3.0e7..3.0e7 && it.y in -2048.0..2048.0 &&
                        it.yaw.isFinite() && it.pitch in -90f..90f &&
                        listOf("yaw", "pitch").all { key -> key !in row || row[key] is Number }
                }
                if (point == null) warn("enemy-spawns.bear_spawn の ${index + 1} 件目は座標が不正なため除外しました")
                point
            }
            val bandits = if (section.contains("bandit_spawn")) list("bandit_spawn")
                else list("city-bandits") + list("raid-bandits")
            val oni = if (section.contains("oni_spawn")) list("oni_spawn")
                else listOfNotNull(section.getConfigurationSection("snow-oni-boss")?.getValues(false)?.let(::parse))
            val radius = section.getDouble("safe-radius", 16.0).takeIf { it.isFinite() && it >= 0 } ?: 16.0
            return SpawnPoints(radius = radius).replace(PointKind.BANDIT, bandits).replace(PointKind.ONI, oni)
                .replace(PointKind.BEAR, bears)
                .replace(PointKind.ENEMY_WAYPOINT, yaml.getMapList("enemy-waypoints").mapNotNull(::parse))
        }
    }
}

fun List<AnchorPoint>.drawSpawn(random: Random = Random.Default) = randomOrNull(random)

fun <T> List<T>.removePoint(index: Int?): List<T> {
    if (index == null) return emptyList()
    require(index in 1..size)
    return filterIndexed { i, _ -> i != index - 1 }
}
