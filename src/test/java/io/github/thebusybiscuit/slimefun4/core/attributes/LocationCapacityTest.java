package io.github.thebusybiscuit.slimefun4.core.attributes;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.thebusybiscuit.slimefun4.core.networks.energy.EnergyNetComponentType;
import org.bukkit.Location;
import org.junit.jupiter.api.Test;

class LocationCapacityTest {
    @Test
    void legacyLongCapacityIsPreservedAtEveryPosition() {
        EnergyNetComponent component = new EnergyNetComponent() {
            public int getCapacity() {
                return Integer.MAX_VALUE;
            }

            public long getCapacityLong() {
                return 1L << 32;
            }

            public String getId() {
                return "TEST_CAPACITOR";
            }

            public EnergyNetComponentType getEnergyComponentType() {
                return EnergyNetComponentType.CAPACITOR;
            }
        };
        assertEquals(1L << 32, component.getCapacityLong(new Location(null, 1, 2, 3)));
    }
}
