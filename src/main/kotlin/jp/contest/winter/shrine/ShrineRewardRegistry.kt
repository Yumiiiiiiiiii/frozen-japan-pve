package jp.contest.winter.shrine

import jp.contest.winter.api.BaseDefenseService
import jp.contest.winter.api.SkillId
import jp.contest.winter.api.TemperatureService
import jp.contest.winter.core.SessionDrops
import jp.contest.winter.skill.SkillServiceImpl
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import java.util.UUID
import kotlin.math.max

internal fun ShrineItem.stack(skills: SkillServiceImpl): ItemStack = when (this) {
    is ShrineItem.Custom -> skills.createItem(id)
    is ShrineItem.Vanilla -> ItemStack.of(material)
}

internal fun ShrineItem.displayName(): Component = when (this) {
    is ShrineItem.Custom -> Component.text(id.displayName)
    is ShrineItem.Vanilla -> Component.translatable(material.translationKey())
}

internal data class ShrineRewardContext(
    val owner: UUID,
    val player: Player?,
    val box: Location,
    val sessionId: String,
    val participants: Set<UUID>,
    val skills: SkillServiceImpl,
    val temperature: TemperatureService,
    val hearth: BaseDefenseService,
    val bearSummoner: ((Location) -> Boolean)?
)

internal sealed interface ShrineReward {
    val icon: ShrineItem
    val label: Component
    fun grant(context: ShrineRewardContext)

    data class Item(override val icon: ShrineItem, val amount: Int) : ShrineReward {
        override val label get() = icon.displayName().append(Component.text(" ×$amount"))

        override fun grant(context: ShrineRewardContext) {
            val player = context.player
            val location = player?.location ?: context.box
            val template = icon.stack(context.skills)
            var remaining = amount
            while (remaining > 0) {
                val stack = template.clone().apply { this.amount = minOf(remaining, maxStackSize) }
                remaining -= stack.amount
                val leftovers = player?.inventory?.addItem(stack)?.values ?: listOf(stack)
                leftovers.forEach { SessionDrops.drop(location.world, location, it, context.sessionId) }
            }
            player?.playSound(location, Sound.ENTITY_ITEM_PICKUP, 0.8f, 1.1f)
        }
    }

    class Effect(
        material: Material,
        name: String,
        private val applyEffect: (ShrineRewardContext) -> Unit
    ) : ShrineReward {
        override val icon = ShrineItem.Vanilla(material)
        override val label = Component.text(name)

        override fun grant(context: ShrineRewardContext) = applyEffect(context)
    }
}

internal class ShrineRewardRegistry(parseItem: (Any?) -> ShrineItem?) {
    private data class Handler(val keys: Set<String>, val parse: (Map<*, *>) -> ShrineReward?)

    private val handlers = mutableMapOf<String, Handler>()

    init {
        register("item", "item", "amount") { row ->
            val item = parseItem(row["item"]) ?: return@register null
            val amount = wholeNumber(row["amount"], 1..64) ?: return@register null
            ShrineReward.Item(item, amount)
        }
        register("buff", "bonus-c", "seconds") { warmth(it, team = false) }
        register("team_warmth", "bonus-c", "seconds") { warmth(it, team = true) }
        register("hearth_heal", "amount") { row ->
            val amount = finiteNumber(row["amount"], 0.1..1000.0) ?: return@register null
            ShrineReward.Effect(Material.CAMPFIRE, "大囲炉裏の回復") { it.hearth.healHearth(amount) }
        }
        register("skill_exp", "skill", "amount") { row ->
            val skill = SkillId.entries.firstOrNull { it.name.equals(row["skill"] as? String, ignoreCase = true) }
                ?: return@register null
            val amount = wholeNumber(row["amount"], 1..1000) ?: return@register null
            ShrineReward.Effect(Material.BOOK, "${skill.displayName}の経験値 +$amount") { ctx ->
                val player = ctx.player
                if (player != null) ctx.skills.addSkillExp(player, skill, amount)
                else ctx.skills.addOfflineSkillExp(ctx.owner, skill, amount)
            }
        }
        register("bear") {
            ShrineReward.Effect(Material.POLAR_BEAR_SPAWN_EGG, "山の熊") { ctx ->
                if (ctx.bearSummoner?.invoke(ctx.box.clone()) != true) snowfall(ctx, DEFAULT_SNOW_LOSS)
            }
        }
        register("snowfall", "loss") { row ->
            val loss = if ("loss" !in row) DEFAULT_SNOW_LOSS
            else finiteNumber(row["loss"], 0.1..10.0) ?: return@register null
            ShrineReward.Effect(Material.SNOWBALL, "落雪") { snowfall(it, loss) }
        }
    }

    fun register(type: String, vararg parameters: String, parse: (Map<*, *>) -> ShrineReward?) {
        val handler = Handler(parameters.toSet() + setOf("type", "weight"), parse)
        check(handlers.putIfAbsent(type, handler) == null) { "賽銭箱の景品の種類が重複しています: $type" }
    }

    fun parse(type: String, row: Map<*, *>): ShrineReward? {
        val handler = handlers[type] ?: return null
        if (row.keys.any { it !is String || it !in handler.keys }) return null
        return handler.parse(row)
    }

    private fun warmth(row: Map<*, *>, team: Boolean): ShrineReward? {
        val bonus = finiteNumber(row["bonus-c"], 0.1..30.0) ?: return null
        val seconds = wholeNumber(row["seconds"], 1..600) ?: return null
        val name = if (team) "仲間みんなにぬくもり" else "ぬくもり"
        return ShrineReward.Effect(Material.BLAZE_POWDER, "${name}（${seconds}秒）") { ctx ->
            val recipients = if (team && ctx.participants.isNotEmpty()) ctx.participants else setOf(ctx.owner)
            recipients.forEach { ctx.temperature.addWarmthBuff(it, bonus, seconds) }
        }
    }

    private companion object {
        const val DEFAULT_SNOW_LOSS = 5.0
        const val SAFE_TEMPERATURE = 35.0

        fun snowfall(ctx: ShrineRewardContext, loss: Double) {
            val player = ctx.player
            val snow = (player?.eyeLocation ?: ctx.box.clone().add(0.0, 1.3, 0.0)).add(0.0, 0.55, 0.0)
            snow.world.spawnParticle(Particle.SNOWFLAKE, snow, 34, 0.24, 0.4, 0.24, 0.04)
            snow.world.playSound(snow, Sound.BLOCK_SNOW_BREAK, 1.0f, 0.85f)
            val current = ctx.temperature.getBodyTemperature(ctx.owner)
            if (current > SAFE_TEMPERATURE) {
                ctx.temperature.setBodyTemperature(ctx.owner, max(SAFE_TEMPERATURE, current - loss))
            }
            player?.sendMessage(Component.text("どさっ！ 頭の上に雪が落ちてきた。山の神さま、手加減して！", NamedTextColor.AQUA))
        }
    }
}
