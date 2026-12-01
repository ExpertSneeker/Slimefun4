package io.github.thebusybiscuit.slimefun4.implementation.items.multiblocks;

import io.github.bakedlibs.dough.protection.Interaction;
import io.github.thebusybiscuit.slimefun4.api.events.MultiBlockCraftEvent;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.virtual.VirtualItemHandler.InventoryContext;
import io.github.thebusybiscuit.slimefun4.api.player.BackpackReservations;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerBackpack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.core.multiblocks.MultiBlockMachine;
import io.github.thebusybiscuit.slimefun4.core.services.sounds.SoundEffect;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.items.backpacks.SlimefunBackpack;
import io.github.thebusybiscuit.slimefun4.implementation.items.blocks.OutputChest;
import io.github.thebusybiscuit.slimefun4.implementation.listeners.MultiBlockListener;
import io.github.thebusybiscuit.slimefun4.utils.SlimefunUtils;
import io.github.thebusybiscuit.slimefun4.utils.ThreadUtils;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.Effect;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.Dispenser;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/** A sneak click locks one recipe; all debits and deliveries take place together on the main thread. */
final class ManualMachineBatch {
    static final int LIMIT = 64;
    private static final Set<Location> ACTIVE = new HashSet<>();

    private final MultiBlockMachine machine;
    private final Player player;
    private final Block trigger;
    private final Block dispenser;
    private final ItemStack[] ingredients;
    private final ItemStack product;
    private final Inventory preview = Bukkit.createInventory(null, 9);
    private final int[] produced = new int[9];
    private final ItemStack[] producedTypes = new ItemStack[9];
    private Inventory chestPreview;

    private ManualMachineBatch(MultiBlockMachine machine, Player player, Block trigger, Block dispenser, int recipe) {
        this.machine = machine;
        this.player = player;
        this.trigger = trigger;
        this.dispenser = dispenser;
        this.ingredients = machine.getRecipes().get(recipe);
        this.product = machine.getRecipes().get(recipe + 1)[0];
    }

    static void start(MultiBlockMachine machine, Player player, Block trigger, Block block) {
        if (block == null
                || !(block.getState(false) instanceof Dispenser dispenser)
                || ACTIVE.contains(block.getLocation())) return;
        Inventory inv = dispenser.getInventory();
        int recipe = firstRecipe(machine, inv.getContents());
        if (recipe < 0) {
            String reason = machine instanceof MagicWorkbench
                    ? (inv.isEmpty() ? "machines.inventory-empty" : "machines.pattern-not-found")
                    : "machines.unknown-material";
            Slimefun.getLocalization().sendMessage(player, reason, true);
            return;
        }

        ManualMachineBatch batch = new ManualMachineBatch(machine, player, trigger, block, recipe);
        ACTIVE.add(block.getLocation());
        if (machine instanceof Compressor || machine instanceof PressureChamber || machine instanceof MagicWorkbench) {
            if (machine instanceof Compressor) SoundEffect.COMPRESSOR_CRAFT_EXTEND_SOUND.playFor(player);
            if (machine instanceof PressureChamber) SoundEffect.PRESSURE_CHAMBER_WORKING_SOUND.playAt(trigger);
            if (machine instanceof MagicWorkbench) SoundEffect.MAGIC_WORKBENCH_START_ANIMATION_SOUND.playAt(trigger);
            Slimefun.runSync(batch::finish, 60);
        } else {
            batch.finish();
        }
    }

    private static int firstRecipe(MultiBlockMachine machine, ItemStack[] contents) {
        List<ItemStack[]> recipes = machine.getRecipes();
        if (machine instanceof Smeltery || machine instanceof MagicWorkbench) {
            for (ItemStack[] recipe : RecipeType.getRecipeInputList(machine)) {
                if (cost(machine, contents, recipe) != null) return recipes.indexOf(recipe);
            }
        } else {
            for (ItemStack current : contents) {
                for (int i = 0; i < recipes.size(); i += 2) {
                    ItemStack recipe = recipes.get(i)[0];
                    if (recipe != null && SlimefunUtils.isItemSimilar(current, recipe, true)) return i;
                }
            }
        }
        return -1;
    }

    /** Returns an exact per-slot debit, combining repeated ingredients without reserving any slot twice. */
    static int[] cost(MultiBlockMachine machine, ItemStack[] contents, ItemStack[] recipe) {
        int[] amounts = new int[contents.length];
        for (int i = 0; i < recipe.length; i++) {
            ItemStack expected = recipe[i];
            if (machine instanceof MagicWorkbench) {
                boolean backpack = expected != null && SlimefunItem.getByItem(expected) instanceof SlimefunBackpack;
                if (!SlimefunUtils.isItemSimilar(contents[i], expected, !backpack, true, false)) return null;
                if (expected != null) amounts[i] = expected.getAmount();
            } else if (expected != null) {
                int needed = expected.getAmount();
                for (int slot = 0; slot < contents.length && needed > 0; slot++) {
                    ItemStack stack = contents[slot];
                    if (stack != null && SlimefunUtils.isItemSimilar(stack, expected, true, false)) {
                        int available = stack.getAmount() - amounts[slot];
                        if (!(machine instanceof Smeltery) && available < needed) continue;
                        int take = Math.min(needed, available);
                        amounts[slot] += take;
                        needed -= take;
                    }
                }
                if (needed > 0) return null;
            }
        }
        return amounts;
    }

    private boolean usable() {
        return player.isOnline()
                && trigger.getWorld().isChunkLoaded(trigger.getX() >> 4, trigger.getZ() >> 4)
                && dispenser.getWorld().isChunkLoaded(dispenser.getX() >> 4, dispenser.getZ() >> 4)
                && MultiBlockListener.matches(trigger, machine.getMultiBlock(), true)
                && machine.canUse(player, true)
                && Slimefun.getProtectionManager()
                        .hasPermission(player, trigger.getLocation(), Interaction.INTERACT_BLOCK);
    }

    private void finish() {
        boolean awaitingBackpack = false;
        try {
            if (!usable() || !(dispenser.getState(false) instanceof Dispenser source)) return;
            Inventory inv = source.getInventory();
            ItemStack bag = originalBackpack(inv);
            if (bag != null) {
                ItemStack original = bag.clone();
                PlayerBackpack.getAsync(original)
                        .whenCompleteAsync(
                                (record, error) -> {
                                    try {
                                        if (error == null
                                                && (record == null
                                                        || (!record.isInvalid()
                                                                && !BackpackReservations.isHeld(record.getUniqueId())))
                                                && usable()
                                                && dispenser.getState(false) instanceof Dispenser current
                                                && original.equals(originalBackpack(current.getInventory()))
                                                && (record != null
                                                        || (PlayerBackpack.getBackpackUUID(original.getItemMeta())
                                                                        .isEmpty()
                                                                && PlayerBackpack.getBackpackID(original.getItemMeta())
                                                                        .isEmpty()))) {
                                            process(current.getInventory(), original, record);
                                        }
                                    } finally {
                                        ACTIVE.remove(dispenser.getLocation());
                                    }
                                },
                                ThreadUtils.getMainDelayedExecutor());
                awaitingBackpack = true;
            } else {
                process(inv, null, null);
            }
        } finally {
            if (!awaitingBackpack) ACTIVE.remove(dispenser.getLocation());
        }
    }

    private ItemStack originalBackpack(Inventory inv) {
        if (machine instanceof MagicWorkbench && SlimefunItem.getByItem(product) instanceof SlimefunBackpack) {
            for (ItemStack item : inv.getContents()) {
                if (item != null && SlimefunItem.getByItem(item) instanceof SlimefunBackpack) return item;
            }
        }
        return null;
    }

    private void process(Inventory inv, ItemStack original, PlayerBackpack record) {
        int made = 0;
        while (made < LIMIT && cost(machine, available(inv), ingredients) != null) {
            // Cloning a registered random output rolls a fresh result for each craft.
            ItemStack rolled = product.clone();
            if ((machine instanceof OreCrusher || machine instanceof Smeltery || machine instanceof MagicWorkbench)
                    && !SlimefunUtils.canPlayerUseItem(player, rolled, true)) break;
            MultiBlockCraftEvent event = new MultiBlockCraftEvent(
                    player,
                    machine,
                    Arrays.stream(ingredients)
                            .map(item -> item == null ? null : item.clone())
                            .toArray(ItemStack[]::new),
                    rolled);
            Bukkit.getPluginManager().callEvent(event);
            ItemStack output = event.getOutput();
            if (event.isCancelled() || output == null || output.isEmpty()) break;
            output = output.clone();

            SlimefunItem resultItem = SlimefunItem.getByItem(output);
            if (original != null) {
                if (!(resultItem instanceof SlimefunBackpack)) break;
                ItemStack actual = originalBackpack(inv);
                if (actual == null || !actual.isSimilar(original)) break;
                if (SlimefunUtils.isSoulbound(actual)) SlimefunUtils.setSoulbound(output, true);
                if (record != null) PlayerBackpack.bindItem(output, record);
            }

            // A craft event can change the live ingredients. Re-read before every commit.
            int[] amounts = cost(machine, available(inv), ingredients);
            if (amounts == null || !usable() || !commit(inv, amounts, output)) break;
            if (record != null && resultItem instanceof SlimefunBackpack bag) record.setSize(bag.getSize());
            made++;
            if (machine instanceof Smeltery smeltery) smeltery.useFire(player, trigger);
            if (record != null) break; // A bound backpack represents one stored inventory.
        }
        if (made > 0) {
            if (machine instanceof MagicWorkbench) SoundEffect.MAGIC_WORKBENCH_FINISH_SOUND.playAt(trigger);
            if (machine instanceof PressureChamber) SoundEffect.PRESSURE_CHAMBER_FINISH_SOUND.playAt(trigger);
            if (machine instanceof GrindStone) SoundEffect.GRIND_STONE_INTERACT_SOUND.playAt(trigger);
            if (machine instanceof Smeltery) SoundEffect.SMELTERY_CRAFT_SOUND.playAt(trigger);
            if (machine instanceof OreCrusher)
                trigger.getWorld().playEffect(trigger.getLocation(), Effect.STEP_SOUND, 1);
        }
    }

    /** Products added to the grid by this click cannot become new ingredients or obstruct empty pattern slots. */
    private ItemStack[] available(Inventory inv) {
        return available(inv.getContents(), produced, producedTypes);
    }

    static ItemStack[] available(ItemStack[] contents, int[] produced, ItemStack[] producedTypes) {
        for (int i = 0; i < contents.length; i++) {
            ItemStack item = contents[i];
            if (produced[i] > 0 && item != null && item.isSimilar(producedTypes[i])) {
                int left = item.getAmount() - produced[i];
                contents[i] = left > 0 ? item.asQuantity(left) : null;
            }
        }
        return contents;
    }

    private boolean commit(Inventory inv, int[] amounts, ItemStack output) {
        ItemStack[] after = inv.getContents();
        for (int i = 0; i < after.length; i++) {
            if (amounts[i] > 0) {
                int left = after[i].getAmount() - amounts[i];
                after[i] = left == 0 ? null : after[i].asQuantity(left);
            }
        }
        preview.setContents(after);
        Inventory chest = OutputChest.findOutputChestFor(dispenser, output).orElse(null);
        var service = Slimefun.getItemStackService();
        if (chest == null) {
            Inventory spaceCheck = machine instanceof MagicWorkbench ? preview : inv;
            if (!service.fits(spaceCheck, output, InventoryContext.MACHINE_OUTPUT)
                    || service.addItem(preview, output, InventoryContext.MACHINE_OUTPUT) != null) {
                Slimefun.getLocalization().sendMessage(player, "machines.full-inventory", true);
                return false;
            }
        } else {
            if (chestPreview == null || chestPreview.getSize() != chest.getSize()) {
                chestPreview = Bukkit.createInventory(null, chest.getSize());
            }
            chestPreview.setMaxStackSize(chest.getMaxStackSize());
            chestPreview.setContents(chest.getContents());
            if (service.addItem(chestPreview, output, InventoryContext.OUTPUT_CHEST) != null) return false;
        }

        if (machine instanceof Smeltery smeltery && !smeltery.lightIfNeeded(player, dispenser)) return false;
        if (chest != null) {
            chest.setContents(chestPreview.getContents());
        } else {
            for (int i = 0; i < after.length; i++) {
                ItemStack result = preview.getItem(i);
                if (result != null && result.isSimilar(output)) {
                    int delta = result.getAmount() - (after[i] == null ? 0 : after[i].getAmount());
                    if (delta > 0) {
                        producedTypes[i] = result;
                        produced[i] += delta;
                    }
                }
            }
        }
        inv.setContents(preview.getContents());
        return true;
    }
}
