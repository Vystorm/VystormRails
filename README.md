# Vystorm Rails

## Freight (1.16.0)

A rail sign `[Rails]` / `freight` / `load|unload|both` / `3` makes chest and hopper minecarts stop and move items to or from the container next to the rail.

## Scheduled train lines (1.13.0)

Create a repeating line over existing named station signs:

```text
/rails line create commuter 300 Central@0|Mine@90|Harbor@210
/rails line show commuter
/rails line assign commuter
/rails departures Central
/rails line stop
/rails line delete commuter
```

`assign` and `stop` apply to the leading cart you ride or target, subject to existing cart ownership and `vystormrails.train`. Only the line owner or `vystormrails.admin` can delete a definition. `/rails line list` lists the world's lines. Station names may contain spaces; `|` separates stops and the final `@` introduces an offset in seconds.

Each line has 2–16 distinct ordered stations and a repeating period of 30–86,400 seconds. Offsets must increase and remain within the period. Departure slots are anchored to the Unix clock: a late cart waits for the next available slot, respects the station sign's minimum dwell, then targets the next stop and loops. `/rails departures [station]` is a chat station timetable showing scheduled departures, not a live arrival estimate; since 1.23.0 the Rails menu shows the same departures for the selected station (in the chest map: right-click a station). It does not spawn trains or guarantee that disconnected tracks form a route; the existing sign/router network still handles movement. Free platforms (1.27.0): when its stop is over, a cart waits while another cart still stands at the station it heads for next and shows "Waiting: platform NAME is taken" to its riders; after `stations.max-platform-wait-seconds` (default 60) it leaves anyway, and two carts waiting for each other never block each other (`stations.wait-for-free-platform`).

Definitions persist atomically in `lines.yml` (16 per owner, 128 total); the world's UUID scopes its names. Cart bindings and station deadlines persist in entity data and are restored when entities load. Missing/deleted stations or invalid saved lines stop and unbind the cart. Since 1.27.0 carts on a line keep running when no player is near: the chunk of each line cart (and of every cart of its train) and the chunk it heads into stay loaded, also after a restart (`kept-chunks.yml`); `lines.keep-chunks-loaded` switches this off, `lines.max-kept-carts` (default 16) limits it. Riders see "Next stop: NAME" in the action bar when a line cart leaves a station (`lines.announce-next-stop`). Corrupt timetable files are preserved and disable only the new timetable service.

**Minecarts that are worth building rails for.** Faster tracks, stations, destinations, switches, trains and auto-routing – with blocks and signs, no extra plugins besides Vystorm Core.

- **Speed blocks:** the block under the rail sets the top speed – copper 58 km/h, gold 86 km/h, diamond 108 km/h, soul sand slows down. All in `config.yml`.
- **Safe at speed:** carts brake before curves, slopes and track ends so they don't derail.
- **Cart blocks** (all switchable in `config.yml`):
  - **Ice** keeps carts sliding off the track – steer with A/D, brake with S. **Honey** catches them.
  - **Jump:** the last rail on a slime block is a ramp – the faster, the further.
  - **Bounce:** a slime block behind the track end sends carts back.
  - **Shift:** a slime block beside the rail moves the cart onto the parallel track on the other side.
  - **Spin:** a rail on magma spins the cart once and sends it back.
  - **Elevator:** a scaffolding column at the end of the track lifts the cart to the track at its top (or lowers it).
  - **Lava boat:** carts swim on lava, W/A/S/D like a boat – nobody burns.
  - **Signal:** a rail on a redstone lamp holds carts while the lamp is powered or another cart is on the next 8 rails ahead – carts on one track no longer run into each other.
- **Signs** (line 1 `[rails]`, two blocks below the rail or on the side of the block carrying it):
  - `station` – line 3 seconds (default 5), line 4 departure direction and name: `e Farm`
  - `speed` – line 3 `0.8` or `60km/h`, `reset` for the default
  - `dest` – line 3 destination for every cart passing
  - `switch` – lines 3–4 `Farm:e, Mine:n`, `*:s` for everyone else
  - `collect` – empty carts go back to their owner
- **Destinations:** `/rails dest Farm` and every switch on the way sends your cart there.
- **Trains:** right-click a cart with a chain, then the next cart – coupled. Up to 8 carts run as one train: the front cart drives (powered rails, speed blocks, stations, signals, braking before curves), the others follow at a fixed distance and are pushed along when you push the last one. Sneak + right-click with the chain (or `/rails uncouple`) uncouples. Works with every cart type – a chest-cart freight train or a passenger train for your friends. Couplings are saved on the carts and survive restarts.
- **Auto-routing:** with a destination set, your cart finds the way by itself – every junction without a switch sign (a plain rail with three or four rails leading to it) is set to the shortest way to your station as the cart arrives. No sign building needed; `switch` signs still win where you placed them. The route follows the real track as far as it is loaded and heads the right way beyond.
- **Travel to a player:** sneak + right-click a player (Vystorm Core player menu) → *Travel to …* makes the station closest to them your destination.
- **Network map:** `/rails map` shows rails, stations and you as a chest menu – zoom, scroll, click a station to travel there. Works without a resource pack.
- **Riding:** speedometer, destination and distance to it in the action bar, a title on arrival at the destination station, mobs are pushed off the track, ridden carts pass through players, empty carts no longer pick up mobs.
- **No clutter:** leaving or breaking your cart puts it straight back into your inventory.
- **Vanilla stays vanilla:** powered rails launch, activator rails eject, hoppers load – Rails does not duplicate them.
- Texts in 16 languages: English, German, French, Spanish, Italian, Brazilian Portuguese, Russian, Simplified Chinese, Dutch, Polish, Indonesian, Japanese, Korean, Turkish, Vietnamese and Greek (`lang/*.yml`). `config.yml` is editable in game with `/vadmin config`.
- Tested on Paper and Purpur 26.2, Paper 1.20.6, Spigot 26.2 and Folia 26.3. Plugin bytecode requires Java 21+; use the Java version required by your server (Java 25 for current Paper). Needs [Vystorm Core](https://www.spigotmc.org/resources/139848/) 0.91.0+ (free).

## Area flags

With Vystorm Core 0.74.0 or newer and Vystorm Protect, open **Plugins** in the Protect area menu to control these features locally. Global configuration switches still apply. Rails needs Core 0.91.0 or newer.

| Flag | What denying it switches off |
| --- | --- |
| `cart-blocks` | Jump, bounce, shift, spin, elevators, floating, signals, sliding and steering |
| `rail-signs` | Signs acting on passing carts |
| `rail-routing` | Setting junctions for passing carts, including signed switches |
| `rail-speed` | Speed blocks and automatic braking before curves, slopes and track ends |
| `cart-collisions` | Rails overrides for collisions with players and mobs |
| `cart-return` | Inventory return when a player exits or breaks a cart |
| `trains` | Coupling carts into a train |
| `freight` | Loading and unloading at freight stops |
| `fares` | Charging the rider when leaving a fare station |

## Feature switches (1.21.0)

Every feature has its own on/off switch in `config.yml`, listed with a one-line description in all eight languages in `/vadmin features`. Changes apply at once; only `tutorial.enabled` needs a restart. Core adds new switches to an existing `config.yml` with their comments; a missing switch counts as on.

- New in 1.21.0: `speed-blocks.enabled`, one switch per cart block (`cart-blocks.slide|jump|bounce|shift|spin|elevator|float|signal.enabled`; the word `none` and empty lists keep their meaning), `signs.enabled`, `destinations.enabled`, `map.enabled`, `stations.enabled`, `favorites.enabled`, `lines.enabled`, `info.enabled` (`/rails info`, `/rails blocks`), `tutorial.enabled`.
- New in 1.22.0: `rankings.enabled` (the rankings `rails:distance` and `rails:trips` and the counting for them, see below).
- Already there: `cart-blocks.steer.enabled`, `trains.enabled`, `routing.enabled`, `fares.enabled`, `freight.enabled` and the top-level `speedometer`.
- Older keys keep their names and now also show in `/vadmin features`: `speed.slow-before-curves`, `collisions.push-mobs`, `collisions.pass-through-players`, `collisions.empty-carts-pick-up-mobs`, `pickup.on-exit`, `pickup.on-break`, `arrival.title`, `arrival.clear-destination`, `routing.player-menu`, `cart-blocks.spin.reverse`, `cart-blocks.float.visual-fire`.

A command of a switched-off feature answers "This feature is switched off on this server."; it disappears from tab completion and help at once and comes back when the switch is on again. Saved stations, lines, favorites, fares and destinations stay.

## Placeholders (1.21.0)

With Vystorm Core 0.65.0 the plugin registers the namespace `rails`: `destination`, `speed_kmh`, `max_kmh`, `destination_distance`, `riding`, `ticket_remaining`, `has_ticket`, `favorites_count`, `stations_count`, `nearest_station`, `fare` (with a station name as argument), and since 1.27.0 `trip_seconds` and `trip_time` (time since the player got into the cart, `m:ss`; empty when not riding). Each works as `%vystorm_rails_<key>%` (also through PlaceholderAPI) and as `{rails:<key>}` in Vystorm texts; `/vadmin placeholders rails` lists them. Examples: `%vystorm_rails_speed_kmh%` and `%vystorm_rails_fare_central%`. A value of a switched-off feature is empty. All values answer on the server thread only.

## Rankings (1.22.0)

With Vystorm Core 0.67.0 or newer the plugin offers two rankings that Vystorm Boards 1.21.0 or newer can show on a board and that every text with Vystorm placeholders can use. Both list offline players too and never show where a player rode.

| Source id | Counts |
| --- | --- |
| `rails:distance` | Blocks the player has ridden in a minecart with a destination or on a line, shown as `850 m` or `1.25 km` |
| `rails:trips` | Minecart rides of at least 16 blocks; a ride ends when the player leaves the cart |

Counting starts with 1.22.0. The counts and the players' last known names are kept in `plugins/VystormRails/riders.yml`, written at most once a minute and when the server stops; older versions of the plugin ignore the file. A jump of more than 8 blocks between two cart moves (a teleport) is not counted. Distance counts only while the cart has a destination (a destination sign, the station menu or a rider's chosen destination) or runs on a train line, so riding a loop without a destination fills no ranking; such a ride still counts for `rails:trips`.

Placeholders (`<key>` is `distance` or `trips`, `<n>` is 1 to 100): `%vystorm_rails_top_<key>_<n>_name%`, `%vystorm_rails_top_<key>_<n>_value%`, `%vystorm_rails_top_<key>_<n>_raw%`, `%vystorm_rails_top_<key>_<n>_uuid%`, and for the viewer `%vystorm_rails_rank_<key>%` and `%vystorm_rails_value_<key>%`. Short form in Vystorm texts: `{rails:top_distance:1:name}`, `{rails:rank_trips}`. A board in Vystorm Boards:

```yaml
elements:
  - {type: text, text: "<gold>Longest distance by cart", x: 16, y: 12, size: 22}
  - {type: top, source: "rails:distance", x: 16, y: 48, rows: 10}
```

`rankings.enabled: false` removes both rankings at the next `/rails reload` and stops counting; the counts already kept stay. `/vadmin placeholders rankings rails` lists them. On a Core older than 0.67.0 the plugin runs as before and offers no rankings; it still needs Vystorm Core 0.65.0 or newer.

## Commands and permissions

All Rails commands require `vystormrails.use`. The English root aliases are `/vrails` and `/cart`. Core also provides localized names and help. The full command tree is available with Core installed.

| Command | Action and additional requirements |
|---|---|
| `/rails` or `/rails map` | Open the network menu in your current world. |
| `/rails help` | Show available commands and usage. |
| `/rails dest [NAME\|clear]` | your destination |
| `/rails destination [NAME\|clear]` | Alias for `/rails dest`. |
| `/rails stations [SEARCH]` | the ten nearest matching known named stations in your world, with horizontal straight-line distance and XYZ coordinates (`vystormrails.use`); partial name search ignores case |
| `/rails favorite NAME` | save a known named station as a personal favorite (`vystormrails.use`) |
| `/rails favorites` | Open your personal favorites for this world. |
| `/rails line [list]` or `/rails line show ID` | Show all timetables in this world or one line. |
| `/rails line create ID CYCLE Station@OFFSET\|Station@OFFSET` | Create a repeating timetable. Requires `vystormrails.train`. Station names can contain spaces. Use `/rails line create` without arguments for the menu editor. |
| `/rails line assign ID` or `/rails line stop` | Assign or stop service on the leading cart you ride or target. Requires `vystormrails.train` and cart ownership or `vystormrails.admin`. |
| `/rails line delete ID` | Confirm deletion of the timetable and stop its loaded carts. Line owner or `vystormrails.admin`. |
| `/rails departures [STATION]` | Show scheduled departures, soonest first. Omit the station for the nearest one. |
| `/rails ticket [buy]` | Check your day ticket, or confirm a purchase that adds 24 hours. Requires `vystormrails.ticket`. |
| `/rails fare [STATION] [AMOUNT\|off]` | List fares, inspect a station, set its price or clear it. Requires `vystormrails.fare`. |
| `/rails info` | speed, top speed, destination, owner and train length of your cart |
| `/rails blocks` | which blocks under and beside the rails do what on this server |
| `/rails uncouple` | uncouple the cart you ride or look at from its train (`vystormrails.train`) |
| `/rails reload` | reload `config.yml` (`vystormrails.admin`, op) |
| `vystormrails.use` | ride with the improvements (default: everyone) |
| `vystormrails.sign` | create `[rails]` signs (op) |
| `vystormrails.train` | couple carts into trains with a chain, uncouple them (default: everyone) |

**Panel controls.** Search or select a station in the Stations tab. Use the labeled buttons to set a destination, save a favorite, edit a fare or buy a ticket. Favorites has a Remove button. Lines opens a timetable editor for players with train permission. Hub returns to `/vmenu`.

**Chest controls.** Left-click a map station to set your destination. Right-click it for details. A cell shared by several named stations opens a picker. The Stations button opens a searchable directory. Back restores your map view. The departure board has page controls. In Favorites, left-click a name to set your destination or right-click to confirm removal.

The station directory also includes known stations in unloaded chunks; it uses the learned network, without scanning undiscovered tracks. German: `/rails bahnhoefe`, Chinese: `/rails 车站`. Narrow the results with a search (spaces allowed), then use `/rails dest NAME` to travel.

Favorite icons also show horizontal straight-line distance and coordinates for the nearest known station of that name, sampled when the menu opens or refreshes. This uses the learned network without loading chunks; it is not rail-route distance.

Favorites are saved in player data, separately per world, across reconnects and restarts. Names with spaces work; duplicates ignore case. Unknown or renamed stations cannot be selected, but stay removable. German: `/rails favorit` and `/rails favoriten`; Chinese: `/rails 收藏` and `/rails 收藏夹`. Selecting a favorite sets the normal rail destination; it does not teleport.

`favorites.max-per-world` defaults to 18 (0–54) and is added to existing configs. Set 0 to prevent additions. Lowering the limit keeps existing favorites usable and removable.

## Configuration (new in 1.4.0)

```yaml
trains:
  enabled: true
  coupler: "*CHAIN"       # item to couple with; *NAME = every item ending in NAME (iron and copper chains)
  spacing: 1.6            # blocks from cart centre to cart centre
  couple-distance: 3      # how close the two carts must be when coupling
  break-distance: 6       # a coupling breaks beyond this (derailed carts)
  max-length: 8
routing:
  enabled: true           # carts with a destination set junctions without switch sign themselves
  search-limit: 4000      # rails searched per junction at most
  player-menu: true       # "Travel to" entry in the Vystorm Core player menu
```

Trains ignore the jump, bounce, shift, spin, elevator and lava-boat blocks – those stay single-cart fun.

## Building

```bash
./gradlew build -PvystormCoreJar=/path/to/Vystorm_Core.jar
```

The jar is `build/libs/VystormRails-<version>.jar`.

## Compatibility

On Paper 1.20.6, W/A/S/D steering on ice and lava is unavailable because the player input API is missing. Ice sliding, lava floating and heat protection still work. Lava carts retain vanilla flames; `float.visual-fire: false` requires the newer TriState API. Each limitation is logged once on startup. Materials absent on the server are skipped. All other features remain available, including chest menus, stations, trains, routing and favorites.

Build with JDK 25; all source sets target Java 21. The `modern` source set contains newer API adapters and is included in the same jar. `check` runs `compat1206` against the local Paper 1.20.6 libraries (default: `<home>/source/tools/smoke-1206/libraries`; override with `-Ppaper1206Libraries=/path/to/libraries`). These libraries are also required by the isolated compatibility test. No server is started.

## License

Copyright (c) 2026 Esoren / Vystorm

Versions after 1.19.0 are licensed under the GNU General Public License v3.0 (GPL-3.0), see [LICENSE](LICENSE).
Version 1.19.0 and earlier were released under the MIT License ([LICENSE-MIT-until-1.19.0.txt](LICENSE-MIT-until-1.19.0.txt)) and stay available under those terms.

## Support

Questions, bug reports and update news: [Vystorm Discord](https://discord.gg/U9DK6Huv7z)
