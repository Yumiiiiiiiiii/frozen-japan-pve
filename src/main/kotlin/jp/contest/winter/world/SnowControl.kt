package jp.contest.winter.world

import jp.contest.winter.setup.MapConfigManager
import org.bukkit.HeightMap
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Snowable
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.world.ChunkLoadEvent
import java.util.UUID

internal class SnowControl(
    private val config: MapConfigManager,
    private val rollback: WorldBlockRollbackService,
    private val activeWorld: () -> World?
) : Listener {
    private val anchors get() = config.runtime.mapAnchors
    private val pending = linkedSetOf<Pair<Int, Int>>()
    private var scanning: UUID? = null

    fun denied(block: Block): Boolean {
        // 試合前・終了後にもマップ上で雪が積もるのを防ぐ。他のワールドには介入しない。
        if (!rollback.tracks(block) && block.world.name !in anchors.worlds.values && block.world != activeWorld()) {
            return false
        }
        val local = if (rollback.active) config.base(block.location) ?: return false else config.local(block.location)
        return WorldBlockRules.snowFreeColumn(config.currentConfig.mapAnchors.zones, local.blockX, local.blockZ) ||
            WorldBlockRules.iceBelow(block.getRelative(BlockFace.DOWN).type)
    }

    fun reset() {
        pending.clear()
        scanning = null
    }

    private fun enqueue(x: Int, z: Int) {
        if (WorldBlockRules.snowFreeChunk(anchors.zones, x, z)) pending.add(x to z)
    }

    @EventHandler
    fun onLoad(event: ChunkLoadEvent) {
        if (event.world.uid == scanning) enqueue(event.chunk.x, event.chunk.z)
    }

    /** 既存の10tickループで読み込み済みチャンクだけを処理する。 */
    fun tick() {
        val world = activeWorld() ?: return
        if (!rollback.tracks(world.uid)) return
        if (scanning != world.uid) {
            reset()
            scanning = world.uid
            world.loadedChunks.forEach { enqueue(it.x, it.z) }
        }
        val deadline = System.nanoTime() + 3_000_000L
        repeat(8) {
            val chunk = pending.firstOrNull() ?: return
            pending.remove(chunk)
            val (cx, cz) = chunk
            if (world.isChunkLoaded(cx, cz)) clearSurface(world, cx shl 4, cz shl 4)
            if (System.nanoTime() >= deadline) return
        }
    }

    private fun clearSurface(world: World, startX: Int, startZ: Int) {
        val snow = mutableListOf<Block>()
        val ground = mutableMapOf<Block, Snowable>()
        val zones = anchors.zones
        for (x in startX..startX + 15) for (z in startZ..startZ + 15) {
            if (!WorldBlockRules.snowFreeColumn(zones, x, z)) continue
            val y = world.getHighestBlockYAt(x, z, HeightMap.WORLD_SURFACE)
            if (y <= world.minHeight) continue
            val top = world.getBlockAt(x, y, z)
            if (top.type != Material.SNOW || WorldBlock(top) in rollback.playerPlacedBlocks) continue
            snow.add(top)
            val below = top.getRelative(BlockFace.DOWN)
            val data = below.blockData as? Snowable ?: continue
            if (data.isSnowy) ground[below] = data
        }
        if (snow.isEmpty()) return
        rollback.recordSnowSurface(snow + ground.keys)
        snow.forEach { it.setType(Material.AIR, false) }
        ground.forEach { (block, data) ->
            data.isSnowy = false
            block.setBlockData(data, false)
        }
    }
}
