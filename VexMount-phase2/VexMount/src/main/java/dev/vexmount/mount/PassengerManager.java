package dev.vexmount.mount;

import dev.vexmount.config.VexMountConfig;
import dev.vexmount.integration.VexBotIntegration;
import dev.vexmount.util.Compat;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.ArrayList;
import java.util.List;

/**
 * Passenger operations. Everything uses real Minecraft riding (startRiding/stopRiding) and then verifies
 * the result against the entity, so a vehicle that refuses a passenger is reported (and the reason is kept
 * in the mount's lastError for the debug command) instead of being recorded. Phase 1/2 use native seats
 * only; capacities above a vehicle's native capacity are rejected.
 */
public final class PassengerManager {
    public record Result(boolean ok, String message) {}

    public static final double MAX_ASSIGN_DISTANCE = 32.0;

    private final MountManager manager;

    PassengerManager(MountManager manager) {
        this.manager = manager;
    }

    private static Result success(String m) { return new Result(true, m); }
    private static Result failure(String m) { return new Result(false, m); }

    private static String canonical(ManagedMount m, String botName) {
        if (botName == null) return null;
        for (String p : m.passengers()) if (p.equalsIgnoreCase(botName)) return p;
        return null;
    }

    private void finish(MinecraftServer server, ManagedMount m, Entity mount) {
        manager.syncOrder(server, m, mount);
        manager.reindex();
        manager.markDirty();
    }

    // ---------------------------------------------------------------- capacity

    public Result setCapacity(ManagedMount m, int n) {
        MountCapability cap = manager.capabilityOf(m);
        if (cap == null) return failure("Mount " + m.id() + " has an unknown type (" + m.typeId() + ").");
        if (n < 1 || n > 4) return failure("Capacity must be between 1 and 4.");
        if (n > cap.nativeCapacity()) {
            return failure(cap.shortName() + " has " + cap.nativeCapacity() + " native seat(s); VexMount has no custom seat system yet, so "
                    + n + " is not possible.");
        }
        if (n < m.passengers().size() + m.reservations().size()) {
            return failure("Mount " + m.id() + " carries or holds seats for " + (m.passengers().size() + m.reservations().size())
                    + " rider(s). Resolve them first; lowering capacity never ejects anyone.");
        }
        m.setCapacity(n);
        manager.markDirty();
        return success("Mount " + m.id() + " capacity set to " + n + ".");
    }

    // ---------------------------------------------------------------- add / remove / clear

    public Result add(MinecraftServer server, ManagedMount m, String botName) {
        Result r = addInternal(server, m, botName);
        m.setLastError(r.ok() ? "" : r.message());
        return r;
    }

    private Result addInternal(MinecraftServer server, ManagedMount m, String botName) {
        Entity mount = manager.resolveEntity(server, m);
        if (mount == null) return failure("Mount " + m.id() + " is not loaded.");
        ServerPlayerEntity bot = VexBotIntegration.resolveBot(server, botName);
        if (bot == null) return failure("'" + botName + "' is not an online VexBot bot.");
        if (!bot.isAlive()) return failure(bot.getNameForScoreboard() + " is dead.");
        String name = bot.getNameForScoreboard();

        if (canonical(m, name) != null) return failure(name + " is already a passenger of mount " + m.id() + ".");
        var other = manager.ofBot(name);
        if (other.isPresent() && !other.get().id().equals(m.id())) {
            return failure(name + " is already assigned to mount " + other.get().id() + ". Remove it there first.");
        }
        if (bot.hasVehicle()) return failure(name + " is already riding something else. Dismount it first.");
        if (m.passengers().size() + m.reservedSeatsExcept(name) >= m.capacity()) {
            return failure("Mount " + m.id() + " is full (" + m.passengers().size() + " aboard, "
                    + m.reservedSeatsExcept(name) + " held, capacity " + m.capacity() + ").");
        }
        if (Compat.worldOf(bot) != Compat.worldOf(mount)) return failure(name + " is in a different dimension than mount " + m.id() + ".");
        if (bot.distanceTo(mount) > MAX_ASSIGN_DISTANCE) {
            return failure(name + " is more than " + (int) MAX_ASSIGN_DISTANCE + " blocks from mount " + m.id() + ".");
        }

        MountCapability cap = manager.capabilityOf(m);
        String restriction = restriction(cap, mount, name);
        if (restriction != null) return failure(restriction);

        if (bot.isSneaking()) bot.setSneaking(false); // sneaking blocks riding
        boolean started = bot.startRiding(mount, false);
        if (!started || bot.getVehicle() != mount) {
            started = bot.startRiding(mount, true); // second try, skipping the riding cooldown
        }
        if (!started || bot.getVehicle() != mount) {
            return failure("Minecraft refused to seat " + name + " on mount " + m.id() + describe(mount, cap) + ".");
        }
        m.passengers().add(name);
        m.reservations().remove(name.toLowerCase());
        finish(server, m, mount);
        return success(name + " is now in seat " + (m.passengers().indexOf(name) + 1) + " of mount " + m.id() + ".");
    }

    /** Mounting restrictions (config.horse) for the horse family; null = allowed. */
    private static String restriction(MountCapability cap, Entity mount, String botName) {
        if (cap == null || !MountRegistry.isHorseFamily(cap.shortName())) return null;
        VexMountConfig.HorseSettings h = VexMountConfig.get().horse;
        if (h.requireSaddle && mount instanceof LivingEntity lv && lv.getEquippedStack(EquipmentSlot.SADDLE).isEmpty()) {
            return "Mounting restriction: " + cap.shortName() + " has no saddle (horse.requireSaddle is on).";
        }
        if (!h.allowBabies && mount instanceof LivingEntity lv && lv.isBaby()) {
            return "Mounting restriction: baby mounts are not allowed (horse.allowBabies is off).";
        }
        if (!h.allowedTeams.isEmpty()) {
            String team = VexBotIntegration.teamOf(botName);
            boolean ok = false;
            if (team != null) for (String t : h.allowedTeams) if (t.equalsIgnoreCase(team)) ok = true;
            if (!ok) return "Mounting restriction: " + botName + "'s team may not use horses (horse.allowedTeams).";
        }
        return null;
    }

    private static String describe(Entity mount, MountCapability cap) {
        StringBuilder sb = new StringBuilder(" (");
        sb.append(mount.getPassengerList().size()).append(" real passenger(s)");
        if (mount instanceof LivingEntity lv) {
            sb.append(", baby=").append(lv.isBaby());
            sb.append(", saddle=").append(!lv.getEquippedStack(EquipmentSlot.SADDLE).isEmpty());
            sb.append(", body item=").append(lv.getEquippedStack(EquipmentSlot.BODY).isEmpty() ? "none" : "present");
        }
        if (cap != null && cap.requiresHarness()) sb.append(", needs harness");
        return sb.append(")").toString();
    }

    public Result remove(MinecraftServer server, ManagedMount m, String botName) {
        String name = canonical(m, botName);
        if (name == null) {
            if (m.reservations().remove(botName == null ? "" : botName.toLowerCase()) != null) {
                return success("Released the seat held for " + botName + " on mount " + m.id() + ".");
            }
            return failure(botName + " is not a passenger of mount " + m.id() + ".");
        }
        Entity mount = manager.resolveEntity(server, m);
        ServerPlayerEntity bot = VexBotIntegration.resolveBot(server, name);
        if (bot != null && mount != null && bot.getVehicle() == mount) bot.stopRiding();
        m.passengers().remove(name);
        m.reservations().remove(name.toLowerCase());
        if (mount != null) finish(server, m, mount);
        else {
            manager.reindex();
            manager.markDirty();
        }
        return success(name + " left mount " + m.id() + ".");
    }

    /** Bookkeeping only, for a bot that is already off the mount (used by ReturnManager). */
    public void dropSilently(MinecraftServer server, ManagedMount m, String name, Entity mount) {
        m.passengers().remove(name);
        if (mount != null) finish(server, m, mount);
        else manager.reindex();
    }

    public Result clear(MinecraftServer server, ManagedMount m) {
        if (m.passengers().isEmpty() && m.reservations().isEmpty()) return failure("Mount " + m.id() + " has no passengers.");
        int n = m.passengers().size();
        Entity mount = manager.resolveEntity(server, m);
        for (String name : new ArrayList<>(m.passengers())) {
            ServerPlayerEntity bot = VexBotIntegration.resolveBot(server, name);
            if (bot != null && mount != null && bot.getVehicle() == mount) bot.stopRiding();
        }
        m.passengers().clear();
        m.reservations().clear();
        if (mount != null) finish(server, m, mount);
        else {
            manager.reindex();
            manager.markDirty();
        }
        return success("Removed " + n + " passenger(s) from mount " + m.id() + ".");
    }

    // ---------------------------------------------------------------- seats / pilot

    public Result setSeat(MinecraftServer server, ManagedMount m, String botName, int seat) {
        String name = canonical(m, botName);
        if (name == null) return failure(botName + " is not a passenger of mount " + m.id() + ".");
        Entity mount = manager.resolveEntity(server, m);
        if (mount == null) return failure("Mount " + m.id() + " is not loaded.");
        if (seat < 1 || seat > m.capacity()) return failure("Seat must be between 1 and " + m.capacity() + " for mount " + m.id() + ".");
        if (seat > m.passengers().size()) {
            return failure("Seats fill in order; mount " + m.id() + " has " + m.passengers().size() + " passenger(s), so valid seats are 1-"
                    + m.passengers().size() + ".");
        }
        int current = m.passengers().indexOf(name) + 1;
        if (current == seat) return success(name + " already sits in seat " + seat + ".");

        MountCapability cap = manager.capabilityOf(m);
        if (cap != null && cap.canFly() && !mount.isOnGround()) {
            return failure("Mount " + m.id() + " is airborne. Re-seating dismounts bots for a moment and would drop them; land it first.");
        }

        List<String> desired = new ArrayList<>(m.passengers());
        desired.remove(name);
        desired.add(seat - 1, name);

        int k = 0;
        while (k < desired.size() && desired.get(k).equals(m.passengers().get(k))) k++;

        List<ServerPlayerEntity> moving = new ArrayList<>();
        for (int i = k; i < desired.size(); i++) {
            ServerPlayerEntity b = VexBotIntegration.resolveBot(server, desired.get(i));
            if (b == null || b.getVehicle() != mount) {
                return failure("Cannot re-seat: " + desired.get(i) + " is not aboard right now.");
            }
            moving.add(b);
        }
        // the bots are removed from the list first so the seat watcher does not mistake this for an unexpected dismount
        List<String> backup = new ArrayList<>(m.passengers());
        m.passengers().clear();
        for (int i = moving.size() - 1; i >= 0; i--) moving.get(i).stopRiding();
        for (int i = 0; i < k; i++) m.passengers().add(desired.get(i));

        List<String> failed = new ArrayList<>();
        for (ServerPlayerEntity b : moving) {
            boolean ok = b.startRiding(mount, false) && b.getVehicle() == mount;
            if (!ok) ok = b.startRiding(mount, true) && b.getVehicle() == mount;
            if (ok) m.passengers().add(b.getNameForScoreboard());
            else failed.add(b.getNameForScoreboard());
        }
        finish(server, m, mount);
        m.setLastPilot(m.pilot());
        if (!failed.isEmpty()) {
            return failure("Re-seating partly failed; " + String.join(", ", failed) + " could not be seated again and are now off the mount.");
        }
        return success(name + " moved to seat " + seat + " of mount " + m.id() + ".");
    }

    public Result promote(MinecraftServer server, ManagedMount m, String botName) {
        return setSeat(server, m, botName, 1);
    }
}
