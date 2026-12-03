# Command reference

All commands start with `/vexbot vexmount`. `<bot>` = VexBot bot name, `<mount-id>` = id from `list` (`m1`, ...),
`<mob>`/`<rideable>` = a registered mount name without namespace (`horse`, `camel`, `happy_ghast`, `oak_boat`, `minecart`, ...),
`<kit>` = a VexBot kit name passed straight to VexBot.

Generated from the in-game help table (`help [page]` shows the same list).

| Command | Effect |
|---|---|
| `help [page]` | Show this list. |
| `status` | Integration status, totals, jobs, measured cost. |
| `list` | All managed mounts. |
| `inspect <bot>` | Riding state of one bot. |
| `inspect mount <mount-id>` | Details of one mount. |
| `spawn <bot> <mob> [kit]` | Spawn a NEW bot already riding a new mob. |
| `spawn team <team> <mob> [kit]` | Spawn one new bot into a team, riding a mob. |
| `spawn random <team> [kit]` | Spawn one new bot into a team on a random fitting mount. |
| `mob massspawn <mob> [amount]` | Spawn many unmanned rideable mobs here. |
| `massspawn <bots> <mob> <kit>` | Spawn bots, each batch riding mobs, here. |
| `team <team> massspawn <bots> <mob> <kit>` | Same, into a team. |
| `team massspawn <team> <amount> <kit> <x> <y> <z> <mob>` | Team mass spawn at a position. |
| `team <team> ride <rideable>` | Put every unmounted team member on a new <rideable>. |
| `team mount <team> <mob>` | Same as team <team> ride. |
| `team dismount <team>` | Dismount the team (flyers land first). |
| `team regroup <team>` | Mounts gather around you in the team's formation. |
| `team stop <team>` | Halt the team's mounts. |
| `team formation <team> <formation>` | Set the team formation. |
| `team status <team>` | Team totals, mounts, objective, formation. |
| `team inspect <team>` | Every member's mount and riding state. |
| `mount <bot> <mob>` | Give an EXISTING bot a new mount. |
| `assign <bot> <mob>` | Seat an existing bot on the nearest free <mob>. |
| `assign team <team> <mob>` | Same for the whole team. |
| `replace <bot> <mob>` | Swap a bot's mount for a new <mob>. |
| `respawn <bot>` | Replace a bot's mount with a fresh one of the same type. |
| `dismount <bot>` | Take a bot off its mount. |
| `dismount team <team>` | Same as team dismount. |
| `despawn <mount-id>` | Remove a mount (passengers dismounted). |
| `goto <mount-id> <x> <y> <z>` | Send one mount somewhere. |
| `goto team <team> <x> <y> <z>` | Send a whole team (formation applies). |
| `capacity <mount-id> <1-4>` | Set a mount's capacity. |
| `capacity status <mount-id>` | Capacity and occupancy. |
| `passenger list <mount-id>` | Passengers in seat order. |
| `passenger add <mount-id> <bot>` | Seat a nearby bot. |
| `passenger remove <mount-id> <bot>` | Dismount one passenger. |
| `passenger clear <mount-id>` | Dismount everyone. |
| `passenger seat <mount-id> <bot> <seat>` | Move a passenger to another seat. |
| `happy_ghast capacity <1-4>` | Default capacity for new Happy Ghasts. |
| `happy_ghast capacity status` | Default plus each Happy Ghast. |
| `happy_ghast capacity <mount-id> <1-4>` | Capacity of one Happy Ghast. |
| `happy_ghast pilot auto` | Re-check every Happy Ghast's pilot now. |
| `happy_ghast pilot <mount-id> <bot>` | Make a passenger the pilot. |
| `happy_ghast pilot status <mount-id>` | Current pilot and state. |
| `happy_ghast pilot replace <mount-id> <bot>` | Bring a bot aboard and make it pilot. |
| `happy_ghast harness <mount-id> <color>` | Change the harness color. |
| `happy_ghast harness status <mount-id>` | Harness color and item. |
| `happy_ghast harness clear <mount-id>` | Remove the harness (needs no riders). |
| `happy_ghast harness team <team> <color>` | Harness color for a team's Happy Ghasts. |
| `formation list` | Formation types. |
| `formation set <team> <formation>` | Set a team's formation. |
| `formation spacing <team> <distance>` | Spacing between mounts. |
| `formation rotate <team>` | Rotate the formation 90 degrees. |
| `formation reset <team>` | Back to defaults. |
| `formation status <team>` | Formation, spacing, rotation, objective. |
| `armor <bot> <armor>` | Horse armor for the bot's mount. |
| `armor team <team> <armor>` | Armor for a team's horses. |
| `armor clear <bot>` | Remove armor. |
| `color <bot> <color>` | Horse coat or Happy Ghast harness color. |
| `color team <team> <color>` | Color for a team's mounts. |
| `variant <bot> <variant>` | Horse marking, or leather_<dye>. |
| `customize <bot>` | What can be customized on the bot's mount. |
| `appearance <bot>` | Saved appearance. |
| `equipment <bot>` | Real equipment on the mount. |
| `randomize <bot>` | Random valid look. |
| `randomize team <team>` | Random looks for a team. |
| `ai status` | Riding states, reservations, auto dismount/remount counts. |
| `navigation status` | Goals, paths, stuck recoveries. |
| `performance status` | TPS, MSPT, memory, VexMount cost. |
| `performance profile` | Per-section timing (then resets). |
| `debug <bot>` | Everything about one bot's riding. |
| `debug mount <mount-id>` | Everything about one mount. |

## Notes

- `spawn`, `spawn team`, `spawn random`, `massspawn`, `team <team> massspawn`, `team massspawn` create NEW bots through VexBot and seat them on NEW mounts; mount count follows seat capacity (100 bots on 4-seat Happy Ghasts = 25 ghasts), in batches across ticks, with a summary at the end.
- `mob massspawn` spawns unmanned, saddled/harnessed mounts you can later `assign` bots to.
- `mount`, `assign`, `replace`, `respawn`, `team <team> ride`, `team mount` give EXISTING bots rides.
- `goto` and `team regroup` give mounts objectives; a team objective positions each mount in the team formation (`formation set`).
- Capacity above a vehicle's native seats is rejected; lowering capacity never ejects riders.
- Re-seating is refused for airborne flyers (it would drop riders). `team dismount` lands flyers first.
- Team commands need VexBot's team API (`status` shows whether it was found).
- Customization is validated per mount type: horses take armor/coat/markings/leather dye; Happy Ghasts take harness colors; other mounts report why nothing applies.
