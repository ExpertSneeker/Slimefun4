package io.github.thebusybiscuit.slimefun4.implementation.listeners;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunUniversalBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.junit.jupiter.api.Test;

class TestStoredBlockInteraction {
    @Test
    void pendingRemovalRequiresAResolvedRecord() {
        Block block = mock(Block.class);
        Location location = new Location(null, 0, 0, 0);
        when(block.getLocation()).thenReturn(location);
        try (var cache = mockStatic(StorageCacheUtils.class)) {
            cache.when(() -> StorageCacheUtils.isBlockPendingRemove(block)).thenCallRealMethod();
            assertFalse(StorageCacheUtils.isBlockPendingRemove(block));
            var data = mock(SlimefunUniversalBlockData.class);
            cache.when(() -> StorageCacheUtils.getDataContainer(location)).thenReturn(data);
            assertFalse(StorageCacheUtils.isBlockPendingRemove(block));
            when(data.isPendingRemove()).thenReturn(true);
            assertTrue(StorageCacheUtils.isBlockPendingRemove(block));
        }
    }

    @Test
    void onlyTwoRegisteredMarsMaterialsUseTheTerrainCheck() {
        assertEquals(Material.TERRACOTTA, BlockListener.marsMaterial("MARS_ROCK"));
        assertEquals(Material.RED_SAND, BlockListener.marsMaterial("MARS_DUST"));
        assertNull(BlockListener.marsMaterial("MOON_ROCK"));
        assertNull(BlockListener.marsMaterial("PROGRAMMABLE_ANDROID_FISHERMAN"));
    }
}
