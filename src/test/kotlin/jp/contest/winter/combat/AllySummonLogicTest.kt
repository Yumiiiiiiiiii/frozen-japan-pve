package jp.contest.winter.combat

import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.EnemyType
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.api.ThawSource
import jp.contest.winter.display.AllyDisplayMath
import org.joml.Quaternionf
import org.joml.Vector3f
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

class AllySummonLogicTest {

    private fun newState(type: AllyType, remainingSeconds: Int = type.initialWarmthSeconds): AllyState =
        AllyState(
            allyId = "test_${type.key}",
            type = type,
            anchor = AnchorPoint(0.5, 65.0, 0.5),
            warmthTicks = remainingSeconds * 20.0
        )

    @Test
    fun `summon cap enforces max 2 snowmen and max 1 dog independently`() {
        assertTrue(AllySummonLogic.canSummon(AllyType.SNOWMAN, activeSnowmen = 0, activeDogs = 0))
        assertTrue(AllySummonLogic.canSummon(AllyType.SNOWMAN, activeSnowmen = 1, activeDogs = 1))
        assertFalse(AllySummonLogic.canSummon(AllyType.SNOWMAN, activeSnowmen = 2, activeDogs = 0))

        assertTrue(AllySummonLogic.canSummon(AllyType.DOG, activeSnowmen = 2, activeDogs = 0))
        assertFalse(AllySummonLogic.canSummon(AllyType.DOG, activeSnowmen = 0, activeDogs = 1))
    }

    @Test
    fun `initial warmth is within 90 to 120 seconds and colder stages decay faster`() {
        assertTrue(AllyType.SNOWMAN.initialWarmthSeconds in 90..120)
        assertTrue(AllyType.DOG.initialWarmthSeconds in 90..120)

        val shiwasu = AllySummonLogic.stageWarmthDecayMultiplier(SeasonStage.SHIWASU)
        val shogatsu = AllySummonLogic.stageWarmthDecayMultiplier(SeasonStage.SHOGATSU)
        val setsubun = AllySummonLogic.stageWarmthDecayMultiplier(SeasonStage.SETSUBUN)
        val risshun = AllySummonLogic.stageWarmthDecayMultiplier(SeasonStage.RISSHUN)

        assertTrue(shiwasu < shogatsu)
        assertTrue(shogatsu < setsubun)
        assertEquals(0.0, risshun, 1.0e-6)

        val dyingState = newState(AllyType.SNOWMAN, remainingSeconds = 1)
        assertFalse(AllySummonLogic.tickWarmth(dyingState, SeasonStage.SHIWASU, 10L))
        assertTrue(AllySummonLogic.tickWarmth(dyingState, SeasonStage.SHIWASU, 10L))
        assertEquals(0, dyingState.remainingSeconds())
    }

    @Test
    fun `feeding warm food extends warmth timer clamps to max and rejects invalid items`() {
        val state = newState(AllyType.DOG, remainingSeconds = 40)

        val rejected = AllySummonLogic.tryFeedWarmItem(state, ItemId.SCRAP)
        assertFalse(rejected.consumed)
        assertEquals(40, state.remainingSeconds())

        val fedSweetPotato = AllySummonLogic.tryFeedWarmItem(state, ItemId.ROASTED_SWEET_POTATO)
        assertTrue(fedSweetPotato.consumed)
        assertEquals(35, fedSweetPotato.addedSeconds)
        assertEquals(75, state.remainingSeconds())

        // 品質Tier 2 豚汁（55 * 1.25 = 69秒）
        val fedTonjiru = AllySummonLogic.tryFeedWarmItem(state, ItemId.TONJIRU, qualityTier = 2)
        assertTrue(fedTonjiru.consumed)
        assertEquals(69, fedTonjiru.addedSeconds)
        assertEquals(144, state.remainingSeconds())

        // 最大180秒でクランプ
        val fedSupreme = AllySummonLogic.tryFeedWarmItem(state, ItemId.SUPREME_NABE)
        assertTrue(fedSupreme.consumed)
        assertEquals(36, fedSupreme.addedSeconds)
        assertEquals(AllyType.DOG.maxWarmthSeconds, state.remainingSeconds())

        // 満タン時は消費されない
        val rejectedFull = AllySummonLogic.tryFeedWarmItem(state, ItemId.AMAZAKE)
        assertFalse(rejectedFull.consumed)
        assertEquals(AllyType.DOG.maxWarmthSeconds, state.remainingSeconds())
    }

    @Test
    fun `karakuri snowman turret shot never triggers mouth stuff crit or boss cancel`() {
        val entityY = 64.0
        val entityHeight = 2.0
        val headHitY = entityY + entityHeight * 0.72

        // 開口中・正面・頭部命中であっても ALLY_TURRET は絶対に餅詰まり非発動
        assertFalse(
            CombatLogic.isMouthStuffCritHit(
                isMouthOpen = true,
                shooterType = MochiShooterType.ALLY_TURRET,
                hitY = headHitY,
                entityY = entityY,
                entityHeight = entityHeight,
                entityLookX = 0.0,
                entityLookZ = 1.0,
                projectileVelX = 0.0,
                projectileVelZ = -1.5
            )
        )

        // 照準高も頭部判定ライン（0.58）より明確に低い胴体狙いであること
        val torsoAimY = AllySummonLogic.computeTorsoAimY(entityY, entityHeight)
        assertTrue(torsoAimY < entityY + entityHeight * CombatBalance.HEAD_HIT_HEIGHT_RATIO)
    }

    @Test
    fun `snowman selects enemy closest to hearth within range and ignores sleeping enemies`() {
        val farFromHearth = SnowmanTargetCandidate(
            entityId = UUID.randomUUID(),
            type = EnemyType.BANDIT,
            distanceToTurret = 4.0,
            distanceSqToHearth = 400.0
        )
        val closestToHearthSleeping = SnowmanTargetCandidate(
            entityId = UUID.randomUUID(),
            type = EnemyType.BANDIT,
            distanceToTurret = 5.0,
            distanceSqToHearth = 9.0,
            isSleepingInKotatsu = true
        )
        val closestToHearthAwake = SnowmanTargetCandidate(
            entityId = UUID.randomUUID(),
            type = EnemyType.ONI_MINION,
            distanceToTurret = 12.0,
            distanceSqToHearth = 25.0
        )
        val outOfRange = SnowmanTargetCandidate(
            entityId = UUID.randomUUID(),
            type = EnemyType.SNOW_ONI,
            distanceToTurret = 18.0,
            distanceSqToHearth = 1.0
        )

        val chosen = AllySummonLogic.selectSnowmanTarget(
            listOf(farFromHearth, closestToHearthSleeping, closestToHearthAwake, outOfRange)
        )
        assertNotNull(chosen)
        assertEquals(closestToHearthAwake.entityId, chosen?.entityId)

        assertNull(AllySummonLogic.selectSnowmanTarget(listOf(closestToHearthSleeping, outOfRange)))
        val bear = closestToHearthAwake.copy(type = EnemyType.WINTER_BEAR, distanceSqToHearth = 0.0)
        assertNull(AllySummonLogic.selectSnowmanTarget(listOf(bear)))
        assertEquals(farFromHearth, AllySummonLogic.selectSnowmanTarget(listOf(bear, farFromHearth)))
    }

    @Test
    fun `rescue dog prioritizes frozen rescue then resource fetch then scout bark then patrol`() {
        val frozenFar = FrozenPlayerCandidate(UUID.randomUUID(), distanceToDog = 18.0)
        val frozenNear = FrozenPlayerCandidate(UUID.randomUUID(), distanceToDog = 6.0)
        val dropNear = DroppedResourceCandidate(UUID.randomUUID(), ItemId.SCRAP, repairPoints = 2, distanceToDog = 3.0)
        val dropFar = DroppedResourceCandidate(UUID.randomUUID(), ItemId.REPAIR_KIT, repairPoints = 5, distanceToDog = 10.0)

        // 1. 最優先: 氷漬け味方（近い方）
        val actionRescue = AllySummonLogic.decideDogAction(
            frozenPlayers = listOf(frozenFar, frozenNear),
            droppedResources = listOf(dropNear, dropFar),
            nearbyEnemyCountWithinScout = 3,
            barkCooldownTicks = 0L
        )
        assertEquals(DogAction.RescueFrozenPlayer(frozenNear.playerId, 6.0), actionRescue)

        // 2. 次点: ドロップ資材回収（近い方）
        val actionFetch = AllySummonLogic.decideDogAction(
            frozenPlayers = emptyList(),
            droppedResources = listOf(dropFar, dropNear),
            nearbyEnemyCountWithinScout = 2,
            barkCooldownTicks = 0L
        )
        assertEquals(DogAction.FetchResource(dropNear.itemEntityId, 3.0), actionFetch)

        // 3. 索敵吠え: クールダウン0 かつ 周囲に敵あり
        val actionBark = AllySummonLogic.decideDogAction(
            frozenPlayers = emptyList(),
            droppedResources = emptyList(),
            nearbyEnemyCountWithinScout = 1,
            barkCooldownTicks = 0L
        )
        assertEquals(DogAction.ScoutBark, actionBark)

        // 4. パトロール: クールダウン残あり または 敵なし
        assertEquals(
            DogAction.Patrol,
            AllySummonLogic.decideDogAction(emptyList(), emptyList(), nearbyEnemyCountWithinScout = 2, barkCooldownTicks = 40L)
        )
        assertEquals(
            DogAction.Patrol,
            AllySummonLogic.decideDogAction(emptyList(), emptyList(), nearbyEnemyCountWithinScout = 0, barkCooldownTicks = 0L)
        )

        // 回収ポイント換算 & ThawSource.ALLY_DOG 存在確認
        assertEquals(2, AllySummonLogic.repairPointsForDrop(ItemId.FIREWOOD))
        assertEquals(2, AllySummonLogic.repairPointsForDrop(ItemId.SCRAP))
        assertEquals(5, AllySummonLogic.repairPointsForDrop(ItemId.REPAIR_KIT))
        assertEquals(0, AllySummonLogic.repairPointsForDrop(ItemId.SNOW_VEGETABLE))
        assertEquals("ALLY_DOG", ThawSource.ALLY_DOG.name)
    }

    @Test
    fun `centered rotated transform keeps block center aligned for arbitrary yaw and gear roll`() {
        val offset = Vector3f(0.15f, 1.02f, -0.33f)
        val scale = Vector3f(0.32f, 0.32f, 0.05f)
        val yaws = listOf(0f, 90f, 180f, -90f, 37f)
        val rolls = listOf(0f, (Math.PI / 4.0).toFloat())

        for (yaw in yaws) {
            val yawRad = Math.toRadians(-yaw.toDouble()).toFloat()
            val expectedCenter = Quaternionf().rotateY(yawRad).transform(Vector3f(offset))
            for (roll in rolls) {
                val tf = AllyDisplayMath.centeredRotatedTransform(offset, scale, yaw, roll)
                // BlockDisplay のローカル中心 (0.5, 0.5, 0.5) にスケール・左回転・平行移動を適用
                val actualCenter = Vector3f(0.5f, 0.5f, 0.5f)
                    .mul(tf.scale)
                tf.leftRotation.transform(actualCenter)
                actualCenter.add(tf.translation)

                assertEquals(expectedCenter.x, actualCenter.x, 1.0e-4f, "yaw=$yaw roll=$roll x")
                assertEquals(expectedCenter.y, actualCenter.y, 1.0e-4f, "yaw=$yaw roll=$roll y")
                assertEquals(expectedCenter.z, actualCenter.z, 1.0e-4f, "yaw=$yaw roll=$roll z")
            }
        }
    }
}
