package com.xzavier0722.mc.plugin.slimefun4.storage.adapter;

import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataType;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import java.util.List;

public interface IDataSourceAdapter<T> {
    /**
     * 当前数据库架构版本号
     * 在数据库结构有变动时更新
     */
    int DATABASE_VERSION = 3;

    void prepare(T config);

    void initStorage(DataType type);

    void shutdown();

    void setData(RecordKey key, RecordSet item);

    /**
     * 只在主键不存在时插入一条新记录。
     * 与 {@link #setData(RecordKey, RecordSet)} 不同，这里必须让调用方知道插入有没有真正发生：
     * SQLite 的 {@code INSERT OR IGNORE} 遇到同主键旧行会静默放弃，调用方若不检查，
     * 新放置的方块只存在于缓存，重启后就会按旧行载入。
     *
     * @return 新记录已写入返回 true；同主键已有记录、未写入返回 false
     */
    default boolean insertIfAbsent(RecordKey key, RecordSet item) {
        setData(key, item);
        return true;
    }

    default List<RecordSet> getData(RecordKey key) {
        return getData(key, false);
    }

    List<RecordSet> getData(RecordKey key, boolean distinct);

    void deleteData(RecordKey key);

    void patch();
}
