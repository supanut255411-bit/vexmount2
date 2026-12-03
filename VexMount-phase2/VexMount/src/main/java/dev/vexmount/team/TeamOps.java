package dev.vexmount.team;

import dev.vexmount.ai.MountBrain;
import dev.vexmount.ai.Steering;
import dev.vexmount.config.VexMountConfig;
import dev.vexmount.integration.VexBotIntegration;
import dev.vexmount.mount.ManagedMount;
import dev.vexmount.mount.MountCapability;
import dev.vexmount.mount.MountCategory;
import dev.vexmount.mount.MountManager;
import dev.vexmount.mount.MountProtection;
import dev.vexmount.mount.MountRegistry;
import dev.vexmount.mount.MountSpawner;
import dev.vexmount.mount.PassengerManager.Result;
import dev.vexmount.perf.MountPerformance;
import dev.vexmount.util.Compat;
import net.minecraft.entity.Entity;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec2f;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Team-level operations. A team command gives mounts a shared OBJECTIVE; every mount still navigates on
 * its own (own brain, own path), so mounts never copy each other's decisions.
 *
 * All spawning goes through SpawnJob: work is split into batches across ticks (config spawnBatchSize /
 * spawnDelayTicks), the number of mounts follows the mount's seat capacity, a mount whose spawn fails is
 * retried elsewhere and never gets bots, a mount that ends up with no bot is removed again, and a final
 * summary is sent to the command's source.
 */
public final class TeamOps {

    // ================================================================ jobs

    private enum Mode { MOBS_ONLY, NEW_BOTS, EXISTING_BOTS }

    private static final class Pending {
        final String mountId;
        final String bot;
        int ttl = 100;
        int attempts;

        Pending(String mountId, String bot) {
            this.mountId = mountId;
            this.bot = bot;
        }
    }

    private static final class SpawnJob {
        final Mode mode;
        final ServerCommandSource source;
        final ServerWorld world;
        final MountCapability cap; // null = random per group
        final String team;
        final String kit;
        final Vec3d origin;
        final float yaw;
        final List<String> explicitNames = new ArrayList<>();
        final Deque<String> queue = new ArrayDeque<>();
        final List<Pending> pending = new ArrayList<>();
        final List<String> notes = new ArrayList<>();
        final String label;
        int planned;
        int remaining;
        int groupIndex;
        int nameCounter;
        long nextStep;
        int mounts, botsSpawned, botsSeated, mountFails, botFails;
        boolean aborted;

        SpawnJob(Mode mode, ServerCommandSource source, MountCapability cap, String team, String kit, Vec3d origin, float yaw, String label) {
            this.mode = mode;
            this.source = source;
            this.world = source.getWorld();
            this.cap = cap;
            this.team = team;
            this.kit = kit;
            this.origin = origin;
            this.yaw = yaw;
            this.label = label;
        }

        boolean hasWork() {
            if (aborted) return false;
            return mode == Mode.EXISTING_BOTS ? !queue.isEmpty() : remaining > 0;
        }
    }

    // ================================================================ objectives

    private static final class Objective {
        Vec3d anchor;
        double heading;
        boolean regroup;
        long since;
    }

    private final MountManager mgr;
    private final FormationManager formations;
    private final List<SpawnJob> jobs = new ArrayList<>();
    private final Map<String, Objective> objectives = new HashMap<>();
    private final Map<String, Long> descending = new HashMap<>(); // mount id -> tick the descent started
    private final Random random = new Random();

    public TeamOps(MountManager mgr, FormationManager formations) {
        this.mgr = mgr;
        this.formations = formations;
    }

    public FormationManager formations() { return formations; }
    public int activeJobs() { return jobs.size(); }
    public int objectiveCount() { return objectives.size(); }

    private static Result ok(String m) { return new Result(true, m); }
    private static Result no(String m) { return new Result(false, m); }

    // ================================================================ team lookups

    public List<ServerPlayerEntity> members(MinecraftServer server, String team) {
        List<ServerPlayerEntity> out = new ArrayList<>();
        for (String n : VexBotIntegration.teamBots(team)) {
            ServerPlayerEntity b = VexBotIntegration.resolveBot(server, n);
            if (b != null && b.isAlive()) out.add(b);
        }
        return out;
    }

    public List<ManagedMount> mountsOf(String team) {
        Set<String> names = new HashSet<>();
        for (String n : VexBotIntegration.teamBots(team)) names.add(n.toLowerCase(Locale.ROOT));
        List<ManagedMount> out = new ArrayList<>();
        for (ManagedMount m : mgr.all()) {
            boolean mine = false;
            for (String p : m.passengers()) if (names.contains(p.toLowerCase(Locale.ROOT))) mine = true;
            for (String p : m.reservations().keySet()) if (names.contains(p)) mine = true;
            if (mine) out.add(m);
        }
        out.sort(Comparator.comparingInt(m -> numeric(m.id())));
        return out;
    }

    private static int numeric(String id) {
        try {
            return Integer.parseInt(id.substring(1));
        } catch (RuntimeException e) {
            return Integer.MAX_VALUE;
        }
    }

    // ================================================================ spawning entry points

    /** Spawns brand-new bots that are already riding new mounts. names may be null (generated). */
    public Result spawnBotsRiding(ServerCommandSource src, String team, int amount, MountCapability cap, String kit,
                                  Vec3d origin, List<String> names) {
        if (!VexBotIntegration.canSpawnBots()) return no("VexBot's spawnBot is not available, so bots cannot be spawned.");
        if (team != null && VexBotIntegration.teamsAvailable() && VexBotIntegration.canonicalTeam(team) == null) {
            if (!VexBotIntegration.createTeam(team)) return no("Team '" + team + "' does not exist and could not be created.");
        }
        String teamName = team == null ? null : (VexBotIntegration.canonicalTeam(team) == null ? team : VexBotIntegration.canonicalTeam(team));
        SpawnJob j = new SpawnJob(Mode.NEW_BOTS, src, cap, teamName, kit, origin, src.getRotation().y,
                amount + " bot(s) riding " + (cap == null ? "random mounts" : cap.shortName()));
        j.planned = amount;
        j.remaining = amount;
        if (names != null) j.explicitNames.addAll(names);
        jobs.add(j);
        return ok("Spawning " + j.label + (teamName == null ? "" : " for team " + teamName)
                + (kit == null ? "" : " with kit " + kit) + ". A summary follows when it is done.");
    }

    /** Spawns unmanned rideable mobs (prepared: saddled/tamed/harnessed) and registers them. */
    public Result mobMassSpawn(ServerCommandSource src, MountCapability cap, int amount, Vec3d origin) {
        SpawnJob j = new SpawnJob(Mode.MOBS_ONLY, src, cap, null, null, origin, src.getRotation().y,
                amount + " " + cap.shortName() + "(s)");
        j.planned = amount;
        j.remaining = amount;
        jobs.add(j);
        return ok("Spawning " + j.label + " as unmanned mounts. A summary follows when it is done.");
    }

    /** Puts existing team members (not already on a managed mount) onto new mounts, grouped by proximity. */
    public Result mountTeam(ServerCommandSource src, String team, MountCapability cap) {
        List<String> names = new ArrayList<>();
        for (ServerPlayerEntity b : members(src.getServer(), team)) {
            if (mgr.ofBot(b.getNameForScoreboard()).isPresent() || b.hasVehicle()) continue;
            names.add(b.getNameForScoreboard());
        }
        if (names.isEmpty()) return no("Every member of team " + team + " is already riding (or none are online).");
        SpawnJob j = new SpawnJob(Mode.EXISTING_BOTS, src, cap, team, null, Steering.pos(src.getPlayer() == null ? members(src.getServer(), team).get(0) : src.getPlayer()),
                src.getRotation().y, names.size() + " existing bot(s) onto " + (cap == null ? "random mounts" : cap.shortName()));
        j.queue.addAll(names);
        j.planned = names.size();
        jobs.add(j);
        return ok("Mounting " + names.size() + " bot(s) of team " + team + " on " + (cap == null ? "random mounts" : cap.shortName()) + ".");
    }

    // ================================================================ job engine

    public void tick(MinecraftServer server, long tick) {
        long t0 = MountPerformance.begin();
        VexMountConfig cfg = VexMountConfig.get();
        for (Iterator<SpawnJob> it = jobs.iterator(); it.hasNext(); ) {
            SpawnJob j = it.next();
            processPending(server, j);
            if (tick >= j.nextStep && j.hasWork()) {
                j.nextStep = tick + cfg.spawnDelayTicks;
                for (int k = 0; k < cfg.spawnBatchSize && j.hasWork(); k++) makeGroup(server, j);
            }
            if (!j.hasWork() && j.pending.isEmpty()) {
                finish(j);
                it.remove();
            }
        }
        tickObjectives(server, tick, cfg);
        tickDescents(server, tick);
        MountPerformance.end("team-ops", t0);
    }

    private void makeGroup(MinecraftServer server, SpawnJob j) {
        VexMountConfig cfg = VexMountConfig.get();
        if (mgr.mountCount() >= cfg.maxManagedMounts) {
            j.notes.add("stopped: maxManagedMounts (" + cfg.maxManagedMounts + ") reached");
            j.aborted = true;
            return;
        }
        ServerWorld w = j.world;
        MountCapability cap = j.cap != null ? j.cap : randomCap(w, j.origin);
        if (cap == null) {
            j.notes.add("no mount type fits at the spawn position");
            j.aborted = true;
            return;
        }
        int seats = seatsFor(cap);
        List<String> members = new ArrayList<>();
        Vec3d pos;
        int take;
        switch (j.mode) {
            case MOBS_ONLY -> {
                take = 1;
                pos = gridPos(j, cap);
            }
            case NEW_BOTS -> {
                take = Math.min(seats, j.remaining);
                pos = gridPos(j, cap);
            }
            default -> {
                ServerPlayerEntity first = null;
                while (first == null && !j.queue.isEmpty()) {
                    ServerPlayerEntity b = VexBotIntegration.resolveBot(server, j.queue.poll());
                    if (b != null && b.isAlive() && !b.hasVehicle() && mgr.ofBot(b.getNameForScoreboard()).isEmpty()) first = b;
                }
                if (first == null) return;
                members.add(first.getNameForScoreboard());
                for (Iterator<String> it = j.queue.iterator(); it.hasNext() && members.size() < seats; ) {
                    String n = it.next();
                    ServerPlayerEntity b = VexBotIntegration.resolveBot(server, n);
                    if (b != null && b.isAlive() && !b.hasVehicle() && Compat.worldOf(b) == Compat.worldOf(first)
                            && b.distanceTo(first) <= 28) {
                        members.add(b.getNameForScoreboard());
                        it.remove();
                    }
                }
                take = members.size();
                pos = Steering.pos(first);
            }
        }

        Entity mountEntity = spawnWithRetry(w, cap, pos, j.yaw);
        if (mountEntity == null) {
            j.mountFails++;
            j.botFails += (j.mode == Mode.MOBS_ONLY ? 0 : take);
            if (j.mode == Mode.NEW_BOTS) j.remaining -= take;
            if (j.mode == Mode.MOBS_ONLY) j.remaining--;
            j.notes.add("a " + cap.shortName() + " could not be spawned near " + (int) pos.x + " " + (int) pos.y + " " + (int) pos.z);
            return;
        }
        ManagedMount m = mgr.register(mountEntity, cap);
        j.mounts++;

        if (j.mode == Mode.MOBS_ONLY) {
            j.remaining--;
            return;
        }

        if (j.mode == Mode.NEW_BOTS) {
            List<String> spawned = new ArrayList<>();
            for (int i = 0; i < take; i++) {
                String name = j.explicitNames.isEmpty() ? nextName(server, j) : j.explicitNames.remove(0);
                if (VexBotIntegration.spawnBot(server, name, pos, j.yaw, j.kit)) {
                    j.botsSpawned++;
                    spawned.add(name);
                    j.pending.add(new Pending(m.id(), name));
                } else {
                    j.botFails++;
                    if (j.notes.size() < 5) j.notes.add("VexBot did not spawn bot " + name + " (check the log; name taken or kit unknown?)");
                }
            }
            j.remaining -= take;
            if (spawned.isEmpty()) {
                MountProtection.discard(mountEntity);
                mgr.remove(m);
                j.mounts--;
                return;
            }
            if (j.team != null) VexBotIntegration.addBotsToTeam(j.team, spawned);
            return;
        }

        for (String n : members) {
            Result r = mgr.passengers().add(server, m, n);
            if (r.ok()) j.botsSeated++;
            else {
                j.botFails++;
                if (j.notes.size() < 5) j.notes.add(r.message());
            }
        }
        if (m.passengers().isEmpty()) {
            MountProtection.discard(mountEntity);
            mgr.remove(m);
            j.mounts--;
        }
    }

    private void processPending(MinecraftServer server, SpawnJob j) {
        for (Iterator<Pending> it = j.pending.iterator(); it.hasNext(); ) {
            Pending p = it.next();
            ManagedMount m = mgr.get(p.mountId).orElse(null);
            if (m == null) {
                j.botFails++;
                it.remove();
                continue;
            }
            ServerPlayerEntity bot = VexBotIntegration.resolveBot(server, p.bot);
            if (bot == null) {
                if (--p.ttl <= 0) {
                    j.botFails++;
                    if (j.notes.size() < 5) j.notes.add("bot " + p.bot + " never appeared in the world");
                    it.remove();
                }
                continue;
            }
            if ((p.ttl-- & 1) != 0) continue;
            Result r = mgr.passengers().add(server, m, p.bot);
            if (r.ok()) {
                j.botsSeated++;
                it.remove();
            } else if (++p.attempts >= 15) {
                j.botFails++;
                if (j.notes.size() < 5) j.notes.add(r.message());
                it.remove();
            }
        }
    }

    private void finish(SpawnJob j) {
        StringBuilder sb = new StringBuilder("Spawn finished (" + j.label + "): ");
        switch (j.mode) {
            case MOBS_ONLY -> sb.append(j.mounts).append(" mount(s) spawned");
            case NEW_BOTS -> sb.append(j.mounts).append(" mount(s), ").append(j.botsSpawned).append(" bot(s) spawned, ")
                    .append(j.botsSeated).append(" seated");
            default -> sb.append(j.mounts).append(" mount(s) created, ").append(j.botsSeated).append(" bot(s) seated");
        }
        if (j.mountFails > 0) sb.append("; ").append(j.mountFails).append(" mount spawn(s) failed");
        if (j.botFails > 0) sb.append("; ").append(j.botFails).append(" bot(s) not placed");
        String msg = sb.toString();
        j.source.sendFeedback(() -> Text.literal(msg), false);
        for (String n : j.notes) j.source.sendFeedback(() -> Text.literal(" - " + n), false);
        mgr.markDirty();
    }

    private Entity spawnWithRetry(ServerWorld w, MountCapability cap, Vec3d pos, float yaw) {
        double[][] offsets = {{0, 0}, {1.5, 0}, {-1.5, 0}, {0, 1.5}};
        for (double[] o : offsets) {
            Entity e = MountSpawner.spawn(w, cap, pos.add(o[0], 0, o[1]), yaw);
            if (e != null) return e;
        }
        return null;
    }

    private int seatsFor(MountCapability cap) {
        return cap.shortName().equals("happy_ghast")
                ? Math.min(mgr.happyGhastDefaultCapacity(), cap.maxConfigurableCapacity())
                : cap.maxConfigurableCapacity();
    }

    private Vec3d gridPos(SpawnJob j, MountCapability cap) {
        int i = j.groupIndex++;
        int cols = Math.max(1, (int) Math.ceil(Math.sqrt(Math.max(1, j.planned))));
        double step = cap.canFly() ? 7 : cap.category() == MountCategory.AQUATIC ? 6 : 3.5;
        int c = i % cols, r = i / cols;
        return j.origin.add((c - (cols - 1) / 2.0) * step, 0, r * step);
    }

    private MountCapability randomCap(ServerWorld w, Vec3d pos) {
        BlockPos bp = BlockPos.ofFloored(pos);
        boolean water = w.getFluidState(bp).isIn(FluidTags.WATER) || w.getFluidState(bp.down()).isIn(FluidTags.WATER);
        boolean rail = w.getBlockState(bp).isIn(BlockTags.RAILS) || w.getBlockState(bp.down()).isIn(BlockTags.RAILS);
        List<MountCapability> fit = new ArrayList<>();
        for (MountCapability c : MountRegistry.all()) {
            switch (c.category()) {
                case GROUND -> {
                    if (!c.shortName().equals("strider")) fit.add(c);
                }
                case FLYING -> fit.add(c);
                case AQUATIC -> {
                    if (water) fit.add(c);
                }
                case RAIL -> {
                    if (rail) fit.add(c);
                }
                default -> { }
            }
        }
        return fit.isEmpty() ? null : fit.get(random.nextInt(fit.size()));
    }

    private String nextName(MinecraftServer server, SpawnJob j) {
        String base = j.team == null ? "rider" : j.team.replaceAll("[^A-Za-z0-9_]", "_");
        if (base.length() > 9) base = base.substring(0, 9);
        String name;
        do {
            name = base + "_" + (++j.nameCounter);
        } while (VexBotIntegration.isBot(server, name) || server.getPlayerManager().getPlayer(name) != null);
        return name;
    }

    // ================================================================ team commands

    public Result dismountTeam(MinecraftServer server, String team) {
        int ground = 0, descending = 0, unmanaged = 0;
        for (ManagedMount m : mountsOf(team)) {
            Entity e = mgr.liveEntity(server, m);
            MountCapability cap = mgr.capabilityOf(m);
            if (e == null || cap == null) continue;
            if (cap.canFly() && isAirborne(e)) {
                ServerWorld w = Compat.worldOf(e);
                int top = Steering.terrainTop(w, e.getX(), e.getZ());
                double gy = top == Integer.MIN_VALUE ? e.getY() - 10 : top + 0.5;
                m.brain().setGoal(new Vec3d(e.getX(), gy, e.getZ()), 1.5, MountBrain.Source.DROPOFF);
                this.descending.put(m.id(), (long) mgr.currentTick());
                descending++;
            } else {
                mgr.passengers().clear(server, m);
                m.brain().clearGoal();
                ground++;
            }
        }
        for (ServerPlayerEntity b : members(server, team)) {
            if (b.hasVehicle() && mgr.ofBot(b.getNameForScoreboard()).isEmpty()) {
                b.stopRiding();
                unmanaged++;
            }
        }
        if (ground + descending + unmanaged == 0) return no("Nobody in team " + team + " is riding.");
        return ok("Team " + team + ": dismounted " + ground + " mount(s) now" + (descending > 0 ? ", " + descending + " flying mount(s) are descending first" : "")
                + (unmanaged > 0 ? ", " + unmanaged + " bot(s) from other vehicles" : "") + ".");
    }

    private static boolean isAirborne(Entity e) {
        return !e.isOnGround() && !Steering.isSolidBelow(Compat.worldOf(e), e, 3);
    }

    private void tickDescents(MinecraftServer server, long tick) {
        if (descending.isEmpty()) return;
        for (Iterator<Map.Entry<String, Long>> it = descending.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Long> en = it.next();
            ManagedMount m = mgr.get(en.getKey()).orElse(null);
            Entity e = m == null ? null : mgr.liveEntity(server, m);
            if (m == null || e == null) {
                it.remove();
                continue;
            }
            ServerWorld w = Compat.worldOf(e);
            int top = Steering.terrainTop(w, e.getX(), e.getZ());
            boolean low = e.isOnGround() || (top != Integer.MIN_VALUE && e.getY() - top <= 2.5);
            if (low) {
                mgr.passengers().clear(server, m);
                m.brain().clearGoal();
                it.remove();
            } else if (tick - en.getValue() > 600) {
                m.setLastError("descent for dismount timed out; riders kept aboard");
                m.brain().clearGoal();
                it.remove();
            }
        }
    }

    public Result regroup(ServerCommandSource src, String team) {
        Vec2f rot = src.getRotation();
        return setObjective(src.getServer(), team, src.getPosition(), rot.y, true);
    }

    public Result gotoTeam(MinecraftServer server, String team, Vec3d pos) {
        List<ManagedMount> ms = mountsOf(team);
        if (ms.isEmpty()) return no("Team " + team + " has no managed mounts with riders.");
        double cx = 0, cz = 0;
        int n = 0;
        for (ManagedMount m : ms) {
            Entity e = mgr.liveEntity(server, m);
            if (e == null) continue;
            cx += e.getX();
            cz += e.getZ();
            n++;
        }
        double heading = n == 0 ? 0 : Steering.yawTo(new Vec3d(cx / n, 0, cz / n), pos);
        return setObjective(server, team, pos, heading, false);
    }

    private Result setObjective(MinecraftServer server, String team, Vec3d anchor, double heading, boolean regroup) {
        List<ManagedMount> ms = mountsOf(team);
        if (ms.isEmpty()) return no("Team " + team + " has no managed mounts with riders.");
        Objective o = new Objective();
        o.anchor = anchor;
        o.heading = heading;
        o.regroup = regroup;
        o.since = mgr.currentTick();
        objectives.put(team.toLowerCase(Locale.ROOT), o);
        applyObjective(server, team, o);
        int onFoot = 0;
        for (ServerPlayerEntity b : members(server, team)) if (!b.hasVehicle()) onFoot++;
        return ok((regroup ? "Team " + team + " is regrouping" : "Team " + team + " is heading out") + " with " + ms.size() + " mount(s) in "
                + formations.get(team).type.id() + " formation." + (onFoot > 0 ? " " + onFoot + " bot(s) are on foot; VexMount never moves bots, only mounts." : ""));
    }

    public Result stop(MinecraftServer server, String team) {
        objectives.remove(team.toLowerCase(Locale.ROOT));
        int n = 0;
        for (ManagedMount m : mountsOf(team)) {
            MountBrain b = m.brain();
            if (b.active()) {
                b.clearGoal();
                n++;
            }
        }
        return ok("Team " + team + " stopped: " + n + " mount(s) halted" + (n == 0 ? " (none were moving)" : "") + ".");
    }

    private void tickObjectives(MinecraftServer server, long tick, VexMountConfig cfg) {
        if (objectives.isEmpty()) return;
        for (Map.Entry<String, Objective> en : objectives.entrySet()) {
            if (Math.floorMod(en.getKey().hashCode() + tick, cfg.aiUpdateInterval * 2L) != 0) continue;
            applyObjective(server, en.getKey(), en.getValue());
        }
    }

    private void applyObjective(MinecraftServer server, String team, Objective o) {
        List<ManagedMount> ms = new ArrayList<>();
        List<ManagedMount> rails = new ArrayList<>();
        double extra = 0;
        for (ManagedMount m : mountsOf(team)) {
            MountCapability cap = mgr.capabilityOf(m);
            Entity e = mgr.liveEntity(server, m);
            if (cap == null || e == null) continue;
            if (cap.category() == MountCategory.RAIL) {
                rails.add(m);
                continue;
            }
            extra = Math.max(extra, e.getWidth());
            ms.add(m);
        }
        FormationManager.State st = formations.get(team);
        List<double[]> offs = FormationManager.offsets(st, ms.size(), extra);
        double heading = o.heading + st.rotation;
        for (int i = 0; i < ms.size(); i++) {
            ManagedMount m = ms.get(i);
            MountCapability cap = mgr.capabilityOf(m);
            Vec3d p = FormationManager.toWorld(o.anchor, offs.get(i), heading);
            if (cap.canFly()) p = new Vec3d(p.x, o.anchor.y + 6 + (i % 3) * 3, p.z);
            assign(m, p, cap.profile().arriveRadius(), MountBrain.Source.FORMATION);
        }
        for (ManagedMount m : rails) assign(m, o.anchor, 2.0, MountBrain.Source.TEAM);
    }

    private static void assign(ManagedMount m, Vec3d p, double arrive, MountBrain.Source src) {
        MountBrain b = m.brain();
        if (b.source == MountBrain.Source.COMBAT || b.source == MountBrain.Source.REMOUNT || b.source == MountBrain.Source.DROPOFF) return;
        if (!m.reservations().isEmpty()) return;
        b.setGoal(p, arrive, src);
    }

    /** Direct goto for one mount (used by the goto command). */
    public Result gotoMount(ManagedMount m, Vec3d pos) {
        MountCapability cap = mgr.capabilityOf(m);
        if (cap == null) return no("Mount " + m.id() + " has an unknown type.");
        if (m.passengers().isEmpty()) return no("Mount " + m.id() + " has no rider, so there is nothing to steer it.");
        m.brain().setGoal(pos, cap.profile().arriveRadius(), MountBrain.Source.COMMAND);
        return ok("Mount " + m.id() + " (" + cap.shortName() + ") is heading to " + (int) pos.x + " " + (int) pos.y + " " + (int) pos.z + ".");
    }

    public Result setFormation(MinecraftServer server, String team, FormationManager.Type type) {
        FormationManager.State st = formations.get(team);
        if (type == FormationManager.Type.CUSTOM) {
            List<Vec3d> ps = new ArrayList<>();
            for (ManagedMount m : mountsOf(team)) {
                MountCapability cap = mgr.capabilityOf(m);
                Entity e = mgr.liveEntity(server, m);
                if (e != null && cap != null && cap.category() != MountCategory.RAIL) ps.add(Steering.pos(e));
            }
            if (ps.size() < 2) return no("A custom formation is captured from the team's current mount positions; at least 2 mounts are needed.");
            st.custom = FormationManager.capture(ps, 0);
        }
        st.type = type;
        mgr.markDirty();
        return ok("Team " + team + " formation set to " + type.id() + " (spacing " + st.spacing + ", rotation " + st.rotation + ").");
    }

    // ================================================================ views

    public List<String> statusLines(MinecraftServer server, String team) {
        List<String> out = new ArrayList<>();
        List<String> names = VexBotIntegration.teamBots(team);
        int online = 0, mounted = 0;
        for (ServerPlayerEntity b : members(server, team)) {
            online++;
            if (b.hasVehicle()) mounted++;
        }
        List<ManagedMount> ms = mountsOf(team);
        Map<String, Integer> types = new java.util.TreeMap<>();
        for (ManagedMount m : ms) types.merge(m.typeId().getPath(), 1, Integer::sum);
        out.add("Team " + team + ": " + names.size() + " bot(s), " + online + " online, " + mounted + " riding");
        out.add("Mounts: " + ms.size() + (types.isEmpty() ? "" : " " + types));
        Objective o = objectives.get(team.toLowerCase(Locale.ROOT));
        out.add("Objective: " + (o == null ? "none" : (o.regroup ? "regroup" : "goto") + " at " + (int) o.anchor.x + " " + (int) o.anchor.y + " " + (int) o.anchor.z));
        FormationManager.State st = formations.get(team);
        int rails = 0;
        for (ManagedMount m : ms) if (m.typeId().getPath().equals("minecart")) rails++;
        out.add("Formation: " + st.type.id() + ", spacing " + st.spacing + ", rotation " + st.rotation
                + (rails > 0 ? " (" + rails + " minecart(s) follow the rails and are not placed in slots)" : ""));
        return out;
    }

    public List<String> inspectLines(MinecraftServer server, String team, dev.vexmount.ai.RidingAI ai) {
        List<String> out = new ArrayList<>();
        out.add("Team " + team + " members:");
        for (String n : VexBotIntegration.teamBots(team)) {
            ServerPlayerEntity b = VexBotIntegration.resolveBot(server, n);
            if (b == null) {
                out.add(" " + n + ": offline");
                continue;
            }
            var mm = mgr.ofBot(n);
            var rider = ai.riderOrNull(n);
            String res = "";
            for (ManagedMount m : mgr.all()) {
                if (m.reservations().containsKey(n.toLowerCase(Locale.ROOT))) res = " [seat held on " + m.id() + "]";
            }
            if (mm.isPresent()) {
                ManagedMount m = mm.get();
                out.add(" " + n + ": " + m.typeId().getPath() + " " + m.id() + " seat " + (m.passengers().indexOf(n) + 1)
                        + ", " + m.vehicleState() + (rider == null ? "" : ", " + rider.state));
            } else {
                out.add(" " + n + ": " + (b.hasVehicle() ? "on an unmanaged vehicle" : "on foot")
                        + (rider == null ? "" : ", " + rider.state + (rider.lastReason.isEmpty() ? "" : " (" + rider.lastReason + ")")) + res);
            }
        }
        return out;
    }
}
