package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PendingBlockDeletesTest {
    @Test
    void staleRetryCannotActOnReplacedOrManualEntry(@TempDir Path dir) {
        var j = new PendingBlockDeletes(dir.resolve("test.tsv"));
        var first = new PendingBlockDeletes.Entry(
                "world;1:2:3", "world;0:0", "CIRCUIT_PRESS", "abc", 1L, PendingBlockDeletes.PENDING);
        j.put(first);
        assertTrue(j.isCurrent(first));
        var other = first.withStatus(PendingBlockDeletes.PENDING);
        j.put(other);
        assertFalse(j.isCurrent(first));
        assertTrue(j.isCurrent(other));
        var manual = other.withStatus(PendingBlockDeletes.MANUAL);
        j.put(manual);
        assertFalse(j.isCurrent(other));
        assertFalse(j.isCurrent(manual));
    }

    @Test
    void failedArchiveMustBeRetriedBeforeDelete(@TempDir Path dir) throws Exception {
        var j = new PendingBlockDeletes(dir.resolve("test.tsv"));
        var target = dir.resolve("test-archive.log");
        Files.createDirectory(target);
        assertThrows(UncheckedIOException.class, () -> j.archive("loc", "hash", "data"));
        assertThrows(UncheckedIOException.class, () -> j.archive("loc", "hash", "data"));
        Files.delete(target);
        j.archive("loc", "hash", "data");
        j.archive("loc", "hash", "data");
        assertEquals("data\n", Files.readString(target));
    }

    @Test
    void survivesReloadAndIsRemovedWhenDone(@TempDir Path dir) throws Exception {
        var file = dir.resolve("block-storage-pending-deletes.tsv");
        var j = new PendingBlockDeletes(file);
        j.put(new PendingBlockDeletes.Entry(
                "world;1:2:3", "world;0:0", "CIRCUIT_PRESS", "abc", 1L, PendingBlockDeletes.PENDING));
        j.put(new PendingBlockDeletes.Entry(
                "world;40:2:3", "world;2:0", "DIAMOND_ANVIL", "def", 2L, PendingBlockDeletes.PENDING));
        assertTrue(Files.isRegularFile(file));

        // 模拟停服后重启：重新读文件
        var again = new PendingBlockDeletes(file);
        assertEquals(2, again.size());
        assertEquals("CIRCUIT_PRESS", again.get("world;1:2:3").sfId());
        assertEquals("abc", again.get("world;1:2:3").fingerprint());
        assertEquals(1, again.inChunk("world;2:0").size());

        again.put(again.get("world;40:2:3").withStatus(PendingBlockDeletes.MANUAL));
        assertTrue(new PendingBlockDeletes(file).get("world;40:2:3").isManual());

        again.remove("world;1:2:3");
        again.remove("world;40:2:3");
        assertNull(again.get("world;1:2:3"));
        assertFalse(Files.exists(file), "清单清空后删除文件");
        assertEquals(0, new PendingBlockDeletes(file).size());
    }
}
