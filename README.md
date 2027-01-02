# MultiPaper fork for Minecraft 1.20.1 to 26.4

> **This is not the original MultiPaper.** It is an independent fork with more Minecraft versions and features of its own.
> Its servers and masters cannot be mixed with the original ones, and problems with it belong in the issues of this
> repository, not to the original project.

This fork ports [MultiPaper](https://github.com/MultiPaper/MultiPaper) (originally a
1.20.1 Purpur fork) to newer Minecraft versions. Each version has its own branch and
its own release with a ready-to-run server jar and a matching MultiPaper-Master jar.

| Minecraft | Branch | Upstream | Java | Release |
|---|---|---|---|---|
| 1.20.1 | [`ver/1.20.1`](../../tree/ver/1.20.1) | Purpur 1.20.1 | 17+ | [v1.20.1-4](../../releases/tag/v1.20.1-4) |
| 1.20.6 | [`ver/1.20.6`](../../tree/ver/1.20.6) | Purpur 1.20.6 | 21 | [v1.20.6-4](../../releases/tag/v1.20.6-4) |
| 1.21.1 | [`ver/1.21.1`](../../tree/ver/1.21.1) | Purpur 1.21.1 | 21 | [v1.21.1-4](../../releases/tag/v1.21.1-4) |
| 1.21.4 | [`ver/1.21.4`](../../tree/ver/1.21.4) | Purpur 1.21.4 | 21 | [v1.21.4-4](../../releases/tag/v1.21.4-4) |
| 1.21.11 | [`ver/1.21.11`](../../tree/ver/1.21.11) | Purpur 1.21.11 | 21 | [v1.21.11-4](../../releases/tag/v1.21.11-4) |
| 26.1.2 | [`ver/26.1.2`](../../tree/ver/26.1.2) | Purpur 26.1.2 | 25 | [v26.1.2-4](../../releases/tag/v26.1.2-4) |
| 26.2 | [`ver/26.2`](../../tree/ver/26.2) | Purpur 26.2 | 25 | [v26.2-5](../../releases/tag/v26.2-5) |
| 26.3 | [`ver/26.3`](../../tree/ver/26.3) | Purpur 26.3 | 25 | [v26.3-5](../../releases/tag/v26.3-5) |
| 26.4 | [`ver/26.4`](../../tree/ver/26.4) (also `main`) | Purpur 26.4 | 25 | [v26.4-5](../../releases/tag/v26.4-5) |

### How it differs from the original MultiPaper

Compared with the [original](https://github.com/MultiPaper/MultiPaper) at its last commit (May 2025):

| | Original MultiPaper | This fork |
|---|---|---|
| Minecraft versions | up to 1.20.1 | 1.20.1 to 26.4, nine versions |
| Master | one; when it fails, the cluster stands still | one or several; a standby takes over ([how](#several-masters)) |
| Connection between servers and master | open and unencrypted | optional password with encryption ([how](#password-and-encryption)) |
| Plugins | files and folders listed in the config of every server; deleted ones have to be removed by hand on each | one plugin folder on the master for all servers, also for removing ([how](#plugins-for-all-servers)) |
| Changed plugins | no message | operators are told in the game that a restart is needed |
| Stopping a server | its players are disconnected | its players are sent to another server first ([how](#stopping-or-restarting-a-server)) |
| Commands | `/servers`, `/slist`, `/mpdebug`, `/mpmap` | also a `/tps` book with a page per server, `/r` across servers, `/tick` for all servers (1.20.6 and later) |
| Server borders | as in the original | many fixes for lost blocks, stuck vehicles, hangs and crashes ([list](#new-in-the--4-releases)) |

What stays the same: several servers run one world, and the master stores it and coordinates them. Plugins still have to
support several servers themselves.

**Update to the `-4` releases: servers and master together.** A server from a `-4` release needs a master from a `-4`
or `-5` release. Older releases lose a block when a piston next to a server border pulls it, see "New in the `-4` releases" below.

### Running

1. Download `multipaper-<version>.jar` and `multipaper-master-<version>.jar` from the release of your version.
2. Start the master: `java -jar multipaper-master-<version>.jar`
3. Start each server: `java -jar multipaper-<version>.jar`. On first start the jar
   downloads the vanilla server from Mojang and patches it (Paperclip).
4. Point every server at the master in `multipaper.yml`
   (`master-connection.master-address`) and give each one its own `my-name`.
5. If the port of the master (35353) can be reached from outside a private network, set a password, see below.

The master jar is plain Java and speaks the same protocol on every version, but use
the one from the same release as your servers.

### Password and encryption

On its first start the master writes `master.properties`. Set `password` there and the same one in `multipaper.yml` of
every server (`master-connection.password`), then restart them all. With a password every connection between servers and
masters is encrypted and only who knows the password can connect, so they can run on different machines. The file
suggests a long random password; use that or one like it, as anybody who reaches the port can try out short ones.

- Without a password everything works as before: unencrypted and open to everybody who reaches the port.
- Not covered: the connection from Velocity or BungeeCord to the servers. Keep the server ports closed to the outside.
- The encryption is Noise (`NNpsk2`, X25519, AES-256-GCM, SHA-256).

### Several masters

One master is active, the others keep a copy of everything. When the active one fails, another takes over and the
servers go on; in the tests this took 4 to 9 seconds, and 13 when the second master failed just after the first one.

1. Start each master in its own folder, best on its own machine. In `master.properties` of each one list the others:
   `peers=192.168.0.12:35353,192.168.0.13:35353`, and the same `password` everywhere.
2. List all masters in `multipaper.yml` of every server:
   `master-address: 192.168.0.11:35353,192.168.0.12:35353,192.168.0.13:35353`.
3. Wait for `has a complete copy and can take over` in the log of the active master.

- **Three masters** decide by majority and are the safe choice. **Two masters** work too, but when they lose each other
  the standby only takes over if the servers have lost the active one as well.
- A master that missed something does not take over by itself. When it waits, its log says why. The console
  command `activate` makes it the active one anyway, for example when the others are gone for good or when
  more than one of them has a world at the first start.
- For about 6 seconds after a takeover chunks that are not loaded yet have to wait.
- World files that a standby has to replace are kept in a `replaced-<time>` folder of that master.
- A plugin that counts something up with MultiPaper's data storage at the very moment of a takeover can count it twice.
- Several masters need the standalone master jar. As a Velocity plugin the master cannot have standbys.

### Plugins for all servers

The plugin folder is new in this fork. You install a plugin once, on the master, and every server gets it.

- **Add or update:** put the jar into `synced-server-files/plugins` of the (active) master. Every server downloads it
  when it starts, before it loads its plugins.
- **Remove:** delete the jar there. The servers move theirs to `removed-plugins` with the next start.
- **Restart message:** when the plugins on the master have changed, a running server says that it needs a restart: in its
  log, and in the chat to online operators (in German or English, after the language of their client).
- **Several masters:** the standby masters get the plugins too.

The folder distributes the jars. Whether a plugin shares its data between the servers is up to the plugin (for LuckPerms use
a common database).

### Stopping or restarting a server

When a server is told to stop (`/stop`, `/restart`, `docker stop`), it first sends its players to the other servers, the one
with the fewest players first, and shuts down when they are gone or after 6 seconds. The players stay in the game, in the same
place and with their items. This needs a proxy (Velocity or BungeeCord) and `my-name` equal to the server's name in the
proxy. In Velocity `bungee-plugin-message-channel` has to stay `true`, which is the default. When the last
server stops, or after a crash, players are disconnected as usual.

Stop the servers before the masters. A server that stops while no master can be reached waits for one, so that nothing is lost.

Players can also change between the servers themselves with `/server <name>` of Velocity. The old server saves the player
before the new one lets them in.

### What was changed besides the port

- **Entity id sync:** when a server loads an entity that is already in its world under
  another id, it now takes over the owning server's id (lookup and tracker are updated)
  instead of logging `Failed to sync entity id`.
- **External players in the entity tracker (1.21.x and 26.x):** players that live on
  another server have no chunk data on this one; the tracker now finds nearby players
  by chunk position. This fixes a crash and players that stayed invisible.
- **1.21.4 and later:** region writes reach the master again (Moonrise `finishWrite`).
- **1.20.6:** the player chunk loader waits for a chunk that is being reloaded with
  another server's data instead of crashing.

### Fixed in the `-5` releases (26.2, 26.3 and 26.4)

- **Master:** the first player who joined a brand-new world was rejected once (`Tried to access entity ID before ID
  assignment`). Only the master has changed, the server jars are the same files as in the `-4` releases. Versions up to
  26.1.2 do not have this problem.

### New in the `-4` releases

**Features**

- Several masters: a standby takes over when the active one fails.
- Password and encryption between servers and masters, and between the servers.
- Plugins for all servers in one folder of the master, with a message to operators when a server needs a restart.
- `/tick sprint` applies to all servers (1.20.6 and later).
- A server that stops or restarts first sends its players to another server.
- `/server` of the proxy works between the servers of one cluster. Before, it was refused with "You are already logged in".

**Fixes**

- **All versions:** a block that a sticky piston pulls next to a server border no longer disappears. Changes that have to
  reach the other server at once were sent too late.
- **All versions:** quick changes of the same block or container by commands or plugins are no longer undone by a late answer of the server
  that owns the chunk. This was rare on one machine and frequent with servers on different machines.
- **All versions:** hoppers take items from and put them into containers behind a server border, also at negative
  coordinates and with double chests on the border.
- **All versions:** a player who gets out of a vehicle is only moved by their own server. On 26.3 and 26.4 the
  other server moved the player back again and again after crossing a border.
- **1.21.11 to 26.4:** a boat or minecart with a player no longer gets stuck when it crosses a server border. The other server
  was sometimes not told that somebody sits in it, took it for empty and pulled it back.
- **All versions:** two servers no longer wait for each other when they load new terrain next to each other at the same moment. Both could
  stand still for 15 seconds, from 1.20.1 to 1.21.4 also for good.
- **All versions:** a server answers at once when it stops generating a chunk that another server has asked for. Before, the other
  one could stand still for 15 seconds.
- **All versions:** a chunk that changes in the moment it is sent to another server no longer arrives there in an older state.
- **1.20.1 to 26.3:** entities that end up riding each other in a circle no longer crash the server.
- **All versions:** a server no longer crashes when a chunk is reloaded in the moment a neighbouring chunk starts to generate.
- **All versions:** a server no longer crashes when another server asks for a chunk that is still being loaded.
- **All versions:** the change of a chunk's owner is no longer lost when the chunk changes while it is being sent.
- **All versions:** damage to an animal or monster in a chunk that no server owns at that moment reaches the other servers. Before,
  one that was killed there stayed alive on the other servers.
- **26.4:** a server that stops while players are on another server saves its worlds. Before, the shutdown was aborted by an error.
- **Master:** writes of the same file or chunk are kept in order, and a write that failed is not confirmed any more.

### New in the `-3` releases

**Features**

- `/msg` reaches players on every server, and the new `/r` (or `/reply`) answers the last private message,
  whatever server the other player is on.
- `/tps` opens a book with one page per connected server: TPS, MSPT, players, memory, chunks, entities, uptime.
  Turning a page loads fresh values. `/tps mem` and the console still get text. Permission: `bukkit.command.tps`.
- `/tick rate`, `/tick freeze` and `/tick step` apply to all servers (1.20.6 and later).

**Fixes**

- **1.21.4 and later:** chests, buttons, blocks and mobs work again in chunks that belong to another server.
- **26.4:** operators are no longer disconnected when they join (`/pardon` argument).
- **1.20.1 and 1.20.6:** no more crash when two servers generate the same chunks at the same time.
- **All versions:** items are neither lost nor doubled when a player leaves or changes servers right after moving them.
- **1.21.11 and later:** chat messages forwarded from another server are numbered correctly; armor and offhand
  changes made on two servers at once are merged.
- Fireballs and wind charges, crafter slots, bundle selection (where the version has them) and arm swings (26.3 and later) reach the other servers.
- An item on its way into a container that is gone is dropped instead of lost.

### Fixed in the `-2` releases

- **1.20.6 to 1.21.4:** items sent from one server to another (hoppers across a server border, ender
  chests, inventories of external players) arrived empty.
- **All versions:** a block or container changed twice within a moment on a server that does not own the
  chunk could fall back to the first change (lost lamp, barrel and chest updates).
- **All versions:** scoreboard objectives are synced even when they are not displayed.
- **All versions:** ender chest changes reach the other servers while the player is online.
- **26.1.2 and later:** pausing a world clock and changing its rate is synced.
- **26.1.2 and later:** switching servers no longer ends in "You are already logged in".

### Sync features per version

The same integration test runs on every version (two servers, one master, one world,
players join through Velocity). What it checks, and what it does not:

| Feature | 1.20.1 | 1.20.6 | 1.21.1 | 1.21.4 | 1.21.11 | 26.1.2 | 26.2 | 26.3 | 26.4 |
|---|---|---|---|---|---|---|---|---|---|
| Block changes sync between servers | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Tab list shows players of both servers | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Players see each other across servers | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Entities visible across servers, no id conflicts | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Logs free of exceptions during the test | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Redstone (lamp, piston, hopper) seen from the other server | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Containers changed by command on either server | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Mobs fall, are seen and can be killed from the other server | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Scoreboard, world border, time of day | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| World clock pause and rate | n/a | n/a | n/a | n/a | n/a | tested | tested | tested | tested |
| Inventory, ender chest, levels after a server switch | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Points of interest (`poi`) stored on the master | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Blocks, containers and scores survive a restart | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Rapid repeated changes from both servers (stress test) | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| The same with 30 ms delay in each direction between the servers | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Taking and putting back items in a container by hand, both players at once | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Leaving with an open container or right after moving items | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Dropping and picking up items, building, hitting mobs, death and respawn | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Nether and End | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Chat, `/msg`, `/r`, `/tps` book | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| `/tick` | n/a | tested | tested | tested | tested | tested | tested | tested | tested |
| Bans, whitelist, operators | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| LuckPerms and a test plugin start on both servers | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Redstone, pistons, hoppers and water across a server border | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Minecarts, boats and riding across a server border | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Portals to chunks of another server | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Failing, hanging and disconnected masters, no block missing afterwards | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Password: nothing readable on the wire, wrong password stays out | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Plugin folder of the master, restart message | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Changing the server with `/server` of Velocity, items and chat stay | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Stopping a server moves its players, worlds are saved | tested | tested | tested | tested | tested | tested | tested | tested | tested |
| Many players at once: 60 Java and 2 Bedrock players on three servers for 5 minutes at 20 TPS | not checked | not checked | tested | not checked | not checked | not checked | tested | not checked | not checked |
| Other plugins | not checked | not checked | not checked | not checked | not checked | not checked | not checked | not checked | not checked |

"tested" means the automated integration test passed for the released jar. It is not a
guarantee for every gameplay mechanic; report problems as issues with the version number.

### How it was tested

Every version: server and master build, the patches reapply to identical trees, and an
integration test runs two servers and one master on one world, joined through Velocity.
The test checks block sync, the tab list, player entities in both directions and entity
visibility, and the logs must be free of exceptions. A gameplay test and a stress test
(`gameplay-test.sh`, `player-actions-test.py`, `race-test.py`, `ground-test.py` and `masters-test.sh` in [`tools/m11b-test`](../../tree/main/tools/m11b-test)) cover the other rows of the table.

### Known limitations

- If two servers change the same container at the same moment by command or plugin, the last change
  wins. Hoppers and players are not affected by design: their changes are sent to the server that owns the chunk.
- 26.4: `spigot.*` system property overrides are gone (spigot.yml moved into Paper's config).
- 26.4 was tested with a snapshot build of the test client (MCProtocolLib 26.4-SNAPSHOT).
- GitHub Actions only builds the jars. The integration test (two servers, one master, Velocity)
  runs only locally in Docker test containers and test VMs, by decision: it needs the Minecraft EULA
  accepted, which is not done on GitHub runners.

### Building

- 1.20.1 to 1.21.1: `./gradlew applyPatches`, then `./gradlew createMojmapPaperclipJar shadowJar`.
- 1.21.4 and later (paperweight 2.0 layout): `./gradlew applyAllPatches`, then
  `./gradlew :multipaper-server:createMojmapPaperclipJar :multipaper-master:shadowJar`
  (on 26.x the task is `createPaperclipJar`, there are no mappings any more).

GitHub Actions builds every branch with its own Java version (17 for 1.20.1, 21 for
1.20.6 to 1.21.11, 25 for 26.x) and uploads the server and master jars as artifacts. It does not run the integration test;
that runs locally (see `tools/m11b-test`).

Port notes (German): [`docs/m11b-multipaper-ports.md`](docs/m11b-multipaper-ports.md).

---

# README of the original MultiPaper

Everything from here on comes from the original project and describes how MultiPaper works in general. For downloads and the
setup of this fork use the sections above; the download page and the Discord below belong to the original project.

[![Discord](https://img.shields.io/discord/937309618743427113.svg?color=738ad6&label=Join%20the%20Discord%20server&logo=discord&logoColor=ffffff)](https://discord.gg/dN3WCZkSRV)

**MultiPaper is in public beta.** Most features work for most players most of
the time, however things can occasionally break.

[Purpur](https://github.com/PurpurMC/Purpur) fork that enables a server admin
to scale a single world across multiple servers. Multiple MultiPaper servers run
the same world and use a MultiPaper-Master to coordinate with each other and
store server data. While the MultiPaper-Master is usually run as a standalone
server, it can also be run as a BungeeCord or Velocity plugin, which has some benefits
including being able to send players to the least busy server when they
join.

MultiPaper 2.0:

- Works like a CDN
    - Each server caches chunks that are needed by the players it's serving
    - The servers keep each others' caches in sync with each other
    - The servers work together to ensure every chunk gets ticked
    - Does not require BungeeCord or Velocity, just some load balancing method to evenly
      distribute players across the servers

- MultiPaper-Master
    - Stores the world files and data
    - Coordinates the servers
        - Decides who gets to tick the chunk (first in first served basis)
    - Runs as a standalone process
        - For your convenience, it can also run as a BungeeCord or Velocity plugin

![MultiPaper diagram](assets/multipaper-diagram.jpg)

How chunk syncing works:

- When a server reads a chunk, it asks the Master to load the chunk from the
  region file. If another server has ownership of the chunk, the Master will
  notify the server to request the chunk from that server instead, so that it
  gets the most up-to-date copy.
- When the server wants to tick an unowned chunk, it won't, but will instead
  send a request to the Master to take ownership of it. If ownership is
  granted, the chunk will be ticked on next tick. If ownership is denied since
  another server owns it, the server will keep the chunk in sync with that
  server.
- A chunk may be loaded on a server but have no owner if it's outside the
  simulation distance. This is because the chunk won't be ticked by any server.
- When a server has a chunk loaded into memory, it will subscribe to any
  changes made within that chunk. This means if any server changes a block
  inside the chunk, it will be updated on all servers subscribed to that chunk.

## The use case

For servers that wish to maintain all vanilla mechanics while scaling up,
MultiPaper is for you. Usually when a Minecraft server chooses to scale their
player count up, they have to sacrifice various mechanics such as render
distance, mob spawning, and redstone.

With MultiPaper, there is no need to ruin the vanilla experience. All you need
are new servers when you wish to scale. Instead of having 1 server handling
100 players, you can have 10 servers handling 10 players each. This allows you
to keep expensive vanilla mechanics like a large render distance, mob farms,
and massive redstone contraptions.

### It can scale

Perhaps 100 players isn't enough for you. You want to push the limits of your
Minecraft server to the extreme with upwards of 1000 players online at once.
Well, MultiPaper is also for you. With its ability to horizontally scale,
the hardware's the limit.

## Commands
MultiPaper includes a few commands mainly for debug purposes:

`/servers`  
List all servers running on this MultiPaper cluster. Includes performance
indicators such as TPS, tick duration, and player count.

`/slist`  
List all online players and what server they're on.

`/mpdebug`  
Toggle a debug visualisation showing chunks that your server is ticking (aqua)
and chunks being ticked by another server (red). The server ticking the chunk
you are standing in is displayed above the action bar.

`/mpmap`  
Show a map of nearby chunks and which server owns them. Up represents north. If
your server owns the chunk, the chunk is shown as aqua. If another server owns
the chunk, it's shown as red. If the chunk is in memory but not within
simulation range on your server, it's shown as white. Chunks not loaded on your
server are shown as grey.

## Setting up MultiPaper
  * Download MultiPaper and MultiPaper-Master from
    [multipaper.io](https://multipaper.io/download.html)
  * Place your worlds inside the directory being used for MultiPaper-Master
  * Start the MultiPaper-Master by either:
    * Standalone: `java -jar multipaper-master.jar <port> [optionalProxyPort]`
    * BungeeCord plugin: Set the port in `plugins/MultiPaperProxy/config.yml`
    * Velocity plugin: Set the port in `plugins/multipaper-velocity/config.toml`
  * In each MultiPaper server:
    * Run the server once the generate the config file `multipaper.yml`
    * Put the name of the server used in the BungeeCord or Velocity config into `bungeecordName`
      * If you're not using BungeeCord or Velocity, just make it some unique identifier
      * eg. `survival1`
    * Put the address and port of the MultiPaper-Master in `multipaperMasterAddress`
      * eg. `localhost:35353`

### Command line options

Command line options are provided that allow the config files server.properties,
spigot.yml, paper.yml, and multipaper.yml to be overridden for easier
scalability. For example:

```bash
java
  -DbungeecordName=server1
  -DmultipaperMasterAddress=127.0.0.1:35353
  -Dproperties.view-distance=16
  -Dpaper.global.proxies.proxy-protocol=true
  -Dspigot.world-settings.default.entity-tracking-range.players=128
  -Dmultipaper.sync-settings.files.files-to-sync-on-startup="myconfigfile.yml;plugins/MyPlugin.jar"
  -jar multipaper.jar
```

## The built-in proxy
MultiPaper provides a proxy (like Bungeecord or Velocity) that can be used to
hide the multipaper servers behind a single address. The proxy automatically
selects the multipaper server with the lowest load and forwards the player
to it. The proxy provides no extra features and is designed to be as fast and
light-weight as possible. When using the proxy, you will need to set
`bungeecord` to `true` in the multipapers' `spigot.yml`.

This proxy is only available when running a standalone MultiPaper-Master
installation and can be started by specifying a port for it to listen on:

`java -jar multipaper-master.jar <port> [proxy port]`

For example, to run the MultiPaper-Master on port 35353 and the proxy on port
25565, you'd run:

`java -jar multipaper-master.jar 35353 25565`
  
## Using MultiPaper with plugins
For a plugin to work with MultiPaper, it needs to support multiple servers. A
good indication of this, but not a guarantee, is if a plugin uses a MySQL
database.

### Developing a plugin for MultiPaper
To make a plugin compatible with MultiPaper, no data must be stored on the
server itself and must instead be stored on an external server such as a MySQL
database.

Some other things to look out for:

  * Caches can prevent the plugin from getting the most up-to-date data.
  * `PlayerJoinEvent` and `PlayerQuitEvent` will only be called on one server,
    however other events for the player could be called on any server.
  * `Bukkit.broadcastMessage` will send the message to all players on all
    MultiPaper servers.
  * `Bukkit.getOnlinePlayers` will return the players only on your server. Use
    `Bukkit.getAllOnlinePlayers` to get the players across all servers.
  * You can use `Player.isLocalPlayer`, `Chunk.isLocalChunk`, 
    `Location.isChunkLocal`, `Entity.isInLocalChunk`, `Block.isInLocalChunk`
    to check if its being managed by your server.

### Using the MultiPaper API as a dependency

[![Clojars Project](https://img.shields.io/clojars/v/com.github.puregero/multipaper-api.svg)](https://clojars.org/com.github.puregero/multipaper-api)

If you want your plugin to still support regular Spigot and Paper servers, we
recommend using [MultiLib](https://github.com/MultiPaper/MultiLib) instead.

Add the following into your build.gradle:

```
repositories {
  maven {
    url "https://repo.clojars.org/"
  }
}

dependencies {
  compile "com.github.puregero:multipaper-api:1.20.1-R0.1-SNAPSHOT"
}
```

Or in your pom.xml:

```
<repositories>
    <repository>
        <id>clojars</id>
        <url>https://repo.clojars.org/</url>
    </repository>
</repositories>
<dependencies>
    <dependency>
        <groupId>com.github.puregero</groupId>
        <artifactId>multipaper-api</artifactId>
        <version>1.20.1-R0.1-SNAPSHOT</version>
    </dependency>
</dependencies>
```

## Building
Requirements:
- You need `git` installed, with a configured user name and email. 
   On windows you need to run from git bash.
- You need `jdk` 17+ installed to compile (and `jre` 17+ to run)

Build instructions:
1. Patch paper with: `./gradlew applyPatches`
2. Build the multipaper jars with: `./gradlew shadowjar createReobfPaperclipJar`
3. Get the multipaper jar from `build/libs`
4. Get the multipaper-master jar from `MultiPaper-Master/build/libs`

## Publishing to maven local
Publish to your local maven repository with: `./gradlew publishToMavenLocal`

Note for mac users: The latest macOS version includes an incompatible version of
diff and you'll need to install a compatible one. Use `brew install diffutils`
to install it, and then reopen the terminal window.

If `diff --version` returns the following, it is incompatible and will not work:
```
Apple diff (based on FreeBSD diff)
```

### Licensing

All code is licensed under [GPLv3](LICENSE.txt) excluding MultiPaper-Master
which is licensed under [MIT](MultiPaper-Master/LICENSE.txt).

### Acknowledgements

MultiPaper includes optimisations from both
[Airplane](https://github.com/TECHNOVE/Airplane) and
[Pufferfish](https://github.com/pufferfish-gg/Pufferfish).

MultiPaper uses PaperMC's paperweight framework found
[here](https://github.com/PaperMC/paperweight).

