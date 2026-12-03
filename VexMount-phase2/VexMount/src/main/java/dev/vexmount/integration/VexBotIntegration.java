package dev.vexmount.integration;

import dev.vexmount.VexMountInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.Monster;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.Vec3d;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * Reflection adapter over VexBot's public classes {@code vexbot.api.VexBotApi} and
 * {@code vexbot.team.TeamManager} (+ {@code TeamManager$BotTeam}).
 *
 * Every method and field used here was taken from the javap member listing of
 * vexbot-3.2.5+mc1.21.11.jar; the probe re-verifies each at startup, so a different VexBot build
 * produces a clear status instead of a crash. Anything missing disables only the feature that needs it.
 */
public final class VexBotIntegration {
    public enum Status { NOT_PROBED, AVAILABLE, MISSING, INCOMPATIBLE }

    public static final String TESTED_VERSION_PREFIX = "3.2.5";
    private static final String API_CLASS = "vexbot.api.VexBotApi";
    private static final String TEAM_CLASS = "vexbot.team.TeamManager";

    private static Status status = Status.NOT_PROBED;
    private static String detail = "not probed yet";
    private static String version = "unknown";
    private static boolean versionUntested;

    // VexBotApi
    private static Method mResolveBot, mListBots, mIsBot, mSpawnBot, mDespawnBot;
    // TeamManager
    private static Method tExists, tGet, tTeamNames, tCanonical, tAddBots, tGetTeamForBot, tGetOrCreate, tIsAllied;
    private static Method btGetBotNames;
    private static Field fTargetPlayers, fTargetBots, fTargetMobs;
    private static boolean teamsOk;
    private static String teamDetail = "not probed";

    private static final Set<String> optionalPresent = new TreeSet<>();
    private static final Set<String> warned = new HashSet<>();

    private VexBotIntegration() {}

    // ================================================================ probe

    public static void probe() {
        mResolveBot = mListBots = mIsBot = mSpawnBot = mDespawnBot = null;
        tExists = tGet = tTeamNames = tCanonical = tAddBots = tGetTeamForBot = tGetOrCreate = tIsAllied = null;
        btGetBotNames = null;
        fTargetPlayers = fTargetBots = fTargetMobs = null;
        teamsOk = false;
        optionalPresent.clear();
        versionUntested = false;

        Optional<ModContainer> mod = FabricLoader.getInstance().getModContainer("vexbot");
        if (mod.isEmpty()) {
            set(Status.MISSING, "VexBot is not installed. VexMount needs VexBot " + TESTED_VERSION_PREFIX + " and cannot manage bots without it.");
            teamDetail = "VexBot missing";
            VexMountInitializer.LOG.error("[VexMount] {}", detail);
            return;
        }
        version = mod.get().getMetadata().getVersion().getFriendlyString();
        versionUntested = !version.startsWith(TESTED_VERSION_PREFIX);

        Class<?> api;
        try {
            api = Class.forName(API_CLASS);
        } catch (ClassNotFoundException | LinkageError e) {
            set(Status.INCOMPATIBLE, "VexBot " + version + " is installed but " + API_CLASS + " could not be loaded: " + e);
            teamDetail = "VexBot API not loadable";
            VexMountInitializer.LOG.error("[VexMount] {}", detail);
            return;
        }

        mResolveBot = find(api, "resolveBot", 2, ServerPlayerEntity.class);
        mListBots = find(api, "listBots", 0, List.class);
        mIsBot = find(api, "isBot", 2, boolean.class);
        mSpawnBot = find(api, "spawnBot", 5, boolean.class);
        mDespawnBot = find(api, "despawnBot", 2, boolean.class);
        if (mSpawnBot != null) optionalPresent.add("spawnBot");
        if (mDespawnBot != null) optionalPresent.add("despawnBot");

        List<String> missing = new ArrayList<>();
        if (mResolveBot == null) missing.add("resolveBot(MinecraftServer,String)");
        if (mListBots == null) missing.add("listBots()");
        if (mIsBot == null) missing.add("isBot(MinecraftServer,String)");
        if (!missing.isEmpty()) {
            set(Status.INCOMPATIBLE, "VexBot " + version + " is installed but its API lacks: " + String.join(", ", missing));
            teamDetail = "VexBot API incompatible";
            VexMountInitializer.LOG.error("[VexMount] {}", detail);
            return;
        }

        probeTeams();

        set(Status.AVAILABLE, versionUntested
                ? "VexBot " + version + " detected. VexMount was written against " + TESTED_VERSION_PREFIX + "; other versions are untested."
                : "VexBot " + version + " detected.");
        if (versionUntested) VexMountInitializer.LOG.warn("[VexMount] {}", detail);
        else VexMountInitializer.LOG.info("[VexMount] {} Teams: {}", detail, teamsOk ? "available" : teamDetail);
    }

    private static void probeTeams() {
        try {
            Class<?> tm = Class.forName(TEAM_CLASS);
            tExists = find(tm, "exists", 1, boolean.class);
            tGet = find(tm, "get", 1, Object.class);
            tTeamNames = find(tm, "teamNames", 0, java.util.Set.class);
            tCanonical = find(tm, "canonicalName", 1, String.class);
            tAddBots = find(tm, "addBotsToTeam", 2, int.class);
            tGetTeamForBot = find(tm, "getTeamForBot", 1, Object.class);
            tGetOrCreate = find(tm, "getOrCreate", 1, Object.class);
            tIsAllied = find(tm, "isAlliedWithBot", 2, boolean.class);
            List<String> missing = new ArrayList<>();
            if (tExists == null) missing.add("exists");
            if (tGet == null) missing.add("get");
            if (tTeamNames == null) missing.add("teamNames");
            if (tCanonical == null) missing.add("canonicalName");
            if (tAddBots == null) missing.add("addBotsToTeam");
            if (tGetTeamForBot == null) missing.add("getTeamForBot");
            if (tGetOrCreate == null) missing.add("getOrCreate");
            if (!missing.isEmpty()) {
                teamDetail = "TeamManager lacks: " + String.join(", ", missing);
                return;
            }
            Class<?> botTeam = tGet.getReturnType();
            btGetBotNames = find(botTeam, "getBotNames", 0, java.util.Set.class);
            if (btGetBotNames == null) {
                teamDetail = "BotTeam.getBotNames() missing";
                return;
            }
            fTargetPlayers = boolField(botTeam, "targetPlayers");
            fTargetBots = boolField(botTeam, "targetBots");
            fTargetMobs = boolField(botTeam, "targetMobs");
            teamsOk = true;
            teamDetail = "ok";
        } catch (ClassNotFoundException | LinkageError e) {
            teamDetail = "vexbot.team.TeamManager could not be loaded: " + e;
        }
    }

    private static Field boolField(Class<?> c, String name) {
        try {
            Field f = c.getField(name);
            return f.getType() == boolean.class ? f : null;
        } catch (NoSuchFieldException e) {
            return null;
        }
    }

    private static void set(Status s, String d) {
        status = s;
        detail = d;
    }

    private static Method find(Class<?> api, String name, int params, Class<?> returnType) {
        for (Method m : api.getMethods()) {
            if (m.getName().equals(name)
                    && m.getParameterCount() == params
                    && Modifier.isStatic(m.getModifiers()) == (api.getName().equals(API_CLASS) || api.getName().equals(TEAM_CLASS))
                    && returnType.isAssignableFrom(m.getReturnType())) {
                return m;
            }
        }
        return null;
    }

    public static boolean available() { return status == Status.AVAILABLE; }
    public static Status status() { return status; }
    public static String detail() { return detail; }
    public static String version() { return version; }
    public static Set<String> optionalMethods() { return optionalPresent; }
    public static boolean teamsAvailable() { return available() && teamsOk; }
    public static String teamDetail() { return teamDetail; }
    public static boolean canSpawnBots() { return available() && mSpawnBot != null; }

    // ================================================================ bots

    public static ServerPlayerEntity resolveBot(MinecraftServer server, String name) {
        if (!available() || name == null) return null;
        Object r = call(mResolveBot, null, server, name);
        return r instanceof ServerPlayerEntity p ? p : null;
    }

    public static List<String> listBots() {
        if (!available()) return List.of();
        Object r = call(mListBots, null);
        if (!(r instanceof List<?> raw)) return List.of();
        List<String> out = new ArrayList<>(raw.size());
        for (Object o : raw) if (o != null) out.add(o.toString());
        return out;
    }

    public static boolean isBot(MinecraftServer server, String name) {
        if (!available() || name == null) return false;
        return Boolean.TRUE.equals(call(mIsBot, null, server, name));
    }

    /** @return true if VexBot reported the spawn as successful; the bot may appear a tick or two later */
    public static boolean spawnBot(MinecraftServer server, String name, Vec3d pos, float yaw, String kit) {
        if (!canSpawnBots()) return false;
        return Boolean.TRUE.equals(call(mSpawnBot, null, server, name, pos, yaw, kit));
    }

    // ================================================================ teams

    public static List<String> teamNames() {
        if (!teamsAvailable()) return List.of();
        Object r = call(tTeamNames, null);
        List<String> out = new ArrayList<>();
        if (r instanceof Collection<?> c) for (Object o : c) if (o != null) out.add(o.toString());
        return out;
    }

    /** VexBot's canonical spelling of an existing team name, or null if the team does not exist. */
    public static String canonicalTeam(String name) {
        if (!teamsAvailable() || name == null) return null;
        if (!Boolean.TRUE.equals(call(tExists, null, name))) return null;
        Object c = call(tCanonical, null, name);
        return c == null ? name : c.toString();
    }

    public static boolean createTeam(String name) {
        if (!teamsAvailable()) return false;
        return call(tGetOrCreate, null, name) != null;
    }

    public static List<String> teamBots(String team) {
        if (!teamsAvailable()) return List.of();
        Object t = call(tGet, null, team);
        if (t == null) return List.of();
        Object r = call(btGetBotNames, t);
        List<String> out = new ArrayList<>();
        if (r instanceof Collection<?> c) for (Object o : c) if (o != null) out.add(o.toString());
        return out;
    }

    /** Name of the bot's team, or null. */
    public static String teamOf(String bot) {
        if (!teamsAvailable() || bot == null) return null;
        Object t = call(tGetTeamForBot, null, bot);
        if (t == null) return null;
        for (String name : teamNames()) {
            Object other = call(tGet, null, name);
            if (other == t) return name;
        }
        return null;
    }

    public static int addBotsToTeam(String team, Collection<String> bots) {
        if (!teamsAvailable() || bots.isEmpty()) return 0;
        Object r = call(tAddBots, null, team, new ArrayList<>(bots));
        return r instanceof Integer i ? i : 0;
    }

    public static boolean allied(String botA, String botB) {
        if (!teamsAvailable() || tIsAllied == null) return false;
        return Boolean.TRUE.equals(call(tIsAllied, null, botA, botB));
    }

    /**
     * Who counts as an enemy for this bot: follows its team's own targetPlayers / targetBots /
     * targetMobs flags (mobs only when the bot has no team).
     */
    public static Predicate<LivingEntity> enemyFilter(MinecraftServer server, ServerPlayerEntity bot) {
        String myName = bot.getNameForScoreboard();
        String team = teamOf(myName);
        boolean players = false, bots = false, mobs = true;
        if (team != null) {
            Object t = call(tGet, null, team);
            if (t != null) {
                players = readFlag(fTargetPlayers, t, false);
                bots = readFlag(fTargetBots, t, false);
                mobs = readFlag(fTargetMobs, t, true);
            }
        }
        final boolean fPlayers = players, fBots = bots, fMobs = mobs;
        final String fTeam = team;
        return e -> {
            if (e instanceof ServerPlayerEntity sp) {
                String n = sp.getNameForScoreboard();
                if (n.equalsIgnoreCase(myName)) return false;
                if (isBot(server, n)) {
                    if (!fBots) return false;
                    String other = teamOf(n);
                    if (fTeam != null && fTeam.equalsIgnoreCase(other)) return false;
                    return !allied(myName, n);
                }
                return fPlayers;
            }
            return fMobs && e instanceof Monster;
        };
    }

    private static boolean readFlag(Field f, Object target, boolean fallback) {
        if (f == null) return fallback;
        try {
            return f.getBoolean(target);
        } catch (IllegalAccessException | RuntimeException e) {
            return fallback;
        }
    }

    // ================================================================ reflection plumbing

    private static Object call(Method m, Object target, Object... args) {
        if (m == null) return null;
        try {
            return m.invoke(target, args);
        } catch (InvocationTargetException e) {
            warnOnce(m.getName(), e.getCause());
        } catch (ReflectiveOperationException | RuntimeException e) {
            warnOnce(m.getName(), e);
        }
        return null;
    }

    private static void warnOnce(String method, Throwable t) {
        if (warned.add(method)) {
            VexMountInitializer.LOG.warn("[VexMount] VexBot call {} threw {}; further failures of this call are not logged.", method, t);
        }
    }
}
