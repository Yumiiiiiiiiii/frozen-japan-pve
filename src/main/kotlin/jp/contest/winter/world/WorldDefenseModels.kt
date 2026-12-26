package jp.contest.winter.world

import jp.contest.winter.api.BlockPos
import jp.contest.winter.api.BoundingBox3i
import org.bukkit.Material
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.plugin.java.JavaPlugin
import java.io.File
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/**
 * 大囲炉裏HP・燃料の純粋状態モデル（単体テスト対象）。
 */
class HearthModel(initialMaxHp: Double) {
    var maxHp: Double = initialMaxHp.coerceAtLeast(1.0)
        private set

    var hp: Double = maxHp
        private set

    var fuelSeconds: Int = 180
        private set

    private var defeatedNotified: Boolean = false

    fun damage(amount: Double, onDefeated: (() -> Unit)? = null) {
        if (amount <= 0.0) return
        val wasAlive = hp > 0.0
        hp = (hp - amount).coerceAtLeast(0.0)
        if (wasAlive && hp <= 0.0 && !defeatedNotified) {
            defeatedNotified = true
            onDefeated?.invoke()
        }
    }

    fun setHp(value: Double, onDefeated: (() -> Unit)? = null) {
        val wasAlive = hp > 0.0
        hp = value.coerceIn(0.0, maxHp)
        if (hp > 0.0) {
            defeatedNotified = false
        } else if (wasAlive && !defeatedNotified) {
            defeatedNotified = true
            onDefeated?.invoke()
        }
    }

    fun heal(amount: Double) {
        if (amount <= 0.0) return
        hp = (hp + amount).coerceAtMost(maxHp)
        if (hp > 0.0) {
            defeatedNotified = false
        }
    }

    fun upgradeMaxHp(bonusMaxHp: Double) {
        if (bonusMaxHp <= 0.0) return
        maxHp += bonusMaxHp
        hp = (hp + bonusMaxHp).coerceAtMost(maxHp)
        if (hp > 0.0) {
            defeatedNotified = false
        }
    }

    fun updateMaxHp(newMaxHp: Double, healBonus: Double = 0.0) {
        maxHp = newMaxHp.coerceAtLeast(1.0)
        hp = (hp + healBonus.coerceAtLeast(0.0)).coerceIn(0.0, maxHp)
        if (hp > 0.0) {
            defeatedNotified = false
        }
    }

    fun addFuel(seconds: Int): Int {
        if (seconds > 0) {
            fuelSeconds += seconds
        }
        return fuelSeconds
    }

    fun reset(newMaxHp: Double) {
        maxHp = newMaxHp.coerceAtLeast(1.0)
        hp = maxHp
        fuelSeconds = 180
        defeatedNotified = false
    }
}

/**
 * 破壊可能ブロック登録・破損キュー（FIFO）・資材プール消費モデルの純粋実装（単体テスト対象）。
 */
class RepairQueueModel<TData>(
    var materialCostPerBlock: Int = 1
) {
    private val originalBlocks = linkedMapOf<BlockPos, TData>()
    private val brokenQueue = linkedSetOf<BlockPos>()
    private var displayDirty = true
    internal fun move(delta: StagePlacement) {
        if (!delta.shifted) return
        val blocks = originalBlocks.mapKeys { delta.shift(it.key) }
        val queue = brokenQueue.map(delta::shift)
        originalBlocks.clear()
        originalBlocks.putAll(blocks)
        brokenQueue.clear()
        brokenQueue.addAll(queue)
    }

    val brokenCount get() = brokenQueue.size

    var repairMaterialPool: Int = 0
        private set

    val registeredCount: Int
        get() = originalBlocks.size

    fun register(pos: BlockPos, originalData: TData) {
        originalBlocks[pos] = originalData
    }

    fun clearRegistrations() {
        if (brokenQueue.isNotEmpty()) displayDirty = true
        originalBlocks.clear()
        brokenQueue.clear()
    }

    fun isRegistered(pos: BlockPos): Boolean = pos in originalBlocks

    fun isBroken(pos: BlockPos): Boolean = pos in brokenQueue

    fun getOriginalData(pos: BlockPos): TData? = originalBlocks[pos]

    /**
     * 登録済みかつ未破壊であれば破損キューへ追加し、元のブロックデータを返す。
     */
    fun breakBlock(pos: BlockPos): TData? {
        val data = originalBlocks[pos] ?: return null
        if (!brokenQueue.add(pos)) return null
        displayDirty = true
        return data
    }

    internal fun consumeDisplayDirty(): Boolean {
        val dirty = displayDirty
        displayDirty = false
        return dirty
    }

    fun getBrokenBlocks(): Set<BlockPos> = brokenQueue.toSet()

    fun getIntactBlocks(): List<BlockPos> = originalBlocks.keys.filter { it !in brokenQueue }

    fun addMaterial(amount: Int): Int {
        if (amount > 0) {
            repairMaterialPool += amount
            displayDirty = true
        }
        return repairMaterialPool
    }

    /**
     * 破損ブロックがあり、かつ資材プールが十分なら先頭1ブロックを取り出して資材を消費する。
     */
    fun tryRepairOne(): Pair<BlockPos, TData>? {
        val cost = materialCostPerBlock.coerceAtLeast(1)
        if (brokenQueue.isEmpty() || repairMaterialPool < cost) return null
        val iterator = brokenQueue.iterator()
        val pos = iterator.next()
        iterator.remove()
        repairMaterialPool -= cost
        displayDirty = true
        val data = originalBlocks[pos] ?: return null
        return pos to data
    }

    /**
     * 破損キューと資材プールをリセットし、復元すべき全ブロックのスナップショットを返す。
     */
    fun collectBrokenAndReset(): Map<BlockPos, TData> {
        if (brokenQueue.isNotEmpty() || repairMaterialPool != 0) displayDirty = true
        val toRestore = linkedMapOf<BlockPos, TData>()
        for (pos in brokenQueue) {
            originalBlocks[pos]?.let { toRestore[pos] = it }
        }
        brokenQueue.clear()
        repairMaterialPool = 0
        return toRestore
    }

    /**
     * 登録済み全ブロックのスナップショットを返し、破損キューと資材プールをリセットする。
     * ゲーム終了・/winter stop 時に「キュー未登録の破壊ブロック」も含めて完全復元する用途。
     */
    fun collectAllOriginalAndReset(): Map<BlockPos, TData> {
        if (brokenQueue.isNotEmpty() || repairMaterialPool != 0) displayDirty = true
        val toRestore = originalBlocks.toMap()
        brokenQueue.clear()
        repairMaterialPool = 0
        return toRestore
    }
}

/**
 * `resources/config/destructibles.yml` の読み込み結果。
 */
data class DestructiblesConfig(
    val repairIntervalTicks: Long,
    val materialCostPerBlock: Int,
    val regions: List<BoundingBox3i>,
    val exactAllowedMaterials: Set<String>,
    val suffixAllowedMaterials: Set<String>,
    val repairItems: Map<Material, Int>
) {
    fun isAllowedMaterial(material: Material): Boolean {
        if (material.isAir) return false
        val name = material.name
        if (name in exactAllowedMaterials) return true
        return suffixAllowedMaterials.any { suffix -> name.endsWith(suffix) }
    }

    companion object {
        const val RESOURCE_PATH = "config/destructibles.yml"

        fun load(plugin: JavaPlugin, anchorBarricadeRegions: List<BoundingBox3i>): DestructiblesConfig {
            return parse(loadYaml(plugin, RESOURCE_PATH), anchorBarricadeRegions, StagePlacement(""))
        }

        internal fun parse(yaml: YamlConfiguration, anchorBarricadeRegions: List<BoundingBox3i>, placement: StagePlacement): DestructiblesConfig {
            val repairInterval = yaml.getLong("repair-interval-ticks", 35L).coerceAtLeast(10L)
            val costPerBlock = yaml.getInt("material-cost-per-block", 1).coerceAtLeast(1)
            val includeAnchors = yaml.getBoolean("include-map-anchor-barricades", true)

            val regions = mutableListOf<BoundingBox3i>()
            if (includeAnchors) {
                regions.addAll(anchorBarricadeRegions)
            }
            for (map in yaml.getMapList("regions")) {
                regions.add(
                    placement.shift(BoundingBox3i.of(
                        map.intOf("min-x", 0),
                        map.intOf("min-y", 0),
                        map.intOf("min-z", 0),
                        map.intOf("max-x", 0),
                        map.intOf("max-y", 0),
                        map.intOf("max-z", 0)
                    ))
                )
            }

            val rawMaterials = yaml.getStringList("allowed-materials").ifEmpty {
                listOf("*_FENCE", "*_FENCE_GATE", "*_LOG", "*_WOOD", "*_PLANKS", "*_WALL")
            }
            val exact = mutableSetOf<String>()
            val suffixes = mutableSetOf<String>()
            for (entry in rawMaterials) {
                val upper = entry.trim().uppercase()
                if (upper.startsWith("*")) {
                    suffixes.add(upper.removePrefix("*"))
                } else if (upper.isNotEmpty()) {
                    exact.add(upper)
                }
            }

            val repairItems = linkedMapOf<Material, Int>()
            val repairSection = yaml.getConfigurationSection("repair-items")
            if (repairSection != null) {
                for (key in repairSection.getKeys(false)) {
                    val mat = Material.matchMaterial(key.trim().uppercase()) ?: continue
                    val value = repairSection.getInt(key, 0)
                    if (value > 0) {
                        repairItems[mat] = value
                    }
                }
            } else {
                repairItems[Material.OAK_LOG] = 2
                repairItems[Material.SPRUCE_LOG] = 2
                repairItems[Material.OAK_PLANKS] = 1
                repairItems[Material.STICK] = 1
                repairItems[Material.IRON_NUGGET] = 2
                repairItems[Material.IRON_INGOT] = 4
            }

            return DestructiblesConfig(
                repairIntervalTicks = repairInterval,
                materialCostPerBlock = costPerBlock,
                regions = regions,
                exactAllowedMaterials = exact,
                suffixAllowedMaterials = suffixes,
                repairItems = repairItems
            )
        }

        private fun loadYaml(plugin: JavaPlugin, relativePath: String): YamlConfiguration {
            val targetFile = File(plugin.dataFolder, relativePath)
            if (!targetFile.exists()) {
                targetFile.parentFile?.mkdirs()
                if (plugin.getResource(relativePath) != null) {
                    plugin.saveResource(relativePath, false)
                }
            }
            if (targetFile.exists()) {
                return YamlConfiguration.loadConfiguration(targetFile)
            }
            val stream = plugin.getResource(relativePath)
            return if (stream != null) {
                InputStreamReader(stream, StandardCharsets.UTF_8).use { reader ->
                    YamlConfiguration.loadConfiguration(reader)
                }
            } else {
                YamlConfiguration()
            }
        }

        private fun Map<*, *>.intOf(key: String, default: Int): Int =
            (this[key] as? Number)?.toInt() ?: this[key]?.toString()?.toIntOrNull() ?: default
    }
}
