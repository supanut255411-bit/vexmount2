package dev.vexmount;

import dev.vexmount.command.VexMountCommand;
import dev.vexmount.config.VexMountConfig;
import dev.vexmount.integration.VexBotIntegration;
import dev.vexmount.mount.MountManager;
import dev.vexmount.mount.MountRegistry;
import dev.vexmount.perf.MountPerformance;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.util.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class VexMountInitializer implements ModInitializer {
    public static final String MOD_ID = "vexmount";
    public static final Logger LOG = LoggerFactory.getLogger("VexMount");

    /** Runs after the default phase so VexBot's /vexbot node already exists when we graft onto it. */
    private static final Identifier AFTER_VEXBOT = Identifier.of(MOD_ID, "after_vexbot");

    private static final MountManager MANAGER = new MountManager();

    public static MountManager manager() {
        return MANAGER;
    }

    @Override
    public void onInitialize() {
        VexMountConfig.load();

        CommandRegistrationCallback.EVENT.addPhaseOrdering(Event.DEFAULT_PHASE, AFTER_VEXBOT);
        CommandRegistrationCallback.EVENT.register(AFTER_VEXBOT,
                (dispatcher, registryAccess, environment) -> VexMountCommand.attach(dispatcher));

        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            VexBotIntegration.probe();
            MountRegistry.init();
            MANAGER.load(server);
            VexMountCommand.verifyAttached(server);
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(MANAGER::save);
        ServerTickEvents.START_SERVER_TICK.register(server -> MountPerformance.tickStart());
        ServerTickEvents.END_SERVER_TICK.register(MANAGER::tick);

        LOG.info("[VexMount] Loaded. Commands are available under /vexbot vexmount once VexBot is present.");
    }
}
