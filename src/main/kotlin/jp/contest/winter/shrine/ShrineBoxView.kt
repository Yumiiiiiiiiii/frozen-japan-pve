package jp.contest.winter.shrine

import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.PdcKeys
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Display
import org.bukkit.entity.Entity
import org.bukkit.entity.Interaction
import org.bukkit.entity.ItemDisplay
import org.bukkit.entity.TextDisplay
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.util.Transformation
import org.joml.Quaternionf
import org.joml.Vector3f
import java.util.UUID
import kotlin.math.PI
import kotlin.math.sin

internal class ShrineBoxView(anchor: AnchorPoint, val world: World, private val sessionId: String) {
    private val origin = anchor.toLocation(world).apply { pitch = 0f }
    private val facing = Quaternionf().rotationY(Math.toRadians(-anchor.yaw.toDouble()).toFloat())
    private val fixed = mutableListOf<Entity>()
    private val pendulum = mutableListOf<BlockDisplay>()
    private val wheel = mutableListOf<ItemDisplay>()
    private val sparks = mutableListOf<TextDisplay>()
    private var status: TextDisplay? = null
    private var lastStatus: Component? = null
    private var coin: ItemDisplay? = null
    private var prize: ItemDisplay? = null
    private var marker: TextDisplay? = null
    private var paper: TextDisplay? = null
    private var paperRaised = false
    var interactionId: UUID? = null
        private set

    val dropLocation: Location get() = local(0.0, 0.12, 1.1)
    val isIntact: Boolean get() = fixed.isNotEmpty() && fixed.all { it.isValid }

    fun owns(entity: Entity): Boolean = interactionId == entity.uniqueId

    fun spawn(spring: Boolean = false) {
        ShrineModel.frame.forEach { block(it) }
        ShrineModel.pendulum.forEach { pendulum += block(it) }
        for (side in listOf(-1, 1)) {
            val plaque = local(0.0, 0.405, side * ShrineModel.PLAQUE_Z)
            if (side < 0) plaque.yaw += 180f
            fixed += text(plaque, 0.90f).apply {
                text(Component.text("奉納", NamedTextColor.GOLD, TextDecoration.BOLD))
            }
        }
        interactionId = world.spawn(origin, Interaction::class.java) {
            it.interactionWidth = 1.8f
            it.interactionHeight = 2.6f
            it.isResponsive = true
            tag(it)
        }.also { fixed.add(it) }.uniqueId
        status = text(local(0.0, ShrineModel.STATUS_Y, ShrineModel.STATUS_Z), 0.60f).apply {
            backgroundColor = Color.fromARGB(185, 24, 13, 17)
            lineWidth = 320
            fixed.add(this)
        }
        showStatus(if (spring) TITLE else IDLE)
    }

    fun showSpinning(seconds: Long) = showStatus(TITLE.append(Component.newline())
        .append(Component.text("抽選中　あと${seconds}秒", NamedTextColor.YELLOW)))

    fun showFortune(result: ShrineResult, seconds: Long) {
        showStatus(Component.text(result.fortune.name, result.fortune.colour, TextDecoration.BOLD)
            .append(Component.text("　次まで${seconds}秒", NamedTextColor.GRAY))
            .append(Component.newline()).append(result.prize.label.color(NamedTextColor.WHITE)))
    }

    fun moveCoin(stack: ItemStack, start: Location, progress: Double) {
        val target = local(0.0, 0.78, 0.17)
        val location = between(start, target, progress).add(0.0, 0.75 * sin(PI * progress), 0.0)
        val display = coin?.takeIf { it.isValid } ?: item(stack, location, 0.29f).also { coin = it }
        display.teleport(location)
    }

    fun removeCoin() {
        coin?.remove()
        coin = null
    }

    fun swingBell(angle: Float) {
        pendulum.forEachIndexed { index, display ->
            if (!display.isValid) return@forEachIndexed
            display.interpolationDelay = 0
            display.interpolationDuration = 2
            display.transformation = transform(ShrineModel.pendulum[index], angle)
        }
    }

    fun drawWheel(icons: List<ItemStack>, rotation: Double) {
        if (marker?.isValid != true) {
            pendulum.forEach { it.brightness = Display.Brightness(7, 0) }
            marker = text(local(0.0, ShrineWheel.MARKER_Y, ShrineWheel.MARKER_Z), ShrineWheel.MARKER_SIZE).apply {
                text(Component.text("▼", NamedTextColor.GOLD, TextDecoration.BOLD))
                backgroundColor = Color.fromARGB(175, 36, 13, 9)
            }
        }
        if (wheel.size != icons.size || wheel.any { !it.isValid }) {
            removeWheel()
            icons.forEachIndexed { slot, stack ->
                val pose = ShrineWheel.pose(slot, rotation)
                wheel += item(stack, local(pose.x, pose.y, pose.z), pose.size.toFloat())
            }
        } else {
            wheel.forEachIndexed { slot, display -> move(display, ShrineWheel.pose(slot, rotation)) }
        }
    }

    fun reveal(icons: List<ItemStack>, winner: Int, progress: Double) {
        if (progress < 1.0) {
            if (wheel.isEmpty()) drawWheel(icons, ShrineWheel.rotation(winner, 1.0))
            marker?.remove()
            marker = null
            wheel.forEachIndexed { slot, display -> move(display, ShrineWheel.reveal(slot, winner, progress)) }
        } else if (prize?.isValid != true) {
            val pose = ShrineWheel.reveal(winner, winner, 1.0)
            val display = if (wheel.isEmpty()) null else wheel.removeAt(winner)
            clearWheel()
            prize = display?.takeIf { it.isValid }?.also { move(it, pose) }
                ?: item(icons[winner], local(pose.x, pose.y, pose.z), pose.size.toFloat())
        }
    }

    fun raisePaper(fortune: ShrineFortune, progress: Double) {
        if (paperRaised && paper?.isValid == true) return
        val glyphs = fortune.name.codePoints().toArray()
        val strip = paper?.takeIf { it.isValid } ?: run {
            val location = local(ShrineWheel.PAPER_X, ShrineModel.GRATE_Y, ShrineWheel.RESULT_Z)
            val vertical = glyphs.joinToString("\n") { Character.toString(it) }
            // 生成時から格子の上に置き、水平に視線を追う。明るい和紙では運勢色を濃くする。
            val ink = TextColor.color((fortune.colour.value() and 0xFEFEFE) shr 1)
            world.spawn(location, TextDisplay::class.java) {
                tag(it)
                it.billboard = Display.Billboard.VERTICAL
                it.brightness = Display.Brightness(15, 15)
                it.viewRange = 0.55f
                it.isShadowed = false
                it.setDefaultBackground(false)
                it.backgroundColor = Color.fromARGB(255, 255, 249, 225)
                it.text(Component.text("◆\n", NamedTextColor.DARK_RED)
                    .append(Component.text(vertical, ink, TextDecoration.BOLD))
                    .append(Component.text("\n◆", NamedTextColor.DARK_RED)))
                it.transformation = paperTransform(glyphs.size, progress)
            }.also { paper = it }
        }
        strip.interpolationDuration = 2
        strip.interpolationDelay = 0
        strip.transformation = paperTransform(glyphs.size, progress)
        paperRaised = progress >= 1.0
    }

    private fun paperTransform(length: Int, progress: Double): Transformation {
        val rise = 1.0 - (1.0 - progress) * (1.0 - progress)
        val bottom = ShrineWheel.paperBottom(rise) - ShrineModel.GRATE_Y
        val scaleY = ShrineWheel.PAPER_HEIGHT * 4 / (length + 2) * (0.08 + 0.92 * rise)
        return Transformation(Vector3f(0f, bottom.toFloat(), 0f), Quaternionf(),
            Vector3f(ShrineWheel.PAPER_SCALE_X, scaleY.toFloat(), 1f), Quaternionf())
    }

    fun movePrize(eye: Location, progress: Double) {
        val display = prize ?: return
        val start = local(ShrineWheel.PRIZE_X, ShrineWheel.RESULT_Y, ShrineWheel.RESULT_Z)
        val target = if (eye.distanceSquared(origin) <= 16.0 * 16.0) eye.clone().subtract(0.0, 0.50, 0.0) else dropLocation
        val location = between(start, target, progress)
        display.teleport(location)
        scale(display, ShrineWheel.flightSize(progress, eye.distance(location)))
    }

    private fun move(display: ItemDisplay, pose: ShrineWheel.Pose) {
        display.teleport(local(pose.x, pose.y, pose.z))
        scale(display, pose.size)
    }

    private fun scale(display: ItemDisplay, size: Double) {
        display.interpolationDelay = 0
        display.interpolationDuration = 2
        display.transformation = Transformation(Vector3f(), Quaternionf(), Vector3f(size.toFloat()), Quaternionf())
    }

    fun coinClink() = sound(Sound.BLOCK_NOTE_BLOCK_CHIME, 0.7f, 1.75f)
    fun ringBell() = sound(Sound.BLOCK_BELL_USE, 0.9f, 1.05f)
    fun clap() {
        sound(Sound.BLOCK_WOOD_HIT, 0.72f, 1.55f)
        sound(Sound.ENTITY_PLAYER_ATTACK_SWEEP, 0.38f, 1.85f)
    }
    fun tickSound(pitch: Float) = sound(Sound.BLOCK_NOTE_BLOCK_HAT, 0.6f, pitch)

    fun celebrate(rank: ShrineCelebration) {
        val at = local(0.0, ShrineWheel.CENTER_Y, 0.32)
        when (rank) {
            ShrineCelebration.JACKPOT -> {
                goldBurst(0.76, 2)
                sound(Sound.BLOCK_BELL_USE, 1.1f, 1.35f)
            }
            ShrineCelebration.GREAT -> {
                goldBurst(0.76, 1)
                sound(Sound.BLOCK_NOTE_BLOCK_CHIME, 0.85f, 1.55f)
            }
            ShrineCelebration.GOOD -> {
                world.spawnParticle(Particle.HAPPY_VILLAGER, at, 9, 0.32, 0.26, 0.12, 0.02)
                sound(Sound.BLOCK_NOTE_BLOCK_CHIME, 0.72f, 1.2f)
            }
            ShrineCelebration.MODEST -> {
                world.spawnParticle(Particle.END_ROD, at, 4, 0.24, 0.16, 0.12, 0.015)
                sound(Sound.BLOCK_NOTE_BLOCK_HAT, 0.55f, 1.1f)
            }
            ShrineCelebration.BAD -> {
                world.spawnParticle(Particle.SMOKE, at, 12, 0.25, 0.22, 0.12, 0.02)
                world.spawnParticle(Particle.SNOWFLAKE, at.add(0.0, 0.55, 0.0), 22, 0.44, 0.1, 0.12, 0.035)
                sound(Sound.BLOCK_NOTE_BLOCK_BASS, 0.95f, 0.55f)
            }
        }
    }

    fun jackpotFinale() {
        goldBurst(0.95, 3)
        sound(Sound.BLOCK_BELL_USE, 0.95f, 1.75f)
        sound(Sound.ENTITY_FIREWORK_ROCKET_BLAST, 0.55f, 1.35f)
    }

    // 夜の環境光で茶色く沈まないよう、金の光だけは明るさ固定の短命な文字で描く。
    private fun goldBurst(offset: Double, rows: Int) {
        clearSparks()
        for (side in listOf(-1, 1)) {
            repeat(rows) { row ->
                val y = ShrineWheel.RESULT_Y + (row - (rows - 1) / 2.0) * 0.51
                val at = local(side * offset, y, 0.40)
                sparks += text(at, if (row == 1) 0.88f else 0.68f).apply {
                    isShadowed = false
                    text(Component.text("✦", TextColor.color(0xFFE34F), TextDecoration.BOLD))
                }
                world.spawnParticle(Particle.END_ROD, at, 2, 0.018, 0.09, 0.01, 0.012)
            }
        }
    }

    fun clearSparks() {
        sparks.forEach { it.remove() }
        sparks.clear()
    }

    fun clearSpin() {
        removeAnimation()
        swingBell(0f)
        pendulum.forEachIndexed { i, display ->
            display.brightness = Display.Brightness(ShrineModel.pendulum[i].light, 0)
        }
        showStatus(IDLE)
    }

    private fun removeAnimation() {
        clearSparks()
        removeCoin()
        clearWheel()
        prize?.remove()
        prize = null
        paper?.remove()
        paper = null
        paperRaised = false
    }

    fun despawn() {
        removeAnimation()
        fixed.forEach { it.remove() }
        fixed.clear()
        pendulum.clear()
        interactionId = null
        status = null
        lastStatus = null
    }

    private fun showStatus(text: Component) {
        if (lastStatus == text) return
        status?.text(text)
        lastStatus = text
    }

    private fun clearWheel() {
        removeWheel()
        marker?.remove()
        marker = null
    }

    private fun removeWheel() {
        wheel.forEach { it.remove() }
        wheel.clear()
    }

    private fun sound(sound: Sound, volume: Float, pitch: Float) {
        world.playSound(origin, sound, volume, pitch)
    }

    private fun local(x: Double, y: Double, z: Double): Location {
        val offset = facing.transform(Vector3f(x.toFloat(), y.toFloat(), z.toFloat()))
        return origin.clone().add(offset.x.toDouble(), offset.y.toDouble(), offset.z.toDouble())
    }

    private fun between(start: Location, target: Location, fraction: Double): Location =
        start.clone().add(target.clone().subtract(start).toVector().multiply(fraction)).apply { yaw = origin.yaw }

    private fun item(stack: ItemStack, location: Location, size: Float): ItemDisplay =
        world.spawn(location, ItemDisplay::class.java) {
            it.setItemStack(stack)
            it.billboard = Display.Billboard.FIXED
            it.itemDisplayTransform = ItemDisplay.ItemDisplayTransform.FIXED
            it.teleportDuration = 2
            it.viewRange = 0.55f
            it.brightness = Display.Brightness(15, 15)
            it.transformation = Transformation(Vector3f(), Quaternionf(), Vector3f(size), Quaternionf())
            tag(it)
        }

    private fun text(location: Location, size: Float): TextDisplay =
        world.spawn(location, TextDisplay::class.java) {
            it.billboard = Display.Billboard.FIXED
            it.brightness = Display.Brightness(15, 15)
            it.setDefaultBackground(false)
            it.backgroundColor = Color.fromARGB(0, 0, 0, 0)
            it.viewRange = 0.38f
            it.isShadowed = true
            it.lineWidth = 220
            it.transformation = Transformation(Vector3f(), Quaternionf(), Vector3f(size), Quaternionf())
            tag(it)
        }

    private fun block(part: ShrineModel.Part): BlockDisplay =
        world.spawn(origin.clone().apply { yaw = 0f }, BlockDisplay::class.java) {
            it.block = when (part.material) {
                Material.BELL -> Bukkit.createBlockData("minecraft:bell[attachment=ceiling,facing=south]")
                Material.LANTERN -> Bukkit.createBlockData("minecraft:lantern[hanging=true]")
                else -> part.material.createBlockData()
            }
            it.billboard = Display.Billboard.FIXED
            it.viewRange = 0.75f
            it.brightness = Display.Brightness(part.light, 0)
            it.transformation = transform(part, 0f)
            tag(it)
        }.also { fixed.add(it) }

    private fun transform(part: ShrineModel.Part, swing: Float): Transformation {
        val rotation = Quaternionf().rotationZ(part.tilt + swing).rotateX(part.twist)
        val size = Vector3f(part.width, part.height, part.depth)
        // 鈴と鈴緒は梁の同じ支点から振り、最後に表示原点を立方体の隅へ戻す。
        val center = Vector3f(part.x, part.y - ShrineModel.PIVOT_Y, part.z)
            .rotateZ(swing).add(0f, ShrineModel.PIVOT_Y, 0f)
        val offset = center.sub(rotation.transform(Vector3f(size).mul(0.5f)))
        return Transformation(facing.transform(offset), Quaternionf(facing).mul(rotation), size, Quaternionf())
    }

    private fun tag(entity: Entity) {
        entity.isPersistent = false
        entity.isInvulnerable = true
        entity.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
    }

    private companion object {
        val TITLE = Component.text("賽銭箱", NamedTextColor.GOLD, TextDecoration.BOLD)
        val IDLE = TITLE.append(Component.newline())
            .append(Component.text("お供え物を持って右クリック", NamedTextColor.WHITE))
    }
}
