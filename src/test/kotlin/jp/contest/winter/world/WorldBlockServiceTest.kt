package jp.contest.winter.world

import jp.contest.winter.api.BlockPos
import jp.contest.winter.api.BoundingBox3i
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.ZoneId
import org.bukkit.Material
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit.SECONDS
import java.time.Duration

internal fun WorldBlockRollbackService.awaitRecovery(
    onRestoreStart: () -> Unit = {},
    afterTick: () -> Unit = {}
): Int {
    if (!pendingRecovery) return 0
    beginRecovery()
    val deadline = System.nanoTime() + SECONDS.toNanos(5)
    while (System.nanoTime() < deadline) {
        val count = tickRecovery(onRestoreStart)
        afterTick()
        if (count != null) return count
        Thread.sleep(1)
    }
    error("ブロック復旧が時間内に完了しませんでした")
}

internal fun WorldBlockRollbackService.finishAndRecover() {
    finish()
    awaitRecovery()
}

class WorldBlockServiceTest {
    @TempDir lateinit var dir: Path
    private val file get() = dir.resolve("block-rollback.wal")
    private val blocks = mutableMapOf<WorldBlock, String>()
    private var unavailable: UUID? = null
    private var failRestore: WorldBlock? = null
    private val games = mutableListOf<WorldBlockRollbackService>()
    private val storage = object : BlockStorage {
        override fun loaded(id: UUID) = id != unavailable
        override fun restore(key: WorldBlock, snapshot: BlockSnapshot) {
            check(Files.exists(file))
            check(key != failRestore)
            blocks[key] = snapshot.data
        }
    }

    private fun service(nanoTime: () -> Long = { 0L }) =
        WorldBlockRollbackService(BlockRollbackJournal(file), storage, nanoTime).also(games::add)

    @AfterEach
    fun closeJournals() = games.forEach { it.shutdown() }

    @Test
    fun restoresAllStageChangesInOneWorld() {
        val game = service()
        game.awaitRecovery()
        val id = UUID.randomUUID()
        game.include(id)
        val expected = mutableMapOf<WorldBlock, String>()
        for (stage in 0..3) {
            val placement = StagePlacement("winter", stage * 1000)
            for ((index, change) in listOf("破壊", "設置", "除雪", "採取", "積雪").withIndex()) {
                val key = WorldBlock(id, placement.shift(BlockPos(-3, 65, index)))
                expected[key] = "$stage-$index"
                game.remember(key) { BlockSnapshot(expected.getValue(key)) }
                blocks[key] = change
                game.remember(key) { error("初回状態の上書き") }
            }
        }
        game.finishAndRecover()
        assertEquals(20, blocks.size)
        assertEquals(expected, blocks)
    }

    private val key = WorldBlock(UUID.randomUUID(), BlockPos(-3, 65, 4))

    @Test
    fun successiveBreaksLeaveOneRepairDepotDisplayUpdateForTheSharedTick() {
        val queue = RepairQueueModel<String>()
        queue.consumeDisplayDirty()
        val positions = List(10) { BlockPos(it, 65, 4) }
        val renderedCounts = mutableListOf<Int>()
        fun displayTick() {
            if (queue.consumeDisplayDirty()) renderedCounts.add(queue.brokenCount)
        }
        positions.forEach {
            queue.register(it, "stone")
            queue.breakBlock(it)
        }
        assertTrue(renderedCounts.isEmpty())
        displayTick()
        displayTick()
        assertEquals(listOf(10), renderedCounts)
    }

    @Test
    fun restartRestoresFourWorldsEvenIfRecoveryItselfIsInterrupted() {
        val keys = List(4) { key.copy(world = UUID.randomUUID()) }
        val journal = BlockRollbackJournal(file)
        val game = WorldBlockRollbackService(journal, storage)
        assertEquals(0, game.awaitRecovery())
        keys.forEachIndexed { index, at ->
            game.include(at.world)
            game.remember(at) { BlockSnapshot("original$index") }
            game.remember(at) { error("同一座標は再記録しない") }
            blocks[at] = "air"
        }
        // ワールド復元前にプラグインが停止した状態を模擬する。
        journal.close()
        unavailable = keys.last().world
        val restart = service()
        assertThrows(IllegalStateException::class.java) { restart.awaitRecovery() }
        assertThrows(IllegalStateException::class.java) { restart.include(key.world) }
        assertTrue(restart.pendingRecovery)
        unavailable = null
        failRestore = keys[1]
        assertThrows(IllegalStateException::class.java) { restart.awaitRecovery() }
        assertEquals("original0", blocks[keys.first()])
        assertEquals("air", blocks[keys[1]])
        failRestore = null
        assertTrue(Files.exists(file))
        assertEquals(4, restart.awaitRecovery())
        keys.forEachIndexed { index, at -> assertEquals("original$index", blocks[at]) }
        assertFalse(Files.exists(file))
        assertEquals(0, restart.awaitRecovery())
    }

    @Test
    fun partialTailDoesNotLoseEarlierSnapshots() {
        val journal = BlockRollbackJournal(file)
        val tile = byteArrayOf(1, 2, 3)
        journal.use {
            it.append(key, BlockSnapshot("minecraft:chest[facing=north]", tile))
            it.append(key.copy(pos = BlockPos(1, 2, 3)), BlockSnapshot("minecraft:stone"))
        }
        Files.newByteChannel(file, StandardOpenOption.WRITE).use { it.truncate(it.size() - 2) }
        BlockRollbackJournal(file).use {
            assertArrayEquals(tile, it.prepareRecovery().get(5, SECONDS).blocks.getValue(key).tile)
        }
        assertEquals(1, service().awaitRecovery())
        assertEquals("minecraft:chest[facing=north]", blocks[key])
    }

    @Test
    fun corruptionIsReportedWithoutOverwritingOrDeletingFile() {
        BlockRollbackJournal(file).use { it.append(key, BlockSnapshot("stone")) }
        val bytes = Files.readAllBytes(file)
        bytes[bytes.lastIndex] = 0
        Files.write(file, bytes)
        assertThrows(IllegalStateException::class.java) { service().awaitRecovery() }
        assertArrayEquals(bytes, Files.readAllBytes(file))
        assertTrue(blocks.isEmpty())
    }

    @Test
    fun failedAsyncWriteRetainsAcceptedEntryAndRejectsNewEntriesUntilRetry() {
        val path = dir.resolve("missing/rollback.wal")
        val failed = CountDownLatch(1)
        val journal = BlockRollbackJournal(path) { failed.countDown() }
        val game = WorldBlockRollbackService(journal, storage)
        game.awaitRecovery()
        val harvest = HarvestableBlockService(listOf(HarvestableBlockRule.logs()))
        game.include(key.world)
        game.remember(key) { BlockSnapshot("minecraft:oak_log[axis=x]") }
        assertTrue(failed.await(5, SECONDS))
        val other = key.copy(pos = BlockPos(2, 65, 4))
        var block = Material.OAK_LOG
        assertThrows(IllegalStateException::class.java) {
            harvest.harvest(other, block, {}, {
                game.remember(other) { BlockSnapshot("minecraft:oak_log[axis=x]") }
                block = it
            }, { _, _ -> error("保存失敗時に薪を付与しない") })
        }
        assertEquals(Material.OAK_LOG, block)
        assertFalse(harvest.waiting(other))
        Files.createDirectory(path.parent)
        journal.close()
        BlockRollbackJournal(path).use {
            val records = it.prepareRecovery().get(5, SECONDS).blocks
            assertEquals(setOf(key), records.keys)
            assertEquals("minecraft:oak_log[axis=x]", records.getValue(key).data)
        }
    }

    @Test
    fun enqueueDoesNotWaitForWriterAndFlushAndClosePersistEveryEntry() {
        val writerReady = CountDownLatch(1)
        val allowWrite = CountDownLatch(1)
        val factory = ThreadFactory { task ->
            Thread {
                writerReady.countDown()
                allowWrite.await()
                task.run()
            }.apply { isDaemon = true }
        }
        val journal = BlockRollbackJournal(file, factory)
        val count = 3000
        val keys = List(count) { key.copy(pos = BlockPos(it, 65, 4)) }
        try {
            assertTrue(writerReady.await(5, SECONDS))
            assertTimeoutPreemptively(Duration.ofSeconds(2)) {
                keys.forEachIndexed { index, at -> journal.append(at, BlockSnapshot("original$index")) }
            }
            assertFalse(Files.exists(file))
            val flush = journal.prepareRecovery()
            assertFalse(flush.isDone)
            allowWrite.countDown()
            assertEquals(count, flush.get(5, SECONDS).blocks.size)
        } finally {
            allowWrite.countDown()
            journal.close()
        }
        BlockRollbackJournal(file).use {
            val records = it.prepareRecovery().get(5, SECONDS).blocks
            assertEquals(count, records.size)
            keys.forEachIndexed { index, at -> assertEquals("original$index", records.getValue(at).data) }
        }
    }

    @Test
    fun recoveryAppliesAtMostTwoHundredBlocksPerTickAndDeletesJournalAfterLastBatch() {
        val game = service()
        var startNotices = 0
        assertEquals(0, game.awaitRecovery(onRestoreStart = { startNotices++ }))
        assertEquals(0, startNotices)
        game.include(key.world)
        repeat(451) { index -> game.remember(key.copy(pos = BlockPos(index, 65, 4))) { BlockSnapshot("stone") } }
        game.finish()
        val batchSizes = mutableListOf<Int>()
        var previousSize = 0
        assertEquals(451, game.awaitRecovery(onRestoreStart = {
            assertTrue(blocks.isEmpty())
            startNotices++
        }) {
            if (blocks.size != previousSize) batchSizes.add(blocks.size - previousSize)
            previousSize = blocks.size
            if (blocks.size in 1 until 451) assertTrue(Files.exists(file))
        })
        assertEquals(listOf(200, 200, 51), batchSizes)
        assertEquals(1, startNotices)
        assertFalse(Files.exists(file))
    }

    @Test
    fun consecutiveRecoveriesCanRecordTheSameBlockAgain() {
        val game = service()
        game.awaitRecovery()
        game.include(key.world)
        game.remember(key) { BlockSnapshot("minecraft:oak_log[axis=z]") }
        game.finishAndRecover()
        assertEquals("minecraft:oak_log[axis=z]", blocks[key])
        game.include(key.world)
        game.remember(key) { BlockSnapshot("minecraft:stone") }
        game.finishAndRecover()
        assertEquals("minecraft:stone", blocks[key])
    }

    @Test
    fun firstChangeSurvivesBlackoutAndRepeatedWrites() {
        val rollback = service()
        rollback.awaitRecovery()
        val other = key.copy(world = UUID.randomUUID())
        blocks.putAll(mapOf(key to "oak_log[axis=x]", other to "snow[layers=3]"))
        var captures = 0
        fun write(at: WorldBlock, value: String) {
            rollback.remember(at) {
                captures++
                BlockSnapshot(blocks.getValue(at))
            }
            blocks[at] = value
        }
        rollback.include(key.world)
        rollback.playerPlacedBlocks.add(key)
        write(key, "air")
        write(key, "oak_log[axis=x]")
        write(key, "air")
        rollback.include(other.world)
        write(other, "snow[layers=4]")
        write(other, "stone")
        assertEquals(2, captures)
        assertEquals("air", blocks[key])
        rollback.finishAndRecover()
        assertTrue(rollback.playerPlacedBlocks.isEmpty())
        assertEquals("oak_log[axis=x]", blocks[key])
        assertEquals("snow[layers=3]", blocks[other])
        blocks[key] = "new"
        rollback.finishAndRecover()
        assertEquals("new", blocks[key])
    }

    @Test
    fun mountainAndUnzonedTerrainAllowMiningWhileTownBridgeAndCityStayProtected() {
        val mountain = BoundingBox3i(72, 12, 148, 179, 154, 305)
        val zones = linkedMapOf(
            ZoneId.MOUNTAIN to mountain,
            ZoneId.BASE_TOWN to BoundingBox3i(0, 2, 201, 76, 55, 372),
            ZoneId.BRIDGE_RIVER to BoundingBox3i(29, 3, 373, 39, 18, 496),
            ZoneId.CITY to BoundingBox3i(-120, 3, 485, 179, 156, 612)
        )
        for (pos in listOf(BlockPos(100, 30, 220), BlockPos(179, 154, 305), BlockPos(180, 30, 220))) {
            assertTrue(WorldBlockRules.canBreak(zones, pos, placed = false, locked = false))
            assertFalse(WorldBlockRules.canBreak(zones, pos, placed = false, locked = true))
        }
        // 雪山と町の重複地点、橋、市街地。
        for (pos in listOf(BlockPos(74, 30, 220), BlockPos(34, 15, 400), BlockPos(40, 20, 550))) {
            assertFalse(WorldBlockRules.canBreak(zones, pos, placed = false, locked = false))
            assertTrue(WorldBlockRules.canBreak(zones, pos, placed = true, locked = false))
            assertFalse(WorldBlockRules.canBreak(zones, pos, placed = true, locked = true))
        }
        assertTrue(WorldBlockRules.canPlace(false))
        assertFalse(WorldBlockRules.canPlace(true))
    }

    @Test
    fun townLogsAreProtectedOnlyInsideTheConfiguredBounds() {
        val town = BoundingBox3i(-3, 65, 4, 3, 70, 9)
        val outside = key.pos.copy(x = -4)
        for (log in listOf(Material.OAK_LOG, Material.BIRCH_WOOD, Material.STRIPPED_OAK_LOG, Material.STRIPPED_BIRCH_WOOD)) {
            assertTrue(WorldBlockRules.protectedLog(town, key.pos, log))
            assertFalse(WorldBlockRules.protectedLog(town, outside, log))
            assertFalse(WorldBlockRules.protectedLog(null, key.pos, log))
        }
        assertFalse(WorldBlockRules.protectedLog(town, key.pos, Material.STONE))
    }

    @Test
    fun unzonedBreakIsAllowedAndRestoredAtGameEnd() {
        val rollback = service()
        rollback.awaitRecovery()
        rollback.include(key.world)
        blocks[key] = "stone"
        assertTrue(WorldBlockRules.canBreak(emptyMap(), key.pos, placed = false, locked = false))
        rollback.remember(key) { BlockSnapshot(blocks.getValue(key)) }
        blocks[key] = "air"
        assertEquals("air", blocks[key])
        rollback.finishAndRecover()
        assertEquals("stone", blocks[key])
        assertFalse(Files.exists(file))
    }

    @Test
    fun logsGiveFirewoodOnceUntilRegrowthAndStopRestoresImmediately() {
        val harvest = HarvestableBlockService(listOf(HarvestableBlockRule.logs()))
        var block = Material.STRIPPED_BIRCH_WOOD
        val rewards = mutableListOf<Pair<ItemId, Int>>()
        fun cut() = harvest.harvest(key, block, { block = Material.STRIPPED_BIRCH_WOOD },
            { block = it }, { item, amount -> rewards.add(item to amount) })
        assertTrue(cut())
        assertEquals(Material.AIR, block)
        assertFalse(cut())
        assertEquals(listOf(ItemId.FIREWOOD to 1), rewards)
        harvest.tick(490)
        assertEquals(Material.AIR, block)
        assertTrue(harvest.waiting(key))
        harvest.tick(10)
        assertEquals(Material.STRIPPED_BIRCH_WOOD, block)
        assertTrue(cut())
        harvest.restoreAll()
        assertEquals(Material.STRIPPED_BIRCH_WOOD, block)
        assertFalse(harvest.waiting(key))
        block = Material.STONE
        harvest.tick(500)
        assertEquals(Material.STONE, block)
        assertFalse(cut())
        val rule = HarvestableBlockRule.logs(3)
        assertTrue(listOf(Material.OAK_LOG, Material.OAK_WOOD, Material.STRIPPED_OAK_LOG).all(rule.matches))
    }

    @Test
    fun mountainMushroomsDropOnlyFromLogsBelowTheQuarterChance() {
        assertTrue(WorldBlockRules.dropsMountainMushroom(ZoneId.MOUNTAIN, Material.OAK_LOG, 0.0))
        assertTrue(WorldBlockRules.dropsMountainMushroom(ZoneId.MOUNTAIN, Material.STRIPPED_BIRCH_WOOD, 0.249))
        assertFalse(WorldBlockRules.dropsMountainMushroom(ZoneId.MOUNTAIN, Material.OAK_LOG, 0.25))
        assertFalse(WorldBlockRules.dropsMountainMushroom(ZoneId.MOUNTAIN, Material.STONE, 0.0))
        assertFalse(WorldBlockRules.dropsMountainMushroom(ZoneId.CITY, Material.OAK_LOG, 0.0))
        assertFalse(WorldBlockRules.dropsMountainMushroom(null, Material.OAK_LOG, 0.0))
    }

    @Test
    fun snowIsBlockedInTownCityAndBridgeAndAboveAllIce() {
        val zones = mapOf(
            ZoneId.MOUNTAIN to BoundingBox3i(72, 12, 148, 179, 154, 305),
            ZoneId.BASE_TOWN to BoundingBox3i(0, 2, 201, 76, 55, 372),
            ZoneId.BRIDGE_RIVER to BoundingBox3i(29, 3, 373, 39, 18, 496),
            ZoneId.CITY to BoundingBox3i(-120, 3, 485, 179, 156, 612)
        )
        for ((x, z) in listOf(0 to 201, 76 to 305, 29 to 373, 39 to 484, -120 to 485, 179 to 612)) {
            assertTrue(WorldBlockRules.snowFreeColumn(zones, x, z))
            assertTrue(WorldBlockRules.snowFreeChunk(zones, x shr 4, z shr 4))
        }
        for ((x, z) in listOf(100 to 220, 28 to 373, 40 to 484, -121 to 485, 179 to 613)) {
            assertFalse(WorldBlockRules.snowFreeColumn(zones, x, z))
        }
        assertFalse(WorldBlockRules.snowFreeChunk(zones, -9, 32))
        assertFalse(WorldBlockRules.iceBelow(Material.STONE))
        for (ice in listOf(Material.ICE, Material.PACKED_ICE, Material.BLUE_ICE, Material.FROSTED_ICE)) {
            assertTrue(WorldBlockRules.iceBelow(ice))
        }
    }

    @Test
    fun batchedSnowAndSnowyGrassAreRestoredAfterRestart() {
        val ground = key.copy(pos = key.pos.copy(y = key.pos.y - 1))
        BlockRollbackJournal(file).use {
            it.append(key, BlockSnapshot("snow[layers=3]"))
            it.append(ground, BlockSnapshot("grass_block[snowy=true]"))
        }
        assertEquals(2, service().awaitRecovery())
        assertEquals("snow[layers=3]", blocks[key])
        assertEquals("grass_block[snowy=true]", blocks[ground])
    }
}
