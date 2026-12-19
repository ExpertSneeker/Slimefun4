package io.github.thebusybiscuit.slimefun4.core.services.profiler;

import city.norain.slimefun4.utils.SlimefunPoolExecutor;
import city.norain.slimefun4.utils.StringUtil;
import com.google.common.util.concurrent.AtomicDouble;
import io.github.thebusybiscuit.slimefun4.api.SlimefunAddon;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.services.profiler.inspectors.ConsolePerformanceInspector;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.tasks.TickerTask;
import io.github.thebusybiscuit.slimefun4.utils.NumberUtils;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import javax.annotation.Nonnull;
import org.apache.commons.lang.Validate;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.block.Block;
import org.bukkit.scheduler.BukkitScheduler;

/**
 * The {@link SlimefunProfiler} works closely to the {@link TickerTask} and is
 * responsible for monitoring that task.
 * It collects timings data for any ticked {@link Block} and the corresponding {@link SlimefunItem}.
 * This allows developers to identify laggy {@link SlimefunItem SlimefunItems} or {@link SlimefunAddon SlimefunAddons}.
 * But it also enables Server Admins to locate lag-inducing areas on the {@link Server}.
 *
 * @author TheBusyBiscuit
 * @see TickerTask
 */
public class SlimefunProfiler {

    /**
     * A minecraft server tick is 50ms and Slimefun ticks are stretched
     * across two ticks (sync and async blocks), so we use 100ms as a reference here
     */
    private static final int MAX_TICK_DURATION = 100;

    /**
     * Our internal instance of {@link SlimefunThreadFactory}, it provides the naming
     * convention for our {@link Thread} pool and also the count of this pool.
     */
    private final SlimefunThreadFactory threadFactory = new SlimefunThreadFactory(2);

    /**
     * This is our {@link Thread} pool to evaluate timings data.
     * We cannot use the {@link BukkitScheduler} here because we need to evaluate
     * this data in split seconds.
     * So we cannot simply wait until the next server tick for this.
     */
    private final ExecutorService executor =
            Executors.newFixedThreadPool(threadFactory.getThreadCount(), threadFactory);

    /**
     * All possible values of {@link PerformanceRating}.
     * We cache these for fast access since Enum#values() creates
     * an array everytime it is called.
     */
    private final PerformanceRating[] performanceRatings = PerformanceRating.values();

    // A generation owns the map, all reservations and the completion signal. Never reuse it.
    private static final class Frame {
        final long began = System.nanoTime();
        final Map<ProfiledBlock, Long> timings;
        // One reference belongs to start()/stop(). A sync handoff may outlive stop().
        final AtomicInteger queued = new AtomicInteger(1);
        volatile boolean expired;
        volatile boolean workerFailed;
        final CompletableFuture<Void> drained = new CompletableFuture<>();
        volatile boolean collecting;

        Frame(boolean collecting, int size) {
            this.collecting = collecting;
            this.timings = new ConcurrentHashMap<>(Math.min(131072, Math.max(16, size)));
        }

        boolean acquire(int amount) {
            if (!collecting) return false;
            queued.addAndGet(amount);
            if (collecting) return true;
            release(amount);
            return false;
        }

        void release(int amount) {
            int left = queued.addAndGet(-amount);
            if (left < 0 || (left == 0 && collecting)) {
                drained.completeExceptionally(new IllegalStateException("Unpaired profiler submission"));
            } else if (left == 0) {
                drained.complete(null);
            }
        }
    }

    private final Frame inactive = new Frame(false, 0);
    private volatile Frame current = inactive;
    // A task may still be queued when the dispatcher's get(timeout) returns.
    // Nested generator and cargo calls must never inherit the next generation.
    private final ThreadLocal<Frame> dispatched = new ThreadLocal<>();
    private final List<SlimefunPoolExecutor> threadPools = new CopyOnWriteArrayList<>();
    private volatile long totalElapsedTime;
    private long latestStarted;
    private final List<PerformanceInspector> requests = new ArrayList<>();

    public boolean isProfiling() {
        Frame frame = dispatched.get();
        return frame == null ? current.collecting : frame != inactive && !frame.expired && !frame.drained.isDone();
    }

    private Frame context() {
        Frame frame = dispatched.get();
        return frame == null ? current : frame;
    }

    private Frame acquireEntries(int amount) {
        Frame frame = dispatched.get();
        if (frame == null) {
            frame = current;
            return frame.acquire(amount) ? frame : null;
        }
        if (frame == inactive || frame.expired || frame.drained.isDone()) return null;
        // The caller holds its parent reservation until the callback returns.
        frame.queued.addAndGet(amount);
        return frame;
    }

    private final AtomicLong totalMsTicked = new AtomicLong();
    private final AtomicInteger ticksPassed = new AtomicInteger();
    private final AtomicLong totalNsTicked = new AtomicLong();
    private final AtomicDouble averageTimingsPerMachine = new AtomicDouble();

    /**
     * This method terminates the {@link SlimefunProfiler}.
     * We need to call this method when the {@link Server} shuts down to prevent any
     * of our {@link Thread Threads} from being kept alive.
     */
    public void kill() {
        executor.shutdown();
        Slimefun.getTickerTask().getTickExecutor().shutdown();
        Slimefun.getTickerTask().getOperateExecutor().shutdown();
    }

    /**
     * This method starts the profiling, data from previous runs will be cleared.
     */
    public synchronized void start() {
        current.collecting = false;
        current = new Frame(true, current.timings.size());
    }

    /**
     * This method starts a new profiler entry.
     *
     * @return A timestamp, best fed back into {@link #closeEntry(Location, SlimefunItem, long)}
     */
    public long newEntry() {
        return acquireEntries(1) == null ? 0 : System.nanoTime();
    }

    /**
     * This method schedules a given amount of entries for the future.
     * Be careful to {@link #closeEntry(Location, SlimefunItem, long)} all of them again!
     * No {@link PerformanceSummary} will be sent until all entries were closed.
     *
     * If the specified amount is negative, scheduled entries will be removed
     *
     * @param amount The amount of entries that should be scheduled. Can be negative
     */
    public void scheduleEntries(int amount) {
        if (amount > 0) {
            acquireEntries(amount);
        } else if (amount < 0) {
            Frame frame = context();
            if (frame.collecting || (frame != inactive && frame == dispatched.get())) frame.release(-amount);
        }
    }

    /** Discard a skipped generator without creating a fake machine timing. */
    public void discardEntry(long timestamp) {
        Frame frame = context();
        if (frame != inactive && timestamp != 0 && timestamp - frame.began >= 0) {
            frame.release(1);
        }
    }

    /** A dispatch owns one reservation until it either runs or is cancelled. */
    public Reservation reserveEntry() {
        return reserveEntry(true);
    }

    public Reservation reserveEntry(boolean enabled) {
        return new Reservation(enabled ? acquireEntries(1) : null);
    }

    public final class Reservation implements AutoCloseable {
        private final Frame owner;
        private int remaining;

        private Reservation(Frame frame) {
            owner = frame;
            remaining = owner == null ? 0 : 1;
        }

        public Runnable bind(Runnable action) {
            return () -> {
                Frame previous = dispatched.get();
                dispatched.set(owner == null ? inactive : owner);
                try {
                    action.run();
                } finally {
                    if (previous == null) dispatched.remove();
                    else dispatched.set(previous);
                }
            };
        }

        /** Invalidate the report, never cancel or resubmit a machine operation. */
        public void invalidate(Throwable failure) {
            if (owner != null) owner.drained.completeExceptionally(failure);
        }

        /** Count the actual late callback, not just the dispatcher's timeout. Never block its worker. */
        public void expireDispatch(CompletableFuture<?> completion) {
            if (owner == null) return;
            owner.expired = true;
            owner.queued.incrementAndGet();
            completion.whenComplete((ignored, failure) -> {
                if (failure != null) owner.drained.completeExceptionally(failure);
                owner.release(1);
            });
        }

        /** Preserve a normally reported machine error, but never certify a mixed failure as safe. */
        public void workerFailed() {
            if (owner != null) owner.workerFailed = true;
        }

        /** The scheduler can reject work or return null while disabling the plugin. */
        public void runSync(Runnable action) {
            try {
                if (Slimefun.runSync(bind(() -> {
                            try (this) {
                                action.run();
                            }
                        }))
                        == null) close();
            } catch (RuntimeException | Error ex) {
                invalidate(ex);
                close();
                throw ex;
            }
        }

        /** Called on the consuming thread after the cargo event has finalized the inputs. */
        public void add(int amount) {
            if (remaining > 0 && amount > 0) {
                owner.queued.addAndGet(amount);
                remaining += amount;
            }
        }

        public long closeEntry(@Nonnull Location location, @Nonnull SlimefunItem item, long timestamp) {
            if (remaining == 0 || timestamp == 0) return 0;
            remaining--;
            return submit(owner, location, item, timestamp);
        }

        @Override
        public void close() {
            if (remaining > 0) {
                owner.release(remaining);
                remaining = 0;
            }
        }
    }

    /**
     * This method closes a previously started entry.
     * Make sure to call {@link #newEntry()} to get the timestamp in advance.
     *
     * @param l         The {@link Location} of our {@link Block}
     * @param item      The {@link SlimefunItem} at this {@link Location}
     * @param timestamp The timestamp marking the start of this entry, you can retrieve it using {@link #newEntry()}
     * @return The total timings of this entry
     */
    public long closeEntry(@Nonnull Location l, @Nonnull SlimefunItem item, long timestamp) {
        Validate.notNull(l, "Location must not be null!");
        Validate.notNull(item, "You need to specify a SlimefunItem!");

        if (timestamp == 0) {
            return 0;
        }

        Frame frame = context();
        // Legacy start/close pairs cannot be charged to a later generation.
        if (frame == inactive || timestamp - frame.began < 0 || (!frame.collecting && frame.queued.get() <= 0)) {
            return System.nanoTime() - timestamp;
        }
        return submit(frame, l, item, timestamp);
    }

    private long submit(Frame owner, Location location, SlimefunItem item, long timestamp) {
        long elapsed = System.nanoTime() - timestamp;
        executor.execute(() -> {
            try {
                owner.timings.merge(new ProfiledBlock(location, item), elapsed, Long::sum);
            } catch (RuntimeException | LinkageError ex) {
                owner.drained.completeExceptionally(ex);
                throw ex;
            } finally {
                owner.release(1);
            }
        });
        return elapsed;
    }

    /** Seal this generation. Never sleep a profiler worker while waiting for the other worker. */
    public synchronized void stop() {
        Frame frame = current;
        if (!frame.collecting) return;
        frame.collecting = false;
        frame.release(1);
        if (Slimefun.instance() == null || !Slimefun.instance().isEnabled()) return;

        // A request arriving after stop belongs to the next report, even if this one is still draining.
        List<PerformanceInspector> recipients = List.copyOf(requests);
        requests.clear();
        frame.drained
                .orTimeout(4, TimeUnit.SECONDS)
                .whenCompleteAsync(
                        (ignored, failure) -> {
                            if (failure != null || frame.queued.get() != 0 || frame.expired) {
                                boolean sealedExpiry = failure == null
                                        && frame.expired
                                        && !frame.workerFailed
                                        && frame.queued.get() == 0;
                                for (PerformanceInspector inspector : recipients) {
                                    if (sealedExpiry
                                            && inspector instanceof ConsolePerformanceInspector console
                                            && console.receipt("expired")) continue;
                                    inspector.sendMessage(
                                            "Your timings report has timed out or is inconsistent, pending samples: "
                                                    + frame.queued.get());
                                }
                                return;
                            }
                            try {
                                finishReport(frame, recipients);
                            } catch (RuntimeException | LinkageError ex) {
                                Slimefun.logger().log(Level.WARNING, "Could not format profiler report", ex);
                            }
                        },
                        executor);
    }

    public void registerPool(SlimefunPoolExecutor executor) {
        Validate.notNull(executor, "Cannot register a null SlimefunPoolExecutor");

        if (threadPools.contains(executor)) {
            // Already registered
            return;
        }

        threadPools.add(executor);
    }

    private void finishReport(Frame frame, List<PerformanceInspector> recipients) {
        long total = frame.timings.values().stream().mapToLong(Long::longValue).sum();
        synchronized (this) {
            if (latestStarted == 0 || frame.began - latestStarted >= 0) {
                latestStarted = frame.began;
                totalElapsedTime = total;
                averageTimingsPerMachine.set(frame.timings.isEmpty() ? 0 : (double) total / frame.timings.size());
            }
        }
        totalMsTicked.addAndGet(TimeUnit.NANOSECONDS.toMillis(total));
        totalNsTicked.addAndGet(total);
        ticksPassed.incrementAndGet();

        if (!recipients.isEmpty()) {
            PerformanceSummary summary = new PerformanceSummary(this, total, frame.timings);
            for (PerformanceInspector inspector : recipients) {
                if (inspector instanceof ConsolePerformanceInspector console) console.receipt("open");
                summary.send(inspector);
                if (inspector instanceof ConsolePerformanceInspector console) console.receipt("done");
            }
        }
    }

    /**
     * This method requests a summary for the given {@link PerformanceInspector}.
     * The summary will be sent upon the next available moment in time.
     *
     * @param inspector The {@link PerformanceInspector} who shall receive this summary.
     */
    public synchronized void requestSummary(@Nonnull PerformanceInspector inspector) {
        Validate.notNull(inspector, "Cannot request a summary for null");

        requests.add(inspector);
    }

    @Nonnull
    protected Map<String, Long> getByItem() {
        Map<String, Long> map = new HashMap<>();

        for (Map.Entry<ProfiledBlock, Long> entry : current.timings.entrySet()) {
            map.merge(entry.getKey().getId(), entry.getValue(), Long::sum);
        }

        return map;
    }

    @Nonnull
    protected Map<String, Long> getByPlugin() {
        Map<String, Long> map = new HashMap<>();

        for (Map.Entry<ProfiledBlock, Long> entry : current.timings.entrySet()) {
            map.merge(entry.getKey().getAddon().getName(), entry.getValue(), Long::sum);
        }

        return map;
    }

    @Nonnull
    protected Map<String, Long> getByChunk() {
        Map<String, Long> map = new HashMap<>();

        for (Map.Entry<ProfiledBlock, Long> entry : current.timings.entrySet()) {
            ProfiledBlock block = entry.getKey();
            String world = block.getWorld().getName();
            int x = block.getChunkX();
            int z = block.getChunkZ();

            map.merge(world + " (" + x + ',' + z + ')', entry.getValue(), Long::sum);
        }

        return map;
    }

    protected int getBlocksInChunk(@Nonnull String chunk) {
        Validate.notNull(chunk, "The chunk cannot be null!");
        int blocks = 0;

        for (ProfiledBlock block : current.timings.keySet()) {
            String world = block.getWorld().getName();
            int x = block.getChunkX();
            int z = block.getChunkZ();

            if (chunk.equals(world + " (" + x + ',' + z + ')')) {
                blocks++;
            }
        }

        return blocks;
    }

    protected int getBlocksOfId(@Nonnull String id) {
        Validate.notNull(id, "The id cannot be null!");
        int blocks = 0;

        for (ProfiledBlock block : current.timings.keySet()) {
            if (block.getId().equals(id)) {
                blocks++;
            }
        }

        return blocks;
    }

    protected int getBlocksFromPlugin(@Nonnull String pluginName) {
        Validate.notNull(pluginName, "The Plugin name cannot be null!");
        int blocks = 0;

        for (ProfiledBlock block : current.timings.keySet()) {
            if (block.getAddon().getName().equals(pluginName)) {
                blocks++;
            }
        }

        return blocks;
    }

    protected float getPercentageOfTick() {
        return percentageOf(totalElapsedTime);
    }

    static float percentageOf(long nanos) {
        float millis = nanos / 1000000.0F;
        float fraction = (millis * 100.0F) / MAX_TICK_DURATION;

        return Math.round((fraction * 100.0F) / 100.0F);
    }

    /**
     * This method returns the current {@link PerformanceRating}.
     *
     * @return The current performance grade
     */
    @Nonnull
    public PerformanceRating getPerformance() {
        return ratingOf(getPercentageOfTick());
    }

    PerformanceRating ratingOf(float percentage) {

        for (PerformanceRating rating : performanceRatings) {
            if (rating.test(percentage)) {
                return rating;
            }
        }

        return PerformanceRating.UNKNOWN;
    }

    @Nonnull
    public String getTime() {
        return NumberUtils.getAsMillis(totalElapsedTime);
    }

    public int getTickRate() {
        return Slimefun.getTickerTask().getTickRate();
    }

    /**
     * This method checks whether the {@link SlimefunProfiler} has collected timings on
     * the given {@link Block}
     *
     * @param b The {@link Block}
     * @return Whether timings of this {@link Block} have been collected
     */
    public boolean hasTimings(@Nonnull Block b) {
        Validate.notNull(b, "Cannot get timings for a null Block");

        return current.timings.containsKey(new ProfiledBlock(b));
    }

    public String getTime(@Nonnull Block b) {
        Validate.notNull(b, "Cannot get timings for a null Block");

        long time = current.timings.getOrDefault(new ProfiledBlock(b), 0L);
        return NumberUtils.getAsMillis(time);
    }

    public String getTime(@Nonnull Chunk chunk) {
        Validate.notNull(chunk, "Cannot get timings for a null Chunk");

        long time = getByChunk()
                .getOrDefault(chunk.getWorld().getName() + " (" + chunk.getX() + ',' + chunk.getZ() + ')', 0L);
        return NumberUtils.getAsMillis(time);
    }

    public String getTime(@Nonnull SlimefunItem item) {
        Validate.notNull(item, "Cannot get timings for a null SlimefunItem");

        long time = getByItem().getOrDefault(item.getId(), 0L);
        return NumberUtils.getAsMillis(time);
    }

    /**
     * Get and reset the average millisecond timing for this {@link SlimefunProfiler}.
     *
     * @return The average millisecond timing for this {@link SlimefunProfiler}.
     */
    public long getAndResetAverageTimings() {
        long l = totalMsTicked.get() / ticksPassed.get();
        totalMsTicked.set(0);
        ticksPassed.set(0);

        return l;
    }

    /**
     * Get and reset the average nanosecond timing for this {@link SlimefunProfiler}.
     *
     * @return The average nanosecond timing for this {@link SlimefunProfiler}.
     */
    public double getAndResetAverageNanosecondTimings() {
        long l = totalNsTicked.get() / ticksPassed.get();
        totalNsTicked.set(0);
        ticksPassed.set(0);

        return l;
    }

    /**
     * Get and reset the average millisecond timing for each machine.
     *
     * @return The average millisecond timing for each machine.
     */
    public double getAverageTimingsPerMachine() {
        return averageTimingsPerMachine.getAndSet(0);
    }

    public String getThreadPoolStatus() {
        StringBuilder sb = new StringBuilder();
        sb.append("线程池状态 [ 运行中 | 已完成 | 总任务 | 队列大小 ]\n");

        for (SlimefunPoolExecutor executor : threadPools) {
            sb.append(executor.getName())
                    .append(" (")
                    .append(executor.getCorePoolSize())
                    .append(" / ")
                    .append(executor.getMaximumPoolSize())
                    .append(") ")
                    .append(": ")
                    .append("\n")
                    .append(executor.getActiveCount())
                    .append(" | ")
                    .append(executor.getCompletedTaskCount())
                    .append(" | ")
                    .append(executor.getTaskCount())
                    .append(" | ")
                    .append(executor.getQueue().size())
                    .append("\n");
        }

        return sb.toString();
    }

    public String snapshotThreads() {
        StringBuilder sb = new StringBuilder();
        final ThreadMXBean threadMXBean = ManagementFactory.getThreadMXBean();
        for (SlimefunPoolExecutor threadPool : threadPools) {
            for (long id : threadPool.getRunningThreads()) {
                sb.append(StringUtil.formatDetailedThreadInfo(threadMXBean.getThreadInfo(id, 100)))
                        .append("\n");
            }
        }

        return sb.toString();
    }
}
