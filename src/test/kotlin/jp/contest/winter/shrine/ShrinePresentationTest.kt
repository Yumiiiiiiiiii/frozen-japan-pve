package jp.contest.winter.shrine

import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class ShrinePresentationTest {
    @Test
    fun `常設と抽選中の合計は75体以内で全パーツに明るさを指定する`() {
        val model = ShrineModel.frame + ShrineModel.pendulum
        val fixed = model.size + 4 // 表裏の額・案内・操作判定
        assertTrue(fixed + ShrineWheel.SLOTS + 1 <= 75)
        assertTrue(fixed + ShrineWheel.SLOTS + 4 <= 75) // 大吉の一段目
        assertTrue(fixed + 2 + 6 <= 75) // 当選品・札・二段目の光
        assertTrue(model.all { it.light in 1..15 && it.width > 0 && it.height > 0 && it.depth > 0 })
        assertEquals(2, model.count { it.material == Material.LANTERN && it.light == 15 })
        assertTrue(ShrineModel.pendulum.any { it.material == Material.BELL })
        assertTrue(model.maxOf { it.y + (abs(sin(it.tilt)) * it.width + abs(cos(it.tilt)) * it.height) / 2 } < 3.25f)
    }

    @Test
    fun `正面から見て案内と目印と全コマが梁や柱を避ける`() {
        val eye = 1.62
        assertTrue(ShrineModel.STATUS_Z > ShrineModel.frame.maxOf { it.z + it.depth / 2 })
        val posts = ShrineModel.POST_X - ShrineModel.POST_WIDTH / 2
        val back = ShrineModel.POST_Z - ShrineModel.POST_WIDTH / 2
        for (step in 15..60) {
            val distance = step / 10.0
            fun project(y: Double, z: Double) = (y - eye) / (distance - z)
            val markerTop = ShrineWheel.MARKER_Y + 0.28 * ShrineWheel.MARKER_SIZE
            assertTrue(project(markerTop, ShrineWheel.MARKER_Z) < project(ShrineModel.STATUS_Y, ShrineModel.STATUS_Z))
            for (degree in 0..359) {
                val pose = ShrineWheel.pose(0, degree * PI / 180)
                val edge = abs(pose.x) + pose.size / 2
                assertTrue(edge / (distance - ShrineWheel.Z) < posts / (distance - back))
                assertTrue(project(pose.y + pose.size / 2, ShrineWheel.Z) < project(ShrineWheel.MARKER_Y, ShrineWheel.MARKER_Z))
                assertTrue(project(pose.y - pose.size / 2, ShrineWheel.Z) > project(ShrineModel.GRATE_Y, 0.496))
            }
        }
    }

    @Test
    fun `拡大中のコマも隣のコマとは重ならない`() {
        for (degree in 0..359) {
            val angle = degree * PI / 180
            val a = ShrineWheel.pose(0, angle)
            val b = ShrineWheel.pose(1, angle)
            val gap = maxOf(abs(a.x - b.x), abs(a.y - b.y)) - (a.size + b.size) / 2
            assertTrue(gap > 0.004, "角度 $degree")
        }
    }

    @Test
    fun `最短設定でも高速回転の直線補間で隣の品に重ならない`() {
        for (ticks in listOf(20L, 40L, 64L)) {
            repeat(ShrineWheel.SLOTS) { winner ->
                for (tick in 0L until ticks) {
                    val from = ShrineWheel.rotation(winner, tick.toDouble() / ticks, ticks)
                    val to = ShrineWheel.rotation(winner, (tick + 2).toDouble() / ticks, ticks)
                    repeat(ShrineWheel.SLOTS) { slot ->
                        val a = ShrineWheel.pose(slot, from)
                        val b = ShrineWheel.pose(slot + 1, from)
                        val c = ShrineWheel.pose(slot, to)
                        val d = ShrineWheel.pose(slot + 1, to)
                        for (step in 0..10) {
                            fun mix(x: Double, y: Double) = x + (y - x) * step / 10
                            val dx = abs(mix(a.x - b.x, c.x - d.x))
                            val dy = abs(mix(a.y - b.y, c.y - d.y))
                            assertTrue(maxOf(dx, dy) > mix(a.size + b.size, c.size + d.size) / 2 + 0.004)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `札は格子から上がり当選品の右で柱と紙垂の内側に収まる`() {
        val paperBottom = ShrineWheel.paperBottom(1.0)
        assertEquals(ShrineModel.GRATE_Y, ShrineWheel.paperBottom(0.0), 1e-10)
        assertTrue(paperBottom > ShrineModel.GRATE_Y)
        val folds = ShrineModel.frame.filter { it.material == Material.WHITE_WOOL }
        val foldBottom = folds.minOf { it.y - (abs(sin(it.tilt)) * it.width + abs(cos(it.tilt)) * it.height) / 2 }
        val half = ShrineWheel.PAPER_WIDTH / 2
        val post = ShrineModel.POST_X - ShrineModel.POST_WIDTH / 2
        val back = ShrineModel.POST_Z - ShrineModel.POST_WIDTH / 2
        repeat(ShrineWheel.SLOTS) { winner ->
            val prize = ShrineWheel.reveal(winner, winner, 1.0)
            assertEquals(ShrineWheel.RESULT_Z, prize.z, 1e-10)
            for (step in 15..60) {
                val distance = step / 10.0
                val depth = distance - prize.z
                val pillar = post / (distance - back)
                // 正面の視点へ向いた札の両端について奥行きの変化も見込む。
                val turn = half * ShrineWheel.PAPER_X / depth
                assertTrue((prize.x + prize.size / 2) / depth < (ShrineWheel.PAPER_X - half) / (depth + turn))
                assertTrue((abs(prize.x) + prize.size / 2) / depth < pillar)
                assertTrue((ShrineWheel.PAPER_X + half) / (depth - turn) < pillar)
                assertTrue((paperBottom + ShrineWheel.PAPER_HEIGHT - 1.62) / (depth - turn) <
                    (foldBottom - 1.62) / (distance - 0.27))
            }
        }
    }

    @Test
    fun `縮小は8tickで札の補間後に44tick以上静止し標準設定では9秒以内に終了する`() {
        for (ticks in listOf(20L, 64L, 90L, 600L)) {
            val timing = ShrineTiming(ticks)
            assertEquals(8L, timing.paperAt - timing.revealAt)
            assertTrue(timing.raisedAt > timing.paperAt)
            assertTrue(timing.flightAt - timing.raisedAt - 2 >= 44)
            assertTrue(timing.finishAt > timing.flightAt && (ticks > 64L || timing.finishAt <= 180))
            assertEquals(1L, timing.remainingSeconds(timing.finishAt - 1))
            assertEquals(0L, timing.remainingSeconds(timing.finishAt))
            assertEquals(1.0, timing.progress(timing.flightAt, timing.paperAt, timing.raisedAt))
        }
    }

    @Test
    fun `目印の下で最大になった一品だけが左側で拡大し胸元で消える`() {
        repeat(ShrineWheel.SLOTS) { winner ->
            val rotation = ShrineWheel.rotation(winner, 1.0)
            val poses = List(ShrineWheel.SLOTS) { ShrineWheel.pose(it, rotation) }
            assertEquals(0.0, poses[winner].x, 1e-10)
            poses.forEachIndexed { slot, pose ->
                val end = ShrineWheel.reveal(slot, winner, 1.0)
                if (slot == winner) {
                    assertEquals(0.544, pose.size, 1e-10)
                    assertEquals(ShrineWheel.PRIZE_X, end.x, 1e-10)
                    assertEquals(ShrineWheel.RESULT_Y, end.y, 1e-10)
                    assertEquals(ShrineWheel.PRIZE_SIZE, end.size, 1e-10)
                    assertTrue(end.size > pose.size)
                } else {
                    assertEquals(0.27, pose.size, 1e-10)
                    assertTrue(poses[winner].size > pose.size)
                    assertTrue(ShrineWheel.reveal(slot, winner, 0.5).size < pose.size)
                    assertEquals(0.0, end.size)
                }
            }
        }
        val sizes = (0..16).map { ShrineWheel.flightSize(it / 16.0, 3.0) }
        assertTrue(sizes.zipWithNext().all { (a, b) -> a >= b })
        assertTrue(sizes.last() in 0.001..0.01)
        assertTrue(ShrineWheel.flightSize(0.1, 0.25) <= 0.06)
    }
}
