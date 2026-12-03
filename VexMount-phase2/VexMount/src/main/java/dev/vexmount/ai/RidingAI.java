package dev.vexmount.ai;

import dev.vexmount.VexMountInitializer;
import dev.vexmount.config.VexMountConfig;
import dev.vexmount.integration.VexBotIntegration;
import dev.vexmount.mount.ManagedMount;
import dev.vexmount.mount.MountCapability;
import dev.vexmount.mount.MountManager;
import dev.vexmount.mount.PassengerManager;
import dev.vexmount.mount.RidingState;
import dev.vexmount.perf.MountPerformance;
import dev.vexmount.util.Compat;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Per-bot riding decisions: jockeys behave like mounted combat units.
 *
 * Default behaviour is to STAY MOUNTED and fight from the saddle: the mount closes in on the target and
 * keeps tracking it. A bot only dismounts for a tactical reason (target unreachable from the saddle,
 * the mount has no route, the mount is nearly dead, a ranged bot's line of sight stays blocked, a
 * non-steering seat with an enemy adjacent), and each dismount is rate-limited and followed by a
 * remount, so there are no pointless mount/dismount loops. dismountMode NEVER / TACTICAL (default) /
 * ALWAYS_IN_RANGE (the old behaviour) is configurable. Reaching a goal never causes a dismount.
 *
 * Every bot has its own BotRider record; one bot's decision never forces another's. Targets come from
 * the bot's own VexBot team rules and VexBot's combat AI is never modified.
 */
public final class RidingAI {
    private static final int REMOUNT_QUIET_TICKS = 60;

    private enum Role { TRANSPORT, MELEE, RANGED }

    public static final class BotRider {
        public RidingState state = RidingState.IDLE;
        public String lastMountId;
        public String lastReason = "";
        public long mountedAt = -10000;
        public long dismountedAt = -10000;
        public long noTargetSince = -1;
        public long losBlockedSince = -1;
        public long unreachableSince = -1;
        public long autoBlockedUntil = -1;
        public int dismountScale = 1;
        public int remountFails;
        public final ArrayDeque<Long> tacticalDismounts = new ArrayDeque<>();
    }

    private final Map<String, BotRider> riders = new HashMap<>();

    public Map<String, BotRider> riders() { return riders; }

    public BotRider riderOrNull(String bot) {
        return bot == null ? null : riders.get(bot.toLowerCase());
    }

    public void tick(MinecraftServer server, MountManager mgr, long tick) {
        VexMountConfig cfg = VexMountConfig.get();
        long t0 = MountPerformance.begin();
        int interval = cfg.aiUpdateInterval;

        for (ManagedMount m : mgr.all()) {
            if (!m.loaded() || m.passengers().isEmpty()) continue;
            MountCapability cap = mgr.capabilityOf(m);
            Entity mount = mgr.liveEntity(server, m);
            if (cap == null || mount == null) continue;
            List<String> pass = new ArrayList<>(m.passengers());
            for (int i = 0; i < pass.size(); i++) {
                String name = pass.get(i);
                if (Math.floorMod(name.hashCode() + tick, interval) != 0) continue;
                ServerPlayerEntity bot = VexBotIntegration.resolveBot(server, name);
                if (bot == null || !bot.isAlive()) continue;
                BotRider r = riders.computeIfAbsent(name.toLowerCase(), k -> new BotRider());
                if (r.state != RidingState.RIDING && r.state != RidingState.APPROACHING_TARGET && r.state != RidingState.POSITIONING) {
                    r.state = RidingState.RIDING;
                    r.mountedAt = tick;
                    r.noTargetSince = -1;
                }
                r.lastMountId = m.id();
                evaluate(server, mgr, m, cap, mount, bot, i, r, tick, cfg);
            }
        }

        for (String key : new ArrayList<>(riders.keySet())) {
            BotRider r = riders.get(key);
            if (r.state != RidingState.COMBAT_ON_FOOT && r.state != RidingState.REMOUNTING) continue;
            if (Math.floorMod(key.hashCode() + tick, interval) != 0) continue;
            ManagedMount m = r.lastMountId == null ? null : mgr.get(r.lastMountId).orElse(null);
            if (m != null && m.reservations().containsKey(key)) continue; // ReturnManager owns this one
            remount(server, mgr, key, r, m, tick, cfg);
        }
        MountPerformance.end("riding-ai", t0);
    }

    // ---------------------------------------------------------------- mounted bots

    private void evaluate(MinecraftServer server, MountManager mgr, ManagedMount m, MountCapability cap, Entity mount,
                          ServerPlayerEntity bot, int seatIndex, BotRider r, long tick, VexMountConfig cfg) {
        VexMountConfig.HorseSettings t = Tuning.of(cap);
        boolean pilot = seatIndex == 0;
        boolean flying = cap.canFly();
        MountBrain mb = m.brain();
        LivingEntity target = TargetFinder.find(server, bot, 40);

        if (target == null) {
            if (r.noTargetSince < 0) r.noTargetSince = tick;
            r.losBlockedSince = -1;
            r.unreachableSince = -1;
            if (r.state == RidingState.APPROACHING_TARGET || r.state == RidingState.POSITIONING) r.state = RidingState.RIDING;
            if (pilot && mb.source == MountBrain.Source.COMBAT) mb.clearGoal();
            return;
        }
        r.noTargetSince = -1;
        if (tick - r.mountedAt < t.mountCooldownTicks) return; // never flip straight back after mounting

        Role role = classify(bot, flying && pilot);
        double dist = bot.distanceTo(target);
        boolean los = bot.canSee(target);
        Vec3d tpos = Steering.pos(target);
        String mode = cfg.autoDismount ? cfg.jockey.dismountMode : "NEVER";
        String move = t.combatMovement;
        boolean canSteer = pilot && !flying && (mb.source == MountBrain.Source.NONE || mb.source == MountBrain.Source.COMBAT);
        boolean hold = "DEFENSIVE".equals(move);

        switch (role) {
            case TRANSPORT -> r.lastReason = "transport role: keeps riding";
            case MELEE -> {
                double approach = Tuning.approachDistance(cap);
                if (!hold && canSteer) {
                    r.state = dist > approach ? RidingState.APPROACHING_TARGET : RidingState.RIDING;
                    mb.setGoal(tpos, Math.max(2.0, approach * 0.8), MountBrain.Source.COMBAT); // keeps tracking a moving target
                    r.lastReason = dist > approach ? "closing in (melee)" : "fighting from the saddle";
                } else {
                    r.lastReason = "fighting from the saddle";
                }
                String why = dismountReason(mode, cap, cfg, r, mount, mb, tpos, dist, approach, tick);
                if (why != null) tacticalDismount(server, mgr, m, mount, bot, r, target, tick, why, t, cfg);
            }
            case RANGED -> {
                double lo = 10, hi = 45;
                if ("KITE".equals(move)) {
                    lo = 14;
                    hi = 35;
                } else if ("AGGRESSIVE".equals(move)) {
                    lo = 8;
                    hi = 25;
                }
                if (los && dist >= lo && dist <= hi) {
                    r.state = RidingState.RIDING;
                    r.losBlockedSince = -1;
                    r.lastReason = "good firing position";
                    return;
                }
                if (!los) {
                    if (r.losBlockedSince < 0) r.losBlockedSince = tick;
                    r.lastReason = "line of sight blocked";
                    if (!flying && !"NEVER".equals(mode) && tick - r.losBlockedSince > 40) {
                        tacticalDismount(server, mgr, m, mount, bot, r, target, tick, "line of sight blocked for 2s", t, cfg);
                    }
                    return;
                }
                r.losBlockedSince = -1;
                if (dist < lo - 2) {
                    if (canSteer && !hold) {
                        Vec3d me = Steering.pos(mount);
                        Vec3d away = me.subtract(tpos);
                        away = new Vec3d(away.x, 0, away.z);
                        if (away.lengthSquared() < 0.01) away = new Vec3d(1, 0, 0);
                        mb.setGoal(me.add(away.normalize().multiply(14)), 3.0, MountBrain.Source.COMBAT);
                        r.state = RidingState.POSITIONING;
                        r.lastReason = "backing off to firing distance";
                    } else if (!pilot && !flying && !"NEVER".equals(mode) && dist < 4) {
                        tacticalDismount(server, mgr, m, mount, bot, r, target, tick, "enemy adjacent and this seat cannot steer", t, cfg);
                    }
                } else if (dist > hi && canSteer && !hold) {
                    Vec3d me = Steering.pos(mount);
                    Vec3d toward = tpos.subtract(me);
                    toward = new Vec3d(toward.x, 0, toward.z);
                    double len = toward.length();
                    if (len > 1) mb.setGoal(me.add(toward.normalize().multiply(Math.max(0, len - (lo + hi) / 2))), 3.0, MountBrain.Source.COMBAT);
                    r.state = RidingState.APPROACHING_TARGET;
                    r.lastReason = "closing to firing range";
                }
            }
        }
    }

    /** null = stay mounted. Only meaningful reasons produce a dismount. */
    private static String dismountReason(String mode, MountCapability cap, VexMountConfig cfg, BotRider r, Entity mount,
                                         MountBrain mb, Vec3d tpos, double dist, double approach, long tick) {
        if ("NEVER".equals(mode) || r.autoBlockedUntil > tick) return null;
        if ("ALWAYS_IN_RANGE".equals(mode)) {
            return dist <= approach + 1.5 ? "melee target in range (ALWAYS_IN_RANGE mode)" : null;
        }
        VexMountConfig.JockeySettings jk = cfg.jockey;
        double dy = Math.abs(tpos.y - mount.getY());
        double h = Steering.horizontal(Steering.pos(mount), tpos);
        if (dy > 2.5 && h < 6) {
            if (r.unreachableSince < 0) r.unreachableSince = tick;
            if (tick - r.unreachableSince > jk.unreachableTicksBeforeDismount) {
                return "the target cannot be reached from the saddle (" + (int) dy + " blocks of height difference)";
            }
        } else {
            r.unreachableSince = -1;
        }
        if (mb.source == MountBrain.Source.COMBAT && mb.failedPaths >= 3 && dist > 6) return "the mount has no route to the target";
        if (mount instanceof LivingEntity lv && lv.getHealth() < lv.getMaxHealth() * jk.mountCriticalHealthFraction && dist < 8) {
            return "the mount is nearly dead";
        }
        return null;
    }

    private void tacticalDismount(MinecraftServer server, MountManager mgr, ManagedMount m, Entity mount, ServerPlayerEntity bot,
                                  BotRider r, LivingEntity target, long tick, String why,
                                  VexMountConfig.HorseSettings t, VexMountConfig cfg) {
        VexMountConfig.JockeySettings jk = cfg.jockey;
        while (!r.tacticalDismounts.isEmpty() && tick - r.tacticalDismounts.peekFirst() > jk.tacticalDismountWindowTicks) {
            r.tacticalDismounts.pollFirst();
        }
        if (r.tacticalDismounts.size() >= jk.maxTacticalDismountsPerWindow) {
            // dismounted enough lately without it helping: stay in the saddle for a while
            r.autoBlockedUntil = tick + jk.tacticalDismountWindowTicks;
            r.lastReason = "dismount limit reached; staying mounted";
            return;
        }
        if (!safeToDismount(mount)) {
            r.lastReason = "wanted to dismount (" + why + ") but there is no safe spot";
            return;
        }
        r.state = RidingState.DISMOUNTING;
        PassengerManager.Result res = mgr.passengers().remove(server, m, bot.getNameForScoreboard());
        if (!res.ok()) {
            r.state = RidingState.RIDING;
            r.lastReason = "dismount failed: " + res.message();
            return;
        }
        r.tacticalDismounts.addLast(tick);
        r.dismountScale = 1 + r.tacticalDismounts.size();
        r.state = RidingState.COMBAT_ON_FOOT;
        r.dismountedAt = tick;
        r.noTargetSince = -1;
        r.lastReason = "dismounted: " + why;
        bot.setYaw(Steering.yawTo(Steering.pos(bot), Steering.pos(target)));
        MountPerformance.autoDismounts++;
        if (cfg.debug) VexMountInitializer.LOG.info("[VexMount] {} dismounted from {}: {}", bot.getNameForScoreboard(), m.id(), why);
    }

    private static boolean safeToDismount(Entity mount) {
        ServerWorld w = Compat.worldOf(mount);
        if (!Steering.isSolidBelow(w, mount, 3)) return false;
        return w.getFluidState(mount.getBlockPos().down()).isEmpty() && w.getFluidState(mount.getBlockPos()).isEmpty();
    }

    // ---------------------------------------------------------------- bots that dismounted tactically

    private void remount(MinecraftServer server, MountManager mgr, String key, BotRider r, ManagedMount m, long tick, VexMountConfig cfg) {
        ServerPlayerEntity bot = VexBotIntegration.resolveBot(server, key);
        if (m == null || bot == null || !bot.isAlive()) {
            r.state = RidingState.IDLE;
            return;
        }
        MountCapability cap = mgr.capabilityOf(m);
        VexMountConfig.HorseSettings t = Tuning.of(cap);
        if (mgr.ofBot(bot.getNameForScoreboard()).isPresent()) {
            r.state = RidingState.RIDING;
            return;
        }
        LivingEntity target = TargetFinder.find(server, bot, 40);
        if (target != null) {
            r.noTargetSince = -1;
            r.state = RidingState.COMBAT_ON_FOOT;
            return;
        }
        if (r.noTargetSince < 0) r.noTargetSince = tick;
        long cooldown = (long) t.dismountCooldownTicks * Math.max(1, r.dismountScale);
        if (!cfg.autoRemount || tick - r.dismountedAt < cooldown || tick - r.noTargetSince < REMOUNT_QUIET_TICKS) return;

        Entity mount = mgr.liveEntity(server, m);
        if (mount == null || m.passengers().size() + m.reservedSeatsExcept(key) >= m.capacity()) {
            r.state = RidingState.IDLE; // original mount unusable right now
            return;
        }
        double d = bot.distanceTo(mount);
        if (d > t.maxJockeyDistance) {
            r.state = RidingState.IDLE;
            return;
        }
        r.state = RidingState.REMOUNTING;
        MountBrain mb = m.brain();
        if (d > Math.min(3.2, t.followDistance)) {
            if (mb.source == MountBrain.Source.NONE || mb.source == MountBrain.Source.REMOUNT) {
                mb.setGoal(Steering.pos(bot), 2.5, MountBrain.Source.REMOUNT); // the mount comes to its rider
            }
            return;
        }
        PassengerManager.Result res = mgr.passengers().add(server, m, bot.getNameForScoreboard());
        if (res.ok()) {
            r.state = RidingState.RIDING;
            r.mountedAt = tick;
            r.remountFails = 0;
            r.lastReason = "remounted after combat";
            if (mb.source == MountBrain.Source.REMOUNT) mb.clearGoal();
            MountPerformance.autoRemounts++;
        } else if (++r.remountFails > 5) {
            r.state = RidingState.IDLE;
            r.lastReason = "gave up remounting: " + res.message();
        }
    }

    // ---------------------------------------------------------------- role

    private static Role classify(ServerPlayerEntity bot, boolean ghastPilot) {
        if (ghastPilot) return Role.TRANSPORT;
        Role held = roleOf(bot.getMainHandStack());
        if (held != null) return held;
        for (int i = 0; i < 9; i++) {
            Role r = roleOf(bot.getInventory().getStack(i));
            if (r != null) return r;
        }
        return Role.TRANSPORT;
    }

    private static Role roleOf(ItemStack s) {
        if (s.isEmpty()) return null;
        if (s.isOf(Items.BOW) || s.isOf(Items.CROSSBOW)) return Role.RANGED;
        if (s.isIn(ItemTags.SWORDS) || s.isIn(ItemTags.AXES) || s.isOf(Items.MACE) || s.isOf(Items.TRIDENT)) return Role.MELEE;
        return null;
    }
}
