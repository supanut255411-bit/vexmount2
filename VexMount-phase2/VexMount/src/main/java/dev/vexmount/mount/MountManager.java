package dev.vexmount.mount;

import dev.vexmount.VexMountInitializer;
import dev.vexmount.ai.MountBrain;
import dev.vexmount.ai.MountDriver;
import dev.vexmount.ai.ReturnManager;
import dev.vexmount.ai.RidingAI;
import dev.vexmount.config.VexMountConfig;
import dev.vexmount.perf.MountPerformance;
import dev.vexmount.team.CustomizationManager;
import dev.vexmount.team.FormationManager;
import dev.vexmount.team.TeamOps;
import dev.vexmount.util.Compat;
import net.minecraft.entity.Entity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Owns every managed mount and drives all subsystems from one tick: reconcile (staggered), driver
 * (movement), seat-return (potion/crouch dismounts), riding AI (per-bot decisions) and team jobs.
 * The real passenger relationship on the Minecraft entity is the source of truth. Main-thread only.
 */
public final class MountManager {
    private static final int RECONCILE_INTERVAL = 20;
    private static final int SAVE_INTERVAL = 6000;
    private static final int MISS_LIMIT = 3;

    private final Map<String, ManagedMount> mounts = new LinkedHashMap<>();
    private final Map<String, String> botIndex = new HashMap<>(); // lower-case bot name -> mount id
    private final PassengerManager passengers = new PassengerManager(this);
    private final MountDriver driver = new MountDriver();
    private final RidingAI ridingAI = new RidingAI();
    private final ReturnManager returns = new ReturnManager();
    private final FormationManager formations = new FormationManager();
    private final TeamOps teams = new TeamOps(this, formations);
    private final CustomizationManager customization = new CustomizationManager(this);

    private int nextId = 1;
    private int happyGhastDefaultCapacity = 4;
    private boolean dirty;
    private long tickCounter;
    private long reconcileCalls;
    private long reconcileNanos;
    private long slowestTickNanos;

    public PassengerManager passengers() { return passengers; }
    public RidingAI ridingAI() { return ridingAI; }
    public ReturnManager returns() { return returns; }
    public FormationManager formations() { return formations; }
    public TeamOps teams() { return teams; }
    public CustomizationManager customization() { return customization; }
    public MountDriver driver() { return driver; }
    public long currentTick() { return tickCounter; }

    // ---------------------------------------------------------------- lookup

    public Collection<ManagedMount> all() { return mounts.values(); }

    public Optional<ManagedMount> get(String id) {
        return id == null ? Optional.empty() : Optional.ofNullable(mounts.get(id.toLowerCase()));
    }

    public Optional<ManagedMount> ofBot(String botName) {
        if (botName == null) return Optional.empty();
        String id = botIndex.get(botName.toLowerCase());
        return id == null ? Optional.empty() : Optional.ofNullable(mounts.get(id));
    }

    public MountCapability capabilityOf(ManagedMount m) {
        return MountRegistry.byEntityId(m.typeId());
    }

    public Entity resolveEntity(MinecraftServer server, ManagedMount m) {
        ServerWorld preferred = server.getWorld(RegistryKey.of(RegistryKeys.WORLD, m.dimension()));
        if (preferred != null) {
            Entity e = preferred.getEntity(m.entityUuid());
            if (e != null && !e.isRemoved()) return e;
        }
        for (ServerWorld w : server.getWorlds()) {
            if (w == preferred) continue;
            Entity e = w.getEntity(m.entityUuid());
            if (e != null && !e.isRemoved()) return e;
        }
        return null;
    }

    /** Cached entity lookup; re-resolves only when the cached reference was removed or never set. */
    public Entity liveEntity(MinecraftServer server, ManagedMount m) {
        Entity r = m.entityRef();
        if (r != null && !r.isRemoved() && r.isAlive()) return r;
        Entity e = resolveEntity(server, m);
        m.setEntityRef(e);
        return e;
    }

    // ---------------------------------------------------------------- registration

    public ManagedMount register(Entity entity, MountCapability cap) {
        String id = "m" + nextId++;
        int capacity = cap.shortName().equals("happy_ghast")
                ? Math.min(happyGhastDefaultCapacity, cap.maxConfigurableCapacity())
                : cap.maxConfigurableCapacity();
        ServerWorld world = Compat.worldOf(entity);
        BlockPos p = entity.getBlockPos();
        ManagedMount m = new ManagedMount(id, entity.getUuid(), cap.entityId(), capacity,
                world.getRegistryKey().getValue(), p.getX(), p.getY(), p.getZ());
        m.setEntityRef(entity);
        if (entity instanceof MobEntity mob) mob.setPersistent(); // never despawn
        MountProtection.protect(entity.getUuid());
        mounts.put(id, m);
        dirty = true;
        return m;
    }

    public void remove(ManagedMount m) {
        mounts.remove(m.id());
        MountProtection.unprotect(m.entityUuid());
        reindex();
        dirty = true;
    }

    void reindex() {
        botIndex.clear();
        for (ManagedMount m : mounts.values()) {
            for (String p : m.passengers()) botIndex.put(p.toLowerCase(), m.id());
        }
    }

    public void markDirty() { dirty = true; }

    public int happyGhastDefaultCapacity() { return happyGhastDefaultCapacity; }

    public void setHappyGhastDefaultCapacity(int n) {
        happyGhastDefaultCapacity = Math.max(1, Math.min(4, n));
        dirty = true;
    }

    // ---------------------------------------------------------------- reconcile

    /**
     * Rebuilds the passenger list from the entity's real passengers (tracked bots only), detects pilot
     * succession and refreshes the vehicle state. A mount whose rider died is simply left alone: it stays
     * in the world, managed and protected, with its equipment and health untouched.
     */
    void syncOrder(MinecraftServer server, ManagedMount m, Entity entity) {
        List<String> before = new ArrayList<>(m.passengers());
        List<String> after = new ArrayList<>();
        for (Entity p : entity.getPassengerList()) {
            if (p instanceof ServerPlayerEntity sp && sp.isAlive()) {
                String n = sp.getNameForScoreboard();
                for (String tracked : before) {
                    if (tracked.equalsIgnoreCase(n)) {
                        after.add(tracked);
                        break;
                    }
                }
            }
        }
        if (!after.equals(before)) {
            m.setPassengers(after);
            reindex();
            dirty = true;
        }

        String pilot = m.pilot();
        String previous = m.lastPilot();
        boolean succession = previous != null && (pilot == null || !previous.equalsIgnoreCase(pilot));
        if (succession) {
            if (pilot != null) {
                VexMountInitializer.LOG.info("[VexMount] Mount {}: pilot {} is gone, seat 1 is now {}.", m.id(), previous, pilot);
            } else {
                VexMountInitializer.LOG.info("[VexMount] Mount {}: pilot {} is gone and nobody is aboard; the mount stays.", m.id(), previous);
            }
        }
        m.setLastPilot(pilot);

        MountBrain b = m.brain();
        if (!m.occupied() && b.active() && b.source != MountBrain.Source.REMOUNT) b.clearGoal(); // orphaned mounts do not keep travelling

        if (!b.active()) {
            if (!m.occupied()) m.setVehicleState(VehicleState.UNASSIGNED);
            else if (succession && pilot != null && m.isHappyGhast()) m.setVehicleState(VehicleState.PILOT_TRANSFER);
            else if (m.isHappyGhast() && pilot != null) m.setVehicleState(VehicleState.PILOTING);
            else m.setVehicleState(VehicleState.IDLE);
        }
    }

    /** @return true when the mount record is stale and must be dropped */
    private boolean reconcile(MinecraftServer server, ManagedMount m) {
        Entity entity = resolveEntity(server, m);
        if (entity == null) {
            ServerWorld w = server.getWorld(RegistryKey.of(RegistryKeys.WORLD, m.dimension()));
            boolean chunkLoaded = w != null && w.isChunkLoaded(m.lastX() >> 4, m.lastZ() >> 4);
            m.setLoaded(false);
            m.setEntityRef(null);
            if (chunkLoaded) {
                m.setMissCount(m.missCount() + 1);
                return m.missCount() >= MISS_LIMIT;
            }
            m.setMissCount(0);
            return false;
        }
        m.setEntityRef(entity);
        m.setMissCount(0);
        m.setLoaded(true);
        if (!entity.isAlive()) return true; // the mount itself died: only the record goes
        BlockPos p = entity.getBlockPos();
        m.setLocation(Compat.worldOf(entity).getRegistryKey().getValue(), p.getX(), p.getY(), p.getZ());
        syncOrder(server, m, entity);
        if (!m.appearanceChecked()) customization.restore(server, m, entity);
        return false;
    }

    public boolean recheckNow(MinecraftServer server, ManagedMount m) {
        if (reconcile(server, m)) {
            VexMountInitializer.LOG.info("[VexMount] Mount {} no longer exists; record removed.", m.id());
            remove(m);
            return true;
        }
        return false;
    }

    public void tick(MinecraftServer server) {
        tickCounter++;
        long total0 = MountPerformance.begin();
        if (!mounts.isEmpty()) {
            long start = System.nanoTime();
            List<ManagedMount> stale = null;
            for (ManagedMount m : mounts.values()) {
                if (Math.floorMod(m.id().hashCode() + tickCounter, RECONCILE_INTERVAL) != 0) continue;
                long t = System.nanoTime();
                boolean drop = reconcile(server, m);
                reconcileNanos += System.nanoTime() - t;
                reconcileCalls++;
                if (drop) {
                    if (stale == null) stale = new ArrayList<>();
                    stale.add(m);
                }
            }
            if (stale != null) {
                for (ManagedMount m : stale) {
                    VexMountInitializer.LOG.info("[VexMount] Mount {} ({}) no longer exists; record removed.", m.id(), m.typeId());
                    mounts.remove(m.id());
                    MountProtection.unprotect(m.entityUuid());
                }
                reindex();
                dirty = true;
            }
            long dt = System.nanoTime() - start;
            if (dt > slowestTickNanos) slowestTickNanos = dt;

            returns.tick(server, this, ridingAI, tickCounter);
            driver.tick(server, this, tickCounter);
            ridingAI.tick(server, this, tickCounter);
        }
        teams.tick(server, tickCounter);
        if (dirty && tickCounter % SAVE_INTERVAL == 0) save(server);
        MountPerformance.end("vexmount-total", total0);
        MountPerformance.tickEnd();
    }

    // ---------------------------------------------------------------- persistence

    public void load(MinecraftServer server) {
        mounts.clear();
        botIndex.clear();
        MountProtection.clear();
        VexMountConfig cfg = VexMountConfig.get();
        nextId = 1;
        happyGhastDefaultCapacity = cfg.happyGhastDefaultCapacity;
        dirty = false;
        reconcileCalls = 0;
        reconcileNanos = 0;
        slowestTickNanos = 0;
        tickCounter = 0;

        Path file = MountPersistence.file(server);
        try {
            MountPersistence.Snapshot s = MountPersistence.read(file, cfg.happyGhastDefaultCapacity);
            nextId = Math.max(1, s.nextId());
            happyGhastDefaultCapacity = Math.max(1, Math.min(4, s.happyGhastDefaultCapacity()));
            formations.fromJson(s.formations());
            int skipped = s.skipped();
            for (ManagedMount m : s.mounts()) {
                MountCapability cap = MountRegistry.byEntityId(m.typeId());
                if (cap == null) {
                    skipped++;
                    continue;
                }
                m.setCapacity(Math.max(1, Math.min(m.capacity(), cap.maxConfigurableCapacity())));
                if (m.passengers().size() > m.capacity()) m.setPassengers(m.passengers().subList(0, m.capacity()));
                if (mounts.putIfAbsent(m.id(), m) != null) {
                    skipped++;
                    continue;
                }
                MountProtection.protect(m.entityUuid());
                if (m.id().startsWith("m")) {
                    try {
                        nextId = Math.max(nextId, Integer.parseInt(m.id().substring(1)) + 1);
                    } catch (NumberFormatException ignored) {
                        // non-numeric id: harmless
                    }
                }
            }
            reindex();
            VexMountInitializer.LOG.info("[VexMount] Loaded {} managed mount(s){}.", mounts.size(),
                    skipped > 0 ? " (" + skipped + " unusable entr" + (skipped == 1 ? "y" : "ies") + " skipped)" : "");
        } catch (IOException | RuntimeException e) {
            VexMountInitializer.LOG.error("[VexMount] Could not read {}: {}. Starting empty; the unreadable file is kept as a backup.", file, e.toString());
            try {
                Files.copy(file, file.resolveSibling("mounts.json.corrupt-" + System.currentTimeMillis()));
            } catch (IOException | RuntimeException backupFailure) {
                VexMountInitializer.LOG.error("[VexMount] Backup of the unreadable file also failed: {}", backupFailure.toString());
            }
        }
    }

    public void save(MinecraftServer server) {
        Path file = MountPersistence.file(server);
        try {
            MountPersistence.write(file, new MountPersistence.Snapshot(nextId, happyGhastDefaultCapacity,
                    new ArrayList<>(mounts.values()), 0, formations.toJson(), VexMountConfig.get().persistCustomization));
            dirty = false;
        } catch (IOException | RuntimeException e) {
            VexMountInitializer.LOG.error("[VexMount] Could not save {}: {}", file, e.toString());
        }
    }

    // ---------------------------------------------------------------- metrics (real data only)

    public int mountCount() { return mounts.size(); }

    public int loadedCount() {
        int n = 0;
        for (ManagedMount m : mounts.values()) if (m.loaded()) n++;
        return n;
    }

    public int seatsTotal() {
        int n = 0;
        for (ManagedMount m : mounts.values()) n += m.capacity();
        return n;
    }

    public int seatsOccupied() {
        int n = 0;
        for (ManagedMount m : mounts.values()) n += m.passengers().size();
        return n;
    }

    public int activeGoals() {
        int n = 0;
        for (ManagedMount m : mounts.values()) if (m.brain().active()) n++;
        return n;
    }

    public long reconcileCalls() { return reconcileCalls; }

    public double avgReconcileMicros() {
        return reconcileCalls == 0 ? 0.0 : (reconcileNanos / 1000.0) / reconcileCalls;
    }

    public double slowestTickMicros() { return slowestTickNanos / 1000.0; }
}
