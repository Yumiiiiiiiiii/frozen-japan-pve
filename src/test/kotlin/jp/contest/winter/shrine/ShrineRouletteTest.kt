package jp.contest.winter.shrine

import jp.contest.winter.api.ItemId
import jp.contest.winter.skill.FukubukuroLoot
import jp.contest.winter.ui.dialog.ShrineDialog
import org.bukkit.Material
import org.bukkit.configuration.file.YamlConfiguration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class ShrineRouletteTest {
    private val loader = ShrineConfigLoader { key -> Material.GOLD_INGOT.takeIf { key == "minecraft:gold_ingot" } }

    @Test
    fun `奉納できる品を設定順で先に並べ運気は半星で表示する`() {
        val config = defaults()
        val slots = listOf(
            ShrineSlot(0, ShrineItem.Custom(ItemId.SUPREME_NABE), 1),
            ShrineSlot(1, ShrineItem.Custom(ItemId.FIREWOOD), 2),
            ShrineSlot(2, ShrineItem.Custom(ItemId.FIREWOOD), 2),
            ShrineSlot(3, ShrineItem.Custom(ItemId.SCRAP), 2)
        )
        val rows = ShrineDialog.rows(config, slots)
        assertEquals(listOf(2, 6, 0, 1, 3, 4, 5), rows.map { config.offerings.indexOf(it.first) })
        assertEquals(listOf(4, 1, 0, 2, 0, 0, 0), rows.map { it.second })
        assertEquals(listOf("－", "☆", "★", "★☆", "★★", "★★☆", "★★★"),
            (0..6).map { ShrineDialog.stars(it / 2.0) })
    }

    @Test
    fun `奉納ボタンの確率は品ごとの抽選重みを正規化する`() {
        val config = defaults()
        for (offering in config.offerings) {
            val odds = ShrineDraw.odds(config, offering.luck)
            val pool = ShrineDraw.fortunes(config, offering.luck)
            assertEquals(100.0, odds.sumOf { it.second }, 1e-9)
            assertEquals(config.fortunes, odds.map { it.first })
            odds.forEachIndexed { index, (_, percent) ->
                assertEquals(pool[index].weight / pool.sumOf { it.weight }, percent / 100.0, 1e-12)
            }
        }
        assertTrue(ShrineDraw.odds(config.copy(fortunes = emptyList()), 1.0).isEmpty())
    }

    @Test
    fun `奉納は指定順に複数枠を使い不足時や同素材の別アイテムからは取らない`() {
        val coin = ShrineItem.Custom(ItemId.OLD_COIN)
        val offering = ShrineOffering(coin, 4, 1.0)
        val slots = listOf(
            ShrineSlot(5, coin, 2),
            ShrineSlot(0, ShrineItem.Vanilla(Material.GOLD_NUGGET), 64),
            ShrineSlot(21, coin, 3)
        )
        assertEquals(5, ShrineOfferingLogic.held(slots, coin))
        assertEquals(mapOf(5 to 2, 21 to 2), ShrineOfferingLogic.payment(slots, offering))
        assertNull(ShrineOfferingLogic.payment(slots.dropLast(1), offering))
        assertNull(ShrineOfferingLogic.payment(emptyList(), offering))
    }

    @Test
    fun `開いた後に状況が変わると奉納を拒否して理由を返す`() {
        fun error(current: Boolean = true, eligible: Boolean = true, frozen: Boolean = false,
                  downed: Boolean = false, distance: Double = 36.0, busy: Boolean = false, cooling: Boolean = false) =
            ShrineOfferingLogic.refusal(current, eligible, frozen, downed, distance, busy, cooling)
        assertNull(error())
        listOf(error(current = false), error(eligible = false), error(frozen = true), error(downed = true),
            error(distance = 36.01), error(distance = Double.NaN), error(busy = true), error(cooling = true)
        ).forEach { assertFalse(it.isNullOrBlank()) }
    }

    @Test
    fun `標準の五段階と独自の運勢の演出を選び分ける`() {
        val fortunes = defaults().fortunes
        assertEquals(ShrineCelebration.entries.toList(), fortunes.map { ShrineCelebration.forFortune(it, 0.5) })
        val custom = fortunes.first().copy(id = "matsu", luckFactor = 1.1)
        assertEquals(ShrineCelebration.JACKPOT, ShrineCelebration.forFortune(custom, 0.96))
        assertEquals(ShrineCelebration.GOOD, ShrineCelebration.forFortune(custom, 0.60))
        assertEquals(ShrineCelebration.BAD, ShrineCelebration.forFortune(custom.copy(luckFactor = 0.6), 0.96))
    }

    @Test
    fun `抽選は重みの境界で切り替わり運気は大吉を増やす`() {
        val config = defaults()
        val base = ShrineDraw.fortunes(config, 0.0)
        val lucky = ShrineDraw.fortunes(config, 3.0)

        assertEquals(listOf(4.0, 16.0, 35.0, 30.0, 15.0), base.map { it.weight })
        assertEquals("daikichi", ShrineDraw.pick(base, 0.0).id)
        assertEquals("daikichi", ShrineDraw.pick(base, 0.0399).id)
        assertEquals("chukichi", ShrineDraw.pick(base, 0.04).id)
        assertEquals("kyo", ShrineDraw.pick(base, 0.9999).id)
        assertEquals(4.0 * 2.35 * 2.35 * 2.35, lucky[0].weight, 0.000001)
        assertTrue(lucky[0].weight / lucky.sumOf { it.weight } > 0.04)
        assertTrue(lucky.last().weight / lucky.sumOf { it.weight } < 0.15)
    }

    @Test
    fun `確定した景品は指定のコマに入り全コマが正確にマーカーで止まる`() {
        val config = defaults()
        val forced = ShrineDraw.draw(config, 1.0, "kyo", Random(72))!!
        assertEquals("kyo", forced.fortune.id)
        assertSame(forced.prize, forced.wheel[forced.winningSlot])
        assertEquals(ShrineWheel.SLOTS, forced.wheel.size)
        assertNull(ShrineDraw.draw(config, 1.0, "unknown", Random(72)))

        for (slot in 0 until ShrineWheel.SLOTS) {
            val at = { progress: Double -> ShrineWheel.rotation(slot, progress) }
            val angle = at(1.0) + slot * ShrineWheel.SLOT_ANGLE
            assertEquals(0.0, at(0.0), 1e-12)
            assertEquals(0.0, sin(angle), 1e-12)
            assertEquals(1.0, cos(angle), 1e-12)
            assertEquals(at(1.0), at(1.1))
            assertTrue(at(0.25) - at(0.0) > at(0.50) - at(0.25))
            assertTrue(at(0.75) - at(0.50) > at(1.0) - at(0.75))
            assertTrue(ShrineWheel.pitch(0.25) > ShrineWheel.pitch(0.75))
        }
    }

    @Test
    fun `開始済みの箱は上書きできず中断と正常完了は同じ景品を二度渡さない`() {
        val state = ShrineSpinState<String>()
        val owner = UUID(0L, 1L)
        val other = UUID(0L, 2L)
        val granted = mutableListOf<Pair<UUID, String>>()

        assertTrue(state.start(owner, 100, "古銭"))
        assertFalse(state.start(other, 101, "福袋"))
        assertEquals(100L, state.pending?.startedAt)
        repeat(2) { state.take()?.let { granted += it.owner to it.value } }
        assertEquals(listOf(owner to "古銭"), granted)
        assertNull(state.pending)

        assertTrue(state.start(other, 200, "お守り"))
        state.take()
        state.take()?.let { granted += it.owner to it.value }
        assertEquals(listOf(owner to "古銭"), granted)
    }

    @Test
    fun `同じクリックの二つのパケットを除外し箱を変えてもクールダウンを共有する`() {
        val gate = ShrineInputGate()
        val player = UUID(0L, 1L)
        val other = UUID(0L, 2L)
        assertTrue(gate.acceptClick(player, 10))
        assertFalse(gate.acceptClick(player, 10))
        assertFalse(gate.acceptClick(player, 11))
        assertTrue(gate.acceptClick(other, 11))
        assertTrue(gate.acceptClick(player, 12))
        gate.startCooldown(player, 12, 60)
        gate.forget(player, 13)
        assertTrue(gate.isCoolingDown(player, 71))
        assertFalse(gate.isCoolingDown(player, 72))
    }

    @Test
    fun `新しい設定を省略しても標準のお供えと景品が揃う`() {
        val config = defaults()
        assertEquals(7, config.offerings.size)
        assertEquals(5, config.fortunes.size)
        assertEquals(64L, config.spinTicks)
        assertEquals(60L, config.cooldownTicks)
        assertEquals(listOf(5, 5, 5, 4, 2), config.fortunes.map { it.prizes.size })
        assertNotNull(ShrineDraw.draw(config, 0.0, null, Random(21)))
    }

    @Test
    fun `不正な行だけ除外して未知の景品から抽選しない`() {
        val yaml = YamlConfiguration().apply {
            loadFromString("""
                spin-seconds: .nan
                player-cooldown-seconds: -2
                offerings:
                  - {item: OLD_COIN, amount: 1, luck: 1}
                  - {item: OLD_COIN, amount: 2, luck: 1}
                  - {item: SCRAP, amount: 2.5, luck: 0}
                  - {item: "minecraft:grass_not_an_item", amount: 1, luck: 0}
                  - {item: FIREWOOD, amount: 4, luck: 3.1}
                  - {item: "minecraft:gold_ingot", amount: 1, luck: 1.5}
                  - 42
                fortunes:
                  - {id: matsu, name: 松, colour: "#ffee88", weight: 1, luck-factor: 1}
                  - {id: take, name: 竹, colour: green, weight: -2, luck-factor: 1}
                  - {id: ume, name: 梅, colour: red, weight: 4, luck-factor: 1}
                prizes:
                  matsu:
                    - {type: item, item: RICE, amount: 3, weight: 1}
                    - {type: item, item: GOLD_NUGGET, amount: 1, weight: 1}
                    - {type: skill_exp, skill: swimming, amount: 1, weight: 3}
                    - {type: buff, bonus-c: 5, seconds: 20, weight: 4}
                    - {type: snowfall, losses: 5, weight: 2}
                  ume:
                    - {type: unknown, weight: 10}
                    - {type: snowfall, loss: 99, weight: 60}
            """.trimIndent())
        }
        val warnings = mutableListOf<String>()
        val config = loader.parse(yaml) { warnings += it }
        assertEquals(listOf(ShrineItem.Custom(ItemId.OLD_COIN), ShrineItem.Vanilla(Material.GOLD_INGOT)),
            config.offerings.map { it.item })
        assertEquals(listOf("matsu"), config.fortunes.map { it.id })
        assertEquals(2, config.fortunes.single().prizes.size)
        for (path in listOf("offerings[2]", "offerings[3]", "offerings[4]", "offerings[5]", "offerings[7]",
            "fortunes[2]", "fortunes[3]", "prizes.matsu[2]", "prizes.matsu[3]", "prizes.matsu[5]",
            "prizes.ume[1]", "prizes.ume[2]",
            "spin-seconds", "player-cooldown-seconds")
        ) {
            assertTrue(warnings.any { path in it }, path)
        }
        assertEquals(64L, config.spinTicks)
        assertEquals(60L, config.cooldownTicks)
    }

    @Test
    fun `専用アイテムと同じ素材のバニラアイテムを区別する`() {
        val coin = ShrineItem.Custom(ItemId.OLD_COIN)
        val nugget = ShrineItem.Vanilla(Material.GOLD_NUGGET)
        assertTrue(coin.matches(Material.GOLD_NUGGET, ItemId.OLD_COIN, true))
        assertFalse(coin.matches(Material.GOLD_NUGGET, null, false))
        assertFalse(coin.matches(Material.GOLD_NUGGET, ItemId.ROASTED_BEANS, true))
        assertTrue(nugget.matches(Material.GOLD_NUGGET, null, false))
        assertFalse(nugget.matches(Material.GOLD_NUGGET, ItemId.OLD_COIN, true))
        assertFalse(nugget.matches(Material.GOLD_NUGGET, null, true))
        assertFalse(nugget.matches(Material.GOLD_INGOT, null, false))
    }

    @Test
    fun `スクラップと薪の期待払戻しは福袋を開けても投入数を下回る`() {
        val config = defaults()
        for (item in listOf(ItemId.SCRAP, ItemId.FIREWOOD)) {
            val offering = config.offerings.single { it.item == ShrineItem.Custom(item) }
            val bagValue = (0 until FukubukuroLoot.totalWeight).sumOf {
                val reward = FukubukuroLoot.roll(it)
                if (reward.item == item) reward.amount else 0
            } * 3.0 / FukubukuroLoot.totalWeight
            val pool = ShrineDraw.fortunes(config, offering.luck)
            val total = pool.sumOf { it.weight }
            val expected = pool.sumOf { (fortune, weight) ->
                val prizeWeight = fortune.prizes.sumOf { it.weight }
                val rewardValue = fortune.prizes.sumOf payout@{ (prize, prizeChance) ->
                    val reward = prize as? ShrineReward.Item ?: return@payout 0.0
                    val amount = when (reward.icon) {
                        offering.item -> reward.amount.toDouble()
                        ShrineItem.Custom(ItemId.FUKUBUKURO) -> bagValue * reward.amount
                        else -> 0.0
                    }
                    amount * prizeChance / prizeWeight
                }
                weight * rewardValue / total
            }
            assertTrue(expected > 0.0 && expected < offering.amount, "${item.displayName}: $expected")
        }
    }

    @Test
    fun `設置者の方へ向くように正面を90度単位に丸める`() {
        assertEquals(-90f, shrineFrontYaw(88f))
        assertEquals(90f, shrineFrontYaw(-88f))
        assertEquals(-180f, shrineFrontYaw(0f))
        assertEquals(0f, shrineFrontYaw(178f))
    }

    private fun defaults(): ShrineConfig = loader.parse(YamlConfiguration()) {
        throw AssertionError(it)
    }
}
