package jp.contest.winter.setup

import jp.contest.winter.api.BoundingBox3i
import jp.contest.winter.api.PdcKeys
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.entity.Display
import org.bukkit.entity.Player
import org.bukkit.entity.TextDisplay
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import java.util.UUID
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val previewKey = NamespacedKey(PdcKeys.NAMESPACE, "winter_setup_preview")

internal fun TextDisplay.markPreview(owner: UUID) {
    isPersistent = false
    persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, "setup_preview")
    persistentDataContainer.set(previewKey, PersistentDataType.STRING, owner.toString())
}

class SpawnVisualizer(
    private val plugin: JavaPlugin,
    private val manager: MapConfigManager,
    private val available: () -> Boolean
) {
    private class Preview(val world: UUID, var remaining: Int) {
        var placement: jp.contest.winter.world.StagePlacement? = null
        val labels = mutableMapOf<Pair<PointKind, Int>, TextDisplay>()
        fun clear() {
            labels.values.forEach { it.remove() }
            labels.clear()
        }
    }

    private val previews = mutableMapOf<UUID, Preview>()
    fun enabled(player: Player) = player.uniqueId in previews

    fun stop(id: UUID) {
        previews.remove(id)?.clear()
    }

    fun stopAll() {
        previews.values.forEach { it.clear() }
        previews.clear()
    }

    fun toggle(player: Player, mode: String = "toggle") {
        val enable = mode == "on" || (mode == "toggle" && !enabled(player))
        stop(player.uniqueId)
        if (enable && !available()) {
            player.sendMessage(Component.text("試合中は可視化できません。", NamedTextColor.RED))
            return
        }
        if (enable) start(player, 360)
        player.sendMessage(Component.text(if (enable) "スポーン地点の可視化 ON（3分間）" else "スポーン地点の可視化 OFF"))
    }

    fun start(player: Player, steps: Int) {
        if (!available() || enabled(player)) return
        val preview = Preview(player.world.uid, steps)
        previews[player.uniqueId] = preview
        render(player, preview)
    }

    fun refresh() {
        previews.forEach { (id, preview) ->
            preview.clear()
            Bukkit.getPlayer(id)?.takeIf { it.world.uid == preview.world }?.let { render(it, preview) }
        }
    }

    // ワンドと共通の10tick周期。未ロードのチャンクを強制ロードしない。
    fun tick() {
        previews.entries.removeIf { (id, preview) ->
            val player = Bukkit.getPlayer(id)
            if (--preview.remaining <= 0 || player == null || player.world.uid != preview.world ||
                !available() || !(player.isOp || player.hasPermission("winter.admin"))) {
                preview.clear()
                true
            } else {
                render(player, preview)
                false
            }
        }
    }

    private fun render(player: Player, preview: Preview) {
        val world = player.world
        val placement = manager.at(player.location)
        if (preview.placement != placement) preview.clear()
        preview.placement = placement
        preview.labels.values.removeIf { !it.isValid }
        renderRegionOutline(player, placement.shift(manager.hearthRegion.toBoundingBox3i()), Color.ORANGE, 0.5)
        manager.caveArea?.takeIf { area ->
            area.appliesTo(world.uid) && manager.cave?.let { placement.caveKey(world.uid) in it.placements } != false
        }?.let { area ->
            renderRegionOutline(player, placement.shift(area.bounds), Color.AQUA, 1.5)
            listOfNotNull(area.entrance, area.core).forEach {
                player.spawnParticle(Particle.END_ROD, placement.shift(it).toLocation(world), 5, 0.2, 0.5, 0.2, 0.0)
            }
        }
        for (kind in PointKind.entries.filter { it != PointKind.FUTON }) {
            manager.points(kind).forEachIndexed { index, point ->
                val loc = placement.shift(point).toLocation(world)
                if (!world.isChunkLoaded(loc.blockX shr 4, loc.blockZ shr 4)) return@forEachIndexed
                val reason = if (kind.isEnemySpawn) {
                    manager.spawnExclusion(kind, point, world)
                } else null
                val waypoint = kind == PointKind.ENEMY_WAYPOINT
                val bandit = kind == PointKind.BANDIT
                val key = kind to index
                if (key !in preview.labels) {
                    val color = when {
                        waypoint -> NamedTextColor.AQUA
                        kind == PointKind.BEAR -> NamedTextColor.GREEN
                        bandit -> NamedTextColor.GOLD
                        else -> NamedTextColor.LIGHT_PURPLE
                    }
                    var text = Component.text("[${kind.label} #${index + 1}] ${placement.shift(point).coordinates()}", color)
                    if (reason != null) text = text.append(Component.text("\n⚠ $reason（スポーン除外）", NamedTextColor.RED))
                    preview.labels[key] = world.spawn(loc.clone().add(0.0, if (bandit) 4.6 else 5.2, 0.0), TextDisplay::class.java) {
                        it.markPreview(player.uniqueId)
                        it.isVisibleByDefault = false
                        it.billboard = Display.Billboard.VERTICAL
                        it.backgroundColor = Color.fromARGB(0, 0, 0, 0)
                        it.viewRange = 3f
                        it.isSeeThrough = true
                        it.text(text)
                    }.also { player.showEntity(plugin, it) }
                }
                if (loc.distanceSquared(player.location) > 128.0 * 128.0) return@forEachIndexed
                val color = when {
                    reason != null -> if (preview.remaining % 2 == 0) Color.RED else Color.BLACK
                    waypoint -> Color.AQUA
                    kind == PointKind.BEAR -> Color.LIME
                    bandit -> Color.ORANGE
                    else -> Color.PURPLE
                }
                val dust = Particle.DustOptions(color, 1.4f)
                fun dot(x: Double, y: Double, z: Double) {
                    player.spawnParticle(Particle.DUST, loc.x + x, loc.y + y, loc.z + z, 1, 0.0, 0.0, 0.0, 0.0, dust)
                }
                repeat(16) { i ->
                    val angle = i * PI / 8
                    dot(0.8 * cos(angle), 0.1, 0.8 * sin(angle))
                    dot(0.0, 0.1 + i * 0.28, 0.0)
                }
                if (kind == PointKind.SHRINE) {
                    val front = loc.clone().apply { pitch = 0f }.direction
                    repeat(6) { i -> dot(front.x * (i + 1) / 5, 0.92, front.z * (i + 1) / 5) }
                }
                if (reason != null) player.spawnParticle(Particle.LARGE_SMOKE, loc, 8, 0.3, 0.7, 0.3, 0.02)
            }
        }
    }

    private fun renderRegionOutline(player: Player, region: BoundingBox3i, color: Color, step: Double) {
        val world = player.world
        val location = player.location
        val minX = region.minX.toDouble()
        val minY = region.minY.toDouble()
        val minZ = region.minZ.toDouble()
        val maxX = region.maxX + 1.0
        val maxY = region.maxY + 1.0
        val maxZ = region.maxZ + 1.0
        val dust = Particle.DustOptions(color, 1.3f)
        fun edgeDot(x: Double, y: Double, z: Double) {
            if (world.isChunkLoaded(kotlin.math.floor(x).toInt() shr 4, kotlin.math.floor(z).toInt() shr 4) &&
                location.distanceSquared(org.bukkit.Location(world, x, y, z)) <= 128.0 * 128.0) {
                player.spawnParticle(Particle.DUST, x, y, z, 1, 0.0, 0.0, 0.0, 0.0, dust)
            }
        }
        var x = minX
        while (x <= maxX + 1.0e-6) {
            edgeDot(x, minY, minZ)
            edgeDot(x, minY, maxZ)
            edgeDot(x, maxY, minZ)
            edgeDot(x, maxY, maxZ)
            x += step
        }
        var z = minZ
        while (z <= maxZ + 1.0e-6) {
            edgeDot(minX, minY, z)
            edgeDot(maxX, minY, z)
            edgeDot(minX, maxY, z)
            edgeDot(maxX, maxY, z)
            z += step
        }
        var y = minY
        while (y <= maxY + 1.0e-6) {
            edgeDot(minX, y, minZ)
            edgeDot(maxX, y, minZ)
            edgeDot(minX, y, maxZ)
            edgeDot(maxX, y, maxZ)
            y += step
        }
    }
}
