package jp.contest.winter.world

import jp.contest.winter.api.ItemId
import jp.contest.winter.api.TimePreset
import jp.contest.winter.display.HearthVisualLayout
import org.bukkit.Material
import org.bukkit.configuration.file.YamlConfiguration
import org.joml.Quaternionf
import org.joml.Vector3f
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

class HearthUpgradeAndInteractionTest {

    @Test
    fun `hearth-upgrades yaml loads defaults validates values and scales by players and preset`() {
        val stream = requireNotNull(javaClass.classLoader.getResourceAsStream("hearth-upgrades.yml")) {
            "hearth-upgrades.yml must exist on test classpath"
        }
        val yaml = InputStreamReader(stream, StandardCharsets.UTF_8).use { YamlConfiguration.loadConfiguration(it) }
        val config = HearthUpgradeConfig.parse(yaml)

        assertEquals(0.25, config.scaling.playerCountStep, 1.0e-6)
        assertTrue(config.visual.clearRegionBlocksForDisplay)
        assertEquals(2.05, config.visual.textHeightOffset, 1.0e-6)
        assertEquals(1000.0, config.levelSpec(1).maxHp, 1.0e-6)
        assertEquals(1350.0, config.levelSpec(2).maxHp, 1.0e-6)
        assertEquals(1750.0, config.levelSpec(3).maxHp, 1.0e-6)
        assertEquals(2250.0, config.levelSpec(4).maxHp, 1.0e-6)
        assertFalse(config.levelSpec(1).townWideColdImmunity)
        assertFalse(config.levelSpec(3).townWideColdImmunity)
        assertTrue(config.levelSpec(4).townWideColdImmunity)
        assertEquals(15.0, config.levelSpec(4).townWideMinEffectiveTemp, 1.0e-6)

        // ソロ・標準: Lv.2 = { firewood: 8, scrap: 4 }
        val soloStd = config.computeScaledCostsForNextLevel(1, TimePreset.STANDARD, 1)
        assertEquals(8, soloStd[HearthCostCategory.FIREWOOD])
        assertEquals(4, soloStd[HearthCostCategory.SCRAP])

        // ソロ・サクッと (0.6): ceil(8*0.6)=5, ceil(4*0.6)=3
        val soloQuick = config.computeScaledCostsForNextLevel(1, TimePreset.QUICK, 1)
        assertEquals(5, soloQuick[HearthCostCategory.FIREWOOD])
        assertEquals(3, soloQuick[HearthCostCategory.SCRAP])

        // 5人・じっくり (1.3 * (1 + 0.25 * 4) = 2.6): ceil(8*2.6)=21, ceil(4*2.6)=11
        val fiveLong = config.computeScaledCostsForNextLevel(1, TimePreset.LONG, 5)
        assertEquals(21, fiveLong[HearthCostCategory.FIREWOOD])
        assertEquals(11, fiveLong[HearthCostCategory.SCRAP])
    }

    @Test
    fun `partial delivery consumes only shortage keeps surplus levels up automatically and resets cleanly`() {
        val tracker = HearthUpgradeTracker(maxLevel = 4)
        val reqLv2 = mapOf(
            HearthCostCategory.FIREWOOD to 8,
            HearthCostCategory.SCRAP to 4
        )

        // 1回目: 薪5個投入（まだ不足）
        val r1 = tracker.tryDeliver(HearthCostCategory.FIREWOOD, availableAmount = 5, requiredCosts = reqLv2)
        assertTrue(r1 is DeliveryOutcome.Delivered)
        r1 as DeliveryOutcome.Delivered
        assertEquals(5, r1.consumed)
        assertEquals(0, r1.remainedInHand)
        assertEquals(5, r1.newDelivered)
        assertEquals(1, tracker.currentLevel)

        // 2回目: 薪10個投入 -> 不足分3個のみ消費、7個手元残
        val r2 = tracker.tryDeliver(HearthCostCategory.FIREWOOD, availableAmount = 10, requiredCosts = reqLv2)
        assertTrue(r2 is DeliveryOutcome.Delivered)
        r2 as DeliveryOutcome.Delivered
        assertEquals(3, r2.consumed)
        assertEquals(7, r2.remainedInHand)
        assertEquals(8, r2.newDelivered)

        // 3回目: 薪は既に満了
        val r3 = tracker.tryDeliver(HearthCostCategory.FIREWOOD, availableAmount = 2, requiredCosts = reqLv2)
        assertTrue(r3 is DeliveryOutcome.CategoryAlreadyFull)

        // 4回目: スクラップ6個投入 -> 4個消費・2個残りで Lv.2 へ自動レベルアップ
        val r4 = tracker.tryDeliver(HearthCostCategory.SCRAP, availableAmount = 6, requiredCosts = reqLv2)
        assertTrue(r4 is DeliveryOutcome.LeveledUp)
        r4 as DeliveryOutcome.LeveledUp
        assertEquals(2, r4.newLevel)
        assertEquals(4, r4.consumed)
        assertEquals(2, r4.remainedInHand)
        assertEquals(0, tracker.getDelivered(HearthCostCategory.FIREWOOD))

        // Lv.4 上限到達後は Always AlreadyMaxLevel
        tracker.setLevel(4)
        val maxOutcome = tracker.tryDeliver(HearthCostCategory.FIREWOOD, 10, emptyMap())
        assertEquals(DeliveryOutcome.AlreadyMaxLevel, maxOutcome)

        // セッションリセットで Lv.1 / 進捗0 へ初期化
        tracker.reset()
        assertEquals(1, tracker.currentLevel)
        assertTrue(tracker.getDeliveredSnapshot().isEmpty())
    }

    @Test
    fun `template placement aligns bottom center for same smaller and larger templates`() {
        val region = HearthRegion(10, 64, 20, 14, 67, 24) // 5x4x5

        // 同サイズ (5x4x5)
        val same = HearthTemplatePlacement.computeOrigin(region, 5, 4, 5)
        assertEquals(10, same.x)
        assertEquals(64, same.y)
        assertEquals(20, same.z)

        // 小さいテンプレート (3x2x3) -> X+1, Z+1, minY=64
        val smaller = HearthTemplatePlacement.computeOrigin(region, 3, 2, 3)
        assertEquals(11, smaller.x)
        assertEquals(64, smaller.y)
        assertEquals(21, smaller.z)

        // 大きいテンプレート (7x5x7) -> X-1, Z-1, minY=64
        val larger = HearthTemplatePlacement.computeOrigin(region, 7, 5, 7)
        assertEquals(9, larger.x)
        assertEquals(64, larger.y)
        assertEquals(19, larger.z)

        // YAML ラウンドトリップ
        val tpl = HearthBlockTemplate(
            level = 2,
            sizeX = 3,
            sizeY = 2,
            sizeZ = 3,
            blocks = mapOf("0,0,0" to "minecraft:stone_bricks", "1,0,1" to "minecraft:campfire[lit=true]")
        )
        val yaml = YamlConfiguration()
        HearthTemplateManager.writeToYaml(yaml, mapOf(2 to tpl))
        val reloaded = YamlConfiguration().apply { loadFromString(yaml.saveToString()) }
        val parsed = HearthTemplateManager.readFromYaml(reloaded)
        assertEquals(tpl, parsed[2])
    }

    @Test
    fun `hearth visual layout scales with region footprint keeps text display above flames and centers rotated parts`() {
        // 選択範囲サイズ（3x3, 5x5, 8x8, 長方形 6x10）へ自動追従（旧 4.4m 上限なし）
        val fp3 = HearthVisualLayout.computeFootprint(HearthRegion(0, 65, 0, 2, 66, 2))
        assertEquals(3.5f, fp3.outerX, 1.0e-5f) // 最小保証 3.5m
        assertEquals(3.5f, fp3.outerZ, 1.0e-5f)

        val fp5 = HearthVisualLayout.computeFootprint(HearthRegion(0, 65, 0, 4, 68, 4))
        assertEquals(5.0f, fp5.outerX, 1.0e-5f)
        assertEquals(5.0f, fp5.outerZ, 1.0e-5f)

        val fp8 = HearthVisualLayout.computeFootprint(HearthRegion(0, 65, 0, 7, 72, 7))
        assertEquals(8.0f, fp8.outerX, 1.0e-5f)
        assertEquals(8.0f, fp8.outerZ, 1.0e-5f)
        assertTrue(fp8.outerX > 4.4f)

        val fpRect = HearthVisualLayout.computeFootprint(HearthRegion(0, 65, 0, 5, 67, 9))
        assertEquals(6.0f, fpRect.outerX, 1.0e-5f)
        assertEquals(10.0f, fpRect.outerZ, 1.0e-5f)

        // TextDisplay は炎先端のすぐ上・レベル上昇に追従し、region の高さ (sizeY) には非依存
        val shortBaseY = 65.0
        val y1 = HearthVisualLayout.computeTextDisplayY(shortBaseY, level = 1, configuredOffset = 2.05, heightScale = fp5.heightScale)
        val y2 = HearthVisualLayout.computeTextDisplayY(shortBaseY, level = 2, configuredOffset = 2.05, heightScale = fp5.heightScale)
        val y3 = HearthVisualLayout.computeTextDisplayY(shortBaseY, level = 3, configuredOffset = 2.05, heightScale = fp5.heightScale)
        val y4 = HearthVisualLayout.computeTextDisplayY(shortBaseY, level = 4, configuredOffset = 2.05, heightScale = fp5.heightScale)
        assertTrue(y1 < y2 && y2 < y3 && y3 < y4)
        assertTrue(y1 >= shortBaseY + 1.30 && y4 <= shortBaseY + 4.40)

        // 回転中心一致検証
        val targetCenter = Vector3f(0.35f, 0.43f, -0.25f)
        val scale = Vector3f(0.90f, 0.15f, 0.15f)
        val rotation = Quaternionf().rotateY(0.7f).rotateZ(0.46f)
        val tf = HearthVisualLayout.centeredTransform(targetCenter, scale, rotation)
        val actualCenter = Vector3f(scale).mul(0.5f)
        tf.leftRotation.transform(actualCenter)
        actualCenter.add(tf.translation)

        assertEquals(targetCenter.x, actualCenter.x, 1.0e-4f)
        assertEquals(targetCenter.y, actualCenter.y, 1.0e-4f)
        assertEquals(targetCenter.z, actualCenter.z, 1.0e-4f)
    }
}
