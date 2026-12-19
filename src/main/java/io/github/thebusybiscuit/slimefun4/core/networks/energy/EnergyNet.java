package io.github.thebusybiscuit.slimefun4.core.networks.energy;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.ErrorReport;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.network.Network;
import io.github.thebusybiscuit.slimefun4.api.network.NetworkComponent;
import io.github.thebusybiscuit.slimefun4.core.attributes.EnergyNetComponent;
import io.github.thebusybiscuit.slimefun4.core.attributes.EnergyNetProvider;
import io.github.thebusybiscuit.slimefun4.core.attributes.HologramOwner;
import io.github.thebusybiscuit.slimefun4.core.attributes.ManagedCapacitor;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.implementation.SlimefunItems;
import io.github.thebusybiscuit.slimefun4.utils.NumberUtils;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;

/**
 * The {@link EnergyNet} is an implementation of {@link Network} that deals with
 * electrical energy being sent from and to nodes.
 *
 * @author meiamsome
 * @author TheBusyBiscuit
 *
 * @see Network
 * @see EnergyNetComponent
 * @see EnergyNetProvider
 * @see EnergyNetComponentType
 *
 */
public class EnergyNet extends Network implements HologramOwner {

    private static final int RANGE = 6;
    private final ReentrantLock settlement = new ReentrantLock();
    private boolean settled;
    private int lastSettlement;

    private final Map<Location, EnergyNetProvider> generators = new HashMap<>();
    private final Map<Location, EnergyNetComponent> capacitors = new HashMap<>();
    private final Map<Location, ManagedCapacitor> managedCapacitors = new HashMap<>();
    private final Map<Location, EnergyNetComponent> consumers = new HashMap<>();

    protected EnergyNet(@Nonnull Location l) {
        super(Slimefun.getNetworkManager(), l);
    }

    @Override
    public int getRange() {
        return RANGE;
    }

    /**
     * This creates an immutable {@link Map} of {@link EnergyNetProvider}s within this {@link EnergyNet} instance.
     *
     * @return An immutable {@link Map} of generators
     */
    public @Nonnull Map<Location, EnergyNetProvider> getGenerators() {
        return Collections.unmodifiableMap(generators);
    }

    /**
     * This creates an immutable {@link Map} of {@link EnergyNetComponentType#CAPACITOR} {@link EnergyNetComponent}s within this {@link EnergyNet} instance.
     *
     * @return An immutable {@link Map} of capacitors
     */
    public @Nonnull Map<Location, EnergyNetComponent> getCapacitors() {
        return Collections.unmodifiableMap(capacitors);
    }

    /**
     * This creates an immutable {@link Map} of {@link EnergyNetComponentType#CONSUMER} {@link EnergyNetComponent}s within this {@link EnergyNet} instance.
     *
     * @return An immutable {@link Map} of consumers
     */
    public @Nonnull Map<Location, EnergyNetComponent> getConsumers() {
        return Collections.unmodifiableMap(consumers);
    }

    @Override
    public @Nonnull String getId() {
        return "ENERGY_NETWORK";
    }

    @Override
    public NetworkComponent classifyLocation(@Nonnull Location l) {
        if (regulator.equals(l)) {
            return NetworkComponent.REGULATOR;
        }

        EnergyNetComponent component = getComponent(l);

        if (component == null) {
            return null;
        } else {
            return switch (component.getEnergyComponentType()) {
                case CONNECTOR, CAPACITOR -> NetworkComponent.CONNECTOR;
                case CONSUMER, GENERATOR -> NetworkComponent.TERMINUS;
                default -> null;
            };
        }
    }

    @Override
    public void onClassificationChange(Location l, NetworkComponent from, NetworkComponent to) {
        if (from == NetworkComponent.TERMINUS) {
            generators.remove(l);
            consumers.remove(l);
        }

        EnergyNetComponent component = getComponent(l);

        if (component != null) {
            switch (component.getEnergyComponentType()) {
                case CAPACITOR:
                    capacitors.put(l, component);
                    if (component instanceof ManagedCapacitor box) managedCapacitors.put(l, box);
                    break;
                case CONSUMER:
                    consumers.put(l, component);
                    break;
                case GENERATOR:
                    if (component instanceof EnergyNetProvider provider) {
                        generators.put(l, provider);
                    } else if (component instanceof SlimefunItem item) {
                        item.warn("This Item is marked as a GENERATOR but does not implement the interface"
                                + " EnergyNetProvider!");
                    }
                    break;
                default:
                    break;
            }
        }
    }

    public void tick(@Nonnull Block b, SlimefunBlockData blockData) {
        settlement.lock();
        try {
            settled = false;
            settleNetwork(b, blockData);
        } finally {
            settlement.unlock();
        }
    }

    private void settleNetwork(@Nonnull Block b, SlimefunBlockData blockData) {
        AtomicLong timestamp = new AtomicLong(Slimefun.getProfiler().newEntry());
        try {
            if (!regulator.equals(b.getLocation())) {
                updateHologram(b, "&4检测到附近有其他调节器", blockData::isPendingRemove);

                return;
            }

            super.tick();

            if (connectorNodes.isEmpty() && terminusNodes.isEmpty()) {
                updateHologram(b, "&4找不到能源网络", blockData::isPendingRemove);
            } else {
                long generatorsSupply = tickAllGenerators(timestamp::getAndAdd);
                long capacitorsSupply = tickAllCapacitors();
                long managedStored = managedCharge();
                long supply = NumberUtils.flowSafeAddition(generatorsSupply, capacitorsSupply);
                long remainingEnergy = supply;
                long demand = 0;
                long withdrawn = 0;

                for (Map.Entry<Location, EnergyNetComponent> entry : consumers.entrySet()) {
                    Location loc = entry.getKey();

                    var data = StorageCacheUtils.getDataContainer(loc);
                    if (data == null || data.isPendingRemove()) {
                        continue;
                    }

                    EnergyNetComponent component = entry.getValue();
                    if (!((SlimefunItem) component).getId().equals(data.getSfId())) {
                        var newItem = SlimefunItem.getById(data.getSfId());
                        if (!(newItem instanceof EnergyNetComponent newComponent)
                                || newComponent.getEnergyComponentType() != EnergyNetComponentType.CONSUMER) {
                            continue;
                        }
                        consumers.put(loc, newComponent);
                        component = newComponent;
                    }

                    if (!data.isDataLoaded()) {
                        StorageCacheUtils.requestLoad(data);
                        continue;
                    }

                    synchronized (data) {
                        long capacity = component.getCapacityLong(loc);
                        long charge = component.getChargeLong(loc);

                        if (charge < capacity) {
                            long availableSpace = capacity - charge;
                            demand = NumberUtils.flowSafeAddition(demand, availableSpace);

                            if (remainingEnergy < availableSpace) {
                                long provided = transferManaged(availableSpace - remainingEnergy, false);
                                withdrawn += provided;
                                remainingEnergy += provided;
                            }

                            if (remainingEnergy > 0) {
                                if (remainingEnergy > availableSpace) {
                                    component.setCharge(loc, capacity);
                                    remainingEnergy -= availableSpace;
                                } else {
                                    long curCharge = NumberUtils.flowSafeAddition(charge, remainingEnergy);
                                    component.setCharge(loc, (long) curCharge);

                                    remainingEnergy = 0;
                                }
                            }
                        }
                    }
                }
                storeRemainingEnergy(remainingEnergy);
                updateHologram(blockData, regulatorSupply(supply, managedStored, withdrawn), demand);
                lastSettlement = Bukkit.getCurrentTick();
                settled = true;
            }
        } finally {
            // We have subtracted the timings from Generators, so they do not show up twice.
            Slimefun.getProfiler()
                    .closeEntry(b.getLocation(), SlimefunItems.ENERGY_REGULATOR.getItem(), timestamp.get());
        }
    }

    /**
     * Deliver a non-storable pulse on the server thread, only to actual room left by a recent
     * settlement. No asynchronous Bukkit access and no waiting for the regulator on the main
     * thread. The caller supplies a short, reversible prerequisite, invoked at most once after
     * finding a receiver. If nothing is credited, the caller cancels that prerequisite.
     * Ordinary generators, network charges and the next settlement never see this pulse twice.
     */
    public long supplyOnDemand(
            @Nonnull Location source,
            @Nonnull EnergyNetProvider provider,
            long offered,
            @Nonnull BooleanSupplier prepare) {
        if (!Bukkit.isPrimaryThread() || offered <= 0 || settlement.isHeldByCurrentThread() || !settlement.tryLock())
            return 0;
        try {
            if (!settled
                    || generators.get(source) != provider
                    || Bukkit.getCurrentTick() - lastSettlement
                            > 2 * Slimefun.getTickerTask().getTickRate()
                    || !attached(regulator)
                    || !attached(source)) return 0;
            var machine = StorageCacheUtils.getDataContainer(source);
            var controller = StorageCacheUtils.getDataContainer(regulator);
            if (machine == null
                    || !machine.isDataLoaded()
                    || machine.isPendingRemove()
                    || SlimefunItem.getById(machine.getSfId()) != provider
                    || controller == null
                    || !controller.isDataLoaded()
                    || controller.isPendingRemove()
                    || !"ENERGY_REGULATOR".equals(controller.getSfId())) return 0;

            long accepted = 0;
            boolean prepared = false;
            for (var targets : java.util.List.of(consumers, capacitors)) {
                for (var entry : targets.entrySet()) {
                    if (accepted == offered) return accepted;
                    Location loc = entry.getKey();
                    if (!loc.isChunkLoaded()) continue;
                    EnergyNetComponent sink = entry.getValue();
                    var data = StorageCacheUtils.getDataContainer(loc);
                    if (data == null
                            || !data.isDataLoaded()
                            || data.isPendingRemove()
                            || SlimefunItem.getById(data.getSfId()) != sink) continue;
                    try {
                        synchronized (data) {
                            if (data.isPendingRemove() || !data.isDataLoaded()) continue;
                            long before =
                                    sink instanceof ManagedCapacitor bank && data instanceof SlimefunBlockData block
                                            ? bank.storedCharge(block)
                                            : sink.getChargeLong(loc);
                            if (before < 0) continue;
                            long space = sink.getCapacityLong(loc) - before;
                            if (space <= 0) continue;
                            if (sink instanceof ManagedCapacitor bank
                                    && (!(data instanceof SlimefunBlockData block) || !bank.acceptsPulse(block)))
                                continue;
                            // Only check live network membership and the physical receiver when
                            // positive capacity was found. Never load a chunk to settle a pulse.
                            if (!attached(loc)) continue;
                            if (!prepared) {
                                if (!prepare.getAsBoolean()) return 0;
                                prepared = true;
                            }
                            long amount = Math.min(offered - accepted, space);
                            if (sink instanceof ManagedCapacitor bank) {
                                accepted += bank.deposit((SlimefunBlockData) data, amount);
                            } else {
                                sink.setCharge(loc, before + amount);
                                accepted += Math.clamp(sink.getChargeLong(loc) - before, 0L, amount);
                            }
                        }
                    } catch (RuntimeException | LinkageError e) {
                        Slimefun.logger().log(java.util.logging.Level.WARNING, "Demand transfer failed", e);
                        return accepted;
                    }
                }
            }
            return accepted;
        } finally {
            settlement.unlock();
        }
    }

    private boolean attached(Location loc) {
        return loc.isChunkLoaded()
                && !loc.getBlock().getType().isAir()
                && Slimefun.getNetworkManager()
                                .getNetworkFromLocation(loc, EnergyNet.class)
                                .orElse(null)
                        == this;
    }

    private void storeRemainingEnergy(long remainingEnergy) {
        for (Map.Entry<Location, EnergyNetComponent> entry : capacitors.entrySet()) {
            Location loc = entry.getKey();

            var data = StorageCacheUtils.getDataContainer(loc);
            if (data == null || data.isPendingRemove() || !data.isDataLoaded()) {
                continue;
            }

            EnergyNetComponent component = entry.getValue();

            if (component instanceof ManagedCapacitor) {
                continue;
            }
            if (remainingEnergy > 0) {
                long capacity = component.getCapacityLong(loc);

                if (remainingEnergy > capacity) {
                    component.setCharge(loc, (long) capacity);
                    remainingEnergy -= capacity;
                } else {
                    component.setCharge(loc, (long) remainingEnergy);
                    remainingEnergy = 0;
                }
            } else {
                component.setCharge(loc, 0L);
            }
        }

        if (remainingEnergy > 0) remainingEnergy -= transferManaged(remainingEnergy, true);

        for (Map.Entry<Location, EnergyNetProvider> entry : generators.entrySet()) {
            Location loc = entry.getKey();

            var data = StorageCacheUtils.getDataContainer(loc);
            if (data == null || data.isPendingRemove() || !data.isDataLoaded()) {
                continue;
            }

            EnergyNetProvider component = entry.getValue();
            long capacity = component.getCapacityLong(loc);

            if (remainingEnergy > 0) {
                if (remainingEnergy > capacity) {
                    component.setCharge(loc, capacity);
                    remainingEnergy -= capacity;
                } else {
                    component.setCharge(loc, remainingEnergy);
                    remainingEnergy = 0;
                }
            } else {
                component.setCharge(loc, 0L);
            }
        }
    }

    private long transferManaged(long amount, boolean charging) {
        long remaining = amount;
        for (var entry : managedCapacitors.entrySet()) {
            if (remaining == 0) break;
            var box = entry.getValue();
            var data = StorageCacheUtils.getBlock(entry.getKey());
            if (data == null
                    || !data.isDataLoaded()
                    || data.isPendingRemove()
                    || SlimefunItem.getById(data.getSfId()) != box) continue;
            long moved = charging ? box.deposit(data, remaining) : box.withdraw(data, remaining);
            remaining -= moved;
        }
        return amount - remaining;
    }

    /**
     * Sums the charge held by {@link ManagedCapacitor}s, read before this tick moves any energy.
     * Display only: no energy is moved here.
     */
    private long managedCharge() {
        long total = 0;
        for (var entry : managedCapacitors.entrySet()) {
            var box = entry.getValue();
            var data = StorageCacheUtils.getBlock(entry.getKey());
            if (data == null
                    || !data.isDataLoaded()
                    || data.isPendingRemove()
                    || SlimefunItem.getById(data.getSfId()) != box) continue;
            long stored;
            try {
                synchronized (data) {
                    stored = box.storedCharge(data);
                }
            } catch (NumberFormatException e) {
                continue;
            }
            if (stored > 0) total = NumberUtils.flowSafeAddition(total, stored);
        }
        return total;
    }

    /**
     * The supply shown by the regulator: generators, ordinary capacitors and the charge of managed capacitors.
     * Managed capacitors only release energy on demand, so their charge is counted from the snapshot taken before
     * transfers; {@code withdrawn} covers energy a managed capacitor gained between that snapshot and the withdrawal.
     */
    static long regulatorSupply(long supply, long managedStored, long withdrawn) {
        return NumberUtils.flowSafeAddition(supply, Math.max(managedStored, withdrawn));
    }

    private long tickAllGenerators(@Nonnull LongConsumer timings) {
        Set<Location> explodedBlocks = new HashSet<>();
        long supply = 0;

        for (Map.Entry<Location, EnergyNetProvider> entry : generators.entrySet()) {
            long timestamp = Slimefun.getProfiler().newEntry();
            Location loc = entry.getKey();
            EnergyNetProvider provider = entry.getValue();
            SlimefunItem item = (SlimefunItem) provider;

            try {
                var data = StorageCacheUtils.getDataContainer(loc);
                if (data == null || data.isPendingRemove()) {
                    Slimefun.getProfiler().discardEntry(timestamp);
                    continue;
                }

                if (!item.getId().equals(data.getSfId())) {
                    var newItem = SlimefunItem.getById(data.getSfId());
                    if (!(newItem instanceof EnergyNetProvider newProvider)) {
                        Slimefun.getProfiler().discardEntry(timestamp);
                        continue;
                    }
                    generators.put(loc, newProvider);
                    provider = newProvider;
                }

                if (!data.isDataLoaded()) {
                    StorageCacheUtils.requestLoad(data);
                    Slimefun.getProfiler().discardEntry(timestamp);
                    continue;
                }

                long energy = provider.getGeneratedOutputLong(loc, data);

                if (provider.isChargeable()) {
                    energy = NumberUtils.flowSafeAddition(energy, (long) provider.getChargeLong(loc));
                }

                if (provider.willExplode(loc, data)) {
                    explodedBlocks.add(loc);
                    Slimefun.getDatabaseManager().getBlockDataController().removeBlock(loc);

                    Slimefun.runSync(() -> {
                        loc.getBlock().setType(Material.LAVA);
                        loc.getWorld().createExplosion(loc, 0F, false);
                    });
                } else {
                    supply = NumberUtils.flowSafeAddition(supply, energy);
                }
            } catch (Exception | LinkageError throwable) {
                explodedBlocks.add(loc);
                new ErrorReport<>(throwable, loc, item);
            }

            long time = Slimefun.getProfiler().closeEntry(loc, item, timestamp);
            timings.accept(time);
        }

        // Remove all generators which have exploded
        if (!explodedBlocks.isEmpty()) {
            generators.keySet().removeAll(explodedBlocks);
        }

        return supply;
    }

    private long tickAllCapacitors() {
        long supply = 0;

        for (Map.Entry<Location, EnergyNetComponent> entry : capacitors.entrySet()) {
            if (!(entry.getValue() instanceof ManagedCapacitor)) {
                supply = NumberUtils.flowSafeAddition(supply, entry.getValue().getChargeLong(entry.getKey()));
            }
        }

        return supply;
    }

    private void updateHologram(@Nonnull SlimefunBlockData data, double supply, double demand) {
        if (demand > supply) {
            String netLoss = NumberUtils.getCompactDouble(demand - supply);
            updateHologram(
                    data.getLocation().getBlock(), "&4&l- &c" + netLoss + " &7J &e\u26A1", data::isPendingRemove);
        } else {
            String netGain = NumberUtils.getCompactDouble(supply - demand);
            updateHologram(
                    data.getLocation().getBlock(), "&2&l+ &a" + netGain + " &7J &e\u26A1", data::isPendingRemove);
        }
    }

    @Nullable private static EnergyNetComponent getComponent(@Nonnull Location l) {
        SlimefunItem item = StorageCacheUtils.getSlimefunItem(l);

        if (item instanceof EnergyNetComponent component) {
            return component;
        }

        return null;
    }

    /**
     * This attempts to get an {@link EnergyNet} from a given {@link Location}.
     * If no suitable {@link EnergyNet} could be found, {@code null} will be returned.
     *
     * @param l
     *            The target {@link Location}
     *
     * @return The {@link EnergyNet} at that {@link Location}, or {@code null}
     */
    @Nullable public static EnergyNet getNetworkFromLocation(@Nonnull Location l) {
        return Slimefun.getNetworkManager()
                .getNetworkFromLocation(l, EnergyNet.class)
                .orElse(null);
    }

    /**
     * This attempts to get an {@link EnergyNet} from a given {@link Location}.
     * If no suitable {@link EnergyNet} could be found, a new one will be created.
     *
     * @param l
     *            The target {@link Location}
     *
     * @return The {@link EnergyNet} at that {@link Location}, or a new one
     */
    @Nonnull
    public static EnergyNet getNetworkFromLocationOrCreate(@Nonnull Location l) {
        Optional<EnergyNet> energyNetwork = Slimefun.getNetworkManager().getNetworkFromLocation(l, EnergyNet.class);

        if (energyNetwork.isPresent()) {
            return energyNetwork.get();
        } else {
            EnergyNet network = new EnergyNet(l);
            Slimefun.getNetworkManager().registerNetwork(network);
            return network;
        }
    }
}
