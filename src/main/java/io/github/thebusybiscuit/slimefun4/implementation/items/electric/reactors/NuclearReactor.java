package io.github.thebusybiscuit.slimefun4.implementation.items.electric.reactors;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.ASlimefunDataContainer;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.bakedlibs.dough.items.CustomItemStack;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.core.attributes.Radioactive;
import io.github.thebusybiscuit.slimefun4.implementation.SlimefunItems;
import io.github.thebusybiscuit.slimefun4.implementation.operations.FuelOperation;
import io.github.thebusybiscuit.slimefun4.utils.ChestMenuUtils;
import javax.annotation.Nonnull;
import javax.annotation.ParametersAreNonnullByDefault;
import me.mrCookieSlime.Slimefun.Objects.SlimefunItem.abstractItems.MachineFuel;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;

/**
 * The {@link NuclearReactor} is an implementation of {@link Reactor} that uses
 * any {@link Radioactive} material to generate energy.
 * It needs water coolant as well as a steady supply of Reactor Coolant Cells
 *
 * @author TheBusyBiscuit
 *
 * @see NetherStarReactor
 *
 */
public abstract class NuclearReactor extends Reactor {

    private static final String PRODUCT = "coreages-production-product";
    private static final String BATCH = "coreages-production-batch";
    private static final int PRODUCT_SLOT = 13;

    @ParametersAreNonnullByDefault
    protected NuclearReactor(ItemGroup itemGroup, SlimefunItemStack item, RecipeType recipeType, ItemStack[] recipe) {
        super(itemGroup, item, recipeType, recipe);
    }

    @Override
    protected void registerDefaultFuelTypes() {
        registerFuel(new MachineFuel(1200, SlimefunItems.URANIUM, SlimefunItems.NEPTUNIUM));
        registerFuel(new MachineFuel(600, SlimefunItems.NEPTUNIUM, SlimefunItems.PLUTONIUM));
        registerFuel(new MachineFuel(1500, SlimefunItems.BOOSTED_URANIUM, null));
    }

    @Override
    protected void updateInventory(@Nonnull BlockMenu menu, @Nonnull Block block) {
        super.updateInventory(menu, block);
        Location location = block.getLocation();
        if (getReactorMode(location) != ReactorMode.PRODUCTION) {
            menu.replaceExistingItem(PRODUCT_SLOT, ChestMenuUtils.getBackground());
            menu.addMenuClickHandler(PRODUCT_SLOT, ChestMenuUtils.getEmptyClickHandler());
            return;
        }

        boolean direct = directPlutonium(location);
        menu.replaceExistingItem(
                PRODUCT_SLOT,
                new CustomItemStack(
                        direct ? SlimefunItems.PLUTONIUM : SlimefunItems.NEPTUNIUM,
                        direct ? "&7铀的产物：&e钚" : "&7铀的产物：&a镎",
                        "",
                        direct ? "&7每个铀约 6 分钟产出 1 个钚" : "&7每个铀约 3 分钟产出 1 个镎",
                        "&7投入镎时，约 3 分钟转为 1 个钚",
                        "&7切换选择对下一批生效",
                        direct ? "&e点击选择镎" : "&e点击选择钚"));
        menu.addMenuClickHandler(PRODUCT_SLOT, (player, slot, item, action) -> {
            StorageCacheUtils.setData(location, PRODUCT, direct ? "NEPTUNIUM" : "PLUTONIUM");
            updateInventory(menu, block);
            return false;
        });
    }

    private boolean directPlutonium(Location location) {
        return "PLUTONIUM".equals(StorageCacheUtils.getData(location, PRODUCT));
    }

    @Override
    protected FuelOperation createFuelOperation(@Nonnull Location l, @Nonnull MachineFuel fuel) {
        if (getReactorMode(l) == ReactorMode.PRODUCTION) {
            if (fuel.getInput() == SlimefunItems.URANIUM) {
                return (directPlutonium(l) ? NuclearProduction.DIRECT_PLUTONIUM : NuclearProduction.NEPTUNIUM).start(0);
            }
            if (fuel.getInput() == SlimefunItems.NEPTUNIUM) {
                return NuclearProduction.PLUTONIUM_FROM_NEPTUNIUM.start(0);
            }
        }
        return super.createFuelOperation(l, fuel);
    }

    @Override
    public int getGeneratedOutput(@Nonnull Location l, @Nonnull ASlimefunDataContainer data) {
        String saved = data.getData(BATCH);
        if (saved != null && getMachineProcessor().getOperation(l) == null) {
            // An unknown record may belong to a newer format. Leave both it and the fuel alone.
            var batch = NuclearProduction.decode(saved);
            if (batch == null) {
                return 0;
            }
            getMachineProcessor().startOperation(l, batch.recipe().start(batch.progress()));
        }

        int output = super.getGeneratedOutput(l, data);
        if (getMachineProcessor().getOperation(l) instanceof NuclearProduction.Operation operation) {
            String current = operation.checkpoint();
            if (!current.equals(saved)) {
                data.setData(BATCH, current);
            }
        } else if (saved != null) {
            data.removeData(BATCH);
        }
        return output;
    }

    @Override
    public ItemStack getProgressBar() {
        return SlimefunItems.LAVA_CRYSTAL;
    }

    @Override
    public ItemStack getCoolant() {
        return SlimefunItems.REACTOR_COOLANT_CELL;
    }

    @Override
    public ItemStack getFuelIcon() {
        return SlimefunItems.URANIUM;
    }

    @Override
    public void extraTick(@Nonnull Location l) {
        // This machine does not need to perform anything while ticking
        // The Nether Star Reactor uses this method to generate the Wither Effect
    }
}
