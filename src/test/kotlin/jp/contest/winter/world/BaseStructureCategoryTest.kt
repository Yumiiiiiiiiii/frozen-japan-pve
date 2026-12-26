package jp.contest.winter.world

import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class BaseStructureCategoryTest {
    @Test
    fun `防衛柵と扉と窓と建物を分類する`() {
        val materials = mapOf(
            BaseStructureCategory.BARRICADE to listOf(Material.OAK_FENCE, Material.BIRCH_FENCE_GATE, Material.STONE_BRICK_WALL, Material.IRON_BARS),
            BaseStructureCategory.DOOR to listOf(Material.OAK_DOOR, Material.IRON_TRAPDOOR),
            BaseStructureCategory.WINDOW to listOf(Material.GLASS, Material.TINTED_GLASS, Material.GRAY_STAINED_GLASS_PANE),
            BaseStructureCategory.BUILDING to listOf(Material.OAK_LOG, Material.OAK_PLANKS, Material.STONE, Material.BRICK_STAIRS, Material.BRICK_SLAB)
        )
        for ((category, blocks) in materials) {
            for (material in blocks) assertEquals(category, BaseStructureCategory.classify(material), material.name)
        }
    }
}
