package jp.contest.winter.world

import com.destroystokyo.paper.event.block.BlockDestroyEvent
import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.ZoneId
import net.kyori.adventure.text.Component
import jp.contest.winter.setup.MapConfigManager
import jp.contest.winter.core.SessionDrops
import jp.contest.winter.skill.SkillServiceImpl
import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.BlockState
import org.bukkit.entity.Player
import org.bukkit.event.Cancellable
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority.HIGHEST
import org.bukkit.event.Listener
import org.bukkit.event.block.*
import org.bukkit.event.entity.EntityChangeBlockEvent
import org.bukkit.event.entity.EntityExplodeEvent
import org.bukkit.event.player.PlayerBucketEmptyEvent
import org.bukkit.event.player.PlayerBucketFillEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.block.data.Bisected
import org.bukkit.block.data.Waterlogged
import org.bukkit.block.data.type.Door
import org.bukkit.block.data.type.Bed
import org.bukkit.block.data.type.Piston
import org.bukkit.event.world.StructureGrowEvent
import kotlin.random.Random

internal class WorldBlockListener(
    private val config: MapConfigManager,
    private val rollback: WorldBlockRollbackService,
    private val harvest: HarvestableBlockService,
    private val snowControl: SnowControl,
    private val skills: SkillServiceImpl,
    private val chunkTickets: ChunkTicketRegistry,
    private val canCollectIngredients: (Player) -> Boolean,
    private val sessionId: () -> String
) : Listener {
    private val placed get() = rollback.playerPlacedBlocks
    private fun Player.restricted() = gameMode == GameMode.SURVIVAL || gameMode == GameMode.ADVENTURE

    private fun locked(block: Block): Boolean {
        val key = WorldBlock(block)
        val local = config.base(block.location) ?: return true
        if (harvest.waiting(key) || config.hearthRegion.containsBlock(local.blockX, local.blockY, local.blockZ)) return true
        fun supports(point: AnchorPoint): Boolean {
            val pos = point.toBlockPos()
            return local.blockX == pos.x && local.blockZ == pos.z && local.blockY in pos.y - 1..pos.y
        }
        return config.currentConfig.mapAnchors.nabePots.any { supports(it.point) } ||
            config.mochiUsus.any(::supports) || config.shrineBoxes.any(::supports)
    }

    private fun inZone(block: Block) = config.zoneAt(block.location) != null

    // 記録に失敗した変更をサーバーがそのまま適用しないようにする。
    private inline fun Cancellable.persist(action: () -> Unit) {
        try {
            action()
        } catch (e: Exception) {
            isCancelled = true
            throw e
        }
    }

    private fun checkBreak(event: BlockBreakEvent) {
        val block = event.block
        if (!rollback.tracks(block)) return
        val key = WorldBlock(block)
        if (event.player.gameMode == GameMode.CREATIVE) return
        if (harvest.waiting(key)) {
            event.isCancelled = true
            if (harvest.shouldNotifyWaiting(key)) {
                event.player.sendActionBar(Component.text("この採取ポイントは復活待ちです。"))
            }
            return
        }
        if (!event.player.restricted()) return
        val playerPlaced = key in placed
        val zones = config.currentConfig.mapAnchors.zones
        val pos = config.base(block.location)?.let(jp.contest.winter.api.BlockPos::from) ?: return
        val town = zones[ZoneId.BASE_TOWN]
        val protected = locked(block) || WorldBlockRules.protectedLog(town, pos, block.type)
        if (!playerPlaced) {
            val zone = config.zoneAt(block.location.add(0.5, 0.5, 0.5))
            val waterAbove = block.type == Material.MAGMA_BLOCK && zone == ZoneId.CAVE &&
                block.getRelative(BlockFace.UP).type == Material.WATER
            when (harvest.breakDecision(block.type, zone, waterAbove, protected)) {
                HarvestBreak.HARVEST -> if (tryHarvest(event, key, zone)) return
                HarvestBreak.PROTECT -> {
                    event.isCancelled = true
                    return
                }
                HarvestBreak.NORMAL -> Unit
            }
        }
        if (!WorldBlockRules.canBreak(zones, pos, playerPlaced, protected)) event.isCancelled = true
    }

    private fun tryHarvest(event: BlockBreakEvent, key: WorldBlock, zone: ZoneId?): Boolean {
        val block = event.block
        val material = block.type
        val rule = harvest.ruleFor(material) ?: return false
        if (rule.pickaxeRequired && !event.player.inventory.itemInMainHand.type.name.endsWith("_PICKAXE")) {
            event.isCancelled = true
            return true
        }
        val original = block.blockData
        val ticket = "harvest:${key.world}:${key.pos}"
        val harvested = harvest.harvest(key, material,
            restore = {
                block.setBlockData(original, false)
                chunkTickets.release(ticket)
            },
            replace = {
                event.isCancelled = true
                event.isDropItems = false
                event.expToDrop = 0
                rollback.record(block)
                chunkTickets.hold(ticket, block.world, block.x.toDouble(), block.z.toDouble(), 0.0)
                try {
                    block.setType(it, false)
                } catch (e: Exception) {
                    chunkTickets.release(ticket)
                    throw e
                }
            },
            give = { item, count ->
                reward(event.player, item, count)
                if (rule.pickaxeRequired) {
                    val center = block.location.add(0.5, 0.5, 0.5)
                    block.world.playSound(center, Sound.BLOCK_STONE_HIT, 1.0f, 1.0f)
                    block.world.spawnParticle(Particle.BLOCK, center, 14, 0.35, 0.35, 0.35, 0.04, original)
                }
            }
        )
        if (harvested && WorldBlockRules.dropsMountainMushroom(zone, material, Random.nextDouble()) &&
            canCollectIngredients(event.player)) {
            reward(event.player, ItemId.WILD_MUSHROOM, 1)
        }
        return harvested
    }

    private fun reward(player: Player, item: ItemId, count: Int) {
        val location = player.location
        player.inventory.addItem(skills.createItem(item, count)).values.forEach {
            SessionDrops.drop(player.world, player.location, it, sessionId())
        }
        player.playSound(location, Sound.ENTITY_ITEM_PICKUP, 0.75f, 1.05f + Random.nextFloat() * 0.30f)
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    fun broken(event: BlockBreakEvent) = event.persist {
        checkBreak(event)
        if (event.isCancelled) return@persist
        val block = event.block
        if (!rollback.tracks(block)) return@persist
        changed(block)
        // ドア・ベッドのもう片方は別の破壊イベントが届かないことがある。
        when (val data = block.blockData) {
            is Bed -> changed(block.getRelative(if (data.part == Bed.Part.FOOT) data.facing else data.facing.oppositeFace))
            is Door -> {
                val other = block.getRelative(if (data.half == Bisected.Half.TOP) BlockFace.DOWN else BlockFace.UP)
                if (other.type == block.type && (other.blockData as? Door)?.half != data.half) changed(other)
            }
        }
    }

    private fun changed(block: Block) {
        rollback.beforeReplace(block)
    }

    private fun BlockPlaceEvent.previous(): List<BlockState> =
        if (this is BlockMultiPlaceEvent) replacedBlockStates else listOf(blockReplacedState)

    private fun checkPlace(event: BlockPlaceEvent) {
        if (rollback.tracks(event.block) && event.player.restricted() &&
            event.previous().any { !WorldBlockRules.canPlace(locked(it.block)) }) event.isCancelled = true
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    fun placed(event: BlockPlaceEvent) = event.persist {
        checkPlace(event)
        if (event.isCancelled) return@persist
        if (!rollback.tracks(event.block) || !event.canBuild()) return@persist
        for (before in event.previous()) {
            rollback.record(before.block, before)
            // 既存の雪層やハーフブロックへの追加で元のブロックを破壊可能にしない。
            if (before.type != before.block.type) placed.add(WorldBlock(before.block))
        }
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    fun form(event: BlockFormEvent) = event.persist {
        if (event.newState.type == Material.SNOW && snowControl.denied(event.block)) {
            event.isCancelled = true
            return@persist
        }
        rollback.record(event.block)
        if (event.newState.type == Material.SNOW && rollback.tracks(event.block)) {
            rollback.record(event.block.getRelative(BlockFace.DOWN))
        }
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    fun fade(event: BlockFadeEvent) = event.persist { changed(event.block) }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    fun burn(event: BlockBurnEvent) = event.persist { changed(event.block) }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    fun decay(event: LeavesDecayEvent) = event.persist { changed(event.block) }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    fun destroy(event: BlockDestroyEvent) = event.persist {
        if (harvest.waiting(WorldBlock(event.block))) event.isCancelled = true
        else changed(event.block)
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    fun grow(event: BlockGrowEvent) = event.persist { rollback.record(event.block) }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    fun spread(event: BlockSpreadEvent) = form(event)

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    fun tree(event: StructureGrowEvent) = event.persist { event.blocks.forEach { rollback.record(it.block) } }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    fun flow(event: BlockFromToEvent) = event.persist {
        rollback.record(event.block)
        rollback.record(event.toBlock)
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    fun fluid(event: FluidLevelChangeEvent) = event.persist { rollback.record(event.block) }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    fun empty(event: PlayerBucketEmptyEvent) = event.persist { rollback.record(event.block) }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    fun fill(event: PlayerBucketFillEvent) = event.persist { changed(event.block) }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    fun entity(event: EntityChangeBlockEvent) = event.persist {
        if (harvest.waiting(WorldBlock(event.block))) event.isCancelled = true
        else changed(event.block)
    }

    private fun explosion(blocks: MutableList<Block>) {
        blocks.removeIf { rollback.tracks(it) && (locked(it) || (inZone(it) && WorldBlock(it) !in placed)) }
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    fun explode(event: EntityExplodeEvent) = event.persist {
        explosion(event.blockList())
        event.blockList().forEach(::changed)
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    fun explode(event: BlockExplodeEvent) = event.persist {
        explosion(event.blockList())
        if (rollback.tracks(event.block)) rollback.record(event.block, event.explodedBlockState)
        event.blockList().forEach(::changed)
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    fun fertilize(event: BlockFertilizeEvent) = event.persist { event.blocks.forEach { rollback.record(it.block) } }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    fun cauldron(event: CauldronLevelChangeEvent) = event.persist { rollback.record(event.block) }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    fun interact(event: PlayerInteractEvent) = event.persist {
        val block = event.clickedBlock ?: return@persist
        if (!rollback.tracks(block)) return@persist
        // 樹皮剥ぎ・耕作・道作りやスイッチの操作は BlockBreakEvent を経由しない。
        if (event.action != Action.RIGHT_CLICK_BLOCK && event.action != Action.PHYSICAL) return@persist
        rollback.record(block)
        val door = block.blockData as? Door ?: return@persist
        rollback.record(block.getRelative(if (door.half == Bisected.Half.TOP) BlockFace.DOWN else BlockFace.UP))
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    fun extend(event: BlockPistonExtendEvent) = checkPiston(event, event.blocks)

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    fun retract(event: BlockPistonRetractEvent) = checkPiston(event, event.blocks)

    private fun checkPiston(event: BlockPistonEvent, blocks: List<Block>) = event.persist {
        val base = event.block
        if (!rollback.tracks(base)) return@persist
        val head = base.getRelative((base.blockData as? Piston)?.facing ?: event.direction)
        val destinations = blocks.map { it.getRelative(event.direction) }
        if (locked(head) || (blocks + destinations).any { locked(it) } ||
            blocks.any { inZone(it) && WorldBlock(it) !in placed }) {
            event.isCancelled = true
            return@persist
        }
        rollback.record(base)
        rollback.record(head)
        val moving = blocks.map { WorldBlock(it) in placed }
        blocks.forEach(::changed)
        destinations.forEachIndexed { index, block ->
            changed(block)
            if (moving[index]) placed.add(WorldBlock(block))
        }
    }
}
