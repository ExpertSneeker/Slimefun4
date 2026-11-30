package io.github.thebusybiscuit.slimefun4.implementation.items.cargo;

import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import javax.annotation.Nonnull;
import org.bukkit.block.Block;

/**
 * This interface marks a {@link SlimefunItem} as a {@link CargoNode}.
 * <p>
 * Filter layouts can be customized by subclasses of AdvancedCargoOutputNode.
 *
 * @author TheBusyBiscuit
 *
 */
public interface CargoNode {

    /**
     * This returns the selected channel for the given {@link Block}.
     *
     * @param b
     *            The {@link Block}
     *
     * @return The channel which this {@link CargoNode} is currently on
     */
    int getSelectedChannel(@Nonnull Block b);

    /**
     * This returns whether this {@link CargoNode} has item filtering capabilities.
     *
     * @return Whether this {@link CargoNode} can filter items
     */
    boolean hasItemFilter();

    default int[] getFilterSlots() {
        return AbstractFilterNode.SLOTS.clone();
    }
    /** Optionally compile a node-specific matcher once when its configuration changes. */
    default java.util.function.Predicate<org.bukkit.inventory.ItemStack> compileFilter(
            java.util.List<? extends org.bukkit.inventory.ItemStack> samples, boolean matchLore) {
        return null;
    }
}
