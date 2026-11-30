package io.github.thebusybiscuit.slimefun4.implementation.items.cargo;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import org.bukkit.block.Block;
import org.junit.jupiter.api.Test;

class CargoNodeFilterLayoutTest {
    private final CargoNode node = new CargoNode() {
        @Override
        public int getSelectedChannel(Block block) {
            return 0;
        }

        @Override
        public boolean hasItemFilter() {
            return true;
        }
    };

    @Test
    void stockFiltersKeepNineIndependentSlots() {
        node.getFilterSlots()[0] = 44;
        assertArrayEquals(new int[] {19, 20, 21, 28, 29, 30, 37, 38, 39}, node.getFilterSlots());
    }

    @Test
    void stockFiltersKeepOriginalComparisonForBothLoreSettings() {
        assertNull(node.compileFilter(List.of(), true));
        assertNull(node.compileFilter(List.of(), false));
    }
}
