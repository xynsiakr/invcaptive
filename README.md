# InvCaptive

Kotlin-based shared captive inventory plugin for **Paper 26.3 / Java 25**.

This project is a modified Kotlin port/fork of [monun/inv-captive](https://github.com/monun/inv-captive), licensed under GPL-3.0. Original authorship and license notices are preserved in `LICENSE.md`. This fork targets Paper 26.3.

## 1.1.5 — inventory synchronization repair

- Authoritative 41-slot state: storage/hotbar, four armor slots and offhand. Each player has a cloned last-delivered baseline; all snapshots are collected before any replica is updated.
- Every-tick fallback plus coalesced event notifications covers eating, placement, tool/armor wear, item breakage, repairs, pickups, drops, crafting and container transfers. Only changed slots are written; an unchanged active hand is not continually replaced.
- Count and durability deltas combine instead of overwriting entire inventories. Pre-action guards cancel stale conflicting actions before vanilla commits them; a rejected action refreshes on the next tick and can be retried. Q-drops and bow shots have separate handling because their items may already be removed when the event fires.
- Concurrent crafting/container returns are redistributed into unlocked storage slots. If storage is full, the remainder drops at the returning player's location instead of disappearing.
- Death immediately clears the shared replicas and drops one party inventory, preventing delayed callbacks or a second death from duplicating it. Cursors and personal crafting inputs are drained once too. Curse of Vanishing and additional unrelated event drops are preserved appropriately; cancelled deaths are ignored.
- Joining/respawning players cannot import stale inventories. Reset and queued callbacks cannot restore old items.
- Lock barriers carry a plugin-specific marker; ordinary barrier items are not treated as locks. Old tooltip-hidden placeholders are migrated when loading.
- State saves atomically where supported, every 100 ticks and at lifecycle/save events. Invalid YAML fails loading rather than silently replacing saved progress.
- Kotlin 2.3.20 and JVM target 25 match the Paper API's Java requirement.

## Captive rules and sharing scope

The existing seeded mapping is retained: 41 block materials are selected and mapped to the 41 inventory slots; slot 0 starts unlocked. Breaking a mapped material unlocks its slot once and places an ordinary golden apple there. Discoveries are applied after pending inventory edits are reconciled. Inspect `plugins/InvCaptive/mapping.json` for the selected materials. Existing saved modern-material mappings are reused, so enum changes do not reshuffle saved progress. Legacy material aliases are normalized where possible and otherwise replaced in their existing slots; new mappings exclude legacy constants. Unlock flags and saved items remain attached to their existing slots. The original seeded block-discovery progression (rather than unlocking on every arbitrary new block type) remains in place.

The 41 inventory slots are shared across online players/worlds. Selected hotbar position, health, hunger, XP, ender chests and world containers are not shared. Cursors and crafting grids temporarily own the items removed from the shared inventory; they are not mirrored as extra inventories. Any party death drops the shared inventory, including those transient items. The original plugin's party-death policy is retained, independent of the world's keepInventory setting.

Persistent files:

- `plugins/InvCaptive/config.yml`: seed
- `plugins/InvCaptive/inventory.yml`: unlock flags and serialized item stacks
- `plugins/InvCaptive/mapping.json`: seeded block/slot mapping

## 설치 / 업데이트

1. 서버를 완전히 종료하고 기존 플러그인 JAR와 `plugins/InvCaptive` 폴더를 백업합니다.
2. 기존 InvCaptive JAR를 서버의 `plugins` 폴더 밖으로 옮기고 `InvCaptive-1.1.5-kotlin.jar`를 넣습니다. 두 버전을 동시에 두지 마세요.
3. 기존 `config.yml`, `inventory.yml`은 유지합니다. Paper 26.3 / Java 25로 서버를 시작합니다. `/reload` 대신 완전 재시작을 사용하세요.
4. 아래 체크리스트를 테스트 월드에서 두 명으로 확인한 뒤 운영 서버에 적용합니다.

**주의:** OP 명령 `/invcaptive`는 슬롯 잠금과 공유 아이템, 커서/개인 제작 재료를 초기화하는 기존 리셋 명령입니다. 업데이트를 위해 실행하는 명령이 아닙니다.

## Build and automated tests

Windows: `gradlew.bat clean build --no-daemon`

Linux/macOS: `./gradlew clean build --no-daemon`

Output: `build/libs/InvCaptive-1.1.5-kotlin.jar`

Tests use MockBukkit 4.134.1 with the same Paper 26.3 API as production. They cover the reconciliation engine and plugin event/lifecycle behavior. Event tests explicitly simulate vanilla mutations after callbacks (or before callbacks for drops/bows); they do **not** run the Minecraft server or networked clients. See `build/reports/tests/test/index.html` after building.

## Two-client acceptance checklist (not yet executed)

Run on a backed-up test world with the actual server's plugins. Check item type, count, damage, enchantments/custom components on both players after each action:

- [ ] Eat from each hand, including the last item; drink milk/potions and eat stew with replacement containers.
- [ ] Place blocks with each hand, rapidly place simultaneously, and attempt two uses of the last shared block. A stale competing action must cancel without placing a free block.
- [ ] Mine/attack/use tools, damage armor while a chest is open, break the last durability, and repair with Mending/anvils.
- [ ] Simultaneous edits to different slots and the same stack; pickup, Q/Ctrl-Q, cursor transfer, shift-click, number keys, drag, double-click and offhand swaps.
- [ ] Both players close crafting/container screens with items returning to the same slot; include full inventory and different materials. Count inventory plus world drops to verify conservation.
- [ ] Bow, Infinity, crossbow/Multishot, throwable items and elytra rockets; include one player removing the shared ammunition/weapon while the other uses it.
- [ ] Locked-slot interactions in survival and creative; unlock a mapped block while another player consumes an item. Cancelled block breaks must not unlock slots.
- [ ] Death with pending edits, two deaths in one tick, cancelled death, Curse of Vanishing, cursor/crafting inputs and other plugins' extra drops.
- [ ] Quit/rejoin, respawn, world save, full server restart and an intentional reset on disposable test data.

## Compatibility limits

A perfect guarantee requires the real two-client checks above. Plugins that directly overwrite inventories outside normal events may produce non-mergeable concurrent replacements; these are rejected with a warning rather than silently resurrecting stale items. Completed insertions are preserved, but arbitrary external replacements cannot generally be made transactional by snapshot comparison. Validate inventory-management/death/creative plugins together before production deployment. One-tick propagation depends on server TPS, and simultaneous stale actions may need a retry.
