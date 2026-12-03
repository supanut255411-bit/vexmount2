# VexBot integration notes

## What was inspected

`VexBot-3.2.5-Source-Reconstruction.zip` contains **no implementation**: 575 empty class shells, a
`javap -p -s` member listing (`reference/CLASS_MEMBER_SIGNATURES.txt`), a class inventory and a resource
inventory. Its own README says the Java files are structural placeholders. Everything below comes from
those signatures; method bodies were never available, so runtime behavior is unverified.

## Public surface that exists (verified in the signatures)

`vexbot.api.VexBotApi` (public static):

- `resolveBot(MinecraftServer, String) -> ServerPlayerEntity`
- `listBots() -> List<String>`
- `isBot(MinecraftServer, String) -> boolean`
- `spawnBot(MinecraftServer, String, Vec3d, float, String) -> boolean`
- `despawnBot(MinecraftServer, String) -> boolean`
- `applyKitId(MinecraftServer, ServerPlayerEntity, String) -> boolean`
- also `decodeKitId`, `giveRandomGear`, `hunt`, `lookAt`, `clearLookAt`, `isPracticeBot`

`vexbot.api.VexBotEvents`: `registerDeathListener(PlayerDeathListener)` only.

`vexbot.command.VexBotCommand`: `public static register()` and `public static tree() ->
LiteralArgumentBuilder<ServerCommandSource>`; the tree is registered through a dispatcher callback.

Bots are real `ServerPlayerEntity` instances (`vexbot.fakeplayer.bot.*`), identified by name.

## What does not exist

- No extension/mount API. `vexbot.extensions.ExtensionPuller` only downloads and installs add-on jars.
- No team methods in `VexBotApi`, but `vexbot.team.TeamManager` is public and Phase 2 uses it (by reflection, verified at startup): `exists`, `get`, `teamNames`, `canonicalName`, `addBotsToTeam`, `getTeamForBot`, `getOrCreate`, `isAlliedWithBot`, plus `BotTeam.getBotNames()` and the `targetPlayers`/`targetBots`/`targetMobs` flags (used as the enemy rules for riding decisions). VexBot's own mass-spawn code is private, so VexMount spawns through `VexBotApi.spawnBot` and joins teams itself; bot names are generated (`<team>_<n>`), not taken from the team's name pool.

## Decisions

1. **Commands:** VexMount registers in a Fabric command-registration phase ordered after the default
   phase, looks up the existing `vexbot` node and calls `addChild` with its own `vexmount` node. It never
   creates a root literal, so VexBot's node (and any requirement on it) is untouched, and nothing exists
   if VexBot is missing. Permissions are inherited because Brigadier checks the parent's requirement first.
2. **API access:** reflection with startup verification instead of a compile dependency. VexBot's license
   on Modrinth is listed as ARR while its `fabric.mod.json` says MIT, so VexMount avoids shipping or
   compiling against its code. Status `MISSING`/`INCOMPATIBLE` disables VexBot-dependent features with a
   logged error and a message in commands.
3. **Identity:** bots are tracked by name (what `VexBotApi` uses); mounts by UUID plus a short id (`m1`...).
4. **Truth source:** the entity's real passenger list. Reconcile rebuilds VexMount's ordered list from it.

## Overlap risks to check in game before Phase 2

VexBot already ships its own vehicle code, visible in the signatures:

- `vexbot.bot.ai.BoatTravelController` (phases PLACE, MOUNT, DRIVE, BREAK, PICKUP) and
  `vexbot.fakeplayer.mixin.AbstractBoatMixin` (`botControlBoat`) already let a bot place, ride and drive
  boats.
- `vexbot.bot.ai.CartController` (minecarts), `ElytraFollowController`, and a `follow` system in `BotManager`.

The spec requires one controller per vehicle at a time. Before VexMount drives any boat or minecart it
must be established how VexBot's controllers pick up a bot that is already seated, and VexMount needs a
way to keep them off vehicles it manages. That cannot be settled from signatures alone.
