package io.github.thebusybiscuit.slimefun4.core.networks.energy;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class RegulatorSupplyTest {
    @Test
    void managedChargeIsCountedEvenWithoutDemand() {
        assertEquals(1_500L, EnergyNet.regulatorSupply(500L, 1_000L, 0L));
    }

    @Test
    void withdrawnEnergyIsNotCountedTwice() {
        assertEquals(1_500L, EnergyNet.regulatorSupply(500L, 1_000L, 400L));
    }

    @Test
    void energyGainedAfterTheSnapshotIsStillShown() {
        assertEquals(1_700L, EnergyNet.regulatorSupply(500L, 1_000L, 1_200L));
    }

    @Test
    void largeTotalsDoNotOverflow() {
        assertEquals(Long.MAX_VALUE, EnergyNet.regulatorSupply(Long.MAX_VALUE - 1, 10L, 0L));
    }
}
