package io.github.thebusybiscuit.slimefun4.core.services.profiler;

import io.github.bakedlibs.dough.common.ChatColors;
import io.github.thebusybiscuit.slimefun4.core.services.profiler.inspectors.PlayerPerformanceInspector;
import io.github.thebusybiscuit.slimefun4.utils.ChatUtils;
import io.github.thebusybiscuit.slimefun4.utils.NumberUtils;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.function.Function;
import javax.annotation.Nonnull;
import javax.annotation.ParametersAreNonnullByDefault;
import net.md_5.bungee.api.ChatColor;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.chat.hover.content.Content;
import net.md_5.bungee.api.chat.hover.content.Text;

class PerformanceSummary {

    // The threshold at which a Block or Chunk is significant enough to appear in /sf timings
    private static final int VISIBILITY_THRESHOLD = 260_000;
    private static final int MIN_ITEMS = 6;
    private static final int MAX_ITEMS = 20;

    private final SlimefunProfiler profiler;
    private final PerformanceRating rating;
    private final long totalElapsedTime;
    private final int totalTickedBlocks;
    private final float percentage;
    private final int tickRate;

    // All six maps are filled once from the same completed generation, never from the live profiler.
    private final Map<String, Long> chunks = new HashMap<>();
    private final Map<String, Long> plugins = new HashMap<>();
    private final Map<String, Long> items = new HashMap<>();
    private final Map<String, Integer> chunkCounts = new HashMap<>();
    private final Map<String, Integer> pluginCounts = new HashMap<>();
    private final Map<String, Integer> itemCounts = new HashMap<>();

    PerformanceSummary(@Nonnull SlimefunProfiler profiler, long totalElapsedTime, Map<ProfiledBlock, Long> samples) {
        this.profiler = profiler;
        this.percentage = SlimefunProfiler.percentageOf(totalElapsedTime);
        this.rating = profiler.ratingOf(percentage);
        this.totalElapsedTime = totalElapsedTime;
        this.totalTickedBlocks = samples.size();
        this.tickRate = profiler.getTickRate();

        samples.forEach((block, nanos) -> {
            String chunk = block.getWorld().getName() + " (" + block.getChunkX() + ',' + block.getChunkZ() + ')';
            String plugin = block.getAddon().getName();
            String item = block.getId();
            chunks.merge(chunk, nanos, Long::sum);
            plugins.merge(plugin, nanos, Long::sum);
            items.merge(item, nanos, Long::sum);
            chunkCounts.merge(chunk, 1, Integer::sum);
            pluginCounts.merge(plugin, 1, Integer::sum);
            itemCounts.merge(item, 1, Integer::sum);
        });
    }

    public void send(@Nonnull PerformanceInspector sender) {
        sender.sendMessage("");
        sender.sendMessage(ChatColor.GREEN + "===== Slimefun 性能分析器 =====");
        sender.sendMessage(
                ChatColor.GOLD + "Tick 总用时: " + ChatColor.YELLOW + NumberUtils.getAsMillis(totalElapsedTime));
        sender.sendMessage(ChatColor.GOLD
                + "Ticker 运行周期: "
                + ChatColor.YELLOW
                + NumberUtils.roundDecimalNumber(tickRate / 20.0)
                + "s ("
                + tickRate
                + " ticks)");
        sender.sendMessage(ChatColor.GOLD + "性能评分: " + getPerformanceRating());
        sender.sendMessage("");

        summarizeTimings(totalTickedBlocks, "block", sender, items, entry -> {
            int count = itemCounts.get(entry.getKey());
            String time = NumberUtils.getAsMillis(entry.getValue());
            String message = entry.getKey() + " - " + count + "x (%s)";

            if (count <= 1) {
                return String.format(message, time);
            }

            String average = NumberUtils.getAsMillis(entry.getValue() / count);

            if (sender.getOrderType() == SummaryOrderType.AVERAGE) {
                return String.format(message, average + " | 总用时: " + time);
            } else {
                return String.format(message, time + " | 平均用时: " + average);
            }
        });

        summarizeTimings(chunks.size(), "chunk", sender, chunks, entry -> {
            int count = chunkCounts.get(entry.getKey());
            String time = NumberUtils.getAsMillis(entry.getValue());

            return entry.getKey() + " - " + count + " block" + (count != 1 ? 's' : "") + " (" + time + ")";
        });

        summarizeTimings(plugins.size(), "plugin", sender, plugins, entry -> {
            int count = pluginCounts.get(entry.getKey());
            String time = NumberUtils.getAsMillis(entry.getValue());

            return entry.getKey() + " - " + count + " block" + (count != 1 ? 's' : "") + " (" + time + ")";
        });

        if (sender.isVerbose()) {
            sender.sendMessage("");
            sender.sendMessage(profiler.getThreadPoolStatus());
        }
    }

    @ParametersAreNonnullByDefault
    private void summarizeTimings(
            int count,
            String name,
            PerformanceInspector inspector,
            Map<String, Long> map,
            Function<Map.Entry<String, Long>, String> formatter) {
        Set<Entry<String, Long>> entrySet = map.entrySet();
        List<Entry<String, Long>> results = inspector.getOrderType().sort(itemCounts, entrySet);
        String prefix = count + " " + name + (count != 1 ? 's' : "");

        if (inspector instanceof PlayerPerformanceInspector playerPerformanceInspector) {
            TextComponent component = summarizeAsTextComponent(count, prefix, results, formatter);
            playerPerformanceInspector.sendMessage(component);
        } else {
            String text = summarizeAsString(inspector, count, prefix, results, formatter);
            inspector.sendMessage(text);
        }
    }

    @Nonnull
    @ParametersAreNonnullByDefault
    private TextComponent summarizeAsTextComponent(
            int count,
            String prefix,
            List<Map.Entry<String, Long>> results,
            Function<Entry<String, Long>, String> formatter) {
        TextComponent component = new TextComponent(prefix);
        component.setColor(ChatColor.YELLOW);

        if (count > 0) {
            TextComponent hoverComponent = new TextComponent("  (将鼠标放置到此处获取更多信息)");
            hoverComponent.setColor(ChatColor.GRAY);
            StringBuilder builder = new StringBuilder();

            int shownEntries = 0;
            int hiddenEntries = 0;

            for (Map.Entry<String, Long> entry : results) {
                if (shownEntries < MAX_ITEMS && (shownEntries < MIN_ITEMS || entry.getValue() > VISIBILITY_THRESHOLD)) {
                    builder.append("\n").append(ChatColor.YELLOW).append(formatter.apply(entry));
                    shownEntries++;
                } else {
                    hiddenEntries++;
                }
            }

            if (hiddenEntries > 0) {
                builder.append("\n\n&c+ &6").append(hiddenEntries).append(" more");
            }

            Content content = new Text(TextComponent.fromLegacyText(ChatColors.color(builder.toString())));
            hoverComponent.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, content));

            component.addExtra(hoverComponent);
        }

        return component;
    }

    @Nonnull
    @ParametersAreNonnullByDefault
    private String summarizeAsString(
            PerformanceInspector inspector,
            int count,
            String prefix,
            List<Entry<String, Long>> results,
            Function<Entry<String, Long>, String> formatter) {
        int shownEntries = 0;
        int hiddenEntries = 0;

        StringBuilder builder = new StringBuilder();
        builder.append(ChatColor.GOLD).append(prefix);

        if (count > 0) {
            builder.append(ChatColor.YELLOW);

            for (Map.Entry<String, Long> entry : results) {
                if (inspector.isVerbose()
                        || (shownEntries < MAX_ITEMS
                                && (shownEntries < MIN_ITEMS || entry.getValue() > VISIBILITY_THRESHOLD))) {
                    builder.append("\n  ");
                    builder.append(ChatColor.stripColor(formatter.apply(entry)));
                    shownEntries++;
                } else {
                    hiddenEntries++;
                }
            }

            if (hiddenEntries > 0) {
                builder.append("\n+ ").append(hiddenEntries).append(" more...");
            }
        }

        return builder.toString();
    }

    @Nonnull
    private String getPerformanceRating() {
        StringBuilder builder = new StringBuilder();
        builder.append(NumberUtils.getColorFromPercentage(100 - Math.min(percentage, 100)));

        int rest = 20;
        for (int i = (int) Math.min(percentage, 100); i >= 5; i = i - 5) {
            builder.append(':');
            rest--;
        }

        builder.append(ChatColor.DARK_GRAY)
                .append(":".repeat(Math.max(0, rest)))
                .append(" - ")
                .append(rating.getColor())
                .append(ChatUtils.humanize(rating.name()))
                .append(ChatColor.GRAY)
                .append(" (")
                .append(NumberUtils.roundDecimalNumber(percentage))
                .append("%)");

        return builder.toString();
    }
}
