package io.github.thebusybiscuit.slimefun4.core.attributes;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.ASlimefunDataContainer;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;

/** A location-backed reservoir. Each transfer returns the amount actually committed. */
public interface ManagedCapacitor extends EnergyNetComponent {
    long withdraw(SlimefunBlockData block, long requested);

    long deposit(SlimefunBlockData block, long offered);

    /** Opt-in only. A read-only readiness check for an immediately consumed pulse. */
    default boolean acceptsPulse(SlimefunBlockData block) {
        return false;
    }

    /**
     * The charge currently held, as shown by the energy regulator. Must not change any state.
     * Defaults to the standard {@code energy-charge} value.
     */
    default long storedCharge(SlimefunBlockData block) {
        return getChargeLong(block.getLocation(), (ASlimefunDataContainer) block);
    }
}
