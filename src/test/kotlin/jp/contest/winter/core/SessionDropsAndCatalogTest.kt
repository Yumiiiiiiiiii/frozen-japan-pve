package jp.contest.winter.core

import jp.contest.winter.api.ItemId
import jp.contest.winter.api.PdcKeys
import org.bukkit.World
import org.bukkit.entity.Item
import org.bukkit.event.entity.ItemSpawnEvent
import org.bukkit.persistence.PersistentDataContainer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

class SessionDropsAndCatalogTest {
    @Test
    fun activeSessionMarksDropsAndCleanupRemovesTaggedDropsInEveryStage() {
        val stages = List(4) { Stage() }
        val other = Stage()
        var session: String? = "match"
        val drops = SessionDrops({ stages.map { it.world } }, { session })
        val stageDrops = stages.map { stage -> Drop(stage).also { drops.onSpawn(ItemSpawnEvent(it.item)) } }
        val outside = Drop(other)
        drops.onSpawn(ItemSpawnEvent(outside.item))
        assertNull(outside.data[PdcKeys.SESSION_ID])
        for (drop in stageDrops) {
            assertEquals("match", drop.data[PdcKeys.SESSION_ID])
            assertFalse(drop.persistent)
        }

        session = null
        drops.cleanup()
        assertTrue(stageDrops.all { it.removed })
        assertFalse(outside.removed)
        val lobbyDrop = Drop(stages.first())
        drops.onSpawn(ItemSpawnEvent(lobbyDrop.item))
        assertNull(lobbyDrop.data[PdcKeys.SESSION_ID])
        assertTrue(lobbyDrop.persistent)
    }

    @Test
    fun `コマンド補完と全ページで料理と洞窟を含む全アイテムを共有する`() {
        assertEquals(ItemCatalog.entries, ItemCatalog.pages.flatten())
        val suggestions = ItemCatalog.entries.map { it.key }
        for (item in ItemId.entries) assertEquals(1, suggestions.count { it == item.key })
        assertTrue(suggestions.containsAll(listOf("bear_meat", "omamori", "fukubukuro", "yosenabe",
            "hand_warmer", "binchotan", "yunohana", "yaminabe")))
        assertEquals(1, suggestions.count { it == "yaminabe" })
    }

    @Test
    fun catalogIncludesEachIdExactlyOnceAndSplitsAfter45Slots() {
        val entries = ItemCatalog.pages.flatten()
        val keys = entries.map { it.key }
        assertEquals(ItemId.entries.size + 1, keys.size)
        assertEquals(ItemId.entries.map { it.key }.toSet() + "yaminabe", keys.toSet())
        assertEquals(entries.sortedBy { it.category.ordinal }, entries)
        assertEquals(listOf(45), ItemCatalog.paginate((1..45).toList()).map { it.size })
        assertEquals(listOf(45, 45, 1), ItemCatalog.paginate((1..91).toList()).map { it.size })
        assertEquals((1..91).toList(), ItemCatalog.paginate((1..91).toList()).flatten())
    }

    private class Stage {
        val items = mutableListOf<Item>()
        val world = stub<World> { method, _ ->
            when (method) {
                "getEntitiesByClass" -> items
                "hashCode" -> System.identityHashCode(this)
                else -> error(method)
            }
        }
    }

    private class Drop(stage: Stage) {
        val data = mutableMapOf<Any?, Any?>()
        var removed = false
        var persistent = true
        private val pdc = stub<PersistentDataContainer> { method, args ->
            when (method) {
                "get" -> data[args[0]]
                "set" -> { data[args[0]] = args[2]; null }
                else -> error(method)
            }
        }
        val item = stub<Item> { method, args ->
            when (method) {
                "getWorld" -> stage.world
                "getPersistentDataContainer" -> pdc
                "setPersistent" -> { persistent = args[0] as Boolean; null }
                "remove" -> { removed = true; null }
                else -> error(method)
            }
        }.also { stage.items.add(it) }
    }

    companion object {
        private inline fun <reified T> stub(crossinline action: (String, Array<out Any?>) -> Any?): T =
            T::class.java.cast(Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { proxy, method, args ->
                if (method.name == "equals") proxy === args?.get(0) else action(method.name, args ?: emptyArray())
            })
    }
}
