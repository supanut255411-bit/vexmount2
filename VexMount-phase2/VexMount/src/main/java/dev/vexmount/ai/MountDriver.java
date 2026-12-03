package dev.vexmount.ai;

import dev.vexmount.VexMountInitializer;
import dev.vexmount.config.VexMountConfig;
import dev.vexmount.mount.ManagedMount;
import dev.vexmount.mount.MountCapability;
import dev.vexmount.mount.MountCategory;
import dev.vexmount.mount.MountManager;
import dev.vexmount.mount.MountProfile;
import dev.vexmount.mount.VehicleState;
import dev.vexmount.perf.MountPerformance;
import dev.vexmount.util.Compat;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.MovementType;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.Vec3d;

import java.util.Random;

/**
 * Moves managed mounts.
 *
 * Why this exists: Minecraft only runs a ridden vehicle's movement from the rider's client input, and
 * bots have no client, so a bot-ridden horse, boat or Happy Ghast simply stands still. The driver
 * therefore moves the mount itself, on the server, one tick at a time: it asks the category's
 * navigator what it wants, smooths speed and turning with the mount's profile, and applies the result
 * with Entity.move so collisions are still handled by the game. Exactly one driver (this one) moves a
 * mount; the mob's own AI is switched off while VexMount is driving it and restored afterwards.
 */
public final class MountDriver {
    private final GroundNavigation ground = new GroundNavigation();
    private final WaterNavigation water = new WaterNavigation();
    private final FlightNavigation flight = new FlightNavigation();
    private final RailNavigation rail = new RailNavigation();
    private final Random random = new Random();

    public void tick(MinecraftServer server, MountManager mgr, long tick) {
        VexMountConfig cfg = VexMountConfig.get();
        Steering.resetPathBudget(cfg.maxPathsPerTick);
        long t0 = MountPerformance.begin();
        for (ManagedMount m : mgr.all()) {
            MountCapability cap = mgr.capabilityOf(m);
            if (cap == null || !m.loaded()) continue;
            MountBrain b = m.brain();
            boolean hasPilot = m.occupied();
            if (!hasPilot && !b.active() && !b.aiDisabledByUs) continue;
            Entity e = mgr.liveEntity(server, m);
            if (e == null || !e.isAlive()) continue;
            manageAi(e, b, hasPilot);
            drive(mgr, m, cap, b, e, tick, cfg);
        }
        MountPerformance.end("drive", t0);
    }

    /** Take the mob's own AI offline while we drive it, give it back when we are done. */
    private static void manageAi(Entity e, MountBrain b, boolean hasPilot) {
        if (!(e instanceof MobEntity mob)) return;
        boolean want = hasPilot || b.active();
        if (want) {
            if (!mob.isAiDisabled()) {
                mob.setAiDisabled(true);
                b.aiDisabledByUs = true;
            }
        } else if (b.aiDisabledByUs) {
            mob.setAiDisabled(false);
            b.aiDisabledByUs = false;
        }
    }

    private void drive(MountManager mgr, ManagedMount m, MountCapability cap, MountBrain b, Entity e, long tick, VexMountConfig cfg) {
        ServerWorld world = Compat.worldOf(e);
        MountProfile p = cap.profile();
        NavContext c = new NavContext(world, e, b, p, tick);

        Steer s = Steer.idle();
        if (b.active()) {
            MountNavigation nav = switch (cap.category()) {
                case AQUATIC -> water;
                case FLYING -> flight;
                case RAIL -> rail;
                default -> ground;
            };
            s = nav.step(c);
            if (s.failed()) {
                MountPerformance.gaveUp++;
                b.note = s.note();
                m.setLastError(s.note());
                b.clearGoal();
                m.setVehicleState(VehicleState.SAFE_STOP);
                s = Steer.idle();
            } else {
                b.note = s.note();
            }
        }

        if (cap.category() == MountCategory.RAIL) {
            driveRail(e, s);
            updateState(m, cap, b);
            return;
        }

        Vec3d before = Steering.pos(e);
        integrate(c, cap, s, e, b, p);
        Vec3d after = Steering.pos(e);

        boolean wantsMove = b.active() && !b.arrived && !s.arrived() && (s.speed() > 0.05 || s.blocked());
        if (wantsMove && (s.blocked() || (b.speed > 0.02 && Steering.horizontal(before, after) < 0.015))) {
            b.stuckTicks += s.blocked() ? 3 : 1;
        } else {
            b.stuckTicks = Math.max(0, b.stuckTicks - 2);
        }
        if (b.stuckTicks > cfg.stuckThresholdTicks) recover(m, b, e, tick, cfg);
        updateState(m, cap, b);
    }

    private void integrate(NavContext c, MountCapability cap, Steer s, Entity e, MountBrain b, MountProfile p) {
        float yaw = e.getYaw();
        double speedTarget = 0;
        if (!Float.isNaN(s.yaw()) && s.speed() > 0.001) {
            double diff = Math.abs(net.minecraft.util.math.MathHelper.wrapDegrees(s.yaw() - yaw));
            yaw = Steering.approachAngle(yaw, s.yaw(), (float) p.turnRate());
            speedTarget = s.speed() * (diff > 100 ? 0.0 : diff > 45 ? 0.4 : 1.0);
        }
        if (p.staminaTicks() > 0) {
            if (b.stamina < 0) b.stamina = p.staminaTicks();
            if (b.exhausted) {
                speedTarget = Math.min(speedTarget, p.maxSpeed() * p.exhaustedFraction());
                if (b.stamina >= p.staminaTicks() * 0.4) b.exhausted = false;
            }
            if (b.speed > p.maxSpeed() * (p.exhaustedFraction() + 0.05)) b.stamina -= 1;
            else b.stamina = Math.min(p.staminaTicks(), b.stamina + p.staminaRegen());
            if (b.stamina <= 0) {
                b.stamina = 0;
                b.exhausted = true;
            }
        }
        double dv = speedTarget - b.speed;
        b.speed += Steering.clamp(dv, -p.decel(), p.accel());
        if (b.speed < 0.0005) b.speed = 0;

        double vy;
        if (cap.canFly()) {
            b.vy += Steering.clamp(s.vy() - b.vy, -p.accel(), p.accel());
            vy = b.vy;
        } else if (p.surface() != MountProfile.Surface.NONE) {
            double surf = Steering.surfaceY(c.world(), e.getX(), e.getY(), e.getZ(), p.surface());
            if (Double.isNaN(surf)) {
                vy = gravity(e, b, false, p);
            } else {
                double target = surf + (p.surface() == MountProfile.Surface.WATER ? -0.1 : 0.0);
                double diff = target - e.getY();
                vy = Math.abs(diff) < 0.02 ? 0 : Steering.clamp(diff * 0.5, -0.4, 0.4);
                b.vy = 0;
            }
        } else {
            vy = gravity(e, b, s.jump(), p);
        }

        boolean parked = b.speed == 0 && Math.abs(vy) < 0.001 || (b.speed == 0 && !cap.canFly() && e.isOnGround() && vy <= 0 && p.surface() == MountProfile.Surface.NONE);
        if (!parked) {
            Vec3d d = Steering.dir(yaw);
            e.move(MovementType.SELF, new Vec3d(d.x * b.speed, vy, d.z * b.speed));
        }
        e.setYaw(yaw);
        e.setPitch(0);
        if (e instanceof LivingEntity living) {
            living.setBodyYaw(yaw);
            living.setHeadYaw(yaw);
        }
        e.setVelocity(Vec3d.ZERO);
        if (cap.canFly() || p.surface() != MountProfile.Surface.NONE) e.fallDistance = 0;
    }

    private static double gravity(Entity e, MountBrain b, boolean jump, MountProfile p) {
        if (e.isOnGround()) {
            b.vy = jump ? p.jumpImpulse() : -0.08;
        } else {
            b.vy = Math.max(b.vy - 0.08, -3.9);
        }
        return b.vy;
    }

    private static void driveRail(Entity e, Steer s) {
        Vec3d v = e.getVelocity();
        if (s.arrived() || Float.isNaN(s.yaw())) {
            if (s.arrived()) e.setVelocity(0, v.y, 0);
            return;
        }
        Vec3d d = Steering.dir(s.yaw());
        e.setVelocity(d.x * s.speed(), v.y, d.z * s.speed());
    }

    private void recover(ManagedMount m, MountBrain b, Entity e, long tick, VexMountConfig cfg) {
        MountPerformance.stuckEvents++;
        b.stuckTicks = 0;
        if (tick - b.lastStuckTick > 400) b.stuckStreak = 0;
        b.lastStuckTick = tick;
        b.stuckStreak++;
        if (!cfg.mountRecovery || b.stuckStreak > 3) {
            MountPerformance.gaveUp++;
            b.note = "gave up: stuck";
            m.setLastError("stuck repeatedly, goal abandoned at " + e.getBlockPos().toShortString());
            if (cfg.debug) VexMountInitializer.LOG.info("[VexMount] Mount {} gave up (stuck).", m.id());
            b.clearGoal();
            m.setVehicleState(VehicleState.SAFE_STOP);
            return;
        }
        MountPerformance.recoveries++;
        b.recoverYaw = e.getYaw() + (random.nextBoolean() ? 1 : -1) * (100 + random.nextInt(60));
        b.recoverTicks = 25;
        b.path = null;
        b.avoidUntil = 0;
        if (cfg.debug) VexMountInitializer.LOG.info("[VexMount] Mount {} stuck, recovery {} started.", m.id(), b.stuckStreak);
    }

    private static void updateState(ManagedMount m, MountCapability cap, MountBrain b) {
        if (!b.active() && !m.occupied()) return;
        if (!b.active()) return; // the manager sets IDLE / PILOTING / PILOT_TRANSFER when there is no objective
        VehicleState st;
        if (b.recoverTicks > 0) st = VehicleState.RECOVERING;
        else if (b.arrived) st = cap.canFly() ? VehicleState.HOVERING : VehicleState.SAFE_STOP;
        else if (b.source == MountBrain.Source.DROPOFF) st = cap.canFly() ? VehicleState.SAFE_DESCENT : VehicleState.PASSENGER_DROPOFF;
        else if (b.source == MountBrain.Source.FORMATION || b.source == MountBrain.Source.COMBAT || b.source == MountBrain.Source.REMOUNT) st = VehicleState.REPOSITIONING;
        else st = cap.canFly() ? VehicleState.FLIGHT_NAVIGATION : VehicleState.TRANSPORTING;
        m.setVehicleState(st);
    }
}
