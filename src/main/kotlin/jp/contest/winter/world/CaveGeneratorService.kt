package jp.contest.winter.world

import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.BlockPos
import jp.contest.winter.api.BoundingBox3i
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.api.ZoneId
import jp.contest.winter.setup.MapConfigManager
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.TileState
import org.bukkit.block.data.BlockData
import org.bukkit.entity.Player
import org.bukkit.command.CommandSender
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.logging.Level
import kotlin.random.Random

class CaveGeneratorService(
    private val plugin: JavaPlugin,
    private val manager: MapConfigManager,
    private val stages: MapStageServiceImpl,
    private val tickets: ChunkTicketRegistry,
    private val available: () -> Boolean
) {
    private companion object {
        const val BLOCKS_PER_TICK = 300
        const val TICKET_OWNER = "setup-cave"
        val protectedZones = listOf(ZoneId.BASE_TOWN, ZoneId.BRIDGE_RIVER, ZoneId.CITY)
    }

    private class Rejected(message: String) : RuntimeException(message)
    private fun undoStore(p: StagePlacement): CaveUndoStore {
        val dir = plugin.dataFolder.toPath().resolve("cave-undo")
        return CaveUndoStore(if (p.shifted) dir.resolve("${p.offsetX}_${p.offsetY}_${p.offsetZ}") else dir)
    }
    private var task: BukkitTask? = null
    private val heldChunks = mutableSetOf<String>()
    val busy get() = task != null

    fun generate(player: Player, length: Int = 60, seed: Long = Random.nextLong(), force: Boolean = false): Int {
        val placement = manager.at(player.location)
        val location = manager.local(player.location)
        val origin = AnchorPoint(location.x, location.y, location.z, location.yaw)
        val parameters = CaveParameters(origin, length.coerceIn(35, 90), seed)
        val world = player.world
        return start(player) { notify ->
            notify("洞窟生成を準備します（長さ ${parameters.length}、シード $seed）。")
            val plan = await(background { CaveTerrainPlanner.plan(parameters) })
            generateIn(world, plan, placement, notify, force)
        }
    }

    fun listCaves(sender: CommandSender): Int {
        val caves = manager.caves
        sender.sendMessage(Component.text("生成済みの洞窟（${caves.size}件）", NamedTextColor.GOLD))
        caves.forEachIndexed { index, cave ->
            val (origin, length, seed) = cave.parameters
            val pos = origin.toBlockPos()
            sender.sendMessage(Component.text("#${index + 1} 基準入口 (${pos.x}, ${pos.y}, ${pos.z})  長さ $length  シード $seed", NamedTextColor.AQUA))
            for (key in cave.placements) {
                val parts = key.split(':')
                val world = runCatching { Bukkit.getWorld(java.util.UUID.fromString(parts.first())) }.getOrNull()
                val offsets = parts.drop(1).mapNotNull { it.toIntOrNull() }
                if (world == null || offsets.size != 3) {
                    sender.sendMessage(Component.text("  未ロードまたは配置不明 $key", NamedTextColor.YELLOW))
                    continue
                }
                val point = StagePlacement(world.name, offsets[0], offsets[1], offsets[2]).shift(pos)
                val names = SeasonStage.entries.filter {
                    stages.getDedicatedWorld(it) == world && manager.mapper[it].caveKey(world.uid) == key
                }.joinToString("・") { it.displayName }.ifEmpty { "現在のステージ配置外" }
                sender.sendMessage(Component.text("  $names  ${world.name} (${point.x}, ${point.y}, ${point.z})"))
            }
        }
        return 1
    }

    fun sync(player: Player, force: Boolean = false): Int = start(player) { notify ->
        // 同じ入口の別シードが旧配置に残る場合は最新の生成計画を優先する。
        val caves = manager.caves.asReversed().distinctBy { it.parameters.origin.toBlockPos() }.asReversed()
        if (caves.isEmpty()) throw Rejected("同期する洞窟が登録されていません。")
        val targets = SeasonStage.entries.map { stage ->
            val world = stages.getDedicatedWorld(stage) ?: throw Rejected("${stage.displayName}の登録ワールドが未ロードです。")
            world to manager.mapper[stage]
        }.distinctBy { (world, p) -> p.caveKey(world.uid) }
        var count = 0
        for (cave in caves) {
            val remaining = targets.filterNot { (world, p) -> p.caveKey(world.uid) in cave.placements }
            if (remaining.isEmpty()) continue
            val plan = await(background { CaveTerrainPlanner.plan(cave.parameters) })
            for ((world, p) in remaining) validate(world, p.shift(plan.bounds))
            for ((world, p) in remaining) {
                generateIn(world, plan, p, notify, force)
                count++
            }
        }
        notify("洞窟同期完了（洞窟 ${caves.size}件、対象 ${targets.size}配置、今回 $count 件生成）。")
    }

    fun undo(player: Player): Int {
        val placement = manager.at(player.location)
        val undo = undoStore(placement)
        val world = player.world
        return start(player) { notify ->
            val worldId = world.uid
            val snapshot = await(background { undo.read(worldId) })
                ?: throw Rejected("${world.name} に復元用の洞窟スナップショットがありません。")
            val bounds = snapshot.bounds
            validate(world, bounds)
            loadChunks(world, snapshot.blocks.keys, generate = false)
            // 生成後に置かれたチェスト等も、内容を失わないよう全件確認する。
            visit(world, bounds, snapshot.blocks.keys) { pos -> checkTile(world, pos) }
            val data = parseData(snapshot.blocks.values)
            val storage = PaperBlockStorage()
            visit(world, bounds, snapshot.blocks.entries) { (pos, value) ->
                val block = checkTile(world, pos)
                val tile = snapshot.tiles[pos]
                if (tile != null) storage.restore(WorldBlock(worldId, pos), BlockSnapshot(value, tile))
                else setBlock(block, data.getValue(value))
            }
            manager.removeCaveWorld(snapshot.parameters, world.uid, placement.caveKey(world.uid))
            await(background { undo.remove(worldId) })
            notify("洞窟 Undo 完了（${world.name}、${snapshot.blocks.size} ブロック）。")
        }
    }

    fun close() {
        task?.cancel()
        task = null
        releaseChunks()
    }

    private fun start(player: Player, work: suspend SequenceScope<Unit>.((String) -> Unit) -> Unit): Int {
        fun notify(message: String, color: NamedTextColor) = player.sendMessage(Component.text(message, color))
        if (!available() || busy) {
            notify(if (busy) "別の洞窟処理が進行中です。" else "洞窟操作はブロック復旧済みのロビーで実行してください。", NamedTextColor.RED)
            return 0
        }
        val steps = sequence { work { notify(it, NamedTextColor.GREEN) } }.iterator()
        task = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            try {
                if (steps.hasNext()) steps.next() else close()
            } catch (exception: Exception) {
                val cause = (exception as? CompletionException)?.cause ?: exception
                if (cause is Rejected) {
                    notify(cause.message.orEmpty(), NamedTextColor.RED)
                } else {
                    plugin.logger.log(Level.WARNING, "洞窟処理を中断しました。保存済みの Undo データは保持します。", cause)
                    notify("洞窟処理を中断しました。詳細はサーバーログを確認してください。", NamedTextColor.RED)
                }
                close()
            }
        }, 1L, 1L)
        return 1
    }

    private suspend fun SequenceScope<Unit>.generateIn(
        world: World, base: CaveGenerationPlan, placement: StagePlacement, notify: (String) -> Unit, force: Boolean = false
    ) {
        val undo = undoStore(placement)
        val plan = await(background { base.placed(placement) })
        validate(world, plan.bounds)
        val worldId = world.uid
        val data = parseData(plan.blocks.values)
        val previous = await(background { undo.read(worldId) })
        loadChunks(world, plan.blocks.keys, generate = true)
        val original = LinkedHashMap<BlockPos, String>(plan.blocks.size)
        val tiles = mutableMapOf<BlockPos, ByteArray>()
        visit(world, plan.bounds, plan.blocks.keys) { pos ->
            val block = checkTile(world, pos, force)
            original[pos] = block.blockData.asString
            if (force && block.state is TileState) {
                val bytes = PaperBlockStorage.capture(block.state).tile
                check(bytes.isNotEmpty()) { "内容の退避に失敗しました $pos" }
                tiles[pos] = bytes
            }
        }
        // 同一計画の再試行では以前の退避内容を維持し、新しく置かれた容器だけ更新する。
        await(background {
            val prior = previous?.takeIf { it.parameters == plan.parameters && it.blocks.keys == original.keys }
            if (prior == null) undo.write(worldId, CaveUndoSnapshot(plan.parameters, original, tiles))
            else if (tiles.isNotEmpty()) undo.write(worldId, prior.copy(
                blocks = prior.blocks + original.filterKeys { it in tiles }, tiles = prior.tiles + tiles))
        })
        if (tiles.isNotEmpty()) notify("強制上書きのため、内容を持つブロックを ${tiles.size} 件 Undo に退避しました。")
        visit(world, plan.bounds, plan.blocks.entries) { (pos, value) ->
            val block = checkTile(world, pos, force && pos in tiles)
            val saved = tiles[pos]
            if (saved != null && !saved.contentEquals(PaperBlockStorage.capture(block.state).tile)) {
                throw Rejected("退避後に $pos の内容が変更されたため、上書きを中断しました。")
            }
            setBlock(block, data.getValue(value))
        }
        manager.registerCave(base, world.uid, placement.caveKey(world.uid))
        releaseChunks()
        notify("洞窟生成完了（${world.name}、${plan.blocks.size} ブロック、シード ${plan.parameters.seed}）。")
    }

    private fun checkTile(world: World, pos: BlockPos, force: Boolean = false): Block {
        val block = world.getBlockAt(pos.x, pos.y, pos.z)
        if (!force && block.state is TileState) {
            throw Rejected("${world.name} の (${pos.x}, ${pos.y}, ${pos.z}) に内容を持つブロックがあるため中止しました。生成時のみ末尾の force で上書きできます。")
        }
        return block
    }

    private fun setBlock(block: Block, data: BlockData) {
        if (block.blockData != data) block.setBlockData(data, false)
    }

    private fun parseData(values: Collection<String>) = values.toSet().associateWith { value ->
        Bukkit.createBlockData(if (':' in value.substringBefore('[')) value else "minecraft:$value")
    }

    private fun validate(world: World, bounds: BoundingBox3i) {
        if (Bukkit.getWorld(world.uid) !== world) throw Rejected("${world.name} が未ロードです。")
        if (bounds.minY < world.minHeight || bounds.maxY >= world.maxHeight) {
            throw Rejected("${world.name} の高さ制限と生成・復元範囲が重なります。")
        }
        val zones = manager.currentConfig.mapAnchors.zones
        val regions = protectedZones.associate { zone ->
            zone.name to (zones[zone] ?: throw Rejected("保護領域 ${zone.name} を登録してください。"))
        } + ("HearthRegion" to manager.hearthRegion.toBoundingBox3i())
        val placements = SeasonStage.entries.map { manager.mapper[it] }.filter { it.worldName == world.name }
        val conflict = placements.ifEmpty { listOf(StagePlacement(world.name)) }.firstNotNullOfOrNull { p ->
            bounds.protectionConflict(regions.mapValues { p.shift(it.value) })
        }
        if (conflict != null) throw Rejected("洞窟の範囲が保護領域 $conflict と重なります。")
    }

    private suspend fun SequenceScope<Unit>.loadChunks(world: World, positions: Set<BlockPos>, generate: Boolean) {
        for ((x, z) in positions.mapTo(linkedSetOf()) { (it.x shr 4) to (it.z shr 4) }) {
            val chunk = await(world.getChunkAtAsync(x, z, generate))
            if (chunk == null || !world.isChunkLoaded(x, z)) {
                throw Rejected("${world.name} のチャンク ($x, $z) を読み込めませんでした。")
            }
            val owner = "$TICKET_OWNER:$x:$z"
            tickets.hold(owner, world, x * 16.0 + 8, z * 16.0 + 8, 0.0)
            heldChunks.add(owner)
            yield(Unit)
        }
    }

    private fun releaseChunks() {
        heldChunks.forEach(tickets::release)
        heldChunks.clear()
    }

    private suspend fun <T> SequenceScope<Unit>.visit(
        world: World, bounds: BoundingBox3i, entries: Iterable<T>, action: (T) -> Unit
    ) {
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            validate(world, bounds)
            var count = 0
            while (iterator.hasNext() && count++ < BLOCKS_PER_TICK) action(iterator.next())
            yield(Unit)
        }
    }

    private fun <T> background(action: () -> T) = CompletableFuture.supplyAsync(action)

    private suspend fun <T> SequenceScope<Unit>.await(future: CompletableFuture<T>): T {
        while (!future.isDone) yield(Unit)
        return future.join()
    }
}
