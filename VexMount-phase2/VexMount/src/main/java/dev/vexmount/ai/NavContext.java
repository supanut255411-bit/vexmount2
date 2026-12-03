package dev.vexmount.ai;

import dev.vexmount.mount.MountProfile;
import net.minecraft.entity.Entity;
import net.minecraft.server.world.ServerWorld;

public record NavContext(ServerWorld world, Entity mount, MountBrain brain, MountProfile profile, long tick) {}
