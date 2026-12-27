## 1.30.0 — 2026-12-27

- New languages: Dutch, Polish, Indonesian, Japanese, Korean, Turkish, Vietnamese and Greek. All texts are translated, 16 languages in total. Players get the language of their Minecraft client automatically or pick one with `/language`. Vystorm Core 0.92.0 has the same languages for its own menus and the language selection.
- The `rails:distance` statistic only counts while the cart has a destination or runs on a line.
- No fares are charged while `fares.payee` names an unknown player; the console warns about it at most once an hour.

## 1.29.0 — 2026-12-26

- Needs Vystorm Core 0.91.0 or newer.
- YAML error handling now comes from Vystorm Core: a config.yml with a typo is still left as it is, the start still falls back to config.last-good.yml and a reload keeps the settings in use. A fares.yml with a YAML error is still copied aside before anything is written again.

## 1.28.2 — 2026-12-26

- Stopping or reloading the plugin now closes every rails menu a player has open, including the station menu and the station picker, so no icon can be taken out of a menu that no longer answers clicks.
- `/rails` from the console now answers in the server's language instead of a bare English line.

## 1.28.1 — 2026-12-22

- config.yml: every setting now has a short explanation in plain English, which the config editor (/vadmin config) shows as well. No setting, default or behaviour changed, and an existing config.yml is kept as it is.

## 1.28.0 — 2026-12-20

- `/rails` menu: the long "No destination. Set one with /rails dest NAME…" line that ran over both columns is now one short line ("No destination set" or "Destination: X") with the Clear button right beside it, instead of a separate footer button.
- `/rails` menu, station details: "Set destination" comes right under the distance and position, then "Save favorite", the next departures and the day ticket; "Remove favorite" and the admin "Edit fare" come last.
- `/rails` menu, bottom bar: Favorites (or Stations) first, then Lines, Refresh and the main-menu Hub last; every button has an icon, and the labels are short enough not to be cut in any language.
- Shorter captions: "Fare" and "Day ticket" in the ticket box, "Position" instead of "Coordinates", and the map zoom list reads "1 field = 8 blocks" without repeating "Zoom".
- Requires Vystorm Core 0.88.0 or newer.

## 1.27.1 — 2026-12-17

- Inside: the code is split into smaller parts by feature, the way Vystorm Core is. Commands, permissions, configs and saved data stay exactly the same.
- Requires Vystorm Core 0.88.0 or newer.

## 1.27.0 — 2026-12-16

- Runs on Folia. Station stops, trains, cart blocks, the speedometer, timetables and the map survey each work on the thread of the cart, player or chunk concerned. Paper, Purpur and Spigot work as before. On Folia, auto-routing, signals and the free-platform check look only as far as the region the cart is in, like at the edge of loaded track.
- Requires Vystorm Core 0.88.0 or newer.
- Free platforms (`stations.wait-for-free-platform`, on): a cart whose stop is over waits while another cart still stands at the station it heads for ("Waiting: platform X is taken" in the action bar). Two carts that wait for each other never block: one of them goes first, and no cart waits longer than `stations.max-platform-wait-seconds` (60).
- Next stop (`lines.announce-next-stop`, on): riders of a line cart see "Next stop: X" in the action bar when it leaves a station.
- Line carts keep their chunks loaded (`lines.keep-chunks-loaded`, on): the chunk of each line cart and the chunk ahead of it stay loaded, also after a restart, so trains do not stop at the edge of loaded land. At most `lines.max-kept-carts` (16) carts at once.
- New placeholders `trip_time` and `trip_seconds` (for example `%vystorm_rails_trip_time%`): how long the player has been riding his current cart.

## 1.26.2 — 2026-12-12

- Minecraft 1.20.6 only: the rail menus (network map, stations, favorites) work again. Their buttons did nothing, and players could take the menu items, for example the nether star, into their own inventory. If your server runs 1.20.6, check for nether stars that came from this menu.
- Minecraft 1.20.6 only: every click in any chest or inventory no longer writes four errors to the console.
- Minecraft 1.20.6 only: stopping the server while players are online saves the rail networks and ride counts again. Before, changes since the last automatic save were lost.

## 1.26.1 — 2026-12-12

- The day-ticket question now shows a plain date and time (for example "2026-12-13 14:05 (UTC)") instead of a long technical timestamp, and a free ticket without an economy plugin shows its price as 0.

## 1.26.0 — 2026-12-09

- New installs start with all gameplay features off. They switch on when you run the setup wizard: Vystorm Core shows admins a "Click to set it up" line when they join, or type `/vadmin setup VystormRails` (from the console `/vadmin setup VystormRails all`). Existing servers keep their current settings. The setup offers seven groups: speed blocks, cart blocks, smoother rides, trains, rail signs and auto-routing, freight, and fares. The network map, station directory, destinations, speedometer and the other menus stay on.
- Requires Vystorm Core 0.84.0 or newer.

## 1.25.2

- Requires Vystorm Core again (the no-Core Lite mode was removed).

## 1.25.1 — 2026-12-06

- An assigned train stays on the railway when its owner leaves. Riders can save a personal destination for each world. Selecting a platform on the map keeps its coordinates, including when another station has the same name.
- Station and signal messages reach passengers throughout a train. Timetables show UTC departure times and indicate whether a loaded cart has been seen on the line. Set `lines.late-grace-seconds` to allow a late departure.
- Passengers see fares before departure. Every occupied car is checked after the departure is validated. An unreadable fare ledger pauses sales and edits. Failed deposits leave individual records in `unpaid-fares`.
- Fare edits by players apply in their current world. Existing prices remain the shared fallback. Set the fare again in each world that needs its own price, including zero for free travel. Console fare commands continue to manage shared prices.
- Use `/rails info quiet` for station sounds, `/rails info speedometer` for the speed display, and `/rails info park` to leave a personal cart parked on exit. Returned carts keep their names. Use `/rails info claim` to collect carts held while offline or short of inventory space.
- Chain operations check ownership and area permissions at the affected carts. Owners can delegate train management with `vystormrails.train.manage`. A failed coupling attempt keeps the first selection.
- Freight wagons work throughout a train. A freight sign accepts a container direction on line three, such as `unload east`. Two-way stops reserve part of the transfer allowance for outgoing stock and leave newly delivered items in the container.
- Sign feedback identifies invalid instructions and conflicting stops. Use `name=West End` on line four for a station whose name starts with a direction. The map surveys loaded chunks, and old sign headers continue to work after a header change.
- Station waits survive unloading. A missing timetable stop pauses its service until the stop is restored. Use `/rails reload` after repairing a fare ledger, timetable, rider ledger or map. A broken main configuration uses the last successful settings when available.
- Setup explains speed caps, mob pickup and collision damage, and checks for a connected economy. The block guide follows the active settings. Tutorial changes apply on reload.

## 1.25.0 (2026-12-03)

- Riders can browse and search stations from the chest map, save favorites from station details, and page through departures in time order. Back restores the map view. Both menu layouts have a Hub button.
- Train owners can build and preview a timetable by picking stops in the Lines menu. Deleting a line asks first, and stopping an unscheduled cart leaves it moving.
- Buying a day ticket shows the price and expected expiry before charging. Removing a chest favorite asks for confirmation. Fare editors can select a station from its details or type its full name, including spaces, in the fare command.
- Rails now starts without Vystorm Core. Copper, gold and diamond speed up minecarts, soul sand and soul soil slow them down, and carts brake before curves, slopes and track ends. Install Core 0.65.0 or newer for station signs, routes, trains, menus and settings.

## 1.24.0 (2026-11-29)

- With Vystorm Core 0.74.0 or newer and Vystorm Protect, the **Plugins** section in the area menu lets you switch off cart blocks, rail signs, routing, speed adjustments, collision rules and freight transfers by area. You can also control cart returns, coupling and station fares per player in an area.
- Without these area controls, Rails behaves as before. The minimum Core version remains 0.65.0.

## 1.23.0 — 2026-11-27

- The Rails menu shows the next departures and the day ticket of the selected station. Pick a station in `/rails` (Stations tab, or the favorites): below its distance and coordinates are the next departures of every scheduled line that stops there (line, seconds until it leaves, next stop), the fare at that station and whether your day ticket is still valid, and a **Buy ticket** button that asks first and names the price. Until now this was only `/rails departures [station]` and `/rails ticket buy`.
- In the chest map (Spigot, Paper 1.20.6, screens off) a right-click on a station opens a small station chest with the same departures and the ticket button (click it twice to buy). A left-click still makes the station your destination.
- The departures appear only while scheduled lines are on, the ticket part only while fares are on and for players with `vystormrails.ticket`. Buying runs the same code as `/rails ticket buy`, with the same messages. Both commands stay. Texts in all seven languages.
- Still requires Vystorm Core 0.65.0 or newer.

## 1.22.0 — 2026-11-22

- Rankings for boards: with Vystorm Core 0.67.0 or newer and Vystorm Boards 1.21.0 or newer, a board can show the players who rode the farthest by minecart (`rails:distance`, shown as `850 m` or `1.25 km`) and the players with the most cart rides (`rails:trips`, rides of at least 16 blocks), for example `{type: top, source: "rails:distance", rows: 10}` with a `text` element above it as the heading. Both list offline players too and never show where anyone rode.
- Counting starts with this update, so both rankings begin empty. The counts and the players' last known names are kept in the new file `riders.yml`, written at most once a minute and when the server stops. Going back to 1.21.2 is fine: older versions ignore the file.
- The same rankings work as placeholders in every text that shows Vystorm placeholders: `%vystorm_rails_top_distance_1_name%`, `%vystorm_rails_top_distance_1_value%`, `%vystorm_rails_rank_trips%` and more, listed in the README. `/vadmin placeholders rankings rails` shows them with their names in seven languages.
- New switch `rankings.enabled`, on by default and listed in `/vadmin features` in seven languages. Off, both rankings are removed at the next `/rails reload` and nothing is counted; the counts already kept stay.
- The plugin still runs with Vystorm Core 0.65.0 or newer. On a Core older than 0.67.0 it offers no rankings and everything else works as before.

## 1.21.3 — 2026-11-21

- Fixed on Spigot: with `fares.payee` set, a rider who paid a fare at a station lost the money, the payee got nothing and the cart was not sent off (NoSuchMethodError in the console). The plugin looked the payee up with a Paper-only method that Spigot does not have. The lookup now goes through Vystorm Core, which works on Spigot too. Broken on Spigot since fares came in with 1.17.0; Paper and Purpur were not affected, and servers without `fares.payee` were not affected.

## 1.21.2 — 2026-11-20

- Fixed: auto-routing kept an old answer at a junction after a station changed. A cart with a destination that passed a junction before the station sign was placed found no way there until a rail was placed or broken or the plugin was reloaded; after a station was moved or renamed, carts could keep taking the way to its old place. Now a new, renamed or removed station makes every junction of that world look again.
- Nothing changes for networks whose stations stay as they are, and no file changes.

## 1.21.1 — 2026-11-20

- Fixed: a `config.yml` with a YAML mistake is no longer overwritten at start or by `/rails reload` (before, the plugin wrote only `favorites.max-per-world` back into it). The file is left as it is, the console and the answer of `/rails reload` name the line and column of the mistake, and the last working settings stay active (at start: the default settings).
- Fixed: a `fares.yml` with a YAML mistake is copied to `fares.yml.broken-<date-time>` before the plugin writes it again, so fares and tickets are never lost to a typo.
- `/vadmin features` names every switch of the plugin in seven languages ("Jump block", "Arrival title and chime") instead of the key path ("Cart blocks › Jump").
- `/rails favorites` with the network map switched off now says which switch it needs: "This needs “Network map” (map.enabled), which is switched off on this server." Before, it only said that the feature is off although `favorites.enabled` was on.
- README: the supported servers are written as tested: Paper and Purpur 26.2, Paper 1.20.6 and Spigot 26.2.

## 1.21.0 — 2026-11-18

- Requires Vystorm Core 0.65.0. Update Core before you update this plugin.
- Every feature can now be switched on and off. All switches are listed in `/vadmin features` with a one-line description in all seven languages, and a change applies at once (only `tutorial.enabled` needs a restart). Core adds the new switches to your existing `config.yml` with their comments; a missing switch counts as on, so nothing changes until you switch something off.
- New switches for riding: `speed-blocks.enabled`, and one switch per cart block: `cart-blocks.slide.enabled` (ice and honey), `jump`, `bounce`, `shift`, `spin`, `elevator`, `float` (lava boat) and `signal`. The word `none` and empty lists keep their meaning.
- New switches for the network: `signs.enabled` (off: no `[rails]` sign acts on carts), `destinations.enabled` (off: carts ride without a destination), `map.enabled`, `stations.enabled`, `favorites.enabled`, `lines.enabled` (off: carts on a line ride like any other cart).
- New switches for tools: `info.enabled` (`/rails info`, `/rails blocks`), `tutorial.enabled`.
- Older keys keep their names and now also show in `/vadmin features`: `speed.slow-before-curves`, `collisions.push-mobs`, `collisions.pass-through-players`, `collisions.empty-carts-pick-up-mobs`, `pickup.on-exit`, `pickup.on-break`, `arrival.title`, `arrival.clear-destination`, `routing.player-menu`, `cart-blocks.spin.reverse`, `cart-blocks.float.visual-fire`.
- A command of a switched-off feature answers "This feature is switched off on this server." It is also gone from tab completion and help while the switch is off. The map entry in the Core main menu, the favorites page and "Travel to" in the player menu disappear while their switch is off. Stations, lines, favorites, fares and destinations are kept.
- Placeholders: the plugin registers the namespace `rails` with 11 values (destination, speed, distance, day ticket, favorites, stations, fares). Examples: `%vystorm_rails_speed_kmh%` and `%vystorm_rails_fare_central%`. They work in Vystorm texts and, through PlaceholderAPI, in other plugins. A value of a switched-off feature is empty.
- Tab completion and help follow a switch at once, without registering the command again.
- README: it now names all seven languages and says what the build and the recorded Spigot tests prove.

## 1.20.0 — 2026-11-17

- Requires Vystorm Core 0.64.0 or newer. Update Core before you update this plugin.
- The order in which Vystorm plugins react to the same event is now set in one place, Vystorm Core (`event-order` in Core's `config.yml`).
- License: GPL-3.0 from this version. Earlier versions stay under the MIT License.

## 1.19.0 — 2026-11-16

- Tab completion for `/rails line` (actions, then the names of your lines) and for `/rails departures` (station names).

## 1.18.0 — 2026-11-15

- Tutorial pages show build animations (GIFs) next to the text when opened as a Vystorm screen (Core 0.59.0).

- Rebuilt the rail network and favorite stations as Core Panels, with station search, sorting, paging and selection, map zoom and panning, and confirmed favorite removal. Both original chest menus remain as fallbacks when Panels are unavailable. No item-transfer menus were found.

## 1.17.1 — 2026-11-14

- Fixed: on Paper 1.20.6 Rails listened to a deprecated event, which logged "Server performance will be affected" at every start and made the server fire it for every removed entity. There it now uses Paper's own removal event. Newer servers and Spigot behave as before.

## 1.17.0 — 2026-11-12

- Tickets and fares (needs a Vault economy): admins set a fare per station with `/rails fare <station> <amount|off>` (`/rails fare` lists them). Every rider whose cart leaves that station pays it; who cannot pay is set down at the station. A day ticket (`/rails ticket buy`, 50 by default) makes all rides free for 24 hours; `/rails ticket` shows how long it is still valid. Optional payee for the fares; permission `vystormrails.fare.free` rides free. Settings under `fares`, also in the first-run setup.

## 1.16.0 — 2026-11-11

- Freight: a rail sign with `freight` on line 2 (`load`, `unload` or `both` on line 3, stop seconds on line 4) makes chest and hopper minecarts stop and swap items with the chest, barrel or hopper next to the rail – up to 256 items per stop (`freight.*`). Build automatic supply lines between farms and storage.

## 1.15.0 — 2026-11-11

- Short tutorial in the main menu (/vmenu → Tutorials) in all seven languages.
- /rails without arguments opens the network map; the rail network is in the main menu (/vmenu → World).

## 1.14.0 — 2026-11-10

- First-run setup: when the plugin is installed for the first time, admins answer a few questions or take the recommended settings, with a preview before anything is saved (needs Vystorm Core 0.54.0 or newer).
- All settings, including extra configuration files, appear in Core's new `/vadmin config` menu.

## 1.13.1 — 2026-11-08

- Protect network saves from failed writes, delayed autosaves and shutdown data loss; reject damaged network and timetable files.
- Handle renamed or duplicate stations and long destination names correctly, preserve scheduled destinations when boarding, and show accurate arrival messages and departure waits.
- Restore cart physics on unload and disable; respect disabled trains, stop partially unloaded trains and repair circular saved couplings.
- Keep nearby unloaded chunks unloaded, recheck map selections and close plugin menus on disable.
- Reject non-finite physics settings and invalid saved departures; correct timetable help and permission guidance in all seven languages.

## 1.13.0 — 2026-11-07

- Add persistent scheduled train lines with ordered stops, recurring departures and station timetables; preserve existing cart ownership and route behavior.
- Include all seven bundled languages and targeted persistence, ownership and cancellation tests.
- Preserve Bukkit/Spigot fallback paths and existing Paper behavior.

## 1.12.1 - Isolate sign caches by world

- Fix cached signs at identical coordinates in different worlds sharing actions or destinations. Empty blocks are isolated too.
- Keep sign editing, placement and removal invalidation local to the affected world.
- Add regression coverage for distinct destinations, cached empty blocks and world-local invalidation.
- Validation: full build, older API compatibility check and 71 automated tests passed with no failures or skips.

## 1.12.0 - Spigot and CraftBukkit compatibility

- Require Vystorm Core 0.51.0 or newer.
- Retain passengers during Bukkit minecart teleports, use portable sign text and minecart item types, and keep existing Paper adapters guarded.
- Preserve plain-text parsing of colored saved signs after cache refresh on both Bukkit and Paper.
- Validation: 68 automated checks (0 skipped), plus combined startup, listener registration and Core diagnostics/help on official Spigot26.3 and CraftBukkit26.3.
- Platform detail: The older-server visual-fire fallback retains vanilla flames; heat protection remains active. Native Paper TriState visual-fire overrides remain optional.

## 1.11.0 (2026-11-06)

- Add complete French (`fr`), Brazilian Portuguese (`pt_br`), Italian (`it`) and Russian (`ru`) language bundles. Minecraft client locales and the Core language selector choose them automatically.
- Validate packaged language keys, placeholders, formatting and tutorial coverage in server-loader tests.

## 1.10.0 (2026-11-05)

- Favorite station icons now show horizontal straight-line distance and XYZ coordinates for the nearest known station of that name when the menu opens or refreshes. Uses the learned network without loading chunks; missing stations remain removable. English, German and Simplified Chinese labels.

# Changelog

## 1.9.0 (2026-11-03)

- Runs on Paper 1.20.6 – 26.x. Java 21 bytecode, with newer API adapters packaged in the same jar and selected by feature detection. Requires Vystorm Core 0.48.0+ for compatibility helpers.
- On 1.20.6, W/A/S/D cart controls are unavailable (no player input API); ice sliding, lava floating and heat protection remain active. Vanilla lava flames remain visible because the older fire API cannot suppress them. Missing materials are skipped. Newer servers keep existing behavior.
- Added offline `compat1206` to `check` and tests for adapter selection, fallback behavior and loading against the actual 1.20.6 API.

## 1.8.0 (2026-11-02)

- Personal station favorites: `/rails favorite NAME` saves a known station; `/rails favorites` opens a menu to choose a destination with left-click or remove it with right-click. Favorites persist in player data across restarts, separately for each world. Missing stations remain removable; no chunks are loaded. Uses `vystormrails.use`, with English, German and Simplified Chinese commands and messages.
- Config `favorites.max-per-world` (default 18, range 0–54) is added to existing configs. Lowering the limit preserves existing favorites; 0 prevents new entries.

## 1.7.0 (2026-11-02)

- Station directory: `/rails stations [SEARCH]` lists the ten nearest matching known named stations in the current world, with horizontal straight-line distance and XYZ coordinates. Search accepts partial names and spaces, ignoring case; the total match count helps narrow large networks. Uses `vystormrails.use`, with German and Simplified Chinese commands and messages. No new configuration required.

## 1.6.0 (unreleased)

- Arrival: when a cart stops at the station that is its destination, the riders get a title "you have reached your destination" with a chime, and the destination of the cart, its train and its riders is cleared, so the next ride does not head back there by itself. Config `arrival.title` and `arrival.clear-destination` (both on).
- The speedometer now shows how far away the destination is (straight line to the nearest station of that name, e.g. `➜ Farm 420 m`).

## 1.5.0 (unreleased)

Needs Vystorm Core 0.45.0.

- Simplified Chinese (zh_cn) translation
- `/rails` now runs through Vystorm Core's command system: subcommands, help, tab completion and error messages in the player's language (`/rails ziel`, `/rails karte`, `/rails 目的地` work next to the English names for everyone), a clickable `/rails help` (`hilfe`, `帮助`), a "did you mean" for typos and an entry in `/vhelp`. New localized root commands `/schienen` (German) and `/铁轨` (Chinese) from the language files (`commands.rails.*`); which languages are active is set server-wide in Core (`commands.localized-aliases`). `/rails`, `/vrails` and `/cart` stay. The command is no longer declared in plugin.yml.

## 1.4.0 (2026-10-30)

- Trains: right-click a cart with a chain (iron or copper), then a second cart within 3 blocks, and they are coupled; up to 8 carts per train, any cart type. The front cart drives – powered rails, speed blocks, stations, signals and braking before curves work as before – and the others follow 1.6 blocks apart; pushing the last cart pushes the whole train, and it can drive in both directions. Sneak + right-click with the chain or `/rails uncouple` uncouples; a coupling breaks when carts end up more than 6 blocks apart. Signals ignore the own train, coupled carts are not picked up on exit and not collected by `collect` signs; jump, bounce, shift, spin, elevator and lava-boat blocks leave trains alone. Couplings are stored on the carts and survive restarts. New permission `vystormrails.train` (everyone), config `trains.*`, `/rails info` shows the train length.
- Auto-routing: a cart with a destination sets every junction without a switch sign by itself to the shortest way to its station – no switch signs needed any more. A junction is a plain rail with three or four rails leading to it (parallel tracks are not mistaken for one); `switch` signs keep priority. The search follows the loaded track and estimates the rest in a straight line, results are cached until rails change. Coupled trains route by the destination of any cart or rider in the train. New in the Vystorm Core player menu (Core 0.43.0+): sneak + right-click a player → *Travel to …* makes the station closest to them your destination. Config `routing.enabled`, `routing.search-limit`, `routing.player-menu`.

Fixed:

- Couplings heal themselves: a cart that is broken or removed while its partner's chunk is not loaded no longer leaves the partner coupled to nothing forever. Removed carts are uncoupled at once (also by other plugins); a partner that loads later drops the link right away, or – after a restart – once the chunks around it are loaded and the other cart still does not show up for 2 seconds.
- An unreadable network map file (`network/<world>.bin`) was only logged as a warning, the world started with an empty map and the next save replaced the file. The file is now moved aside as `<world>.bin.broken-<date-time>`, the console explains it, and that world's map is not saved until the next restart.

## 1.3.1 (2026-10-29)

- Vystorm Core now checks SpigotMC for new Rails versions (resource 140076).

## 1.3.0 (2026-10-29)

- New cart block – signal: a rail on a redstone lamp stops every cart (also chest and hopper carts) while the lamp is powered by redstone, or while another cart is on the next 8 rails ahead (follows curves and slopes). The cart leaves on its own once the way is clear; riders see why they wait in the action bar. Config `cart-blocks.signal.block` and `cart-blocks.signal.clear-ahead` (0 = redstone only, `block: none` switches it off).
- `/rails blocks` lists which blocks under and beside the rails do what on this server, read from the current `config.yml` (speed blocks with their km/h, ice, honey, jump, bounce, shift, spin, elevator, signal, lava boat).

## 1.2.0 (2026-10-28)

- Cart blocks, all under `cart-blocks` in `config.yml`:
  - Ice, packed ice and blue ice keep a cart sliding after it leaves the track; the rider steers with A/D, brakes with S and pushes a little with W. Honey catches a cart (soft landing).
  - Jump: the last rail on a slime block throws the cart into the air – the faster, the higher and further. No braking before such a track end.
  - Bounce: a slime block right behind the end of the track sends the cart back.
  - Shift: a slime block beside the rail moves the cart onto the parallel track on the other side.
  - Spin: a rail on magma spins the cart once and sends it back.
  - Elevator: a scaffolding column at the end of the track lifts or lowers the cart to the track at its other end.
  - Lava boat: carts swim on lava like a boat (W/A/S/D); rider and cart do not burn. Flames on the cart can be switched off with `float.visual-fire: false`.
- Stations keep the rider in the cart while centring it.

## 1.1.0 (2026-10-28)

- Network map: `/rails map` opens a chest menu of the rail network around you – terrain as coloured glass, rails, stations and you, north up; zoom from 2 to 64 blocks per field, scroll with the arrows. Click a station to make it your destination. No resource pack needed.
- Rails learns the network from rails placed by players and from carts driving over existing track; stations come from station signs. Saved per world in `network/`.
- `/rails dest` tab-completes the station names.

## 1.0.0 (2026-10-28)

- First release: top speed per block under the rail (copper, gold, diamond faster, soul sand slower) and `speed` signs, braking before curves, slopes and track ends.
- `[rails]` signs: `station` (wait, announce, depart), `dest`, `switch` by destination, `collect`; `/rails dest NAME` routes your cart through switches.
- Speedometer in the action bar, mobs pushed off the track, ridden carts pass through players, empty carts no longer pick up mobs, your cart back into the inventory on exit or break.
- Nothing vanilla already does: launching stays with powered rails, ejecting with activator rails, loading with hoppers.
- Built on Vystorm Core: language files, in-game config editor, task groups.
