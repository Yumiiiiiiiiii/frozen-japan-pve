package jp.contest.winter.combat

import jp.contest.winter.core.springDisplay
import jp.contest.winter.display.PropModels
import jp.contest.winter.api.EnemyType
import jp.contest.winter.api.HudService
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.PdcKeys
import jp.contest.winter.api.SessionService
import jp.contest.winter.api.TemperatureService
import jp.contest.winter.api.WeaponHandler
import jp.contest.winter.api.WeaponHudState
import jp.contest.winter.display.DefaultDisplayFacade
import jp.contest.winter.skill.SkillServiceImpl
import jp.contest.winter.ui.hud.HudServiceImpl
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.entity.Player
import org.bukkit.entity.Snowball
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.MainHand
import org.bukkit.persistence.PersistentDataType
import org.bukkit.util.Vector
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * 豆まきマシンガンの純粋ロジック（JUnit 5 単体テスト対象）。
 */
object BeanMachineGunLogic {

    fun isOniBonusTarget(enemyType: EnemyType?): Boolean =
        enemyType == EnemyType.SNOW_ONI || enemyType == EnemyType.ONI_MINION

    fun computeDamage(
        enemyType: EnemyType?,
        baseDamage: Double = CombatBalance.BEAN_BASE_DAMAGE,
        oniMultiplier: Double = CombatBalance.BEAN_ONI_MULTIPLIER
    ): Double {
        if (enemyType == null || !baseDamage.isFinite() || baseDamage <= 0.0) return 0.0
        val mult = if (isOniBonusTarget(enemyType) && oniMultiplier.isFinite() && oniMultiplier > 0.0) {
            oniMultiplier
        } else {
            1.0
        }
        return baseDamage * mult
    }

    /**
     * プレイヤーや味方NPCへの誤射を防ぎ、セッション敵のみをダメージ対象とする。
     */
    fun canDamageTarget(
        targetEnemyType: EnemyType?,
        isPlayer: Boolean,
        isAllyNpc: Boolean
    ): Boolean = targetEnemyType != null && !isPlayer && !isAllyNpc

    /**
     * 発射ベクトルへ小さなランダム拡散角を適用して正規化ベクトルを返す。
     * yawRandom / pitchRandom は [-1.0, 1.0] を想定。
     */
    fun applySpread(
        dx: Double,
        dy: Double,
        dz: Double,
        spreadDegrees: Double,
        yawRandom: Double,
        pitchRandom: Double
    ): Triple<Double, Double, Double> {
        val len = sqrt(dx * dx + dy * dy + dz * dz)
        if (!len.isFinite() || len < 1.0e-8) {
            return Triple(0.0, 0.0, 1.0)
        }
        val fx = dx / len
        val fy = dy / len
        val fz = dz / len

        if (!spreadDegrees.isFinite() || spreadDegrees <= 0.0) {
            return Triple(fx, fy, fz)
        }

        val maxTan = tan(Math.toRadians(spreadDegrees.coerceIn(0.0, 45.0)))
        val yawOffset = yawRandom.coerceIn(-1.0, 1.0) * maxTan
        val pitchOffset = pitchRandom.coerceIn(-1.0, 1.0) * maxTan

        // 右ベクトル = forward × up(0, 1, 0) = (-fz, 0, fx)
        var rx = -fz
        var rz = fx
        val rLen = sqrt(rx * rx + rz * rz)
        if (rLen < 1.0e-6) {
            rx = 1.0
            rz = 0.0
        } else {
            rx /= rLen
            rz /= rLen
        }

        // 上ベクトル = right × forward
        val ux = -rz * fy
        val uy = rz * fx - rx * fz
        val uz = rx * fy

        val ox = fx + rx * yawOffset + ux * pitchOffset
        val oy = fy + uy * pitchOffset
        val oz = fz + rz * yawOffset + uz * pitchOffset
        val oLen = sqrt(ox * ox + oy * oy + oz * oz)
        if (!oLen.isFinite() || oLen < 1.0e-8) {
            return Triple(fx, fy, fz)
        }
        return Triple(ox / oLen, oy / oLen, oz / oLen)
    }

    /**
     * 拡散角を角度範囲内で均等に振ったベクトルを作るヘルパー（テスト用・補助）。
     */
    fun angleOffsetRadians(spreadDegrees: Double, unitRandom: Double): Double =
        Math.toRadians(spreadDegrees.coerceIn(0.0, 45.0)) * unitRandom.coerceIn(-1.0, 1.0)

    fun rotateAroundY(x: Double, z: Double, radians: Double): Pair<Double, Double> {
        val c = cos(radians)
        val s = sin(radians)
        return (x * c - z * s) to (x * s + z * c)
    }
}

/**
 * プレイヤーごとの連射バースト残り時間を管理する純粋トラッカー。
 * 共有 2tick スケジューラから [tick] を呼び出すことで、バニラ右クリック長押し（約4tick間隔）でも
 * 途切れない秒間10発のフルオート連射を実現する。
 */
class BeanBurstTracker {
    private val remainingTicksByPlayer = linkedMapOf<UUID, Long>()

    fun trigger(
        playerId: UUID,
        extensionTicks: Long = CombatBalance.BEAN_BURST_EXTENSION_TICKS
    ) {
        if (extensionTicks <= 0L) return
        val current = remainingTicksByPlayer[playerId] ?: 0L
        remainingTicksByPlayer[playerId] = maxOf(current, extensionTicks)
    }

    /**
     * 共有スケジューラの1ティック分を進め、今回のタイミングで発射すべきプレイヤーID一覧を返す。
     */
    fun tick(deltaTicks: Long = CombatBalance.BEAN_FIRE_INTERVAL_TICKS): List<UUID> {
        if (remainingTicksByPlayer.isEmpty() || deltaTicks <= 0L) return emptyList()
        val shooters = mutableListOf<UUID>()
        val iter = remainingTicksByPlayer.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            val rem = entry.value
            if (rem > 0L) {
                shooters.add(entry.key)
                val nextRem = rem - deltaTicks
                if (nextRem <= 0L) {
                    iter.remove()
                } else {
                    entry.setValue(nextRem)
                }
            } else {
                iter.remove()
            }
        }
        return shooters
    }

    fun isActive(playerId: UUID): Boolean = (remainingTicksByPlayer[playerId] ?: 0L) > 0L

    fun remainingTicks(playerId: UUID): Long = remainingTicksByPlayer[playerId] ?: 0L

    fun stop(playerId: UUID) {
        remainingTicksByPlayer.remove(playerId)
    }

    fun clear() {
        remainingTicksByPlayer.clear()
    }
}

/**
 * 新武器「豆まきマシンガン」ハンドラ。
 * 右クリックで連射ウィンドウを延長し、共有 2tick スケジューラから福豆を秒間10発で高速連射する。
 */
class BeanMachineGunHandler(
    private val sessionService: SessionService,
    private val skillService: SkillServiceImpl,
    private val temperatureService: TemperatureService,
    private val hudService: HudService,
    private val displayFacade: DefaultDisplayFacade
) : WeaponHandler {

    override val weaponItemId: ItemId = ItemId.BEAN_MACHINE_GUN

    private val mm = MiniMessage.miniMessage()
    private val burstTracker = BeanBurstTracker()
    private val activeBeanProjectiles = linkedMapOf<UUID, Int>()
    private val lastDryFireNoticeMillis = mutableMapOf<UUID, Long>()
    private val beanDustOptions = Particle.DustOptions(Color.fromRGB(0xE8C060), 0.7f)
    // 飛ぶ弾は豆1粒の見た目。所持品の「煎り豆」アイコンは升ごとなので使わない
    private val beanDisplayItem: ItemStack by lazy {
        if (PropModels.enabled) PropModels.item("bean_shot") else skillService.createItem(ItemId.ROASTED_BEANS, 1)
    }

    internal fun canFirePrimary(player: Player): Boolean =
        !sessionService.springDisplay && !player.isDead &&
            !temperatureService.isFrozen(player.uniqueId) && !sessionService.isSleeping(player.uniqueId) &&
            checkAmmo(player) != AmmoCheckResult.OUT_OF_AMMO

    private fun checkAmmo(player: Player): AmmoCheckResult =
        CombatLogic.decideAmmoCheck(player.gameMode == GameMode.CREATIVE, skillService.countItem(player, ItemId.ROASTED_BEANS))

    override fun onPrimaryUse(player: Player, itemStack: ItemStack): Boolean {
        if (sessionService.springDisplay) return true
        val id = player.uniqueId
        if (temperatureService.isFrozen(id) || sessionService.isSleeping(id)) {
            burstTracker.stop(id)
            return true
        }

        val check = checkAmmo(player)
        if (check == AmmoCheckResult.OUT_OF_AMMO) {
            burstTracker.stop(id)
            handleDryFire(player)
            return true
        }

        burstTracker.trigger(id, CombatBalance.BEAN_BURST_EXTENSION_TICKS)
        return true
    }

    override fun onSecondaryUse(player: Player, itemStack: ItemStack): Boolean = false

    /**
     * [DefaultDisplayFacade] の共有 2tick ループから呼ばれる連射駆動処理。
     */
    fun tickTwoTick() {
        tickActiveBeanProjectiles()
        val shooters = burstTracker.tick(CombatBalance.BEAN_FIRE_INTERVAL_TICKS)
        if (shooters.isEmpty()) return

        for (playerId in shooters) {
            val player = Bukkit.getPlayer(playerId)
            if (player == null || !player.isOnline || player.isDead) {
                burstTracker.stop(playerId)
                continue
            }
            if (temperatureService.isFrozen(playerId) || sessionService.isSleeping(playerId)) {
                burstTracker.stop(playerId)
                continue
            }
            val heldId = skillService.identifyItem(player.inventory.itemInMainHand)
            if (heldId != weaponItemId) {
                burstTracker.stop(playerId)
                continue
            }
            fireSingleBean(player)
        }
    }

    private fun tickActiveBeanProjectiles() {
        if (activeBeanProjectiles.isEmpty()) return
        val iter = activeBeanProjectiles.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            val proj = Bukkit.getEntity(entry.key)
            val nextRem = entry.value - CombatBalance.BEAN_FIRE_INTERVAL_TICKS.toInt()
            if (proj == null || !proj.isValid || proj.isDead || nextRem <= 0) {
                if (proj != null && proj.isValid && !proj.isDead) {
                    proj.remove()
                }
                iter.remove()
            } else {
                entry.setValue(nextRem)
            }
        }
    }

    private fun fireSingleBean(player: Player) {
        val id = player.uniqueId
        val check = checkAmmo(player)
        if (check == AmmoCheckResult.OUT_OF_AMMO) {
            burstTracker.stop(id)
            handleDryFire(player)
            return
        }
        if (check == AmmoCheckResult.FIRE_CONSUME_ONE) {
            if (!skillService.consumeItem(player, ItemId.ROASTED_BEANS, 1)) {
                burstTracker.stop(id)
                handleDryFire(player)
                return
            }
        }

        val eye = player.eyeLocation
        val dir = eye.direction
        val rng = ThreadLocalRandom.current()
        val (sx, sy, sz) = BeanMachineGunLogic.applySpread(
            dx = dir.x,
            dy = dir.y,
            dz = dir.z,
            spreadDegrees = CombatBalance.BEAN_SPREAD_DEGREES,
            yawRandom = rng.nextDouble(-1.0, 1.0),
            pitchRandom = rng.nextDouble(-1.0, 1.0)
        )
        val velocity = Vector(sx, sy, sz).multiply(CombatBalance.BEAN_PROJECTILE_SPEED)
        val forward = dir.clone().normalize()
        var right = forward.clone().crossProduct(Vector(0.0, 1.0, 0.0))
        if (right.lengthSquared() < 1.0e-6) {
            right = Vector(1.0, 0.0, 0.0)
        } else {
            right.normalize()
        }
        val up = right.clone().crossProduct(forward).normalize()
        val handSign = if (player.mainHand == MainHand.LEFT) -1.0 else 1.0
        val launchLoc = eye.clone()
            .add(forward.clone().multiply(0.95))
            .add(right.clone().multiply(0.28 * handSign))
            .add(up.clone().multiply(-0.16))

        val proj = player.world.spawn(launchLoc, Snowball::class.java) { snowball ->
            snowball.shooter = player
            snowball.velocity = velocity
            snowball.item = beanDisplayItem.clone()
            snowball.isVisibleByDefault = true
            snowball.persistentDataContainer.set(
                PdcKeys.SESSION_ID,
                PersistentDataType.STRING,
                sessionService.sessionId
            )
            snowball.persistentDataContainer.set(
                PdcKeys.PROJECTILE_ID,
                PersistentDataType.STRING,
                CombatBalance.PROJECTILE_BEAN
            )
            snowball.persistentDataContainer.set(
                PdcKeys.WEAPON_ID,
                PersistentDataType.STRING,
                weaponItemId.key
            )
        }

        activeBeanProjectiles[proj.uniqueId] = CombatBalance.BEAN_PROJECTILE_MAX_LIFETIME_TICKS

        val muzzleLoc = eye.clone()
            .add(forward.clone().multiply(1.25))
            .add(right.clone().multiply(0.38 * handSign))
            .add(up.clone().multiply(-0.20))
        val pitch = 1.45f + rng.nextFloat() * 0.25f
        player.world.playSound(player.location, Sound.BLOCK_WOODEN_BUTTON_CLICK_ON, 0.6f, pitch)
        player.world.playSound(player.location, Sound.ENTITY_CHICKEN_EGG, 0.32f, 1.75f + rng.nextFloat() * 0.2f)
        player.world.spawnParticle(Particle.SMOKE, muzzleLoc, 1, 0.05, 0.05, 0.05, 0.01)
        player.world.spawnParticle(Particle.DUST, muzzleLoc, 2, 0.06, 0.06, 0.06, 0.0, beanDustOptions)

        refreshShooterHud(player)
    }

    private fun handleDryFire(player: Player) {
        val now = System.currentTimeMillis()
        player.playSound(player.location, Sound.BLOCK_DISPENSER_FAIL, 0.7f, 1.6f)
        val lastNotice = lastDryFireNoticeMillis[player.uniqueId] ?: 0L
        if (now - lastNotice >= CombatBalance.BEAN_DRY_FIRE_MESSAGE_COOLDOWN_MILLIS) {
            lastDryFireNoticeMillis[player.uniqueId] = now
            player.sendActionBar(
                mm.deserialize("<red>[弾切れ]</red> <yellow>福豆</yellow><gray>がありません！工房で補充しよう。</gray>")
            )
        }
        refreshShooterHud(player)
    }

    private fun refreshShooterHud(player: Player) {
        val impl = hudService as? HudServiceImpl
        if (impl != null) {
            impl.updatePlayerActionBar(player)
        } else {
            hudService.tickUpdate()
        }
    }

    override fun getHudState(player: Player, itemStack: ItemStack): WeaponHudState =
        WeaponHudState(
            weaponId = weaponItemId,
            ammoCount = skillService.countItem(player, ItemId.ROASTED_BEANS),
            cooldownRemainingMillis = 0L,
            cooldownTotalMillis = CombatBalance.BEAN_FIRE_INTERVAL_TICKS * 50L
        )

    override fun resetState(playerId: UUID) {
        burstTracker.stop(playerId)
        lastDryFireNoticeMillis.remove(playerId)
    }

    fun resetAll() {
        burstTracker.clear()
        lastDryFireNoticeMillis.clear()
        activeBeanProjectiles.keys.forEach { projId ->
            val proj = Bukkit.getEntity(projId)
            if (proj != null && proj.isValid && !proj.isDead) {
                proj.remove()
            }
        }
        activeBeanProjectiles.clear()
    }
}
