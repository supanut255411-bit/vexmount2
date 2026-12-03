package dev.vexmount.ai;

import dev.vexmount.integration.VexBotIntegration;
import dev.vexmount.util.Compat;
import net.minecraft.entity.LivingEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;

import java.util.function.Predicate;

/** Nearest enemy of a bot, using the enemy rules of the bot's own VexBot team (never changes VexBot's targets). */
public final class TargetFinder {
    private TargetFinder() {}

    public static LivingEntity find(MinecraftServer server, ServerPlayerEntity bot, double range) {
        ServerWorld w = Compat.worldOf(bot);
        Predicate<LivingEntity> enemy = VexBotIntegration.enemyFilter(server, bot);
        LivingEntity best = null;
        double bestD = Double.MAX_VALUE;
        for (LivingEntity e : w.getEntitiesByClass(LivingEntity.class, bot.getBoundingBox().expand(range),
                x -> x != bot && x.isAlive() && enemy.test(x))) {
            double d = e.squaredDistanceTo(bot);
            if (d < bestD) {
                bestD = d;
                best = e;
            }
        }
        return best;
    }
}
