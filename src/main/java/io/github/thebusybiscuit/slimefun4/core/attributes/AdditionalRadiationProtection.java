package io.github.thebusybiscuit.slimefun4.core.attributes;

import java.util.UUID;

/** Optional Bukkit service. Radiation checks can run off the main thread. */
@FunctionalInterface
public interface AdditionalRadiationProtection {
    boolean protects(UUID player);
}
