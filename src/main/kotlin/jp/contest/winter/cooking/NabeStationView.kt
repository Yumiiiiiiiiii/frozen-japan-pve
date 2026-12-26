package jp.contest.winter.cooking

import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.ItemId
import jp.contest.winter.skill.ItemFactory
import jp.contest.winter.api.PdcKeys
import jp.contest.winter.api.StationType
import jp.contest.winter.ui.hud.UiGlyphs
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.Material
import org.bukkit.World
import jp.contest.winter.display.PropModels
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Display
import org.bukkit.entity.Interaction
import org.bukkit.entity.ItemDisplay
import org.bukkit.entity.TextDisplay
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.util.Transformation
import org.joml.AxisAngle4f
import org.joml.Quaternionf
import org.joml.Vector3f
import java.util.UUID
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 鍋ステーションの見た目（BlockDisplay フォールバック + Interaction + 浮遊 ItemDisplay ×4 + 頭上 TextDisplay）。
 * 状態は [NabeState] に分離し、4ワールド遷移時は despawn → spawn で完全復元する。
 */
class NabeStationView(
    val stationId: String,
    val anchor: AnchorPoint,
    private val spring: Boolean = false
) {
    private val mm = MiniMessage.miniMessage()

    private var potBodyId: UUID? = null
    private var campfireId: UUID? = null
    private var interactionId: UUID? = null
    private var textDisplayId: UUID? = null
    private var textDisplayRef: TextDisplay? = null
    private val ingredientDisplayIds: MutableList<UUID> = mutableListOf()

    private var lastRenderedKey: String = ""
    private var lastIngredientSignature: String = ""

    internal fun ownsInteraction(id: UUID): Boolean = interactionId == id

    fun spawn(world: World, sessionId: String, state: NabeState, prediction: String = "") {
        despawn()
        val baseLoc = anchor.toLocation(world)
        baseLoc.chunk.load(true)

        // 鍋本体（BDEngineモデル未配置時のフォールバック: 焚き火 + 大釜）
        val campfire = world.spawn(baseLoc, BlockDisplay::class.java) { display ->
            display.block = Material.CAMPFIRE.createBlockData()
            display.transformation = Transformation(
                Vector3f(-0.42f, 0.0f, -0.42f),
                Quaternionf(),
                Vector3f(0.84f, 0.48f, 0.84f),
                Quaternionf()
            )
            display.isPersistent = false
            display.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
        }
        campfireId = campfire.uniqueId

        val pot: Display = if (PropModels.enabled) {
            // 三脚付きの鉄鍋。焚き火は下の BlockDisplay をそのまま使う
            PropModels.spawn(baseLoc, "nabe_pot", sessionId)
        } else {
            world.spawn(baseLoc, BlockDisplay::class.java) { display ->
                display.block = Material.CAULDRON.createBlockData()
                display.transformation = Transformation(
                    Vector3f(-0.5f, 0.25f, -0.5f),
                    Quaternionf(),
                    Vector3f(1.0f, 0.78f, 1.0f),
                    Quaternionf()
                )
                display.isPersistent = false
                display.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
            }
        }
        potBodyId = pot.uniqueId

        val interaction = world.spawn(baseLoc, Interaction::class.java) { entity ->
            entity.interactionWidth = NabeLayout.INTERACTION_WIDTH
            entity.interactionHeight = NabeLayout.INTERACTION_HEIGHT
            entity.isResponsive = true
            entity.isPersistent = false
            entity.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
            entity.persistentDataContainer.set(PdcKeys.STATION_TYPE, PersistentDataType.STRING, StationType.NABE_POT.name)
            entity.persistentDataContainer.set(PdcKeys.STATION_ID, PersistentDataType.STRING, stationId)
        }
        interactionId = interaction.uniqueId

        val textLoc = baseLoc.clone().add(0.0, NabeLayout.TEXT_OFFSET_Y, 0.0)
        val initialComponent = buildPlateComponent(state, prediction)
        val textDisplay = world.spawn(textLoc, TextDisplay::class.java) { display ->
            display.text(initialComponent)
            display.backgroundColor = Color.fromARGB(0, 0, 0, 0)
            display.billboard = Display.Billboard.VERTICAL
            display.viewRange = NabeLayout.TEXT_VIEW_RANGE
            display.isShadowed = true
            display.brightness = Display.Brightness(15, 15)
            display.isPersistent = false
            display.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
        }
        textDisplayId = textDisplay.uniqueId
        textDisplayRef = textDisplay

        lastRenderedKey = state.renderDirtyKey(prediction)
        lastIngredientSignature = ""
        syncIngredientDisplays(world, sessionId, state.ingredients)
    }

    fun syncIngredientDisplays(world: World, sessionId: String, ingredients: List<ItemId>) {
        val signature = ingredients.joinToString(",") { it.key }
        if (signature == lastIngredientSignature && ingredientDisplayIds.size == ingredients.size) return
        lastIngredientSignature = signature

        ingredientDisplayIds.forEach { Bukkit.getEntity(it)?.remove() }
        ingredientDisplayIds.clear()

        val baseLoc = anchor.toLocation(world)
        ingredients.take(NabeState.MAX_SLOTS).forEachIndexed { idx, itemId ->
            val angle = (Math.PI * 2.0 * idx) / NabeState.MAX_SLOTS
            val ox = cos(angle) * NabeLayout.ITEM_RING_RADIUS
            val oz = sin(angle) * NabeLayout.ITEM_RING_RADIUS
            val itemLoc = baseLoc.clone().add(ox, NabeLayout.ITEM_BASE_Y, oz)
            val display = world.spawn(itemLoc, ItemDisplay::class.java) { entity ->
                entity.setItemStack(ItemFactory.createItem(itemId))
                entity.transformation = Transformation(
                    Vector3f(0f, 0f, 0f),
                    Quaternionf(),
                    Vector3f(NabeLayout.ITEM_SCALE, NabeLayout.ITEM_SCALE, NabeLayout.ITEM_SCALE),
                    Quaternionf()
                )
                entity.brightness = Display.Brightness(15, 15)
                entity.interpolationDelay = 0
                entity.interpolationDuration = 5
                entity.isPersistent = false
                entity.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
            }
            ingredientDisplayIds.add(display.uniqueId)
        }
    }

    fun animateFloatingItems(tickCounter: Long) {
        if (ingredientDisplayIds.isEmpty()) return
        val phase = tickCounter * 0.22
        ingredientDisplayIds.forEachIndexed { idx, id ->
            val entity = Bukkit.getEntity(id) as? ItemDisplay ?: return@forEachIndexed
            val bobY = (sin(phase + idx * 1.4) * NabeLayout.ITEM_BOB_AMPLITUDE).toFloat()
            val yaw = ((phase + idx * 0.9) % (Math.PI * 2.0)).toFloat()
            entity.interpolationDelay = 0
            entity.interpolationDuration = 5
            entity.transformation = Transformation(
                Vector3f(0f, bobY, 0f),
                Quaternionf(AxisAngle4f(yaw, 0f, 1f, 0f)),
                Vector3f(NabeLayout.ITEM_SCALE, NabeLayout.ITEM_SCALE, NabeLayout.ITEM_SCALE),
                Quaternionf()
            )
        }
    }

    fun updateStatusIfDirty(state: NabeState, prediction: String = "") {
        val key = state.renderDirtyKey(prediction)
        if (key == lastRenderedKey) return
        val display = textDisplayRef?.takeIf { it.isValid }
            ?: textDisplayId?.let { Bukkit.getEntity(it) as? TextDisplay }
            ?: return
        textDisplayRef = display
        lastRenderedKey = key
        display.text(buildPlateComponent(state, prediction))
    }

    private fun buildPlateComponent(state: NabeState, prediction: String): Component {
        if (spring) {
            val name = state.completedItemId?.displayName ?: "大鍋"
            return Component.text(name, NamedTextColor.GOLD)
        }
        val headerLine = if (state.stirWindowActive) {
            mm.deserialize("<gold><bold>[! 今混ぜろ！]</bold></gold>\n")
        } else if (state.completed) {
            mm.deserialize("<aqua><bold>★ 完成！右クリックで回収</bold></aqua>\n")
        } else {
            Component.empty()
        }

        val statusLine = when {
            state.completed -> {
                val dishName = state.completedItemId?.displayName ?: "温かい闇鍋"
                val tier = if (state.qualityTier > 1) " <gold>★${state.qualityTier}</gold>" else ""
                mm.deserialize("<gold>$dishName</gold>$tier")
            }
            state.ingredients.isEmpty() -> {
                mm.deserialize("<gray>食材を入れて調理</gray>\n<aqua>空手右クリック：レシピ帳</aqua>")
            }
            else -> {
                val pct = (state.progress * 100.0).roundToInt().coerceIn(0, 100)
                Component.empty()
                    .append(Component.text("煮込み中 ${pct}% ", NamedTextColor.WHITE))
                    .append(UiGlyphs.barNabe(state.progress))
                    .append(Component.newline())
                    .append(Component.text(prediction, NamedTextColor.YELLOW))
            }
        }

        return Component.empty()
            .append(mm.deserialize("<gold><bold>【調理大鍋】</bold></gold>\n"))
            .append(headerLine)
            .append(Component.text(NabeRecipeLogic.ingredientLines(state.ingredients),
                if (state.ingredients.isEmpty()) NamedTextColor.GRAY else NamedTextColor.WHITE))
            .append(Component.newline())
            .append(statusLine)
    }

    fun despawn() {
        potBodyId?.let { Bukkit.getEntity(it)?.remove() }
        campfireId?.let { Bukkit.getEntity(it)?.remove() }
        interactionId?.let { Bukkit.getEntity(it)?.remove() }
        textDisplayRef?.remove()
        textDisplayId?.let { Bukkit.getEntity(it)?.remove() }
        ingredientDisplayIds.forEach { Bukkit.getEntity(it)?.remove() }
        potBodyId = null
        campfireId = null
        interactionId = null
        textDisplayRef = null
        textDisplayId = null
        ingredientDisplayIds.clear()
        lastRenderedKey = ""
        lastIngredientSignature = ""
    }

    fun isSpawned(): Boolean =
        textDisplayRef?.isValid == true || interactionId?.let { Bukkit.getEntity(it) != null } == true
}
