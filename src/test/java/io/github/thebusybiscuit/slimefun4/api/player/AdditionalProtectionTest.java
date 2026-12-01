package io.github.thebusybiscuit.slimefun4.api.player;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.thebusybiscuit.slimefun4.core.attributes.AdditionalRadiationProtection;
import io.github.thebusybiscuit.slimefun4.core.attributes.ProtectionType;
import org.bukkit.plugin.ServicePriority;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class AdditionalProtectionTest {
    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void externalProtectionIsOptionalPerPlayerAndLimitedToRadiation() {
        var server = MockBukkit.mock();
        var wearer = server.addPlayer("Wearer");
        var profile = new PlayerProfile(wearer, 0);
        assertFalse(profile.hasFullProtectionAgainst(ProtectionType.RADIATION));
        var plugin = MockBukkit.createMockPlugin();
        server.getServicesManager()
                .register(
                        AdditionalRadiationProtection.class,
                        wearer.getUniqueId()::equals,
                        plugin,
                        ServicePriority.Normal);
        assertTrue(profile.hasFullProtectionAgainst(ProtectionType.RADIATION));
        assertFalse(profile.hasFullProtectionAgainst(ProtectionType.BEES));
        assertFalse(profile.hasFullProtectionAgainst(ProtectionType.FLYING_INTO_WALL));
        var other = new PlayerProfile(server.addPlayer("Other"), 0);
        assertFalse(other.hasFullProtectionAgainst(ProtectionType.RADIATION));
        server.getServicesManager().unregisterAll(plugin);
        assertFalse(profile.hasFullProtectionAgainst(ProtectionType.RADIATION));
    }
}
