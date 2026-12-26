package jp.contest.winter.world

import jp.contest.winter.api.BlockPos
import org.bukkit.Bukkit
import org.bukkit.World
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.plugin.java.JavaPlugin
import java.io.File

/**
 * レベル別ブロックテンプレートの相対座標＆BlockData定義。
 */
data class HearthBlockTemplate(
    val level: Int,
    val sizeX: Int,
    val sizeY: Int,
    val sizeZ: Int,
    val blocks: Map<String, String>
) {
    /** 立春用の表示座標。空気は描画せず、巨大な選択範囲でも表示数を制限する。 */
    internal fun displayParts(region: HearthRegion): List<Pair<BlockPos, String>> {
        val origin = HearthTemplatePlacement.computeOrigin(region, sizeX, sizeY, sizeZ)
        val parts = mutableListOf<Pair<BlockPos, String>>()
        for ((key, raw) in blocks) {
            if (raw == "minecraft:air" || raw == "air") continue
            val (dx, dy, dz) = parseKey(key) ?: continue
            if (parts.size == 256) return emptyList()
            parts.add(BlockPos(origin.x + dx, origin.y + dy, origin.z + dz) to raw)
        }
        return parts
    }

    fun formatSize(): String = "${sizeX}×${sizeY}×${sizeZ}"

    companion object {
        fun keyOf(dx: Int, dy: Int, dz: Int): String = "$dx,$dy,$dz"

        fun parseKey(key: String): Triple<Int, Int, Int>? {
            val parts = key.split(',')
            if (parts.size != 3) return null
            val dx = parts[0].trim().toIntOrNull() ?: return null
            val dy = parts[1].trim().toIntOrNull() ?: return null
            val dz = parts[2].trim().toIntOrNull() ?: return null
            return Triple(dx, dy, dz)
        }
    }
}

/**
 * テンプレート配置時の底面中央揃えオフセット計算（単体テスト対象）。
 */
object HearthTemplatePlacement {
    fun computeOrigin(
        region: HearthRegion,
        tplSizeX: Int,
        tplSizeY: Int,
        tplSizeZ: Int
    ): BlockPos = BlockPos(
        x = region.minX + Math.floorDiv(region.sizeX - tplSizeX, 2),
        y = region.minY,
        z = region.minZ + Math.floorDiv(region.sizeZ - tplSizeZ, 2)
    )
}

/**
 * `hearth-templates.yml` の保存・読込およびレベル別ブロックテンプレート適用マネージャ。
 */
class HearthTemplateManager(private val plugin: JavaPlugin, private val rollback: WorldBlockRollbackService) {
    companion object {
        const val FILE_NAME = "hearth-templates.yml"

        fun readFromYaml(yaml: YamlConfiguration): Map<Int, HearthBlockTemplate> {
            val sec = yaml.getConfigurationSection("templates") ?: return emptyMap()
            val result = linkedMapOf<Int, HearthBlockTemplate>()
            for (lv in 1..4) {
                val sub = sec.getConfigurationSection(lv.toString()) ?: continue
                val sx = sub.getInt("size-x", 0)
                val sy = sub.getInt("size-y", 0)
                val sz = sub.getInt("size-z", 0)
                if (sx <= 0 || sy <= 0 || sz <= 0) continue
                val blocksSec = sub.getConfigurationSection("blocks") ?: continue
                val blocks = linkedMapOf<String, String>()
                for (k in blocksSec.getKeys(false)) {
                    val data = blocksSec.getString(k) ?: continue
                    blocks[k] = data
                }
                result[lv] = HearthBlockTemplate(lv, sx, sy, sz, blocks)
            }
            return result
        }

        fun writeToYaml(yaml: YamlConfiguration, templates: Map<Int, HearthBlockTemplate>) {
            yaml.set("templates", null)
            for ((lv, tpl) in templates.toSortedMap()) {
                val base = "templates.$lv"
                yaml.set("$base.size-x", tpl.sizeX)
                yaml.set("$base.size-y", tpl.sizeY)
                yaml.set("$base.size-z", tpl.sizeZ)
                yaml.set("$base.blocks", tpl.blocks)
            }
        }
    }

    private val templates = linkedMapOf<Int, HearthBlockTemplate>()

    private fun templateFile(): File = File(plugin.dataFolder, FILE_NAME)

    fun load() {
        templates.clear()
        val file = templateFile()
        if (!file.exists()) return
        val yaml = YamlConfiguration.loadConfiguration(file)
        templates.putAll(readFromYaml(yaml))
    }

    fun save() {
        val file = templateFile()
        file.parentFile?.mkdirs()
        val yaml = YamlConfiguration()
        writeToYaml(yaml, templates)
        yaml.save(file)
    }

    fun hasTemplate(level: Int): Boolean = level in templates

    fun savedLevels(): Set<Int> = templates.keys.toSortedSet()

    fun getTemplate(level: Int): HearthBlockTemplate? = templates[level]

    /**
     * 指定ワールドの [captureRegion] 内にあるブロック群を [level] のテンプレートとして保存する。
     */
    fun captureFromWorld(world: World, level: Int, captureRegion: HearthRegion): HearthBlockTemplate {
        require(level in 1..4) { "level must be 1..4" }
        val blocks = linkedMapOf<String, String>()
        for (x in captureRegion.minX..captureRegion.maxX) {
            for (y in captureRegion.minY..captureRegion.maxY) {
                for (z in captureRegion.minZ..captureRegion.maxZ) {
                    val block = world.getBlockAt(x, y, z)
                    val dx = x - captureRegion.minX
                    val dy = y - captureRegion.minY
                    val dz = z - captureRegion.minZ
                    blocks[HearthBlockTemplate.keyOf(dx, dy, dz)] = block.blockData.asString
                }
            }
        }
        val tpl = HearthBlockTemplate(
            level = level,
            sizeX = captureRegion.sizeX,
            sizeY = captureRegion.sizeY,
            sizeZ = captureRegion.sizeZ,
            blocks = blocks
        )
        templates[level] = tpl
        save()
        return tpl
    }

    /**
     * 保存済みテンプレートがある場合のみ、対象ワールドの [targetRegion] の底面中央揃えで適用する。
     */
    fun applyTemplateIfPresent(world: World, targetRegion: HearthRegion, level: Int): Boolean {
        val tpl = templates[level] ?: return false
        val origin = HearthTemplatePlacement.computeOrigin(targetRegion, tpl.sizeX, tpl.sizeY, tpl.sizeZ)
        for ((key, dataStr) in tpl.blocks) {
            val (dx, dy, dz) = HearthBlockTemplate.parseKey(key) ?: continue
            val blockData = runCatching { Bukkit.createBlockData(dataStr) }.getOrNull() ?: continue
            val block = world.getBlockAt(origin.x + dx, origin.y + dy, origin.z + dz)
            if (block.blockData.asString != dataStr) {
                rollback.beforeReplace(block)
                block.setBlockData(blockData, false)
            }
        }
        return true
    }
}
