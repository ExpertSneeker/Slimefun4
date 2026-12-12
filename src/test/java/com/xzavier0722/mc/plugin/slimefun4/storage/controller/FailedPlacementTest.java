package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.Location;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class FailedPlacementTest {
    @Test
    void undoOnlyOwnInstanceEvenWhenReplacedWithSameId() {
        var server = MockBukkit.mock();
        try {
            var world = server.addSimpleWorld("world");
            var l = new Location(world, 1, 64, 1);
            var chunk = new SlimefunChunkData(l.getChunk());
            chunk.setIsDataLoaded(true);
            var old = new SlimefunBlockData(l, "CIRCUIT_PRESS");
            var current = new SlimefunBlockData(l, "CIRCUIT_PRESS");
            chunk.addBlockCacheInternal(old, false);
            chunk.addBlockCacheInternal(current, true);
            assertFalse(chunk.removeFailedPlacement(old));
            assertSame(current, chunk.getBlockCacheInternal(old.getKey()));
            assertTrue(chunk.removeFailedPlacement(current));
            assertNull(chunk.getBlockCacheInternal(old.getKey()));
            assertFalse(chunk.removeFailedPlacement(current));
        } finally {
            MockBukkit.unmock();
        }
    }
}
