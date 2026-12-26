package jp.contest.winter.skill

import jp.contest.winter.api.ItemId
import kotlin.random.Random

internal object FukubukuroLoot {
    data class Reward(val item: ItemId, val amount: Int, val weight: Int)

    private val rewards = listOf(
        Reward(ItemId.FIREWOOD, 3, 12),
        Reward(ItemId.RICE, 3, 12),
        Reward(ItemId.RIVER_FISH, 2, 11),
        Reward(ItemId.WILD_MUSHROOM, 2, 10),
        Reward(ItemId.BEAR_MEAT, 1, 5),
        Reward(ItemId.FRESH_MOCHI, 8, 12),
        Reward(ItemId.ROASTED_MOCHI, 4, 8),
        Reward(ItemId.ZUNDA_MOCHI, 3, 5),
        Reward(ItemId.YAMA_ONIGIRI, 2, 7),
        Reward(ItemId.KINOKO_JIRU, 1, 5),
        Reward(ItemId.ISHIKARI_NABE, 1, 3),
        Reward(ItemId.OLD_COIN, 2, 10)
    )

    val totalWeight: Int = rewards.sumOf { it.weight }

    fun roll(ticket: Int): Reward {
        require(ticket in 0 until totalWeight)
        var remaining = ticket
        for (reward in rewards) {
            if (remaining < reward.weight) return reward
            remaining -= reward.weight
        }
        error("福袋の抽選範囲が景品の重みと一致しません")
    }

    fun open(draw: (Int) -> Int = Random.Default::nextInt): List<Reward> =
        List(3) { roll(draw(totalWeight)) }
}
