package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import city.norain.slimefun4.api.menu.UniversalMenu;
import city.norain.slimefun4.api.menu.UniversalMenuPreset;
import city.norain.slimefun4.utils.InventoryUtil;
import city.norain.slimefun4.utils.StringUtil;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.IDataSourceAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.callback.IAsyncReadCallback;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataScope;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataType;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.FieldKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.ScopeKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.attributes.UniversalBlock;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.attributes.UniversalDataTrait;
import com.xzavier0722.mc.plugin.slimefun4.storage.event.SlimefunChunkDataLoadEvent;
import com.xzavier0722.mc.plugin.slimefun4.storage.task.DelayedSavingLooperTask;
import com.xzavier0722.mc.plugin.slimefun4.storage.task.DelayedTask;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.DataUtils;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.InvSnapshot;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.InvStorageUtils;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.LocationUtils;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.bakedlibs.dough.blocks.BlockPosition;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import me.mrCookieSlime.Slimefun.api.item_transport.ItemTransportFlow;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * 方块数据控制器
 * <p>
 * 用于管理区块中的 Slimefun 方块数据
 * <p>
 * {@link SlimefunBlockData}
 * {@link SlimefunUniversalData}
 *
 * @author Xzavier0722
 * @author NoRainCity
 */
public class BlockDataController extends ADataController {
    /**
     * 延迟写数据任务队列
     */
    private final Map<LinkedKey, DelayedTask> delayedWriteTasks;
    /**
     * 区块数据缓存
     */
    private final Map<String, SlimefunChunkData> loadedChunk;
    /**
     * 通用数据缓存
     */
    private final Map<UUID, SlimefunUniversalData> loadedUniversalData;

    private final Map<BlockPosition, UUID> universalBlockLocationCache;
    /**
     * 方块物品栏快照
     */
    private final Map<String, InvSnapshot> invSnapshots;

    /** 写库失败、需要在下一次保存时重写的物品栏槽位 */
    private final Map<String, Set<Integer>> failedInvSlots = new ConcurrentHashMap<>();

    /** 包括量子存储数量在内，方块字段也必须在停服前补写。键绑定具体实例，旧任务不能碰同格新机。 */
    private record FailedField(SlimefunBlockData block, String key) {}

    private final Set<FailedField> failedFields = ConcurrentHashMap.newKeySet();

    /** 停服时写线程交来的主线程收尾工作，见 {@link #onShutdownWait()} */
    private final ConcurrentLinkedQueue<Runnable> shutdownSyncTasks = new ConcurrentLinkedQueue<>();

    /** 拆除后没能删掉的方块记录，见 {@link PendingBlockDeletes} */
    private PendingBlockDeletes pendingDeletes;

    /** 正在排队或等待重试删除的待删位置，避免区块多次载入时重复排出多条重试 */
    private final Set<String> retryingDeletes = ConcurrentHashMap.newKeySet();
    /**
     * 全局控制器加载数据锁
     *
     * {@link ScopedLock}
     */
    private final ScopedLock lock;
    /**
     * 延时加载模式标志
     */
    private boolean enableDelayedSaving = false;

    private int delayedSecond = 0;
    private BukkitTask looperTask;
    /**
     * 区块数据加载模式
     * {@link ChunkDataLoadMode}
     */
    private ChunkDataLoadMode chunkDataLoadMode;

    /**
     * 初始化加载中标志
     */
    BlockDataController() {
        super(DataType.BLOCK_STORAGE);
        delayedWriteTasks = new ConcurrentHashMap<>();
        loadedChunk = new ConcurrentHashMap<>();
        loadedUniversalData = new ConcurrentHashMap<>();
        universalBlockLocationCache = new ConcurrentHashMap<>();
        invSnapshots = new ConcurrentHashMap<>();
        lock = new ScopedLock();
    }

    /**
     * 初始化数据控制器
     *
     * @param dataAdapter    使用的 {@link IDataSourceAdapter}
     * @param maxReadThread  最大数据库读线程数
     * @param maxWriteThread 最大数据库写线程数
     */
    @Override
    public void init(IDataSourceAdapter<?> dataAdapter, int maxReadThread, int maxWriteThread) {
        super.init(dataAdapter, maxReadThread, maxWriteThread);
        this.pendingDeletes =
                new PendingBlockDeletes(Path.of("data-storage", "Slimefun", "block-storage-pending-deletes.tsv"));
        this.chunkDataLoadMode = Slimefun.getDatabaseManager().getChunkDataLoadMode();
        initLoadData();
    }

    /**
     * 初始化加载数据
     */
    private void initLoadData() {
        switch (chunkDataLoadMode) {
            case LOAD_WITH_CHUNK -> loadLoadedChunks();
            case LOAD_ON_STARTUP -> loadLoadedWorlds();
        }

        Bukkit.getScheduler().runTaskLater(Slimefun.instance(), this::loadUniversalRecord, 1);
    }

    /**
     * 加载所有服务器已加载的世界中的数据
     */
    private void loadLoadedWorlds() {
        Bukkit.getScheduler()
                .runTaskLater(
                        Slimefun.instance(),
                        () -> {
                            for (var world : Bukkit.getWorlds()) {
                                loadWorld(world);
                            }
                        },
                        1);
    }

    /**
     * 加载所有服务器已加载的世界区块中的数据
     */
    private void loadLoadedChunks() {
        Bukkit.getScheduler()
                .runTaskLater(
                        Slimefun.instance(),
                        () -> {
                            for (var world : Bukkit.getWorlds()) {
                                for (var chunk : world.getLoadedChunks()) {
                                    loadChunk(chunk, false, true);
                                }
                            }
                        },
                        1);
    }

    /**
     * 初始化延时加载任务
     *
     * @param p               插件实例
     * @param delayedSecond   首次执行延时
     * @param forceSavePeriod 强制保存周期
     */
    public void initDelayedSaving(Plugin p, int delayedSecond, int forceSavePeriod) {
        checkDestroy();
        if (delayedSecond < 1 || forceSavePeriod < 1) {
            throw new IllegalArgumentException("save period second must be greater than 0!");
        }
        enableDelayedSaving = true;
        this.delayedSecond = delayedSecond;
        looperTask = Bukkit.getScheduler()
                .runTaskTimerAsynchronously(
                        p,
                        new DelayedSavingLooperTask(
                                forceSavePeriod, () -> new HashMap<>(delayedWriteTasks), delayedWriteTasks::remove),
                        20,
                        20);
    }

    public boolean isDelayedSavingEnabled() {
        return enableDelayedSaving;
    }

    public void setDelayedSavingEnable(boolean isEnable) {
        enableDelayedSaving = isEnable;
    }

    /**
     * 在指定位置创建一个新的 Slimefun 方块数据
     *
     * @param l    Slimefun 方块位置 {@link Location}
     * @param sfId Slimefun 物品 ID {@link SlimefunItem#getId()}
     * @return 方块数据, {@link SlimefunBlockData}
     */
    @Nonnull
    public SlimefunBlockData createBlock(Location l, String sfId) {
        checkDestroy();
        var sfItem = SlimefunItem.getById(sfId);

        if (sfItem instanceof UniversalBlock) {
            throw new IllegalArgumentException("Cannot create normal block data on UniversalBlock!");
        }

        var unloaded = getUnloadedRecordId(l);
        if (unloaded != null) {
            throw new IllegalStateException("Refusing to create block " + sfId + " at " + LocationUtils.getLocKey(l)
                    + ": an unloaded stored record (" + unloaded + ") already occupies this location");
        }

        var re = getChunkDataCache(l.getChunk(), true).createBlockData(l, sfId);
        if (Slimefun.getRegistry().getTickerBlocks().contains(sfId)) {
            Slimefun.getTickerTask().enableTicker(l);
        }
        return re;
    }

    /**
     * 创建一个新的 Slimefun 通用数据
     * <br/>
     * 提供一个可供读写的 KV 存储 Map
     *
     * @param sfId Slimefun 物品 ID {@link SlimefunItem#getId()}
     * @return 通用数据, {@link SlimefunUniversalData}
     */
    @Nonnull
    public SlimefunUniversalData createUniversalData(String sfId) {
        return createUniversalData(UUID.randomUUID(), sfId);
    }

    /**
     * 创建一个新的 Slimefun 通用数据
     * 提供一个可供读写的 KV 存储 Map
     *
     * @param uuid 通用数据的识别 UUID
     * @param sfId Slimefun 物品 ID {@link SlimefunItem#getId()}
     * @return 通用数据, {@link SlimefunUniversalData}
     */
    @Nonnull
    public SlimefunUniversalData createUniversalData(UUID uuid, String sfId) {
        checkDestroy();

        if (getUniversalDataFromCache(uuid) != null || getUniversalData(uuid) != null) {
            throw new IllegalArgumentException("A universal data with this UUID already exists: " + uuid);
        }

        var uniData = new SlimefunUniversalData(uuid, sfId);

        uniData.setIsDataLoaded(true);

        loadedUniversalData.put(uuid, uniData);

        Slimefun.getDatabaseManager().getBlockDataController().saveUniversalData(uniData);

        return uniData;
    }

    /**
     * 在指定位置创建一个新的 Slimefun 通用方块数据
     *
     * @param l    Slimefun 方块位置 {@link Location}
     * @param sfId Slimefun 物品 ID {@link SlimefunItem#getId()}
     * @return 通用方块数据, {@link SlimefunUniversalBlockData}
     */
    @Nonnull
    @ParametersAreNonnullByDefault
    public SlimefunUniversalBlockData createUniversalBlock(Location l, String sfId) {
        checkDestroy();

        var uuid = UUID.randomUUID();
        var uniData = new SlimefunUniversalBlockData(uuid, sfId, l);

        uniData.setIsDataLoaded(true);

        uniData.initTraits();

        loadedUniversalData.put(uuid, uniData);

        // Saving the parent clears delayed writes for this UUID, including its initial location.
        saveUniversalData(uniData);
        uniData.initLastPresent();
        universalBlockLocationCache.put(new BlockPosition(l), uniData.getUUID());

        var preset = UniversalMenuPreset.getPreset(sfId);
        if (preset != null) {
            uniData.setMenu(new UniversalMenu(preset, uuid, l));
        }

        if (Slimefun.getRegistry().getTickerBlocks().contains(sfId)) {
            Slimefun.getTickerTask().enableTicker(l, uuid);
        }

        if (Slimefun.getBlockDataService().isTileEntity(l.getBlock().getType())) {
            Slimefun.getBlockDataService().updateUniversalDataUUID(l.getBlock(), uniData.getKey());
        }

        return uniData;
    }

    void saveNewBlock(SlimefunBlockData placed) {
        var l = placed.getLocation();
        var sfId = placed.getSfId();
        var lKey = placed.getKey();

        var key = new RecordKey(DataScope.BLOCK_RECORD);
        // key.addCondition(FieldKey.LOCATION, lKey);

        var data = new RecordSet();
        data.put(FieldKey.LOCATION, lKey);
        data.put(FieldKey.CHUNK, LocationUtils.getChunkKey(l));
        data.put(FieldKey.SLIMEFUN_ID, sfId);

        var scopeKey = new LocationKey(DataScope.NONE, l);
        removeDelayedDataUpdates(scopeKey); // Shouldn't have.. But for safe..
        scheduleWriteTask(
                scopeKey,
                key,
                () -> {
                    if (!insertIfAbsent(key, data)) {
                        onNewBlockNotPersisted(placed, "库中该位置已有记录");
                    }
                },
                true,
                error -> onNewBlockNotPersisted(placed, "写库出错: " + error));
    }

    /**
     * 新方块的主记录没有写进库（同位置已有旧行，或数据库被锁且重试用尽等写库错误）。此时缓存里的方块重启后不会存在，
     * 继续运行只会让玩家以为机器正常，所以撤销这次放置：方块恢复为空气，机器物品和菜单内容原地掉落，
     * 库里的旧行原样保留，供人工复核。
     */
    private void onNewBlockNotPersisted(SlimefunBlockData placed, String reason) {
        var l = placed.getLocation();
        var lKey = placed.getKey();
        var sfId = placed.getSfId();
        String stored = null;
        try {
            var q = new RecordKey(DataScope.BLOCK_RECORD);
            q.addField(FieldKey.SLIMEFUN_ID);
            q.addCondition(FieldKey.LOCATION, lKey);
            var rows = getData(q);
            stored = rows.isEmpty() ? null : rows.get(0).get(FieldKey.SLIMEFUN_ID);
        } catch (Throwable ignored) {
            // 只用于日志
        }
        String finalStored = stored;
        runSyncOrDefer(() -> {
            var chunkData = loadedChunk.get(LocationUtils.getChunkKey(l));
            if (chunkData == null || !chunkData.removeFailedPlacement(placed)) {
                logger.log(Level.SEVERE, "略过旧放置的撤销，原实例已离开缓存，需核验: {0} {1}（{2}）", new Object[] {sfId, lKey, reason});
                return;
            }
            if (finalStored != null) {
                chunkData.putUnloadedRecordInternal(lKey, finalStored);
            }
            clearBlockCacheAndTasks(placed);
            var block = l.getBlock();
            var menu = placed.getBlockMenu();
            if (menu != null) {
                var slots = new java.util.TreeSet<Integer>();
                for (int i : menu.getPreset().getSlotsAccessedByItemTransport(ItemTransportFlow.INSERT)) {
                    slots.add(i);
                }
                for (int i : menu.getPreset().getSlotsAccessedByItemTransport(ItemTransportFlow.WITHDRAW)) {
                    slots.add(i);
                }
                menu.dropItems(l, slots.stream().mapToInt(Integer::intValue).toArray());
            }
            var sfItem = SlimefunItem.getById(sfId);
            block.setType(Material.AIR);
            if (sfItem != null) {
                l.getWorld()
                        .dropItemNaturally(
                                l.clone().add(0.5, 0.5, 0.5), sfItem.getItem().clone());
            }
            logger.log(Level.SEVERE, "新方块未能写入数据库，已撤销放置: {0} {1}（{2}；库中该位置现有记录: {3}）", new Object[] {
                sfId, lKey, reason, finalStored
            });
        });
    }

    /**
     * 查询某位置上是否有不会被载入的持久化方块记录。
     * 两种情况：区块载入时遇到的 ID 未注册的旧行；区块按新生成载入、没有读库时库里残留的行。
     * 有则返回库里的 sf_id，应拒绝在此放置新的 Slimefun 方块。
     *
     * @param l 位置
     * @return 库中旧记录的 sf_id；没有则为 null
     */
    @Nullable public String getUnloadedRecordId(@Nonnull Location l) {
        checkDestroy();
        var lKey = LocationUtils.getLocKey(l);
        var pending = pendingDeletes == null ? null : pendingDeletes.get(lKey);
        if (pending != null) {
            return pending.sfId();
        }
        var chunkData = getChunkDataCache(l, false);
        if (chunkData != null) {
            var known = chunkData.getUnloadedRecordInternal(lKey);
            if (known != null) {
                return known;
            }
            if (!chunkData.isRecordsNotRead() && chunkData.isDataLoaded()) {
                return null;
            }
            if (chunkData.getBlockCacheInternal(lKey) != null) {
                return null;
            }
        }

        // 区块没有读过库：按主键查一次
        var q = new RecordKey(DataScope.BLOCK_RECORD);
        q.addField(FieldKey.SLIMEFUN_ID);
        q.addCondition(FieldKey.LOCATION, lKey);
        var rows = getData(q);
        if (rows.isEmpty()) {
            return null;
        }
        var stored = rows.get(0).get(FieldKey.SLIMEFUN_ID);
        if (chunkData != null) {
            chunkData.putUnloadedRecordInternal(lKey, stored);
        }
        return stored;
    }

    /**
     * 立即计划保存一个通用数据
     *
     * @param universalData 欲写入数据库保存的通用数据
     */
    void saveUniversalData(SlimefunUniversalData universalData) {
        var uuid = universalData.getKey();
        var sfId = universalData.getSfId();
        var traitsStr = StringUtil.getTraitsStr(universalData.getTraits());

        var key = new RecordKey(DataScope.UNIVERSAL_RECORD);

        var data = new RecordSet();
        data.put(FieldKey.UNIVERSAL_UUID, uuid);
        data.put(FieldKey.SLIMEFUN_ID, sfId);
        data.put(FieldKey.UNIVERSAL_TRAITS, traitsStr);

        var scopeKey = new UUIDKey(DataScope.NONE, uuid);
        removeDelayedDataUpdates(scopeKey); // Shouldn't have.. But for safe..
        scheduleWriteTask(scopeKey, key, data, true);
    }

    /**
     * 移除指定位置上的 Slimefun 数据
     *
     * @param l 位置 {@link Location}
     */
    public void removeBlock(Location l) {
        checkDestroy();

        var removed = getChunkDataCache(l.getChunk(), true).removeBlockData(l);

        if (removed == null) {
            removeUniversalBlockData(l);

            return;
        }
        // fix issue # 992 # 1099
        invSnapshots.remove(removed.getKey());
        failedInvSlots.remove(removed.getKey());

        if (!removed.isDataLoaded()) {
            return;
        }

        if (Slimefun.getRegistry().getTickerBlocks().contains(removed.getSfId())) {
            Slimefun.getTickerTask().disableTicker(l);
        }

        var menu = removed.getBlockMenu();
        if (menu != null) {
            menu.lock();
        }
    }

    /**
     * 移除指定位置上的 Slimefun 方块数据
     *
     * @param l 位置 {@link Location}
     */
    public void removeBlockData(Location l) {
        checkDestroy();

        var removed = getChunkDataCache(l.getChunk(), true).removeBlockData(l);

        if (removed == null || !removed.isDataLoaded()) {
            return;
        }

        var menu = removed.getBlockMenu();
        if (menu != null) {
            InventoryUtil.closeInventory(menu.toInventory());
        }

        if (Slimefun.getRegistry().getTickerBlocks().contains(removed.getSfId())) {
            Slimefun.getTickerTask().disableTicker(l);
        }
    }

    /**
     * 移除指定位置对应的可能存在的 Slimefun 通用方块数据
     *
     * @param l {@link Location} 位置
     */
    public void removeUniversalBlockData(Location l) {
        checkDestroy();

        var toRemove = getUniversalBlockDataFromCache(l);

        if (toRemove.isEmpty()) {
            return;
        }

        removeUniversalBlockData(toRemove.get().getUUID());
    }

    /**
     * 移除指定 UUID 对应的 Slimefun 通用方块数据
     *
     * @param uuid 通用方块数据识别符
     */
    public void removeUniversalBlockData(UUID uuid) {
        checkDestroy();

        var toRemove = loadedUniversalData.get(uuid);

        if (toRemove == null) {
            return;
        }

        if (!toRemove.isDataLoaded()) {
            return;
        }

        toRemove.setPendingRemove(true);

        if (toRemove instanceof SlimefunUniversalBlockData ubd) {
            ubd.setPendingRemove(true);

            var menu = ubd.getMenu();
            if (menu != null) {
                menu.lock();
            }

            removeUniversalBlockDirectly(uuid);

            if (Slimefun.getRegistry().getTickerBlocks().contains(toRemove.getSfId())) {
                Slimefun.getTickerTask().disableTicker(ubd.getLastPresent().toLocation());
            }
        }

        loadedUniversalData.remove(uuid);

        if (toRemove instanceof SlimefunUniversalBlockData ubd) {
            //            universalBlockLocationCache.remove(ubd.getLastPresent());
            if (ubd.getLastPresent() != null) {
                universalBlockLocationCache.remove(ubd.getLastPresent());
            }
        }
    }

    void removeBlockDirectly(Location l) {
        removeBlockDirectly(l, null);
    }

    void removeBlockDirectly(Location l, @Nullable String sfId) {
        checkDestroy();
        var scopeKey = new LocationKey(DataScope.NONE, l);
        removeDelayedDataUpdates(scopeKey);

        var lKey = LocationUtils.getLocKey(l);
        var key = new RecordKey(DataScope.BLOCK_RECORD);
        key.addCondition(FieldKey.LOCATION, lKey);
        scheduleDeleteTask(scopeKey, key, true, error -> onBlockDeleteFailed(l, lKey, sfId, error));
    }

    /** 库中某位置方块记录的 ID 与内容指纹（主记录、全部数据、全部物品栏），没有记录时为 null */
    private record RowSnapshot(String sfId, String fingerprint, String dump) {}

    @Nullable private RowSnapshot readRow(String lKey) {
        var q = new RecordKey(DataScope.BLOCK_RECORD);
        q.addField(FieldKey.SLIMEFUN_ID);
        q.addCondition(FieldKey.LOCATION, lKey);
        var rec = getData(q);
        if (rec.isEmpty()) {
            return null;
        }
        var sfId = rec.get(0).get(FieldKey.SLIMEFUN_ID);
        var parts = new ArrayList<String>();
        var d = new RecordKey(DataScope.BLOCK_DATA);
        d.addField(FieldKey.DATA_KEY);
        d.addField(FieldKey.DATA_VALUE);
        d.addCondition(FieldKey.LOCATION, lKey);
        getData(d).forEach(r -> parts.add("d:" + r.get(FieldKey.DATA_KEY) + "=" + r.get(FieldKey.DATA_VALUE)));
        var inv = new RecordKey(DataScope.BLOCK_INVENTORY);
        inv.addField(FieldKey.INVENTORY_SLOT);
        inv.addField(FieldKey.INVENTORY_ITEM);
        inv.addCondition(FieldKey.LOCATION, lKey);
        getData(inv)
                .forEach(r -> parts.add("i:" + r.get(FieldKey.INVENTORY_SLOT) + "=" + r.get(FieldKey.INVENTORY_ITEM)));
        parts.sort(null);
        var dump = sfId + "|" + String.join("|", parts);
        try {
            var md = MessageDigest.getInstance("SHA-256");
            var hex = new StringBuilder();
            for (byte b : md.digest(dump.getBytes(StandardCharsets.UTF_8))) {
                hex.append(String.format("%02x", b));
            }
            return new RowSnapshot(sfId, hex.toString(), dump);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * 拆除后删库失败（数据库长时间被锁等）。库里会留下已拆方块的记录：不处理的话，重启后它会被载入成“幽灵方块”，
     * 再在此处放方块会按幽灵掉落一次机器物品，造成复制。
     * 所以先把这一行记进 {@link PendingBlockDeletes}（落盘，停服、崩溃后仍在），在此期间拒绝在这格放 Slimefun 方块；
     * 然后每 60 秒重试删除，核对 ID 和行指纹一致才删。重启后由载入区块时继续处理。
     */
    private void onBlockDeleteFailed(Location l, String lKey, @Nullable String sfId, Throwable error) {
        String status = PendingBlockDeletes.PENDING;
        String storedId = sfId == null ? PendingBlockDeletes.UNKNOWN : sfId;
        String fingerprint = PendingBlockDeletes.UNKNOWN;
        try {
            var row = readRow(lKey);
            if (row == null) {
                logger.log(Level.WARNING, "拆除时删库报错，但库里已没有该记录: {0}（{1}）", new Object[] {lKey, error});
                return;
            }
            fingerprint = row.fingerprint();
            if (sfId != null && !sfId.equals(row.sfId())) {
                status = PendingBlockDeletes.MANUAL;
            }
            storedId = row.sfId();
        } catch (Throwable t) {
            status = PendingBlockDeletes.MANUAL;
        }
        var entry = new PendingBlockDeletes.Entry(
                lKey, LocationUtils.getChunkKey(l), storedId, fingerprint, System.currentTimeMillis(), status);
        pendingDeletes.put(entry);
        if (entry.isManual()) {
            logger.log(Level.SEVERE, "拆除未能写入数据库，且无法确认库中记录归属，需人工核验: {0}（拆除的是 {1}，库中是 {2}；{3}）", new Object[] {
                lKey, sfId, storedId, error
            });
            return;
        }
        logger.log(Level.SEVERE, "拆除未能写入数据库，已记入待删清单，60 秒后重试删除: {0} {1}（{2}）", new Object[] {lKey, storedId, error});
        Slimefun.runSync(() -> retryPendingDelete(entry), 1200L);
    }

    /** 核对后删除待删清单里的一行：库中仍是同一 ID、同一指纹才删，删前把整行内容写进归档 */
    private void retryPendingDelete(PendingBlockDeletes.Entry entry) {
        if (destroyed() || !pendingDeletes.isCurrent(entry)) {
            return;
        }
        if (!retryingDeletes.add(entry.lKey())) {
            return;
        }
        var l = LocationUtils.toLocation(entry.lKey());
        var scopeKey = new LocationKey(DataScope.NONE, l);
        var key = new RecordKey(DataScope.BLOCK_RECORD);
        key.addCondition(FieldKey.LOCATION, entry.lKey());
        key.addCondition(FieldKey.SLIMEFUN_ID, entry.sfId());
        scheduleWriteTask(
                scopeKey,
                key,
                () -> {
                    if (!pendingDeletes.isCurrent(entry)) {
                        retryingDeletes.remove(entry.lKey());
                        return;
                    }
                    var row = readRow(entry.lKey());
                    if (row == null) {
                        pendingDeletes.remove(entry.lKey());
                        clearUnloadedMark(l, entry.lKey());
                        retryingDeletes.remove(entry.lKey());
                        logger.log(Level.INFO, "待删记录已不在库中，移出清单: {0}", entry.lKey());
                        return;
                    }
                    if (!row.sfId().equals(entry.sfId()) || !row.fingerprint().equals(entry.fingerprint())) {
                        pendingDeletes.put(entry.withStatus(PendingBlockDeletes.MANUAL));
                        retryingDeletes.remove(entry.lKey());
                        logger.log(Level.SEVERE, "待删记录与取证时不一致，不删除，需人工核验: {0}（清单 {1}，库中 {2}）", new Object[] {
                            entry.lKey(), entry.sfId(), row.sfId()
                        });
                        return;
                    }
                    pendingDeletes.archive(
                            entry.lKey(),
                            row.fingerprint(),
                            System.currentTimeMillis() + "\t" + entry.lKey() + "\t" + row.fingerprint() + "\t"
                                    + row.dump());
                    deleteDataDirectly(key);
                    pendingDeletes.remove(entry.lKey());
                    clearUnloadedMark(l, entry.lKey());
                    retryingDeletes.remove(entry.lKey());
                    logger.log(Level.WARNING, "已删除拆除后残留的方块记录: {0} {1}", new Object[] {entry.lKey(), entry.sfId()});
                },
                true,
                error -> {
                    retryingDeletes.remove(entry.lKey());
                    logger.log(Level.SEVERE, "重试删除失败，60 秒后再试: {0}（{1}）", new Object[] {entry.lKey(), error});
                    Slimefun.runSync(() -> retryPendingDelete(entry), 1200L);
                });
    }

    private void clearUnloadedMark(Location l, String lKey) {
        var chunkData = loadedChunk.get(LocationUtils.getChunkKey(l));
        if (chunkData != null) {
            chunkData.removeUnloadedRecordInternal(lKey);
        }
    }

    /** 主线程任务：插件正常运行时排进调度器；停服中（调度器已不接受任务）交给 {@link #onShutdownWait()} 执行 */
    private void runSyncOrDefer(Runnable task) {
        var plugin = Slimefun.instance();
        if (plugin != null && plugin.isEnabled()) {
            // 在下一刻之前停服会取消普通同步任务。先入队，让调度器与停服收尾只执行一次。
            shutdownSyncTasks.add(task);
            Slimefun.runSync(() -> {
                if (shutdownSyncTasks.remove(task)) {
                    task.run();
                }
            });
            return;
        }
        if (plugin == null) {
            // 单元测试
            task.run();
            return;
        }
        shutdownSyncTasks.add(task);
    }

    @Override
    protected void onShutdownWait() {
        if (!Bukkit.isPrimaryThread()) {
            return;
        }
        Runnable task;
        while ((task = shutdownSyncTasks.poll()) != null) {
            try {
                task.run();
            } catch (Throwable t) {
                logger.log(Level.SEVERE, "停服时执行收尾任务出错", t);
            }
        }
    }

    void removeUniversalBlockDirectly(UUID uuid) {
        checkDestroy();
        var scopeKey = new UUIDKey(DataScope.NONE, uuid);
        removeDelayedDataUpdates(scopeKey);

        var key = new RecordKey(DataScope.UNIVERSAL_RECORD);
        key.addCondition(FieldKey.UNIVERSAL_UUID, uuid.toString());
        scheduleDeleteTask(scopeKey, key, true);
    }

    /**
     * Get slimefun block data at specific location
     *
     * @param l slimefun block location {@link Location}
     * @return {@link SlimefunBlockData}
     */
    @Nullable @ParametersAreNonnullByDefault
    public SlimefunBlockData getBlockData(Location l) {
        checkDestroy();
        if (chunkDataLoadMode.readCacheOnly()) {
            return getBlockDataFromCache(l);
        }
        var chunkData = getChunkDataCache(l, false);
        // fix issue #935
        if (chunkData != null) {
            var lKey = LocationUtils.getLocKey(l);
            var re = chunkData.getBlockCacheInternal(lKey);
            if (re != null || chunkData.hasBlockCache(lKey) || chunkData.isDataLoaded()) {
                return re;
            }
        }

        return loadBlockData(l);
    }

    private SlimefunBlockData loadBlockData(Location l) {
        var lKey = LocationUtils.getLocKey(l);
        var key = new RecordKey(DataScope.BLOCK_RECORD);
        key.addCondition(FieldKey.LOCATION, lKey);
        key.addField(FieldKey.SLIMEFUN_ID);

        var result = getData(key);
        var re =
                result.isEmpty() ? null : new SlimefunBlockData(l, result.get(0).get(FieldKey.SLIMEFUN_ID));
        if (re != null) {
            // fix issue #935
            SlimefunChunkData chunkData = getChunkDataCache(l, true);
            chunkData.addBlockCacheInternal(re, false);
            re = chunkData.getBlockCacheInternal(lKey);
        }
        return re;
    }

    public CompletableFuture<SlimefunBlockData> getBlockDataAsync(Location l) {
        checkDestroy();
        if (chunkDataLoadMode.readCacheOnly()) {
            return CompletableFuture.completedFuture(getBlockDataFromCache(l));
        }

        var chunkData = getChunkDataCache(l, false);
        // fix issue #935
        if (chunkData != null) {
            var lKey = LocationUtils.getLocKey(l);
            var re = chunkData.getBlockCacheInternal(lKey);
            if (re != null || chunkData.hasBlockCache(lKey) || chunkData.isDataLoaded()) {
                return CompletableFuture.completedFuture(re);
            }
        }
        return CompletableFuture.supplyAsync(() -> loadBlockData(l), this.readExecutor);
    }

    /**
     * Get slimefun block data at specific location asynchronous
     *
     * @param l        slimefun block location {@link Location}
     * @param callback operation when block data fetched {@link IAsyncReadCallback}
     */
    public void getBlockDataAsync(Location l, IAsyncReadCallback<SlimefunBlockData> callback) {
        scheduleReadTask(() -> invokeCallback(callback, getBlockData(l)));
    }

    /**
     * Get slimefun block data at specific location from cache
     *
     * @param l slimefun block location {@link Location}
     * @return {@link SlimefunBlockData}
     */
    public SlimefunBlockData getBlockDataFromCache(Location l) {
        return getBlockDataFromCache(LocationUtils.getChunkKey(l), LocationUtils.getLocKey(l));
    }

    /**
     * 从数据库中获取 {@link SlimefunUniversalData}
     */
    @Nullable public SlimefunUniversalData getUniversalData(@Nonnull UUID uuid) {
        checkDestroy();

        var key = new RecordKey(DataScope.UNIVERSAL_RECORD);
        key.addCondition(FieldKey.UNIVERSAL_UUID, uuid.toString());
        key.addField(FieldKey.SLIMEFUN_ID);
        key.addField(FieldKey.UNIVERSAL_TRAITS);

        var result = getData(key);

        if (result.isEmpty()) {
            return null;
        }

        var traits = StringUtil.getTraitsFromStr(result.get(0).get(FieldKey.UNIVERSAL_TRAITS));

        if (traits.contains(UniversalDataTrait.BLOCK)) {
            var ubd = new SlimefunUniversalBlockData(uuid, result.get(0).get(FieldKey.SLIMEFUN_ID));
            traits.forEach(ubd::addTrait);
            return ubd;
        } else {
            return new SlimefunUniversalData(uuid, result.get(0).get(FieldKey.SLIMEFUN_ID), traits);
        }
    }

    /**
     * Get slimefun universal data
     *
     * @param uuid universal data uuid {@link UUID}
     */
    @Nullable public SlimefunUniversalBlockData getUniversalBlockData(@Nonnull UUID uuid) {
        SlimefunUniversalData universalData = getUniversalData(uuid);

        if (universalData instanceof SlimefunUniversalBlockData ubd) {
            return ubd;
        } else {
            return null;
        }
    }

    /**
     * Get slimefun universal data asynchronous
     *
     * @param uuid     universal data uuid {@link UUID}
     * @param callback operation when block data fetched {@link IAsyncReadCallback}
     */
    public void getUniversalBlockData(@Nonnull UUID uuid, IAsyncReadCallback<SlimefunUniversalBlockData> callback) {
        scheduleReadTask(() -> invokeCallback(callback, getUniversalBlockData(uuid)));
    }

    /**
     * 从缓存中获取 {@link SlimefunUniversalData}
     *
     * @param uuid 通用数据 UUID
     * @return {@link SlimefunUniversalData}
     */
    @Nullable public SlimefunUniversalData getUniversalDataFromCache(@Nonnull UUID uuid) {
        checkDestroy();

        return loadedUniversalData.get(uuid);
    }

    /**
     * Get slimefun universal data from cache
     *
     * @param uuid universal data uuid {@link UUID}
     */
    @Nullable public SlimefunUniversalBlockData getUniversalBlockDataFromCache(@Nonnull UUID uuid) {
        var cache = getUniversalDataFromCache(uuid);

        if (cache instanceof SlimefunUniversalBlockData ubd) {
            return ubd;
        } else {
            return null;
        }
    }

    /**
     * Get slimefun universal data from cache by location
     *
     * @param l Slimefun block location {@link Location}
     */
    public Optional<SlimefunUniversalBlockData> getUniversalBlockDataFromCache(@Nonnull Location l) {
        checkDestroy();

        var pos = new BlockPosition(l);
        var uuid = universalBlockLocationCache.get(pos);
        if (uuid == null) {
            return Optional.empty();
        }

        var data = loadedUniversalData.get(uuid);
        if (data instanceof SlimefunUniversalBlockData ubd) {
            return Optional.of(ubd);
        }

        universalBlockLocationCache.remove(pos, uuid);
        return Optional.empty();
    }

    /**
     * Restore the location of a placed universal block whose record lost it.
     *
     * <p>Only the UUID and Slimefun ID written on the block itself are trusted. Records that
     * point to another location, are linked elsewhere, belong to another ID, are still loading,
     * are being removed or share this position with other data stay untouched. A record whose
     * stored location already names this block is only re-indexed.
     *
     * @param block the clicked or broken block
     * @return the relinked data, or {@code null} when nothing was restored
     */
    @Nullable public SlimefunUniversalBlockData relinkUniversalBlock(@Nonnull Block block) {
        checkDestroy();

        var service = Slimefun.getBlockDataService();
        var uuid = service.peekUniversalDataUUID(block).orElse(null);
        var sfId = service.getBlockData(block).orElse(null);
        if (uuid == null || sfId == null) {
            return null;
        }

        var uniData = getUniversalBlockDataFromCache(uuid);
        if (uniData == null || !uniData.hasTrait(UniversalDataTrait.BLOCK) || !sfId.equals(uniData.getSfId())) {
            return null;
        }

        if (!uniData.isDataLoaded()) {
            StorageCacheUtils.requestLoad(uniData);
            return null;
        }

        var location = block.getLocation();
        var pos = new BlockPosition(location);
        var storedLocation = uniData.getData(UniversalDataTrait.BLOCK.getReservedKey());
        if (uniData.isPendingRemove()
                || (storedLocation != null && !storedLocation.equals(LocationUtils.getLocKey(location)))
                || universalBlockLocationCache.containsKey(pos)
                || universalBlockLocationCache.containsValue(uuid)
                || getBlockDataFromCache(location) != null) {
            return null;
        }

        UniversalMenu menu = uniData.getMenu();
        if (menu != null) {
            menu.lock();
        }

        try {
            uniData.setLastPresent(pos);
            universalBlockLocationCache.put(pos, uuid);

            if (menu != null) {
                menu.update(location);
            }

            if (Slimefun.getRegistry().getTickerBlocks().contains(sfId)) {
                Slimefun.getTickerTask().enableTicker(location, uuid);
            }
        } finally {
            if (menu != null) {
                menu.unlock();
            }
        }

        logger.log(
                Level.INFO, "已按方块标记恢复通用方块位置: {0} {1} {2}", new Object[] {sfId, uuid, LocationUtils.getLocKey(location)
                });
        return uniData;
    }

    /**
     * @deprecated use {@link #move(SlimefunBlockData, Location)} instead
     */
    @Deprecated(forRemoval = true)
    public void setBlockDataLocation(SlimefunBlockData blockData, Location target) {
        move(blockData, target);
    }

    /**
     * Move block data to specific location
     * <p>
     * Similar to original BlockStorage#move.
     *
     * @param data   the block data {@link SlimefunBlockData} need to move
     * @param target move target {@link Location}
     */
    public void move(ASlimefunDataContainer data, Location target) {
        if (data instanceof SlimefunBlockData blockData) {
            move(blockData, target);
        } else if (data instanceof SlimefunUniversalBlockData universalBlockData) {
            move(universalBlockData, target);
        }
    }

    private void move(SlimefunBlockData blockData, Location target) {
        if (LocationUtils.isSameLoc(blockData.getLocation(), target)) {
            return;
        }

        var hasTicker = false;

        if (blockData.isDataLoaded() && Slimefun.getRegistry().getTickerBlocks().contains(blockData.getSfId())) {
            Slimefun.getTickerTask().disableTicker(blockData.getLocation());
            hasTicker = true;
        }

        BlockMenu menu = null;

        if (blockData.isDataLoaded() && blockData.getBlockMenu() != null) {
            menu = blockData.getBlockMenu();
            menu.lock();
        }

        try {
            var chunk = blockData.getLocation().getChunk();
            var chunkData = getChunkDataCache(chunk, false);
            if (chunkData != null) {
                chunkData.removeBlockDataCacheInternal(blockData.getKey());
            }

            var newBlockData = new SlimefunBlockData(target, blockData);
            var key = new RecordKey(DataScope.BLOCK_RECORD);
            if (LocationUtils.isSameChunk(blockData.getLocation().getChunk(), target.getChunk())) {
                if (chunkData == null) {
                    chunkData = getChunkDataCache(chunk, true);
                }
                key.addField(FieldKey.CHUNK);
            } else {
                chunkData = getChunkDataCache(target.getChunk(), true);
            }

            chunkData.addBlockCacheInternal(newBlockData, true);

            if (menu != null) {
                newBlockData.setBlockMenu(new BlockMenu(menu.getPreset(), target, menu.getInventory()));
            }

            key.addField(FieldKey.LOCATION);
            key.addCondition(FieldKey.LOCATION, blockData.getKey());

            var data = new RecordSet();
            data.put(FieldKey.LOCATION, newBlockData.getKey());
            data.put(FieldKey.CHUNK, chunkData.getKey());
            data.put(FieldKey.SLIMEFUN_ID, blockData.getSfId());
            var scopeKey = new LocationKey(DataScope.NONE, blockData.getLocation());
            synchronized (delayedWriteTasks) {
                var it = delayedWriteTasks.entrySet().iterator();
                while (it.hasNext()) {
                    var next = it.next();
                    if (scopeKey.equals(next.getKey().getParent())) {
                        next.getValue().runUnsafely();
                        it.remove();
                    }
                }
            }

            scheduleWriteTask(scopeKey, key, data, true);

            if (hasTicker) {
                Slimefun.getTickerTask().enableTicker(target);
            }
        } finally {
            if (menu != null) {
                menu.unlock();
            }
        }
    }

    private void move(SlimefunUniversalBlockData uniData, Location target) {
        var loc = uniData.getLastPresent().toLocation();

        if (LocationUtils.isSameLoc(loc, target)) {
            return;
        }

        var hasTicker = false;

        if (uniData.isDataLoaded() && Slimefun.getRegistry().getTickerBlocks().contains(uniData.getSfId())) {
            Slimefun.getTickerTask().disableTicker(loc);
            hasTicker = true;
        }

        UniversalMenu menu = null;

        if (uniData.isDataLoaded() && uniData.getMenu() != null) {
            menu = uniData.getMenu();
            menu.lock();
        }

        try {

            if (uniData.getLastPresent() != null) {
                universalBlockLocationCache.remove(uniData.getLastPresent());
            }

            uniData.setLastPresent(target);

            if (uniData.getLastPresent() != null) {
                universalBlockLocationCache.put(uniData.getLastPresent(), uniData.getUUID());
            }

            Slimefun.getBlockDataService()
                    .updateUniversalDataUUID(
                            target.getBlock(), uniData.getUUID().toString());

            if (menu != null) {
                menu.update(target);
            }

            if (hasTicker) {
                Slimefun.getTickerTask().enableTicker(target, uniData.getUUID());
            }
        } finally {
            if (menu != null) {
                menu.unlock();
            }
        }
    }

    private SlimefunBlockData getBlockDataFromCache(String cKey, String lKey) {
        checkDestroy();
        var chunkData = loadedChunk.get(cKey);
        return chunkData == null ? null : chunkData.getBlockCacheInternal(lKey);
    }

    public void loadChunk(Chunk chunk, boolean isNewChunk) {
        loadChunk(chunk, isNewChunk, false);
    }

    public void loadChunk(Chunk chunk, boolean isNewChunk, boolean forceReadData) {
        checkDestroy();
        var chunkData = getChunkDataCache(chunk, true);
        // what if the database already contains data here but the WORLD CHUNK is newly generated

        // escape all return if forceRead Flag is true
        if (forceReadData) {
            if (chunkDataLoadMode.readCacheOnly()) {
                // if readCache only , then all the chunkData get from cache is DataLoaded
                // since we removed initLoading, so we set DataLoad false here, so it will trigger the loadChunkData
                chunkData.setIsDataLoaded(false);
            }
            // else force loading, escape all returns
        } else {
            // not force loading
            if (isNewChunk) {
                chunkData.setRecordsNotRead(true);
                chunkData.setIsDataLoaded(true);
                Bukkit.getPluginManager().callEvent(new SlimefunChunkDataLoadEvent(chunkData));
                return;
            }

            if (chunkData.isDataLoaded()) {
                return;
            }
        }

        loadChunkData(chunkData);
        chunkData.setRecordsNotRead(false);

        // 按区块加载方块数据

        var key = new RecordKey(DataScope.BLOCK_RECORD);
        key.addField(FieldKey.LOCATION);
        key.addField(FieldKey.SLIMEFUN_ID);
        key.addCondition(FieldKey.CHUNK, chunkData.getKey());

        var pendingHere = pendingDeletes.inChunk(chunkData.getKey());
        var seen = new HashSet<String>();
        getData(key).forEach(block -> {
            var lKey = block.get(FieldKey.LOCATION);
            var sfId = block.get(FieldKey.SLIMEFUN_ID);
            seen.add(lKey);
            var pending = pendingHere.isEmpty() ? null : pendingDeletes.get(lKey);
            if (pending != null) {
                // 已拆机器没删掉的行：不载入（避免幽灵方块重复掉落），拒绝在此放置，核对后删除
                chunkData.putUnloadedRecordInternal(lKey, sfId);
                if (pending.isManual()) {
                    logger.log(Level.SEVERE, "待删清单中的记录需人工核验，暂不载入: {0} {1}", new Object[] {lKey, sfId});
                } else if (!pending.sfId().equals(sfId)) {
                    pendingDeletes.put(pending.withStatus(PendingBlockDeletes.MANUAL));
                    logger.log(Level.SEVERE, "待删清单与库中记录 ID 不同，暂不载入，需人工核验: {0}（清单 {1}，库中 {2}）", new Object[] {
                        lKey, pending.sfId(), sfId
                    });
                } else {
                    logger.log(Level.WARNING, "载入区块时发现拆除后残留的记录，不载入，核对后删除: {0} {1}", new Object[] {lKey, sfId});
                    retryPendingDelete(pending);
                }
                return;
            }
            var sfItem = SlimefunItem.getById(sfId);
            if (sfItem == null) {
                // 不载入，但记住这个位置有旧行：在这里放新方块会与旧行同主键而写库失败
                chunkData.putUnloadedRecordInternal(lKey, sfId);
                return;
            }

            var cache = getBlockDataFromCache(chunkData.getKey(), lKey);
            var blockData = cache == null ? new SlimefunBlockData(LocationUtils.toLocation(lKey), sfId) : cache;
            chunkData.addBlockCacheInternal(blockData, false);

            if (sfItem.loadDataByDefault()) {
                scheduleReadTask(() -> loadBlockData(blockData));
            }
        });
        for (var p : pendingHere) {
            if (!seen.contains(p.lKey())) {
                // 删除其实已经生效（例如删完还没来得及更新清单就停服了）
                pendingDeletes.remove(p.lKey());
                logger.log(Level.INFO, "待删记录已不在库中，移出清单: {0}", p.lKey());
            }
        }

        Bukkit.getPluginManager().callEvent(new SlimefunChunkDataLoadEvent(chunkData));
    }

    public void loadWorld(World world) {
        var start = System.currentTimeMillis();
        var worldName = world.getName();
        logger.log(Level.INFO, "正在加载世界 {0} 的 Slimefun 方块数据...", worldName);
        var chunkKeys = new HashSet<String>();
        var key = new RecordKey(DataScope.CHUNK_DATA);
        key.addField(FieldKey.CHUNK);
        key.addCondition(FieldKey.CHUNK, worldName + ";%");
        getData(key, true).forEach(data -> chunkKeys.add(data.get(FieldKey.CHUNK)));

        key = new RecordKey(DataScope.BLOCK_RECORD);
        key.addField(FieldKey.CHUNK);
        key.addCondition(FieldKey.CHUNK, world.getName() + ";%");
        getData(key, true).forEach(data -> chunkKeys.add(data.get(FieldKey.CHUNK)));

        chunkKeys.forEach(cKey -> loadChunk(LocationUtils.toChunk(world, cKey), false, true));
        logger.log(
                Level.INFO, "世界 {0} 数据加载完成, 耗时 {1}ms", new Object[] {worldName, (System.currentTimeMillis() - start)});
    }

    public void loadUniversalRecord() {
        var uniKey = new RecordKey(DataScope.UNIVERSAL_RECORD);
        uniKey.addField(FieldKey.UNIVERSAL_UUID);
        uniKey.addField(FieldKey.SLIMEFUN_ID);
        uniKey.addField(FieldKey.UNIVERSAL_TRAITS);

        var uniRecord = getData(uniKey);

        uniRecord.forEach(data -> {
            var sfId = data.get(FieldKey.SLIMEFUN_ID);
            var sfItem = SlimefunItem.getById(sfId);

            if (sfItem == null) {
                return;
            }

            var uuid = data.getUUID(FieldKey.UNIVERSAL_UUID);
            var traitsData = data.get(FieldKey.UNIVERSAL_TRAITS);
            var traits = new HashSet<UniversalDataTrait>();

            // Read trait(s) of universal data
            if (traitsData != null && !traitsData.isBlank()) {
                for (String traitStr : traitsData.split(",")) {
                    try {
                        traits.add(UniversalDataTrait.valueOf(traitStr.toUpperCase()));
                    } catch (IllegalArgumentException e) {
                        logger.log(Level.WARNING, "Invalid trait '{0}' for universal data {1}.", new Object[] {
                            traitStr, uuid
                        });
                    }
                }
            }

            var uniData = traits.contains(UniversalDataTrait.BLOCK)
                    ? new SlimefunUniversalBlockData(uuid, sfId)
                    : new SlimefunUniversalData(uuid, sfId);

            traits.forEach(uniData::addTrait);

            scheduleReadTask(() -> loadUniversalData(uniData));
        });
    }

    private void loadChunkData(SlimefunChunkData chunkData) {
        if (chunkData.isDataLoaded()) {
            return;
        }
        var key = new RecordKey(DataScope.CHUNK_DATA);
        key.addField(FieldKey.DATA_KEY);
        key.addField(FieldKey.DATA_VALUE);
        key.addCondition(FieldKey.CHUNK, chunkData.getKey());

        lock.lock(key);
        try {
            if (chunkData.isDataLoaded()) {
                return;
            }
            getData(key)
                    .forEach(data -> chunkData.setCacheInternal(
                            data.get(FieldKey.DATA_KEY),
                            DataUtils.blockDataDebase64(data.get(FieldKey.DATA_VALUE)),
                            false));
            chunkData.setIsDataLoaded(true);
        } finally {
            lock.unlock(key);
        }
    }

    public void loadBlockData(SlimefunBlockData blockData) {
        if (blockData.isDataLoaded()) {
            return;
        }
        var key = new RecordKey(DataScope.BLOCK_DATA);
        key.addCondition(FieldKey.LOCATION, blockData.getKey());
        key.addField(FieldKey.DATA_KEY);
        key.addField(FieldKey.DATA_VALUE);

        lock.lock(key);
        try {
            if (blockData.isDataLoaded()) {
                return;
            }

            var sfItem = SlimefunItem.getById(blockData.getSfId());
            var universal = sfItem instanceof UniversalBlock;

            var kvData = getData(key);

            var menuKey = new RecordKey(DataScope.BLOCK_INVENTORY);
            menuKey.addCondition(FieldKey.LOCATION, blockData.getKey());
            menuKey.addField(FieldKey.INVENTORY_SLOT);
            menuKey.addField(FieldKey.INVENTORY_ITEM);

            var invData = getData(menuKey);

            if (universal) {
                migrateUniversalData(blockData.getLocation(), blockData.getSfId(), kvData, invData);
            } else {
                kvData.forEach(recordSet -> blockData.setCacheInternal(
                        recordSet.get(FieldKey.DATA_KEY),
                        DataUtils.blockDataDebase64(recordSet.get(FieldKey.DATA_VALUE)),
                        false));

                blockData.setIsDataLoaded(true);

                var menuPreset = BlockMenuPreset.getPreset(blockData.getSfId());

                if (menuPreset != null) {
                    var inv = new ItemStack[54];

                    for (RecordSet record : invData) {
                        var slot = record.getInt(FieldKey.INVENTORY_SLOT);

                        try {
                            inv[slot] = record.getItemStack(FieldKey.INVENTORY_ITEM);
                        } catch (Exception ex) {
                            inv[slot] = null;
                            Slimefun.logger()
                                    .log(
                                            Level.SEVERE,
                                            "加载目标物品失败, 请检查实际数据 ["
                                                    + LocationUtils.locationToString(blockData.getLocation()) + ":"
                                                    + slot + "]",
                                            ex);
                        }
                    }

                    blockData.setBlockMenu(new BlockMenu(menuPreset, blockData.getLocation(), inv));

                    var content = blockData.getMenuContents();
                    if (content != null) {
                        invSnapshots.put(blockData.getKey(), new InvSnapshot(content));
                    }
                }
            }

            if (sfItem != null && sfItem.isTicking()) {
                Slimefun.getTickerTask().enableTicker(blockData.getLocation());
            }
        } catch (Exception e) {
            throw new RuntimeException("Failed to load block data: " + blockData.getKey(), e);
        } finally {
            lock.unlock(key);
        }
    }

    public void loadDataAsync(ASlimefunDataContainer container, IAsyncReadCallback<ASlimefunDataContainer> callback) {
        scheduleReadTask(() -> {
            if (container instanceof SlimefunBlockData blockData) {
                loadBlockData(blockData);
            } else if (container instanceof SlimefunUniversalData uniData) {
                loadUniversalData(uniData);
            }

            invokeCallback(callback, container);
        });
    }

    public void loadBlockDataAsync(SlimefunBlockData blockData, IAsyncReadCallback<SlimefunBlockData> callback) {
        scheduleReadTask(() -> {
            loadBlockData(blockData);
            invokeCallback(callback, blockData);
        });
    }

    public void loadBlockDataAsync(
            List<SlimefunBlockData> blockDataList, IAsyncReadCallback<List<SlimefunBlockData>> callback) {
        scheduleReadTask(() -> blockDataList.forEach(this::loadBlockData));
        invokeCallback(callback, blockDataList);
    }

    @ParametersAreNonnullByDefault
    public void loadUniversalData(SlimefunUniversalData uniData) {
        if (uniData.isDataLoaded()) {
            return;
        }

        // 构建 通用数据 kv 存储 查询条件
        var key = new RecordKey(DataScope.UNIVERSAL_DATA);
        key.addCondition(FieldKey.UNIVERSAL_UUID, uniData.getKey());
        key.addField(FieldKey.DATA_KEY);
        key.addField(FieldKey.DATA_VALUE);

        lock.lock(key);

        try {
            if (uniData.isDataLoaded()) {
                return;
            }

            getData(key)
                    .forEach(recordSet -> uniData.setCacheInternal(
                            recordSet.get(FieldKey.DATA_KEY),
                            DataUtils.blockDataDebase64(recordSet.get(FieldKey.DATA_VALUE)),
                            false));

            uniData.setIsDataLoaded(true);

            loadedUniversalData.putIfAbsent(uniData.getUUID(), uniData);

            if (uniData instanceof SlimefunUniversalBlockData ubd) {
                if (ubd.hasTrait(UniversalDataTrait.BLOCK)) {
                    // 初始化 上次出现位置
                    var lStr = ubd.getData(UniversalDataTrait.BLOCK.getReservedKey());

                    if (lStr != null && !lStr.isBlank()) {
                        Location loc = LocationUtils.toLocation(lStr);
                        if (loc != null) {
                            ubd.setLastPresent(loc);
                            universalBlockLocationCache.put(ubd.getLastPresent(), ubd.getUUID());
                        }
                    }

                    var sfItem = SlimefunItem.getById(ubd.getSfId());

                    if (sfItem != null && sfItem.isTicking() && ubd.getLastPresent() != null) {
                        Slimefun.getTickerTask()
                                .enableTicker(ubd.getLastPresent().toLocation(), ubd.getUUID());
                    }
                }
            }

            if (uniData.hasTrait(UniversalDataTrait.INVENTORY)) {
                // 加载菜单
                var menuPreset = UniversalMenuPreset.getPreset(uniData.getSfId());
                if (menuPreset != null) {
                    var menuKey = new RecordKey(DataScope.UNIVERSAL_INVENTORY);
                    menuKey.addCondition(FieldKey.UNIVERSAL_UUID, uniData.getKey());
                    menuKey.addField(FieldKey.INVENTORY_SLOT);
                    menuKey.addField(FieldKey.INVENTORY_ITEM);

                    var inv = new ItemStack[54];

                    for (RecordSet recordSet : getData(menuKey)) {
                        var slot = recordSet.getInt(FieldKey.INVENTORY_SLOT);
                        try {
                            inv[slot] = recordSet.getItemStack(FieldKey.INVENTORY_ITEM);
                        } catch (Exception ex) {
                            inv[slot] = null;
                            Slimefun.logger()
                                    .log(Level.SEVERE, "加载目标物品失败, 请检查实际数据 [" + uniData.getKey() + ":" + slot + "]", ex);
                        }
                    }

                    Location location = null;

                    if (uniData instanceof SlimefunUniversalBlockData ubd && ubd.hasTrait(UniversalDataTrait.BLOCK)) {
                        if (ubd.getLastPresent() != null) {
                            location = ubd.getLastPresent().toLocation();
                        }
                    }

                    uniData.setMenu(new UniversalMenu(menuPreset, uniData.getUUID(), location, inv));

                    var content = uniData.getMenuContents();

                    if (content != null) {
                        invSnapshots.put(uniData.getKey(), new InvSnapshot(content));
                    }
                }
            }
        } catch (Exception e) {
            throw new RuntimeException("Failed to load universal data: " + uniData.getKey(), e);
        } finally {
            lock.unlock(key);
        }
    }

    @ParametersAreNonnullByDefault
    public void loadUniversalDataAsync(
            SlimefunUniversalData uniData, IAsyncReadCallback<SlimefunUniversalData> callback) {
        scheduleReadTask(() -> {
            loadUniversalData(uniData);
            invokeCallback(callback, uniData);
        });
    }

    public SlimefunChunkData getChunkData(Chunk chunk) {
        checkDestroy();
        loadChunk(chunk, false);
        return getChunkDataCache(chunk, false);
    }

    public CompletableFuture<SlimefunChunkData> getChunkDataAsync(Chunk chunk) {
        checkDestroy();
        SlimefunChunkData cdata = getChunkDataCache(chunk, true);
        if (cdata.isDataLoaded()) {
            return CompletableFuture.completedFuture(cdata);
        }
        return CompletableFuture.runAsync(() -> loadChunk(chunk, false), readExecutor)
                .thenApply((v) -> getChunkDataCache(chunk, false));
    }

    public void getChunkDataAsync(Chunk chunk, IAsyncReadCallback<SlimefunChunkData> callback) {
        scheduleReadTask(() -> invokeCallback(callback, getChunkData(chunk)));
    }

    public void saveAllBlockInventories() {
        var chunks = new HashSet<>(loadedChunk.values());
        chunks.forEach(chunk -> chunk.getAllCacheInternal().forEach(block -> {
            if (block.isPendingRemove() || !block.isDataLoaded()) {
                return;
            }
            var menu = block.getBlockMenu();
            if (menu == null || !menu.isDirty()) {
                return;
            }

            saveBlockInventory(block);
        }));
    }

    public void saveAllUniversalInventories() {
        var uniData = new HashSet<>(loadedUniversalData.values());
        uniData.forEach(data -> {
            if (data.isPendingRemove() || !data.isDataLoaded()) {
                return;
            }
            var menu = data.getMenu();
            if (menu == null || !menu.isDirty()) {
                return;
            }

            saveUniversalInventory(data);
        });
    }

    public void saveBlockInventory(SlimefunBlockData blockData) {
        var newInv = blockData.getMenuContents();
        InvSnapshot lastSave;
        if (newInv == null) {
            lastSave = invSnapshots.remove(blockData.getKey());
            if (lastSave == null) {
                return;
            }
        } else {
            lastSave = invSnapshots.put(blockData.getKey(), new InvSnapshot(newInv));
        }

        var changed = InvStorageUtils.getChangedSlots(lastSave, newInv);
        var failed = failedInvSlots.remove(blockData.getKey());
        if (failed != null) {
            changed = new HashSet<>(changed);
            changed.addAll(failed);
        }
        if (changed.isEmpty()) {
            return;
        }

        changed.forEach(slot -> saveBlockInventorySlot(blockData, slot));
    }

    public void saveBlockInventorySlot(SlimefunBlockData blockData, int slot) {
        scheduleDelayedBlockInvUpdate(blockData, slot);
    }

    public Set<SlimefunChunkData> getAllLoadedChunkData() {
        return new HashSet<>(loadedChunk.values());
    }

    public void removeAllDataInChunk(Chunk chunk) {
        var cKey = LocationUtils.getChunkKey(chunk);
        var cache = loadedChunk.remove(cKey);

        if (cache != null && cache.isDataLoaded()) {
            cache.getAllBlockData().forEach(this::clearBlockCacheAndTasks);
        }
        deleteChunkAndBlockDataDirectly(cKey);
    }

    public void removeAllDataInChunkAsync(Chunk chunk, Runnable onFinishedCallback) {
        scheduleWriteTask(() -> {
            removeAllDataInChunk(chunk);
            onFinishedCallback.run();
        });
    }

    public void removeAllDataInWorld(World world) {
        // 1. remove block cache
        var loadedBlockData = new HashSet<SlimefunBlockData>();
        for (var chunkData : getAllLoadedChunkData(world)) {
            loadedBlockData.addAll(chunkData.getAllBlockData());
            chunkData.removeAllCacheInternal();
        }

        // 2. remove ticker and delayed tasks
        loadedBlockData.forEach(this::clearBlockCacheAndTasks);

        // 3. remove from database
        var prefix = world.getName() + ";";
        deleteChunkAndBlockDataDirectly(prefix + "%");

        // 4. remove chunk cache
        loadedChunk.entrySet().removeIf(entry -> entry.getKey().startsWith(prefix));
    }

    public void removeAllDataInWorldAsync(World world, Runnable onFinishedCallback) {
        scheduleWriteTask(() -> {
            removeAllDataInWorld(world);
            onFinishedCallback.run();
        });
    }

    public void saveUniversalInventory(@Nonnull SlimefunUniversalData universalData) {
        var universalID = universalData.getUUID();

        var currentInv = universalData.getMenuContents();
        InvSnapshot lastSave;

        if (currentInv == null) {
            lastSave = invSnapshots.remove(universalID.toString());
            if (lastSave == null) {
                return;
            }
        } else {
            lastSave = invSnapshots.put(universalID.toString(), new InvSnapshot(currentInv));
        }

        var changed = InvStorageUtils.getChangedSlots(lastSave, currentInv);
        if (changed.isEmpty()) {
            return;
        }

        changed.forEach(slot -> scheduleDelayedUniversalInvUpdate(universalData, slot));
    }

    public Set<SlimefunChunkData> getAllLoadedChunkData(World world) {
        var prefix = world.getName() + ";";
        var re = new HashSet<SlimefunChunkData>();
        loadedChunk.forEach((k, v) -> {
            if (k.startsWith(prefix)) {
                re.add(v);
            }
        });
        return re;
    }

    public void removeFromAllChunkInWorld(World world, String key) {
        var req = new RecordKey(DataScope.CHUNK_DATA);
        req.addCondition(FieldKey.CHUNK, world.getName() + ";%");
        req.addCondition(FieldKey.DATA_KEY, key);
        deleteData(req);
        getAllLoadedChunkData(world).forEach(data -> data.removeData(key));
    }

    public void removeFromAllChunkInWorldAsync(World world, String key, Runnable onFinishedCallback) {
        scheduleWriteTask(() -> {
            removeFromAllChunkInWorld(world, key);
            onFinishedCallback.run();
        });
    }

    private void scheduleDelayedBlockInvUpdate(SlimefunBlockData blockData, int slot) {
        var scopeKey = new LocationKey(DataScope.NONE, blockData.getLocation());
        var reqKey = new RecordKey(DataScope.BLOCK_INVENTORY);
        reqKey.addCondition(FieldKey.LOCATION, blockData.getKey());
        reqKey.addCondition(FieldKey.INVENTORY_SLOT, slot + "");
        reqKey.addField(FieldKey.INVENTORY_ITEM);

        if (enableDelayedSaving) {
            scheduleDelayedUpdateTask(
                    new LinkedKey(scopeKey, reqKey),
                    () -> scheduleBlockInvUpdate(
                            scopeKey, reqKey, blockData.getKey(), blockData.getMenuContents(), slot));
        } else {
            scheduleBlockInvUpdate(scopeKey, reqKey, blockData.getKey(), blockData.getMenuContents(), slot);
        }
    }

    private void scheduleBlockInvUpdate(ScopeKey scopeKey, RecordKey reqKey, String lKey, ItemStack[] inv, int slot) {
        var item = inv != null && slot < inv.length ? inv[slot] : null;
        java.util.function.Consumer<Throwable> onGiveUp = error -> onInvWriteFailed(lKey, slot, error);

        if (item == null) {
            scheduleDeleteTask(scopeKey, reqKey, true, onGiveUp);
        } else {
            try {
                var data = new RecordSet();
                data.put(FieldKey.LOCATION, lKey);
                data.put(FieldKey.INVENTORY_SLOT, slot + "");
                data.put(FieldKey.INVENTORY_ITEM, item);
                scheduleWriteTask(scopeKey, reqKey, () -> setData(reqKey, data), true, onGiveUp);
            } catch (IllegalArgumentException e) {
                Slimefun.logger().log(Level.WARNING, e.getMessage());
            }
        }
    }

    /**
     * Save universal inventory by async way
     *
     * @param ubd  {@link SlimefunUniversalBlockData}
     * @param slot updated item slot
     */
    private void scheduleDelayedUniversalInvUpdate(SlimefunUniversalData ubd, int slot) {
        var scopeKey = new UUIDKey(DataScope.NONE, ubd.getKey());
        var reqKey = new RecordKey(DataScope.UNIVERSAL_INVENTORY);
        reqKey.addCondition(FieldKey.UNIVERSAL_UUID, ubd.getKey());
        reqKey.addCondition(FieldKey.INVENTORY_SLOT, slot + "");
        reqKey.addField(FieldKey.INVENTORY_ITEM);

        if (enableDelayedSaving) {
            scheduleDelayedUpdateTask(
                    new LinkedKey(scopeKey, reqKey),
                    () -> scheduleUniversalInvUpdate(scopeKey, reqKey, ubd.getKey(), ubd.getMenuContents(), slot));
        } else {
            scheduleUniversalInvUpdate(scopeKey, reqKey, ubd.getKey(), ubd.getMenuContents(), slot);
        }
    }

    private void scheduleUniversalInvUpdate(
            ScopeKey scopeKey, RecordKey reqKey, String uuid, ItemStack[] inv, int slot) {
        var item = inv != null && slot < inv.length ? inv[slot] : null;

        if (item == null) {
            scheduleDeleteTask(scopeKey, reqKey, true);
        } else {
            try {
                var data = new RecordSet();
                data.put(FieldKey.UNIVERSAL_UUID, uuid);
                data.put(FieldKey.INVENTORY_SLOT, slot + "");
                data.put(FieldKey.INVENTORY_ITEM, item);
                scheduleWriteTask(scopeKey, reqKey, data, true);
            } catch (IllegalArgumentException e) {
                Slimefun.logger().log(Level.WARNING, e.getMessage());
            }
        }
    }

    @Override
    public void shutdown() {
        saveAllBlockInventories();
        saveAllUniversalInventories();
        new HashSet<>(failedFields).forEach(this::retryFailedField);
        if (enableDelayedSaving) {
            looperTask.cancel();
            executeAllDelayedTasks();
        }
        super.shutdown();
        if (!failedFields.isEmpty() || !failedInvSlots.isEmpty()) {
            logger.log(Level.SEVERE, "停服后仍有未确认写入的方块字段或库存，保留现场并在开服前人工核验。字段 {0}，库存位置 {1}", new Object[] {
                failedFields.size(), failedInvSlots.size()
            });
        }
        universalBlockLocationCache.clear();
    }

    void scheduleDelayedBlockDataUpdate(SlimefunBlockData blockData, String key) {
        var scopeKey = new LocationKey(DataScope.NONE, blockData.getLocation());
        var reqKey = new RecordKey(DataScope.BLOCK_DATA);
        reqKey.addCondition(FieldKey.LOCATION, blockData.getKey());
        reqKey.addCondition(FieldKey.DATA_KEY, key);
        if (enableDelayedSaving) {
            scheduleDelayedUpdateTask(
                    new LinkedKey(scopeKey, reqKey),
                    () -> scheduleBlockDataUpdate(scopeKey, reqKey, blockData, key, blockData.getData(key)));
        } else {
            scheduleBlockDataUpdate(scopeKey, reqKey, blockData, key, blockData.getData(key));
        }
    }

    void scheduleDelayedUniversalDataUpdate(SlimefunUniversalData universalData, String key) {
        var scopeKey = new UUIDKey(DataScope.NONE, universalData.getKey());
        var reqKey = new RecordKey(DataScope.UNIVERSAL_DATA);
        reqKey.addCondition(FieldKey.UNIVERSAL_UUID, universalData.getKey());
        reqKey.addCondition(FieldKey.DATA_KEY, key);

        if (enableDelayedSaving) {
            scheduleDelayedUpdateTask(
                    new LinkedKey(scopeKey, reqKey),
                    () -> scheduleUniversalDataUpdate(
                            scopeKey, reqKey, universalData.getKey(), key, universalData.getData(key)));
        } else {
            scheduleUniversalDataUpdate(scopeKey, reqKey, universalData.getKey(), key, universalData.getData(key));
        }
    }

    private void removeDelayedDataUpdates(ScopeKey scopeKey) {
        synchronized (delayedWriteTasks) {
            delayedWriteTasks
                    .entrySet()
                    .removeIf(each -> scopeKey.equals(each.getKey().getParent()));
        }
    }

    private void scheduleBlockDataUpdate(
            ScopeKey scopeKey, RecordKey reqKey, SlimefunBlockData block, String key, String val) {
        var lKey = block.getKey();
        java.util.function.Consumer<Throwable> onGiveUp = error -> onBlockDataWriteFailed(block, key, error);
        if (val == null) {
            scheduleDeleteTask(scopeKey, reqKey, false, onGiveUp);
        } else {
            var data = new RecordSet();
            reqKey.addField(FieldKey.DATA_VALUE);
            data.put(FieldKey.LOCATION, lKey);
            data.put(FieldKey.DATA_KEY, key);
            data.put(FieldKey.DATA_VALUE, DataUtils.blockDataBase64(val));
            scheduleWriteTask(scopeKey, reqKey, () -> setData(reqKey, data), true, onGiveUp);
        }
    }

    @Nullable private SlimefunBlockData cachedBlock(String lKey) {
        var l = LocationUtils.toLocation(lKey);
        var chunkData = loadedChunk.get(LocationUtils.getChunkKey(l));
        return chunkData == null ? null : chunkData.getBlockCacheInternal(lKey);
    }

    /**
     * 物品栏某格写库失败：快照已按新内容更新，不处理的话以后不会再写这一格，重启后库里是旧物品（可能复制或丢失）。
     * 记下这一格并把菜单标脏，下一次保存（自动保存或停服保存）时重写。
     */
    private void onInvWriteFailed(String lKey, int slot, Throwable error) {
        failedInvSlots.computeIfAbsent(lKey, k -> ConcurrentHashMap.newKeySet()).add(slot);
        var cached = cachedBlock(lKey);
        var menu = cached == null ? null : cached.getBlockMenu();
        if (menu != null) {
            menu.markDirty();
        }
        logger.log(Level.SEVERE, "物品栏写库失败，下次保存时重写: {0} 第 {1} 格（{2}）", new Object[] {lKey, slot, error});
    }

    private void onBlockDataWriteFailed(SlimefunBlockData block, String key, Throwable error) {
        var field = new FailedField(block, key);
        logger.log(Level.SEVERE, "方块数据写库失败，等待重写或停服核验: {0} {1}（{2}）", new Object[] {block.getKey(), key, error});
        if (failedFields.add(field) && !destroyed()) {
            Slimefun.runSync(() -> retryFailedField(field), 1200L);
        }
    }

    private void retryFailedField(FailedField field) {
        if (destroyed() || !failedFields.remove(field)) {
            return;
        }
        var block = field.block();
        if (block == cachedBlock(block.getKey()) && block.isDataLoaded() && !block.isPendingRemove()) {
            scheduleDelayedBlockDataUpdate(block, field.key());
        } else {
            logger.log(Level.SEVERE, "原实例已不在缓存，不向同格新机重写，需核验: {0} {1}", new Object[] {block.getKey(), field.key()});
        }
    }

    private void scheduleUniversalDataUpdate(ScopeKey scopeKey, RecordKey reqKey, String uuid, String key, String val) {
        if (val == null) {
            scheduleDeleteTask(scopeKey, reqKey, false);
        } else {
            var data = new RecordSet();
            reqKey.addField(FieldKey.DATA_VALUE);
            data.put(FieldKey.UNIVERSAL_UUID, uuid);
            data.put(FieldKey.DATA_KEY, key);
            data.put(FieldKey.DATA_VALUE, DataUtils.blockDataBase64(val));
            scheduleWriteTask(scopeKey, reqKey, data, true);
        }
    }

    void scheduleDelayedChunkDataUpdate(SlimefunChunkData chunkData, String key) {
        var scopeKey = new ChunkKey(DataScope.NONE, chunkData.getKey());
        var reqKey = new RecordKey(DataScope.CHUNK_DATA);
        reqKey.addCondition(FieldKey.CHUNK, chunkData.getKey());
        reqKey.addCondition(FieldKey.DATA_KEY, key);

        if (enableDelayedSaving) {
            scheduleDelayedUpdateTask(
                    new LinkedKey(scopeKey, reqKey),
                    () -> scheduleChunkDataUpdate(scopeKey, reqKey, chunkData.getKey(), key, chunkData.getData(key)));
        } else {
            scheduleChunkDataUpdate(scopeKey, reqKey, chunkData.getKey(), key, chunkData.getData(key));
        }
    }

    private void scheduleDelayedUpdateTask(LinkedKey key, Runnable run) {
        synchronized (delayedWriteTasks) {
            var task = delayedWriteTasks.get(key);

            if (task != null && !task.isExecuted()) {
                task.setRunAfter(delayedSecond, TimeUnit.SECONDS);
                return;
            }

            task = new DelayedTask(delayedSecond, TimeUnit.SECONDS, run);
            delayedWriteTasks.put(key, task);
        }
    }

    private void scheduleChunkDataUpdate(ScopeKey scopeKey, RecordKey reqKey, String cKey, String key, String val) {
        if (val == null) {
            scheduleDeleteTask(scopeKey, reqKey, false);
        } else {
            var data = new RecordSet();
            reqKey.addField(FieldKey.DATA_VALUE);
            data.put(FieldKey.CHUNK, cKey);
            data.put(FieldKey.DATA_KEY, key);
            data.put(FieldKey.DATA_VALUE, DataUtils.blockDataBase64(val));
            scheduleWriteTask(scopeKey, reqKey, data, false);
        }
    }

    private void executeAllDelayedTasks() {
        synchronized (delayedWriteTasks) {
            delayedWriteTasks.values().forEach(DelayedTask::runUnsafely);
        }
    }

    public SlimefunChunkData getChunkDataFromCache(Location chunk) {
        return getChunkDataCache(chunk, false);
    }

    public SlimefunChunkData getChunkDataFromCache(Chunk chunk) {
        return getChunkDataCache(chunk, false);
    }

    private SlimefunChunkData getChunkDataCache(Chunk chunk, boolean createOnNotExists) {
        return createOnNotExists
                ? loadedChunk.computeIfAbsent(LocationUtils.getChunkKey(chunk), k -> {
                    var re = new SlimefunChunkData(chunk);
                    if (chunkDataLoadMode.readCacheOnly()) {
                        re.setIsDataLoaded(true);
                    }
                    return re;
                })
                : loadedChunk.get(LocationUtils.getChunkKey(chunk));
    }

    // Fixed #935: use cache chunk data to generate chunkKey by location first.
    private SlimefunChunkData getChunkDataCache(Location loc, boolean createOnNotExists) {
        var re = loadedChunk.get(LocationUtils.getChunkKey(loc));
        if (re != null) {
            return re;
        } else {
            // If cache not exists, use `getChunkDataCache` and trigger chunk loading
            return getChunkDataCache(loc.getChunk(), createOnNotExists);
        }
    }

    private void deleteChunkAndBlockDataDirectly(String cKey) {
        var req = new RecordKey(DataScope.BLOCK_RECORD);
        req.addCondition(FieldKey.CHUNK, cKey);
        deleteData(req);

        req = new RecordKey(DataScope.CHUNK_DATA);
        req.addCondition(FieldKey.CHUNK, cKey);
        deleteData(req);
    }

    private void clearBlockCacheAndTasks(SlimefunBlockData blockData) {
        var l = blockData.getLocation();
        if (blockData.isDataLoaded() && Slimefun.getRegistry().getTickerBlocks().contains(blockData.getSfId())) {
            Slimefun.getTickerTask().disableTicker(l);
        }
        Slimefun.getNetworkManager().updateAllNetworks(l);

        var scopeKey = new LocationKey(DataScope.NONE, l);
        removeDelayedDataUpdates(scopeKey);
        abortScopeTask(scopeKey);
    }

    /**
     * 迁移旧 Slimefun 机器数据至通用数据
     */
    private void migrateUniversalData(
            @Nonnull Location l,
            @Nonnull String sfId,
            @Nonnull List<RecordSet> kvData,
            @Nonnull List<RecordSet> invData) {
        try {
            if (l == null || sfId == null) {
                return;
            }

            var universalData = createUniversalBlock(l, sfId);

            Slimefun.runSync(
                    () -> {
                        if (Slimefun.getBlockDataService()
                                .isTileEntity(l.getBlock().getType())) {
                            Slimefun.getBlockDataService()
                                    .updateUniversalDataUUID(l.getBlock(), String.valueOf(universalData.getUUID()));
                        }
                    },
                    10L);

            kvData.forEach(recordSet -> universalData.setData(
                    recordSet.get(FieldKey.DATA_KEY), DataUtils.blockDataDebase64(recordSet.get(FieldKey.DATA_VALUE))));

            var preset = UniversalMenuPreset.getPreset(sfId);
            if (preset != null) {
                final var inv = new ItemStack[54];

                for (RecordSet record : invData) {
                    var slot = record.getInt(FieldKey.INVENTORY_SLOT);
                    try {
                        inv[slot] = record.getItemStack(FieldKey.INVENTORY_ITEM);
                    } catch (Exception ex) {
                        inv[slot] = null;
                        Slimefun.logger()
                                .log(
                                        Level.SEVERE,
                                        "加载目标物品失败, 请检查实际数据 [" + universalData.getKey() + ":" + slot + "]",
                                        ex);
                    }
                }

                universalData.setMenu(new UniversalMenu(preset, universalData.getUUID(), l, inv));

                var content = universalData.getMenuContents();
                if (content != null) {
                    invSnapshots.put(universalData.getKey(), new InvSnapshot(content));
                }
            }

            removeBlockData(l);

            if (Slimefun.getRegistry().getTickerBlocks().contains(universalData.getSfId())) {
                Slimefun.getTickerTask()
                        .enableTicker(universalData.getLastPresent().toLocation(), universalData.getUUID());
            }
        } catch (Exception e) {
            Slimefun.logger().log(Level.WARNING, "迁移机器人数据时出现错误", e);
        }
    }
}
