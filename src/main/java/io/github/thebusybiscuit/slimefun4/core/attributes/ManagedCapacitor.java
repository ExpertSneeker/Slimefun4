package io.github.thebusybiscuit.slimefun4.core.attributes;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;

/** A location-backed reservoir. Each transfer returns the amount actually committed. */
public interface ManagedCapacitor extends EnergyNetComponent {
    long withdraw(SlimefunBlockData block, long requested);

    long deposit(SlimefunBlockData block, long offered);
}
