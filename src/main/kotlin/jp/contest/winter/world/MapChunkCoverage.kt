package jp.contest.winter.world

import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.BoundingBox3i

/**
 * ステージ内の全領域・全アンカーから常時フォースロード対象のチャンク集合を算出する純粋ロジック。
 */
object MapChunkCoverage {
    /** 1ステージあたりの外接矩形一括ロード上限（4096チャンク ≒ 約 1024×1024 ブロック）。 */
    const val MAX_ENVELOPE_CHUNKS_PER_STAGE: Long = 4096L

    fun chunksAroundPoint(point: AnchorPoint, radiusChunks: Int = 1): Set<Pair<Int, Int>> {
        val pos = point.toBlockPos()
        val cx = pos.x shr 4
        val cz = pos.z shr 4
        val r = radiusChunks.coerceAtLeast(0)
        val result = LinkedHashSet<Pair<Int, Int>>()
        for (x in (cx - r)..(cx + r)) {
            for (z in (cz - r)..(cz + r)) {
                result.add(x to z)
            }
        }
        return result
    }

    fun computeStageChunks(
        regions: List<BoundingBox3i>,
        points: List<AnchorPoint>,
        hearth: AnchorPoint,
        hearthChunkRadius: Int,
        paddingChunks: Int = 1
    ): Set<Pair<Int, Int>> {
        val pad = paddingChunks.coerceAtLeast(0)
        val hearthRadius = hearthChunkRadius.coerceAtLeast(0)
        val hearthPos = hearth.toBlockPos()
        val hearthCx = hearthPos.x shr 4
        val hearthCz = hearthPos.z shr 4

        var minCx = hearthCx - hearthRadius
        var maxCx = hearthCx + hearthRadius
        var minCz = hearthCz - hearthRadius
        var maxCz = hearthCz + hearthRadius

        for (box in regions) {
            minCx = minOf(minCx, (box.minX shr 4) - pad)
            maxCx = maxOf(maxCx, (box.maxX shr 4) + pad)
            minCz = minOf(minCz, (box.minZ shr 4) - pad)
            maxCz = maxOf(maxCz, (box.maxZ shr 4) + pad)
        }
        for (point in points) {
            val pos = point.toBlockPos()
            val cx = pos.x shr 4
            val cz = pos.z shr 4
            minCx = minOf(minCx, cx - pad)
            maxCx = maxOf(maxCx, cx + pad)
            minCz = minOf(minCz, cz - pad)
            maxCz = maxOf(maxCz, cz + pad)
        }

        val width = (maxCx - minCx + 1L)
        val depth = (maxCz - minCz + 1L)
        val envelopeCount = width * depth
        if (envelopeCount in 1L..MAX_ENVELOPE_CHUNKS_PER_STAGE) {
            val result = LinkedHashSet<Pair<Int, Int>>(envelopeCount.toInt())
            for (cx in minCx..maxCx) {
                for (cz in minCz..maxCz) {
                    result.add(cx to cz)
                }
            }
            return result
        }

        // 外れ値座標等で外接矩形が上限を超えた場合は、個別領域・アンカーの和集合へフォールバックする。
        val fallback = LinkedHashSet<Pair<Int, Int>>()
        fallback.addAll(chunksAroundPoint(hearth, hearthRadius))
        for (box in regions) {
            val rMinX = (box.minX shr 4) - pad
            val rMaxX = (box.maxX shr 4) + pad
            val rMinZ = (box.minZ shr 4) - pad
            val rMaxZ = (box.maxZ shr 4) + pad
            for (cx in rMinX..rMaxX) {
                for (cz in rMinZ..rMaxZ) {
                    fallback.add(cx to cz)
                }
            }
        }
        for (point in points) {
            fallback.addAll(chunksAroundPoint(point, pad))
        }
        return fallback
    }
}
