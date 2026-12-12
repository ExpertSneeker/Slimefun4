package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.annotation.Nullable;

/**
 * 拆除后没能从库里删掉的方块记录（数据库长时间被锁等）。
 *
 * <p>记在数据库旁边的一个小文件里，每次改动都整份重写并落盘，所以停服、崩溃后仍然知道：
 * 这一格库里剩下的那一行是已经拆掉、物品已经掉过的机器。重启载入区块时不把它载入成方块，
 * 也不许在这格放新的 Slimefun 方块，等核对过身份（ID 与取证时的行指纹都一致）再删除。
 * 对不上的标为 manual，保留数据，留给人工核验。
 *
 * <p>回档（同时还原世界和数据库）时要把这个文件一起移走，否则会按旧记录核对。
 */
final class PendingBlockDeletes {
    static final String PENDING = "pending";
    static final String MANUAL = "manual";
    /** 取证时读不到库，指纹未知；这种条目只能人工核验 */
    static final String UNKNOWN = "?";

    record Entry(String lKey, String chunk, String sfId, String fingerprint, long time, String status) {
        Entry withStatus(String newStatus) {
            return new Entry(lKey, chunk, sfId, fingerprint, time, newStatus);
        }

        boolean isManual() {
            return MANUAL.equals(status);
        }
    }

    private static Logger log() {
        try {
            return Slimefun.logger();
        } catch (RuntimeException e) {
            return Logger.getLogger("Slimefun");
        }
    }

    private final Path file;
    private final Map<String, Entry> entries = new LinkedHashMap<>();

    PendingBlockDeletes(Path file) {
        this.file = file;
        load();
    }

    Path getFile() {
        return file;
    }

    private synchronized void load() {
        entries.clear();
        if (!Files.isRegularFile(file)) {
            return;
        }
        try {
            for (var line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.isBlank() || line.startsWith("#")) {
                    continue;
                }
                var p = line.split("\t", -1);
                if (p.length < 6) {
                    log().log(Level.SEVERE, "待删记录文件中有无法识别的一行，已忽略: {0}", line);
                    continue;
                }
                long time;
                try {
                    time = Long.parseLong(p[4]);
                } catch (NumberFormatException e) {
                    time = 0;
                }
                entries.put(p[0], new Entry(p[0], p[1], p[2], p[3], time, p[5]));
            }
            if (!entries.isEmpty()) {
                log().log(Level.WARNING, "读到 {0} 条拆除后未删掉的方块记录（{1}），载入区块时会处理", new Object[] {entries.size(), file});
            }
        } catch (IOException e) {
            log().log(Level.SEVERE, "读取待删记录文件失败: " + file, e);
        }
    }

    @Nullable synchronized Entry get(String lKey) {
        return entries.get(lKey);
    }

    synchronized boolean isCurrent(Entry entry) {
        return !entry.isManual() && entries.get(entry.lKey()) == entry;
    }

    synchronized int size() {
        return entries.size();
    }

    synchronized List<Entry> inChunk(String chunkKey) {
        var out = new ArrayList<Entry>();
        for (var e : entries.values()) {
            if (e.chunk().equals(chunkKey)) {
                out.add(e);
            }
        }
        return out;
    }

    synchronized void put(Entry entry) {
        entries.put(entry.lKey(), entry);
        save();
    }

    synchronized void remove(String lKey) {
        if (entries.remove(lKey) != null) {
            save();
        }
    }

    private void save() {
        try {
            if (entries.isEmpty()) {
                Files.deleteIfExists(file);
                return;
            }
            var parent = file.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            var sb = new StringBuilder("# 拆除后未删掉的 Slimefun 方块记录。列：位置、区块、ID、取证时的行指纹、时间、状态\n");
            for (var e : entries.values()) {
                sb.append(e.lKey())
                        .append('\t')
                        .append(e.chunk())
                        .append('\t')
                        .append(e.sfId())
                        .append('\t')
                        .append(e.fingerprint())
                        .append('\t')
                        .append(e.time())
                        .append('\t')
                        .append(e.status())
                        .append('\n');
            }
            var tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (var ch = FileChannel.open(
                    tmp, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                var bytes = ByteBuffer.wrap(sb.toString().getBytes(StandardCharsets.UTF_8));
                while (bytes.hasRemaining()) {
                    ch.write(bytes);
                }
                ch.force(true);
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            log().log(Level.SEVERE, "写入待删记录文件失败（重启后可能留下幽灵方块）: " + file, e);
        }
    }

    private final java.util.Set<String> archived = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** 追加一行到同目录的归档文件，删除幽灵行之前保存它的全部内容；同一位置同一内容只记一次 */
    synchronized void archive(String lKey, String fingerprint, String line) {
        var key = lKey + "|" + fingerprint;
        if (archived.contains(key)) {
            return;
        }
        var log = file.resolveSibling(file.getFileName().toString().replace(".tsv", "") + "-archive.log");
        try {
            Files.writeString(
                    log,
                    line + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.SYNC);
            archived.add(key);
        } catch (IOException e) {
            throw new UncheckedIOException("写入幽灵记录归档失败，保留原行并重试: " + log, e);
        }
    }
}
