package com.axalotl.fabrolia.common.regions;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicLongFieldUpdater;

/** A remote pearl can move its owner before the connection tick. The worker
 * publishes its own island, never a position for a foreign worker to read. */
public final class PearlLandings {
    private static final AtomicLongFieldUpdater<IslandRegistry.PIsland> THROUGH =
            AtomicLongFieldUpdater.newUpdater(IslandRegistry.PIsland.class, "remotePearlThrough");

    private PearlLandings() {}

    public interface Tracked {
        Flight fabrolia$flight();
        void fabrolia$setFlight(Flight flight);
    }

    /** Reused while the pearl stays on one island. A dormant pearl must not
     * retain a retired island and its members across a topology change. */
    public static final class Flight extends WeakReference<IslandRegistry.PIsland> {
        private volatile long tick;

        Flight(IslandRegistry.PIsland source, long tick) {
            super(source);
            this.tick = tick;
        }

        IslandRegistry.PIsland pending(RegionizedServer rs, IslandRegistry.PIsland target, long turn) {
            if (tick < turn - 1) return null;
            var source = get();
            // Never form a player-to-player wait cycle or wait for an island
            // whose next unit depends on a claim or an outstanding Main action.
            if (source == null || source == target || source.level != target.level || source.retired
                    || source.logicalTick != turn - 1 || source.containerClaimSource != null
                    || PlayerTickOrder.hasPlayers(source)) return null;
            if (MainClock.skipsHeldByMain(source.statusClaimWanted || MainClock.heldForRebuild(rs, source),
                    source.unitClaim.get() || source.submitQueued.get())) return null;
            return source;
        }
    }

    public static void observe(Tracked pearl, ServerLevel level, ServerPlayer player) {
        if (!PlayerTickOrder.ENABLED || !MainClock.ENABLED || player.getClass() != ServerPlayer.class) return;
        var source = IslandCommands.exclusiveCoordinatorIsland(level);
        if (source == null || PlayerTickOrder.hasPlayers(source)) return;
        var target = AsyncIslandPlayerTicks.state(player).listedIsland;
        if (target == null || target == source || target.level != level || target.retired) return;
        long tick = source.logicalTick + 1;
        Flight flight = pearl.fabrolia$flight();
        if (flight == null || flight.get() != source) pearl.fabrolia$setFlight(new Flight(source, tick));
        else flight.tick = tick;
        // A second source may be behind. Its hint cannot shorten this one.
        if (target.remotePearlThrough <= tick) THROUGH.accumulateAndGet(target, tick + 1, Math::max);
    }

    static Flight pending(RegionizedServer rs, IslandRegistry.PIsland target, long turn) {
        if (target.remotePearlThrough < turn) return null;
        for (var state : target.playerStates) {
            var owner = state.session.ownerInPhase(p -> p == IslandPlayerTurnSession.Phase.ISLAND_READY);
            if (owner == null || owner.islandIdentity() != target
                    || owner.kind() != IslandPlayerTurnSession.PlayerKind.REAL) continue;
            Flight flight = pending(rs, target, (ServerPlayer) owner.playerIdentity(), turn);
            if (flight != null) return flight;
        }
        return null;
    }

    private static Flight pending(RegionizedServer rs, IslandRegistry.PIsland target, ServerPlayer player, long turn) {
        // ServerPlayerMixin uses a concurrent identity set; removals and
        // dimension changes can overlap this read. The hint grants no claim.
        for (var projectile : player.getEnderPearls()) {
            Flight flight = ((Tracked) projectile).fabrolia$flight();
            if (flight != null && flight.pending(rs, target, turn) != null) return flight;
        }
        return null;
    }

    static boolean mayMove(ServerPlayer player, IslandRegistry.PIsland target, long tick) {
        if (target == null || target.remotePearlThrough < tick || player.getClass() != ServerPlayer.class) return false;
        var rs = RegionScheduler.publishedForLevel(target.level);
        return rs != null && pending(rs, target, player, tick) != null;
    }

    /** Run at the impact, before the source's block entities. Only an exclusive
     * coordinator can lend its claim to the all-island fence. Other workers
     * and producers in shutdown retain the existing Main-only queue. */
    public static boolean tryRoute(ServerLevel level, Runnable landing) {
        var owner = IslandCommands.exclusiveCoordinatorIsland(level);
        if (owner == null || !RegionScheduler.admitsRoots()) return false;
        var runtime = RegionScheduler.forLevel(level);
        if (runtime == null || !runtime.asyncActive) return false;
        return IslandCommands.routeFencedIslandBody(runtime, owner, "pearl landing teleport", () -> {
            landing.run();
            return true;
        });
    }
}
