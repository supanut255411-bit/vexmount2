package dev.vexmount.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.vexmount.VexMountInitializer;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * config/vexmount.json. Every field is read by real code. Values are clamped on load and the
 * normalized file is written back so all defaults are visible and editable.
 */
public final class VexMountConfig {

    /** Applies to the horse family: horse, donkey, mule, skeleton_horse, zombie_horse. */
    public static final class HorseSettings {
        public double movementSpeed = 0.30;          // blocks/tick for a horse; donkey/mule/undead horses scale from it
        public double maxHealth = 30.0;              // applied to new horses (vanilla rolls 15-30)
        public double jumpStrength = 0.7;            // JUMP_STRENGTH attribute applied to new horses
        public double jumpImpulse = 0.50;            // vertical impulse the driver uses to hop up a block
        public double acceleration = 0.02;           // blocks/tick gained per tick
        public double deceleration = 0.04;
        public double turnRateDegPerTick = 12.0;     // turning responsiveness
        public double followDistance = 6.0;          // a mount farther than this from its dismounted rider comes to it
        public double targetApproachDistance = 4.5;  // melee: how close the mount closes in on a target
        public int mountCooldownTicks = 60;          // minimum time riding before any automatic dismount
        public int dismountCooldownTicks = 100;      // minimum time on foot before an automatic remount
        public String combatMovement = "BALANCED";   // AGGRESSIVE | BALANCED | DEFENSIVE | KITE
        public boolean requireSaddle = true;         // bots only seat themselves on saddled mounts
        public boolean allowBabies = false;
        public List<String> allowedTeams = new ArrayList<>(); // empty = every team may use horses
        public boolean staminaEnabled = false;
        public int staminaTicks = 600;               // ticks of full-speed movement before exhaustion
        public double exhaustedSpeedFraction = 0.55;
        public int staminaRegenPerTick = 2;
        public double avoidanceLookAhead = 1.0;      // multiplier on the forward obstacle probe distance
        public int avoidanceHoldTicks = 15;          // how long a chosen detour heading is kept
        public double maxJockeyDistance = 48.0;      // beyond this a dismounted rider is given up on

        void validate() {
            movementSpeed = d(movementSpeed, 0.05, 1.0);
            maxHealth = d(maxHealth, 1, 1024);
            jumpStrength = d(jumpStrength, 0.1, 2.0);
            jumpImpulse = d(jumpImpulse, 0.2, 1.2);
            acceleration = d(acceleration, 0.001, 0.5);
            deceleration = d(deceleration, 0.001, 0.5);
            turnRateDegPerTick = d(turnRateDegPerTick, 1, 90);
            followDistance = d(followDistance, 2, 64);
            targetApproachDistance = d(targetApproachDistance, 1.5, 16);
            mountCooldownTicks = i(mountCooldownTicks, 0, 6000);
            dismountCooldownTicks = i(dismountCooldownTicks, 0, 6000);
            String cm = combatMovement == null ? "BALANCED" : combatMovement.toUpperCase(Locale.ROOT);
            combatMovement = List.of("AGGRESSIVE", "BALANCED", "DEFENSIVE", "KITE").contains(cm) ? cm : "BALANCED";
            staminaTicks = i(staminaTicks, 20, 72000);
            exhaustedSpeedFraction = d(exhaustedSpeedFraction, 0.1, 1.0);
            staminaRegenPerTick = i(staminaRegenPerTick, 0, 40);
            avoidanceLookAhead = d(avoidanceLookAhead, 0.3, 4.0);
            avoidanceHoldTicks = i(avoidanceHoldTicks, 3, 200);
            maxJockeyDistance = d(maxJockeyDistance, 8, 512);
            if (allowedTeams == null) allowedTeams = new ArrayList<>();
        }
    }

    /** Rules shared by every jockey (a bot on a mount). */
    public static final class JockeySettings {
        public String dismountMode = "TACTICAL";     // NEVER | TACTICAL | ALWAYS_IN_RANGE (old behaviour)
        public int potionSettleTicks = 12;           // wait this long after the bot stops crouching/using an item
        public int potionBackoffTicksPerRepeat = 10; // extra wait per repeated dismount
        public int maxPotionDismountsPerWindow = 6;  // within 600 ticks, then the bot is left on foot
        public int reservationTimeoutTicks = 1200;   // how long a seat is held for a temporarily dismounted rider
        public int tacticalDismountWindowTicks = 1200;
        public int maxTacticalDismountsPerWindow = 2;
        public int unreachableTicksBeforeDismount = 60;
        public double mountCriticalHealthFraction = 0.2;

        void validate() {
            String dm = dismountMode == null ? "TACTICAL" : dismountMode.toUpperCase(Locale.ROOT);
            dismountMode = List.of("NEVER", "TACTICAL", "ALWAYS_IN_RANGE").contains(dm) ? dm : "TACTICAL";
            potionSettleTicks = i(potionSettleTicks, 0, 200);
            potionBackoffTicksPerRepeat = i(potionBackoffTicksPerRepeat, 0, 200);
            maxPotionDismountsPerWindow = i(maxPotionDismountsPerWindow, 1, 100);
            reservationTimeoutTicks = i(reservationTimeoutTicks, 60, 72000);
            tacticalDismountWindowTicks = i(tacticalDismountWindowTicks, 100, 72000);
            maxTacticalDismountsPerWindow = i(maxTacticalDismountsPerWindow, 1, 50);
            unreachableTicksBeforeDismount = i(unreachableTicksBeforeDismount, 10, 1200);
            mountCriticalHealthFraction = d(mountCriticalHealthFraction, 0.0, 0.9);
        }
    }

    public HorseSettings horse = new HorseSettings();
    public JockeySettings jockey = new JockeySettings();

    public int maxManagedMounts = 1000;
    public int spawnBatchSize = 5;            // mounts created per spawn step
    public int spawnDelayTicks = 2;           // ticks between spawn steps
    public int defaultMobMassSpawnAmount = 10;
    public int happyGhastDefaultCapacity = 4; // initial default; /happy_ghast capacity <n> overrides per world
    public int aiUpdateInterval = 10;         // ticks between per-bot riding decisions (staggered)
    public int navUpdateInterval = 20;        // minimum ticks between path recalculations for one mount
    public int maxPathsPerTick = 4;           // global cap on path calculations per tick
    public int stuckThresholdTicks = 60;      // ticks of no progress before recovery starts
    public boolean mountRecovery = true;
    public boolean autoDismount = true;       // master switch; false = bots never dismount on their own
    public boolean autoRemount = true;
    public double defaultFormationSpacing = 6.0;
    public boolean persistCustomization = true;
    public boolean debug = false;

    private static VexMountConfig current = new VexMountConfig();

    public static VexMountConfig get() { return current; }

    public static void load() {
        Path file = FabricLoader.getInstance().getConfigDir().resolve("vexmount.json");
        Gson gson = new GsonBuilder().setPrettyPrinting().create();
        VexMountConfig cfg = new VexMountConfig();
        try {
            if (Files.exists(file)) {
                VexMountConfig read = gson.fromJson(Files.readString(file, StandardCharsets.UTF_8), VexMountConfig.class);
                if (read != null) cfg = read;
            }
        } catch (IOException | RuntimeException e) {
            VexMountInitializer.LOG.error("[VexMount] Could not read {}: {}. Using defaults.", file, e.toString());
        }
        cfg.validate();
        current = cfg;
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, gson.toJson(cfg), StandardCharsets.UTF_8);
        } catch (IOException e) {
            VexMountInitializer.LOG.warn("[VexMount] Could not write {}: {}", file, e.toString());
        }
    }

    private void validate() {
        if (horse == null) horse = new HorseSettings();
        if (jockey == null) jockey = new JockeySettings();
        horse.validate();
        jockey.validate();
        maxManagedMounts = i(maxManagedMounts, 1, 20000);
        spawnBatchSize = i(spawnBatchSize, 1, 100);
        spawnDelayTicks = i(spawnDelayTicks, 1, 200);
        defaultMobMassSpawnAmount = i(defaultMobMassSpawnAmount, 1, 2000);
        happyGhastDefaultCapacity = i(happyGhastDefaultCapacity, 1, 4);
        aiUpdateInterval = i(aiUpdateInterval, 2, 100);
        navUpdateInterval = i(navUpdateInterval, 5, 400);
        maxPathsPerTick = i(maxPathsPerTick, 1, 64);
        stuckThresholdTicks = i(stuckThresholdTicks, 20, 600);
        defaultFormationSpacing = d(defaultFormationSpacing, 2.0, 64.0);
    }

    static int i(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }
    static double d(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }
}
