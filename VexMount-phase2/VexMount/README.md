# VexMount (Phase 2)

Standalone Fabric mod (`vexmount`, Minecraft Java 1.21.11) that gives VexBot 3.2.5 bots real mounted
behaviour. Every command lives under `/vexbot vexmount`; there is no `/vexmount` root.

> **Status: written, not compiled, not run.** The authoring environment had no JDK compiler, Gradle or
> network. The only checks performed were brace/paren balance, package paths, and a cross-reference scan
> of calls between VexMount's own classes. Treat the first build as the first real test.

## What is in this build

| Area | State |
|---|---|
| All commands from the spec, plus `team <team> ride <rideable>`, `mob massspawn`, `massspawn`, `team <team> massspawn`, `goto` | written (see docs/COMMANDS.md) |
| `spawn` family now spawns NEW bots already riding new mobs (`mount` / `assign` / `replace` give existing bots rides) | written |
| Server-side mount driver: bots have no client, so VexMount moves the mount itself (this is what makes bot-ridden Happy Ghasts, horses, boats move) | written |
| Ground navigation (vanilla pathfinder routes + probe/sweep avoidance, step/jump, lava for striders), water, 3D flight, rail | written |
| Per-bot riding AI: stays mounted by default; tactical dismount only; rate limits; remount | written |
| Potion/crouch dismounts: seat reserved, same mount, waits for the potion, backs off, no loops | written |
| Rideables survive their jockey's death (managed + persistent + discard protection mixin) | written |
| Horse and jockey tuning in `config/vexmount.json` (30+ variables, see docs/JOCKEY_BEHAVIOR.md) | written |
| Formations (11 types incl. custom), team objectives, mixed teams, safe flyer descent before dismount | written |
| Customization (horse armor/coat/markings/leather dye, Happy Ghast harness colors), persistence | written |
| Batched spawning jobs, capacity-aware mount allocation, TPS/MSPT/profile/debug commands | written |

## Known limitations (read these)

- **Nothing is verified in game.** Movement tuning values (speeds, accelerations) are design constants.
- VexBot's source was not available (the zip holds placeholders and signatures), so the interaction with
  VexBot's own AI is untested: its boat/cart controllers, its formation orders, and its crouch-to-drink
  behaviour. VexMount reacts to what it can observe (a bot leaving its seat) rather than hooking VexBot.
- VexMount never moves bots. Dismounted bots are only reunited with mounts by moving the *mount* to them.
- Cosmetic attachments for mounts without an armor slot need a client-side renderer: not offered.
- No custom multi-seat system: capacity above a vehicle's native seats is rejected.
- Minecarts: rail following only; formation slots are skipped for them.
- Nautilus variants, camel husk, llamas and modded mounts are not registered (not verifiable here).
- Per-subcommand permissions are inherited from VexBot's `/vexbot` node.
- `kit` is passed to VexBot's `spawnBot` as given; `spawn <bot> <mob>` without a kit passes `null`.
- No benchmarks were run; the 10-1000 bot tests in the spec still need doing on a real server.

## Build

JDK 21. GitHub: push; `.github/workflows/build.yml` builds and uploads the jar. Local: `gradle build`
(no wrapper included). Jar: `build/libs/vexmount-0.2.0-phase2.jar`. Version pins in `gradle.properties`
came from a third-party snippet pack; confirm at https://fabricmc.net/develop.

## Install

`vexmount-*.jar` next to `vexbot-3.2.5+mc1.21.11.jar` and Fabric API in `mods/`. VexBot's jar is never
touched. VexMount lists VexBot as `recommends`: without it, it logs an error and registers nothing.
Config is created at `config/vexmount.json` on first start.

## First-compile friction points

These 1.21.11 (Yarn) names were written from memory and are the likeliest to need a one-line rename:

- `Entity.getEntityWorld()` (`util/Compat.java`), `Entity.startRiding(Entity, boolean)`, `Entity.move(MovementType, Vec3d)`,
  `Entity.discard()` (mixin target), `Entity.fallDistance`
- `EquipmentSlot.SADDLE` / `BODY`, `AbstractHorseEntity.setTame`, `MobEntity.setPersistent`, `EntityType.create(World, SpawnReason)`
- `EntityAttributes.MAX_HEALTH` / `JUMP_STRENGTH` (`MountSpawner`)
- `DataComponentTypes.DYED_COLOR`, `new DyedColorComponent(int)` (`CustomizationManager`)
- `EntityNavigation.findPathTo(BlockPos, int)`, `Path.getNode(int).getBlockPos()` (`GroundNavigation`)
- `World.getTopY(Heightmap.Type, int, int)`, `World.isChunkLoaded(int, int)`, `World.isSpaceEmpty(Entity, Box)`
- `AbstractRailBlock.getShapeProperty()`, `RailShape`, `PoweredRailBlock.POWERED`
- `Vec3ArgumentType.getVec3`, `ServerCommandSource.getRotation()/getWorld()/getPlayer()`, `ServerWorld.iterateEntities()`

Paste the compiler output and each is a quick fix.

## Things only an in-game test can confirm

1. A bot (a real `ServerPlayerEntity`) can be seated on each mount via `startRiding`, especially a harnessed
   Happy Ghast with 4 bots. If not, `debug mount <id>` prints why (`lastError`, saddle/harness/baby state).
2. The server-driven movement looks right (boat waterline height, horse stepping, ghast climb).
3. Entity.discard() protection actually fixes the "mount vanishes when its jockey dies" case (the cause
   could not be read from VexBot's code).
4. VexBot's crouch-to-drink is detected as `isSneaking()`/`isUsingItem()` at the moment the bot leaves.
