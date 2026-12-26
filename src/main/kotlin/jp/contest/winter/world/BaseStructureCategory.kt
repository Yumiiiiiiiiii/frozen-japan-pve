package jp.contest.winter.world

import org.bukkit.Material

internal enum class BaseStructureCategory(val label: String) {
    BARRICADE("防衛柵"),
    DOOR("拠点の扉"),
    WINDOW("窓ガラス"),
    BUILDING("拠点の建物");

    companion object {
        fun classify(material: Material): BaseStructureCategory {
            val name = material.name
            return when {
                material == Material.IRON_BARS || name.endsWith("_FENCE") ||
                    name.endsWith("_FENCE_GATE") || name.endsWith("_WALL") -> BARRICADE
                name.endsWith("_DOOR") || name.endsWith("_TRAPDOOR") -> DOOR
                "GLASS" in name -> WINDOW
                else -> BUILDING
            }
        }
    }
}
