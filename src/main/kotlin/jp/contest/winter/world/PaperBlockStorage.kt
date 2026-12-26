package jp.contest.winter.world

import org.bukkit.Bukkit
import org.bukkit.block.BlockState
import org.bukkit.block.TileState
import org.bukkit.block.structure.Mirror
import org.bukkit.block.structure.StructureRotation
import org.bukkit.util.BlockVector
import java.io.ByteArrayOutputStream
import java.util.Random
import java.util.UUID

internal interface BlockStorage {
    fun loaded(id: UUID): Boolean
    fun prepareChunks(keys: Collection<WorldBlock>) {}
    fun ready(key: WorldBlock): Boolean = true
    fun releaseChunks() {}
    fun restore(key: WorldBlock, snapshot: BlockSnapshot)
}

/** ワールドへのアクセスは復旧中もすべてサーバーのメインスレッドに限定する。 */
internal class PaperBlockStorage(private val plugin: org.bukkit.plugin.Plugin? = null) : BlockStorage {
    companion object {
        fun capture(state: BlockState): BlockSnapshot {
            val data = state.blockData.asString
            // 設置イベントの置換前状態には、すでに新しいブロックがある座標を使わない。
            if (state !is TileState || state.block.type != state.type) return BlockSnapshot(data)
            val manager = Bukkit.getStructureManager()
            val structure = manager.createStructure()
            structure.fill(state.location, BlockVector(1, 1, 1), false)
            val bytes = ByteArrayOutputStream()
            manager.saveStructure(bytes, structure)
            return BlockSnapshot(data, bytes.toByteArray())
        }
    }

    private data class ChunkRef(val worldId: UUID, val x: Int, val z: Int)

    private val loadingChunks = mutableMapOf<ChunkRef, java.util.concurrent.CompletableFuture<org.bukkit.Chunk>>()
    private val pinnedChunks = mutableSetOf<ChunkRef>()

    /** 復元対象の全チャンクをチケットでピン留めし、未ロード分を並列で非同期プリロードする。 */
    override fun prepareChunks(keys: Collection<WorldBlock>) {
        val unique = keys.mapTo(linkedSetOf()) { ChunkRef(it.world, it.pos.x shr 4, it.pos.z shr 4) }
        for (ref in unique) {
            val world = Bukkit.getWorld(ref.worldId) ?: continue
            if (plugin != null && pinnedChunks.add(ref)) {
                world.addPluginChunkTicket(ref.x, ref.z, plugin)
            }
            if (!world.isChunkLoaded(ref.x, ref.z) && ref !in loadingChunks) {
                loadingChunks[ref] = world.getChunkAtAsync(ref.x, ref.z, true)
            }
        }
    }

    // 復旧のカーソルは対象チャンクの非同期ロード完了まで進めない。
    override fun ready(key: WorldBlock): Boolean {
        val world = world(key.world)
        val ref = ChunkRef(key.world, key.pos.x shr 4, key.pos.z shr 4)
        loadingChunks[ref]?.let { pending ->
            if (!pending.isDone) return false
            loadingChunks.remove(ref)
            pending.join()
        }
        if (world.isChunkLoaded(ref.x, ref.z)) return true
        if (plugin != null && pinnedChunks.add(ref)) {
            world.addPluginChunkTicket(ref.x, ref.z, plugin)
        }
        loadingChunks[ref] = world.getChunkAtAsync(ref.x, ref.z, true)
        return false
    }

    override fun releaseChunks() {
        loadingChunks.clear()
        val p = plugin ?: run {
            pinnedChunks.clear()
            return
        }
        for (ref in pinnedChunks) {
            Bukkit.getWorld(ref.worldId)?.removePluginChunkTicket(ref.x, ref.z, p)
        }
        pinnedChunks.clear()
    }

    override fun loaded(id: UUID) = Bukkit.getWorld(id) != null

    private fun world(id: UUID) = checkNotNull(Bukkit.getWorld(id)) { "対象ワールドが未ロードです $id" }

    override fun restore(key: WorldBlock, snapshot: BlockSnapshot) {
        val world = world(key.world)
        val pos = key.pos
        check(pos.y in world.minHeight until world.maxHeight) { "復元先が高さの範囲外です $key" }
        val block = world.getBlockAt(pos.x, pos.y, pos.z)
        val data = Bukkit.createBlockData(snapshot.data)
        if (snapshot.tile.isNotEmpty()) {
            val structure = Bukkit.getStructureManager().loadStructure(snapshot.tile.inputStream())
            structure.place(block.location, false, StructureRotation.NONE, Mirror.NONE, 0, 1f, Random(0))
        }
        if (block.blockData != data) block.setBlockData(data, false)
        check(block.blockData == data) { "ブロックの復元に失敗しました $key" }
    }
}
