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
 * Passenger operations. Everything uses real Minecraft riding
 * (startRiding/stopRiding) and verifies the result against the entity.
 *
 * Phase 1/2 use native seats only. Capacities above a vehicle's
 * native capacity are rejected.
 */
public final class PassengerManager {

    public record Result(boolean ok, String message) {}

    public static final double MAX_ASSIGN_DISTANCE = 32.0;

    private final MountManager manager;

    PassengerManager(MountManager manager) {
        this.manager = manager;
    }

    private static Result success(String message) {
        return new Result(true, message);
    }

    private static Result failure(String message) {
        return new Result(false, message);
    }

    private static String canonical(ManagedMount mount, String botName) {
        if (botName == null) return null;

        for (String passenger : mount.passengers()) {
            if (passenger.equalsIgnoreCase(botName)) {
                return passenger;
            }
        }

        return null;
    }

    private void finish(
            MinecraftServer server,
            ManagedMount mountData,
            Entity mount
    ) {
        manager.syncOrder(server, mountData, mount);
        manager.reindex();
        manager.markDirty();
    }

    // ----------------------------------------------------------------
    // CAPACITY
    // ----------------------------------------------------------------

    public Result setCapacity(ManagedMount mount, int capacity) {
        MountCapability cap = manager.capabilityOf(mount);

        if (cap == null) {
            return failure(
                    "Mount " + mount.id()
                            + " has an unknown type (" + mount.typeId() + ")."
            );
        }

        if (capacity < 1 || capacity > 4) {
            return failure("Capacity must be between 1 and 4.");
        }

        if (capacity > cap.nativeCapacity()) {
            return failure(
                    cap.shortName() + " has " + cap.nativeCapacity()
                            + " native seat(s); VexMount has no custom seat system yet, so "
                            + capacity + " is not possible."
            );
        }

        if (capacity < mount.passengers().size()
                + mount.reservations().size()) {

            return failure(
                    "Mount " + mount.id()
                            + " carries or holds seats for "
                            + (mount.passengers().size()
                            + mount.reservations().size())
                            + " rider(s). Resolve them first; lowering capacity never ejects anyone."
            );
        }

        mount.setCapacity(capacity);
        manager.markDirty();

        return success(
                "Mount " + mount.id()
                        + " capacity set to " + capacity + "."
        );
    }

    // ----------------------------------------------------------------
    // ADD PASSENGER
    // ----------------------------------------------------------------

    public Result add(
            MinecraftServer server,
            ManagedMount mount,
            String botName
    ) {
        Result result = addInternal(server, mount, botName);

        mount.setLastError(
                result.ok() ? "" : result.message()
        );

        return result;
    }

    private Result addInternal(
            MinecraftServer server,
            ManagedMount mountData,
            String botName
    ) {
        Entity mount = manager.resolveEntity(server, mountData);

        if (mount == null) {
            return failure(
                    "Mount " + mountData.id() + " is not loaded."
            );
        }

        ServerPlayerEntity bot =
                VexBotIntegration.resolveBot(server, botName);

        if (bot == null) {
            return failure(
                    "'" + botName + "' is not an online VexBot bot."
            );
        }

        if (!bot.isAlive()) {
            return failure(
                    bot.getNameForScoreboard() + " is dead."
            );
        }

        String name = bot.getNameForScoreboard();

        if (canonical(mountData, name) != null) {
            return failure(
                    name + " is already a passenger of mount "
                            + mountData.id() + "."
            );
        }

        var other = manager.ofBot(name);

        if (other.isPresent()
                && !other.get().id().equals(mountData.id())) {

            return failure(
                    name + " is already assigned to mount "
                            + other.get().id() + ". Remove it there first."
            );
        }

        if (bot.hasVehicle()) {
            return failure(
                    name + " is already riding something else. Dismount it first."
            );
        }

        if (mountData.passengers().size()
                + mountData.reservedSeatsExcept(name)
                >= mountData.capacity()) {

            return failure(
                    "Mount " + mountData.id() + " is full ("
                            + mountData.passengers().size()
                            + " aboard, "
                            + mountData.reservedSeatsExcept(name)
                            + " held, capacity "
                            + mountData.capacity() + ")."
            );
        }

        if (Compat.worldOf(bot) != Compat.worldOf(mount)) {
            return failure(
                    name + " is in a different dimension than mount "
                            + mountData.id() + "."
            );
        }

        if (bot.distanceTo(mount) > MAX_ASSIGN_DISTANCE) {
            return failure(
                    name + " is more than "
                            + (int) MAX_ASSIGN_DISTANCE
                            + " blocks from mount "
                            + mountData.id() + "."
            );
        }

        MountCapability cap = manager.capabilityOf(mountData);

        String restriction = restriction(cap, mount, name);

        if (restriction != null) {
            return failure(restriction);
        }

        // Sneaking can prevent mounting.
        if (bot.isSneaking()) {
            bot.setSneaking(false);
        }

        // Minecraft 1.21.11 ServerPlayerEntity API.
        // First attempt: normal mounting.
        boolean started = bot.startRiding(mount, false, true);

        // Second attempt: force mounting if the first attempt fails.
        if (!started || bot.getVehicle() != mount) {
            started = bot.startRiding(mount, true, true);
        }

        // Verify that Minecraft actually mounted the bot.
        if (!started || bot.getVehicle() != mount) {
            return failure(
                    "Minecraft refused to seat "
                            + name
                            + " on mount "
                            + mountData.id()
                            + describe(mount, cap)
                            + "."
            );
        }

        mountData.passengers().add(name);
        mountData.reservations().remove(name.toLowerCase());

        finish(server, mountData, mount);

        return success(
                name + " is now in seat "
                        + (mountData.passengers().indexOf(name) + 1)
                        + " of mount "
                        + mountData.id() + "."
        );
    }

    // ----------------------------------------------------------------
    // MOUNTING RESTRICTIONS
    // ----------------------------------------------------------------

    private static String restriction(
            MountCapability cap,
            Entity mount,
            String botName
    ) {
        if (cap == null
                || !MountRegistry.isHorseFamily(cap.shortName())) {
            return null;
        }

        VexMountConfig.HorseSettings horse =
                VexMountConfig.get().horse;

        if (horse.requireSaddle
                && mount instanceof LivingEntity living
                && living.getEquippedStack(EquipmentSlot.SADDLE).isEmpty()) {

            return "Mounting restriction: "
                    + cap.shortName()
                    + " has no saddle (horse.requireSaddle is on).";
        }

        if (!horse.allowBabies
                && mount instanceof LivingEntity living
                && living.isBaby()) {

            return "Mounting restriction: baby mounts are not allowed "
                    + "(horse.allowBabies is off).";
        }

        if (!horse.allowedTeams.isEmpty()) {
            String team = VexBotIntegration.teamOf(botName);

            boolean allowed = false;

            if (team != null) {
                for (String allowedTeam : horse.allowedTeams) {
                    if (allowedTeam.equalsIgnoreCase(team)) {
                        allowed = true;
                        break;
                    }
                }
            }

            if (!allowed) {
                return "Mounting restriction: "
                        + botName
                        + "'s team may not use horses "
                        + "(horse.allowedTeams).";
            }
        }

        return null;
    }

    // ----------------------------------------------------------------
    // MOUNT DEBUG INFORMATION
    // ----------------------------------------------------------------

    private static String describe(
            Entity mount,
            MountCapability cap
    ) {
        StringBuilder description = new StringBuilder(" (");

        description.append(mount.getPassengerList().size())
                .append(" real passenger(s)");

        if (mount instanceof LivingEntity living) {
            description.append(", baby=")
                    .append(living.isBaby());

            description.append(", saddle=")
                    .append(!living.getEquippedStack(
                            EquipmentSlot.SADDLE
                    ).isEmpty());

            description.append(", body item=")
                    .append(
                            living.getEquippedStack(
                                    EquipmentSlot.BODY
                            ).isEmpty()
                                    ? "none"
                                    : "present"
                    );
        }

        if (cap != null && cap.requiresHarness()) {
            description.append(", needs harness");
        }

        return description.append(")").toString();
    }

    // ----------------------------------------------------------------
    // REMOVE PASSENGER
    // ----------------------------------------------------------------

    public Result remove(
            MinecraftServer server,
            ManagedMount mountData,
            String botName
    ) {
        String name = canonical(mountData, botName);

        if (name == null) {
            if (mountData.reservations().remove(
                    botName == null ? "" : botName.toLowerCase()
            ) != null) {

                return success(
                        "Released the seat held for "
                                + botName
                                + " on mount "
                                + mountData.id() + "."
                );
            }

            return failure(
                    botName + " is not a passenger of mount "
                            + mountData.id() + "."
            );
        }

        Entity mount =
                manager.resolveEntity(server, mountData);

        ServerPlayerEntity bot =
                VexBotIntegration.resolveBot(server, name);

        if (bot != null
                && mount != null
                && bot.getVehicle() == mount) {

            bot.stopRiding();
        }

        mountData.passengers().remove(name);
        mountData.reservations().remove(name.toLowerCase());

        if (mount != null) {
            finish(server, mountData, mount);
        } else {
            manager.reindex();
            manager.markDirty();
        }

        return success(
                name + " left mount "
                        + mountData.id() + "."
        );
    }

    // ----------------------------------------------------------------
    // SILENT PASSENGER REMOVAL
    // ----------------------------------------------------------------

    /**
     * Bookkeeping only, for a bot that is already off the mount.
     * Used by ReturnManager.
     */
    public void dropSilently(
            MinecraftServer server,
            ManagedMount mountData,
            String name,
            Entity mount
    ) {
        mountData.passengers().remove(name);

        if (mount != null) {
            finish(server, mountData, mount);
        } else {
            manager.reindex();
        }
    }

    // ----------------------------------------------------------------
    // CLEAR PASSENGERS
    // ----------------------------------------------------------------

    public Result clear(
            MinecraftServer server,
            ManagedMount mountData
    ) {
        if (mountData.passengers().isEmpty()
                && mountData.reservations().isEmpty()) {

            return failure(
                    "Mount " + mountData.id() + " has no passengers."
            );
        }

        int count = mountData.passengers().size();

        Entity mount =
                manager.resolveEntity(server, mountData);

        for (String name : new ArrayList<>(
                mountData.passengers()
        )) {
            ServerPlayerEntity bot =
                    VexBotIntegration.resolveBot(server, name);

            if (bot != null
                    && mount != null
                    && bot.getVehicle() == mount) {

                bot.stopRiding();
            }
        }

        mountData.passengers().clear();
        mountData.reservations().clear();

        if (mount != null) {
            finish(server, mountData, mount);
        } else {
            manager.reindex();
            manager.markDirty();
        }

        return success(
                "Removed " + count
                        + " passenger(s) from mount "
                        + mountData.id() + "."
        );
    }

    // ----------------------------------------------------------------
    // SEATS / PILOT
    // ----------------------------------------------------------------

    public Result setSeat(
            MinecraftServer server,
            ManagedMount mountData,
            String botName,
            int seat
    ) {
        String name = canonical(mountData, botName);

        if (name == null) {
            return failure(
                    botName + " is not a passenger of mount "
                            + mountData.id() + "."
            );
        }

        Entity mount =
                manager.resolveEntity(server, mountData);

        if (mount == null) {
            return failure(
                    "Mount " + mountData.id() + " is not loaded."
            );
        }

        if (seat < 1 || seat > mountData.capacity()) {
            return failure(
                    "Seat must be between 1 and "
                            + mountData.capacity()
                            + " for mount "
                            + mountData.id() + "."
            );
        }

        if (seat > mountData.passengers().size()) {
            return failure(
                    "Seats fill in order; mount "
                            + mountData.id()
                            + " has "
                            + mountData.passengers().size()
                            + " passenger(s), so valid seats are 1-"
                            + mountData.passengers().size()
                            + "."
            );
        }

        int current =
                mountData.passengers().indexOf(name) + 1;

        if (current == seat) {
            return success(
                    name + " already sits in seat "
                            + seat + "."
            );
        }

        MountCapability cap =
                manager.capabilityOf(mountData);

        if (cap != null
                && cap.canFly()
                && !mount.isOnGround()) {

            return failure(
                    "Mount " + mountData.id()
                            + " is airborne. Re-seating dismounts bots "
                            + "for a moment and would drop them; land it first."
            );
        }

        // Construct the desired passenger order.
        List<String> desired =
                new ArrayList<>(mountData.passengers());

        desired.remove(name);
        desired.add(seat - 1, name);

        // Find the first passenger whose seat changes.
        int unchanged = 0;

        while (unchanged < desired.size()
                && desired.get(unchanged).equals(
                        mountData.passengers().get(unchanged)
                )) {

            unchanged++;
        }

        // Resolve all passengers that need to move.
        List<ServerPlayerEntity> moving =
                new ArrayList<>();

        for (int i = unchanged; i < desired.size(); i++) {
            ServerPlayerEntity bot =
                    VexBotIntegration.resolveBot(
                            server,
                            desired.get(i)
                    );

            if (bot == null || bot.getVehicle() != mount) {
                return failure(
                        "Cannot re-seat: "
                                + desired.get(i)
                                + " is not aboard right now."
                );
            }

            moving.add(bot);
        }

        // Remove moving passengers from bookkeeping first.
        // This prevents the seat watcher from treating the
        // temporary dismount as an unexpected dismount.
        mountData.passengers().clear();

        // Dismount in reverse order.
        for (int i = moving.size() - 1; i >= 0; i--) {
            moving.get(i).stopRiding();
        }

        // Restore passengers whose seats did not change.
        for (int i = 0; i < unchanged; i++) {
            mountData.passengers().add(desired.get(i));
        }

        // Re-seat each moving passenger.
        List<String> failed = new ArrayList<>();

        for (ServerPlayerEntity bot : moving) {

            // First attempt: normal mounting.
            boolean ok = bot.startRiding(
                    mount,
                    false,
                    true
            ) && bot.getVehicle() == mount;

            // Second attempt: forced mounting.
            if (!ok) {
                ok = bot.startRiding(
                        mount,
                        true,
                        true
                ) && bot.getVehicle() == mount;
            }

            if (ok) {
                mountData.passengers().add(
                        bot.getNameForScoreboard()
                );
            } else {
                failed.add(
                        bot.getNameForScoreboard()
                );
            }
        }

        finish(server, mountData, mount);

        mountData.setLastPilot(mountData.pilot());

        if (!failed.isEmpty()) {
            return failure(
                    "Re-seating partly failed; "
                            + String.join(", ", failed)
                            + " could not be seated again and are now off the mount."
            );
        }

        return success(
                name + " moved to seat "
                        + seat
                        + " of mount "
                        + mountData.id() + "."
        );
    }

    // ----------------------------------------------------------------
    // PROMOTE PASSENGER TO PILOT
    // ----------------------------------------------------------------

    public Result promote(
            MinecraftServer server,
            ManagedMount mountData,
            String botName
    ) {
        return setSeat(server, mountData, botName, 1);
    }
}
