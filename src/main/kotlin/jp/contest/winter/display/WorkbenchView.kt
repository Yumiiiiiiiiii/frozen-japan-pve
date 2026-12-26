package jp.contest.winter.display

import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.PdcKeys
import net.kyori.adventure.text.Component
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Display
import org.bukkit.entity.Entity
import org.bukkit.entity.Interaction
import org.bukkit.entity.TextDisplay
import org.bukkit.persistence.PersistentDataType
import org.joml.Vector3f
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

internal object WorkbenchLayout {
    const val MODEL_WIDTH = 1.25f
    const val MODEL_HEIGHT = 1.5f
    private const val LABEL_OFFSET = 1.95

    fun floor(point: AnchorPoint): AnchorPoint = point.copy(pitch = 0f)
    fun label(point: AnchorPoint): AnchorPoint = point.copy(y = point.y + LABEL_OFFSET, pitch = 0f)

    // Interaction は回転しないので、回転後のモデルの外周まで覆う。
    fun interactionWidth(yaw: Float): Float {
        val angle = Math.toRadians(yaw.toDouble())
        return MODEL_WIDTH * (abs(cos(angle)) + abs(sin(angle))).toFloat()
    }
}

internal class WorkbenchView(
    private val spawnModel: (Location, String) -> Entity = ::spawnWorkbenchModel
) {
    private data class Scene(
        val floor: Location,
        val label: Location,
        val text: Component,
        val sessionId: String,
        val configureInteraction: (Interaction) -> Unit
    )

    private var scene: Scene? = null
    private val entities = mutableListOf<Entity>()

    fun show(
        floor: Location,
        label: Location,
        text: Component,
        sessionId: String,
        configureInteraction: (Interaction) -> Unit
    ) {
        despawn()
        scene = Scene(floor, label, text, sessionId, configureInteraction)
        refresh()
    }

    fun refresh() {
        val scene = scene ?: return
        val (floor, label, text, sessionId, configureInteraction) = scene
        val world = floor.world
        if (!world.isChunkLoaded(floor.blockX shr 4, floor.blockZ shr 4)) return
        if (entities.isNotEmpty() && entities.all { it.isValid }) return
        clearEntities()
        entities.add(spawnModel(floor, sessionId))
        entities.add(world.spawn(floor, Interaction::class.java) {
            it.interactionWidth = if (PropModels.enabled) WorkbenchLayout.interactionWidth(floor.yaw) else 1f
            it.interactionHeight = if (PropModels.enabled) WorkbenchLayout.MODEL_HEIGHT else 1f
            it.isResponsive = true
            tag(it, sessionId)
            configureInteraction(it)
        })
        entities.add(world.spawn(label, TextDisplay::class.java) {
            it.text(text)
            it.backgroundColor = Color.fromARGB(0, 0, 0, 0)
            it.billboard = Display.Billboard.VERTICAL
            it.viewRange = 1.25f
            it.isShadowed = true
            tag(it, sessionId)
        })
    }

    fun despawn() {
        scene = null
        clearEntities()
    }

    private fun clearEntities() {
        entities.forEach(Entity::remove)
        entities.clear()
    }

}

private fun spawnWorkbenchModel(floor: Location, sessionId: String): Entity {
    if (PropModels.enabled) {
        return PropModels.spawn(floor, "base_workbench", sessionId) {
            it.displayWidth = 2f
            it.displayHeight = 2f
        }
    }
    // パックの立体設置物を無効にしているサーバーではバニラの作業台を使う。
    return floor.world.spawn(floor, BlockDisplay::class.java) {
        it.block = Material.CRAFTING_TABLE.createBlockData()
        it.transformation = PropModels.transform(Vector3f(-0.5f, 0f, -0.5f))
        tag(it, sessionId)
    }
}

private fun tag(entity: Entity, sessionId: String) {
    entity.isPersistent = false
    entity.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
}
