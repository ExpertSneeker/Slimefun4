package io.github.thebusybiscuit.slimefun4.implementation.listeners;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.bakedlibs.dough.protection.Interaction;
import io.github.thebusybiscuit.slimefun4.api.events.SlimefunBlockBreakEvent;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import javax.annotation.Nullable;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** Plants that lose their physical block immediately on support removal and are not in sensitive_materials. */
record StoredPlant(
        Block block, SlimefunBlockData data, @Nullable SlimefunItem item) {
    @Nullable static StoredPlant find(Block block) {
        var type = block.getType();
        if (type != Material.WITHER_ROSE && type != Material.FERN) {
            return null;
        }
        var data = StorageCacheUtils.getBlock(block.getLocation());
        if (data == null) {
            return null;
        }
        var item = SlimefunItem.getById(data.getSfId());
        if (item != null && item.useVanillaBlockBreaking()) {
            return null;
        }
        return new StoredPlant(block, data, item);
    }

    boolean isCurrent() {
        return item != null
                && data.isDataLoaded()
                && !data.isPendingRemove()
                && block.getType() == item.getItem().getType()
                && data == StorageCacheUtils.getBlock(block.getLocation());
    }

    boolean authorize(Player player, ItemStack tool) {
        if (!isCurrent()
                || !Slimefun.getProtectionManager()
                        .hasPermission(player, block.getLocation(), Interaction.BREAK_BLOCK)) {
            return false;
        }
        var event = new SlimefunBlockBreakEvent(player, tool, block, item);
        Bukkit.getPluginManager().callEvent(event);
        return !event.isCancelled() && isCurrent();
    }
}
