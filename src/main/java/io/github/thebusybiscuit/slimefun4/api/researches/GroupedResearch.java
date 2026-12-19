package io.github.thebusybiscuit.slimefun4.api.researches;

import io.github.thebusybiscuit.slimefun4.api.player.PlayerProfile;
import io.github.thebusybiscuit.slimefun4.core.guide.options.SlimefunGuideSettings;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.Set;
import java.util.function.Consumer;
import javax.annotation.Nonnull;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;

/**
 * One active guide entry with exact, read-only predecessor keys. No alias is an extra research,
 * a permission wildcard or a write performed by profile loading. The same deprecated key can give
 * access to two groups only when both groups explicitly declare that historical entitlement.
 */
public final class GroupedResearch extends Research {
    private final Set<NamespacedKey> legacy;

    public GroupedResearch(NamespacedKey key, int id, String name, int levels, NamespacedKey... predecessors) {
        super(key, id, name, levels);
        this.legacy = validatedKeys(key, predecessors);
    }

    static Set<NamespacedKey> validatedKeys(NamespacedKey key, NamespacedKey... predecessors) {
        var old = Set.of(predecessors);
        if (old.isEmpty()
                || old.contains(key)
                || old.stream().anyMatch(k -> !k.getNamespace().equals(key.getNamespace()))) {
            throw new IllegalArgumentException("Invalid legacy research keys for " + key);
        }
        return old;
    }

    public @Nonnull Set<NamespacedKey> legacyKeys() {
        return legacy;
    }

    public boolean inheritedFrom(Set<NamespacedKey> stored) {
        for (var key : legacy) {
            if (stored.contains(key)) return true;
        }
        return false;
    }

    /** Only guide purchases cost anything. Admin grants still follow the normal Research API. */
    public void purchase(Player p, Consumer<Player> callback) {
        if (!Bukkit.isPrimaryThread() || !isEnabled()) return;
        var profile = PlayerProfile.find(p).orElse(null);
        if (profile == null || profile.hasUnlocked(this)) return;
        boolean free = p.getGameMode() == GameMode.CREATIVE
                && Slimefun.getConfigManager().isFreeCreativeResearchingEnabled();
        boolean instant = free
                || Slimefun.getConfigManager().isLearningAnimationDisabled()
                || !SlimefunGuideSettings.hasLearningAnimationEnabled(p);
        new PlayerResearchTask(this, instant, callback).purchase(p, profile, free);
    }
}
