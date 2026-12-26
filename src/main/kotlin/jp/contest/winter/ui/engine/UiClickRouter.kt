package jp.contest.winter.ui.engine

import jp.contest.winter.api.GamePhase
import jp.contest.winter.ui.dialog.DialogLayout
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.SkillId
import jp.contest.winter.combat.AllySummonBalance
import jp.contest.winter.combat.AllySummonService
import jp.contest.winter.combat.AllyType
import jp.contest.winter.cooking.NabeStationService
import jp.contest.winter.core.SessionServiceImpl
import jp.contest.winter.skill.SkillServiceImpl
import jp.contest.winter.temp.TemperatureServiceImpl
import jp.contest.winter.world.BaseDefenseServiceImpl
import net.kyori.adventure.text.Component
import org.bukkit.GameMode
import org.bukkit.Sound
import org.bukkit.entity.Player
import java.util.UUID
import java.util.WeakHashMap
import kotlin.time.Duration.Companion.minutes
import kotlin.math.roundToInt

internal class UiClickRouter(
    private val session: () -> SessionServiceImpl,
    private val base: () -> BaseDefenseServiceImpl,
    private val temp: () -> TemperatureServiceImpl,
    private val skill: () -> SkillServiceImpl,
    private val allies: () -> AllySummonService,
    private val nabe: NabeStationService,
    private val details: (Player, String) -> Unit
) {
    private data class View(val screen: String, val session: String, val selected: String, val expires: Long,
        val commandId: String = screen, val handle: ((Player, String) -> Unit)? = null)
    private val views = WeakHashMap<Player, View>()
    private val heights = WeakHashMap<Player, Int>()
    private val shaders = WeakHashMap<Player, Boolean>()

    companion object {
        fun allowed(permission: Boolean, active: Boolean, participant: Boolean, frozen: Boolean) =
            permission && active && participant && !frozen

        fun enough(counts: Map<ItemId, Int>, cost: Map<ItemId, Int>) =
            cost.all { (id, n) -> n > 0 && (counts[id] ?: 0) >= n }

        internal val upgradeCost = mapOf(
            ItemId.FIREWOOD to DialogLayout.HEARTH_UPGRADE_FIREWOOD_COST,
            ItemId.SCRAP to DialogLayout.HEARTH_UPGRADE_SCRAP_COST
        )

        internal fun upgradeMaterials(counts: Map<ItemId, Int>): String =
            "強化素材 (所持/必要)　" + upgradeCost.entries.joinToString("　") { (item, need) ->
                "${item.displayName} ${counts[item] ?: 0}/$need"
            }

        // 全素材を確認してから同一メインスレッドで消費する。
        internal fun payUpgrade(counts: Map<ItemId, Int>, consume: (ItemId, Int) -> Boolean): Boolean =
            enough(counts, upgradeCost) && upgradeCost.all { (item, n) -> consume(item, n) }

        private val points = mapOf(ItemId.FIREWOOD to 2, ItemId.SCRAP to 2, ItemId.REPAIR_KIT to 5)
    }

    private fun plainHearthDelivery(player: Player, binchotanOnly: Boolean = false): String {
        val message = jp.contest.winter.ui.dialog.BaseDashboardDialog
            .deliverAllMatchingFromInventory(player, base(), skill(), binchotanOnly)
        return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
            .serialize(net.kyori.adventure.text.minimessage.MiniMessage.miniMessage().deserialize(message))
    }

    fun forget(player: Player) {
        views.remove(player)
        shaders.remove(player)
        heights.remove(player)
    }

    fun show(player: Player, id: String, title: String, fields: List<Overlay>,
             tips: Map<String, String> = emptyMap(), selectedAction: String? = null,
             textHover: Set<String> = emptySet(), actionBlocked: Boolean = false,
             extraButtons: List<io.papermc.paper.registry.data.dialog.ActionButton> = emptyList(),
             handle: (Player, String) -> Unit) {
        if (!player.isOnline) return
        val commandId = id + "_" + UUID.randomUUID()
        val selectedScreen = screens.getValue(id).withSelection(selectedAction)
        val screen = selectedScreen.withSelection("execute_blocked".takeIf { actionBlocked }).copy(id = commandId)
        views[player] = View(id, session().sessionId, "", System.nanoTime() + 5.minutes.inWholeNanoseconds,
            commandId, handle)
        player.showDialog(CanvasDialogBuilder.build(screen, fields, tips, shaders[player] != false, title,
            heights[player] ?: 480, keepOpen = id in RecipeBook.pages || id in setOf("lobby", "frozen_sos", "gallery"),
            textHover = textHover, extraButtons = extraButtons))
    }

    fun height(player: Player, pixels: Int) {
        heights[player] = pixels
        player.sendMessage("次に開くメニューから GUI 高さ ${pixels}px に合わせます。")
    }

    fun shader(player: Player, enabled: Boolean) {
        shaders[player] = enabled
        player.sendMessage("固定ホバーを" + if (enabled) "有効にしました。" else "無効にしました。")
    }

    fun open(p: Player, id: String, selected: String = "", feedback: String = "", notifyChat: Boolean = true) {
        if (!p.isOnline || !p.hasPermission("winter.ui")) return
        val template = screens.getValue(id)
        val choice = template.buttons.firstOrNull { it.hover == selected }
            ?: template.buttons.firstOrNull { it.hover == "mochi_launcher" }
            ?: template.buttons.firstOrNull { it.hover != null }
        val screen = template.withSelection(choice?.id)
        val counts = skill().buildInventoryItemCounts(p)
        val fields = mutableListOf<Overlay>()
        val tips = mutableMapOf<String, String>()
        when (id) {
            "base" -> with(base()) {
                val sleep = session().getSleepStatus()
                val levelSpec = currentLevelSpec
                val nextCosts = getRequiredCostsForNextLevel()
                val progressText = if (nextCosts.isEmpty()) {
                    if (levelSpec.townWideColdImmunity) "Lv.${levelSpec.level} 町全域・完全防寒中"
                    else "Lv.${levelSpec.level} 最大強化"
                } else {
                    val done = hearthUpgradeTracker.getDeliveredSnapshot()
                    "次Lv.${levelSpec.level + 1} " + nextCosts.entries.joinToString(" ") { (cat, req) ->
                        "${cat.displayName}${done[cat] ?: 0}/$req"
                    }
                }
                fields += screen.field("hp", "${hearthHp.roundToInt()}/${hearthMaxHp.roundToInt()}")
                fields += screen.field("ambient", "${temp().diagnose(p).ambientTempC.roundToInt()}℃")
                fields += screen.field("pool", repairMaterialPool.toString())
                fields += screen.field("sleep", "${sleep.sleepingCount}/${sleep.requiredCount}")
                fields += screen.field("upgradeCost", progressText)
                tips["upgrade"] = "大囲炉裏 Lv.${levelSpec.level} ${levelSpec.displayName}\n$progressText"
                tips["deposit"] = "薪・スクラップ・応急修復材を修復資材へ納品。備長炭は大囲炉裏へ納品"
            }
            "cold" -> with(temp().diagnose(p)) {
                val r = temp().getPlayerResistance(p)
                val townImmune = temp().isTownWideColdImmunityActive(p.location)
                val hearthLv = base().currentHearthLevel
                val values = listOf(effectiveTempC, r.baseResistanceC, r.armorBonusC, r.foodBuffBonusC,
                    r.offhandBonusC + r.huddleBonusC + r.vehicleBonusC + r.blessingBonusC)
                val caveLayer = temp().caveClimateAt(p.location)?.layer?.displayName
                val warmerSeconds = temp().handWarmerSeconds(p.uniqueId)
                val status = listOfNotNull(
                    caveLayer?.let { "洞窟・$it" },
                    "カイロ +${r.handWarmerBonusC.roundToInt()}℃ 残${warmerSeconds}秒".takeIf { warmerSeconds > 0 }
                ).joinToString("　")
                if (status.isNotBlank()) {
                    val line = screen.field("advice", status, 0x693C89)
                    fields += line.copy(row = line.row - 1)
                }
                values.forEachIndexed { i, value ->
                    val bar = screen.slots.getValue("bar$i")
                    val step = (kotlin.math.abs(value) / 2.0).roundToInt().coerceIn(0, 20)
                    fields += Overlay(bar.y / 9, bar.x, part = "heat_$step")
                    fields += screen.field("stat$i", "${value.roundToInt()}℃")
                }
                val advice = when {
                    townImmune -> "大囲炉裏 Lv.$hearthLv（町全域・完全防寒中）"
                    deficitC >= 14 -> "極上鍋か防寒着 T2 を用意"
                    deficitC >= 8 -> "豚汁かおでんを食べよう"
                    deficitC > 0 -> "囲炉裏で暖まろう"
                    else -> "耐寒力は十分です（囲炉裏Lv.$hearthLv）"
                }
                fields += if (!townImmune && deficitC > 0) screen.field("advice",
                    "${kotlin.math.ceil(deficitC).toInt()}℃不足　$advice", 0xC04021)
                else screen.field("advice", advice, 0x238452)
            }
            "ally" -> {
                val (snow, dog) = allies().getActiveCounts()
                fields += screen.field("active", "雪 $snow/${AllySummonBalance.MAX_SNOWMEN} 犬 $dog/${AllySummonBalance.MAX_DOGS}")
                for ((key, type) in mapOf("snow" to AllyType.SNOWMAN, "dog" to AllyType.DOG)) {
                    val cost = AllySummonBalance.costFor(type)
                    tips["select_$key"] = cost.entries.joinToString("  ") { (item, need) ->
                        "${item.displayName} ${counts[item] ?: 0}/$need"
                    }
                    if (key == choice?.hover) fields += screen.materialFields(cost, counts)
                }
                tips["details"] = "必要素材・キット作成"
            }
            "craft" -> {
                tips["recipes"] = "レシピ帳・技術クラフト一覧（携帯カイロ・応急修復材・雪上軽トラなど）"
                val recipes = skill().getRecipes().associateBy { it.id }
                for (b in screen.buttons.filter { it.hover != null }) {
                    val r = recipes[b.hover] ?: continue
                    tips[b.id] = b.label + "\n" + r.description + "\n" +
                        r.ingredients.entries.joinToString("  ") { (item, n) -> "${item.displayName} ×$n" }
                    if (b != choice) continue
                    fields += screen.field("level", "Lv${skill().getSkillLevel(p.uniqueId, r.requiredSkill)}/${r.requiredLevel}")
                    val inventory = if (r.requiredSkill == SkillId.COOKING)
                        skill().buildInventoryItemCounts(p, SkillId.COOKING) else counts
                    fields += screen.materialFields(r.ingredients, inventory)
                    if (r.requiredSkill == SkillId.COOKING) tips["execute"] = "大鍋の調理レシピを開く"
                }
            }
        }
        views[p] = View(id, session().sessionId, choice?.hover ?: selected, System.nanoTime() + 5.minutes.inWholeNanoseconds)
        if (notifyChat && feedback.isNotBlank()) p.sendMessage(Component.text(feedback))
        p.showDialog(CanvasDialogBuilder.build(screen, fields, tips, shaders[p] != false,
            feedback.ifBlank { "冬囲い工房" }, heights[p] ?: 480, keepOpen = true))
    }

    fun openRecipes(p: Player, selected: String = "", pot: UUID? = null, feedback: String = "") {
        if (!p.isOnline || !p.hasPermission("winter.ui")) return
        val id = RecipeBook.pageFor(selected) ?: "recipes"
        val screen = screens.getValue(id)
        val tiles = screen.buttons.filter { it.hover != null }
        val choice = tiles.firstOrNull { it.hover == selected } ?: tiles.first()
        val key = requireNotNull(choice.hover)
        val service = skill()
        val recipes = service.getRecipes(SkillId.COOKING).associateBy { it.id.lowercase() }
        val counts = service.buildInventoryItemCounts(p, SkillId.COOKING)
        val recipe = recipes[key]
        val teamLevel = nabe.resolveTeamMaxCookingLevel()
        val personalLevel = service.getSkillLevel(p.uniqueId, SkillId.COOKING)
        val direct = RecipeBook.usesDirectCraft(recipe, pot != null)
        val tileIssues = tiles.associate { tile ->
            val tileRecipe = recipes[tile.hover]
            val tileDirect = RecipeBook.usesDirectCraft(tileRecipe, pot != null)
            val tileLevel = if (tileDirect) personalLevel else teamLevel
            tile.id to RecipeBook.tileIssue(tileRecipe, counts, tileLevel, tileDirect) { items ->
                service.matchCookingRecipe(items, tileLevel)?.entry
            }
        }
        val actionIssue = when {
            recipe == null -> RecipeBook.unavailable
            pot != null -> nabe.transferIssue(p, pot, recipe, counts, teamLevel)
            !direct -> RecipeBook.potRequired
            !canCraftCookingAmmo(p) -> RecipeBook.participantRequired
            else -> tileIssues.getValue(choice.id)
        }
        val level = if (direct) personalLevel else teamLevel
        val marks = tiles.mapNotNull { RecipeBook.tileMark(screen, requireNotNull(it.hover), tileIssues.getValue(it.id)) }
        val fields = RecipeBook.fields(screen, choice.label, recipe, counts, level, direct, actionIssue) + marks
        val tips = tiles.associate { b ->
            b.id to (recipes[b.hover]?.let { RecipeBook.tooltip(it, counts, tileIssues.getValue(b.id), b == choice) }
                ?: RecipeBook.unavailable.message)
        }.toMutableMap()
        tips["execute"] = RecipeBook.actionTooltip(direct, actionIssue)
        tips["details"] = "料理・技術クラフトの全レシピ"
        val textHover = tiles.filter { tile ->
            val item = requireNotNull(tile.hover)
            item !in recipes || recipes[item] != service.bundledCooking[item]
        }.map { it.id }.toSet()
        show(p, id, feedback.ifBlank { "レシピ帳" }, fields, tips, choice.id,
            textHover + choice.id, actionBlocked = actionIssue != null) { actor, action ->
            when (action) {
                "close" -> actor.closeDialog()
                "craft" -> open(actor, "craft", key)
                "details" -> details(actor, "craft")
                "recipes", "recipes2" -> {
                    val first = screens.getValue(action).buttons.first { it.hover != null }
                    openRecipes(actor, if (action == id) key else requireNotNull(first.hover), pot)
                }
                "execute" -> {
                    val current = service.getRecipes(SkillId.COOKING).singleOrNull { it.id.equals(key, true) }
                    val message = when {
                        current == null || current != recipe -> RecipeBook.unavailable.message
                        pot != null -> nabe.transferRecipe(actor, pot, key)
                        !direct -> RecipeBook.POT_HELP
                        !canCraftCookingAmmo(actor) -> RecipeBook.participantRequired.message
                        else -> service.craftCookingRecipe(actor, key).message
                    }
                    if (message == null) actor.closeDialog() else {
                        actor.sendMessage(Component.text(message))
                        openRecipes(actor, key, pot, message)
                    }
                }
                else -> tiles.singleOrNull { it.id == action }?.hover?.let { openRecipes(actor, it, pot) }
            }
        }
    }

    private fun canCraftCookingAmmo(player: Player): Boolean {
        val game = session()
        return allowed(!player.isDead && player.gameMode != GameMode.SPECTATOR,
            game.phase == GamePhase.ACTIVE, player.uniqueId in game.getParticipants(), temp().isFrozen(player.uniqueId))
    }

    // Brigadier のプレイヤーコマンドからメインスレッドで呼び出す。
    fun click(p: Player, id: String, action: String) {
        val view = views[p] ?: return
        val game = session()
        if (!p.isOnline || id != view.commandId ||
            game.sessionId != view.session || System.nanoTime() > view.expires) return
        val button = screens[view.screen]?.buttons?.singleOrNull { it.id == action } ?: return
        views.remove(p)
        p.playSound(p.location, Sound.UI_BUTTON_CLICK, 0.5f, 1.2f)
        view.handle?.let { handle ->
            handle(p, action)
            // 次画面のない操作だけ閉じる。設定入力は標準 Dialog に引き継ぐ。
            if (view.screen in setOf("lobby", "frozen_sos") &&
                action != "custom" && p !in views) p.closeDialog()
            return
        }
        when {
            action == "close" -> return p.closeDialog()
            action == "recipes" -> return openRecipes(p, view.selected)
            action == "execute" && view.screen == "craft" && RecipeBook.pageFor(view.selected) != null ->
                return openRecipes(p, view.selected)
            action in screens -> return open(p, action, view.selected)
            button.hover != null -> return open(p, id, button.hover)
            action == "refresh" -> return open(p, id, view.selected)
            action == "details" && id == "cold" -> return details(p, id)
        }
        if (!allowed(p.hasPermission("winter.ui") && !p.isDead && p.gameMode != GameMode.SPECTATOR,
                game.phase == GamePhase.ACTIVE, p.uniqueId in game.getParticipants(), temp().isFrozen(p.uniqueId))) {
            return open(p, id, view.selected, "試合中の氷漬けでない参加者のみ操作できます")
        }
        val service = skill()
        val counts = service.buildInventoryItemCounts(p)
        var notifyChat = true
        val message = when (action) {
            "details" -> return details(p, id)
            "execute" -> {
                val recipe = service.getRecipes().singleOrNull { it.id == view.selected }
                when {
                    recipe?.requiredSkill == SkillId.COOKING -> return details(p, "craft")
                    recipe == null -> "レシピが見つかりません"
                    !enough(counts, recipe.ingredients) -> "必要素材が不足しています"
                    else -> service.craftTechRecipe(p, recipe.id).message
                }
            }
            "deposit" -> {
                val materials = counts.filterKeys { it in points }
                var delivered = 0
                for ((item, n) in materials) {
                    if (service.consumeItem(p, item, n)) delivered += points.getValue(item) * n
                }
                if (delivered > 0) base().addRepairMaterial(delivered, p.uniqueId)
                val charcoal = plainHearthDelivery(p, binchotanOnly = true)
                listOfNotNull("修復資材 ＋$delivered".takeIf { delivered > 0 }, charcoal.takeIf { it.isNotBlank() })
                    .joinToString("　").ifBlank { "納品できる資材がありません" }
            }
            "upgrade" -> plainHearthDelivery(p)
            "summon" -> {
                val type = if (view.selected == "snow") AllyType.SNOWMAN else AllyType.DOG
                if (!enough(counts, AllySummonBalance.costFor(type))) "召喚素材が不足しています"
                else {
                    // AllySummonService 側で詳細メッセージをチャット送信するため重複を避ける
                    notifyChat = false
                    if (allies().trySummonWithMaterials(p, type, p.location)) "召喚しました"
                    else "召喚できませんでした"
                }
            }
            else -> return
        }
        open(p, id, view.selected, message, notifyChat)
    }
}
