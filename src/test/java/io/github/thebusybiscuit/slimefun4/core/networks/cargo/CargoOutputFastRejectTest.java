package io.github.thebusybiscuit.slimefun4.core.networks.cargo;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import com.xzavier0722.mc.plugin.slimefuncomplib.event.cargo.CargoInsertEvent;
import java.util.HashMap;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;

class CargoOutputFastRejectTest {

    @Test
    void rejectedOutputDoesNotReadMetadataOrTouchTarget() {
        var network = mock(AbstractItemNetwork.class);
        var filter = mock(ItemFilter.class);
        var output = mock(Block.class);
        var target = mock(Block.class);
        var stack = mock(ItemStack.class);
        var knownInventories = new HashMap<org.bukkit.Location, org.bukkit.inventory.Inventory>();
        when(network.getItemFilter(output)).thenReturn(filter);
        when(stack.getType()).thenReturn(Material.DIAMOND);
        when(filter.test(stack)).thenReturn(false);

        assertSame(stack, CargoUtils.insert(network, knownInventories, output, target, false, stack));

        verify(filter).test(stack);
        verify(stack, never()).getItemMeta();
        verify(stack, never()).hasItemMeta();
        verify(stack, never()).getAmount();
        verifyNoInteractions(target);
        org.junit.jupiter.api.Assertions.assertTrue(knownInventories.isEmpty());
    }

    @Test
    void manyRejectedTargetsNeverReadMetadata() {
        var network = mock(AbstractItemNetwork.class);
        var filter = mock(ItemFilter.class);
        var output = mock(Block.class);
        var target = mock(Block.class);
        var stack = mock(ItemStack.class);
        when(network.getItemFilter(output)).thenReturn(filter);
        when(stack.getType()).thenReturn(Material.DIAMOND);

        for (int i = 0; i < 1000; i++) {
            assertSame(stack, CargoUtils.insert(network, new HashMap<>(), output, target, false, stack));
        }
        verify(filter, times(1000)).test(stack);
        verify(stack, never()).getItemMeta();
        verify(stack, never()).hasItemMeta();
        verifyNoInteractions(target);
    }

    @Test
    void acceptedButCancelledTargetKeepsSameRemainingStackAndChecksProtection() {
        var server = org.mockbukkit.mockbukkit.MockBukkit.mock();
        try {
            var network = mock(AbstractItemNetwork.class);
            var filter = mock(ItemFilter.class);
            var output = mock(Block.class);
            var target = mock(Block.class);
            var blockMenu = mock(BlockMenu.class);
            var stack = mock(ItemStack.class);
            var manager = mock(PluginManager.class);
            var loc = new Location(null, 4, 64, 5);
            var inventory = mock(org.bukkit.inventory.Inventory.class);
            when(blockMenu.toInventory()).thenReturn(inventory);
            when(target.getLocation()).thenReturn(loc);
            when(network.getItemFilter(output)).thenReturn(filter);
            when(filter.test(stack)).thenReturn(true);
            when(stack.getType()).thenReturn(Material.DIAMOND);
            when(stack.hasItemMeta()).thenReturn(true);
            when(stack.getAmount()).thenReturn(17);
            org.mockito.Mockito.doAnswer(call -> {
                        ((CargoInsertEvent) call.getArgument(0)).setCancelled(true);
                        return null;
                    })
                    .when(manager)
                    .callEvent(org.mockito.ArgumentMatchers.any(CargoInsertEvent.class));

            try (var storage = mockStatic(StorageCacheUtils.class);
                    var bukkit = mockStatic(Bukkit.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
                storage.when(() -> StorageCacheUtils.getMenu(loc)).thenReturn(blockMenu);
                bukkit.when(Bukkit::getPluginManager).thenReturn(manager);
                assertSame(stack, CargoUtils.insert(network, new HashMap<>(), output, target, false, stack));
                verify(manager).callEvent(org.mockito.ArgumentMatchers.any(CargoInsertEvent.class));
                verify(blockMenu, never()).getPreset();
                verify(stack).getItemMeta();
                verify(stack, never()).setAmount(org.mockito.ArgumentMatchers.anyInt());
            }
        } finally {
            org.mockbukkit.mockbukkit.MockBukkit.unmock();
        }
    }
}
