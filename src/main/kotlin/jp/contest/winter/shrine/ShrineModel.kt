package jp.contest.winter.shrine

import org.bukkit.Material
import kotlin.math.cos
import kotlin.math.sin

// 各部の中心を箱の足元から指定する。正面は +Z、傾きは Z 軸、縄の撚りは X 軸。
internal object ShrineModel {
    data class Part(
        val material: Material, val x: Float, val y: Float, val z: Float,
        val width: Float, val height: Float, val depth: Float, val light: Int,
        val tilt: Float = 0f, val twist: Float = 0f
    )

    const val PIVOT_Y = 2.61f
    const val POST_X = 0.86f
    const val POST_WIDTH = 0.16f
    const val POST_Z = 0.02f
    const val EAVE_Z = 0.61f
    const val STATUS_Z = 0.66
    const val STATUS_Y = 2.59
    const val GRATE_Y = 0.88
    const val PLAQUE_Z = 0.515

    val frame = buildList {
        val dark = Material.DARK_OAK_WOOD
        val cedar = Material.STRIPPED_SPRUCE_WOOD
        val red = Material.RED_CONCRETE
        val gold = Material.GOLD_BLOCK
        add(Part(Material.STONE_BRICKS, 0f, 0.08f, 0f, 2.04f, 0.16f, 1.08f, 9))
        add(Part(Material.POLISHED_ANDESITE, 0f, 0.19f, 0f, 1.94f, 0.08f, 1.02f, 11))
        add(Part(Material.SPRUCE_PLANKS, 0f, 0.49f, 0f, 1.78f, 0.50f, 0.88f, 10))
        add(Part(dark, 0f, 0.27f, 0f, 1.84f, 0.10f, 0.94f, 10))
        add(Part(Material.BLACK_CONCRETE, 0f, 0.742f, 0f, 1.59f, 0.034f, 0.76f, 8))
        repeat(8) {
            add(Part(cedar, (it - 3.5f) * 0.188f, 0.825f, 0f, 0.102f, 0.07f, 0.74f, 12))
        }
        for (side in listOf(-1f, 1f)) {
            for (end in listOf(-1f, 1f)) {
                add(Part(gold, side * 0.83f, 0.52f, end * 0.394f, 0.15f, 0.45f, 0.128f, 13))
            }
            add(Part(cedar, 0f, GRATE_Y.toFloat() - 0.08f, side * 0.426f, 1.94f, 0.16f, 0.14f, 11))
            add(Part(dark, side * POST_X, 0.803f, 0f, 0.20f, 0.142f, 0.74f, 11))
            add(Part(dark, 0f, 0.52f, side * 0.47f, 0.70f, 0.336f, 0.076f, 10))

            add(Part(red, side * POST_X, 1.75f, POST_Z, POST_WIDTH, 1.78f, POST_WIDTH, 12))
            add(Part(gold, side * POST_X, 0.94f, POST_Z, 0.19f, 0.13f, 0.19f, 14))
            add(Part(Material.LANTERN, side * POST_X, 2.31f, 0.27f, 0.56f, 0.64f, 0.56f, 15))

            // 切妻の勾配に沿って雪をずらし、軒先に瓦の縁を残す。
            val tilt = -side * 0.34f
            add(Part(Material.DEEPSLATE_TILES, side * 0.55f, 2.90f, 0f, 1.18f, 0.13f, EAVE_Z * 2 + side * 0.006f, 10, tilt))
            add(Part(Material.SNOW_BLOCK, side * 0.55f - sin(tilt) * 0.088f, 2.90f + cos(tilt) * 0.088f,
                0f, 1.11f, 0.064f, 1.17f, 13, tilt))
        }
        add(Part(red, 0f, 2.70f, 0f, 2.08f, 0.18f, 0.68f, 12))
        add(Part(cedar, 0f, 2.83f, 0f, 1.48f, 0.14f, 0.60f, 11))
        add(Part(dark, 0f, 2.95f, 0f, 0.78f, 0.14f, 0.55f, 10))
        add(Part(Material.POLISHED_BLACKSTONE, 0f, 3.16f, 0f, 0.18f, 0.16f, 1.24f, 11))

        for (i in -3..3) {
            val straw = if (i % 2 == 0) Material.BAMBOO_PLANKS else Material.STRIPPED_BAMBOO_BLOCK
            add(Part(straw, i * 0.22f, 2.458f + i * i * 0.013f, 0.26f,
                0.245f, 0.083f, 0.085f, 13, i * 0.116f, i * 0.62f))
        }
        for (x in listOf(-0.57f, -0.28f, 0.28f, 0.57f)) {
            repeat(3) { fold ->
                val tilt = if (fold == 1) -0.54f else 0.54f
                add(Part(Material.WHITE_WOOL, x, 2.424f + x * x * 0.27f - fold * 0.074f,
                    0.287f + fold * 0.012f, 0.071f, 0.112f, 0.022f, 14, tilt))
            }
        }
    }

    val pendulum = buildList {
        add(Part(Material.BELL, 0f, PIVOT_Y - 0.34f, -0.19f, 0.78f, 0.70f, 0.58f, 15))
        repeat(5) { i ->
            val wool = if (i % 2 == 0) Material.RED_WOOL else Material.WHITE_WOOL
            add(Part(wool, 0f, 2.049f - i * 0.174f, -0.19f, 0.092f, 0.174f, 0.092f, 12))
        }
    }
}
