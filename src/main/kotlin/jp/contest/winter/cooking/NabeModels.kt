package jp.contest.winter.cooking

import jp.contest.winter.api.ItemId
import jp.contest.winter.skill.ExtendedRecipeEntry
import kotlin.math.roundToInt

/**
 * 鍋の1tick更新で発生したイベント種別。
 */
enum class NabeTickEvent {
    IDLE,
    PROGRESSING,
    STIR_WINDOW_STARTED,
    STIR_WINDOW_EXPIRED,
    COMPLETED
}

internal data class NabeDish(val recipe: ExtendedRecipeEntry?, val qualityTier: Int) {
    val expReward get() = recipe?.expReward ?: 15
}

/**
 * 鍋ステーションのメモリ上状態モデル（4ワールド切替と完全分離・単体テスト対象）。
 */
class NabeState(val stationId: String) {

    companion object {
        const val MAX_SLOTS: Int = 4
        const val BASE_COOK_TICKS: Double = 240.0 // 12秒（大囲炉裏HP満タン時）
        const val STIR_WINDOW_DURATION_TICKS: Long = 100L // 5秒
        const val STIR_PROGRESS_BOOST: Double = 0.12
        const val MAX_QUALITY_TIER: Int = 3
        val STIR_THRESHOLDS: List<Double> = listOf(0.35, 0.70)
    }

    val ingredients: MutableList<ItemId> = mutableListOf()

    var progress: Double = 0.0
        private set

    var stirWindowActive: Boolean = false
        private set

    var stirWindowRemainingTicks: Long = 0L
        private set

    var nextStirTriggerIndex: Int = 0
        private set

    var qualityTier: Int = 1
        private set

    var stirSuccessCount: Int = 0
        private set

    var completed: Boolean = false
        private set

    private var completedDish: NabeDish? = null

    val completedRecipeId get() = completedDish?.recipe?.entry?.id
    val completedItemId get() = completedDish?.recipe?.entry?.resultItem

    fun addIngredient(itemId: ItemId): Boolean = addIngredients(listOf(itemId))

    internal fun addIngredients(items: List<ItemId>): Boolean {
        if (completed || items.isEmpty() || items.size > MAX_SLOTS - ingredients.size) return false
        ingredients.addAll(items)
        return true
    }

    fun tick(
        deltaTicks: Long,
        hearthHpRatio: Double,
        recipeResolver: (List<ItemId>) -> ExtendedRecipeEntry?
    ): NabeTickEvent {
        if (deltaTicks <= 0L || completed || ingredients.isEmpty()) {
            return NabeTickEvent.IDLE
        }

        val clampedRatio = hearthHpRatio.coerceIn(0.0, 1.0)
        val speedMultiplier = 0.4 + 0.6 * clampedRatio
        val deltaProgress = (deltaTicks.toDouble() / BASE_COOK_TICKS) * speedMultiplier
        progress = (progress + deltaProgress).coerceAtMost(1.0)

        var event = NabeTickEvent.PROGRESSING

        if (stirWindowActive) {
            stirWindowRemainingTicks = (stirWindowRemainingTicks - deltaTicks).coerceAtLeast(0L)
            if (stirWindowRemainingTicks <= 0L) {
                stirWindowActive = false
                event = NabeTickEvent.STIR_WINDOW_EXPIRED
            }
        } else if (nextStirTriggerIndex < STIR_THRESHOLDS.size) {
            val threshold = STIR_THRESHOLDS[nextStirTriggerIndex]
            if (progress >= threshold && progress < 1.0) {
                stirWindowActive = true
                stirWindowRemainingTicks = STIR_WINDOW_DURATION_TICKS
                nextStirTriggerIndex += 1
                event = NabeTickEvent.STIR_WINDOW_STARTED
            }
        }

        if (progress >= 1.0) {
            completeInternal(recipeResolver)
            return NabeTickEvent.COMPLETED
        }

        return event
    }

    fun tryStir(): Boolean {
        if (!stirWindowActive || completed) return false
        stirWindowActive = false
        stirWindowRemainingTicks = 0L
        stirSuccessCount += 1
        qualityTier = (qualityTier + 1).coerceAtMost(MAX_QUALITY_TIER)
        progress = (progress + STIR_PROGRESS_BOOST).coerceAtMost(0.99)
        return true
    }

    fun forceComplete(recipeResolver: (List<ItemId>) -> ExtendedRecipeEntry?): Boolean {
        if (completed) return false
        if (ingredients.isEmpty()) {
            ingredients.add(ItemId.SNOW_VEGETABLE)
        }
        progress = 1.0
        stirWindowActive = false
        stirWindowRemainingTicks = 0L
        completeInternal(recipeResolver)
        return true
    }

    private fun completeInternal(recipeResolver: (List<ItemId>) -> ExtendedRecipeEntry?) {
        completed = true
        stirWindowActive = false
        stirWindowRemainingTicks = 0L
        progress = 1.0
        completedDish = NabeDish(recipeResolver(ingredients.toList()), qualityTier)
    }

    internal fun takeDish(): NabeDish? {
        val dish = completedDish ?: return null
        reset()
        return dish
    }

    fun reset() {
        ingredients.clear()
        progress = 0.0
        stirWindowActive = false
        stirWindowRemainingTicks = 0L
        nextStirTriggerIndex = 0
        qualityTier = 1
        stirSuccessCount = 0
        completed = false
        completedDish = null
    }

    fun renderDirtyKey(prediction: String = ""): String {
        val pct = (progress * 100.0).roundToInt().coerceIn(0, 100)
        val barStep = (progress * 10.0).roundToInt().coerceIn(0, 10)
        val slots = ingredients.joinToString(",") { it.key }
        return "$slots|$pct|$barStep|$stirWindowActive|$completed|${completedItemId?.key ?: "yaminabe"}|$qualityTier|$prediction"
    }
}
