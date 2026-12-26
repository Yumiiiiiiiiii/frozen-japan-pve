package jp.contest.winter.combat

import jp.contest.winter.core.springDisplay
import jp.contest.winter.api.HudService
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.PdcKeys
import jp.contest.winter.api.SessionService
import jp.contest.winter.api.SkillService
import jp.contest.winter.api.TemperatureService
import jp.contest.winter.api.WeaponHandler
import jp.contest.winter.api.WeaponHudState
import jp.contest.winter.api.WeaponRegistry
import jp.contest.winter.display.DefaultDisplayFacade
import jp.contest.winter.skill.SkillServiceImpl
import jp.contest.winter.ui.hud.HudServiceImpl
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Color
import org.bukkit.FluidCollisionMode
import org.bukkit.attribute.Attribute
import org.bukkit.entity.Entity
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.entity.Interaction
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.entity.Snowball
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityShootBowEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerItemHeldEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.MainHand
import org.bukkit.persistence.PersistentDataType
import org.bukkit.util.Vector
import java.util.UUID

typealias MochiLauncherWeaponHandler = MochiLauncherHandler

/**
 * 第1号武器「お餅ランチャー」ハンドラ。
 * つきたて餅を消費して白い餅弾を発射し、命中時に伸びる餅アンカーで敵を拘束する。
 */
class MochiLauncherHandler(
    private val sessionService: SessionService,
    private val skillService: SkillServiceImpl,
    private val temperatureService: TemperatureService,
    private val hudService: HudService,
    private val displayFacade: DefaultDisplayFacade,
    private val shockwave: (Player, MochiAmmoType) -> Unit
) : WeaponHandler {

    override val weaponItemId: ItemId = ItemId.MOCHI_LAUNCHER

    private val mm = MiniMessage.miniMessage()
    private val lastShockwaveMillis = mutableMapOf<UUID, Long>()
    private val lastFiredMillis = mutableMapOf<UUID, Long>()
    private val lastDryFireNoticeMillis = mutableMapOf<UUID, Long>()
    private val preferredAmmoByPlayer = mutableMapOf<UUID, MochiAmmoType>()

    internal fun canFirePrimary(player: Player): Boolean =
        !sessionService.springDisplay && !player.isDead && !player.isSneaking &&
            !temperatureService.isFrozen(player.uniqueId) && !sessionService.isSleeping(player.uniqueId) &&
            CombatLogic.canFireWeapon(System.currentTimeMillis(), lastFiredMillis[player.uniqueId]) &&
            selectAmmo(player).ammoType != null

    private fun selectAmmo(player: Player): MochiAmmoSelection {
        val preferred = preferredAmmoByPlayer[player.uniqueId] ?: MochiAmmoType.FRESH
        val freshCount = skillService.countItem(player, ItemId.FRESH_MOCHI)
        val roastedCount = skillService.countItem(player, ItemId.ROASTED_MOCHI)
        val zundaCount = skillService.countItem(player, ItemId.ZUNDA_MOCHI)
        return CombatLogic.selectMochiAmmo(
            isCreative = player.gameMode == GameMode.CREATIVE,
            preferred = preferred,
            freshCount = freshCount,
            roastedCount = roastedCount,
            zundaCount = zundaCount
        )
    }

    override fun onPrimaryUse(player: Player, itemStack: ItemStack): Boolean {
        if (sessionService.springDisplay) return true
        val id = player.uniqueId
        if (temperatureService.isFrozen(id)) {
            WeaponDebug.log(player, FireResult.FROZEN)
            return true
        }
        if (sessionService.isSleeping(id)) {
            WeaponDebug.log(player, FireResult.SLEEPING)
            return true
        }

        // スニーク右クリックで「つきたて餅 → 焼き餅 → ずんだ餅」を循環切替
        if (player.isSneaking) {
            val current = preferredAmmoByPlayer[id] ?: MochiAmmoType.FRESH
            val next = CombatLogic.nextAmmoType(current)
            preferredAmmoByPlayer[id] = next
            val pitch = when (next) {
                MochiAmmoType.FRESH -> 0.95f
                MochiAmmoType.ROASTED -> 1.30f
                MochiAmmoType.ZUNDA -> 1.50f
            }
            player.playSound(player.location, Sound.UI_BUTTON_CLICK, 0.8f, pitch)
            val ammoCount = skillService.countItem(player, next.itemId)
            val msg = when (next) {
                MochiAmmoType.FRESH -> "<white>[弾種切替]</white> <gray>つきたて餅</gray> <dark_gray>(×$ammoCount)</dark_gray>"
                MochiAmmoType.ROASTED -> "<gold>[弾種切替]</gold> <yellow>焼き餅弾</yellow> <dark_gray>(×$ammoCount)</dark_gray>"
                MochiAmmoType.ZUNDA -> "<green>[弾種切替]</green> <lime>ずんだ餅弾</lime> <dark_gray>(×$ammoCount)</dark_gray>"
            }
            player.sendActionBar(mm.deserialize(msg))
            refreshShooterHud(player)
            return true
        }

        val now = System.currentTimeMillis()
        if (!CombatLogic.canFireWeapon(now, lastFiredMillis[id])) {
            WeaponDebug.log(player, FireResult.COOLDOWN)
            return true
        }

        val selection = selectAmmo(player)
        if (selection.check == AmmoCheckResult.OUT_OF_AMMO || selection.ammoType == null) {
            WeaponDebug.log(player, FireResult.NO_AMMO)
            player.playSound(player.location, Sound.BLOCK_DISPENSER_FAIL, 0.9f, 1.35f)
            player.playSound(player.location, Sound.UI_BUTTON_CLICK, 0.7f, 0.8f)
            val lastNotice = lastDryFireNoticeMillis[id] ?: 0L
            if (now - lastNotice >= CombatBalance.DRY_FIRE_MESSAGE_COOLDOWN_MILLIS) {
                lastDryFireNoticeMillis[id] = now
                player.sendMessage(
                    mm.deserialize("<red>[弾切れ]</red> <gray>つきたて餅・焼き餅弾・ずんだ餅弾がありません！大鍋で補充しよう。</gray>")
                )
            }
            refreshShooterHud(player)
            return true
        }

        val ammoType = selection.ammoType
        if (selection.check == AmmoCheckResult.FIRE_CONSUME_ONE) {
            if (!skillService.consumeItem(player, ammoType.itemId, 1)) {
                WeaponDebug.log(player, FireResult.AMMO_CONSUME_FAILED)
                return true
            }
        }

        lastFiredMillis[id] = now
        player.setCooldown(itemStack.type, CombatBalance.MOCHI_COOLDOWN_TICKS)

        val eye = player.eyeLocation
        val forward = eye.direction.clone().normalize()
        var right = forward.clone().crossProduct(Vector(0.0, 1.0, 0.0))
        if (right.lengthSquared() < 1.0e-6) {
            right = Vector(1.0, 0.0, 0.0)
        } else {
            right.normalize()
        }
        val up = right.clone().crossProduct(forward).normalize()
        val handSign = if (player.mainHand == MainHand.LEFT) -1.0 else 1.0
        val velocity = forward.clone().multiply(CombatBalance.MOCHI_PROJECTILE_SPEED)
        val launchLoc = eye.clone()
            .add(forward.clone().multiply(0.95))
            .add(right.clone().multiply(0.28 * handSign))
            .add(up.clone().multiply(-0.16))
        // クライアントにバニラ雪玉／アイテム餅を出さずモデル表示のみにするため、スポーン前から非表示に設定する
        val snowball = player.world.spawn(launchLoc, Snowball::class.java) { proj ->
            proj.shooter = player
            proj.velocity = velocity
            proj.isVisibleByDefault = false
            proj.persistentDataContainer.set(
                PdcKeys.SESSION_ID,
                PersistentDataType.STRING,
                sessionService.sessionId
            )
            proj.persistentDataContainer.set(
                PdcKeys.PROJECTILE_ID,
                PersistentDataType.STRING,
                CombatBalance.PROJECTILE_MOCHI
            )
            proj.persistentDataContainer.set(
                PdcKeys.WEAPON_ID,
                PersistentDataType.STRING,
                weaponItemId.key
            )
            proj.persistentDataContainer.set(
                CombatBalance.KEY_MOCHI_SHOOTER_TYPE,
                PersistentDataType.STRING,
                MochiShooterType.PLAYER.name
            )
            proj.persistentDataContainer.set(
                CombatBalance.KEY_MOCHI_AMMO_TYPE,
                PersistentDataType.STRING,
                ammoType.name
            )
        }

        when (ammoType) {
            MochiAmmoType.ROASTED -> {
                displayFacade.attachProjectileDisplay(
                    projectile = snowball,
                    blockData = Material.SHROOMLIGHT.createBlockData(),
                    scale = 0.30f,
                    sessionId = sessionService.sessionId,
                    trailSnow = false,
                    trailFlame = true,
                    trailZunda = false,
                    modelBindingKey = "mochi_projectile_roasted"
                )
            }
            MochiAmmoType.ZUNDA -> {
                displayFacade.attachProjectileDisplay(
                    projectile = snowball,
                    blockData = Material.SLIME_BLOCK.createBlockData(),
                    scale = 0.30f,
                    sessionId = sessionService.sessionId,
                    trailSnow = false,
                    trailFlame = false,
                    trailZunda = true,
                    modelBindingKey = null,
                    propName = "zunda_shot"
                )
            }
            MochiAmmoType.FRESH -> {
                displayFacade.attachProjectileDisplay(
                    projectile = snowball,
                    blockData = Material.WHITE_CONCRETE.createBlockData(),
                    scale = 0.28f,
                    sessionId = sessionService.sessionId,
                    trailSnow = true,
                    trailFlame = false,
                    trailZunda = false,
                    modelBindingKey = "mochi_projectile_fresh"
                )
            }
        }

        // 「ポンッ！」発射SEとマズルエフェクト（一人称視点の銃口位置へ合わせる）
        val muzzleLoc = eye.clone()
            .add(forward.clone().multiply(1.25))
            .add(right.clone().multiply(0.38 * handSign))
            .add(up.clone().multiply(-0.20))
        player.world.playSound(player.location, Sound.ENTITY_CHICKEN_EGG, 1.0f, 0.78f)
        player.world.playSound(player.location, Sound.ENTITY_SNOWBALL_THROW, 0.85f, 1.15f)
        when (ammoType) {
            MochiAmmoType.ROASTED -> {
                player.world.playSound(player.location, Sound.ENTITY_BLAZE_SHOOT, 0.45f, 1.5f)
                player.world.spawnParticle(Particle.FLAME, muzzleLoc, 5, 0.06, 0.06, 0.06, 0.015)
                player.world.spawnParticle(Particle.SMOKE, muzzleLoc, 3, 0.05, 0.05, 0.05, 0.01)
            }
            MochiAmmoType.ZUNDA -> {
                player.world.playSound(player.location, Sound.ENTITY_SLIME_SQUISH, 0.65f, 1.25f)
                player.world.spawnParticle(
                    Particle.DUST,
                    muzzleLoc,
                    6,
                    0.06,
                    0.06,
                    0.06,
                    0.0,
                    Particle.DustOptions(Color.fromRGB(0x88E040), 1.0f)
                )
                player.world.spawnParticle(Particle.ITEM_SLIME, muzzleLoc, 4, 0.06, 0.06, 0.06, 0.015)
            }
            MochiAmmoType.FRESH -> {
                player.world.spawnParticle(Particle.CLOUD, muzzleLoc, 4, 0.06, 0.06, 0.06, 0.015)
            }
        }

        WeaponDebug.log(player, if (snowball.isValid) FireResult.FIRED else FireResult.PROJECTILE_SPAWN_FAILED)
        refreshShooterHud(player)
        return true
    }

    private fun refreshShooterHud(player: Player) {
        val impl = hudService as? HudServiceImpl
        if (impl != null) {
            impl.updatePlayerActionBar(player)
        } else {
            hudService.tickUpdate()
        }
    }

    override fun onSecondaryUse(player: Player, itemStack: ItemStack): Boolean {
        if (sessionService.springDisplay) return true
        val id = player.uniqueId
        if (temperatureService.isFrozen(id) || sessionService.isSleeping(id)) return true
        val now = System.currentTimeMillis()
        val remaining = EnemyTactics.SHOCKWAVE_COOLDOWN_MS - (now - (lastShockwaveMillis[id] ?: 0L))
        if (remaining > 0L) {
            val seconds = (remaining + 999L) / 1000L
            player.sendActionBar(mm.deserialize("<yellow>どすこい餅衝撃波の再使用まで $seconds 秒</yellow>"))
            return true
        }
        val ammo = MochiShockwave.selectAmmo(preferredAmmoByPlayer[id] ?: MochiAmmoType.FRESH) {
            skillService.countItem(player, it.itemId)
        }
        if (ammo == null || !skillService.consumeItem(player, ammo.itemId, 1)) {
            player.sendActionBar(mm.deserialize("<red>どすこい餅衝撃波の弾切れです。</red>"))
            player.playSound(player.location, Sound.BLOCK_DISPENSER_FAIL, 0.7f, 1.2f)
            return true
        }
        lastShockwaveMillis[id] = now
        shockwave(player, ammo)
        refreshShooterHud(player)
        val effect = MochiShockwave.forAmmo(ammo)
        player.sendActionBar(mm.deserialize("<gold>どすこい餅衝撃波</gold> <white>・${effect.label}</white>"))
        return true
    }

    internal fun selectedAmmo(player: Player, fresh: Int, roasted: Int, zunda: Int): MochiAmmoType? =
        CombatLogic.selectMochiAmmo(
            isCreative = player.gameMode == GameMode.CREATIVE,
            preferred = preferredAmmoByPlayer[player.uniqueId] ?: MochiAmmoType.FRESH,
            freshCount = fresh,
            roastedCount = roasted,
            zundaCount = zunda
        ).ammoType

    internal fun remainingMillis(player: Player): Long =
        CombatLogic.computeCooldownRemainingMillis(System.currentTimeMillis(), lastFiredMillis[player.uniqueId])

    override fun getHudState(player: Player, itemStack: ItemStack): WeaponHudState {
        val ammoCount = skillService.countItem(player, ItemId.FRESH_MOCHI) +
            skillService.countItem(player, ItemId.ROASTED_MOCHI) +
            skillService.countItem(player, ItemId.ZUNDA_MOCHI)
        val remaining = remainingMillis(player)
        return WeaponHudState(
            weaponId = weaponItemId,
            ammoCount = ammoCount,
            cooldownRemainingMillis = remaining,
            cooldownTotalMillis = CombatBalance.MOCHI_COOLDOWN_MILLIS
        )
    }

    override fun resetState(playerId: UUID) {
        lastShockwaveMillis.remove(playerId)
        lastFiredMillis.remove(playerId)
        lastDryFireNoticeMillis.remove(playerId)
        preferredAmmoByPlayer.remove(playerId)
    }

    fun resetAll() {
        lastShockwaveMillis.clear()
        lastFiredMillis.clear()
        lastDryFireNoticeMillis.clear()
        preferredAmmoByPlayer.clear()
    }
}

/**
 * 登録済み武器の右クリック/左クリック入力を [WeaponRegistry] へ委譲するリスナー。
 * クロスボウのバニラ装填動作を抑制しつつ、設置物 Interaction への操作は妨げない。
 */
class WeaponUseListener(
    private val weaponRegistry: WeaponRegistry,
    private val skillService: SkillService,
    private val isAttributedWeaponDamage: () -> Boolean,
    private val handleHearthRightClick: (PlayerInteractEvent) -> Boolean
) : Listener {

    @EventHandler(priority = EventPriority.HIGH)
    fun onPlayerInteract(event: PlayerInteractEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        val player = event.player
        if ((event.action == Action.RIGHT_CLICK_AIR || event.action == Action.RIGHT_CLICK_BLOCK) &&
            handleHearthRightClick(event)) return
        val handler = weaponRegistry.resolveHeldWeapon(player) ?: return
        val item = ensureUpToDateBaseMaterial(player, player.inventory.itemInMainHand, handler.weaponItemId)

        when (event.action) {
            Action.RIGHT_CLICK_AIR, Action.RIGHT_CLICK_BLOCK -> {
                event.setUseItemInHand(Event.Result.DENY)
                // 手の届く位置に見えている救助・鍋・布団などの操作対象を優先する
                if (aimsAtOperableInteraction(player)) {
                    WeaponDebug.log(player, FireResult.INTERACTION_BLOCKED)
                    return
                }

                if (handler.onPrimaryUse(player, item)) {
                    event.isCancelled = true
                }
            }
            Action.LEFT_CLICK_AIR, Action.LEFT_CLICK_BLOCK -> {
                if (handler.onSecondaryUse(player, item)) {
                    event.isCancelled = true
                }
            }
            else -> Unit
        }
    }

    /**
     * 設備側がクリックを処理しなかった場合は射撃へ回す。
     */
    @EventHandler(priority = EventPriority.HIGH)
    fun onStationEntity(event: PlayerInteractEntityEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        val station = event.rightClicked as? Interaction ?: return
        if (event.isCancelled || !WeaponAim.yieldsToWeapon(stationTypeOf(station))) return
        val player = event.player
        val handler = weaponRegistry.resolveHeldWeapon(player) ?: return
        event.isCancelled = true
        val item = ensureUpToDateBaseMaterial(player, player.inventory.itemInMainHand, handler.weaponItemId)
        handler.onPrimaryUse(player, item)
    }

    /**
     * 視線が最初に当たるものが操作対象の Interaction かどうか。
     * 手の届く距離より遠いもの、ブロックの陰にあるものは数えない。
     */
    private fun aimsAtOperableInteraction(player: Player): Boolean {
        val reach = player.getAttribute(Attribute.ENTITY_INTERACTION_RANGE)?.value ?: DEFAULT_REACH
        val eye = player.eyeLocation
        val hit = player.world.rayTrace(eye, eye.direction, reach, FluidCollisionMode.NEVER, true, 0.0) {
            it is Interaction && !WeaponAim.yieldsToWeapon(stationTypeOf(it))
        }
        return hit?.hitEntity != null
    }

    private fun stationTypeOf(entity: Entity): String? =
        entity.persistentDataContainer.get(PdcKeys.STATION_TYPE, PersistentDataType.STRING)

    @EventHandler(ignoreCancelled = true)
    fun onLauncherMelee(event: EntityDamageByEntityEvent) {
        if (event.entity !is LivingEntity || event.cause != EntityDamageEvent.DamageCause.ENTITY_ATTACK ||
            isAttributedWeaponDamage()) return
        val player = event.damager as? Player ?: return
        val handler = weaponRegistry.resolveHeldWeapon(player) ?: return
        if (handler.weaponItemId != ItemId.MOCHI_LAUNCHER) return
        if (handler.onSecondaryUse(player, player.inventory.itemInMainHand)) event.isCancelled = true
    }

    @EventHandler
    fun onItemHeld(event: PlayerItemHeldEvent) {
        val player = event.player
        val newItem = player.inventory.getItem(event.newSlot) ?: return
        val itemId = skillService.identifyItem(newItem) ?: return
        if (weaponRegistry.getHandler(itemId) == null) return
        if (newItem.type != itemId.baseMaterial) {
            player.inventory.setItem(event.newSlot, skillService.createItem(itemId, newItem.amount))
        }
    }

    private fun ensureUpToDateBaseMaterial(player: Player, item: ItemStack, expectedId: ItemId): ItemStack {
        if (item.type == expectedId.baseMaterial) return item
        val migrated = skillService.createItem(expectedId, item.amount)
        player.inventory.setItemInMainHand(migrated)
        return migrated
    }

    private companion object {
        const val DEFAULT_REACH = 3.0
    }

    @EventHandler
    fun onShootBow(event: EntityShootBowEvent) {
        val itemId = skillService.identifyItem(event.bow)
        if (itemId == ItemId.MOCHI_LAUNCHER || itemId == ItemId.BEAN_MACHINE_GUN) {
            event.isCancelled = true
        }
    }
}
