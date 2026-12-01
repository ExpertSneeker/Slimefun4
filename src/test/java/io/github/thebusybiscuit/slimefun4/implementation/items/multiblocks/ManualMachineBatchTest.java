package io.github.thebusybiscuit.slimefun4.implementation.items.multiblocks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class ManualMachineBatchTest {
    @Test
    void freshProductsAreExcludedWithoutSpendingOlderIngredientsOfTheSameType() {
        MockBukkit.mock();
        try {
            ItemStack input = new ItemStack(Material.BONE, 7);
            ItemStack output = new ItemStack(Material.BONE_MEAL, 4);
            ItemStack[] physical = {input, output, new ItemStack(Material.EMERALD)};
            ItemStack[] recorded = {input.asOne(), output.asOne(), output.asOne()};
            ItemStack[] available = ManualMachineBatch.available(physical.clone(), new int[] {2, 4, 4}, recorded);
            assertEquals(5, available[0].getAmount());
            assertNull(available[1]);
            assertEquals(Material.EMERALD, available[2].getType());
            assertEquals(7, physical[0].getAmount());
            assertEquals(4, physical[1].getAmount());
        } finally {
            MockBukkit.unmock();
        }
    }
}
