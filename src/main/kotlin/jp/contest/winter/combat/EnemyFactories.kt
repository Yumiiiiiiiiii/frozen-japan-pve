package jp.contest.winter.combat

import io.papermc.paper.datacomponent.DataComponentTypes
import io.papermc.paper.datacomponent.item.DyedItemColor
import jp.contest.winter.api.EnemyFactory
import jp.contest.winter.api.EnemyType
import jp.contest.winter.api.PdcKeys
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.attribute.Attribute
import org.bukkit.entity.AbstractSkeleton
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Phantom
import org.bukkit.entity.PolarBear
import org.bukkit.entity.Stray
import org.bukkit.entity.Vindicator
import org.bukkit.entity.Zombie
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType

private fun dyedArmor(material: Material, rgb: Int): ItemStack =
    ItemStack.of(material).apply {
        setData(DataComponentTypes.DYED_COLOR, DyedItemColor.dyedItemColor(Color.fromRGB(rgb)))
    }

/**
 * BetterModel 未導入・未設定時のバニラフォールバック装備を付与する。
 */
fun applyVanillaFallbackEquipment(mob: LivingEntity, type: EnemyType) {
    val eq = mob.equipment ?: return
    eq.clear()
    when (type) {
        EnemyType.WINTER_BEAR -> Unit
        EnemyType.BANDIT -> eq.apply {
            setItemInMainHand(ItemStack.of(Material.IRON_AXE))
            setHelmet(dyedArmor(Material.LEATHER_HELMET, 0x2C3E50))
            setChestplate(dyedArmor(Material.LEATHER_CHESTPLATE, 0x34495E))
            setBoots(dyedArmor(Material.LEATHER_BOOTS, 0x2C3E50))
            itemInMainHandDropChance = 0f
            helmetDropChance = 0f
            chestplateDropChance = 0f
            bootsDropChance = 0f
        }
        EnemyType.SNOW_ONI -> {
            val kanabo = ItemStack.of(Material.MACE).apply {
                setData(DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, true)
            }
            eq.apply {
                setItemInMainHand(kanabo)
                setHelmet(ItemStack.of(Material.BLUE_ICE))
                setChestplate(dyedArmor(Material.LEATHER_CHESTPLATE, 0x38C8E8))
                setLeggings(dyedArmor(Material.LEATHER_LEGGINGS, 0x88E8FF))
                setBoots(dyedArmor(Material.LEATHER_BOOTS, 0x2898C8))
                itemInMainHandDropChance = 0f
                helmetDropChance = 0f
                chestplateDropChance = 0f
                leggingsDropChance = 0f
                bootsDropChance = 0f
            }
        }
        EnemyType.ONI_MINION -> eq.apply {
            setItemInMainHand(ItemStack.of(Material.BLUE_ICE))
            setHelmet(ItemStack.of(Material.SNOW_BLOCK))
            setChestplate(dyedArmor(Material.LEATHER_CHESTPLATE, 0xF0F8FF))
            setBoots(dyedArmor(Material.LEATHER_BOOTS, 0xF0F8FF))
            itemInMainHandDropChance = 0f
            helmetDropChance = 0f
            chestplateDropChance = 0f
            bootsDropChance = 0f
        }
    }
}

internal class WinterBearEnemyFactory(
    private val stats: () -> EnemyStats
) : EnemyFactory {
    override fun spawn(location: Location, sessionId: String, difficultyScale: Double): LivingEntity {
        return requireNotNull(location.world).spawn(location, PolarBear::class.java) { mob ->
            mob.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
            mob.persistentDataContainer.set(PdcKeys.ENEMY_TYPE, PersistentDataType.STRING, EnemyType.WINTER_BEAR.name)
            mob.setAdult()
            mob.removeWhenFarAway = false
            mob.isPersistent = false
            mob.canPickupItems = false
            mob.isSilent = true
            stats().applyTo(mob, difficultyScale)
            mob.getAttribute(Attribute.FOLLOW_RANGE)?.baseValue = 16.0
            mob.getAttribute(Attribute.STEP_HEIGHT)?.baseValue = 1.0
        }
    }
}

/**
 * 吹雪の野盗（`EnemyType.BANDIT`）ファクトリ。
 * 防寒装備を着せた Vindicator ベース。
 */
internal class BanditEnemyFactory(
    private val stats: () -> EnemyStats
) : EnemyFactory {
    override fun spawn(location: Location, sessionId: String, difficultyScale: Double): LivingEntity {
        val world = requireNotNull(location.world) { "Bandit spawn location has no world" }
        return world.spawn(location, Vindicator::class.java) { mob ->
            mob.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
            mob.persistentDataContainer.set(PdcKeys.ENEMY_TYPE, PersistentDataType.STRING, EnemyType.BANDIT.name)
            mob.removeWhenFarAway = false
            mob.isPersistent = false
            mob.canPickupItems = false
            mob.isPatrolLeader = false
            mob.setCanJoinRaid(false)

            stats().applyTo(mob, difficultyScale)
            mob.getAttribute(Attribute.FOLLOW_RANGE)?.baseValue = 80.0

            applyVanillaFallbackEquipment(mob, EnemyType.BANDIT)
        }
    }
}

/**
 * アンデッド系ベースエンティティの日光燃焼を完全に無効化する。
 */
internal fun configureUndeadDaylightImmunity(entity: LivingEntity) {
    when (entity) {
        is Zombie -> entity.setShouldBurnInDay(false)
        is AbstractSkeleton -> entity.setShouldBurnInDay(false)
        is Phantom -> entity.setShouldBurnInDay(false)
    }
}

internal fun configureSnowOniEntity(
    mob: Zombie,
    sessionId: String,
    stats: EnemyStats,
    difficultyScale: Double,
    tuning: CombatTuning = CombatTuning.DEFAULT
) {
    mob.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
    mob.persistentDataContainer.set(PdcKeys.ENEMY_TYPE, PersistentDataType.STRING, EnemyType.SNOW_ONI.name)
    mob.setAdult()
    mob.isSilent = true
    configureUndeadDaylightImmunity(mob)
    mob.setCanBreakDoors(false)
    mob.removeWhenFarAway = false
    mob.isPersistent = false
    mob.canPickupItems = false

    mob.getAttribute(Attribute.STEP_HEIGHT)?.baseValue = tuning.snowOniStepHeight
    stats.applyTo(mob, difficultyScale)
    mob.getAttribute(Attribute.FOLLOW_RANGE)?.baseValue = 96.0

    applyVanillaFallbackEquipment(mob, EnemyType.SNOW_ONI)
}

internal fun configureOniMinionEntity(
    mob: Stray,
    sessionId: String,
    stats: EnemyStats,
    difficultyScale: Double
) {
    mob.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
    mob.persistentDataContainer.set(PdcKeys.ENEMY_TYPE, PersistentDataType.STRING, EnemyType.ONI_MINION.name)
    configureUndeadDaylightImmunity(mob)
    mob.removeWhenFarAway = false
    mob.isPersistent = false
    mob.canPickupItems = false

    stats.applyTo(mob, difficultyScale)
    mob.getAttribute(Attribute.FOLLOW_RANGE)?.baseValue = 80.0

    applyVanillaFallbackEquipment(mob, EnemyType.ONI_MINION)
}

/**
 * 第3節ボス「雪鬼」（`EnemyType.SNOW_ONI`）ファクトリ。
 * 大型化した Zombie ベース（バニラ音声完全消去・日光燃焼無効）。
 */
internal class SnowOniEnemyFactory(
    private val stats: () -> EnemyStats,
    private val tuningProvider: () -> CombatTuning = { CombatTuning.DEFAULT }
) : EnemyFactory {
    override fun spawn(location: Location, sessionId: String, difficultyScale: Double): LivingEntity {
        val world = requireNotNull(location.world) { "SnowOni spawn location has no world" }
        return world.spawn(location, Zombie::class.java) { mob ->
            configureSnowOniEntity(mob, sessionId, stats(), difficultyScale, tuningProvider())
        }
    }
}

/**
 * 雪鬼の子分（`EnemyType.ONI_MINION`）ファクトリ。
 * 小型・高速の Stray ベース。近接武器（青い氷）を持たせて拠点突撃型にする。
 */
internal class OniMinionEnemyFactory(
    private val stats: () -> EnemyStats
) : EnemyFactory {
    override fun spawn(location: Location, sessionId: String, difficultyScale: Double): LivingEntity {
        val world = requireNotNull(location.world) { "OniMinion spawn location has no world" }
        return world.spawn(location, Stray::class.java) { mob ->
            configureOniMinionEntity(mob, sessionId, stats(), difficultyScale)
        }
    }
}
