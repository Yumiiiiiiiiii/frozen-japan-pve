package jp.contest.winter.combat

import jp.contest.winter.api.EnemyType
import jp.contest.winter.display.bettermodel.ModelBridge
import jp.contest.winter.display.bettermodel.NoOpModelBridge
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.LivingEntity
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.util.UUID

class EnemySettingsTest {
    @Test
    fun bundledDefaultsCoverEveryProfileAndScaleBossHealthWithinDefaultServerLimit() {
        val resource = checkNotNull(javaClass.getResourceAsStream("/enemies.yml"))
        val yaml = resource.reader(Charsets.UTF_8).use(YamlConfiguration::loadConfiguration)
        val settings = EnemySettings.parse(yaml)
        assertEquals(EnemyProfile.entries.map { it.key }.toSet() + "spawning-scaling", yaml.getKeys(false))
        assertEquals(PlayerCountScaler(), settings.spawning)
        for (profile in EnemyProfile.entries) {
            assertEquals(profile.defaults, settings[profile])
            assertEquals(profile.defaults.maxHp, settings[profile].maxHp * settings[profile].hpMultiplier(0))
        }
        val boss = settings[EnemyProfile.SNOW_ONI]
        assertEquals(600.0, boss.maxHp)
        assertEquals(1008.0, boss.maxHp * boss.hpMultiplier(4), 1e-6)
        assertEquals(EnemyProfile.BANDIT_FIREWOOD, EnemyProfile.resolve(EnemyType.BANDIT, "winter_bandit_firewood"))
        assertEquals(EnemyProfile.BANDIT_FOOD, EnemyProfile.resolve(EnemyType.BANDIT, "winter_bandit_food"))
    }

    @Test
    fun `冬熊は旧ファイルでも既定の能力を使い設定変更は他の敵に波及しない`() {
        val profile = EnemyProfile.resolve(EnemyType.WINTER_BEAR, "winter_bear")
        assertEquals(EnemyProfile.WINTER_BEAR, profile)
        val yaml = YamlConfiguration().apply { set("winter_bandit.max-hp", 33) }
        val defaults = EnemySettings.parse(yaml)[profile]
        assertEquals(EnemyStats(70.0, 0.25, 6.0, 0.0, kotlin.math.sqrt(0.67 / 43.0),
            kotlin.math.sqrt(5.0 / 43.0), 0.8, 1.0), defaults)
        yaml.set("winter_bear.max-hp", 90)
        yaml.set("winter_bear.player-count-hp-step", 0.5)
        yaml.set("winter_bear.attack-damage", 7.5)
        yaml.set("winter_bear.walk-speed", 0.15)
        yaml.set("winter_bear.run-speed", 0.4)
        yaml.set("winter_bear.knockback-resistance", 0.6)
        yaml.set("winter_bear.scale", 1.25)
        val changed = EnemySettings.parse(yaml)
        assertEquals(EnemyStats(90.0, 0.5, 7.5, 0.0, 0.15, 0.4, 0.6, 1.25), changed[profile])
        assertEquals(180.0, changed[profile].maxHp * changed[profile].hpMultiplier(2))
        assertEquals(33.0, changed[EnemyProfile.BANDIT].maxHp)
        yaml.set("winter_bear.run-speed", Double.NaN)
        assertThrows(IllegalArgumentException::class.java) { EnemySettings.parse(yaml) }
    }

    @Test
    fun editsApplyToTheirOwnProfileAndMalformedValuesAreRejected() {
        val yaml = YamlConfiguration().apply {
            loadFromString("""
                winter_bandit_firewood:
                  max-hp: 50
                  player-count-hp-step: 0.35
                  scale: 1.2
            """.trimIndent())
        }
        val settings = EnemySettings.parse(yaml)
        val bandit = settings[EnemyProfile.BANDIT_FIREWOOD]
        assertEquals(85.0, bandit.maxHp * bandit.hpMultiplier(2), 1e-6)
        assertEquals(1.2, bandit.fallbackScale, 1e-6)
        assertEquals(EnemyProfile.BANDIT.defaults, settings[EnemyProfile.BANDIT])
        yaml.set("winter_bandit_firewood.walk-speed", "broken")
        assertThrows(IllegalArgumentException::class.java) { EnemySettings.parse(yaml) }
    }

    @Test
    fun failedMissingAndClosedTrackersAllLeaveBaseMobVisible() {
        var invisible = false
        val id = UUID.randomUUID()
        val mob = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(LivingEntity::class.java)) { _, method, args ->
            when (method.name) {
                "getUniqueId" -> id
                "isInvisible" -> invisible
                "setInvisible" -> { invisible = args[0] as Boolean; null }
                else -> error(method.name)
            }
        } as LivingEntity

        fun bridge(loaded: Boolean, attached: Boolean, alive: Boolean) = object : ModelBridge by NoOpModelBridge {
            override val isAvailable = true
            override fun isModelLoaded(modelId: String) = loaded
            override fun attachEntityModel(entity: org.bukkit.entity.Entity, modelId: String, scale: Float) = attached
            override fun hasEntityModel(entityId: UUID) = alive
        }

        for (bridge in listOf(NoOpModelBridge, bridge(false, true, true), bridge(true, false, false), bridge(true, true, false))) {
            assertFalse(tryAttachEnemyModel(bridge, mob, "winter_bandit", 1.0f))
            assertFalse(invisible)
        }
        assertTrue(tryAttachEnemyModel(bridge(true, true, true), mob, "winter_bandit", 1.0f))
        assertFalse(invisible)
    }

    @Test
    fun `モデル未読込の間は失敗に数えず、再読み込みで失われたら数え直す`() {
        fun EnemyModelAttachState.ticksUntilReady(): Int {
            var ticks = 0
            while (!ready(2L)) {
                ticks += 2
                assertTrue(ticks <= 40, "再試行されません")
            }
            return ticks
        }
        val state = EnemyModelAttachState()
        assertTrue(state.ready(2L))
        repeat(10) {
            state.failed(modelLoaded = false)
            assertEquals(20, state.ticksUntilReady())
        }
        repeat(EnemyModelAttachState.MAX_FAILURES) { state.failed(modelLoaded = true) }
        assertTrue(state.givenUp)
        assertFalse(state.ready(2L))
        repeat(5) {
            state.lost()
            assertEquals(20, state.ticksUntilReady())
            state.succeeded()
        }
    }
}
