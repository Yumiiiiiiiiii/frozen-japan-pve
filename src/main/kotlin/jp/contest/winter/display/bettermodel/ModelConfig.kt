package jp.contest.winter.display.bettermodel

import jp.contest.winter.api.EnemyType
import org.bukkit.configuration.ConfigurationSection
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.plugin.java.JavaPlugin
import java.io.File
import java.io.InputStreamReader
import java.io.Reader
import java.nio.charset.StandardCharsets
import kotlin.random.Random

/**
 * 敵モデル定義（`config/models.yml` の `enemies.<modelId>`）。
 */
data class EnemyModelDefinition(
    val modelId: String,
    val mouthBone: String? = null,
    val mouthForwardBone: String? = null,
    val mouthHitRadius: Double = 0.35,
    val scale: Double = 1.0,
    val entityScaleOverride: Double? = null,
    val animations: Map<String, String> = emptyMap()
) {
    fun animation(stateKey: String): String? = animations[stateKey]?.takeIf { it.isNotBlank() }
}

/**
 * プロップモデル定義（`config/models.yml` の `props.<modelId>`）。
 */
data class PropModelDefinition(
    val modelId: String,
    val animations: Map<String, String> = emptyMap()
) {
    fun animation(stateKey: String): String? = animations[stateKey]?.takeIf { it.isNotBlank() }
}

/**
 * 敵タイプ別のモデル割り当て（`enemy-bindings.<EnemyType>`）。
 */
data class EnemyBinding(
    val variants: List<Pair<String, Int>>
) {
    fun pickModelId(random: Random = Random.Default): String? {
        val valid = variants.filter { it.first.isNotBlank() && it.second > 0 }
        if (valid.isEmpty()) return null
        if (valid.size == 1) return valid[0].first
        val total = valid.sumOf { it.second }
        var roll = random.nextInt(total)
        for ((modelId, weight) in valid) {
            roll -= weight
            if (roll < 0) return modelId
        }
        return valid.last().first
    }
}

/**
 * `config/models.yml` 全体の型安全設定モデル。
 */
data class ModelConfig(
    val enemyBindings: Map<EnemyType, EnemyBinding> = emptyMap(),
    val propBindings: Map<String, String> = emptyMap(),
    val enemies: Map<String, EnemyModelDefinition> = emptyMap(),
    val props: Map<String, PropModelDefinition> = emptyMap(),
    /** 設置物を ItemDisplay の立体モデルで表示する（false で従来の BlockDisplay）。 */
    val itemProps: Boolean = true
) {
    fun resolveEnemyBinding(type: EnemyType, random: Random = Random.Default): EnemyModelDefinition? {
        val modelId = enemyBindings[type]?.pickModelId(random) ?: return null
        return enemies[modelId]
    }

    fun resolveBoundProp(bindingKey: String): PropModelDefinition? {
        val modelId = propBindings[bindingKey]?.takeIf { it.isNotBlank() } ?: return null
        return props[modelId]
    }

    fun isRegisteredModel(modelId: String): Boolean =
        enemies.containsKey(modelId) || props.containsKey(modelId)

    companion object {
        const val RESOURCE_PATH = "config/models.yml"
        val EMPTY = ModelConfig()
    }
}

object ModelConfigLoader {

    fun load(plugin: JavaPlugin): ModelConfig {
        val file = File(plugin.dataFolder, ModelConfig.RESOURCE_PATH)
        if (!file.exists()) {
            file.parentFile?.mkdirs()
            if (plugin.getResource(ModelConfig.RESOURCE_PATH) != null) {
                plugin.saveResource(ModelConfig.RESOURCE_PATH, false)
            }
        }
        if (file.exists()) {
            val yaml = file.reader(StandardCharsets.UTF_8).use(YamlConfiguration::loadConfiguration)
            // 既存サーバーの雪鬼設定にも、新しい標準アニメーションと大型化デフォルトを補う。
            val boss = yaml.getConfigurationSection("enemies.yukioni")
            if (boss?.getString("model-id") == "yukioni") {
                var dirty = false
                plugin.getResource(ModelConfig.RESOURCE_PATH)?.bufferedReader(StandardCharsets.UTF_8)?.use { reader ->
                    val defaults = YamlConfiguration.loadConfiguration(reader)
                    for (key in listOf("knockback", "stagger")) {
                        val path = "animations." + key
                        if (!boss.contains(path)) {
                            boss.set(path, defaults.getString("enemies.yukioni." + path))
                            dirty = true
                        }
                    }
                    if (!boss.contains("scale")) {
                        boss.set("scale", defaults.getDouble("enemies.yukioni.scale", 1.5))
                        if (boss.getDouble("entity-scale-override", 3.4) == 3.4) {
                            boss.set("entity-scale-override", defaults.getDouble("enemies.yukioni.entity-scale-override", 5.1))
                        }
                        if (boss.getDouble("mouth-hit-radius", 1.85) == 1.85) {
                            boss.set("mouth-hit-radius", defaults.getDouble("enemies.yukioni.mouth-hit-radius", 2.75))
                        }
                        dirty = true
                    }
                }
                if (dirty) {
                    runCatching { yaml.save(file) }
                }
            }
            // 保存の後で補う。補った値はファイルへ書き戻さない。
            plugin.getResource(ModelConfig.RESOURCE_PATH)?.bufferedReader(StandardCharsets.UTF_8)?.use { reader ->
                val filled = fillMissingDefaults(yaml, YamlConfiguration.loadConfiguration(reader))
                if (filled.isNotEmpty()) {
                    plugin.logger.info("models.yml に無い設定を同梱の既定値で補いました: ${filled.joinToString()}")
                }
            }
            return loadFromYaml(yaml, plugin.logger::warning)
        }
        val stream = plugin.getResource(ModelConfig.RESOURCE_PATH) ?: return ModelConfig.EMPTY
        return InputStreamReader(stream, StandardCharsets.UTF_8).use { loadFromReader(it) }
    }

    /**
     * `models.yml` は初回起動時にしか配置されないため、後から追加したモデルの定義は古いファイルに無い。
     * 無い項目と、旧版の空の仮割り当てを [defaults] から補い、補ったパスを返す。ほかの値は変えない。
     * モデルを使わない場合は、定義(`enemies.<id>` / `props.<id>`)を残したまま割り当てを空文字にする。
     */
    fun fillMissingDefaults(yaml: YamlConfiguration, defaults: YamlConfiguration): List<String> {
        val filled = mutableListOf<String>()
        fun copy(path: String) {
            val section = defaults.getConfigurationSection(path)
            if (section == null) {
                yaml.set(path, defaults.get(path))
            } else {
                for ((key, value) in section.getValues(true)) {
                    if (value !is ConfigurationSection) yaml.set("$path.$key", value)
                }
            }
            filled += path
        }
        // 旧版は専用モデルが無い間、割り当てを空文字にしていた。その定義も無いファイルは現在の割り当てへ直す。
        // 定義があるのに空文字なら、管理者が無効にしたものとして残す。
        for ((root, leaf, definitions) in listOf(
            Triple("enemy-bindings", ".model-id", "enemies"),
            Triple("prop-bindings", "", "props")
        )) {
            for (name in defaults.getConfigurationSection(root)?.getKeys(false).orEmpty()) {
                val path = "$root.$name$leaf"
                val bundled = defaults.getString(path)?.takeIf { it.isNotBlank() } ?: continue
                if (yaml.getString(path) == "" && !yaml.contains("$definitions.$bundled")) copy(path)
            }
        }
        for (root in listOf("enemy-bindings", "prop-bindings", "enemies", "props")) {
            val names = defaults.getConfigurationSection(root)?.getKeys(false) ?: continue
            for (name in names) {
                val path = "$root.$name"
                if (!yaml.contains(path)) {
                    copy(path)
                    continue
                }
                // 同じモデルを指す定義には、後から増えたアニメーションだけを足す。
                if (root != "enemies" && root != "props") continue
                if ((yaml.getString("$path.model-id") ?: name) != (defaults.getString("$path.model-id") ?: name)) continue
                val clips = defaults.getConfigurationSection("$path.animations")?.getKeys(false) ?: continue
                for (clip in clips) {
                    if (!yaml.contains("$path.animations.$clip")) copy("$path.animations.$clip")
                }
            }
        }
        return filled
    }

    fun loadFromReader(reader: Reader): ModelConfig =
        loadFromYaml(YamlConfiguration.loadConfiguration(reader))

    fun loadFromYaml(yaml: YamlConfiguration, warn: (String) -> Unit = {}): ModelConfig {
        val enemyBindings = linkedMapOf<EnemyType, EnemyBinding>()
        val bindingsSection = yaml.getConfigurationSection("enemy-bindings")
        if (bindingsSection != null) {
            for (key in bindingsSection.getKeys(false)) {
                val type = runCatching { EnemyType.valueOf(key.uppercase()) }.getOrNull() ?: continue
                val sub = bindingsSection.getConfigurationSection(key)
                if (sub != null) {
                    val variantsList = sub.getMapList("variants")
                    val variants = if (variantsList.isNotEmpty()) {
                        variantsList.mapNotNull { entry ->
                            val id = (entry["model-id"] as? String)?.trim().orEmpty()
                            val weight = (entry["weight"] as? Number)?.toInt() ?: 1
                            if (id.isNotEmpty() && weight > 0) id to weight else null
                        }
                    } else {
                        val single = sub.getString("model-id")?.trim().orEmpty()
                        if (single.isNotEmpty()) listOf(single to 1) else emptyList()
                    }
                    enemyBindings[type] = EnemyBinding(variants)
                } else {
                    val single = bindingsSection.getString(key)?.trim().orEmpty()
                    enemyBindings[type] = EnemyBinding(
                        if (single.isNotEmpty()) listOf(single to 1) else emptyList()
                    )
                }
            }
        }

        val itemProps = yaml.getBoolean("item-props", true)

        val propBindings = linkedMapOf<String, String>()
        val propBindingsSection = yaml.getConfigurationSection("prop-bindings")
        if (propBindingsSection != null) {
            for (key in propBindingsSection.getKeys(false)) {
                val value = propBindingsSection.getString(key)?.trim().orEmpty()
                if (value.isNotEmpty()) {
                    propBindings[key] = value
                }
            }
        }

        val enemies = linkedMapOf<String, EnemyModelDefinition>()
        val enemiesSection = yaml.getConfigurationSection("enemies")
        if (enemiesSection != null) {
            for (key in enemiesSection.getKeys(false)) {
                val sec = enemiesSection.getConfigurationSection(key) ?: continue
                val modelId = sec.getString("model-id")?.trim().takeUnless { it.isNullOrEmpty() } ?: key
                val mouthBone = sec.getString("mouth-bone")?.trim().takeUnless { it.isNullOrEmpty() }
                val mouthForwardBone = sec.getString("mouth-forward-bone")?.trim().takeUnless { it.isNullOrEmpty() }
                val mouthHitRadius = sec.getDouble("mouth-hit-radius", 0.35)
                val modelScale = sec.getDouble("scale", 1.0).takeIf { it.isFinite() && it > 0.0 } ?: 1.0
                val scaleOverride = if (sec.contains("entity-scale-override")) {
                    sec.getDouble("entity-scale-override").takeIf { it > 0.0 }
                } else {
                    null
                }
                val anims = linkedMapOf<String, String>()
                val animSec = sec.getConfigurationSection("animations")
                if (animSec != null) {
                    for (stateKey in animSec.getKeys(false)) {
                        val animName = animSec.getString(stateKey)?.trim().orEmpty()
                        if (animName.isNotEmpty()) {
                            anims[stateKey] = animName
                        }
                    }
                }
                if (modelId == "winter_bear") {
                    anims.putIfAbsent("attack_left", anims["attack"] ?: "attack_left")
                    for (clip in listOf("search_food", "stumble", "zunda_stuck")) anims.putIfAbsent(clip, clip)
                }
                enemies[key] = EnemyModelDefinition(
                    modelId = modelId,
                    mouthBone = mouthBone,
                    mouthForwardBone = mouthForwardBone,
                    mouthHitRadius = mouthHitRadius,
                    scale = modelScale,
                    entityScaleOverride = scaleOverride,
                    animations = anims
                )
            }
        }

        // 旧版の models.yml には冬熊のモデル定義だけがある。
        val bear = EnemyType.WINTER_BEAR
        val binding = enemyBindings[bear]
        if (binding != null) {
            val valid = binding.variants.filter { it.first in enemies }
            if (valid.isEmpty() || valid.size != binding.variants.size) {
                warn("enemy-bindings.WINTER_BEAR の不明なモデルを除外しました")
                if (valid.isEmpty()) enemyBindings.remove(bear) else enemyBindings[bear] = EnemyBinding(valid)
            }
        }
        if ("winter_bear" in enemies) {
            enemyBindings.putIfAbsent(bear, EnemyBinding(listOf("winter_bear" to 1)))
        }

        val props = linkedMapOf<String, PropModelDefinition>()
        val propsSection = yaml.getConfigurationSection("props")
        if (propsSection != null) {
            for (key in propsSection.getKeys(false)) {
                val sec = propsSection.getConfigurationSection(key) ?: continue
                val modelId = sec.getString("model-id")?.trim().takeUnless { it.isNullOrEmpty() } ?: key
                val anims = linkedMapOf<String, String>()
                val animSec = sec.getConfigurationSection("animations")
                if (animSec != null) {
                    for (stateKey in animSec.getKeys(false)) {
                        val animName = animSec.getString(stateKey)?.trim().orEmpty()
                        if (animName.isNotEmpty()) {
                            anims[stateKey] = animName
                        }
                    }
                }
                props[key] = PropModelDefinition(
                    modelId = modelId,
                    animations = anims
                )
            }
        }

        return ModelConfig(
            enemyBindings = enemyBindings,
            propBindings = propBindings,
            enemies = enemies,
            props = props,
            itemProps = itemProps
        )
    }
}
