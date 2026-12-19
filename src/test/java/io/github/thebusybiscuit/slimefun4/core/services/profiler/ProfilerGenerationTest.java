package io.github.thebusybiscuit.slimefun4.core.services.profiler;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.ASlimefunDataContainer;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.SlimefunAddon;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.attributes.EnergyNetProvider;
import io.github.thebusybiscuit.slimefun4.core.networks.energy.EnergyNet;
import io.github.thebusybiscuit.slimefun4.core.services.profiler.inspectors.ConsolePerformanceInspector;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.utils.NumberUtils;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongConsumer;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.ConsoleCommandSender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

class ProfilerGenerationTest {
    private static class Output implements PerformanceInspector {
        private final StringBuilder text = new StringBuilder();
        private final CountDownLatch done = new CountDownLatch(1);
        private Runnable next = () -> {};

        @Override
        public void sendMessage(String message) {
            String stripped = ChatColor.stripColor(message);
            text.append(stripped).append('\n');
            if (stripped.contains("Tick 总用时")) next.run();
            if (stripped.matches("(?s)\\d+ plugins?.*") || stripped.contains("timed out")) done.countDown();
        }

        String read() throws InterruptedException {
            assertTrue(done.await(8, TimeUnit.SECONDS), text::toString);
            return text.toString();
        }

        @Override
        public boolean isValid() {
            return true;
        }

        @Override
        public boolean isVerbose() {
            return false;
        }

        @Override
        public SummaryOrderType getOrderType() {
            return SummaryOrderType.HIGHEST;
        }
    }

    private final SlimefunProfiler profiler = new SlimefunProfiler() {
        @Override
        public int getTickRate() {
            return 10;
        }
    };
    private final World world = mock(World.class);
    private final SlimefunItem oldItem = mock(SlimefunItem.class);
    private final SlimefunItem newItem = mock(SlimefunItem.class);
    private final Location origin = new Location(world, -1, 64, -17);
    private MockedStatic<Slimefun> sf;

    @BeforeEach
    void init() {
        Slimefun plugin = mock(Slimefun.class);
        when(plugin.isEnabled()).thenReturn(true);
        sf = mockStatic(Slimefun.class);
        sf.when(Slimefun::instance).thenReturn(plugin);
        sf.when(Slimefun::getProfiler).thenReturn(profiler);
        when(world.getUID()).thenReturn(new UUID(1, 2));
        when(world.getName()).thenReturn("test");
        SlimefunAddon addon = mock(SlimefunAddon.class);
        when(addon.getName()).thenReturn("fixture");
        when(oldItem.getId()).thenReturn("OLD");
        when(oldItem.getAddon()).thenReturn(addon);
        when(newItem.getId()).thenReturn("NEW");
        when(newItem.getAddon()).thenReturn(addon);
    }

    @AfterEach
    void cleanup() throws Exception {
        if (sf != null) sf.close();
        var field = SlimefunProfiler.class.getDeclaredField("executor");
        field.setAccessible(true);
        var executor = (ExecutorService) field.get(profiler);
        executor.shutdownNow();
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
    }

    @Test
    void skippedGeneratorsDoNotLeakReservationsOrProduceEnergy() throws Exception {
        var machine = mock(SlimefunItem.class, withSettings().extraInterfaces(EnergyNetProvider.class));
        when(machine.getId()).thenReturn("GEN");
        SlimefunAddon owner = oldItem.getAddon();
        when(machine.getAddon()).thenReturn(owner);
        var generator = (EnergyNetProvider) machine;
        var network = mock(EnergyNet.class);
        var members = EnergyNet.class.getDeclaredField("generators");
        members.setAccessible(true);
        members.set(network, new HashMap<>(Map.of(origin, generator)));
        var tick = EnergyNet.class.getDeclaredMethod("tickAllGenerators", LongConsumer.class);
        tick.setAccessible(true);
        try (var storage = mockStatic(StorageCacheUtils.class);
                var items = mockStatic(SlimefunItem.class)) {
            items.when(() -> SlimefunItem.getById("NEW")).thenReturn(newItem);
            for (String kind : List.of("ok", "missing", "pending", "stale", "loading", "ok-again")) {
                var data = mock(ASlimefunDataContainer.class);
                when(data.isPendingRemove()).thenReturn(kind.equals("pending"));
                when(data.getSfId()).thenReturn(kind.equals("stale") ? "NEW" : "GEN");
                when(data.isDataLoaded()).thenReturn(!kind.equals("loading"));
                when(generator.getGeneratedOutputLong(origin, data)).thenReturn(21L);
                storage.when(() -> StorageCacheUtils.getDataContainer(origin))
                        .thenReturn(kind.equals("missing") ? null : data);
                var calls = new AtomicInteger();
                LongConsumer closed = nanos -> calls.incrementAndGet();
                profiler.start();
                var output = new Output();
                profiler.requestSummary(output);
                long supply = (long) tick.invoke(network, closed);
                profiler.stop();
                String report = output.read();
                boolean ok = kind.startsWith("ok");
                assertEquals(ok ? 21 : 0, supply, kind);
                assertEquals(ok ? 1 : 0, calls.get(), kind);
                assertTrue(report.contains(ok ? "GEN - 1x" : "0 blocks"), report);
                if (kind.equals("loading")) storage.verify(() -> StorageCacheUtils.requestLoad(data), times(1));
            }
        }
    }

    @Test
    void queuedWorkerMergesAtIdenticalOrDistinctLocationCannotEnterNextReport() throws Exception {
        var field = SlimefunProfiler.class.getDeclaredField("executor");
        field.setAccessible(true);
        var executor = (ExecutorService) field.get(profiler);
        for (boolean same : List.of(true, false)) {
            var held = new CountDownLatch(2);
            var release = new CountDownLatch(1);
            var a = new Output();
            var b = new Output();
            try {
                for (int i = 0; i < 2; i++)
                    executor.execute(() -> {
                        held.countDown();
                        try {
                            release.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    });
                assertTrue(held.await(3, TimeUnit.SECONDS));
                profiler.start();
                profiler.requestSummary(a);
                profiler.closeEntry(origin, oldItem, profiler.newEntry());
                profiler.stop();
                profiler.start();
                profiler.requestSummary(b);
                profiler.closeEntry(same ? origin : new Location(world, 30, 64, 30), newItem, profiler.newEntry());
                profiler.stop();
                assertTrue(profiler.getByItem().isEmpty());
            } finally {
                release.countDown();
            }
            String before = a.read(), after = b.read();
            assertTrue(before.contains("OLD - 1x") && !before.contains("NEW"), before);
            assertTrue(after.contains("NEW - 1x") && !after.contains("OLD"), after);
            assertEquals(1, profiler.getByItem().size());
            assertTrue(profiler.getByItem().containsKey("NEW"));
        }
    }

    @Test
    void rolloverBetweenHeaderAndRowsCannotChangeTheTable() throws Exception {
        Output old = new Output();
        old.next = profiler::start;
        profiler.start();
        long elapsed = profiler.closeEntry(origin, oldItem, profiler.newEntry());
        elapsed += profiler.closeEntry(origin, oldItem, profiler.newEntry());
        elapsed += profiler.closeEntry(new Location(world, -2, 64, -19), oldItem, profiler.newEntry());
        profiler.requestSummary(old);
        profiler.stop();
        String report = old.read();
        String millis = NumberUtils.getAsMillis(elapsed);
        assertTrue(report.contains("Tick 总用时: " + millis), report);
        assertTrue(report.contains("2 blocks\n  OLD - 2x (" + millis), report);
        assertTrue(report.contains("test (-1,-2) - 2 blocks (" + millis + ")"), report);
        assertTrue(report.contains("fixture - 2 blocks (" + millis + ")"), report);
        assertTrue(profiler.getByItem().isEmpty());
        assertTrue(profiler.isProfiling());
    }

    @Test
    void delayedSyncAndPartlyAbortedCargoKeepTheirOwnOwnerAndRequest() throws Exception {
        profiler.start();
        Output first = new Output();
        profiler.requestSummary(first);
        try (var reserved = profiler.reserveEntry()) {
            profiler.stop();
            Output second = new Output();
            profiler.requestSummary(second);
            profiler.start();
            profiler.closeEntry(origin, newItem, profiler.newEntry());
            profiler.stop();
            String later = second.read();
            assertTrue(later.contains("NEW - 1x"), later);
            assertFalse(later.contains("OLD"));
            assertEquals(1, first.done.getCount());
            reserved.add(3);
            reserved.closeEntry(origin, oldItem, System.nanoTime());
            reserved.closeEntry(new Location(world, 1, 64, 2), oldItem, System.nanoTime());
        }
        String report = first.read();
        assertTrue(report.contains("OLD - 2x"), report);
        assertFalse(report.contains("NEW"));
        assertTrue(report.contains("2 chunks"), report);
        assertEquals(1, profiler.getByItem().size());
        assertTrue(profiler.getByItem().containsKey("NEW"));
    }

    @Test
    void cancelledHandoffsSkippedGeneratorsAndLateInactiveCallbacksHaveNoPhantomRows() throws Exception {
        var inactive = profiler.reserveEntry();
        assertEquals(0, profiler.newEntry());
        profiler.start();
        try (var cancelled = profiler.reserveEntry()) {
            cancelled.add(4);
        }
        profiler.discardEntry(profiler.newEntry());
        profiler.discardEntry(0);
        profiler.scheduleEntries(2);
        profiler.scheduleEntries(-1);
        profiler.closeEntry(origin, newItem, System.nanoTime());
        try (inactive) {
            inactive.add(1);
            assertEquals(0, inactive.closeEntry(origin, oldItem, System.nanoTime()));
        }
        Output output = new Output();
        profiler.requestSummary(output);
        profiler.stop();
        String report = output.read();
        assertTrue(report.contains("NEW - 1x"), report);
        assertFalse(report.contains("OLD"));
        profiler.scheduleEntries(1);
        profiler.closeEntry(origin, oldItem, System.nanoTime());
        assertFalse(profiler.getByItem().containsKey("OLD"));
    }

    @Test
    void queuedWorkAfterTimeoutCannotBillTheNextGeneration() throws Exception {
        profiler.start();
        Output old = new Output();
        profiler.requestSummary(old);
        Runnable late;
        AtomicInteger jobs = new AtomicInteger();
        try (var reservation = profiler.reserveEntry()) {
            late = reservation.bind(() -> {
                assertFalse(profiler.isProfiling());
                assertEquals(0, profiler.newEntry());
                try (var child = profiler.reserveEntry()) {
                    assertEquals(0, child.closeEntry(origin, oldItem, System.nanoTime()));
                }
                jobs.incrementAndGet();
            });
            reservation.invalidate(new java.util.concurrent.TimeoutException());
            reservation.closeEntry(origin, oldItem, System.nanoTime());
        }
        profiler.stop();
        profiler.start();
        late.run();
        assertEquals(1, jobs.get());
        assertTrue(profiler.isProfiling());
        Output healthy = new Output();
        profiler.requestSummary(healthy);
        profiler.closeEntry(origin, newItem, profiler.newEntry());
        profiler.stop();
        String failed = old.read();
        assertTrue(failed.contains("timed out"), failed);
        assertFalse(failed.contains("Tick 总用时"), failed);
        String next = healthy.read();
        assertTrue(next.contains("NEW - 1x"), next);
        assertFalse(next.contains("OLD"), next);
    }

    @Test
    void validDelayedChildrenFinishTheirParentAndRestoreTheOuterScope() throws Exception {
        profiler.start();
        var first = new Output();
        profiler.requestSummary(first);
        var outer = profiler.reserveEntry();
        profiler.stop();
        profiler.start();
        var second = new Output();
        profiler.requestSummary(second);
        try (outer;
                var disabled = profiler.reserveEntry(false)) {
            outer.bind(() -> {
                        assertTrue(profiler.isProfiling());
                        profiler.discardEntry(profiler.newEntry());
                        profiler.scheduleEntries(2);
                        profiler.scheduleEntries(-2);
                        assertThrows(IllegalStateException.class, disabled.bind(() -> {
                            assertFalse(profiler.isProfiling());
                            throw new IllegalStateException();
                        })::run);
                        long timestamp = profiler.newEntry();
                        assertNotEquals(0, timestamp);
                        profiler.closeEntry(origin, oldItem, timestamp);
                        try (var nested = profiler.reserveEntry()) {
                            nested.closeEntry(new Location(world, 32, 64, 32), oldItem, System.nanoTime());
                        }
                    })
                    .run();
        }
        profiler.closeEntry(origin, newItem, profiler.newEntry());
        profiler.stop();
        String old = first.read(), next = second.read();
        assertTrue(old.contains("OLD - 2x"), old);
        assertFalse(old.contains("NEW"), old);
        assertTrue(next.contains("NEW - 1x"), next);
        assertFalse(next.contains("OLD"), next);
    }

    @Test
    void declinedSyncDispatchReleasesItsReservationAndDoesNotExecuteWork() throws Exception {
        profiler.start();
        var output = new Output();
        profiler.requestSummary(output);
        AtomicInteger calls = new AtomicInteger();
        profiler.reserveEntry().runSync(calls::incrementAndGet);
        profiler.closeEntry(origin, newItem, profiler.newEntry());
        profiler.stop();
        assertEquals(0, calls.get());
        String report = output.read();
        assertTrue(report.contains("NEW - 1x"), report);
    }

    @Test
    void onlyClosedDispatchExpiryGetsItsOwnTicketAndNoPartialRows() throws Exception {
        var console = mock(ConsoleCommandSender.class);
        profiler.start();
        var expired = profiler.reserveEntry();
        assertTrue(ConsolePerformanceInspector.withReceiptV2("localtest1", () -> {
            profiler.requestSummary(new ConsolePerformanceInspector(console, false, SummaryOrderType.HIGHEST));
            return true;
        }));
        var late = new java.util.concurrent.CompletableFuture<Void>();
        expired.expireDispatch(late);
        expired.close();
        profiler.stop();
        verifyNoInteractions(console);
        var other = mock(ConsoleCommandSender.class);
        profiler.start();
        assertTrue(ConsolePerformanceInspector.withReceiptV2("localtest2", () -> {
            profiler.requestSummary(new ConsolePerformanceInspector(other, false, SummaryOrderType.HIGHEST));
            return true;
        }));
        profiler.closeEntry(origin, newItem, profiler.newEntry());
        profiler.stop();
        verify(other, timeout(4000)).sendMessage("SFT2 id=localtest2 state=done");
        verify(other).sendMessage("SFT2 id=localtest2 state=open");
        verify(other, never()).sendMessage(contains("localtest1"));
        verifyNoInteractions(console);
        late.complete(null);
        verify(console, timeout(4000)).sendMessage("SFT2 id=localtest1 state=expired");
        verifyNoMoreInteractions(console);
        assertTrue(profiler.getByItem().containsKey("NEW"));
    }

    @Test
    void failedDispatchCannotLeaveTicketForLaterConsoleAndFailuresStayHard() {
        var console = mock(ConsoleCommandSender.class);
        assertThrows(
                IllegalStateException.class,
                () -> ConsolePerformanceInspector.withReceiptV2("localtest3", () -> {
                    throw new IllegalStateException("cancelled");
                }));
        assertFalse(ConsolePerformanceInspector.withReceiptV2("localtest4", () -> true));
        assertThrows(
                IllegalArgumentException.class, () -> ConsolePerformanceInspector.withReceiptV2("bad.id", () -> true));
        var plain = new ConsolePerformanceInspector(console, false, SummaryOrderType.HIGHEST);
        assertFalse(plain.receipt("open"));
        profiler.start();
        assertTrue(ConsolePerformanceInspector.withReceiptV2("localtest5", () -> {
            profiler.requestSummary(new ConsolePerformanceInspector(console, false, SummaryOrderType.HIGHEST));
            return true;
        }));
        try (var r = profiler.reserveEntry()) {
            r.expireDispatch(java.util.concurrent.CompletableFuture.completedFuture(null));
            r.invalidate(new IllegalStateException("failed scheduling"));
        }
        profiler.stop();
        verify(console, timeout(4000)).sendMessage(contains("inconsistent"));
        verify(console, never()).sendMessage(contains("state=expired"));
    }

    @Test
    void negativePendingDoesNotEmitPartialReportOrDisableNextGeneration() throws Exception {
        profiler.start();
        profiler.scheduleEntries(-2);
        Output invalid = new Output();
        profiler.requestSummary(invalid);
        profiler.stop();
        assertTrue(invalid.read().contains("inconsistent"));
        Output healthy = new Output();
        profiler.start();
        profiler.requestSummary(healthy);
        profiler.closeEntry(origin, newItem, profiler.newEntry());
        profiler.stop();
        assertTrue(healthy.read().contains("NEW - 1x"));
    }

    @Test
    void abandonedWorkerHandleTimesOutSeparatelyAndNextRoundCanFinishFirst() throws Exception {
        profiler.start();
        Output slow = new Output();
        profiler.requestSummary(slow);
        try (var handle = profiler.reserveEntry()) {
            profiler.stop();
            profiler.start();
            Output normal = new Output();
            profiler.closeEntry(origin, newItem, profiler.newEntry());
            profiler.requestSummary(normal);
            profiler.stop();
            assertTrue(normal.read().contains("NEW - 1x"));
            assertEquals(1, slow.done.getCount());
            assertTrue(slow.read().contains("timed out"));
            handle.closeEntry(origin, oldItem, System.nanoTime());
        }
        assertFalse(profiler.getByItem().containsKey("OLD"));
    }

    @Test
    void lateFailureMixedErrorAndUndrainedWorkMustNotBeCertified() {
        for (String type : java.util.List.of("late", "mixed", "pending")) {
            var console = mock(ConsoleCommandSender.class);
            profiler.start();
            assertTrue(ConsolePerformanceInspector.withReceiptV2("localtest6", () -> {
                profiler.requestSummary(new ConsolePerformanceInspector(console, false, SummaryOrderType.HIGHEST));
                return true;
            }));
            var late = new java.util.concurrent.CompletableFuture<Void>();
            try (var r = profiler.reserveEntry()) {
                r.expireDispatch(late);
                if (type.equals("mixed")) r.workerFailed();
            }
            profiler.stop();
            if (type.equals("late")) late.completeExceptionally(new IllegalStateException("callback failed"));
            if (type.equals("mixed")) late.complete(null);
            verify(console, timeout(6000)).sendMessage(contains("timed out or is inconsistent"));
            late.complete(null);
            verify(console, never()).sendMessage(contains("state=expired"));
        }
    }
}
