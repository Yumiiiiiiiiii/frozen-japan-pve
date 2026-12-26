package jp.contest.winter.combat

import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.HudService
import jp.contest.winter.api.HudToast
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.api.ToastPriority
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player

internal class BearSpawner(
    private val tuning: () -> BearTuning,
    private val hud: HudService,
    private val eligible: (Player) -> Boolean,
    private val territory: (Location) -> Boolean,
    private val spawn: (Location) -> LivingEntity?
) {
    private var session: String? = null
    private var rules = BearSpawnRules()

    fun start(id: String) {
        if (session != id) rules = BearSpawnRules()
        session = id
    }

    fun killed(now: Long) = rules.killed(now, tuning())

    fun check(
        world: World, stage: SeasonStage, elapsed: Long, now: Long, bears: List<LivingEntity>,
        points: () -> List<AnchorPoint>
    ) {
        val config = tuning()
        if (!rules.check(config, stage, elapsed, now, bears.size)) return
        val locations = points()
        if (locations.isEmpty()) return
        val players = world.players
        val mountain = players.filter { territory(it.location) }
        val defenders = mountain.filter(eligible)
        if (defenders.isEmpty()) return
        for (point in locations.shuffled()) {
            val loc = point.toLocation(world)
            if (!rules.inRange(config, players.minOf { it.location.distance(loc) },
                    defenders.minOf { it.location.distance(loc) })) continue
            if (bears.any { it.location.distanceSquared(loc) < 9.0 } || !clear(loc)) continue
            if (spawn(loc) == null) continue
            hud.pushToast(HudToast(Component.text("裏山から低いうなり声が聞こえる… 冬熊だ！", NamedTextColor.GOLD),
                ToastPriority.EVENT), mountain)
            mountain.forEach { it.playSound(it.location, Sound.ENTITY_POLAR_BEAR_WARNING, 0.45f, 0.55f) }
            return
        }
    }

    fun near(origin: Location): LivingEntity? {
        if (!origin.isWorldLoaded) return null
        val world = origin.world ?: return null
        val offsets = (-10..10).flatMap { x -> (-10..10).map { z -> x to z } }
            .filter { (x, z) -> x * x + z * z in 36..100 }.shuffled()
        for ((dx, dz) in offsets) {
            for (dy in listOf(0, 1, -1, 2, -2, 3, -3, 4, -4)) {
                val loc = Location(world, origin.blockX + dx + 0.5, origin.blockY + dy.toDouble(), origin.blockZ + dz + 0.5)
                if (!territory(loc) || !clear(loc) || world.getNearbyLivingEntities(loc, 1.6).isNotEmpty()) continue
                val bear = spawn(loc)
                if (bear != null) return bear
            }
        }
        return null
    }

    /** 成体の幅は1ブロックを超える。未読込チャンクや段差に埋まる地点は使わない。 */
    private fun clear(loc: Location): Boolean {
        val world = loc.world ?: return false
        val y = loc.blockY
        if (y <= world.minHeight || y + 2 >= world.maxHeight || !world.worldBorder.isInside(loc)) return false
        for (x in loc.blockX - 1..loc.blockX + 1) for (z in loc.blockZ - 1..loc.blockZ + 1) {
            if (!world.isChunkLoaded(x shr 4, z shr 4)) return false
            for (dy in 0..2) {
                val block = world.getBlockAt(x, y + dy, z)
                if (!block.isPassable || block.isLiquid || block.type in hazards) return false
            }
        }
        val floor = world.getBlockAt(loc.blockX, y - 1, loc.blockZ)
        return floor.isSolid && !floor.isPassable && floor.type !in hazards
    }

    private val hazards = setOf(Material.POWDER_SNOW, Material.MAGMA_BLOCK, Material.FIRE,
        Material.SOUL_FIRE, Material.CAMPFIRE, Material.SOUL_CAMPFIRE, Material.CACTUS, Material.SWEET_BERRY_BUSH)
}
