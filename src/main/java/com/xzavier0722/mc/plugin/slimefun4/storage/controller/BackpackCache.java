package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import io.github.thebusybiscuit.slimefun4.api.player.BackpackReservations;
import io.github.thebusybiscuit.slimefun4.api.player.PlayerBackpack;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class BackpackCache {
    private final Map<String, Map<Integer, PlayerBackpack>> numCache;
    private final Map<String, PlayerBackpack> uuidCache;

    BackpackCache() {
        numCache = new ConcurrentHashMap<>();
        uuidCache = new ConcurrentHashMap<>();
    }

    void put(PlayerBackpack backpack) {
        numCache.computeIfAbsent(backpack.getOwner().getUniqueId().toString(), k -> new ConcurrentHashMap<>())
                .put(backpack.getId(), backpack);
        uuidCache.put(backpack.getUniqueId().toString(), backpack);
    }

    public PlayerBackpack get(String pUuid, int num) {
        var map = numCache.get(pUuid);
        return map == null ? null : map.get(num);
    }

    public PlayerBackpack get(String uuid) {
        return uuidCache.get(uuid);
    }

    public void invalidate(String pUuid) {
        var cache = numCache.get(pUuid);
        if (cache == null) {
            return;
        }

        cache.values().removeIf(bp -> {
            synchronized (bp) {
                if (BackpackReservations.isHeld(bp.getUniqueId())) return false;
                uuidCache.remove(bp.getUniqueId().toString(), bp);
                bp.markInvalid();
                return true;
            }
        });
        if (cache.isEmpty()) numCache.remove(pUuid, cache);
    }

    void clean() {
        numCache.clear();
        uuidCache.clear();
    }
}
