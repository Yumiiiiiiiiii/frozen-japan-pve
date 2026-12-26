package jp.contest.winter.cooking

import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.PdcKeys
import jp.contest.winter.ui.hud.UiGlyphs
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import jp.contest.winter.display.PropModels
import kotlin.math.PI
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Display
import org.bukkit.entity.ItemDisplay
import org.bukkit.entity.Entity
import org.bukkit.entity.Interaction
import org.bukkit.entity.TextDisplay
import org.bukkit.persistence.PersistentDataType
import org.bukkit.util.Transformation
import org.joml.Quaternionf
import org.joml.Vector3f

/**
 * 臼のフォールバックモデルと操作・状態表示。ワールド切替時に状態から再描画する。
 */
class MochiUsuView(val anchor: AnchorPoint, private val spring: Boolean = false) {
    private val mm = MiniMessage.miniMessage()
    private val entities = mutableListOf<Entity>()
    private var interaction: Interaction? = null
    private var statusDisplay: TextDisplay? = null
    private var mochi: Display? = null
    private var malletHandle: BlockDisplay? = null
    private var malletHead: BlockDisplay? = null
    private var mallet: ItemDisplay? = null
    private var liftMalletAt: Long? = null
    private var lastRenderedKey: StatusKey? = null
    private var lastMochiProgress: Double? = null

    private data class StatusKey(
        val status: MochiUsuStatus,
        val phase: MochiUsuPhase,
        val progressPercent: Int,
        val combo: Int,
        val just: Boolean,
        val cooperative: Boolean,
        val amount: Int
    )

    fun spawn(world: World, sessionId: String, state: MochiUsuState, now: Long) {
        val loc = anchor.toLocation(world).apply {
            yaw = 0f
            pitch = 0f
        }
        if (PropModels.enabled) {
            spawnProp(loc, sessionId, "usu")
            mochi = spawnProp(loc, sessionId, "mochi_lump")
            mallet = spawnProp(loc, sessionId, "kine")
            moveMallet(raised = true, duration = 0)
        } else {
            spawnBlock(loc, sessionId, Material.SPRUCE_LOG, Vector3f(-0.39f, 0f, -0.39f), Vector3f(0.78f, 0.29f, 0.78f))
            spawnBlock(loc, sessionId, Material.BARREL, Vector3f(-0.57f, 0.26f, -0.57f), Vector3f(1.14f, 0.43f, 1.14f))
            // 樽の縁を4片で覆い、中央に白餅が見えるくぼみを作る。
            for (side in listOf(-0.57f, 0.43f)) {
                spawnBlock(loc, sessionId, Material.STRIPPED_SPRUCE_WOOD, Vector3f(side, 0.67f, -0.57f), Vector3f(0.14f, 0.14f, 1.14f))
                spawnBlock(loc, sessionId, Material.STRIPPED_SPRUCE_WOOD, Vector3f(-0.43f, 0.67f, side), Vector3f(0.86f, 0.14f, 0.14f))
            }
            mochi = spawnBlock(loc, sessionId, Material.SNOW_BLOCK, Vector3f(), Vector3f(1f))
            malletHandle = spawnBlock(loc, sessionId, Material.STRIPPED_SPRUCE_WOOD, Vector3f(), Vector3f(1f))
            malletHead = spawnBlock(loc, sessionId, Material.DARK_OAK_WOOD, Vector3f(), Vector3f(1f))
            moveMallet(raised = true, duration = 0)
        }

        interaction = world.spawn(loc, Interaction::class.java) { entity ->
            entity.interactionWidth = 1.18f
            entity.interactionHeight = 1.0f
            entity.isResponsive = true
            track(entity, sessionId)
        }
        statusDisplay = world.spawn(loc.clone().add(0.0, 1.95, 0.0), TextDisplay::class.java) { display ->
            display.billboard = Display.Billboard.VERTICAL
            display.setDefaultBackground(false)
            display.backgroundColor = Color.fromARGB(0, 0, 0, 0)
            display.viewRange = 0.3f
            display.lineWidth = 280
            display.isShadowed = true
            display.brightness = Display.Brightness(15, 15)
            display.transformation = Transformation(
                Vector3f(), Quaternionf(), Vector3f(1.25f), Quaternionf()
            )
            track(display, sessionId)
        }
        update(state, now)
    }

    fun despawn() {
        entities.forEach { it.remove() }
        entities.clear()
        interaction = null
        statusDisplay = null
        mochi = null
        malletHandle = null
        malletHead = null
        mallet = null
        liftMalletAt = null
        lastRenderedKey = null
        lastMochiProgress = null
    }

    fun owns(entity: Entity): Boolean = interaction?.uniqueId == entity.uniqueId

    fun update(state: MochiUsuState, now: Long) {
        val liftAt = liftMalletAt
        if (liftAt != null && now >= liftAt) {
            moveMallet(raised = true, duration = 5)
            liftMalletAt = null
        }

        val progress = if (state.status == MochiUsuStatus.IDLE) -1.0 else state.progress
        if (lastMochiProgress != progress) {
            val size = if (progress < 0) 0.01f else 0.23f + 0.52f * progress.toFloat()
            val height = if (progress < 0) 0.55f else 0.695f
            mochi?.apply {
                interpolationDelay = 0
                interpolationDuration = if (lastMochiProgress == null) 0 else 5
                transformation = if (this is ItemDisplay) {
                    // モデルは幅10px・原点が底面。臼のくぼみ（幅11px・床9px）に収まる大きさで育てる
                    val grown = if (progress < 0) 0.01f else 0.66f + 0.40f * progress.toFloat()
                    PropModels.transform(Vector3f(0f, 0.57f, 0f), scale = Vector3f(grown, grown, grown))
                } else {
                    Transformation(
                        Vector3f(-size / 2, height, -size / 2),
                        Quaternionf(),
                        Vector3f(size, size * 0.28f, size),
                        Quaternionf()
                    )
                }
            }
            lastMochiProgress = progress
        }

        val key = StatusKey(
            state.status, state.phase, state.progressPercent, state.combo,
            state.isJustWindow(now), state.isCooperationVisible(now), state.completedAmount
        )
        if (lastRenderedKey == key) return
        statusDisplay?.text(renderStatus(key, state.progress))
        lastRenderedKey = key
    }

    fun playHit(now: Long, phase: MochiUsuPhase) {
        val loc = interaction?.location?.add(0.0, 0.88, 0.0) ?: return
        if (phase == MochiUsuPhase.POUND) {
            moveMallet(raised = false, duration = 3)
            liftMalletAt = now + 10
            loc.world.playSound(loc, Sound.BLOCK_WOOD_HIT, 1.0f, 0.65f)
        } else {
            loc.world.playSound(loc, Sound.BLOCK_HONEY_BLOCK_PLACE, 0.8f, 1.3f)
        }
        loc.world.spawnParticle(Particle.SNOWFLAKE, loc, 12, 0.25, 0.10, 0.25, 0.02)
    }

    fun playComplete() {
        val loc = interaction?.location?.add(0.0, 1.0, 0.0) ?: return
        loc.world.playSound(loc, Sound.BLOCK_BELL_USE, 0.9f, 1.35f)
        loc.world.spawnParticle(Particle.END_ROD, loc, 18, 0.34, 0.32, 0.34, 0.04)
    }

    private fun renderStatus(key: StatusKey, progress: Double): Component {
        if (spring) return mm.deserialize("<gold><bold>餅つき臼</bold></gold>")
        val title = when (key.status) {
            MochiUsuStatus.IDLE -> "<gold><bold>餅つき臼</bold></gold> <gray>右クリックで材料を投入</gray>"
            MochiUsuStatus.POUNDING -> when (key.phase) {
                MochiUsuPhase.POUND -> "<gold><bold>【ペッタン！】</bold></gold> <white>右クリックでつけ！</white>"
                MochiUsuPhase.TURN -> "<aqua><bold>【こね返し！】</bold></aqua> <white>スニーク＋右クリック！</white>"
            }
            MochiUsuStatus.READY -> "<gold><bold>つきたて餅 ×${key.amount}</bold></gold> <white>右クリックで回収</white>"
        }
        val text = Component.text()
            .append(UiGlyphs.glyph(UiGlyphs.ICON_MOCHI))
            .append(Component.space())
            .append(mm.deserialize(title))
        if (key.status == MochiUsuStatus.POUNDING) {
            val cue = if (key.just) "<yellow><bold>◆ JUST ◆</bold></yellow>" else "<gray>次の合図を待て</gray>"
            text.append(Component.newline())
                .append(UiGlyphs.barNabe(progress))
                .append(mm.deserialize(" <white>${key.progressPercent}%</white> $cue <gold>${key.combo} コンボ</gold>"))
        }
        if (key.cooperative) {
            text.append(Component.newline())
                .append(mm.deserialize("<green><bold>息ぴったり！協力ボーナス！</bold></green>"))
        }
        return text.build()
    }

    private fun spawnBlock(
        loc: Location, sessionId: String, material: Material, offset: Vector3f, scale: Vector3f
    ): BlockDisplay = loc.world.spawn(loc, BlockDisplay::class.java) { display ->
        display.block = material.createBlockData()
        display.transformation = Transformation(offset, Quaternionf(), scale, Quaternionf())
        track(display, sessionId)
    }

    private fun spawnProp(loc: Location, sessionId: String, name: String): ItemDisplay =
        PropModels.spawn(loc, name, sessionId) { entities.add(it) }

    private fun track(entity: Entity, sessionId: String) {
        entity.isPersistent = false
        entity.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
        entities.add(entity)
    }

    private fun moveMallet(raised: Boolean, duration: Int) {
        val angle = if (raised) 0.88f else -0.40f
        val yaw = Quaternionf().rotationY(Math.toRadians(-anchor.yaw.toDouble()).toFloat())
        val rotation = Quaternionf(yaw).rotateZ(angle)
        val pivot = yaw.transform(Vector3f(-0.76f, 1.22f, 0f))
        mallet?.apply {
            interpolationDelay = 0
            interpolationDuration = duration
            // ItemDisplay はモデルを半回転して描くので、柄の向きを戻してから振る
            transformation = PropModels.transform(pivot, Quaternionf(rotation).rotateY(PI.toFloat()))
        }
        val handleOffset = rotation.transform(Vector3f(0f, -0.04f, -0.04f)).add(pivot)
        val headOffset = rotation.transform(Vector3f(0.68f, -0.19f, -0.13f)).add(pivot)
        malletHandle?.apply {
            interpolationDelay = 0
            interpolationDuration = duration
            transformation = Transformation(handleOffset, rotation, Vector3f(0.76f, 0.08f, 0.08f), Quaternionf())
        }
        malletHead?.apply {
            interpolationDelay = 0
            interpolationDuration = duration
            transformation = Transformation(headOffset, rotation, Vector3f(0.22f, 0.37f, 0.26f), Quaternionf())
        }
    }
}
