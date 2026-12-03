package dev.vexmount.ai;

import dev.vexmount.VexMountInitializer;
import dev.vexmount.config.VexMountConfig;
import dev.vexmount.integration.VexBotIntegration;
import dev.vexmount.mount.ManagedMount;
import dev.vexmount.mount.MountCapability;
import dev.vexmount.mount.MountManager;
import dev.vexmount.mount.PassengerManager;
import dev.vexmount.mount.RidingState;
import dev.vexmount.mount.SeatReservation;
import dev.vexmount.perf.MountPerformance;
import dev.vexmount.util.Compat;
import net.minecraft.entity.Entity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Handles a bot that leaves its mount without VexMount's say-so, most commonly VexBot crouching to
 * use a potion (a crouching rider is dismounted by the game).
 *
 * Detection is one cheap comparison per mount per tick (real passengers vs tracked passengers). When a
 * living bot has left:
 *   1. its seat is RESERVED, so nobody else can take it and the mount holds still instead of wandering;
 *   2. the mount's current objective is saved and restored afterwards;
 *   3. the bot is returned to THE SAME mount once it has stopped crouching / using an item
 *      (plus a settle time), or immediately if it was dropped from an airborne flyer;
 *   4. repeated dismounts back off (each adds delay) and after too many in a window the bot is simply
 *      left on foot, so potion sequences never turn into a mount/dismount loop.
 * VexBot's own target and combat state are never touched, so nothing about the bot's fight is reset.
 * If the mount is unloaded the reservation waits; if the mount dies or the rider is gone, it is released.
 */
public final class ReturnManager {
    private static final class History {
        final ArrayDeque<Long> dismounts = new ArrayDeque<>();
    }

    private final Map<String, History> history = new HashMap<>();

    public int activeReservations(MountManager mgr) {
        int n = 0;
        for (ManagedMount m : mgr.all()) n += m.reservations().size();
        return n;
    }

    public void tick(MinecraftServer server, MountManager mgr, RidingAI ai, long tick) {
        long t0 = MountPerformance.begin();
        detect(server, mgr, ai, tick);
        if ((tick & 1) == 0) process(server, mgr, ai, tick);
        MountPerformance.end("seat-return", t0);
    }

    // ---------------------------------------------------------------- detection

    private void detect(MinecraftServer server, MountManager mgr, RidingAI ai, long tick) {
        for (ManagedMount m : mgr.all()) {
            if (m.passengers().isEmpty() || !m.loaded()) continue;
            Entity e = m.entityRef();
            if (e == null || e.isRemoved()) continue;
            List<Entity> real = e.getPassengerList();
            int players = 0;
            for (Entity p : real) if (p instanceof ServerPlayerEntity) players++;
            if (players >= m.passengers().size()) continue;

            List<String> missing = new ArrayList<>();
            for (String name : m.passengers()) {
                boolean aboard = false;
                for (Entity p : real) {
                    if (p instanceof ServerPlayerEntity sp && sp.getNameForScoreboard().equalsIgnoreCase(name)) aboard = true;
                }
                if (!aboard) missing.add(name);
            }
            for (String name : missing) handleLeft(server, mgr, ai, m, e, name, tick);
        }
    }

    private void handleLeft(MinecraftServer server, MountManager mgr, RidingAI ai, ManagedMount m, Entity e, String name, long tick) {
        VexMountConfig cfg = VexMountConfig.get();
        VexMountConfig.JockeySettings jk = cfg.jockey;
        ServerPlayerEntity bot = VexBotIntegration.resolveBot(server, name);
        int seat = m.passengers().indexOf(name);
        mgr.passengers().dropSilently(server, m, name, e);
        if (bot == null || !bot.isAlive()) {
            // The jockey died or left. The mount stays in the world (and managed); nothing is removed.
            m.setLastError("rider " + name + " died or left; mount kept");
            return;
        }

        History h = history.computeIfAbsent(name.toLowerCase(), k -> new History());
        while (!h.dismounts.isEmpty() && tick - h.dismounts.peekFirst() > 600) h.dismounts.pollFirst();
        h.dismounts.addLast(tick);
        RidingAI.BotRider rr = ai.riders().computeIfAbsent(name.toLowerCase(), k -> new RidingAI.BotRider());
        rr.lastMountId = m.id();

        if (h.dismounts.size() > jk.maxPotionDismountsPerWindow) {
            rr.state = RidingState.IDLE;
            rr.lastReason = "keeps leaving its mount; left on foot";
            m.setLastError(name + " left its mount " + h.dismounts.size() + " times in 30s; not remounting automatically");
            VexMountInitializer.LOG.info("[VexMount] {} keeps leaving mount {}; leaving it on foot.", name, m.id());
            return;
        }

        boolean potion = bot.isSneaking() || bot.isUsingItem();
        SeatReservation r = new SeatReservation(name, seat, tick, potion, potion ? "crouch / item use (potion)" : "left the mount");
        int streak = h.dismounts.size() - 1;
        MountCapability cap = mgr.capabilityOf(m);
        boolean airborneFlyer = cap != null && cap.canFly() && !e.isOnGround();
        r.notBefore = airborneFlyer
                ? tick + 2 + Math.min(streak, 6) * 2L
                : tick + (potion ? jk.potionSettleTicks : 2) + (long) streak * jk.potionBackoffTicksPerRepeat;

        var mb = m.brain();
        if (mb.goal != null && mb.source != MountBrain.Source.REMOUNT) {
            r.savedGoal = mb.goal;
            r.savedArrive = mb.arrive;
            r.savedSource = mb.source;
        }
        m.reservations().put(name.toLowerCase(), r);
        rr.state = RidingState.REMOUNTING;
        rr.lastReason = r.reason + ": returning to " + m.id();
        if (cfg.debug) VexMountInitializer.LOG.info("[VexMount] {} left {} ({}); seat {} reserved.", name, m.id(), r.reason, seat + 1);
    }

    // ---------------------------------------------------------------- returning

    private void process(MinecraftServer server, MountManager mgr, RidingAI ai, long tick) {
        VexMountConfig cfg = VexMountConfig.get();
        VexMountConfig.JockeySettings jk = cfg.jockey;
        for (ManagedMount m : mgr.all()) {
            if (m.reservations().isEmpty()) continue;
            MountCapability cap = mgr.capabilityOf(m);
            for (SeatReservation r : new ArrayList<>(m.reservations().values())) {
                ServerPlayerEntity bot = VexBotIntegration.resolveBot(server, r.bot);
                if (bot == null || !bot.isAlive()) {
                    cancel(ai, m, r, "rider is gone; the mount stays in the world");
                    continue;
                }
                if (tick - r.since > jk.reservationTimeoutTicks) {
                    cancel(ai, m, r, "gave up after " + jk.reservationTimeoutTicks / 20 + "s");
                    continue;
                }
                Entity mount = mgr.liveEntity(server, m);
                if (mount == null) {
                    if (m.loaded()) cancel(ai, m, r, "the mount no longer exists");
                    continue; // unloaded: wait for a suitable moment
                }
                if (bot.getVehicle() == mount) {
                    done(ai, m, r, tick);
                    continue;
                }
                if (bot.hasVehicle()) {
                    cancel(ai, m, r, "rider is on another vehicle");
                    continue;
                }
                if (Compat.worldOf(bot) != Compat.worldOf(mount)) {
                    cancel(ai, m, r, "rider is in another dimension");
                    continue;
                }
                boolean airborneFlyer = cap != null && cap.canFly() && !mount.isOnGround();
                if (airborneFlyer) bot.fallDistance = 0; // a rider dropped from a flyer must not die while we fetch it back
                if (!airborneFlyer && (bot.isSneaking() || bot.isUsingItem())) {
                    r.notBefore = Math.max(r.notBefore, tick + jk.potionSettleTicks); // potion still in progress
                    continue;
                }
                if (tick < r.notBefore) continue;
                double d = bot.distanceTo(mount);
                if (d > Tuning.maxJockeyDistance(cap)) {
                    cancel(ai, m, r, "rider is farther than " + (int) Tuning.maxJockeyDistance(cap) + " blocks from its mount");
                    continue;
                }
                MountBrain mb = m.brain();
                if (d > 3.2) {
                    mb.setGoal(Steering.pos(bot), 2.5, MountBrain.Source.REMOUNT); // the mount comes to the rider
                    continue;
                }
                if (tick - r.lastAttempt < 4) continue;
                r.lastAttempt = tick;
                r.attempts++;
                PassengerManager.Result res = mgr.passengers().add(server, m, bot.getNameForScoreboard());
                if (res.ok()) done(ai, m, r, tick);
                else if (r.attempts >= 25) cancel(ai, m, r, "could not remount: " + res.message());
            }
        }
    }

    private static void done(RidingAI ai, ManagedMount m, SeatReservation r, long tick) {
        restoreObjective(m, r);
        m.reservations().remove(r.bot.toLowerCase());
        RidingAI.BotRider rr = ai.riders().computeIfAbsent(r.bot.toLowerCase(), k -> new RidingAI.BotRider());
        rr.state = RidingState.RIDING;
        rr.mountedAt = tick;
        rr.lastMountId = m.id();
        rr.lastReason = "returned to its mount after " + r.reason;
        MountPerformance.autoRemounts++;
    }

    private static void cancel(RidingAI ai, ManagedMount m, SeatReservation r, String why) {
        restoreObjective(m, r);
        m.reservations().remove(r.bot.toLowerCase());
        RidingAI.BotRider rr = ai.riders().get(r.bot.toLowerCase());
        if (rr != null) {
            rr.state = RidingState.IDLE;
            rr.lastReason = "not returning to " + m.id() + ": " + why;
        }
        m.setLastError("seat held for " + r.bot + " released: " + why);
        if (VexMountConfig.get().debug) VexMountInitializer.LOG.info("[VexMount] Seat of {} on {} released: {}", r.bot, m.id(), why);
    }

    private static void restoreObjective(ManagedMount m, SeatReservation r) {
        MountBrain mb = m.brain();
        if (mb.source != MountBrain.Source.REMOUNT && mb.goal != null) return; // someone set something newer
        if (r.savedGoal != null) mb.setGoal(r.savedGoal, r.savedArrive, r.savedSource);
        else if (mb.source == MountBrain.Source.REMOUNT) mb.clearGoal();
    }
}
