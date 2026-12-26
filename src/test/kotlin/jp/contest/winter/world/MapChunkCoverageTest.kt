package jp.contest.winter.world

import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.BlockPos
import jp.contest.winter.api.BoundingBox3i
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID

class MapChunkCoverageTest {
    @TempDir lateinit var dir: Path

    @Test
    fun `全ゾーンと隙間のチャンクを外接矩形で漏れなくカバーする`() {
        val mountain = BoundingBox3i(-64, 60, -120, 64, 140, -21)
        val town = BoundingBox3i(-24, 60, -20, 24, 100, 20)
        val city = BoundingBox3i(-80, 55, 46, 80, 120, 140)
        val hearth = AnchorPoint(0.5, 65.0, 0.5)

        val chunks = MapChunkCoverage.computeStageChunks(
            regions = listOf(mountain, town, city),
            points = listOf(AnchorPoint(0.5, 65.0, 50.5)),
            hearth = hearth,
            hearthChunkRadius = 2,
            paddingChunks = 1
        )

        // ゾーンの隙間（town と city の間の z=32 => cz=2）も含まれる
        assertTrue((0 to 2) in chunks)
        // 外周余白（padding=1）を含む min/max チャンク
        assertTrue((-6 to -9) in chunks)
        assertTrue((6 to 9) in chunks)
        assertEquals(13 * 19, chunks.size)
    }

    @Test
    fun `極端に離れた外れ値座標がある場合は上限を超えて展開せず個別領域を保持する`() {
        val town = BoundingBox3i(-16, 60, -16, 16, 90, 16)
        val farPoint = AnchorPoint(50_000.0, 65.0, 50_000.0)
        val chunks = MapChunkCoverage.computeStageChunks(
            regions = listOf(town),
            points = listOf(farPoint),
            hearth = AnchorPoint(0.5, 65.0, 0.5),
            hearthChunkRadius = 1,
            paddingChunks = 1
        )
        assertTrue(chunks.size < MapChunkCoverage.MAX_ENVELOPE_CHUNKS_PER_STAGE)
        assertTrue((0 to 0) in chunks)
        assertTrue((50_000 shr 4 to (50_000 shr 4)) in chunks)
    }

    @Test
    fun `復元開始時に prepareChunks を呼び完了時に releaseChunks を呼ぶ`() {
        val file = dir.resolve("block-rollback.wal")
        val worldId = UUID.randomUUID()
        var prepared = 0
        var released = 0
        val storage = object : BlockStorage {
            override fun loaded(id: UUID) = true
            override fun prepareChunks(keys: Collection<WorldBlock>) { prepared += keys.size }
            override fun releaseChunks() { released++ }
            override fun restore(key: WorldBlock, snapshot: BlockSnapshot) {}
        }
        val rollback = WorldBlockRollbackService(BlockRollbackJournal(file), storage)
        try {
            rollback.awaitRecovery()
            rollback.include(worldId)
            rollback.remember(WorldBlock(worldId, BlockPos(100, 64, 200))) { BlockSnapshot("stone") }
            rollback.finish()
            rollback.awaitRecovery()
            assertEquals(1, prepared)
            assertTrue(released >= 1)
        } finally {
            rollback.shutdown()
        }
    }
}
