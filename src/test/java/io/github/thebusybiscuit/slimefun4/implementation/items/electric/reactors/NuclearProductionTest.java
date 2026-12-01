package io.github.thebusybiscuit.slimefun4.implementation.items.electric.reactors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class NuclearProductionTest {
    @Test
    void restoresPartiallyProcessedAndFinishedBatches() {
        for (NuclearProduction recipe : NuclearProduction.values()) {
            for (int progress : new int[] {0, 1, recipe.steps - 1, recipe.steps}) {
                assertEquals(
                        new NuclearProduction.Saved(recipe, progress),
                        NuclearProduction.decode(recipe + ":" + progress));
            }
            assertNull(NuclearProduction.decode(recipe + ":" + (recipe.steps + 1)));
        }
        assertEquals(360, NuclearProduction.NEPTUNIUM.steps);
        assertEquals(720, NuclearProduction.DIRECT_PLUTONIUM.steps);
        assertEquals(360, NuclearProduction.PLUTONIUM_FROM_NEPTUNIUM.steps);
    }

    @Test
    void rejectsUnknownOrCorruptRecordsWithoutRestartingAtZero() {
        for (String invalid :
                new String[] {"", "UNKNOWN:10", "NEPTUNIUM", "NEPTUNIUM:", "NEPTUNIUM:-1", "NEPTUNIUM:2:3"}) {
            assertNull(NuclearProduction.decode(invalid));
        }
    }
}
