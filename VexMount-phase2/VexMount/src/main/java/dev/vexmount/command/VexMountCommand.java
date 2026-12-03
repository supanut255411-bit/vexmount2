package dev.vexmount.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.tree.CommandNode;
import dev.vexmount.VexMountInitializer;
import dev.vexmount.ai.MountBrain;
import dev.vexmount.ai.RidingAI;
import dev.vexmount.config.VexMountConfig;
import dev.vexmount.integration.VexBotIntegration;
import dev.vexmount.mount.ManagedMount;
import dev.vexmount.mount.MountCapability;
import dev.vexmount.mount.MountManager;
import dev.vexmount.mount.MountProtection;
import dev.vexmount.mount.MountRegistry;
import dev.vexmount.mount.MountSpawner;
import dev.vexmount.mount.PassengerManager;
import dev.vexmount.mount.PassengerManager.Result;
import dev.vexmount.mount.RidingState;
import dev.vexmount.mount.SeatReservation;
import dev.vexmount.mount.VehicleState;
import dev.vexmount.perf.MountPerformance;
import dev.vexmount.team.CustomizationManager;
import dev.vexmount.team.FormationManager;
import dev.vexmount.util.Compat;
import net.minecraft.command.CommandSource;
import net.minecraft.command.argument.Vec3ArgumentType;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.registry.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;

import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

/**
 * Builds the {@code vexmount} subtree and grafts it onto VexBot's existing {@code vexbot} node. There is
 * no root literal of our own: if the {@code vexbot} node does not exist, nothing is registered. Access
 * control is inherited from VexBot's root node (Brigadier checks a parent's requirement before descending).
 */
public final class VexMountCommand {
    private static final int HELP_PAGE_SIZE = 8;

    private static final SuggestionProvider<ServerCommandSource> MOUNT_IDS = (ctx, b) -> {
        List<String> ids = new ArrayList<>();
        for (ManagedMount m : VexMountInitializer.manager().all()) ids.add(m.id());
        return CommandSource.suggestMatching(ids, b);
    };
    private static final SuggestionProvider<ServerCommandSource> BOTS =
            (ctx, b) -> CommandSource.suggestMatching(VexBotIntegration.listBots(), b);
    private static final SuggestionProvider<ServerCommandSource> MOBS =
            (ctx, b) -> CommandSource.suggestMatching(MountRegistry.shortNames(), b);
    private static final SuggestionProvider<ServerCommandSource> TEAMS =
            (ctx, b) -> CommandSource.suggestMatching(VexBotIntegration.teamNames(), b);
    private static final SuggestionProvider<ServerCommandSource> FORMATIONS =
            (ctx, b) -> CommandSource.suggestMatching(FormationManager.typeNames(), b);
    private static final SuggestionProvider<ServerCommandSource> ARMORS =
            (ctx, b) -> CommandSource.suggestMatching(List.of("leather", "iron", "gold", "diamond", "copper", "none"), b);
    private static final SuggestionProvider<ServerCommandSource> COLORS = (ctx, b) -> {
        List<String> all = new ArrayList<>(CustomizationManager.COATS);
        for (String d : CustomizationManager.DYES.keySet()) if (!all.contains(d)) all.add(d);
        return CommandSource.suggestMatching(all, b);
    };
    private static final SuggestionProvider<ServerCommandSource> DYES =
            (ctx, b) -> CommandSource.suggestMatching(CustomizationManager.DYES.keySet(), b);
    private static final SuggestionProvider<ServerCommandSource> VARIANTS = (ctx, b) -> {
        List<String> all = new ArrayList<>(CustomizationManager.MARKINGS);
        for (String d : CustomizationManager.DYES.keySet()) all.add("leather_" + d);
        return CommandSource.suggestMatching(all, b);
    };

    /** Every command, so help is complete. */
    private static final List<String[]> HELP = List.of(
            h("help [page]", "Show this list."),
            h("status", "Integration status, totals, jobs, measured cost."),
            h("list", "All managed mounts."),
            h("inspect <bot>", "Riding state of one bot."),
            h("inspect mount <mount-id>", "Details of one mount."),
            h("spawn <bot> <mob> [kit]", "Spawn a NEW bot already riding a new mob."),
            h("spawn team <team> <mob> [kit]", "Spawn one new bot into a team, riding a mob."),
            h("spawn random <team> [kit]", "Spawn one new bot into a team on a random fitting mount."),
            h("mob massspawn <mob> [amount]", "Spawn many unmanned rideable mobs here."),
            h("massspawn <bots> <mob> <kit>", "Spawn bots, each batch riding mobs, here."),
            h("team <team> massspawn <bots> <mob> <kit>", "Same, into a team."),
            h("team massspawn <team> <amount> <kit> <x> <y> <z> <mob>", "Team mass spawn at a position."),
            h("team <team> ride <rideable>", "Put every unmounted team member on a new <rideable>."),
            h("team mount <team> <mob>", "Same as team <team> ride."),
            h("team dismount <team>", "Dismount the team (flyers land first)."),
            h("team regroup <team>", "Mounts gather around you in the team's formation."),
            h("team stop <team>", "Halt the team's mounts."),
            h("team formation <team> <formation>", "Set the team formation."),
            h("team status <team>", "Team totals, mounts, objective, formation."),
            h("team inspect <team>", "Every member's mount and riding state."),
            h("mount <bot> <mob>", "Give an EXISTING bot a new mount."),
            h("assign <bot> <mob>", "Seat an existing bot on the nearest free <mob>."),
            h("assign team <team> <mob>", "Same for the whole team."),
            h("replace <bot> <mob>", "Swap a bot's mount for a new <mob>."),
            h("respawn <bot>", "Replace a bot's mount with a fresh one of the same type."),
            h("dismount <bot>", "Take a bot off its mount."),
            h("dismount team <team>", "Same as team dismount."),
            h("despawn <mount-id>", "Remove a mount (passengers dismounted)."),
            h("goto <mount-id> <x> <y> <z>", "Send one mount somewhere."),
            h("goto team <team> <x> <y> <z>", "Send a whole team (formation applies)."),
            h("capacity <mount-id> <1-4>", "Set a mount's capacity."),
            h("capacity status <mount-id>", "Capacity and occupancy."),
            h("passenger list <mount-id>", "Passengers in seat order."),
            h("passenger add <mount-id> <bot>", "Seat a nearby bot."),
            h("passenger remove <mount-id> <bot>", "Dismount one passenger."),
            h("passenger clear <mount-id>", "Dismount everyone."),
            h("passenger seat <mount-id> <bot> <seat>", "Move a passenger to another seat."),
            h("happy_ghast capacity <1-4>", "Default capacity for new Happy Ghasts."),
            h("happy_ghast capacity status", "Default plus each Happy Ghast."),
            h("happy_ghast capacity <mount-id> <1-4>", "Capacity of one Happy Ghast."),
            h("happy_ghast pilot auto", "Re-check every Happy Ghast's pilot now."),
            h("happy_ghast pilot <mount-id> <bot>", "Make a passenger the pilot."),
            h("happy_ghast pilot status <mount-id>", "Current pilot and state."),
            h("happy_ghast pilot replace <mount-id> <bot>", "Bring a bot aboard and make it pilot."),
            h("happy_ghast harness <mount-id> <color>", "Change the harness color."),
            h("happy_ghast harness status <mount-id>", "Harness color and item."),
            h("happy_ghast harness clear <mount-id>", "Remove the harness (needs no riders)."),
            h("happy_ghast harness team <team> <color>", "Harness color for a team's Happy Ghasts."),
            h("formation list", "Formation types."),
            h("formation set <team> <formation>", "Set a team's formation."),
            h("formation spacing <team> <distance>", "Spacing between mounts."),
            h("formation rotate <team>", "Rotate the formation 90 degrees."),
            h("formation reset <team>", "Back to defaults."),
            h("formation status <team>", "Formation, spacing, rotation, objective."),
            h("armor <bot> <armor>", "Horse armor for the bot's mount."),
            h("armor team <team> <armor>", "Armor for a team's horses."),
            h("armor clear <bot>", "Remove armor."),
            h("color <bot> <color>", "Horse coat or Happy Ghast harness color."),
            h("color team <team> <color>", "Color for a team's mounts."),
            h("variant <bot> <variant>", "Horse marking, or leather_<dye>."),
            h("customize <bot>", "What can be customized on the bot's mount."),
            h("appearance <bot>", "Saved appearance."),
            h("equipment <bot>", "Real equipment on the mount."),
            h("randomize <bot>", "Random valid look."),
            h("randomize team <team>", "Random looks for a team."),
            h("ai status", "Riding states, reservations, auto dismount/remount counts."),
            h("navigation status", "Goals, paths, stuck recoveries."),
            h("performance status", "TPS, MSPT, memory, VexMount cost."),
            h("performance profile", "Per-section timing (then resets)."),
            h("debug <bot>", "Everything about one bot's riding."),
            h("debug mount <mount-id>", "Everything about one mount.")
    );

    private static String[] h(String a, String b) { return new String[]{a, b}; }

    private VexMountCommand() {}

    // ================================================================ registration

    public static void attach(CommandDispatcher<ServerCommandSource> dispatcher) {
        CommandNode<ServerCommandSource> vexbot = dispatcher.getRoot().getChild("vexbot");
        if (vexbot == null) {
            VexMountInitializer.LOG.error("[VexMount] No /vexbot command exists, so /vexbot vexmount was not registered. Is VexBot installed and loaded?");
            return;
        }
        if (vexbot.getChild("vexmount") != null) return;
        vexbot.addChild(build().build());
    }

    public static void verifyAttached(MinecraftServer server) {
        CommandNode<ServerCommandSource> vexbot = server.getCommandManager().getDispatcher().getRoot().getChild("vexbot");
        if (vexbot == null || vexbot.getChild("vexmount") == null) {
            VexMountInitializer.LOG.error("[VexMount] /vexbot vexmount is NOT available (VexBot's /vexbot node was "
                    + (vexbot == null ? "missing" : "found but the attach failed") + ").");
        } else {
            VexMountInitializer.LOG.info("[VexMount] /vexbot vexmount is registered.");
        }
    }

    private static RequiredArgumentBuilder<ServerCommandSource, String> mountArg() {
        return argument("mount-id", StringArgumentType.word()).suggests(MOUNT_IDS);
    }

    private static RequiredArgumentBuilder<ServerCommandSource, String> botArg() {
        return argument("bot", StringArgumentType.word()).suggests(BOTS);
    }

    private static RequiredArgumentBuilder<ServerCommandSource, String> teamArg() {
        return argument("team", StringArgumentType.word()).suggests(TEAMS);
    }

    private static RequiredArgumentBuilder<ServerCommandSource, String> mobArg() {
        return argument("mob", StringArgumentType.word()).suggests(MOBS);
    }

    private static LiteralArgumentBuilder<ServerCommandSource> build() {
        return literal("vexmount")
                .executes(c -> help(c.getSource(), 1))
                .then(literal("help")
                        .executes(c -> help(c.getSource(), 1))
                        .then(argument("page", IntegerArgumentType.integer(1))
                                .executes(c -> help(c.getSource(), IntegerArgumentType.getInteger(c, "page")))))
                .then(literal("status").executes(c -> status(c.getSource())))
                .then(literal("list").executes(c -> list(c.getSource())))
                .then(literal("inspect")
                        .then(literal("mount").then(mountArg().executes(c -> inspectMount(c.getSource(), mountId(c)))))
                        .then(botArg().executes(c -> inspectBot(c.getSource(), botName(c)))))
                // ---- spawning: NEW bots riding NEW mobs
                .then(literal("spawn")
                        .then(literal("team").then(teamArg().then(mobArg()
                                .executes(c -> spawnTeam(c.getSource(), arg(c, "team"), arg(c, "mob"), null))
                                .then(argument("kit", StringArgumentType.word())
                                        .executes(c -> spawnTeam(c.getSource(), arg(c, "team"), arg(c, "mob"), arg(c, "kit")))))))
                        .then(literal("random").then(teamArg()
                                .executes(c -> spawnTeam(c.getSource(), arg(c, "team"), null, null))
                                .then(argument("kit", StringArgumentType.word())
                                        .executes(c -> spawnTeam(c.getSource(), arg(c, "team"), null, arg(c, "kit"))))))
                        .then(botArg().then(mobArg()
                                .executes(c -> spawnBot(c.getSource(), botName(c), arg(c, "mob"), null))
                                .then(argument("kit", StringArgumentType.word())
                                        .executes(c -> spawnBot(c.getSource(), botName(c), arg(c, "mob"), arg(c, "kit")))))))
                .then(literal("mob").then(literal("massspawn").then(mobArg()
                        .executes(c -> mobMassSpawn(c.getSource(), arg(c, "mob"), VexMountConfig.get().defaultMobMassSpawnAmount))
                        .then(argument("amount", IntegerArgumentType.integer(1, 5000))
                                .executes(c -> mobMassSpawn(c.getSource(), arg(c, "mob"), IntegerArgumentType.getInteger(c, "amount")))))))
                .then(literal("massspawn").then(argument("bots", IntegerArgumentType.integer(1, 5000)).then(mobArg()
                        .then(argument("kit", StringArgumentType.word())
                                .executes(c -> massSpawn(c.getSource(), null, IntegerArgumentType.getInteger(c, "bots"), arg(c, "mob"), arg(c, "kit"), null))))))
                // ---- existing bots
                .then(literal("mount").then(botArg().then(mobArg().executes(c -> giveMount(c.getSource(), botName(c), arg(c, "mob"))))))
                .then(literal("assign")
                        .then(literal("team").then(teamArg().then(mobArg().executes(c -> assignTeam(c.getSource(), arg(c, "team"), arg(c, "mob"))))))
                        .then(botArg().then(mobArg().executes(c -> assignBot(c.getSource(), botName(c), arg(c, "mob"))))))
                .then(literal("replace").then(botArg().then(mobArg().executes(c -> replace(c.getSource(), botName(c), arg(c, "mob"))))))
                .then(literal("respawn").then(botArg().executes(c -> respawn(c.getSource(), botName(c)))))
                .then(literal("dismount")
                        .then(literal("team").then(teamArg().executes(c -> dismountTeam(c.getSource(), arg(c, "team")))))
                        .then(botArg().executes(c -> dismount(c.getSource(), botName(c)))))
                .then(literal("despawn").then(mountArg().executes(c -> despawn(c.getSource(), mountId(c)))))
                .then(literal("goto")
                        .then(literal("team").then(teamArg().then(argument("pos", Vec3ArgumentType.vec3())
                                .executes(c -> gotoTeam(c.getSource(), arg(c, "team"), Vec3ArgumentType.getVec3(c, "pos"))))))
                        .then(mountArg().then(argument("pos", Vec3ArgumentType.vec3())
                                .executes(c -> gotoMount(c.getSource(), mountId(c), Vec3ArgumentType.getVec3(c, "pos"))))))
                // ---- capacity / passengers / happy ghast
                .then(literal("capacity")
                        .then(literal("status").then(mountArg().executes(c -> capacityStatus(c.getSource(), mountId(c)))))
                        .then(mountArg().then(argument("capacity", IntegerArgumentType.integer(1, 4))
                                .executes(c -> setCapacity(c.getSource(), mountId(c), IntegerArgumentType.getInteger(c, "capacity"), false)))))
                .then(literal("passenger")
                        .then(literal("list").then(mountArg().executes(c -> passengerList(c.getSource(), mountId(c)))))
                        .then(literal("add").then(mountArg().then(botArg().executes(c -> passengerAdd(c.getSource(), mountId(c), botName(c))))))
                        .then(literal("remove").then(mountArg().then(botArg().executes(c -> passengerRemove(c.getSource(), mountId(c), botName(c))))))
                        .then(literal("clear").then(mountArg().executes(c -> passengerClear(c.getSource(), mountId(c)))))
                        .then(literal("seat").then(mountArg().then(botArg().then(argument("seat", IntegerArgumentType.integer(1, 4))
                                .executes(c -> passengerSeat(c.getSource(), mountId(c), botName(c), IntegerArgumentType.getInteger(c, "seat"))))))))
                .then(literal("happy_ghast")
                        .then(literal("capacity")
                                .then(literal("status").executes(c -> ghastCapacityStatus(c.getSource())))
                                .then(argument("default", IntegerArgumentType.integer(1, 4))
                                        .executes(c -> ghastDefaultCapacity(c.getSource(), IntegerArgumentType.getInteger(c, "default"))))
                                .then(mountArg().then(argument("capacity", IntegerArgumentType.integer(1, 4))
                                        .executes(c -> setCapacity(c.getSource(), mountId(c), IntegerArgumentType.getInteger(c, "capacity"), true)))))
                        .then(literal("pilot")
                                .then(literal("auto").executes(c -> pilotAuto(c.getSource())))
                                .then(literal("status").then(mountArg().executes(c -> pilotStatus(c.getSource(), mountId(c)))))
                                .then(literal("replace").then(mountArg().then(botArg().executes(c -> pilotReplace(c.getSource(), mountId(c), botName(c))))))
                                .then(mountArg().then(botArg().executes(c -> pilotSet(c.getSource(), mountId(c), botName(c))))))
                        .then(literal("harness")
                                .then(literal("status").then(mountArg().executes(c -> harnessStatus(c.getSource(), mountId(c)))))
                                .then(literal("clear").then(mountArg().executes(c -> harnessClear(c.getSource(), mountId(c)))))
                                .then(literal("team").then(teamArg().then(argument("color", StringArgumentType.word()).suggests(DYES)
                                        .executes(c -> harnessTeam(c.getSource(), arg(c, "team"), arg(c, "color"))))))
                                .then(mountArg().then(argument("color", StringArgumentType.word()).suggests(DYES)
                                        .executes(c -> harness(c.getSource(), mountId(c), arg(c, "color")))))))
                // ---- formations
                .then(literal("formation")
                        .then(literal("list").executes(c -> formationList(c.getSource())))
                        .then(literal("set").then(teamArg().then(argument("formation", StringArgumentType.word()).suggests(FORMATIONS)
                                .executes(c -> formationSet(c.getSource(), arg(c, "team"), arg(c, "formation"))))))
                        .then(literal("spacing").then(teamArg().then(argument("distance", DoubleArgumentType.doubleArg(2.0, 64.0))
                                .executes(c -> formationSpacing(c.getSource(), arg(c, "team"), DoubleArgumentType.getDouble(c, "distance"))))))
                        .then(literal("rotate").then(teamArg().executes(c -> formationRotate(c.getSource(), arg(c, "team")))))
                        .then(literal("reset").then(teamArg().executes(c -> formationReset(c.getSource(), arg(c, "team")))))
                        .then(literal("status").then(teamArg().executes(c -> formationStatus(c.getSource(), arg(c, "team"))))))
                // ---- customization
                .then(literal("armor")
                        .then(literal("team").then(teamArg().then(argument("armor", StringArgumentType.word()).suggests(ARMORS)
                                .executes(c -> forTeam(c.getSource(), arg(c, "team"), "armor " + arg(c, "armor"),
                                        m -> mgr().customization().armor(c.getSource().getServer(), m, arg(c, "armor")))))))
                        .then(literal("clear").then(botArg().executes(c -> onBotMount(c.getSource(), botName(c),
                                m -> mgr().customization().clearArmor(c.getSource().getServer(), m)))))
                        .then(botArg().then(argument("armor", StringArgumentType.word()).suggests(ARMORS)
                                .executes(c -> onBotMount(c.getSource(), botName(c),
                                        m -> mgr().customization().armor(c.getSource().getServer(), m, arg(c, "armor")))))))
                .then(literal("color")
                        .then(literal("team").then(teamArg().then(argument("color", StringArgumentType.word()).suggests(COLORS)
                                .executes(c -> forTeam(c.getSource(), arg(c, "team"), "color " + arg(c, "color"),
                                        m -> mgr().customization().color(c.getSource().getServer(), m, arg(c, "color")))))))
                        .then(botArg().then(argument("color", StringArgumentType.word()).suggests(COLORS)
                                .executes(c -> onBotMount(c.getSource(), botName(c),
                                        m -> mgr().customization().color(c.getSource().getServer(), m, arg(c, "color")))))))
                .then(literal("variant").then(botArg().then(argument("variant", StringArgumentType.word()).suggests(VARIANTS)
                        .executes(c -> onBotMount(c.getSource(), botName(c),
                                m -> mgr().customization().variant(c.getSource().getServer(), m, arg(c, "variant")))))))
                .then(literal("customize").then(botArg().executes(c -> viewBot(c.getSource(), botName(c), 0))))
                .then(literal("appearance").then(botArg().executes(c -> viewBot(c.getSource(), botName(c), 1))))
                .then(literal("equipment").then(botArg().executes(c -> viewBot(c.getSource(), botName(c), 2))))
                .then(literal("randomize")
                        .then(literal("team").then(teamArg().executes(c -> forTeam(c.getSource(), arg(c, "team"), "randomize",
                                m -> mgr().customization().randomize(c.getSource().getServer(), m)))))
                        .then(botArg().executes(c -> onBotMount(c.getSource(), botName(c),
                                m -> mgr().customization().randomize(c.getSource().getServer(), m)))))
                // ---- teams
                .then(literal("team")
                        .then(literal("status").then(teamArg().executes(c -> teamStatus(c.getSource(), arg(c, "team")))))
                        .then(literal("inspect").then(teamArg().executes(c -> teamInspect(c.getSource(), arg(c, "team")))))
                        .then(literal("mount").then(teamArg().then(mobArg().executes(c -> teamRide(c.getSource(), arg(c, "team"), arg(c, "mob"))))))
                        .then(literal("dismount").then(teamArg().executes(c -> dismountTeam(c.getSource(), arg(c, "team")))))
                        .then(literal("regroup").then(teamArg().executes(c -> teamRegroup(c.getSource(), arg(c, "team")))))
                        .then(literal("stop").then(teamArg().executes(c -> teamStop(c.getSource(), arg(c, "team")))))
                        .then(literal("formation").then(teamArg().then(argument("formation", StringArgumentType.word()).suggests(FORMATIONS)
                                .executes(c -> formationSet(c.getSource(), arg(c, "team"), arg(c, "formation"))))))
                        .then(literal("massspawn").then(teamArg().then(argument("amount", IntegerArgumentType.integer(1, 5000))
                                .then(argument("kit", StringArgumentType.word()).then(argument("pos", Vec3ArgumentType.vec3()).then(mobArg()
                                        .executes(c -> massSpawn(c.getSource(), arg(c, "team"), IntegerArgumentType.getInteger(c, "amount"),
                                                arg(c, "mob"), arg(c, "kit"), Vec3ArgumentType.getVec3(c, "pos")))))))))
                        .then(teamArg()
                                .then(literal("ride").then(mobArg().executes(c -> teamRide(c.getSource(), arg(c, "team"), arg(c, "mob")))))
                                .then(literal("massspawn").then(argument("bots", IntegerArgumentType.integer(1, 5000)).then(mobArg()
                                        .then(argument("kit", StringArgumentType.word())
                                                .executes(c -> massSpawn(c.getSource(), arg(c, "team"), IntegerArgumentType.getInteger(c, "bots"),
                                                        arg(c, "mob"), arg(c, "kit"), null))))))))
                // ---- status / debug
                .then(literal("ai").then(literal("status").executes(c -> aiStatus(c.getSource()))))
                .then(literal("navigation").then(literal("status").executes(c -> navigationStatus(c.getSource()))))
                .then(literal("performance")
                        .then(literal("status").executes(c -> performanceStatus(c.getSource())))
                        .then(literal("profile").executes(c -> performanceProfile(c.getSource()))))
                .then(literal("debug")
                        .then(literal("mount").then(mountArg().executes(c -> debugMount(c.getSource(), mountId(c)))))
                        .then(botArg().executes(c -> debugBot(c.getSource(), botName(c)))));
    }

    // ================================================================ helpers

    private static String arg(CommandContext<ServerCommandSource> c, String n) { return StringArgumentType.getString(c, n); }
    private static String mountId(CommandContext<ServerCommandSource> c) { return arg(c, "mount-id"); }
    private static String botName(CommandContext<ServerCommandSource> c) { return arg(c, "bot"); }
    private static MountManager mgr() { return VexMountInitializer.manager(); }

    private static void info(ServerCommandSource src, String msg) {
        src.sendFeedback(() -> Text.literal(msg), false);
    }

    private static void header(ServerCommandSource src, String msg) {
        src.sendFeedback(() -> Text.literal(msg).formatted(Formatting.GOLD), false);
    }

    private static int fail(ServerCommandSource src, String msg) {
        src.sendError(Text.literal(msg));
        return 0;
    }

    private static int reply(ServerCommandSource src, Result r) {
        if (r.ok()) {
            src.sendFeedback(() -> Text.literal(r.message()).formatted(Formatting.GREEN), false);
            return 1;
        }
        return fail(src, r.message());
    }

    private static boolean needVexBot(ServerCommandSource src) {
        if (VexBotIntegration.available()) return false;
        fail(src, "VexBot integration is unavailable: " + VexBotIntegration.detail());
        return true;
    }

    /** VexBot's canonical team name, or null after sending an error. */
    private static String teamOrError(ServerCommandSource src, String team) {
        if (needVexBot(src)) return null;
        if (!VexBotIntegration.teamsAvailable()) {
            fail(src, "VexBot's team API is unavailable: " + VexBotIntegration.teamDetail());
            return null;
        }
        String canon = VexBotIntegration.canonicalTeam(team);
        if (canon == null) {
            fail(src, "No VexBot team named '" + team + "'. Known teams: " + String.join(", ", VexBotIntegration.teamNames()));
            return null;
        }
        return canon;
    }

    private static MountCapability mobOrError(ServerCommandSource src, String mob) {
        MountCapability cap = MountRegistry.byShortName(mob);
        if (cap == null) fail(src, "Unknown mount '" + mob + "'. Available: " + String.join(", ", MountRegistry.shortNames()));
        return cap;
    }

    private static ManagedMount mountOrError(ServerCommandSource src, String id) {
        var m = mgr().get(id);
        if (m.isEmpty()) {
            fail(src, "No managed mount with id '" + id + "'. Use /vexbot vexmount list.");
            return null;
        }
        return m.get();
    }

    private static ManagedMount ghastOrError(ServerCommandSource src, String id) {
        ManagedMount m = mountOrError(src, id);
        if (m == null) return null;
        if (!m.isHappyGhast()) {
            fail(src, "Mount " + m.id() + " is a " + m.typeId().getPath() + ", not a happy_ghast.");
            return null;
        }
        return m;
    }

    private static ManagedMount mountOfBot(ServerCommandSource src, String bot) {
        var m = mgr().ofBot(bot);
        if (m.isEmpty()) {
            fail(src, bot + " is not on a managed mount.");
            return null;
        }
        return m.get();
    }

    private static int onBotMount(ServerCommandSource src, String bot, Function<ManagedMount, Result> op) {
        ManagedMount m = mountOfBot(src, bot);
        return m == null ? 0 : reply(src, op.apply(m));
    }

    private static int forTeam(ServerCommandSource src, String teamRaw, String what, Function<ManagedMount, Result> op) {
        String team = teamOrError(src, teamRaw);
        if (team == null) return 0;
        List<ManagedMount> ms = mgr().teams().mountsOf(team);
        if (ms.isEmpty()) return fail(src, "Team " + team + " has no managed mounts.");
        int done = 0;
        String firstFail = null;
        for (ManagedMount m : ms) {
            Result r = op.apply(m);
            if (r.ok()) done++;
            else if (firstFail == null) firstFail = m.id() + ": " + r.message();
        }
        if (done == 0) return fail(src, "Nothing changed (" + what + "). " + firstFail);
        info(src, what + ": changed " + done + " of " + ms.size() + " mount(s) of team " + team
                + (firstFail == null ? "." : "; first problem - " + firstFail));
        return done;
    }

    private static String where(ManagedMount m) {
        return m.lastX() + " " + m.lastY() + " " + m.lastZ() + " in " + m.dimension();
    }

    // ================================================================ help / info

    private static int help(ServerCommandSource src, int page) {
        int pages = (HELP.size() + HELP_PAGE_SIZE - 1) / HELP_PAGE_SIZE;
        if (page > pages) return fail(src, "Help has pages 1-" + pages + ".");
        header(src, "VexMount help, page " + page + "/" + pages + " (every command starts with /vexbot vexmount)");
        for (int i = (page - 1) * HELP_PAGE_SIZE; i < Math.min(HELP.size(), page * HELP_PAGE_SIZE); i++) {
            info(src, HELP.get(i)[0] + " - " + HELP.get(i)[1]);
        }
        if (page < pages) info(src, "Next: /vexbot vexmount help " + (page + 1));
        return 1;
    }

    private static int status(ServerCommandSource src) {
        MountManager m = mgr();
        VexMountConfig cfg = VexMountConfig.get();
        header(src, "VexMount status");
        info(src, "VexBot integration: " + VexBotIntegration.status() + " - " + VexBotIntegration.detail());
        info(src, "VexBot teams: " + (VexBotIntegration.teamsAvailable() ? "available" : VexBotIntegration.teamDetail())
                + "; spawning bots: " + (VexBotIntegration.canSpawnBots() ? "available" : "unavailable"));
        info(src, "Managed mounts: " + m.mountCount() + " (loaded " + m.loadedCount() + ", unloaded " + (m.mountCount() - m.loadedCount()) + "), protected from discard: " + MountProtection.count());
        info(src, "Seats: " + m.seatsOccupied() + " occupied of " + m.seatsTotal() + " configured; seats held for returning riders: " + m.returns().activeReservations(m));
        Map<String, Integer> byType = new TreeMap<>();
        for (ManagedMount mm : m.all()) byType.merge(mm.typeId().getPath(), 1, Integer::sum);
        if (!byType.isEmpty()) {
            List<String> parts = new ArrayList<>();
            byType.forEach((k, v) -> parts.add(k + " x" + v));
            info(src, "Types: " + String.join(", ", parts));
        }
        info(src, "Moving now: " + m.activeGoals() + " mount(s); spawn jobs running: " + m.teams().activeJobs() + "; team objectives: " + m.teams().objectiveCount());
        info(src, "Dismount mode: " + (cfg.autoDismount ? cfg.jockey.dismountMode : "NEVER (autoDismount off)") + ", auto remount: " + cfg.autoRemount);
        if (m.reconcileCalls() > 0) {
            info(src, String.format("Reconcile cost: avg %.1f us per mount check over %d checks.", m.avgReconcileMicros(), m.reconcileCalls()));
        }
        return 1;
    }

    private static int list(ServerCommandSource src) {
        MountManager m = mgr();
        if (m.mountCount() == 0) {
            info(src, "No managed mounts. Create some with /vexbot vexmount spawn, mob massspawn or mount.");
            return 1;
        }
        header(src, "Managed mounts (" + m.mountCount() + ")");
        int shown = 0;
        for (ManagedMount mm : m.all()) {
            if (shown++ >= 60) {
                info(src, "... and " + (m.mountCount() - 60) + " more (use team inspect / inspect mount for details).");
                break;
            }
            String pilot = mm.pilot() == null ? "-" : mm.pilot();
            info(src, mm.id() + "  " + mm.typeId().getPath() + "  " + mm.passengers().size() + "/" + mm.capacity()
                    + "  pilot=" + pilot + "  " + mm.vehicleState() + "  " + (mm.loaded() ? "loaded" : "UNLOADED") + "  " + where(mm));
        }
        return 1;
    }

    private static int inspectMount(ServerCommandSource src, String id) {
        ManagedMount m = mountOrError(src, id);
        if (m == null) return 0;
        MinecraftServer server = src.getServer();
        MountCapability cap = mgr().capabilityOf(m);
        Entity entity = mgr().resolveEntity(server, m);
        header(src, "Mount " + m.id() + " (" + m.typeId().getPath() + ")");
        info(src, "Entity: " + m.entityUuid() + " - " + (entity != null ? "loaded" : "not loaded"));
        info(src, "Category: " + (cap == null ? "unknown" : cap.category() + ", native seats " + cap.nativeCapacity()));
        info(src, "Capacity: " + m.passengers().size() + "/" + m.capacity() + "   State: " + m.vehicleState());
        info(src, "Last position: " + where(m));
        if (entity != null && cap != null && cap.canFly()) info(src, "Airborne: " + (entity.isOnGround() ? "no" : "yes"));
        if (m.passengers().isEmpty()) {
            info(src, "Passengers: none");
        } else {
            for (int i = 0; i < m.passengers().size(); i++) {
                String name = m.passengers().get(i);
                ServerPlayerEntity bot = VexBotIntegration.resolveBot(server, name);
                String s = bot == null ? "not online" : (bot.isAlive() ? "alive" : "dead");
                info(src, "Seat " + (i + 1) + (i == 0 ? " (pilot)" : "") + ": " + name + " [" + s + "]");
            }
        }
        for (SeatReservation r : m.reservations().values()) info(src, "Seat held for " + r.bot + " (" + r.reason + ")");
        return 1;
    }

    private static int inspectBot(ServerCommandSource src, String name) {
        if (needVexBot(src)) return 0;
        ServerPlayerEntity bot = VexBotIntegration.resolveBot(src.getServer(), name);
        if (bot == null) return fail(src, "'" + name + "' is not an online VexBot bot.");
        String canonical = bot.getNameForScoreboard();
        RidingAI.BotRider rider = mgr().ridingAI().riderOrNull(canonical);
        RidingState state = rider != null ? rider.state : (bot.hasVehicle() ? RidingState.RIDING : RidingState.IDLE);
        header(src, "Bot " + canonical);
        info(src, "Riding state: " + state + (rider == null || rider.lastReason.isEmpty() ? "" : " (" + rider.lastReason + ")"));
        Entity vehicle = bot.getVehicle();
        info(src, "Vehicle: " + (vehicle == null ? "none" : Registries.ENTITY_TYPE.getId(vehicle.getType()).toString()));
        var mm = mgr().ofBot(canonical);
        if (mm.isPresent()) {
            ManagedMount m = mm.get();
            int seat = m.passengers().indexOf(canonical);
            info(src, "Managed mount: " + m.id() + ", seat " + (seat + 1) + " of " + m.capacity() + (seat == 0 ? " (pilot)" : ""));
        } else {
            info(src, "Managed mount: none");
        }
        return 1;
    }

    // ================================================================ spawning

    private static int spawnBot(ServerCommandSource src, String bot, String mob, String kit) {
        if (needVexBot(src)) return 0;
        MountCapability cap = mobOrError(src, mob);
        if (cap == null) return 0;
        if (VexBotIntegration.isBot(src.getServer(), bot) || src.getServer().getPlayerManager().getPlayer(bot) != null) {
            return fail(src, "A bot or player named '" + bot + "' already exists. spawn creates a NEW bot; use 'mount " + bot + " " + mob + "' to give an existing bot a mount.");
        }
        return reply(src, mgr().teams().spawnBotsRiding(src, null, 1, cap, kit, src.getPosition(), List.of(bot)));
    }

    private static int spawnTeam(ServerCommandSource src, String teamRaw, String mob, String kit) {
        String team = teamOrError(src, teamRaw);
        if (team == null) return 0;
        MountCapability cap = null;
        if (mob != null) {
            cap = mobOrError(src, mob);
            if (cap == null) return 0;
        }
        return reply(src, mgr().teams().spawnBotsRiding(src, team, 1, cap, kit, src.getPosition(), null));
    }

    private static int massSpawn(ServerCommandSource src, String teamRaw, int bots, String mob, String kit, Vec3d pos) {
        if (needVexBot(src)) return 0;
        MountCapability cap = mobOrError(src, mob);
        if (cap == null) return 0;
        String team = null;
        if (teamRaw != null) {
            team = teamOrError(src, teamRaw);
            if (team == null) return 0;
        }
        return reply(src, mgr().teams().spawnBotsRiding(src, team, bots, cap, kit, pos == null ? src.getPosition() : pos, null));
    }

    private static int mobMassSpawn(ServerCommandSource src, String mob, int amount) {
        MountCapability cap = mobOrError(src, mob);
        if (cap == null) return 0;
        return reply(src, mgr().teams().mobMassSpawn(src, cap, amount, src.getPosition()));
    }

    // ================================================================ existing bots

    private static Result giveMountTo(MinecraftServer server, ServerPlayerEntity bot, MountCapability cap) {
        MountManager mm = mgr();
        String name = bot.getNameForScoreboard();
        if (mm.ofBot(name).isPresent()) return new Result(false, name + " is already on mount " + mm.ofBot(name).get().id() + ".");
        if (bot.hasVehicle()) return new Result(false, name + " is already riding something else.");
        if (mm.mountCount() >= VexMountConfig.get().maxManagedMounts) {
            return new Result(false, "maxManagedMounts (" + VexMountConfig.get().maxManagedMounts + ") reached.");
        }
        ServerWorld world = Compat.worldOf(bot);
        Entity entity = MountSpawner.spawn(world, cap, new Vec3d(bot.getX(), bot.getY(), bot.getZ()), bot.getYaw());
        if (entity == null) return new Result(false, "Minecraft could not spawn a " + cap.shortName() + " there.");
        ManagedMount m = mm.register(entity, cap);
        Result r = mm.passengers().add(server, m, name);
        if (!r.ok()) {
            MountProtection.discard(entity);
            mm.remove(m);
            return new Result(false, "Spawned a " + cap.shortName() + " but could not seat " + name + ": " + r.message() + " The mount was removed again.");
        }
        return new Result(true, "Gave " + name + " a " + cap.shortName() + " (mount " + m.id() + ", capacity " + m.capacity() + ").");
    }

    private static int giveMount(ServerCommandSource src, String botName, String mob) {
        if (needVexBot(src)) return 0;
        MountCapability cap = mobOrError(src, mob);
        if (cap == null) return 0;
        ServerPlayerEntity bot = VexBotIntegration.resolveBot(src.getServer(), botName);
        if (bot == null) return fail(src, "'" + botName + "' is not an online VexBot bot.");
        return reply(src, giveMountTo(src.getServer(), bot, cap));
    }

    private static Result assignTo(MinecraftServer server, ServerPlayerEntity bot, MountCapability cap) {
        MountManager mm = mgr();
        String name = bot.getNameForScoreboard();
        ServerWorld w = Compat.worldOf(bot);
        ManagedMount best = null;
        double bd = Double.MAX_VALUE;
        for (ManagedMount m : mm.all()) {
            if (!m.typeId().equals(cap.entityId()) || !m.loaded()) continue;
            if (m.passengers().size() + m.reservedSeatsExcept(name) >= m.capacity()) continue;
            Entity e = mm.liveEntity(server, m);
            if (e == null || Compat.worldOf(e) != w) continue;
            double d = e.distanceTo(bot);
            if (d <= PassengerManager.MAX_ASSIGN_DISTANCE && d < bd) {
                best = m;
                bd = d;
            }
        }
        if (best != null) return mm.passengers().add(server, best, name);

        Entity nearest = null;
        double nd = Double.MAX_VALUE;
        var type = Registries.ENTITY_TYPE.get(cap.entityId());
        for (Entity e : w.getEntitiesByClass(Entity.class, bot.getBoundingBox().expand(PassengerManager.MAX_ASSIGN_DISTANCE),
                x -> x.getType() == type && x.isAlive())) {
            boolean managed = false;
            for (ManagedMount m : mm.all()) if (m.entityUuid().equals(e.getUuid())) managed = true;
            if (managed) continue;
            double d = e.distanceTo(bot);
            if (d < nd) {
                nearest = e;
                nd = d;
            }
        }
        if (nearest == null) return new Result(false, "No free " + cap.shortName() + " within " + (int) PassengerManager.MAX_ASSIGN_DISTANCE + " blocks of " + name + ".");
        MountSpawner.prepare(nearest, cap);
        ManagedMount m = mm.register(nearest, cap);
        Result r = mm.passengers().add(server, m, name);
        if (!r.ok()) mm.remove(m); // never discard an entity we only adopted
        return r.ok() ? new Result(true, name + " took the nearby " + cap.shortName() + " (mount " + m.id() + ").") : r;
    }

    private static int assignBot(ServerCommandSource src, String botName, String mob) {
        if (needVexBot(src)) return 0;
        MountCapability cap = mobOrError(src, mob);
        if (cap == null) return 0;
        ServerPlayerEntity bot = VexBotIntegration.resolveBot(src.getServer(), botName);
        if (bot == null) return fail(src, "'" + botName + "' is not an online VexBot bot.");
        return reply(src, assignTo(src.getServer(), bot, cap));
    }

    private static int assignTeam(ServerCommandSource src, String teamRaw, String mob) {
        String team = teamOrError(src, teamRaw);
        if (team == null) return 0;
        MountCapability cap = mobOrError(src, mob);
        if (cap == null) return 0;
        int done = 0, failed = 0;
        String firstFail = null;
        for (ServerPlayerEntity b : mgr().teams().members(src.getServer(), team)) {
            if (mgr().ofBot(b.getNameForScoreboard()).isPresent() || b.hasVehicle()) continue;
            Result r = assignTo(src.getServer(), b, cap);
            if (r.ok()) done++;
            else {
                failed++;
                if (firstFail == null) firstFail = r.message();
            }
        }
        if (done == 0 && failed == 0) return fail(src, "Every member of team " + team + " is already riding (or none are online).");
        if (done == 0) return fail(src, "No bot of team " + team + " could be assigned. " + firstFail);
        info(src, "Assigned " + done + " bot(s) of team " + team + (failed > 0 ? "; " + failed + " could not be (" + firstFail + ")" : "") + ".");
        return done;
    }

    /** If this bot was the last rider of a managed mount that is not being waited on, remove that mount. */
    private static void retireIfEmpty(ManagedMount old, MinecraftServer server) {
        if (old == null || old.occupied()) return;
        Entity e = mgr().liveEntity(server, old);
        if (e != null) MountProtection.discard(e);
        mgr().remove(old);
    }

    private static int replace(ServerCommandSource src, String botName, String mob) {
        if (needVexBot(src)) return 0;
        MountCapability cap = mobOrError(src, mob);
        if (cap == null) return 0;
        ServerPlayerEntity bot = VexBotIntegration.resolveBot(src.getServer(), botName);
        if (bot == null) return fail(src, "'" + botName + "' is not an online VexBot bot.");
        var current = mgr().ofBot(bot.getNameForScoreboard());
        ManagedMount old = current.orElse(null);
        if (old != null) {
            Result r = mgr().passengers().remove(src.getServer(), old, bot.getNameForScoreboard());
            if (!r.ok()) return fail(src, r.message());
        } else if (bot.hasVehicle()) {
            bot.stopRiding();
        }
        Result made = giveMountTo(src.getServer(), bot, cap);
        if (made.ok()) retireIfEmpty(old, src.getServer());
        return reply(src, made);
    }

    private static int respawn(ServerCommandSource src, String botName) {
        if (needVexBot(src)) return 0;
        ManagedMount old = mountOfBot(src, botName);
        if (old == null) return 0;
        MountCapability cap = mgr().capabilityOf(old);
        if (cap == null) return fail(src, "Mount " + old.id() + " has an unknown type.");
        ServerPlayerEntity bot = VexBotIntegration.resolveBot(src.getServer(), botName);
        if (bot == null) return fail(src, "'" + botName + "' is not an online VexBot bot.");
        Result r = mgr().passengers().remove(src.getServer(), old, bot.getNameForScoreboard());
        if (!r.ok()) return fail(src, r.message());
        Result made = giveMountTo(src.getServer(), bot, cap);
        if (made.ok()) retireIfEmpty(old, src.getServer());
        return reply(src, made);
    }

    private static int dismount(ServerCommandSource src, String botName) {
        MinecraftServer server = src.getServer();
        var managed = mgr().ofBot(botName);
        if (managed.isPresent()) return reply(src, mgr().passengers().remove(server, managed.get(), botName));
        for (ManagedMount m : mgr().all()) {
            if (m.reservations().containsKey(botName.toLowerCase())) return reply(src, mgr().passengers().remove(server, m, botName));
        }
        if (needVexBot(src)) return 0;
        ServerPlayerEntity bot = VexBotIntegration.resolveBot(server, botName);
        if (bot == null) return fail(src, "'" + botName + "' is not an online VexBot bot.");
        if (!bot.hasVehicle()) return fail(src, bot.getNameForScoreboard() + " is not riding anything.");
        bot.stopRiding();
        info(src, bot.getNameForScoreboard() + " dismounted (the vehicle was not managed by VexMount).");
        return 1;
    }

    private static int dismountTeam(ServerCommandSource src, String teamRaw) {
        String team = teamOrError(src, teamRaw);
        return team == null ? 0 : reply(src, mgr().teams().dismountTeam(src.getServer(), team));
    }

    private static int despawn(ServerCommandSource src, String id) {
        ManagedMount m = mountOrError(src, id);
        if (m == null) return 0;
        MinecraftServer server = src.getServer();
        Entity entity = mgr().resolveEntity(server, m);
        if (entity == null) return fail(src, "Mount " + m.id() + " is not loaded, so it cannot be removed right now.");
        int n = m.passengers().size();
        mgr().passengers().clear(server, m);
        MountProtection.discard(entity);
        mgr().remove(m);
        info(src, "Mount " + id + " removed" + (n > 0 ? " (" + n + " passenger(s) dismounted)." : "."));
        return 1;
    }

    private static int gotoMount(ServerCommandSource src, String id, Vec3d pos) {
        ManagedMount m = mountOrError(src, id);
        return m == null ? 0 : reply(src, mgr().teams().gotoMount(m, pos));
    }

    private static int gotoTeam(ServerCommandSource src, String teamRaw, Vec3d pos) {
        String team = teamOrError(src, teamRaw);
        return team == null ? 0 : reply(src, mgr().teams().gotoTeam(src.getServer(), team, pos));
    }

    // ================================================================ capacity / passengers

    private static int setCapacity(ServerCommandSource src, String id, int n, boolean ghastOnly) {
        ManagedMount m = ghastOnly ? ghastOrError(src, id) : mountOrError(src, id);
        return m == null ? 0 : reply(src, mgr().passengers().setCapacity(m, n));
    }

    private static int capacityStatus(ServerCommandSource src, String id) {
        ManagedMount m = mountOrError(src, id);
        if (m == null) return 0;
        MountCapability cap = mgr().capabilityOf(m);
        info(src, "Mount " + m.id() + " (" + m.typeId().getPath() + "): " + m.passengers().size() + "/" + m.capacity() + " seats used, "
                + m.reservations().size() + " held" + (cap == null ? "" : ", native capacity " + cap.nativeCapacity()));
        return 1;
    }

    private static int ghastDefaultCapacity(ServerCommandSource src, int n) {
        mgr().setHappyGhastDefaultCapacity(n);
        info(src, "New Happy Ghasts will start with capacity " + n + ". Existing ones are unchanged; use happy_ghast capacity <mount-id> <1-4>.");
        return 1;
    }

    private static int ghastCapacityStatus(ServerCommandSource src) {
        header(src, "Happy Ghast capacity (default for new mounts: " + mgr().happyGhastDefaultCapacity() + ")");
        int count = 0;
        for (ManagedMount m : mgr().all()) {
            if (!m.isHappyGhast()) continue;
            count++;
            info(src, m.id() + ": " + m.passengers().size() + "/" + m.capacity());
        }
        if (count == 0) info(src, "No managed Happy Ghasts.");
        return 1;
    }

    private static int passengerList(ServerCommandSource src, String id) {
        ManagedMount m = mountOrError(src, id);
        if (m == null) return 0;
        if (m.passengers().isEmpty()) {
            info(src, "Mount " + m.id() + " has no passengers (0/" + m.capacity() + ").");
            return 1;
        }
        header(src, "Mount " + m.id() + " passengers (" + m.passengers().size() + "/" + m.capacity() + ")");
        for (int i = 0; i < m.passengers().size(); i++) {
            info(src, "Seat " + (i + 1) + (i == 0 ? " (pilot)" : "") + ": " + m.passengers().get(i));
        }
        return 1;
    }

    private static int passengerAdd(ServerCommandSource src, String id, String bot) {
        if (needVexBot(src)) return 0;
        ManagedMount m = mountOrError(src, id);
        return m == null ? 0 : reply(src, mgr().passengers().add(src.getServer(), m, bot));
    }

    private static int passengerRemove(ServerCommandSource src, String id, String bot) {
        ManagedMount m = mountOrError(src, id);
        return m == null ? 0 : reply(src, mgr().passengers().remove(src.getServer(), m, bot));
    }

    private static int passengerClear(ServerCommandSource src, String id) {
        ManagedMount m = mountOrError(src, id);
        return m == null ? 0 : reply(src, mgr().passengers().clear(src.getServer(), m));
    }

    private static int passengerSeat(ServerCommandSource src, String id, String bot, int seat) {
        if (needVexBot(src)) return 0;
        ManagedMount m = mountOrError(src, id);
        return m == null ? 0 : reply(src, mgr().passengers().setSeat(src.getServer(), m, bot, seat));
    }

    // ================================================================ happy ghast

    private static int pilotAuto(ServerCommandSource src) {
        MinecraftServer server = src.getServer();
        int checked = 0;
        List<ManagedMount> ghasts = new ArrayList<>();
        for (ManagedMount m : mgr().all()) if (m.isHappyGhast()) ghasts.add(m);
        if (ghasts.isEmpty()) return fail(src, "No managed Happy Ghasts.");
        header(src, "Pilot check (succession is automatic; this forces a re-check now)");
        for (ManagedMount m : ghasts) {
            if (mgr().recheckNow(server, m)) {
                info(src, m.id() + ": mount no longer exists, record removed.");
                continue;
            }
            checked++;
            if (!m.loaded()) info(src, m.id() + ": not loaded, skipped.");
            else info(src, m.id() + ": pilot " + (m.pilot() == null ? "none (nobody aboard)" : m.pilot()) + ", state " + m.vehicleState());
        }
        return checked;
    }

    private static int pilotStatus(ServerCommandSource src, String id) {
        ManagedMount m = ghastOrError(src, id);
        if (m == null) return 0;
        info(src, "Mount " + m.id() + ": pilot " + (m.pilot() == null ? "none" : m.pilot()) + ", state " + m.vehicleState()
                + ", passengers " + m.passengers().size() + "/" + m.capacity());
        return 1;
    }

    private static boolean aboard(ManagedMount m, String bot) {
        for (String p : m.passengers()) if (p.equalsIgnoreCase(bot)) return true;
        return false;
    }

    private static int pilotSet(ServerCommandSource src, String id, String bot) {
        ManagedMount m = ghastOrError(src, id);
        if (m == null) return 0;
        if (!aboard(m, bot)) return fail(src, bot + " is not aboard mount " + m.id() + ". Use happy_ghast pilot replace to bring a bot aboard first.");
        return reply(src, mgr().passengers().promote(src.getServer(), m, bot));
    }

    private static int pilotReplace(ServerCommandSource src, String id, String bot) {
        if (needVexBot(src)) return 0;
        ManagedMount m = ghastOrError(src, id);
        if (m == null) return 0;
        if (!aboard(m, bot)) {
            Result added = mgr().passengers().add(src.getServer(), m, bot);
            if (!added.ok()) return fail(src, added.message());
        }
        return reply(src, mgr().passengers().promote(src.getServer(), m, bot));
    }

    private static int harness(ServerCommandSource src, String id, String color) {
        ManagedMount m = ghastOrError(src, id);
        return m == null ? 0 : reply(src, mgr().customization().harness(src.getServer(), m, color));
    }

    private static int harnessClear(ServerCommandSource src, String id) {
        ManagedMount m = ghastOrError(src, id);
        return m == null ? 0 : reply(src, mgr().customization().harnessClear(src.getServer(), m));
    }

    private static int harnessStatus(ServerCommandSource src, String id) {
        ManagedMount m = ghastOrError(src, id);
        if (m == null) return 0;
        info(src, "Mount " + m.id() + " harness color (saved): " + (m.appearance().harness == null ? "default (white)" : m.appearance().harness));
        for (String l : mgr().customization().equipmentLines(src.getServer(), m)) info(src, l);
        return 1;
    }

    private static int harnessTeam(ServerCommandSource src, String teamRaw, String color) {
        String team = teamOrError(src, teamRaw);
        if (team == null) return 0;
        int done = 0;
        String firstFail = null;
        for (ManagedMount m : mgr().teams().mountsOf(team)) {
            if (!m.isHappyGhast()) continue;
            Result r = mgr().customization().harness(src.getServer(), m, color);
            if (r.ok()) done++;
            else if (firstFail == null) firstFail = r.message();
        }
        if (done == 0) return fail(src, firstFail == null ? "Team " + team + " has no Happy Ghasts." : firstFail);
        info(src, "Harness " + color + " applied to " + done + " Happy Ghast(s) of team " + team + ".");
        return done;
    }

    // ================================================================ formations / teams

    private static int formationList(ServerCommandSource src) {
        info(src, "Formations: " + String.join(", ", FormationManager.typeNames()) + " (custom is captured from the team's current mount positions)");
        return 1;
    }

    private static int formationSet(ServerCommandSource src, String teamRaw, String formation) {
        String team = teamOrError(src, teamRaw);
        if (team == null) return 0;
        FormationManager.Type t = FormationManager.Type.parse(formation);
        if (t == null) return fail(src, "Unknown formation '" + formation + "'. Valid: " + String.join(", ", FormationManager.typeNames()));
        return reply(src, mgr().teams().setFormation(src.getServer(), team, t));
    }

    private static int formationSpacing(ServerCommandSource src, String teamRaw, double d) {
        String team = teamOrError(src, teamRaw);
        if (team == null) return 0;
        mgr().formations().get(team).spacing = d;
        mgr().markDirty();
        info(src, "Team " + team + " formation spacing set to " + d + " blocks (plus each mount's width).");
        return 1;
    }

    private static int formationRotate(ServerCommandSource src, String teamRaw) {
        String team = teamOrError(src, teamRaw);
        if (team == null) return 0;
        FormationManager.State s = mgr().formations().get(team);
        s.rotation = (s.rotation + 90) % 360;
        mgr().markDirty();
        info(src, "Team " + team + " formation rotated to " + s.rotation + " degrees.");
        return 1;
    }

    private static int formationReset(ServerCommandSource src, String teamRaw) {
        String team = teamOrError(src, teamRaw);
        if (team == null) return 0;
        mgr().formations().reset(team);
        mgr().markDirty();
        info(src, "Team " + team + " formation reset to defaults.");
        return 1;
    }

    private static int formationStatus(ServerCommandSource src, String teamRaw) {
        String team = teamOrError(src, teamRaw);
        if (team == null) return 0;
        for (String l : mgr().teams().statusLines(src.getServer(), team)) info(src, l);
        FormationManager.State s = mgr().formations().get(team);
        if (s.type == FormationManager.Type.CUSTOM) info(src, "Custom slots stored: " + s.custom.size());
        return 1;
    }

    private static int teamStatus(ServerCommandSource src, String teamRaw) {
        String team = teamOrError(src, teamRaw);
        if (team == null) return 0;
        header(src, "Team status");
        for (String l : mgr().teams().statusLines(src.getServer(), team)) info(src, l);
        return 1;
    }

    private static int teamInspect(ServerCommandSource src, String teamRaw) {
        String team = teamOrError(src, teamRaw);
        if (team == null) return 0;
        int shown = 0;
        for (String l : mgr().teams().inspectLines(src.getServer(), team, mgr().ridingAI())) {
            if (shown++ > 60) {
                info(src, "... (truncated)");
                break;
            }
            info(src, l);
        }
        return 1;
    }

    private static int teamRide(ServerCommandSource src, String teamRaw, String mob) {
        String team = teamOrError(src, teamRaw);
        if (team == null) return 0;
        MountCapability cap = mobOrError(src, mob);
        return cap == null ? 0 : reply(src, mgr().teams().mountTeam(src, team, cap));
    }

    private static int teamRegroup(ServerCommandSource src, String teamRaw) {
        String team = teamOrError(src, teamRaw);
        return team == null ? 0 : reply(src, mgr().teams().regroup(src, team));
    }

    private static int teamStop(ServerCommandSource src, String teamRaw) {
        String team = teamOrError(src, teamRaw);
        return team == null ? 0 : reply(src, mgr().teams().stop(src.getServer(), team));
    }

    // ================================================================ customization views

    private static int viewBot(ServerCommandSource src, String bot, int kind) {
        ManagedMount m = mountOfBot(src, bot);
        if (m == null) return 0;
        List<String> lines = switch (kind) {
            case 0 -> mgr().customization().options(m);
            case 1 -> mgr().customization().appearanceLines(src.getServer(), m);
            default -> mgr().customization().equipmentLines(src.getServer(), m);
        };
        for (String l : lines) info(src, l);
        return 1;
    }

    // ================================================================ ai / navigation / performance / debug

    private static int aiStatus(ServerCommandSource src) {
        MountManager m = mgr();
        header(src, "Riding AI status");
        Map<RidingState, Integer> states = new EnumMap<>(RidingState.class);
        for (RidingAI.BotRider r : m.ridingAI().riders().values()) states.merge(r.state, 1, Integer::sum);
        if (states.isEmpty()) info(src, "No bot has been evaluated yet.");
        else states.forEach((k, v) -> info(src, k + ": " + v + " bot(s)"));
        Map<VehicleState, Integer> vs = new EnumMap<>(VehicleState.class);
        for (ManagedMount mm : m.all()) vs.merge(mm.vehicleState(), 1, Integer::sum);
        vs.forEach((k, v) -> info(src, "vehicle " + k + ": " + v));
        info(src, "Seats held for returning riders now: " + m.returns().activeReservations(m));
        info(src, "Automatic dismounts: " + MountPerformance.autoDismounts + ", automatic remounts (incl. after potions): " + MountPerformance.autoRemounts);
        return 1;
    }

    private static int navigationStatus(ServerCommandSource src) {
        MountManager m = mgr();
        header(src, "Navigation status");
        Map<String, Integer> byCat = new TreeMap<>();
        for (ManagedMount mm : m.all()) {
            if (!mm.brain().active()) continue;
            MountCapability cap = m.capabilityOf(mm);
            byCat.merge(cap == null ? "?" : cap.category().name(), 1, Integer::sum);
        }
        info(src, "Mounts with a goal: " + m.activeGoals() + (byCat.isEmpty() ? "" : " " + byCat));
        info(src, "Paths computed: " + MountPerformance.pathsComputed + ", failed: " + MountPerformance.pathFailures
                + " (cap " + VexMountConfig.get().maxPathsPerTick + "/tick)");
        info(src, "Stuck events: " + MountPerformance.stuckEvents + ", recoveries started: " + MountPerformance.recoveries + ", goals abandoned: " + MountPerformance.gaveUp);
        return 1;
    }

    private static int performanceStatus(ServerCommandSource src) {
        MountManager m = mgr();
        header(src, "Performance (measured)");
        double tps = MountPerformance.tps();
        info(src, "TPS: " + (tps < 0 ? "n/a yet (needs 100 ticks)" : String.format("%.2f", tps)));
        info(src, String.format("MSPT: last %.2f, average %.2f, max %.2f", MountPerformance.lastMspt(), MountPerformance.avgMspt(), MountPerformance.maxMspt()));
        MountPerformance.Section total = MountPerformance.section("vexmount-total");
        if (total != null && total.count > 0) {
            info(src, String.format("VexMount per tick: avg %.1f us, max %.1f us over %d ticks", total.totalNanos / 1000.0 / total.count, total.maxNanos / 1000.0, total.count));
        }
        int entities = 0;
        for (ServerWorld w : src.getServer().getWorlds()) for (Entity ignored : w.iterateEntities()) entities++;
        info(src, "Memory in use: " + MountPerformance.usedMemoryMb() + " MB; entities loaded: " + entities
                + "; managed mounts: " + m.mountCount() + "; mounted bots: " + m.seatsOccupied());
        info(src, String.format("Reconcile: avg %.1f us per check; slowest tick %.1f us", m.avgReconcileMicros(), m.slowestTickMicros()));
        return 1;
    }

    private static int performanceProfile(ServerCommandSource src) {
        List<String> lines = MountPerformance.profileLines(true);
        if (lines.isEmpty()) return fail(src, "Nothing measured since the last profile. Let some mounts run, then try again.");
        header(src, "VexMount profile since last reset (sorted by total time; now reset)");
        for (String l : lines) info(src, l);
        return 1;
    }

    private static int debugBot(ServerCommandSource src, String name) {
        if (needVexBot(src)) return 0;
        MinecraftServer server = src.getServer();
        ServerPlayerEntity bot = VexBotIntegration.resolveBot(server, name);
        if (bot == null) return fail(src, "'" + name + "' is not an online VexBot bot.");
        String n = bot.getNameForScoreboard();
        header(src, "Debug: bot " + n);
        info(src, "alive=" + bot.isAlive() + ", sneaking=" + bot.isSneaking() + ", usingItem=" + bot.isUsingItem()
                + ", vehicle=" + (bot.getVehicle() == null ? "none" : Registries.ENTITY_TYPE.getId(bot.getVehicle().getType())));
        info(src, "team=" + VexBotIntegration.teamOf(n));
        RidingAI.BotRider r = mgr().ridingAI().riderOrNull(n);
        if (r == null) info(src, "rider record: none yet");
        else info(src, "rider: " + r.state + ", last mount " + r.lastMountId + ", reason '" + r.lastReason + "', tactical dismounts in window "
                + r.tacticalDismounts.size() + ", auto-dismount blocked " + (r.autoBlockedUntil > mgr().currentTick()));
        for (ManagedMount m : mgr().all()) {
            SeatReservation res = m.reservations().get(n.toLowerCase());
            if (res != null) {
                info(src, "seat held on " + m.id() + ": " + res.reason + ", since tick " + res.since + ", not before " + res.notBefore + ", attempts " + res.attempts);
            }
        }
        var mm = mgr().ofBot(n);
        info(src, "managed mount: " + (mm.isPresent() ? mm.get().id() + " seat " + (mm.get().passengers().indexOf(n) + 1) : "none"));
        return 1;
    }

    private static int debugMount(ServerCommandSource src, String id) {
        ManagedMount m = mountOrError(src, id);
        if (m == null) return 0;
        MinecraftServer server = src.getServer();
        Entity e = mgr().resolveEntity(server, m);
        MountBrain b = m.brain();
        header(src, "Debug: mount " + m.id() + " (" + m.typeId().getPath() + ")");
        info(src, "loaded=" + m.loaded() + ", state=" + m.vehicleState() + ", capacity=" + m.capacity() + ", passengers=" + m.passengers()
                + ", held seats=" + m.reservations().keySet());
        info(src, "goal=" + (b.goal == null ? "none" : (int) b.goal.x + " " + (int) b.goal.y + " " + (int) b.goal.z) + ", source=" + b.source
                + ", arrived=" + b.arrived + ", arrive radius=" + b.arrive);
        info(src, String.format("speed=%.3f, vy=%.3f, stuck=%d, streak=%d, recovering=%d, failedPaths=%d, pathIndex=%d, stamina=%.0f%s",
                b.speed, b.vy, b.stuckTicks, b.stuckStreak, b.recoverTicks, b.failedPaths, b.pathIndex, b.stamina, b.exhausted ? " (exhausted)" : ""));
        info(src, "navigator note: " + (b.note.isEmpty() ? "-" : b.note) + "; AI taken over: " + b.aiDisabledByUs);
        info(src, "last error: " + (m.lastError().isEmpty() ? "none" : m.lastError()));
        if (e != null) {
            info(src, "entity: onGround=" + e.isOnGround() + ", pos=" + e.getBlockPos().toShortString() + ", passengers(real)=" + e.getPassengerList().size()
                    + (e instanceof LivingEntity lv ? ", health=" + (int) lv.getHealth() + "/" + (int) lv.getMaxHealth()
                    + ", saddle=" + !lv.getEquippedStack(EquipmentSlot.SADDLE).isEmpty()
                    + ", body=" + !lv.getEquippedStack(EquipmentSlot.BODY).isEmpty() + ", baby=" + lv.isBaby() : ""));
        } else {
            info(src, "entity: not loaded");
        }
        info(src, "appearance: armor=" + m.appearance().armor + ", coat=" + m.appearance().coat + ", marking=" + m.appearance().marking
                + ", dye=" + m.appearance().leatherDye + ", harness=" + m.appearance().harness);
        return 1;
    }
}
