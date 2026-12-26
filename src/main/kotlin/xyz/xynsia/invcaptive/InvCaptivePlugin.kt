/*
 * Modified Kotlin port/fork of monun/inv-captive.
 * Original project: https://github.com/monun/inv-captive
 * License: GPL-3.0; see LICENSE.md.
 */
package xyz.xynsia.invcaptive

import io.papermc.paper.event.player.PlayerInventorySlotChangeEvent
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Sound
import org.bukkit.attribute.Attribute
import org.bukkit.command.Command
import org.bukkit.command.CommandSender
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityPickupItemEvent
import org.bukkit.event.entity.EntityShootBowEvent
import org.bukkit.event.entity.ItemSpawnEvent
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.inventory.*
import org.bukkit.event.player.*
import org.bukkit.event.world.WorldSaveEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Collections
import java.util.EnumMap
import java.util.Random
import java.util.UUID

open class InvCaptivePlugin : JavaPlugin(), Listener {
    companion object { private const val TOTAL_SLOTS = 41 }

    private val state = InventorySync(TOTAL_SLOTS)
    private val shared get() = state.items
    private val unlocked get() = state.unlocked
    private val releaseSlots = EnumMap<Material, Int>(Material::class.java)
    private val discoveries = linkedMapOf<Material, String>()
    private val dead = mutableSetOf<UUID>()
    private lateinit var lockKey: NamespacedKey
    private var stateLoaded = false
    private var seed = 0L
    private var synchronizing = false
    private var syncQueued = false
    private var lastConflictWarning = 0L
    private var healthSyncEnabled = false
    private var hungerSyncEnabled = false
    private var sharedHealth: Double? = null
    private var sharedFoodLevel: Int? = null
    private var sharedSaturation: Float? = null
    private var sharedExhaustion: Float? = null
    private val healthBaselines = mutableMapOf<UUID, Double>()
    private data class HungerSnapshot(val foodLevel: Int, val saturation: Float, val exhaustion: Float)
    private val hungerBaselines = mutableMapOf<UUID, HungerSnapshot>()

    override fun onEnable() {
        dataFolder.mkdirs()
        lockKey = NamespacedKey(this, "locked_slot")
        loadSeed()
        loadSyncSettings()
        buildReleaseMap()
        loadInventory()
        stateLoaded = true
        server.pluginManager.registerEvents(this, this)
        Bukkit.getOnlinePlayers().forEach(::apply)
        // Covers commands, item components, armor wear, repair and changes made by other plugins.
        Bukkit.getScheduler().runTaskTimer(this, Runnable { synchronize() }, 1L, 1L)
        Bukkit.getScheduler().runTaskTimer(this, Runnable { synchronize(); saveInventory() }, 100L, 100L)
    }

    override fun onDisable() {
        if (!stateLoaded) return
        synchronize()
        saveInventory()
    }

    private fun loadSeed() {
        val config = YamlConfiguration()
        val file = File(dataFolder, "config.yml")
        if (file.exists()) config.load(file) // Fail safely rather than overwrite corrupt state.
        if (config.contains("seed")) { seed = config.getLong("seed"); return }
        seed = Random().nextLong()
        config["seed"] = seed
        config.save(file)
    }

    private fun loadSyncSettings() {
        val file = File(dataFolder, "config.yml")
        val config = YamlConfiguration()
        if (file.exists()) config.load(file)
        healthSyncEnabled = config.getBoolean("sync.health", false)
        hungerSyncEnabled = config.getBoolean("sync.hunger", false)
    }

    private fun saveSyncSettings() {
        val file = File(dataFolder, "config.yml")
        val config = YamlConfiguration()
        if (file.exists()) config.load(file)
        config["sync.health"] = healthSyncEnabled
        config["sync.hunger"] = hungerSyncEnabled
        config.save(file)
    }

    private fun buildReleaseMap() {
        val blocks = Material.values().filter { !it.isLegacy && it.isBlock && !it.isAir }.toMutableList()
        Collections.shuffle(blocks, Random(seed))
        releaseSlots.clear()
        val occupied = mutableSetOf<Int>()
        val mappingFile = File(dataFolder, "mapping.json")
        if (mappingFile.exists()) {
            // JSON is valid YAML. Reuse the old mapping rather than reshuffling
            // existing progress when the Material enum changes between versions.
            val saved = YamlConfiguration()
            saved.load(mappingFile)
            if (saved.getLong("seed") == seed) {
                for (entry in saved.getMapList("slots")) {
                    val slot = (entry["slot"] as? Number)?.toInt() ?: continue
                    val name = entry["material"] as? String ?: continue
                    val material = Material.getMaterial(name.removePrefix("LEGACY_")) ?: continue
                    if (slot !in 0 until TOTAL_SLOTS || slot in occupied || material in releaseSlots ||
                        material.isLegacy || !material.isBlock || material.isAir) continue
                    releaseSlots[material] = slot
                    occupied.add(slot)
                }
            }
        }
        val remaining = blocks.filterNot { it in releaseSlots }.iterator()
        for (slot in 0 until TOTAL_SLOTS) {
            if (slot !in occupied && remaining.hasNext()) releaseSlots[remaining.next()] = slot
        }
        val bySlot = arrayOfNulls<Material>(TOTAL_SLOTS)
        releaseSlots.forEach { (material, slot) -> bySlot[slot] = material }
        File(dataFolder, "mapping.json").writeText(
            "{\"seed\":$seed,\"slots\":[" + (0 until TOTAL_SLOTS).joinToString(",") {
                "{\"slot\":$it,\"material\":\"${bySlot[it]?.name ?: ""}\"}"
            } + "]}"
        )
    }

    private fun resetState() {
        discoveries.clear()
        for (i in 0 until TOTAL_SLOTS) { unlocked[i] = false; shared[i] = barrier() }
        unlocked[0] = true
        shared[0] = null
    }

    private fun loadInventory() {
        resetState()
        val file = File(dataFolder, "inventory.yml")
        if (!file.exists()) return
        val yaml = YamlConfiguration()
        yaml.load(file)
        val savedUnlocked = yaml.getBooleanList("unlocked")
        val savedSlots = yaml.getList("slots")
        for (i in 0 until TOTAL_SLOTS) {
            if (i < savedUnlocked.size) unlocked[i] = savedUnlocked[i]
            val saved = savedSlots?.getOrNull(i) as? ItemStack
            // Migrate the old untagged, tooltip-hidden lock placeholders.
            val legacyLock = saved?.type == Material.BARRIER && saved.itemMeta.isHideTooltip
            shared[i] = if (!unlocked[i]) barrier() else if (legacyLock || isBarrier(saved)) null else InventorySync.clean(saved)
        }
    }

    private fun saveInventory() {
        val yaml = YamlConfiguration()
        yaml["unlocked"] = unlocked.toList()
        yaml["slots"] = shared.map { InventorySync.clean(it) }
        val target = File(dataFolder, "inventory.yml").toPath()
        val temporary = File(dataFolder, "inventory.yml.tmp").toPath()
        try {
            yaml.save(temporary.toFile())
            try { Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE) }
            catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (ex: Exception) { logger.severe("Could not save inventory.yml: ${ex.message}") }
    }

    private fun barrier(): ItemStack = ItemStack(Material.BARRIER).also {
        it.itemMeta = it.itemMeta.apply {
            isHideTooltip = true
            persistentDataContainer.set(lockKey, PersistentDataType.BYTE, 1.toByte())
        }
    }

    private fun isBarrier(item: ItemStack?): Boolean = item?.type == Material.BARRIER &&
        item.itemMeta.persistentDataContainer.has(lockKey, PersistentDataType.BYTE)
    private fun locked(slot: Int): Boolean = slot in 0 until TOTAL_SLOTS && !unlocked[slot]
    private fun eligible(player: Player): Boolean = player.isOnline && !player.isDead && player.uniqueId !in dead
    private fun maxHealth(player: Player): Double =
        player.getAttribute(Attribute.MAX_HEALTH)?.value?.coerceAtLeast(1.0) ?: 20.0

    private fun clearHealthState() {
        sharedHealth = null
        healthBaselines.clear()
    }

    private fun clearHungerState() {
        sharedFoodLevel = null
        sharedSaturation = null
        sharedExhaustion = null
        hungerBaselines.clear()
    }

    /** Merge per-player deltas, then apply one canonical state to every online replica. */
    private fun synchronizeVitals() {
        val players = Bukkit.getOnlinePlayers().filter(::eligible)
        if (healthSyncEnabled) {
            if (players.isEmpty()) clearHealthState()
            else {
                if (sharedHealth == null) sharedHealth = players.minOf { it.health.coerceIn(0.0, maxHealth(it)) }
                var delta = 0.0
                for (player in players) {
                    val current = player.health.coerceIn(0.0, maxHealth(player))
                    val previous = healthBaselines[player.uniqueId]
                    if (previous != null) delta += current - previous
                    healthBaselines[player.uniqueId] = current
                }
                val cap = players.minOf { maxHealth(it) }
                sharedHealth = (sharedHealth!! + delta).coerceIn(0.0, cap)
                val target = sharedHealth!!
                for (player in players) {
                    val applied = target.coerceAtMost(maxHealth(player))
                    if (kotlin.math.abs(player.health - applied) > 0.0001) player.health = applied
                    healthBaselines[player.uniqueId] = applied
                }
            }
        } else clearHealthState()

        if (hungerSyncEnabled) {
            if (players.isEmpty()) clearHungerState()
            else {
                if (sharedFoodLevel == null) sharedFoodLevel = players.minOf { it.foodLevel }
                if (sharedSaturation == null) sharedSaturation = players.minOf { it.saturation }
                if (sharedExhaustion == null) sharedExhaustion = players.minOf { it.exhaustion }
                var foodDelta = 0
                var saturationDelta = 0f
                var exhaustionDelta = 0f
                for (player in players) {
                    val current = HungerSnapshot(player.foodLevel, player.saturation, player.exhaustion)
                    val previous = hungerBaselines[player.uniqueId]
                    if (previous != null) {
                        foodDelta += current.foodLevel - previous.foodLevel
                        saturationDelta += current.saturation - previous.saturation
                        exhaustionDelta += current.exhaustion - previous.exhaustion
                    }
                    hungerBaselines[player.uniqueId] = current
                }
                sharedFoodLevel = (sharedFoodLevel!! + foodDelta).coerceIn(0, 20)
                sharedSaturation = (sharedSaturation!! + saturationDelta).coerceIn(0f, sharedFoodLevel!!.toFloat())
                sharedExhaustion = (sharedExhaustion!! + exhaustionDelta).coerceIn(0f, 4f)
                val food = sharedFoodLevel!!
                val saturation = sharedSaturation!!
                val exhaustion = sharedExhaustion!!
                for (player in players) {
                    player.foodLevel = food
                    player.saturation = saturation.coerceAtMost(food.toFloat())
                    player.exhaustion = exhaustion
                    hungerBaselines[player.uniqueId] = HungerSnapshot(player.foodLevel, player.saturation, player.exhaustion)
                }
            }
        } else clearHungerState()
    }
    private fun snapshot(player: Player): Array<ItemStack?> = Array(TOTAL_SLOTS) { InventorySync.clean(player.inventory.getItem(it)) }

    /** Write only changed slots: rewriting the active hand each tick interrupts eating/bows. */
    private fun apply(player: Player) {
        for (slot in 0 until TOTAL_SLOTS) {
            if (InventorySync.clean(player.inventory.getItem(slot)) != shared[slot]) {
                player.inventory.setItem(slot, InventorySync.clean(shared[slot]))
            }
        }
        state.delivered(player.uniqueId, snapshot(player))
    }

    private fun captureOnly(exclude: UUID? = null, include: Player? = null) {
        val observed = linkedMapOf<UUID, Array<ItemStack?>>()
        for (player in Bukkit.getOnlinePlayers()) {
            if (player.uniqueId != exclude && (eligible(player) || player == include)) observed[player.uniqueId] = snapshot(player)
        }
        val conflicts = state.capture(observed)
        preserveOverflow()
        if (conflicts > 0 && System.currentTimeMillis() - lastConflictWarning > 5000) {
            lastConflictWarning = System.currentTimeMillis()
            logger.warning("Rejected $conflicts conflicting shared-slot edits; check plugins that write inventories directly.")
        }
    }

    private fun preserveOverflow() {
        for ((owner, item) in state.drainOverflow()) {
            val remaining = state.insert(item) ?: continue
            val player = Bukkit.getPlayer(owner) ?: Bukkit.getOnlinePlayers().firstOrNull()
            if (player != null) player.world.dropItemNaturally(player.location, remaining)
            else error("Cannot deliver shared inventory overflow without an online owner")
        }
    }

    private fun synchronize() {
        if (synchronizing) return
        synchronizing = true
        try {
            captureOnly()
            synchronizeVitals()
            val pending = discoveries.toMap()
            discoveries.clear()
            for ((material, playerName) in pending) {
                val slot = releaseSlots[material] ?: continue
                if (!locked(slot)) continue
                unlocked[slot] = true
                shared[slot] = ItemStack(Material.GOLDEN_APPLE)
                Bukkit.broadcast(Component.text("$playerName unlocked ", NamedTextColor.GOLD).append(Component.translatable(material.translationKey())))
                Bukkit.getOnlinePlayers().forEach { it.playSound(it.location, Sound.ENTITY_PLAYER_LEVELUP, 1f, 1f) }
            }
            Bukkit.getOnlinePlayers().filter(::eligible).forEach(::apply)
            if (pending.isNotEmpty()) saveInventory()
        } finally { synchronizing = false }
    }

    private fun syncNextTick() {
        if (syncQueued) return
        syncQueued = true
        Bukkit.getScheduler().runTask(this, Runnable {
            syncQueued = false
            synchronize() // No captured player/old snapshot: safe after death, reset and reconnect.
        })
    }

    /**
     * Read pending edits before a vanilla transaction, but NEVER write inventory slots
     * inside a click/use event. A stale transaction is cancelled and refreshed next tick.
     * This prevents two players extracting/using the last shared item before propagation.
     */
    private fun ready(player: Player, slots: Iterable<Int> = 0 until TOTAL_SLOTS): Boolean {
        if (!eligible(player)) return false
        captureOnly()
        syncNextTick()
        return slots.all { InventorySync.clean(player.inventory.getItem(it)) == shared[it] }
    }

    private fun handSlot(player: Player, hand: EquipmentSlot?): Int =
        if (hand == EquipmentSlot.OFF_HAND) 40 else player.inventory.heldItemSlot

    @EventHandler fun onJoin(event: PlayerJoinEvent) {
        // New inventories have no baseline and are never imported into the party.
        healthBaselines.remove(event.player.uniqueId)
        hungerBaselines.remove(event.player.uniqueId)
        synchronize()
        dead.remove(event.player.uniqueId)
        apply(event.player)
    }

    @EventHandler fun onRespawn(event: PlayerRespawnEvent) {
        val player = event.player
        state.forget(player.uniqueId)
        Bukkit.getScheduler().runTask(this, Runnable {
            if (player.isOnline) { dead.remove(player.uniqueId); synchronize(); apply(player) }
        })
    }

    @EventHandler fun onQuit(event: PlayerQuitEvent) {
        captureOnly(include = event.player.takeUnless { it.uniqueId in dead })
        synchronize()
        state.forget(event.player.uniqueId)
        healthBaselines.remove(event.player.uniqueId)
        hungerBaselines.remove(event.player.uniqueId)
        dead.remove(event.player.uniqueId)
        saveInventory()
    }

    @EventHandler fun onWorldSave(event: WorldSaveEvent) { synchronize(); saveInventory() }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGHEST)
    fun guardBreak(event: BlockBreakEvent) {
        if (!ready(event.player, listOf(event.player.inventory.heldItemSlot))) event.isCancelled = true
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    fun onBlockBreak(event: BlockBreakEvent) {
        if (releaseSlots[event.block.type]?.let(::locked) == true) discoveries.putIfAbsent(event.block.type, event.player.name)
        syncNextTick()
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGHEST)
    fun onPlace(event: BlockPlaceEvent) {
        val slot = handSlot(event.player, event.hand)
        if (locked(slot) || !ready(event.player, listOf(slot))) event.isCancelled = true
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGHEST)
    fun onConsume(event: PlayerItemConsumeEvent) {
        val slot = handSlot(event.player, event.hand)
        if (locked(slot) || !ready(event.player, listOf(slot))) event.isCancelled = true
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGHEST)
    fun onDamage(event: PlayerItemDamageEvent) {
        if (!ready(event.player)) event.isCancelled = true
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGHEST)
    fun onMend(event: PlayerItemMendEvent) {
        if (!ready(event.player)) event.isCancelled = true
    }

    @EventHandler fun onBreakItem(event: PlayerItemBreakEvent) { syncNextTick() }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGHEST)
    fun onInventoryClick(event: InventoryClickEvent) {
        val player = event.whoClicked as? Player ?: return
        val invalid = isBarrier(event.currentItem) || isBarrier(event.cursor) ||
            (event.click == ClickType.SWAP_OFFHAND && locked(40)) ||
            (event.clickedInventory == player.inventory && locked(event.slot)) ||
            (event.hotbarButton in 0..8 && locked(event.hotbarButton))
        if (invalid || !ready(player)) { event.isCancelled = true; syncNextTick() }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGHEST)
    fun onInventoryDrag(event: InventoryDragEvent) {
        val player = event.whoClicked as? Player ?: return
        val invalid = isBarrier(event.oldCursor) || event.rawSlots.any {
            event.view.getInventory(it) == player.inventory && locked(event.view.convertSlot(it))
        }
        if (invalid || !ready(player)) { event.isCancelled = true; syncNextTick() }
    }

    @EventHandler fun onClose(event: InventoryCloseEvent) { syncNextTick() }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGHEST)
    fun onPickup(event: EntityPickupItemEvent) {
        val player = event.entity as? Player ?: return
        if (isBarrier(event.item.itemStack) || !ready(player)) event.isCancelled = true
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGHEST)
    fun onDrop(event: PlayerDropItemEvent) {
        if (isBarrier(event.itemDrop.itemStack)) { event.isCancelled = true; syncNextTick(); return }
        // Q removes the stack BEFORE this event; cancelled drops are restored by vanilla.
        val player = event.player
        val previous = state.baseline(player.uniqueId)
        captureOnly(exclude = player.uniqueId)
        val current = snapshot(player)
        val dropped = event.itemDrop.itemStack
        if (previous != null) {
            for (slot in 0 until TOTAL_SLOTS) {
                val before = previous[slot] ?: continue
                val after = current[slot]
                if (before.isSimilar(dropped) && (after == null || before.isSimilar(after)) &&
                    before.amount - (after?.amount ?: 0) == dropped.amount && before != shared[slot]) {
                    event.isCancelled = true
                    break
                }
            }
        }
        syncNextTick()
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onInteract(event: PlayerInteractEvent) {
        val slot = handSlot(event.player, event.hand)
        if (isBarrier(event.item) || !ready(event.player, listOf(slot))) {
            event.setUseItemInHand(org.bukkit.event.Event.Result.DENY)
            event.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY)
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGHEST)
    fun onInteractEntity(event: PlayerInteractEntityEvent) {
        val slot = handSlot(event.player, event.hand)
        if (locked(slot) || !ready(event.player, listOf(slot))) event.isCancelled = true
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGHEST)
    fun onAttack(event: EntityDamageByEntityEvent) {
        val player = event.damager as? Player ?: return
        if (!ready(player, listOf(player.inventory.heldItemSlot))) event.isCancelled = true
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGHEST)
    fun onShoot(event: EntityShootBowEvent) {
        val player = event.entity as? Player ?: return
        if (!eligible(player)) { event.isCancelled = true; return }
        // Paper draws ammunition (or clears charged crossbow projectiles) BEFORE
        // EntityShootBowEvent. A normal pre-operation ready() check is too late.
        captureOnly(exclude = player.uniqueId)
        val before = InventorySync.copy(shared)
        val observed = snapshot(player)
        val conflicts = state.capture(mapOf(player.uniqueId to observed))
        preserveOverflow()
        val hand = handSlot(player, event.hand)
        if (conflicts > 0 || observed[hand] != shared[hand]) {
            event.isCancelled = true
            // Paper does not refund drawn arrows on cancellation. Refund ONLY a
            // debit actually accepted by the shared state, never a rejected stale one.
            val ammo = event.consumable
            if (ammo != null) {
                for (slot in 0 until TOTAL_SLOTS) {
                    val original = before[slot] ?: continue
                    val current = shared[slot]
                    if (original.isSimilar(ammo) && (current == null || original.isSimilar(current)) &&
                        original.amount - (current?.amount ?: 0) >= ammo.amount) {
                        val remaining = state.insert(ammo)
                        if (remaining != null) player.world.dropItemNaturally(player.location, remaining)
                        break
                    }
                }
            }
        }
        syncNextTick()
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGHEST)
    fun onSwap(event: PlayerSwapHandItemsEvent) {
        if (locked(40) || locked(event.player.inventory.heldItemSlot) ||
            isBarrier(event.mainHandItem) || isBarrier(event.offHandItem) || !ready(event.player)) {
            event.isCancelled = true
            syncNextTick()
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGHEST)
    fun onItemSpawn(event: ItemSpawnEvent) { if (isBarrier(event.entity.itemStack)) event.isCancelled = true }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onSlotChanged(event: PlayerInventorySlotChangeEvent) {
        // Only a signal: getSlot() conversion depends on the open container on some Paper versions.
        if (!synchronizing) syncNextTick()
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGHEST)
    fun onDeath(event: PlayerDeathEvent) {
        val extraDrops = event.drops.map { it.clone() }.toMutableList()
        // Preserve drops added by other plugins, subtracting vanilla copies of the
        // dying player's inventory (we replace those with one canonical party copy).
        val owned = snapshot(event.entity).filterNotNull().toMutableList()
        InventorySync.clean(event.entity.itemOnCursor)?.let(owned::add)
        val crafting = event.entity.openInventory.topInventory
        if (crafting.type == InventoryType.CRAFTING || crafting.type == InventoryType.WORKBENCH) {
            for (slot in 1 until crafting.size) InventorySync.clean(crafting.getItem(slot))?.let(owned::add)
        }
        for (item in owned) {
            var remaining = item.amount
            val iterator = extraDrops.iterator()
            while (iterator.hasNext() && remaining > 0) {
                val drop = iterator.next()
                if (!drop.isSimilar(item)) continue
                val count = minOf(remaining, drop.amount)
                remaining -= count
                if (count == drop.amount) iterator.remove() else drop.amount -= count
            }
        }
        captureOnly(include = event.entity)
        // Shared inventory drops once for the party; keepInventory remains true only to
        // stop vanilla from also clearing/duplicating the individual player's inventory.
        val drops = extraDrops.filterNot(::isBarrier).toMutableList()
        for (slot in 0 until TOTAL_SLOTS) {
            if (unlocked[slot]) shared[slot]?.takeUnless(::isBarrier)?.let { drops.add(it.clone()) }
            if (unlocked[slot]) shared[slot] = null
        }
        // Cursors and personal crafting grids own items removed from shared slots. Drain
        // them once as part of party death so a later close cannot resurrect those items.
        for (player in Bukkit.getOnlinePlayers()) drainTransient(player, drops)
        event.drops.clear()
        event.drops.addAll(drops.filterNot { it.containsEnchantment(Enchantment.VANISHING_CURSE) })
        event.keepInventory = true
        event.itemsToKeep.clear()
        dead.add(event.entity.uniqueId)
        for (player in Bukkit.getOnlinePlayers()) {
            apply(player) // Immediately invalidate survivors AND the corpse's old snapshot.
        }
        state.forget(event.entity.uniqueId)
        saveInventory()
    }

    private fun drainTransient(player: Player, into: MutableList<ItemStack>?) {
        InventorySync.clean(player.itemOnCursor)?.takeUnless(::isBarrier)?.let { into?.add(it) }
        player.setItemOnCursor(null)
        val top = player.openInventory.topInventory
        if (top.type == InventoryType.CRAFTING || top.type == InventoryType.WORKBENCH) {
            // Slot 0 is a recipe preview, not a separately owned stack.
            for (slot in 1 until top.size) {
                InventorySync.clean(top.getItem(slot))?.takeUnless(::isBarrier)?.let { into?.add(it) }
                top.setItem(slot, null)
            }
            top.setItem(0, null)
        }
    }

    private fun requestedState(current: Boolean, args: Array<out String>): Boolean? = when (args.firstOrNull()?.lowercase()) {
        null, "toggle" -> !current
        "on", "true", "enable", "enabled" -> true
        "off", "false", "disable", "disabled" -> false
        else -> null
    }

    private fun sendToggleUsage(sender: CommandSender, label: String) {
        sender.sendMessage(Component.text("Usage: /$label [on|off|toggle]", NamedTextColor.YELLOW))
    }

    private fun setHealthSync(sender: CommandSender, args: Array<out String>): Boolean {
        val next = requestedState(healthSyncEnabled, args)
        if (next == null) { sendToggleUsage(sender, "invcaptive-health"); return true }
        healthSyncEnabled = next
        clearHealthState()
        saveSyncSettings()
        if (next) synchronize()
        sender.sendMessage(Component.text("Health synchronization ${if (next) "enabled" else "disabled"}.", NamedTextColor.GREEN))
        return true
    }

    private fun setHungerSync(sender: CommandSender, args: Array<out String>): Boolean {
        val next = requestedState(hungerSyncEnabled, args)
        if (next == null) { sendToggleUsage(sender, "invcaptive-hunger"); return true }
        hungerSyncEnabled = next
        clearHungerState()
        saveSyncSettings()
        if (next) synchronize()
        sender.sendMessage(Component.text("Hunger synchronization ${if (next) "enabled" else "disabled"}.", NamedTextColor.GREEN))
        return true
    }

    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        when {
            command.name.equals("invcaptive-health", true) -> return setHealthSync(sender, args)
            command.name.equals("invcaptive-hunger", true) -> return setHungerSync(sender, args)
            !command.name.equals("invcaptive", true) -> return false
        }
        resetState()
        Bukkit.getOnlinePlayers().forEach { drainTransient(it, null); apply(it) }
        saveInventory()
        sender.sendMessage(Component.text("Inventory locks reset.", NamedTextColor.GREEN))
        return true
    }
}
