package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import com.xzavier0722.mc.plugin.slimefun4.storage.util.LocationUtils;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;

/**
 * {@link SlimefunChunkData} 是 Slimefun 中用于存储区块内所有方块数据的容器类。
 */
public class SlimefunChunkData extends ADataContainer {
    private static final SlimefunBlockData INVALID_BLOCK_DATA = new SlimefunBlockData(
            new Location(Bukkit.getWorlds().get(0), Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE),
            "INVALID_BLOCK_DATA_SF_KEY");
    private final UUID worldId;
    private final int chunkX;
    private final int chunkZ;
    private final Map<String, SlimefunBlockData> sfBlocks;
    /**
     * 库里有记录、但这次没有载入成方块数据的位置（ID 当前未注册等），值为库里的 sf_id。
     * 这些位置上的持久化行仍然存在；在此放置新方块会与旧行同主键，写库被忽略，所以要先拦下。
     */
    private final Map<String, String> unloadedRecords;
    /**
     * 本区块是作为新生成区块载入的，没有读库；库里若残留旧行，缓存看不到。
     */
    private volatile boolean recordsNotRead;

    @ParametersAreNonnullByDefault
    SlimefunChunkData(Chunk chunk) {
        super(LocationUtils.getChunkKey(chunk));
        worldId = chunk.getWorld().getUID();
        chunkX = chunk.getX();
        chunkZ = chunk.getZ();
        sfBlocks = new ConcurrentHashMap<>();
        unloadedRecords = new ConcurrentHashMap<>();
    }

    /**
     * Resolves this data container's world on demand without retaining it.
     *
     * @return the currently loaded world that owns this container
     * @throws IllegalStateException if the world that owns this container is no longer loaded
     */
    @Nonnull
    public World getWorld() {
        var world = Bukkit.getWorld(worldId);
        if (world == null) {
            throw new IllegalStateException("The world for chunk data " + getKey() + " is no longer loaded");
        }
        return world;
    }

    /**
     * Resolves this data container's chunk on demand. Calling this method may synchronously load the chunk, so it must
     * only be called from the server thread.
     *
     * @return the currently loaded world's chunk at this container's coordinates
     * @throws IllegalStateException if called asynchronously or if the owning world is no longer loaded
     */
    @Nonnull
    public Chunk getChunk() {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Chunk data must be resolved from the server thread");
        }
        return getWorld().getChunkAt(chunkX, chunkZ);
    }

    @Nonnull
    @ParametersAreNonnullByDefault
    public SlimefunBlockData createBlockData(Location l, String sfId) {
        var lKey = LocationUtils.getLocKey(l);
        if (getBlockCacheInternal(lKey) != null) {
            throw new IllegalStateException("There already a block in this location: " + lKey);
        }
        var re = new SlimefunBlockData(l, sfId);
        re.setIsDataLoaded(true);
        sfBlocks.put(lKey, re);

        var preset = BlockMenuPreset.getPreset(sfId);
        if (preset != null) {
            re.setBlockMenu(new BlockMenu(preset, l));
        }

        Slimefun.getDatabaseManager().getBlockDataController().saveNewBlock(re);

        return re;
    }

    @Nullable @ParametersAreNonnullByDefault
    public SlimefunBlockData getBlockData(Location l) {
        checkData();
        return getBlockCacheInternal(LocationUtils.getLocKey(l));
    }

    @Nullable @ParametersAreNonnullByDefault
    public SlimefunBlockData removeBlockData(Location l) {
        var lKey = LocationUtils.getLocKey(l);
        var re = removeBlockDataCacheInternal(lKey);
        if (re == null) {
            if (isDataLoaded()) {
                return null;
            }
            sfBlocks.put(lKey, INVALID_BLOCK_DATA);
        }
        Slimefun.getDatabaseManager().getBlockDataController().removeBlockDirectly(l, re == null ? null : re.getSfId());
        return re;
    }

    void putUnloadedRecordInternal(String lKey, String sfId) {
        unloadedRecords.put(lKey, sfId);
    }

    void removeUnloadedRecordInternal(String lKey) {
        unloadedRecords.remove(lKey);
    }

    @Nullable String getUnloadedRecordInternal(String lKey) {
        return unloadedRecords.get(lKey);
    }

    int getUnloadedRecordCount() {
        return unloadedRecords.size();
    }

    void setRecordsNotRead(boolean value) {
        recordsNotRead = value;
    }

    boolean isRecordsNotRead() {
        return recordsNotRead;
    }

    void addBlockCacheInternal(SlimefunBlockData data, boolean override) {
        if (override) {
            sfBlocks.put(data.getKey(), data);
        } else {
            sfBlocks.putIfAbsent(data.getKey(), data);
        }
    }

    SlimefunBlockData getBlockCacheInternal(String lKey) {
        var re = sfBlocks.get(lKey);
        return re == INVALID_BLOCK_DATA ? null : re;
    }

    Set<SlimefunBlockData> getAllCacheInternal() {
        var re = new HashSet<>(sfBlocks.values());
        re.removeIf(v -> v == INVALID_BLOCK_DATA);
        return re;
    }

    void removeAllCacheInternal() {
        sfBlocks.clear();
        unloadedRecords.clear();
    }

    boolean hasBlockCache(String lKey) {
        return sfBlocks.containsKey(lKey);
    }

    SlimefunBlockData removeBlockDataCacheInternal(String lKey) {
        var re = isDataLoaded() ? sfBlocks.remove(lKey) : sfBlocks.put(lKey, INVALID_BLOCK_DATA);
        return re == INVALID_BLOCK_DATA ? null : re;
    }

    /** 写库回调可能晚于拆机、同格再放。只有原来的对象才能被撤销，即使新机器 ID 完全相同。 */
    boolean removeFailedPlacement(SlimefunBlockData placed) {
        var key = placed.getKey();
        if (sfBlocks.get(key) != placed) {
            return false;
        }
        return isDataLoaded() ? sfBlocks.remove(key, placed) : sfBlocks.replace(key, placed, INVALID_BLOCK_DATA);
    }

    @ParametersAreNonnullByDefault
    public void setData(String key, String val) {
        checkData();
        setCacheInternal(key, val, true);
        Slimefun.getDatabaseManager().getBlockDataController().scheduleDelayedChunkDataUpdate(this, key);
    }

    @ParametersAreNonnullByDefault
    public void removeData(String key) {
        if (removeCacheInternal(key) != null) {
            Slimefun.getDatabaseManager().getBlockDataController().scheduleDelayedChunkDataUpdate(this, key);
        }
    }

    public Set<SlimefunBlockData> getAllBlockData() {
        return getAllCacheInternal();
    }

    @Override
    protected void setIsDataLoaded(boolean isDataLoaded) {
        super.setIsDataLoaded(isDataLoaded);
        if (isDataLoaded) {
            sfBlocks.entrySet().removeIf(entry -> entry.getValue() == INVALID_BLOCK_DATA);
        }
    }
}
