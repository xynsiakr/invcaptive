package xyz.xynsia.invcaptive

import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.damage.DamageSource
import org.bukkit.damage.DamageType
import org.bukkit.enchantments.Enchantment
import org.bukkit.event.Event
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.inventory.*
import org.bukkit.event.player.*
import org.bukkit.event.world.WorldSaveEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.Damageable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import java.io.File
import kotlin.test.*

/** Event tests simulate the vanilla mutation after accepted callbacks; not a real client/server test. */
class InvCaptivePluginTest {
    private lateinit var server: ServerMock
    private lateinit var plugin: InvCaptivePlugin
    private lateinit var state: InventorySync
    private lateinit var a: PlayerMock
    private lateinit var b: PlayerMock

    @BeforeEach fun setup() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(InvCaptivePlugin::class.java)
        state = InvCaptivePlugin::class.java.getDeclaredField("state").apply { isAccessible = true }.get(plugin) as InventorySync
        a = server.addPlayer("Alice"); b = server.addPlayer("Bob")
        // The default SimpleInventoryViewMock has no top inventory/slot conversion.
        for (player in listOf(a, b)) player.openInventory(
            org.mockbukkit.mockbukkit.inventory.PlayerInventoryViewMock(player,
                org.mockbukkit.mockbukkit.inventory.InventoryMock(player, InventoryType.CRAFTING)))
    }
    @AfterEach fun teardown() { MockBukkit.unmock() }
    private fun fire(event: Event) { server.pluginManager.callEvent(event) }
    private fun tick() { server.scheduler.performTicks(2) }
    private fun seed(vararg entries: Pair<Int, ItemStack>) {
        state.unlocked.fill(true); state.items.fill(null)
        entries.forEach { (slot, item) -> state.items[slot] = item.clone() }
        tick()
    }
    private fun assertShared(slot: Int, material: Material?, amount: Int = 1) {
        for (player in listOf(a, b)) {
            val item = InventorySync.clean(player.inventory.getItem(slot))
            if (material == null) assertNull(item, "slot $slot on {player.name}".replace("\u0000", ""))
            else { assertEquals(material, item?.type); assertEquals(amount, item?.amount) }
        }
    }
    private fun consume(player: PlayerMock, slot: Int = 0): PlayerItemConsumeEvent {
        val item = player.inventory.getItem(slot)!!.clone()
        val event = PlayerItemConsumeEvent(player, item, if (slot == 40) EquipmentSlot.OFF_HAND else EquipmentSlot.HAND)
        fire(event)
        if (!event.isCancelled) player.inventory.setItem(slot, if (item.amount == 1) null else item.also { it.amount-- })
        return event
    }
    private fun click(player: PlayerMock, raw: Int = 36, click: ClickType = ClickType.LEFT, hotbar: Int = -1): InventoryClickEvent {
        val event = InventoryClickEvent(player.openInventory, InventoryType.SlotType.QUICKBAR, raw, click, InventoryAction.PICKUP_ALL, hotbar)
        fire(event); return event
    }
    private fun death(player: PlayerMock): PlayerDeathEvent {
        val event = PlayerDeathEvent(player, DamageSource.builder(DamageType.GENERIC).build(), mutableListOf(), 0, Component.empty(), true)
        fire(event); return event
    }

    @Test fun newGameHasOneUnlockedSlotAndTaggedLocks() {
        assertShared(0, null)
        assertShared(1, Material.BARRIER)
        assertEquals(1, state.unlocked.count { it })
        assertTrue(a.inventory.getItem(1)!!.itemMeta.persistentDataContainer.keys.isNotEmpty())
    }
    @Test fun foodConsumptionPropagates() {
        seed(0 to ItemStack(Material.BREAD, 5))
        assertFalse(consume(a).isCancelled); tick(); assertShared(0, Material.BREAD, 4)
    }
    @Test fun lastOffhandFoodPropagates() {
        seed(40 to ItemStack(Material.BREAD))
        assertFalse(consume(b, 40).isCancelled); tick(); assertShared(40, null)
    }
    @Test fun lastFoodCannotBeConsumedTwiceBeforeTick() {
        seed(0 to ItemStack(Material.BREAD))
        assertFalse(consume(a).isCancelled)
        assertTrue(consume(b).isCancelled)
        tick(); assertShared(0, null)
    }
    @Test fun cancelledConsumptionDoesNotChangeState() {
        seed(0 to ItemStack(Material.BREAD, 2))
        val event = PlayerItemConsumeEvent(a, a.inventory.getItem(0)!!, EquipmentSlot.HAND)
        event.isCancelled = true; fire(event); tick(); assertShared(0, Material.BREAD, 2)
    }
    @Test fun milkReplacementContainerPropagates() {
        seed(0 to ItemStack(Material.MILK_BUCKET))
        val event = PlayerItemConsumeEvent(a, a.inventory.getItem(0)!!, EquipmentSlot.HAND)
        fire(event); assertFalse(event.isCancelled)
        a.inventory.setItem(0, ItemStack(Material.BUCKET)); tick(); assertShared(0, Material.BUCKET)
    }
    @Test fun placedBlockCountPropagates() {
        seed(0 to ItemStack(Material.STONE, 8))
        val block = a.world.getBlockAt(0, 80, 0)
        val event = BlockPlaceEvent(block, block.state, block, a.inventory.getItem(0)!!, a, true, EquipmentSlot.HAND)
        fire(event); assertFalse(event.isCancelled)
        a.inventory.setItem(0, ItemStack(Material.STONE, 7)); tick(); assertShared(0, Material.STONE, 7)
    }
    @Test fun lastBlockCannotBePlacedTwice() {
        seed(0 to ItemStack(Material.STONE))
        val block = a.world.getBlockAt(0, 80, 0)
        val first = BlockPlaceEvent(block, block.state, block, a.inventory.getItem(0)!!, a, true, EquipmentSlot.HAND)
        fire(first); assertFalse(first.isCancelled); a.inventory.setItem(0, null)
        val second = BlockPlaceEvent(block, block.state, block, b.inventory.getItem(0)!!, b, true, EquipmentSlot.HAND)
        fire(second); assertTrue(second.isCancelled); tick(); assertShared(0, null)
    }
    @Test fun damageAndArmorWearAreDetectedWithoutInventoryClicks() {
        seed(0 to ItemStack(Material.DIAMOND_PICKAXE), 36 to ItemStack(Material.DIAMOND_BOOTS))
        val event = PlayerItemDamageEvent(a, a.inventory.getItem(0)!!, 1)
        fire(event); assertFalse(event.isCancelled)
        for (slot in listOf(0, 36)) {
            val item = a.inventory.getItem(slot)!!.clone()
            item.itemMeta = (item.itemMeta as Damageable).apply { damage = 7 }
            a.inventory.setItem(slot, item)
        }
        tick()
        for (slot in listOf(0, 36)) assertEquals(7, (b.inventory.getItem(slot)!!.itemMeta as Damageable).damage)
    }
    @Test fun brokenToolDisappearsForEveryone() {
        seed(0 to ItemStack(Material.WOODEN_PICKAXE))
        fire(PlayerItemBreakEvent(a, a.inventory.getItem(0)!!))
        a.inventory.setItem(0, null); tick(); assertShared(0, null)
    }
    @Test fun twoDifferentSlotEditsInOneTickSurvive() {
        seed(0 to ItemStack(Material.STONE, 5), 1 to ItemStack(Material.BREAD, 5))
        a.inventory.setItem(0, ItemStack(Material.STONE, 4)); b.inventory.setItem(1, ItemStack(Material.BREAD, 4))
        tick(); assertShared(0, Material.STONE, 4); assertShared(1, Material.BREAD, 4)
    }
    @Test fun staleClickCannotExtractItemTwice() {
        seed(0 to ItemStack(Material.DIAMOND))
        assertFalse(click(a).isCancelled)
        a.inventory.setItem(0, null); a.setItemOnCursor(ItemStack(Material.DIAMOND))
        assertTrue(click(b).isCancelled)
        tick(); assertShared(0, null)
        assertEquals(Material.DIAMOND, a.itemOnCursor.type)
        assertTrue(b.itemOnCursor.type.isAir)
    }
    @Test fun lockedSlotClickAndNumberKeyAreCancelled() {
        assertTrue(click(a, 37).isCancelled)
        assertTrue(click(a, 36, ClickType.NUMBER_KEY, 1).isCancelled)
        tick(); assertShared(1, Material.BARRIER)
    }
    @Test fun lockedOffhandSwapIsCancelledWithoutErasingPendingChanges() {
        a.inventory.setItem(0, ItemStack(Material.BREAD, 2))
        val event = PlayerSwapHandItemsEvent(a, a.inventory.itemInOffHand, a.inventory.itemInMainHand)
        fire(event); assertTrue(event.isCancelled)
        tick(); assertShared(0, Material.BREAD, 2); assertShared(40, Material.BARRIER)
    }
    @Test fun lockedDragIsCancelled() {
        a.setItemOnCursor(ItemStack(Material.STONE))
        val event = InventoryDragEvent(a.openInventory, null, ItemStack(Material.STONE), false, mapOf(37 to ItemStack(Material.STONE)))
        fire(event); assertTrue(event.isCancelled); tick(); assertShared(1, Material.BARRIER)
    }
    @Test fun ordinaryBarrierIsNotAPluginLock() {
        seed(0 to ItemStack(Material.BARRIER))
        assertFalse(click(a).isCancelled)
    }
    @Test fun staleQDropIsCancelled() {
        seed(0 to ItemStack(Material.STONE))
        a.inventory.setItem(0, null)
        val firstDrop = a.world.dropItem(a.location, ItemStack(Material.STONE))
        val first = PlayerDropItemEvent(a, firstDrop); fire(first); assertFalse(first.isCancelled)
        b.inventory.setItem(0, null)
        val secondDrop = b.world.dropItem(b.location, ItemStack(Material.STONE))
        val second = PlayerDropItemEvent(b, secondDrop); fire(second); assertTrue(second.isCancelled)
        // Vanilla cancellation removes the spawned entity and restores the dropper's stack.
        secondDrop.remove(); b.inventory.setItem(0, ItemStack(Material.STONE))
        tick(); assertShared(0, null)
    }
    @Test fun deathInvalidatesQueuedCaptureAndDropsOnlyOneCopy() {
        seed(0 to ItemStack(Material.DIAMOND, 3))
        fire(InventoryCloseEvent(b.openInventory))
        val first = death(a)
        assertEquals(3, first.drops.filter { it.type == Material.DIAMOND }.sumOf { it.amount })
        assertShared(0, null)
        val second = death(b)
        assertTrue(second.drops.isEmpty())
        tick(); assertShared(0, null)
    }
    @Test fun cancelledDeathDoesNotClearSharedInventory() {
        seed(0 to ItemStack(Material.DIAMOND, 3))
        val event = PlayerDeathEvent(a, DamageSource.builder(DamageType.GENERIC).build(), mutableListOf(), 0, Component.empty(), true)
        event.isCancelled = true; fire(event); tick(); assertShared(0, Material.DIAMOND, 3)
    }
    @Test fun deathDrainsCursorWithoutDuplication() {
        seed(0 to ItemStack(Material.DIAMOND))
        assertFalse(click(b).isCancelled)
        b.inventory.setItem(0, null); b.setItemOnCursor(ItemStack(Material.DIAMOND))
        val event = death(a)
        assertEquals(1, event.drops.filter { it.type == Material.DIAMOND }.sumOf { it.amount })
        assertTrue(b.itemOnCursor.type.isAir); tick(); assertShared(0, null)
    }
    @Test fun curseOfVanishingIsRespected() {
        val tool = ItemStack(Material.DIAMOND_PICKAXE).also { it.addUnsafeEnchantment(Enchantment.VANISHING_CURSE, 1) }
        seed(0 to tool); assertTrue(death(a).drops.isEmpty())
    }
    @Test fun reconnectDoesNotImportStaleInventory() {
        seed(0 to ItemStack(Material.STONE, 3))
        assertTrue(b.disconnect())
        a.inventory.setItem(0, ItemStack(Material.STONE, 2)); tick()
        b.inventory.setItem(0, ItemStack(Material.DIAMOND, 64))
        assertTrue(b.reconnect()); tick(); assertShared(0, Material.STONE, 2)
    }
    @Test fun saveFlushesPendingChangesAndRoundTripsMetadata() {
        seed(0 to ItemStack(Material.DIAMOND_PICKAXE))
        val tool = a.inventory.getItem(0)!!.clone()
        tool.itemMeta = (tool.itemMeta as Damageable).apply { damage = 31 }
        a.inventory.setItem(0, tool)
        fire(WorldSaveEvent(a.world))
        val yaml = YamlConfiguration.loadConfiguration(File(plugin.dataFolder, "inventory.yml"))
        val saved = yaml.getList("slots")!![0] as ItemStack
        assertEquals(31, (saved.itemMeta as Damageable).damage)
        state.items[0] = null
        InvCaptivePlugin::class.java.getDeclaredMethod("loadInventory").apply { isAccessible = true }.invoke(plugin)
        assertEquals(tool, state.items[0])
    }
    @Test fun resetCannotBeUndoneByQueuedSyncOrCursor() {
        seed(0 to ItemStack(Material.DIAMOND))
        a.setItemOnCursor(ItemStack(Material.BREAD))
        fire(InventoryCloseEvent(b.openInventory))
        plugin.onCommand(server.consoleSender, plugin.getCommand("invcaptive")!!, "invcaptive", emptyArray())
        tick(); assertShared(0, null); assertShared(1, Material.BARRIER)
        assertTrue(a.itemOnCursor.type.isAir)
    }
    @Test fun unlockWaitsUntilPendingConsumptionIsCaptured() {
        @Suppress("UNCHECKED_CAST")
        val mapping = InvCaptivePlugin::class.java.getDeclaredField("releaseSlots").apply { isAccessible = true }.get(plugin) as Map<Material, Int>
        val (material, slot) = mapping.entries.first { it.value != 0 }
        a.inventory.setItem(0, ItemStack(Material.BREAD, 3)); tick()
        val block = a.world.getBlockAt(0, 80, 0); block.type = material
        val event = BlockBreakEvent(block, a); fire(event); assertFalse(event.isCancelled)
        b.inventory.setItem(0, ItemStack(Material.BREAD, 2))
        tick(); assertShared(0, Material.BREAD, 2); assertShared(slot, Material.GOLDEN_APPLE)
        fire(BlockBreakEvent(block, a)); tick(); assertShared(slot, Material.GOLDEN_APPLE)
    }

    @Test fun simultaneousDifferentCraftingReturnsAreNotDeleted() {
        fire(InventoryCloseEvent(a.openInventory)); fire(InventoryCloseEvent(b.openInventory))
        a.inventory.setItem(0, ItemStack(Material.STONE)); b.inventory.setItem(0, ItemStack(Material.DIAMOND))
        tick()
        val total = listOfNotNull(state.items[0]) + a.world.getEntitiesByClass(org.bukkit.entity.Item::class.java).map { it.itemStack }
        assertEquals(1, total.filter { it.type == Material.STONE }.sumOf { it.amount })
        assertEquals(1, total.filter { it.type == Material.DIAMOND }.sumOf { it.amount })
        assertEquals(a.inventory.getItem(0), b.inventory.getItem(0))
    }
    @Test fun simultaneousFullStackReturnsPreserveOverflow() {
        fire(InventoryCloseEvent(a.openInventory)); fire(InventoryCloseEvent(b.openInventory))
        a.inventory.setItem(0, ItemStack(Material.STONE, 64)); b.inventory.setItem(0, ItemStack(Material.STONE, 64))
        tick(); assertShared(0, Material.STONE, 64)
        assertEquals(64, a.world.getEntitiesByClass(org.bukkit.entity.Item::class.java).sumOf { it.itemStack.amount })
    }
    @Test fun returnedItemsUseAnotherUnlockedSlotBeforeDropping() {
        seed()
        a.inventory.setItem(0, ItemStack(Material.STONE)); b.inventory.setItem(0, ItemStack(Material.DIAMOND))
        tick(); assertShared(0, Material.STONE); assertShared(1, Material.DIAMOND)
        assertTrue(a.world.getEntitiesByClass(org.bukkit.entity.Item::class.java).isEmpty())
    }
    private fun shoot(player: PlayerMock): org.bukkit.event.entity.EntityShootBowEvent {
        val arrow = player.world.spawnEntity(player.location, org.bukkit.entity.EntityType.ARROW)
        val event = org.bukkit.event.entity.EntityShootBowEvent(player, player.inventory.getItem(0), ItemStack(Material.ARROW), arrow, EquipmentSlot.HAND, 1f, true)
        fire(event); return event
    }
    @Test fun bowCannotFireAlreadyDroppedLastArrow() {
        seed(0 to ItemStack(Material.BOW), 1 to ItemStack(Material.ARROW))
        a.inventory.setItem(1, null) // A has already dropped the last shared arrow.
        b.inventory.setItem(1, null) // Paper draws B's stale arrow before the shoot callback.
        assertTrue(shoot(b).isCancelled)
        tick(); assertShared(1, null)
    }
    @Test fun acceptedBowShotConsumesExactlyOneArrow() {
        seed(0 to ItemStack(Material.BOW), 1 to ItemStack(Material.ARROW, 2))
        b.inventory.setItem(1, ItemStack(Material.ARROW))
        assertFalse(shoot(b).isCancelled)
        tick(); assertShared(1, Material.ARROW)
    }
    @Test fun rejectedStaleBowRefundsOnlyAcceptedAmmoDebit() {
        seed(0 to ItemStack(Material.BOW), 1 to ItemStack(Material.ARROW, 2))
        a.inventory.setItem(0, null) // Other player moved/dropped the shared bow.
        b.inventory.setItem(1, ItemStack(Material.ARROW))
        assertTrue(shoot(b).isCancelled)
        tick(); assertShared(0, null); assertShared(1, Material.ARROW, 2)
    }
    @Test fun vanillaDeathCopiesAndExtraPluginDropsAreNotDuplicatedOrLost() {
        seed(0 to ItemStack(Material.DIAMOND, 3))
        val event = PlayerDeathEvent(a, DamageSource.builder(DamageType.GENERIC).build(), mutableListOf(ItemStack(Material.DIAMOND, 3), ItemStack(Material.EMERALD, 2)), 0, Component.empty(), true)
        fire(event)
        assertEquals(3, event.drops.filter { it.type == Material.DIAMOND }.sumOf { it.amount })
        assertEquals(2, event.drops.filter { it.type == Material.EMERALD }.sumOf { it.amount })
        tick(); assertShared(0, null)
    }

    @Test fun releaseMappingNeverContainsLegacyMaterials() {
        @Suppress("UNCHECKED_CAST")
        val mapping = InvCaptivePlugin::class.java.getDeclaredField("releaseSlots").apply { isAccessible = true }.get(plugin) as Map<Material, Int>
        assertEquals(41, mapping.size)
        assertEquals((0..40).toSet(), mapping.values.toSet())
        assertTrue(mapping.keys.none { it.isLegacy })
    }
    @Test fun savedModernMappingSurvivesRebuildAndMissingSlotsAreFilled() {
        val saved = YamlConfiguration.loadConfiguration(File(plugin.dataFolder, "config.yml"))
        val mapping = YamlConfiguration()
        mapping["seed"] = saved.getLong("seed")
        mapping["slots"] = listOf(mapOf("slot" to 5, "material" to "STONE"), mapOf("slot" to 8, "material" to "DIRT"))
        mapping.save(File(plugin.dataFolder, "mapping.json"))
        InvCaptivePlugin::class.java.getDeclaredMethod("buildReleaseMap").apply { isAccessible = true }.invoke(plugin)
        @Suppress("UNCHECKED_CAST")
        val result = InvCaptivePlugin::class.java.getDeclaredField("releaseSlots").apply { isAccessible = true }.get(plugin) as Map<Material, Int>
        assertEquals(5, result[Material.STONE]); assertEquals(8, result[Material.DIRT])
        assertEquals(41, result.size); assertEquals(41, result.values.toSet().size)
    }
}
