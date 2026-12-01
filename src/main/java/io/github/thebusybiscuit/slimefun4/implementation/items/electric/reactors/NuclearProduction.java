package io.github.thebusybiscuit.slimefun4.implementation.items.electric.reactors;

import io.github.thebusybiscuit.slimefun4.implementation.SlimefunItems;
import io.github.thebusybiscuit.slimefun4.implementation.operations.FuelOperation;
import javax.annotation.Nullable;
import org.bukkit.inventory.ItemStack;

/** A paid production batch keeps its original fuel, output and duration across menu changes and restarts. */
enum NuclearProduction {
    NEPTUNIUM(360),
    DIRECT_PLUTONIUM(720),
    PLUTONIUM_FROM_NEPTUNIUM(360);

    final int steps;

    NuclearProduction(int steps) {
        this.steps = steps;
    }

    Operation start(int progress) {
        ItemStack input = this == PLUTONIUM_FROM_NEPTUNIUM ? SlimefunItems.NEPTUNIUM : SlimefunItems.URANIUM;
        ItemStack output = this == NEPTUNIUM ? SlimefunItems.NEPTUNIUM : SlimefunItems.PLUTONIUM;
        return new Operation(this, input, output, progress);
    }

    record Saved(NuclearProduction recipe, int progress) {}

    static @Nullable Saved decode(String checkpoint) {
        int separator = checkpoint.indexOf(':');
        if (separator <= 0) return null;
        try {
            var recipe = valueOf(checkpoint.substring(0, separator));
            int progress = Integer.parseInt(checkpoint.substring(separator + 1));
            return progress >= 0 && progress <= recipe.steps ? new Saved(recipe, progress) : null;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    static final class Operation extends FuelOperation {
        private final NuclearProduction recipe;

        private Operation(NuclearProduction recipe, ItemStack fuel, ItemStack product, int progress) {
            super(fuel, product, recipe.steps);
            this.recipe = recipe;
            if (progress > 0) addProgress(progress);
        }

        String checkpoint() {
            return recipe.name() + ":" + getProgress();
        }
    }
}
