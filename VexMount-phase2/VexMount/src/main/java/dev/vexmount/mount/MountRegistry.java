package dev.vexmount.mount;

import dev.vexmount.VexMountInitializer;
import dev.vexmount.config.VexMountConfig;
import net.minecraft.entity.Entity;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Mount types VexMount manages. Entries are checked against the live entity-type registry, so a type
 * that does not exist in this Minecraft build is skipped (and logged) instead of assumed. Types that
 * cannot be verified (nautilus variants, camel husk, llamas, modded mounts) are intentionally absent.
 */
public final class MountRegistry {
    private static final Map<String, MountCapability> BY_NAME = new LinkedHashMap<>();
    private static final Map<Identifier, MountCapability> BY_ID = new HashMap<>();

    private MountRegistry() {}

    public static void init() {
        BY_NAME.clear();
        BY_ID.clear();

        MountProfile.Surface none = MountProfile.Surface.NONE;
        VexMountConfig.HorseSettings h = VexMountConfig.get().horse;
        // Ground. The horse family is tuned from config; other types use fixed defaults.
        add("horse", MountCategory.GROUND, 1, false, false, true, true, false, horseProfile(h, 1.0));
        add("donkey", MountCategory.GROUND, 1, false, false, true, true, false, horseProfile(h, 0.73));
        add("mule", MountCategory.GROUND, 1, false, false, true, true, false, horseProfile(h, 0.73));
        add("skeleton_horse", MountCategory.GROUND, 1, false, false, true, true, false, horseProfile(h, 0.93));
        add("zombie_horse", MountCategory.GROUND, 1, false, false, true, true, false, horseProfile(h, 0.93));
        add("camel", MountCategory.GROUND, 2, false, false, true, true, false,
                MountProfile.of(0.18, 0.015, 0.03, 8, 3.5, none, true, 0));
        add("pig", MountCategory.GROUND, 1, false, false, true, true, false, MountProfile.ground(0.16, 14));
        add("strider", MountCategory.GROUND, 1, false, false, true, true, false,
                MountProfile.of(0.17, 0.015, 0.03, 10, 3.0, MountProfile.Surface.LAVA, false, 0));

        // Aquatic: boats carry 2, chest boats/rafts carry 1
        MountProfile boat = MountProfile.of(0.22, 0.01, 0.02, 5, 4.0, MountProfile.Surface.WATER, false, 0);
        for (String wood : List.of("oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove", "cherry", "pale_oak")) {
            add(wood + "_boat", MountCategory.AQUATIC, 2, false, true, false, false, false, boat);
            add(wood + "_chest_boat", MountCategory.AQUATIC, 1, false, true, false, false, false, boat);
        }
        add("bamboo_raft", MountCategory.AQUATIC, 2, false, true, false, false, false, boat);
        add("bamboo_chest_raft", MountCategory.AQUATIC, 1, false, true, false, false, false, boat);

        // Flying
        add("happy_ghast", MountCategory.FLYING, 4, true, false, false, false, true,
                MountProfile.of(0.38, 0.012, 0.02, 6, 6.0, none, false, 8));

        // Rail
        add("minecart", MountCategory.RAIL, 1, false, false, false, false, false,
                MountProfile.of(0.40, 0.05, 0.10, 90, 2.0, none, false, 0));

        VexMountInitializer.LOG.info("[VexMount] Registered {} mount types.", BY_NAME.size());
    }


    public static boolean isHorseFamily(String shortName) {
        return switch (shortName) {
            case "horse", "donkey", "mule", "skeleton_horse", "zombie_horse" -> true;
            default -> false;
        };
    }

    private static MountProfile horseProfile(VexMountConfig.HorseSettings h, double scale) {
        return new MountProfile(h.movementSpeed * scale, h.acceleration, h.deceleration, h.turnRateDegPerTick,
                Math.max(2.5, h.targetApproachDistance * 0.7), MountProfile.Surface.NONE, true, 0,
                h.jumpImpulse, h.avoidanceLookAhead, h.avoidanceHoldTicks,
                h.staminaEnabled ? h.staminaTicks : 0, h.exhaustedSpeedFraction, h.staminaRegenPerTick);
    }

    private static void add(String shortName, MountCategory cat, int capacity, boolean fly, boolean swim,
                            boolean land, boolean saddle, boolean harness, MountProfile profile) {
        Identifier id = Identifier.of("minecraft", shortName);
        if (!Registries.ENTITY_TYPE.containsId(id)) {
            VexMountInitializer.LOG.warn("[VexMount] Entity type {} does not exist in this build; skipped.", id);
            return;
        }
        MountCapability cap = new MountCapability(id, shortName, cat, capacity, fly, swim, land, saddle, harness, profile);
        BY_NAME.put(shortName, cap);
        BY_ID.put(id, cap);
    }

    public static MountCapability byShortName(String name) {
        if (name == null) return null;
        String n = name.toLowerCase();
        if (n.startsWith("minecraft:")) n = n.substring("minecraft:".length());
        return BY_NAME.get(n);
    }

    public static MountCapability byEntityId(Identifier id) { return BY_ID.get(id); }

    public static MountCapability byEntity(Entity entity) {
        return BY_ID.get(Registries.ENTITY_TYPE.getId(entity.getType()));
    }

    public static Collection<MountCapability> all() { return BY_NAME.values(); }

    public static List<String> shortNames() { return new ArrayList<>(BY_NAME.keySet()); }
}
