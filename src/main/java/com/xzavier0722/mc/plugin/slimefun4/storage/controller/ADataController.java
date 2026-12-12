package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import city.norain.slimefun4.utils.SlimefunPoolExecutor;
import city.norain.slimefun4.utils.TaskTimer;
import com.xzavier0722.mc.plugin.slimefun4.storage.adapter.IDataSourceAdapter;
import com.xzavier0722.mc.plugin.slimefun4.storage.callback.IAsyncReadCallback;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.DataType;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.RecordSet;
import com.xzavier0722.mc.plugin.slimefun4.storage.common.ScopeKey;
import com.xzavier0722.mc.plugin.slimefun4.storage.task.DatabaseThreadFactory;
import com.xzavier0722.mc.plugin.slimefun4.storage.task.QueuedWriteTask;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.annotation.Nullable;
import javax.annotation.OverridingMethodsMustInvokeSuper;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

/**
 * {@link ADataController} 是 Slimefun 数据库控制器的抽象类，
 * 提供了对数据源适配器的访问和数据操作的基本方法。
 * <br/>
 * 该类提供了对数据库的增删查改操作以及异步读写的支持。
 */
@Slf4j
public abstract class ADataController {
    private final DataType dataType;
    private final Map<ScopeKey, QueuedWriteTask> scheduledWriteTasks;
    private final ScopedLock lock;

    private volatile IDataSourceAdapter<?> dataAdapter;
    /**
     * 数据库读取调度器
     */
    protected ExecutorService readExecutor;
    /**
     * 数据库写入调度器
     */
    protected ExecutorService writeExecutor;

    protected ExecutorService serialWriteExecutor;

    /**
     * 数据库回调调度器
     */
    @Getter
    protected ExecutorService callbackExecutor;
    /**
     * 标记当前控制器是否已被关闭
     */
    private volatile boolean destroyed = false;

    /**
     * The logger for this data controller.
     */
    protected final Logger logger;

    /**
     * Constructs a new ADataController.
     *
     * @param dataType The data type this controller manages
     */
    protected ADataController(DataType dataType) {
        this.dataType = dataType;
        scheduledWriteTasks = new ConcurrentHashMap<>();
        lock = new ScopedLock();
        logger = Logger.getLogger("SF-" + dataType.name() + "-Controller");
    }

    /**
     * 初始化 {@link ADataController}
     *
     * @param dataAdapter   The data source adapter
     * @param maxReadThread Maximum number of read threads
     * @param maxWriteThread Maximum number of write threads
     */
    @OverridingMethodsMustInvokeSuper
    public void init(IDataSourceAdapter<?> dataAdapter, int maxReadThread, int maxWriteThread) {
        this.dataAdapter = dataAdapter;
        dataAdapter.initStorage(dataType);
        dataAdapter.patch();
        readExecutor = new SlimefunPoolExecutor(
                "SF-" + dataType.name() + "-Read-Executor",
                maxReadThread,
                maxReadThread,
                10,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                new DatabaseThreadFactory("SF-" + dataType.name() + "-Read-Thread #"));

        writeExecutor = new SlimefunPoolExecutor(
                "SF-" + dataType.name() + "-Write-Executor",
                Math.max(maxWriteThread - 1, 1),
                Math.max(maxWriteThread - 1, 1),
                10,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                new DatabaseThreadFactory("SF-" + dataType.name() + "-Write-Thread #"));

        if (maxWriteThread > 1) {
            serialWriteExecutor = new SlimefunPoolExecutor(
                    "SF-" + dataType.name() + "-SerialWrite-Executor",
                    1,
                    1,
                    10,
                    TimeUnit.SECONDS,
                    new LinkedBlockingQueue<>(),
                    new DatabaseThreadFactory("SF-" + dataType.name() + "-SerialWrite-Thread #"));
        }

        callbackExecutor = new SlimefunPoolExecutor(
                "SF-" + dataType.name() + "-Callback-Executor",
                1,
                Math.max(1, Runtime.getRuntime().availableProcessors() / 2),
                10,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                new DatabaseThreadFactory("SF-" + dataType.name() + "-Callback-Thread #"));
    }

    /**
     * 正常关闭 {@link ADataController}
     */
    @OverridingMethodsMustInvokeSuper
    public void shutdown() {
        if (destroyed) {
            return;
        }
        destroyed = true;
        readExecutor.shutdownNow();
        callbackExecutor.shutdownNow();

        try {
            float totalTask = scheduledWriteTasks.size();
            var pendingTask = scheduledWriteTasks.size();
            var timer = new TaskTimer();

            while (pendingTask > 0) {
                var doneTaskPercent = String.format("%.1f", (totalTask - pendingTask) / totalTask * 100);
                logger.log(Level.INFO, "数据保存中，请稍候... 剩余 {0} 个任务 ({1}%)", new Object[] {pendingTask, doneTaskPercent});
                TimeUnit.SECONDS.sleep(1);
                var currentTask = scheduledWriteTasks.size();

                onShutdownWait();

                if (pendingTask == currentTask) {
                    if (timer.peek() / 1000 > 10) {
                        Slimefun.logger().log(Level.WARNING, "检测到耗时保存任务, 请将下面的线程堆栈 完整 发送给开发者以便定位问题: ");
                        Slimefun.logger()
                                .log(Level.WARNING, Slimefun.getProfiler().snapshotThreads());
                        // 数据库被锁时停服会持续等待，每 10 秒打印一次即可
                        timer.reset();
                    }
                } else {
                    timer.reset();
                }

                pendingTask = scheduledWriteTasks.size();
            }

            onShutdownWait();
            logger.info("数据保存完成.");
        } catch (InterruptedException e) {
            logger.log(Level.WARNING, "Exception thrown while saving data: ", e);
        }
        writeExecutor.shutdownNow();
        dataAdapter = null;
    }

    /**
     * 停服等待写队列清空时，在主线程上每秒调用一次。插件已停用、无法再排同步任务，
     * 写线程交来的主线程收尾工作（例如撤销没写进库的放置）在这里执行。
     */
    protected void onShutdownWait() {}

    protected void deleteDataDirectly(RecordKey key) {
        dataAdapter.deleteData(key);
    }

    protected boolean hasScheduledWrite(ScopeKey key) {
        return scheduledWriteTasks.containsKey(key);
    }

    protected void scheduleDeleteTask(ScopeKey scopeKey, RecordKey key, boolean forceScopeKey) {
        scheduleWriteTask(
                scopeKey,
                key,
                () -> {
                    dataAdapter.deleteData(key);
                },
                forceScopeKey);
    }

    protected void scheduleDeleteTask(
            ScopeKey scopeKey, RecordKey key, boolean forceScopeKey, @Nullable Consumer<Throwable> onGiveUp) {
        scheduleWriteTask(scopeKey, key, () -> dataAdapter.deleteData(key), forceScopeKey, onGiveUp);
    }

    protected void scheduleWriteTask(ScopeKey scopeKey, RecordKey key, RecordSet data, boolean forceScopeKey) {
        scheduleWriteTask(scopeKey, key, () -> dataAdapter.setData(key, data), forceScopeKey);
    }

    protected void scheduleWriteTask(ScopeKey scopeKey, RecordKey key, Runnable task, boolean forceScopeKey) {
        scheduleWriteTask(scopeKey, key, task, forceScopeKey, null);
    }

    /**
     * 数据库被锁（例如外部备份或其他工具占着写锁）时的重试间隔。连同驱动自带的等待，总共约 30 秒。
     * 重试在当前位置的写队列里原地进行，不打乱同一位置写入的先后顺序。
     */
    private static final long[] LOCKED_RETRY_DELAYS_MS = {500, 1000, 2000, 4000, 8000};

    /**
     * 停服时数据库仍被锁：此时放弃写入，物品栏、拆除、放置都会在重启后与世界不一致，所以继续等待，
     * 每 8 秒重试一次，最长等这么多秒（系统属性 slimefun.storage.shutdownLockWaitSeconds，默认 300）。
     */
    private static final long SHUTDOWN_LOCK_WAIT_MS =
            Long.getLong("slimefun.storage.shutdownLockWaitSeconds", 300L) * 1000L;

    static boolean isLockedError(Throwable error) {
        for (var cause = error; cause != null; cause = cause.getCause()) {
            var msg = cause.getMessage();
            if (msg != null
                    && (msg.contains("SQLITE_BUSY")
                            || msg.contains("SQLITE_LOCKED")
                            || msg.contains("database is locked"))) {
                return true;
            }
        }
        return false;
    }

    private Runnable retryWhenLocked(RecordKey key, Runnable task, @Nullable Consumer<Throwable> onGiveUp) {
        return () -> {
            int attempt = 0;
            long shutdownWaited = 0;
            while (true) {
                try {
                    task.run();
                    if (attempt > 0) {
                        Slimefun.logger().log(Level.INFO, "数据库解锁后写入成功（重试 {0} 次）: {1}", new Object[] {attempt, key});
                    }
                    return;
                } catch (RuntimeException e) {
                    if (isLockedError(e)
                            && attempt >= LOCKED_RETRY_DELAYS_MS.length
                            && destroyed
                            && shutdownWaited < SHUTDOWN_LOCK_WAIT_MS) {
                        Slimefun.logger().log(Level.WARNING, "停服中数据库仍被锁，继续等待后重试写入（已等 {0} 秒）: {1}", new Object[] {
                            shutdownWaited / 1000, key
                        });
                        try {
                            Thread.sleep(8000);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            giveUp(onGiveUp, e);
                            throw e;
                        }
                        shutdownWaited += 8000;
                        attempt++;
                        continue;
                    }
                    if (isLockedError(e) && attempt < LOCKED_RETRY_DELAYS_MS.length) {
                        Slimefun.logger().log(Level.WARNING, "数据库被锁，{0} 毫秒后重试写入（第 {1} 次）: {2}", new Object[] {
                            LOCKED_RETRY_DELAYS_MS[attempt], attempt + 1, key
                        });
                        try {
                            Thread.sleep(LOCKED_RETRY_DELAYS_MS[attempt++]);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            giveUp(onGiveUp, e);
                            throw e;
                        }
                        continue;
                    }
                    giveUp(onGiveUp, e);
                    throw e;
                }
            }
        };
    }

    private static void giveUp(@Nullable Consumer<Throwable> onGiveUp, Throwable e) {
        if (onGiveUp == null) {
            return;
        }
        try {
            onGiveUp.accept(e);
        } catch (Throwable t) {
            Slimefun.logger().log(Level.SEVERE, "写入失败后的处理出错", t);
        }
    }

    /**
     * 同 {@link #scheduleWriteTask(ScopeKey, RecordKey, Runnable, boolean)}，最终写入失败（重试用尽或非锁错误）时调用 onGiveUp。
     */
    protected void scheduleWriteTask(
            ScopeKey scopeKey,
            RecordKey key,
            Runnable rawTask,
            boolean forceScopeKey,
            @Nullable Consumer<Throwable> onGiveUp) {
        var task = retryWhenLocked(key, rawTask, onGiveUp);
        lock.lock(scopeKey);

        // log.info("schedule write scope [{}], key [{}]", scopeKey, key);

        try {
            var scopeToUse = forceScopeKey ? scopeKey : key;
            var queuedTask = scheduledWriteTasks.get(scopeKey);
            if (queuedTask == null && scopeKey != scopeToUse) {
                queuedTask = scheduledWriteTasks.get(scopeToUse);
            }

            if (queuedTask != null && queuedTask.queue(key, task)) {
                return;
            }

            queuedTask = new QueuedWriteTask() {
                @Override
                protected void onSuccess() {
                    scheduledWriteTasks.remove(scopeToUse, this);
                }

                @Override
                protected void onError(Throwable e) {
                    Slimefun.logger()
                            .log(
                                    Level.SEVERE,
                                    "[" + Thread.currentThread().getName()
                                            + "] Exception thrown while executing write task: ",
                                    e);
                }
            };
            queuedTask.queue(key, task);
            scheduledWriteTasks.put(scopeToUse, queuedTask);

            if (serialWriteExecutor != null && key.getScope().isSerial()) {
                serialWriteExecutor.submit(queuedTask);
            } else {
                writeExecutor.submit(queuedTask);
            }
        } finally {
            lock.unlock(scopeKey);
        }
    }

    protected boolean destroyed() {
        return destroyed;
    }

    protected void checkDestroy() {
        if (destroyed) {
            throw new IllegalStateException("Controller cannot be accessed after destroyed.");
        }
    }

    protected <T> void invokeCallback(IAsyncReadCallback<T> callback, T result) {
        if (callback == null) {
            return;
        }

        Runnable cb;
        if (result == null) {
            cb = callback::onResultNotFound;
        } else {
            cb = () -> callback.onResult(result);
        }

        if (callback.runOnMainThread()) {
            Slimefun.runSync(cb);
        } else {
            callbackExecutor.submit(cb);
        }
    }

    protected void scheduleReadTask(Runnable run) {
        checkDestroy();
        readExecutor.submit(run);
    }

    protected void scheduleWriteTask(Runnable run) {
        checkDestroy();
        writeExecutor.submit(run);
    }

    /**
     * 只在主键不存在时插入，返回是否真正写入。见 {@link IDataSourceAdapter#insertIfAbsent(RecordKey, RecordSet)}。
     */
    protected boolean insertIfAbsent(RecordKey key, RecordSet data) {
        return dataAdapter.insertIfAbsent(key, data);
    }

    protected List<RecordSet> getData(RecordKey key) {
        return getData(key, false);
    }

    protected List<RecordSet> getData(RecordKey key, boolean distinct) {
        return dataAdapter.getData(key, distinct);
    }

    protected void setData(RecordKey key, RecordSet data) {
        dataAdapter.setData(key, data);
    }

    protected void deleteData(RecordKey key) {
        dataAdapter.deleteData(key);
    }

    protected void abortScopeTask(ScopeKey key) {
        var task = scheduledWriteTasks.remove(key);
        if (task != null) {
            task.abort();
        }
    }

    public final DataType getDataType() {
        return dataType;
    }
}
