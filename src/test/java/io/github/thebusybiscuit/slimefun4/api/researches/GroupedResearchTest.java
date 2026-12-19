package io.github.thebusybiscuit.slimefun4.api.researches;

import static org.junit.jupiter.api.Assertions.*;

import org.bukkit.NamespacedKey;
import org.junit.jupiter.api.Test;

class GroupedResearchTest {
    @Test
    void oldKeysAreExactAndImmutable() {
        var one = new NamespacedKey("tech", "one");
        var two = new NamespacedKey("tech", "two");
        var other = new NamespacedKey("other", "two");
        var keys = GroupedResearch.validatedKeys(one, two);
        assertTrue(keys.contains(two));
        assertFalse(keys.contains(other));
        assertThrows(UnsupportedOperationException.class, () -> keys.add(one));
        assertThrows(IllegalArgumentException.class, () -> GroupedResearch.validatedKeys(one, other));
        assertThrows(IllegalArgumentException.class, () -> GroupedResearch.validatedKeys(one, one));
        assertThrows(IllegalArgumentException.class, () -> GroupedResearch.validatedKeys(one, two, two));
        assertThrows(IllegalArgumentException.class, () -> GroupedResearch.validatedKeys(one));
    }
}
