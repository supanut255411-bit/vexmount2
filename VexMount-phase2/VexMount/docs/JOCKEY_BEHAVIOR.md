# Jockey behaviour and configuration

## Potion use while riding
VexBot crouches to use a potion and a crouching rider is dismounted by the game. VexMount cannot change
VexBot's potion code, so it handles the result:

1. Once per tick, per mount, it compares the real passengers with the tracked ones (one cheap comparison).
2. When a living bot left on its own, its seat is **reserved** (nobody else can take it, capacity counts it),
   the mount holds still (its AI stays off) and its current objective is saved.
3. The bot returns to **the same mount** once it has stopped crouching/using an item plus
   `jockey.potionSettleTicks`. If the mount is far, the *mount* goes to the bot (`horse.followDistance`).
4. Repeats back off: each extra dismount adds `potionBackoffTicksPerRepeat`. More than
   `maxPotionDismountsPerWindow` in 600 ticks and the bot is left on foot (no loop).
5. Dropped from an airborne Happy Ghast: remount immediately (the bot is still beside it) and fall damage is
   suppressed during the retrieval.
6. Waiting: if the mount is unloaded the reservation waits; it is released when the mount dies, the rider dies,
   goes to another dimension/vehicle, is farther than `horse.maxJockeyDistance`, or after
   `jockey.reservationTimeoutTicks`.
7. VexBot's target and combat state are never read-modified: nothing is reset. The mount's saved objective is
   restored after the remount.

## Staying mounted
Reaching a goal never dismounts. In combat the mount closes in (`horse.targetApproachDistance`) and keeps
tracking the target while the bot fights from the saddle. `jockey.dismountMode`:

- `TACTICAL` (default): dismount only if the target cannot be reached from the saddle (height difference for
  `unreachableTicksBeforeDismount`), the mount has no route, the mount's health is under
  `mountCriticalHealthFraction`, a ranged bot's line of sight stays blocked for 2 s, or a non-steering seat has an
  enemy adjacent. At most `maxTacticalDismountsPerWindow` per `tacticalDismountWindowTicks`, then the bot stays
  mounted; each dismount lengthens the remount cooldown.
- `NEVER`: never dismount on its own. `ALWAYS_IN_RANGE`: the old behaviour.
`autoDismount=false` also forces NEVER. A Happy Ghast pilot never dismounts for combat.

## When the jockey dies
The mount is registered (managed), made persistent (no despawn) and protected from `Entity.discard()` by one
narrow mixin; real death, chunk unload and dimension change are untouched. Equipment, health and appearance are
never modified. Its objective is cleared and its own AI is given back, so it stays as a normal living entity.
Only VexMount's own `despawn` command and rollbacks may discard it.

## config/vexmount.json
Top level: `maxManagedMounts`, `spawnBatchSize`, `spawnDelayTicks`, `defaultMobMassSpawnAmount`,
`happyGhastDefaultCapacity`, `aiUpdateInterval`, `navUpdateInterval`, `maxPathsPerTick`, `stuckThresholdTicks`,
`mountRecovery`, `autoDismount`, `autoRemount`, `defaultFormationSpacing`, `persistCustomization`, `debug`.

`horse` (horse, donkey, mule, skeleton_horse, zombie_horse; donkey/mule are 0.73x and undead horses 0.93x speed):
`movementSpeed`, `maxHealth`, `jumpStrength`, `jumpImpulse`, `acceleration`, `deceleration`, `turnRateDegPerTick`,
`followDistance`, `targetApproachDistance`, `mountCooldownTicks`, `dismountCooldownTicks`, `combatMovement`
(AGGRESSIVE | BALANCED | DEFENSIVE | KITE), `requireSaddle`, `allowBabies`, `allowedTeams`, `staminaEnabled`,
`staminaTicks`, `exhaustedSpeedFraction`, `staminaRegenPerTick`, `avoidanceLookAhead`, `avoidanceHoldTicks`,
`maxJockeyDistance`.

`jockey`: `dismountMode`, `potionSettleTicks`, `potionBackoffTicksPerRepeat`, `maxPotionDismountsPerWindow`,
`reservationTimeoutTicks`, `tacticalDismountWindowTicks`, `maxTacticalDismountsPerWindow`,
`unreachableTicksBeforeDismount`, `mountCriticalHealthFraction`.

Horse variables apply to the horse family only; other mounts use fixed defaults. Values are clamped on load
and the normalized file is written back. Changes apply after a restart.
