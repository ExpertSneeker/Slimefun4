package io.github.thebusybiscuit.slimefun4.implementation.listeners;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

class StoredPlantTest {
    @Test
    void ordinaryBlocksStayOnTheVanillaPath() {
        var b = mock(Block.class);
        try (var cache = mockStatic(StorageCacheUtils.class)) {
            when(b.getType()).thenReturn(Material.STONE, Material.OAK_SAPLING);
            assertNull(StoredPlant.find(b));
            assertNull(StoredPlant.find(b));
            cache.verifyNoInteractions();
            when(b.getType()).thenReturn(Material.WITHER_ROSE, Material.FERN);
            assertNull(StoredPlant.find(b));
            assertNull(StoredPlant.find(b));
        }
    }

    @Test
    void aNewRecordOrMissingDataCannotBeRemovedOnBehalfOfTheOldPlant() {
        var block = mock(Block.class);
        var location = new Location(null, 1, 2, 3);
        when(block.getLocation()).thenReturn(location);
        when(block.getType()).thenReturn(Material.WITHER_ROSE);
        var record = mock(SlimefunBlockData.class);
        var sf = mock(SlimefunItem.class);
        var stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(Material.WITHER_ROSE);
        when(sf.getItem()).thenReturn(stack);
        try (var cache = mockStatic(StorageCacheUtils.class)) {
            cache.when(() -> StorageCacheUtils.getBlock(location)).thenReturn(record);
            var snapshot = new StoredPlant(block, record, sf);
            assertFalse(snapshot.isCurrent());
            when(record.isDataLoaded()).thenReturn(true);
            assertTrue(snapshot.isCurrent());
            when(record.isPendingRemove()).thenReturn(true);
            assertFalse(snapshot.isCurrent());
            when(record.isPendingRemove()).thenReturn(false);
            when(block.getType()).thenReturn(Material.AIR);
            assertFalse(snapshot.isCurrent());
            when(block.getType()).thenReturn(Material.WITHER_ROSE);
            var replacement = mock(SlimefunBlockData.class);
            cache.when(() -> StorageCacheUtils.getBlock(location)).thenReturn(replacement);
            assertFalse(snapshot.isCurrent());
        }
    }

    @Test
    void onlyRegisteredPlantsWithCustomDropsUseTheGuard() {
        var b = mock(Block.class);
        var l = new Location(null, 0, 1, 0);
        when(b.getLocation()).thenReturn(l);
        when(b.getType()).thenReturn(Material.FERN);
        var data = mock(SlimefunBlockData.class);
        when(data.getSfId()).thenReturn("TEST_PLANT");
        var item = mock(SlimefunItem.class);
        try (var cache = mockStatic(StorageCacheUtils.class);
                var items = mockStatic(SlimefunItem.class)) {
            cache.when(() -> StorageCacheUtils.getBlock(l)).thenReturn(data);
            items.when(() -> SlimefunItem.getById("TEST_PLANT")).thenReturn(item);
            assertNotNull(StoredPlant.find(b));
            when(item.useVanillaBlockBreaking()).thenReturn(true);
            assertNull(StoredPlant.find(b));
        }
    }
}
