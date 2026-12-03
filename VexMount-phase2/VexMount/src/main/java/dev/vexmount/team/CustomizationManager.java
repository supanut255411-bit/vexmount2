package dev.vexmount.team;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.vexmount.VexMountInitializer;
import dev.vexmount.config.VexMountConfig;
import dev.vexmount.mount.ManagedMount;
import dev.vexmount.mount.MountCapability;
import dev.vexmount.mount.MountManager;
import dev.vexmount.mount.PassengerManager.Result;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.DyedColorComponent;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.passive.HorseEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Identifier;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Mount-specific customization. Every choice is validated against the mount's real type: horses take
 * armor, coat colors, markings and leather dye; Happy Ghasts take harness colors; everything else is
 * refused with a reason. Server-side only: cosmetic attachments for mounts without an armor slot would
 * need a client-side renderer and are not offered.
 */
public final class CustomizationManager {
    public static final Map<String, Integer> DYES = new LinkedHashMap<>();
    public static final List<String> COATS = List.of("white", "creamy", "chestnut", "brown", "black", "gray", "darkbrown");
    public static final List<String> MARKINGS = List.of("none", "white", "whitefield", "whitedots", "blackdots");
    private static final Map<String, String> ARMORS = new LinkedHashMap<>();
    private final Random random = new Random();

    static {
        DYES.put("white", 0xF9FFFE);
        DYES.put("orange", 0xF9801D);
        DYES.put("magenta", 0xC74EBD);
        DYES.put("light_blue", 0x3AB3DA);
        DYES.put("yellow", 0xFED83D);
        DYES.put("lime", 0x80C71F);
        DYES.put("pink", 0xF38BAA);
        DYES.put("gray", 0x474F52);
        DYES.put("light_gray", 0x9D9D97);
        DYES.put("cyan", 0x169C9C);
        DYES.put("purple", 0x8932B8);
        DYES.put("blue", 0x3C44AA);
        DYES.put("brown", 0x835432);
        DYES.put("green", 0x5E7C16);
        DYES.put("red", 0xB02E26);
        DYES.put("black", 0x1D1D21);
        ARMORS.put("leather", "leather_horse_armor");
        ARMORS.put("iron", "iron_horse_armor");
        ARMORS.put("gold", "golden_horse_armor");
        ARMORS.put("diamond", "diamond_horse_armor");
        ARMORS.put("copper", "copper_horse_armor"); // only offered when this Minecraft build has it
    }

    private final MountManager mgr;

    public CustomizationManager(MountManager mgr) {
        this.mgr = mgr;
    }

    private static Result ok(String m) { return new Result(true, m); }
    private static Result no(String m) { return new Result(false, m); }

    private Entity live(MinecraftServer server, ManagedMount m) {
        return mgr.liveEntity(server, m);
    }

    private List<String> armorNames() {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, String> e : ARMORS.entrySet()) {
            if (Registries.ITEM.containsId(Identifier.of("minecraft", e.getValue()))) out.add(e.getKey());
        }
        out.add("golden"); // alias accepted
        return out;
    }

    // ---------------------------------------------------------------- armor

    public Result armor(MinecraftServer server, ManagedMount m, String name) {
        Entity e = live(server, m);
        if (e == null) return no("Mount " + m.id() + " is not loaded.");
        if (!(e instanceof HorseEntity horse)) {
            return no(m.typeId().getPath() + " has no armor slot, so it cannot wear armor. Only horses can.");
        }
        String key = name.toLowerCase();
        if (key.equals("none") || key.equals("clear")) return clearArmor(server, m);
        if (key.equals("golden")) key = "gold";
        String itemName = ARMORS.get(key);
        Identifier id = itemName == null ? null : Identifier.of("minecraft", itemName);
        if (id == null || !Registries.ITEM.containsId(id)) {
            return no("Unknown armor '" + name + "'. Valid: " + String.join(", ", armorNames()) + ", none.");
        }
        ItemStack stack = new ItemStack(Registries.ITEM.get(id));
        if (key.equals("leather") && m.appearance().leatherDye != null) dye(stack, m.appearance().leatherDye);
        horse.equipStack(EquipmentSlot.BODY, stack);
        m.appearance().armor = key;
        mgr.markDirty();
        return ok("Mount " + m.id() + " now wears " + key + " horse armor.");
    }

    public Result clearArmor(MinecraftServer server, ManagedMount m) {
        Entity e = live(server, m);
        if (e == null) return no("Mount " + m.id() + " is not loaded.");
        if (!(e instanceof HorseEntity horse)) return no(m.typeId().getPath() + " has no armor slot.");
        horse.equipStack(EquipmentSlot.BODY, ItemStack.EMPTY);
        m.appearance().armor = null;
        mgr.markDirty();
        return ok("Removed the armor from mount " + m.id() + ".");
    }

    private static void dye(ItemStack stack, String dyeName) {
        Integer rgb = DYES.get(dyeName);
        if (rgb != null) stack.set(DataComponentTypes.DYED_COLOR, new DyedColorComponent(rgb));
    }

    // ---------------------------------------------------------------- color / variant

    public Result color(MinecraftServer server, ManagedMount m, String color) {
        Entity e = live(server, m);
        if (e == null) return no("Mount " + m.id() + " is not loaded.");
        String c = color.toLowerCase();
        if (e instanceof HorseEntity) {
            if (!COATS.contains(c)) return no("Unknown horse coat '" + color + "'. Valid: " + String.join(", ", COATS) + ".");
            m.appearance().coat = c;
            return applyHorseVariant(server, m, e);
        }
        if (m.isHappyGhast()) return harness(server, m, c);
        return no(m.typeId().getPath() + " has no color options in vanilla Minecraft, so nothing was changed.");
    }

    public Result variant(MinecraftServer server, ManagedMount m, String variant) {
        Entity e = live(server, m);
        if (e == null) return no("Mount " + m.id() + " is not loaded.");
        if (!(e instanceof HorseEntity horse)) {
            return no(m.typeId().getPath() + " has no variants VexMount can change. (Boats keep the wood of their entity type; use replace.)");
        }
        String v = variant.toLowerCase();
        if (v.startsWith("leather_")) {
            String dyeName = v.substring("leather_".length());
            if (!DYES.containsKey(dyeName)) return no("Unknown dye '" + dyeName + "'. Valid: " + String.join(", ", DYES.keySet()) + ".");
            m.appearance().leatherDye = dyeName;
            ItemStack worn = horse.getEquippedStack(EquipmentSlot.BODY);
            mgr.markDirty();
            if ("leather".equals(m.appearance().armor) && !worn.isEmpty()) {
                dye(worn, dyeName);
                horse.equipStack(EquipmentSlot.BODY, worn);
                return ok("Leather armor on mount " + m.id() + " dyed " + dyeName + ".");
            }
            return ok("Leather dye " + dyeName + " saved; it applies when leather armor is worn (use: armor <bot> leather).");
        }
        if (!MARKINGS.contains(v)) {
            return no("Unknown variant '" + variant + "'. Markings: " + String.join(", ", MARKINGS) + "; or leather_<dye>.");
        }
        m.appearance().marking = v;
        return applyHorseVariant(server, m, e);
    }

    /** Horse coat+marking are written through vanilla's own /data command so they work across versions. */
    private Result applyHorseVariant(MinecraftServer server, ManagedMount m, Entity e) {
        int coat = Math.max(0, COATS.indexOf(m.appearance().coat == null ? "white" : m.appearance().coat));
        int mark = Math.max(0, MARKINGS.indexOf(m.appearance().marking == null ? "none" : m.appearance().marking));
        int value = coat | (mark << 8);
        String cmd = "data merge entity " + e.getUuidAsString() + " {Variant:" + value + "}";
        try {
            server.getCommandManager().getDispatcher().execute(cmd, server.getCommandSource().withSilent());
            mgr.markDirty();
            return ok("Mount " + m.id() + " is now " + COATS.get(coat) + " with " + MARKINGS.get(mark) + " markings.");
        } catch (CommandSyntaxException ex) {
            VexMountInitializer.LOG.warn("[VexMount] Horse variant command failed: {}", ex.getMessage());
            return no("Minecraft rejected the horse variant change (" + ex.getMessage() + ").");
        }
    }

    // ---------------------------------------------------------------- happy ghast harness

    public Result harness(MinecraftServer server, ManagedMount m, String color) {
        if (!m.isHappyGhast()) return no("Mount " + m.id() + " is a " + m.typeId().getPath() + ", not a happy_ghast.");
        Entity e = live(server, m);
        if (e == null) return no("Mount " + m.id() + " is not loaded.");
        String c = color.toLowerCase();
        if (!DYES.containsKey(c)) return no("Unknown harness color '" + color + "'. Valid: " + String.join(", ", DYES.keySet()) + ".");
        Identifier id = Identifier.of("minecraft", c + "_harness");
        if (!Registries.ITEM.containsId(id)) return no("This Minecraft build has no " + id + " item.");
        if (!(e instanceof LivingEntity living)) return no("Mount " + m.id() + " cannot wear a harness.");
        living.equipStack(EquipmentSlot.BODY, new ItemStack(Registries.ITEM.get(id)));
        m.appearance().harness = c;
        mgr.markDirty();
        return ok("Mount " + m.id() + " now wears the " + c + " harness.");
    }

    public Result harnessClear(MinecraftServer server, ManagedMount m) {
        if (!m.isHappyGhast()) return no("Mount " + m.id() + " is not a happy_ghast.");
        if (m.occupied()) {
            return no("Mount " + m.id() + " has riders. Taking the harness off would dismount them; remove them first.");
        }
        Entity e = live(server, m);
        if (!(e instanceof LivingEntity living)) return no("Mount " + m.id() + " is not loaded.");
        living.equipStack(EquipmentSlot.BODY, ItemStack.EMPTY);
        m.appearance().harness = null;
        mgr.markDirty();
        return ok("Removed the harness from mount " + m.id() + " (it cannot be ridden until it has one).");
    }

    // ---------------------------------------------------------------- views

    public List<String> options(ManagedMount m) {
        List<String> out = new ArrayList<>();
        out.add("Options for mount " + m.id() + " (" + m.typeId().getPath() + "):");
        if (m.typeId().getPath().equals("horse")) {
            out.add("armor: " + String.join(", ", armorNames()) + ", none");
            out.add("color (coat): " + String.join(", ", COATS));
            out.add("variant (markings): " + String.join(", ", MARKINGS) + "; or leather_<dye>");
            out.add("dyes: " + String.join(", ", DYES.keySet()));
        } else if (m.isHappyGhast()) {
            out.add("color / harness: " + String.join(", ", DYES.keySet()));
        } else {
            out.add("No customization is available for this mount type in vanilla Minecraft.");
        }
        return out;
    }

    public List<String> appearanceLines(MinecraftServer server, ManagedMount m) {
        List<String> out = new ArrayList<>();
        var a = m.appearance();
        out.add("Appearance of mount " + m.id() + " (" + m.typeId().getPath() + "):");
        out.add("armor=" + nz(a.armor) + ", coat=" + nz(a.coat) + ", marking=" + nz(a.marking)
                + ", leather dye=" + nz(a.leatherDye) + ", harness=" + nz(a.harness));
        return out;
    }

    public List<String> equipmentLines(MinecraftServer server, ManagedMount m) {
        List<String> out = new ArrayList<>();
        Entity e = live(server, m);
        out.add("Equipment of mount " + m.id() + " (" + m.typeId().getPath() + "):");
        if (!(e instanceof LivingEntity lv)) {
            out.add("not loaded, or not a living mount");
            return out;
        }
        out.add("saddle: " + itemName(lv.getEquippedStack(EquipmentSlot.SADDLE)));
        out.add("body: " + itemName(lv.getEquippedStack(EquipmentSlot.BODY)));
        out.add("health: " + (int) lv.getHealth() + "/" + (int) lv.getMaxHealth());
        return out;
    }

    private static String itemName(ItemStack s) {
        return s.isEmpty() ? "none" : Registries.ITEM.getId(s.getItem()).toString();
    }

    private static String nz(String s) { return s == null ? "default" : s; }

    // ---------------------------------------------------------------- randomize / restore

    public Result randomize(MinecraftServer server, ManagedMount m) {
        Entity e = live(server, m);
        if (e == null) return no("Mount " + m.id() + " is not loaded.");
        if (e instanceof HorseEntity) {
            List<String> armors = armorNames();
            armors.remove("golden");
            armors.add("none");
            m.appearance().coat = COATS.get(random.nextInt(COATS.size()));
            m.appearance().marking = MARKINGS.get(random.nextInt(MARKINGS.size()));
            m.appearance().leatherDye = new ArrayList<>(DYES.keySet()).get(random.nextInt(DYES.size()));
            Result r = applyHorseVariant(server, m, e);
            armor(server, m, armors.get(random.nextInt(armors.size())));
            return r;
        }
        if (m.isHappyGhast()) {
            return harness(server, m, new ArrayList<>(DYES.keySet()).get(random.nextInt(DYES.size())));
        }
        return no(m.typeId().getPath() + " has nothing to randomize.");
    }

    /** Re-applies saved choices once after a reload, only where the mount is compatible. */
    public void restore(MinecraftServer server, ManagedMount m, Entity e) {
        if (m.appearanceChecked()) return;
        m.setAppearanceChecked(true);
        if (!VexMountConfig.get().persistCustomization || m.appearance().isEmpty()) return;
        var a = m.appearance();
        if (e instanceof HorseEntity horse) {
            if (a.armor != null && horse.getEquippedStack(EquipmentSlot.BODY).isEmpty()) armor(server, m, a.armor);
            if (a.coat != null || a.marking != null) applyHorseVariant(server, m, e);
        } else if (m.isHappyGhast() && a.harness != null && e instanceof LivingEntity lv && lv.getEquippedStack(EquipmentSlot.BODY).isEmpty()) {
            harness(server, m, a.harness);
        }
    }
}
