package io.github.thebusybiscuit.slimefun4.implementation.items.electric.machines;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.bakedlibs.dough.items.CustomItemStack;
import io.github.bakedlibs.dough.protection.Interaction;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.SlimefunItems;
import io.github.thebusybiscuit.slimefun4.implementation.operations.CraftingOperation;
import io.github.thebusybiscuit.slimefun4.utils.SlimefunUtils;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import javax.annotation.ParametersAreNonnullByDefault;
import me.mrCookieSlime.Slimefun.Objects.SlimefunItem.abstractItems.AContainer;
import me.mrCookieSlime.Slimefun.Objects.SlimefunItem.abstractItems.MachineRecipe;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import me.mrCookieSlime.Slimefun.api.inventory.DirtyChestMenu;
import me.mrCookieSlime.Slimefun.api.item_transport.ItemTransportFlow;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

public class HeatedPressureChamber extends AContainer {
    private static final String OIL_PROGRESS = "bone-oil-progress";
    private static final int BONES_PER_BUCKET = 8;
    private static final int OIL_SECONDS = 180;
    private MachineRecipe boneOil;

    @ParametersAreNonnullByDefault
    public HeatedPressureChamber(
            ItemGroup itemGroup, SlimefunItemStack item, RecipeType recipeType, ItemStack[] recipe) {
        super(itemGroup, item, recipeType, recipe);

        new BlockMenuPreset(getId(), getItemName()) {

            @Override
            public void init() {
                constructMenu(this);
            }

            @Override
            public boolean canOpen(Block b, Player p) {
                return p.hasPermission("slimefun.inventory.bypass")
                        || Slimefun.getProtectionManager()
                                .hasPermission(p, b.getLocation(), Interaction.INTERACT_BLOCK);
            }

            @Override
            public int[] getSlotsAccessedByItemTransport(ItemTransportFlow flow) {
                return new int[0];
            }

            @Override
            public int[] getSlotsAccessedByItemTransport(DirtyChestMenu menu, ItemTransportFlow flow, ItemStack item) {
                if (flow == ItemTransportFlow.WITHDRAW) {
                    return getOutputSlots();
                }

                List<Integer> slots = new ArrayList<>();

                for (int slot : getInputSlots()) {
                    if (SlimefunUtils.isItemSimilar(menu.getItemInSlot(slot), item, true)) {
                        slots.add(slot);
                    }
                }

                if (slots.isEmpty()) {
                    return getInputSlots();
                } else {
                    Collections.sort(slots, compareSlots(menu));
                    int[] array = new int[slots.size()];

                    for (int i = 0; i < slots.size(); i++) {
                        array[i] = slots.get(i);
                    }

                    return array;
                }
            }
        };
    }

    @Override
    protected boolean usesDefaultProcessor(MachineRecipe recipe) {
        return recipe != boneOil;
    }

    @Override
    public List<ItemStack> getDisplayRecipes() {
        List<ItemStack> pairs = super.getDisplayRecipes();
        ItemStack input = new CustomItemStack(
                Material.BONE_BLOCK,
                "&f骨块 × " + BONES_PER_BUCKET + " ＋ 空桶 × 1",
                "&7将两种原料分别放入左右输入格，顺序不限。",
                "&7足电加工 " + OIL_SECONDS / getSpeed() + " 秒，产出一桶原油。",
                "&7产出时消耗原料。停电或输出格满时暂停。",
                "&7中途取走所需原料会取消本桶进度。");
        input.setAmount(BONES_PER_BUCKET);
        pairs.add(input);
        pairs.add(SlimefunItems.OIL_BUCKET.clone());
        return pairs;
    }

    private static boolean matches(ItemStack stack, Material type, int amount) {
        return stack != null && stack.getAmount() >= amount && stack.isSimilar(new ItemStack(type));
    }

    private int boneSlot(BlockMenu menu) {
        int[] slots = getInputSlots();
        for (int i = 0; i < slots.length; i++) {
            if (matches(menu.getItemInSlot(slots[i]), Material.BONE_BLOCK, BONES_PER_BUCKET)
                    && matches(menu.getItemInSlot(slots[1 - i]), Material.BUCKET, 1)) return slots[i];
        }
        return -1;
    }

    @Override
    protected void tick(Block block) {
        var data = StorageCacheUtils.getBlock(block.getLocation());
        if (data == null || data.isPendingRemove() || data.getBlockMenu() == null) return;
        if (getMachineProcessor().getOperation(block) == null
                && boneOil != null
                && (data.getData(OIL_PROGRESS) != null || boneSlot(data.getBlockMenu()) >= 0)) {
            Slimefun.runSync(() -> {
                if (!data.isPendingRemove()
                        && StorageCacheUtils.getBlock(block.getLocation()) == data
                        && getMachineProcessor().getOperation(block) == null) processOil(block, data);
            });
        } else {
            super.tick(block);
        }
    }

    private void processOil(Block block, SlimefunBlockData data) {
        BlockMenu menu = data.getBlockMenu();
        if (menu == null) return;
        int bone = boneSlot(menu);
        if (bone < 0) {
            data.removeData(OIL_PROGRESS);
            menu.replaceExistingItem(22, new CustomItemStack(Material.BLACK_STAINED_GLASS_PANE, " "));
            return;
        }
        if (!menu.fits(SlimefunItems.OIL_BUCKET, getOutputSlots()) || !takeCharge(block.getLocation())) return;
        String saved = data.getData(OIL_PROGRESS);
        int progress = saved == null ? 1 : Integer.parseInt(saved) + 1;
        if (progress >= boneOil.getTicks()) {
            int[] inputs = getInputSlots();
            menu.consumeItem(bone, BONES_PER_BUCKET);
            menu.consumeItem(bone == inputs[0] ? inputs[1] : inputs[0], 1);
            menu.pushItem(SlimefunItems.OIL_BUCKET.clone(), getOutputSlots());
            data.removeData(OIL_PROGRESS);
            menu.replaceExistingItem(22, new CustomItemStack(Material.BLACK_STAINED_GLASS_PANE, " "));
        } else {
            data.setData(OIL_PROGRESS, Integer.toString(progress));
            if (menu.hasViewer()) {
                CraftingOperation operation = new CraftingOperation(boneOil);
                operation.addProgress(progress);
                getMachineProcessor().updateProgressBar(menu, 22, operation);
            }
        }
    }

    private Comparator<Integer> compareSlots(DirtyChestMenu menu) {
        return Comparator.comparingInt(slot -> menu.getItemInSlot(slot).getAmount());
    }

    @Override
    protected void registerDefaultRecipes() {
        boneOil = new MachineRecipe(
                OIL_SECONDS,
                new ItemStack[] {new ItemStack(Material.BONE_BLOCK, BONES_PER_BUCKET), new ItemStack(Material.BUCKET)},
                new ItemStack[] {SlimefunItems.OIL_BUCKET});
        registerRecipe(boneOil);
        registerRecipe(45, new ItemStack[] {SlimefunItems.OIL_BUCKET}, new ItemStack[] {
            new CustomItemStack(SlimefunItems.PLASTIC_SHEET, 8)
        });
        registerRecipe(30, new ItemStack[] {SlimefunItems.GOLD_24K, SlimefunItems.URANIUM}, new ItemStack[] {
            SlimefunItems.BLISTERING_INGOT
        });
        registerRecipe(30, new ItemStack[] {SlimefunItems.BLISTERING_INGOT, SlimefunItems.CARBONADO}, new ItemStack[] {
            SlimefunItems.BLISTERING_INGOT_2
        });
        registerRecipe(
                60,
                new ItemStack[] {SlimefunItems.BLISTERING_INGOT_2, new ItemStack(Material.NETHER_STAR)},
                new ItemStack[] {SlimefunItems.BLISTERING_INGOT_3});
        registerRecipe(90, new ItemStack[] {SlimefunItems.PLUTONIUM, SlimefunItems.URANIUM}, new ItemStack[] {
            SlimefunItems.BOOSTED_URANIUM
        });
        registerRecipe(60, new ItemStack[] {SlimefunItems.NETHER_ICE, SlimefunItems.PLUTONIUM}, new ItemStack[] {
            new CustomItemStack(SlimefunItems.ENRICHED_NETHER_ICE, 4)
        });
        registerRecipe(45, new ItemStack[] {SlimefunItems.ENRICHED_NETHER_ICE}, new ItemStack[] {
            new CustomItemStack(SlimefunItems.NETHER_ICE_COOLANT_CELL, 8)
        });
        registerRecipe(8, new ItemStack[] {SlimefunItems.MAGNESIUM_DUST, SlimefunItems.SALT}, new ItemStack[] {
            SlimefunItems.MAGNESIUM_SALT
        });
    }

    @Override
    public ItemStack getProgressBar() {
        return new ItemStack(Material.FLINT_AND_STEEL);
    }

    @Override
    public String getMachineIdentifier() {
        return "HEATED_PRESSURE_CHAMBER";
    }
}
