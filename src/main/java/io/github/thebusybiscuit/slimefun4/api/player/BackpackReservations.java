package io.github.thebusybiscuit.slimefun4.api.player;

import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Exclusive claims used by CoreagesRecycle while a backpack's contents are being settled. */
public final class BackpackReservations {
    private static Map<UUID, UUID> claims;

    private BackpackReservations() {}

    private static Path directory() {
        return Slimefun.instance().getDataFolder().toPath().resolve("backpack-reservations");
    }

    private static void load() throws IOException {
        if (claims != null) return;
        var saved = new HashMap<UUID, UUID>();
        Path dir = directory();
        Files.createDirectories(dir);
        try (var paths = Files.newDirectoryStream(dir, "*.claim")) {
            for (Path p : paths) {
                String name = p.getFileName().toString();
                saved.put(UUID.fromString(name.substring(0, name.length() - 6)), UUID.fromString(Files.readString(p)));
            }
        }
        claims = saved;
    }

    public static synchronized boolean isHeld(UUID backpack) {
        try {
            load();
            return claims.containsKey(backpack);
        } catch (IOException e) {
            throw new UncheckedIOException("无法读取背包交易锁。", e);
        }
    }

    public static synchronized boolean owns(UUID backpack, UUID order) {
        return isHeld(backpack) && order.equals(claims.get(backpack));
    }

    public static synchronized void hold(UUID backpack, UUID order) {
        if (owns(backpack, order)) return;
        if (isHeld(backpack)) throw new IllegalStateException("背包已有待处理订单。");
        Path dir = directory();
        try {
            Path tmp = Files.createTempFile(dir, "pending-", ".tmp");
            try {
                Files.writeString(
                        tmp, order.toString(), StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
                try (var channel = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
                    channel.force(true);
                }
                Files.move(tmp, dir.resolve(backpack + ".claim"), StandardCopyOption.ATOMIC_MOVE);
                claims.put(backpack, order);
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("无法保存背包交易锁。", e);
        }
    }

    public static synchronized void release(UUID backpack, UUID order) {
        if (!owns(backpack, order)) return;
        try {
            Files.delete(directory().resolve(backpack + ".claim"));
            claims.remove(backpack);
        } catch (IOException e) {
            throw new UncheckedIOException("无法解除背包交易锁。", e);
        }
    }
}
