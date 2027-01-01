# M11b – Port von MultiPaper auf die Hauptlinien 1.20.6 bis 26.4

Stand 2026-12-16. Ziel und Kriterien: `cloud/docs/03-meilensteine.md`, Abschnitt M11b. Dieses Dokument hält den Plan je Linie und den Stand der Ports fest.

## Ausgangslage

- Basis: Purpur 1.20.1 (`purpurRef` f6fd5f6), paperweight patcher 1.5.7-SNAPSHOT, Gradle 8.3, Java 17.
- Patches: 9 API, 150 Server (25 251 Zeilen, 268 Dateien), dazu 53 in `patches/removed` und 3 in `patches/todo` (nicht angewendet).
- Nur eine Datei der Server-Patches gehört Purpur. Die Patches hängen fast nur an Paper, CraftBukkit und Vanilla (`net.minecraft.world`, `net.minecraft.server`).
- `MultiPaper-Master` und `MultiPaper-MasterMessagingProtocol` sind reines Java ohne Minecraft-Abhängigkeit. Sie bleiben für alle Linien gleich; ändert sich das Protokoll, bekommt es eine Versionsnummer.

## Vorgehen je Linie

1. Upstream-Stand der Linie festlegen (Purpur-Branch `ver/<linie>`, dessen `paperCommit`).
2. Vorige Linie mit `applyPatches` als Git-Baum erzeugen; jeder Patch ist dort ein Commit.
3. Den Upstream-Baum der neuen Linie erzeugen und die Commits der Reihe nach mit 3-Wege-Merge übertragen (`git am -3` bzw. Cherry-Pick). Konflikte je Patch lösen, nicht sammeln.
4. Patches mit `rebuildPatches` zurückschreiben, Server und Master bauen.
5. Test: zwei Server-Container (`mpc-test-*`, nicht privilegiert, EULA nur dort) an einem Master, eine Welt; Blockänderung und Spielersichtbarkeit zwischen beiden prüfen.
6. Erst danach Commit der Linie mit Push und Entwurfs-PR.

Die Ausgangslinie 1.20.1 wird nur bis `applyPatches` gebracht, als Quelle der 3-Wege-Merges. Weil auf dem Host kein JDK 17 liegt, läuft das auf Gradle 8.8 mit JDK 21.

## Plan je Linie

| Linie | Upstream | paperweight / Gradle / Java | Was bricht |
|---|---|---|---|
| 1.20.6 | Purpur `ver/1.20.6` (Paper e41d44f) | 1.7.1 / 8.7 / 21 | Java 21; Datenkomponenten statt Item-NBT (1.20.5), neue Paketcodecs (`StreamCodec`), Netzwerk-Konfigurationsphase seit 1.20.2, Chunk-System von Paper (Moonrise-Vorstufe) |
| 1.21.1 | Purpur `ver/1.21.1` (Paper 84281ce) | 1.7.3 / 8.8 / 21 | `ResourceLocation`-Fabriken, Verzauberungen als Registry, kleinere Änderungen an Entity-Tracking |
| 1.21.4 | Paper `ver/1.21.4` oder Purpur `ver/1.21.4`, Entscheidung beim Start | 2.0.0-beta.14 / 8.12 / 21 | Hardfork von Paper: kein CraftBukkit-Patchstapel mehr, Quellen in `paper-server`, Patches je Datei plus Feature-Patches. MultiPaper-Patches werden zu Feature-Patches neu geschnitten. Moonrise-Chunk-System ersetzt das alte; Chunk-Besitz und Chunk-Sync brauchen hier am ehesten einen Neuentwurf |
| 1.21.11 | wie 1.21.4 | 2.0.0-beta.19 / 9.2 / 21 | Änderungen an Welt- und Entity-Speicherung über mehrere Minor-Versionen hinweg |
| 26.1.2 | wie 1.21.4 | 2.0.0-beta.21 / 9.4 / 25 | Mojang liefert den Server ohne Verschleierung (keine Mappings mehr), Java 25; der Remap-Teil von paperweight entfällt |
| 26.2, 26.3, 26.4 | wie 26.1.2 | 2.0.0-beta.21 bis beta.24 / 9.4 bis 9.9 / 25 | je Linie Vanilla-Änderungen; kleinste Schritte erwartet |

Upstream-Wahl: Purpur bleibt Upstream, solange Paper patch-basiert ist (1.20.6, 1.21.1), weil die Patches ohne Wechsel ihren Kontext behalten. Mit dem Hardfork (1.21.4) wird neu entschieden; Paper allein ist dort wahrscheinlich günstiger, weil MultiPaper fast nichts von Purpur nutzt und jede Purpur-Änderung zusätzliche Konflikte bringt.

## Downloads (Schätzung vom 2026-12-16)

Lokal ist nichts davon im Cache. Gemessen: Server-Jars laut Mojang 47,8 MB (1.20.1) bis 64,2 MB (26.4), Mappings 6 bis 9 MB (ab 26.x keine).

| Schritt | Schätzung |
|---|---|
| 1.20.1 als Quelle plus 1.20.6 gebaut und getestet | 450–700 MB (Gradle 8.8 ~130 MB, paperweight und Plugins ~60 MB, zwei Server-Jars mit Mappings ~115 MB, Klone von Bukkit/CraftBukkit/Spigot/BuildData ~120 MB, flache Klone Paper/Purpur ~40 MB, Kompilier- und Testabhängigkeiten ~80 MB) |
| 1.21.1 | ~120 MB |
| 1.21.4 | 200–330 MB (Gradle 8.12, falls der Cache-Gradle 9.9.2 nicht passt) |
| 1.21.11 | ~150 MB |
| 26.1.2 bis 26.4 | ~500 MB zusammen (Gradle 9.8.2/9.9.2 liegen im Cache) |
| Gesamt | ~1,5–2 GB |

Für die Tests wird kein Image geladen: `debian:12` liegt vor, das JDK des Hosts wird nur lesend eingebunden.

## Stand

| Linie | Patches | Server-Build | Master-Build | Start | Zwei Server, eine Welt |
|---|---|---|---|---|---|
| 1.20.6 | ja (143 Server, 9 API) | ja | ja | ja | ja |
| 1.21.1 | ja (149 Server, 8 API) | ja | ja | ja | ja |
| 1.21.4 | ja (116 Minecraft, 23 Paper-Server, 15 Paper-API; 127 neue Server-Dateien, 4 API) | ja | ja | ja | ja |
| 1.21.11 | ja (111 Minecraft, 22 Paper-Server, 15 Paper-API) | ja | ja | ja | ja (Sync und Spieler; ID-Race behoben auf Zweig `feat/m11b-12111-trackerguard`) |
| 26.1.2 | ja (111 Minecraft, 22 Paper-Server, 15 Paper-API) | ja | ja | ja | ja (Sync und Spieler; ID-Race behoben auf Zweig `feat/m11b-2612-fixes`) |
| 26.2 | ja (Patches neu aus 26.1.2) | ja | ja | ja | ja (Sync und Spieler, Log ohne Exceptions, ID-Race behoben) |
| 26.3 | ja (Patches neu aus 26.2) | ja | ja | ja | ja (Sync und Spieler, Log ohne Exceptions) |
| 26.4 | ja (Patches neu aus 26.3) | ja | ja | ja | ja (Sync und Spieler, Log ohne Exceptions) |

## 1.20.6: Ergebnis

Basis Purpur `ver/1.20.6` (0d6766e2), paperweight 1.7.1, Gradle 8.7, Java 21. Die 150 Server-Commits aus 1.20.1 wurden per Cherry-Pick mit 3-Wege-Merge übernommen, danach ein Commit „Update MultiPaper to 1.20.6“ für die API-Wechsel.

Was dafür geändert wurde:

- Pakete zwischen Servern: `ConnectionProtocol` kennt keine Paket-IDs mehr. `MultiPaperPacketCodec` kodiert Play-Pakete über `GameProtocols` mit Registry-Zugriff.
- Items: Daten-Komponenten statt NBT. `MultiPaper.saveItem`/`loadItem` nutzen den Registry-Zugriff; leere Stacks werden nicht geschrieben. Vergleiche über `isSameItemSameComponents`, Haltbarkeit über die `DAMAGE`-Komponente.
- Peer-Verbindung: Seit 1.20.5 hört `Connection` nach dem Handshake auf zu lesen (`autoRead=false`). MultiPaper schaltet es wieder ein und entfernt den Frame-Splitter erst nach dem Aufbau der eigenen Pipeline, damit bereits gelesene Bytes nicht verloren gehen. Der Handshake nutzt `HandshakeProtocols` und `ClientIntent.STATUS`.
- Records statt Getter: `ClientInformation`, Scores (`ClientboundResetScorePacket` neu behandelt), Attribut-Snapshots, `DisplaySlot`.
- Schaden: `CraftEventFactory.entityDamage/blockDamage` gibt es nicht mehr. Block und Verursacher reisen über `DamageSource.directBlock`/`customEventDamager`.
- Eigene Befehle (`/servers`, `/mpmap` …) werden nach Purpurs Befehlen registriert, nicht im Konstruktor der Befehlsliste (der Plugin-Manager fehlte dort noch).
- `scheduleTick`-Hook überspringt `WorldGenRegion` (warf außerhalb der Region und brach die Weltgenerierung ab). Purpur 1.20.6 hat keinen Profiler mehr; die Aufrufe im Chunk-Handler sind auskommentiert.
- Master und Messaging-Protokoll bauen mit `release 17`, weil shadow 8.1.1 keine Java-21-Klassen liest.
- Externe Spieler (Spieler eines anderen Servers) haben keinen Netty-Channel. Seit 1.20.2 laufen alle Pakete über `Connection.send(packet, listener, flush)`, und jeder Spieler wird pro Tick geleert. `ExternalPlayerConnection` überschreibt deshalb die dreistellige `send`-Methode und `flushChannel()`. Vorher wurden keine Pakete an externe Spieler weitergeleitet, und der zweite Server stürzte ab, sobald ein Spieler beitrat. Dazu kommen zwei Null-Prüfungen: das Locale-Attribut in `handleClientInformation` und ein leerer Tab-Listen-Name in `PlayerListNameUpdatePacket`.

Weggelassen, weil in 1.20.6 überholt: „Fix decompile issues“, „Paper config changes“ (`keepSpawnLoaded` ist jetzt die Gamerule `spawnChunkRadius`), Pferderüstungs-Sound, die Umgehung der Item-Bereinigung (Paper bereinigt nur noch auf Wunsch), Pufferfish-DAB, zwei temporäre Debug-Logs, die Enchantment-Sortierung (NBT-Liste gibt es nicht mehr), der Tag-Parser-Backport (in Paper enthalten).

Offen: die Performance-Änderung „Only create a spawner state when we are actually spawning mobs“ ist nicht portiert (Upstream-Logik bleibt); `RegionFileIOThread.doesRegionFileExist` gibt es nicht mehr, die Abkürzung für vorhandene Region-Dateien ist ungeprüft. `WorldUUID` loggt beim ersten Start eine `EOFException`, weil der Master noch keine `uid.dat` hat (so auch in 1.20.1, harmlos).

Test (2026-12-16, lokal, Container `mpc-test-*`, nicht privilegiert, JDKs vom Host nur lesend): Ergebnis in `../MultiPaperCloud-m11b-work/test/1206/test-results.txt`, Client-Ausgaben und Velocity-Log in `test/1206/player-test/`.

- Sync-Test (`sync-test.sh`, RCON): Master und zwei Server starten, beide verbinden sich direkt miteinander, `/servers` zeigt beide. Ein Block, den s1 setzt, ist auf s2 sichtbar und umgekehrt, die Gegenprobe schlägt wie erwartet fehl. `save-all` schreibt die Region-Dateien beim Master. Bestanden.
- Spieler-Test (`player-test.sh`): Velocity 4.4.1 (offline, Modern Forwarding) vor beiden Servern, zwei headless Clients (`tools/m11b-test/mc-client`, MCProtocolLib `1.20.6-2-SNAPSHOT`). alice tritt über Velocity bei und landet auf s1, bob tritt über den Forced Host `s2.mpc-test` auf s2 bei. MultiPaper-`/servers` zeigt je einen Spieler pro Server. Beide sehen sich gegenseitig in der Tab-Liste und als Spieler-Entity. Ein Schwein, das per RCON auf s1 neben alice erscheint, sieht bob auf s2. Die Server-Logs enthalten keine Exceptions außer dem bekannten SSL-Rauschen. Bestanden.
- Grenze wie in 1.20.1: Ein Wechsel mit Velocitys `/server` zwischen zwei Servern desselben MultiPaper-Clusters wird abgewiesen („You are already logged in“). Velocity meldet sich beim neuen Server an, bevor es den alten verlässt, und MultiPaper lässt keinen zweiten Login zu, solange der Spieler auf einem anderen Server des Clusters ist. Spieler werden deshalb beim Beitritt auf einen Server verteilt (Forced Host oder Lastverteilung), nicht per `/server` umgezogen. **Behoben am 2026-12-30:** Der neue Server lässt den Login warten, bis der alte Server den Spieler gespeichert und abgegeben hat (`PlayerHandover`, höchstens 5 Sekunden). `/server` funktioniert seitdem innerhalb des Clusters. Darauf baut auch das Verschieben der Spieler beim Stoppen eines Servers auf (`PlayerEvacuation`).

Ablauf: `tools/m11b-test/proxy-setup.sh <testordner> <velocity-ordner>`, `cluster.sh <testordner>`, `sync-test.sh`, `player-test.sh <testordner> <client-installordner> <velocity-ordner>`. Der Testordner braucht `master/master.jar` und `s1`, `s2` mit `server.jar` (Bundler-Jar), `eula.txt`, `server.properties` (online-mode aus, RCON an, Passwort `mpctest`) und `multipaper.yml` (`master-connection.master-address: mpc-test-master:35353`, `my-name`). Den Client baut `gradle -p tools/m11b-test/mc-client -Pmcpl=<MCProtocolLib-Version> installDist`.

Gebaute Jars (lokal, nicht im Repo), Ordner `../MultiPaperCloud-m11b-work/dist/1.20.6/`:

| Jar | SHA-256 |
|---|---|
| `multipaper-paperclip-1.20.6-R0.1-SNAPSHOT-mojmap.jar` (Verteil-Jar) | `aec6097500fb974a46e9aaba28b5f328a9be8154cd522be8d5088827569ec81c` |
| `multipaper-bundler-1.20.6-R0.1-SNAPSHOT-mojmap.jar` (Testlauf ohne Download) | `f7217a1c730b1b0b12eafaaa213798843fef74a02bc78189964058a1e9f92a70` |
| `multipaper-master-2.12.3-all.jar` | `be26746ed526c1b26fbfd9c4e1f723438445695c91b851347cb3860f1d1bb61d` |

## 1.21.1: Ergebnis

Basis Purpur `ver/1.21.1` (803bf624), paperweight 1.7.3, Gradle 8.8, Java 21. Die Server-Commits aus 1.20.6 wurden per Cherry-Pick übernommen (142 von 143, Konflikte von Hand gelöst, rerere aktiv), dazu Commits für die API-Wechsel und für drei Fehler, die erst im Test auftraten.

Was dafür geändert wurde:

- Chunk-System: Paper nutzt seit 1.21 Moonrise (`ca.spottedleaf.moonrise…`). `NewChunkHolder`, `ChunkHolderManager`, `RegionFileIOThread`, `EntityLookup` und `ChunkEntitySlices` liegen in neuen Paketen; Zugriffe gehen über `moonrise$getChunkTaskScheduler()`, `moonrise$getEntityLookup()`, `moonrise$getTrackedEntity()`. `LevelChunk` bekommt wieder `getChunkHolder()` und `getPlayerChunk()` für den MultiPaper-Code. Die Tick-Liste `needsChangeBroadcasting` ist zurück, `UNLOAD_COOLDOWN` als Ticket-Typ ebenfalls.
- Licht: Starlight steckt in Moonrise; MultiPaper wartet über `StarLightInterface.ServerLightQueue.getChunkFuture` auf das Licht und liest Nibbles über `starlight$getBlockNibbles`.
- Dimensionswechsel und Respawn laufen über `DimensionTransition`; `PlayerRespawnPacket` überträgt jetzt den Respawn-Grund und den Zielort. Leinen hängen am Interface `Leashable` (MultiPaper ruft `Leashable.restoreLeashFromSave(entity)` auf). `InventoryView` ist ein Interface; die Slot-Korrektur für Spieler-Inventare steckt jetzt in `CraftAbstractInventoryView.convertSlot` statt in der API.
- Paper hat interne Scheduler-Aufgaben entfernt. MultiPaper bringt `CraftScheduler.scheduleInternalTask` und `MCUtil.scheduleTask` zurück (auf Purpurs `MinecraftInternalPlugin`, Fehler gehen ins Log „MultiPaper“).
- Kleinere API-Wechsel: `ResourceLocation.parse`, `GameProtocols.*_TEMPLATE`, `ChunkSerializer.read` mit `RegionStorageInfo`, `getPersistedStatus`, `CompoundTag.getAllKeys` statt `tags`. Paper `PooledObjects`/`PooledLinkedHashSets` gibt es nicht mehr.
- spark-paper `1.10.105-SNAPSHOT` ist nicht mehr veröffentlicht; der Build nutzt `1.10.119-SNAPSHOT`.
- Erzwungenes Neuladen eines Chunks: Meldet der Master einen weiter generierten Stand, entlädt MultiPaper den eigenen Proto-Chunk ohne Speichern und lädt ihn neu. In 1.21 liest die Weltgenerierung Nachbarchunks während sie läuft aus deren Holdern, und Moonrise erwartet für jeden Chunk mit Ticket einen Holder. Das Neuladen wartet deshalb, solange der Chunk oder ein Nachbar im Umkreis von 8 Chunks generiert wird, legt für einen Chunk mit Ticket sofort einen neuen Holder an (unter der Scheduling-Sperre der Nachbarn) und lässt einen inzwischen fertigen Chunk in Ruhe. Der Spieler-Chunk-Lader wartet einen Tick, wenn ein Chunk gerade neu geladen wird. Ohne das stürzte s2 im Spieler-Test reproduzierbar ab.

Weggelassen, weil in 1.21.1 überholt: der Cache für den Chunk-Status auf der Platte („Don't load chunk status from the disk“, Moonrise hat keinen), `cachedSingleHashSet` des externen Spielers.

Offen: wie 1.20.6 (Spawner-Performance, `doesRegionFileExist`, `WorldUUID`-Meldung beim ersten Start). In einem von drei Testläufen mit Fix (`test/1211e`) meldete s2 einmal „Failed to sync entity id“ für eine Minecart-Kiste: s2 hatte sie aus der Region-Datei geladen (dort steht keine Entity-ID), s1 schickte danach ein Update mit seiner ID. Das ist eine Warnung mit Stacktrace, kein Absturz; die Logik ist unverändert aus 1.20.x.

Test (2026-12-17, wie bei 1.20.6, Client mit MCProtocolLib `1.21-SNAPSHOT`): Ergebnis in `../MultiPaperCloud-m11b-work/test/1211f/` (`run-summary.txt`, `sync-test.txt`, `player-test.txt`, `player-test/`). Sync-Test bestanden; Spieler-Test bestanden (Beitritt über Velocity auf s1 und s2, `/servers` je ein Spieler, Tab-Liste und Spieler-Entity in beide Richtungen, Schwein von s1 auf s2 sichtbar, keine Exceptions in beiden Logs). Patches neu angewendet ergeben dieselben Bäume wie vor `rebuildPatches`.

Gebaute Jars (lokal, nicht im Repo), Ordner `../MultiPaperCloud-m11b-work/dist/1.21.1/`:

| Jar | SHA-256 |
|---|---|
| `multipaper-paperclip-1.21.1-R0.1-SNAPSHOT-mojmap.jar` (Verteil-Jar) | `abc764f1da0ca49af02393064efa4ff1550b2856b6cd3f86f7dcc27a97968dec` |
| `multipaper-bundler-1.21.1-R0.1-SNAPSHOT-mojmap.jar` (Testlauf ohne Download) | `272718c31192513c6e0a3eff151120302c4b8a92f98642ef1fd268653c11d21a` |
| `multipaper-master-2.12.3-all.jar` | `d38619c2d093525f14aa508e838123a9df63825150da3ebb787058440de2d7b9` |

## 1.21.4: Ergebnis

Upstream Purpur `ver/1.21.4` (Commit `51aafbc731b33dfebc4b6180970570cfbbd14d3c`), paperweight 2.0.0-beta.14, Gradle 8.12, Java 21.

Aufbau nach dem Hardfork, nach dem Muster der Purpur-Forks auf paperweight 2.0:
- `multipaper-server/minecraft-patches/sources`: 116 Datei-Patches auf die Minecraft-Quellen (enthält jetzt auch Moonrise unter `ca/spottedleaf/moonrise`).
- `multipaper-server/paper-patches/files`: 23 Datei-Patches auf `paper-server` (CraftBukkit, Spigot, Paper).
- `multipaper-api/paper-patches/files`: 15 Datei-Patches auf `paper-api`.
- `multipaper-server/src/main/java` und `multipaper-api/src/main/java`: die eigenen Klassen (`puregero.*`), keine Patches.
- `multipaper-server/build.gradle.kts.patch`, `multipaper-api/build.gradle.kts.patch`: Fork-Registrierung (`forks = purpur`, `activeFork = multipaper`), Abhängigkeiten und Branding.
- Erzeugte Bäume (`paper-server`, `paper-api`, `purpur-server`, `purpur-api`, `multipaper-server/src/minecraft`) sind ignoriert; `./gradlew applyAllPatches` erzeugt sie.

Portierung: 3-Wege-Merge je Datei (Basis Purpur 1.21.1, MultiPaper 1.21.1, Ziel Purpur 1.21.4), dann Konflikte und Compilerfehler von Hand. Wichtigste Anpassungen:
- `ChunkSerializer` ist jetzt `SerializableChunkData` (Record); `shouldSave` ist ein zusätzliches Feld, Entities und Block-Entities werden aus den Listen des Records vorgehalten.
- `RegionFileIOThread` heißt `MoonriseRegionFileIO`, `ChunkSystem`-Hooks liegen in `BaseChunkSystemHooks`.
- Timings gibt es nicht mehr (MultiPaper-Timer entfernt). `ChunkAccess.setUnsaved` heißt `markUnsaved`/`tryMarkSaved`.
- Positions-Sync: der Tracker sendet `ClientboundEntityPositionSyncPacket`; MultiPaper sendet und verarbeitet dieses Paket (dazu weiter `ClientboundTeleportEntityPacket` mit relativen Werten).
- `FoodData` kennt den Spieler nicht mehr; der Hunger-Sync läuft an den Aufrufstellen mit Spieler (Essen, Tick, Kuchen, Sättigungseffekt).
- Schadensquelle: `sweep`/`melting`/`poison` sind Schadensarten geworden; das Wire-Format bleibt (immer `false`). Explosionen senden den Rückstoß über `AddDeltaMovementPacket`.
- Rezeptbuch: wird zwischen Servern nicht synchronisiert, daher erlauben `RecipeCraftingHolder` und `handlePlaceRecipe` jedes Rezept (wie in 1.21.1 über `RecipeBook.contains`).
- javac braucht 4 GB Heap (`forkOptions.memoryMaximumSize`).

Prüfung:
- `applyAllPatches` zweimal: Bäume identisch (minecraft `9b3bae0598f15bc7ee6f9741e13788071dfff93c`, paper-server `8985244918eaf0550b03f8691d505ac35069ef91`, paper-api `d496e0f3f6d97167e7dc4a25af61e02232d7d295`).
- Test `test/1214b` (frische Welten, zwei Server, Master, Velocity 4.4.1, Client MCProtocolLib `1.21.4-SNAPSHOT`): SYNC TEST PASSED, PLAYER TEST PASSED (Beitritt über Velocity auf s1 und per Forced Host auf s2, `/servers`, Tab-Liste und Spieler-Entity in beide Richtungen, Schwein von s1 auf s2 sichtbar, keine Exceptions in den Logs).
- Der Test-Client wählt `setProtocol` jetzt per Parametertyp (1.21.4: `MinecraftProtocol`, 26.x: `PacketProtocol`).

Offen: dieselben Warnungen wie in 1.21.1 (Tick-Listen an noch generierende Chunks, Entity-Abmeldungen für entladene Chunks); kein Fehlerbild.

Nachtrag (beim 1.21.11-Port gefunden): Moonrise schreibt Region-Dateien über `RegionFileStorage.moonrise$startWrite/finishWrite`, nicht über `write()`. Der MultiPaper-Hook in `write()` greift daher nie: Chunks, Entities und POI landen lokal statt beim Master (in `test/1214` hat der Master keinen `region`-Ordner). In 1.21.4 fiel das nicht auf, weil die Spawn-Chunks geladen blieben. Der Fix aus 1.21.11 (siehe unten) muss nach 1.21.4 zurückportiert werden.

Rückport erledigt: Branch `feat/m11b-1214-writefix`, Commit `0b152cb` (auf `624e2eb`), nur `RegionFileStorage.java.patch`. Patches wenden identisch erneut an. Test `test/1214c`: Sync- und Spielertest bestanden, der Master hat `region` (r.0.0, r.0.-1, r.-1.0, r.-1.-1) und `entities`, 0 Lese-Timeouts. Jars (`dist/1.21.4`): Bundler `571288605e426ada3154dbe08091464bd9a1ebc6ef51b711d9a55e2a5a101dd0`, Paperclip `bccf43e89d80727fe6d62f9a1c028dcd3f3a92389a2bb28dae6bb8b5d8eef326`, Master `2aa982e4775411921cb6c3d92d8d668705895916d63b5f7ef98efa70c29ceee0`. Offen: der Master hat keinen `poi`-Ordner (in keiner Linie geprüft). 1.21.1 braucht den Fix nicht: in `test/1211b` hat der Master `region` und `entities`.

## 1.21.11: Ergebnis

Upstream Purpur `ver/1.21.11` (Commit `f57bd8659b5c3cbaf03984ee5a8ecdcc0849040a`), paperweight 2.0.0-beta.19, Gradle 9.2.0 (läuft nur mit Java 21 als Gradle-JVM), Java 21, Shadow `com.gradleup.shadow` 9.0.0 für den Master.

Portierung: 3-Wege-Merge der MultiPaper-Änderungen aus 1.21.4 (Basis Purpur 1.21.4) auf Purpur 1.21.11. Konflikte: 81 Minecraft-Dateien, 12 Paper-Server, 2 Paper-API; 9 Dateien sind umgezogen (u. a. `entity/animal/squid`, `entity/projectile/arrow`, `world/level/gamerules`). Wichtigste Anpassungen:
- NBT-Getter liefern `Optional`; Entity- und Spielerdaten laufen über `ValueInput`/`ValueOutput` (`TagValueOutput`, `TagValueInput`).
- `GameProfile` ist ein Record, Op-, Bann- und Whitelist-Einträge nutzen `NameAndId`, Ops `LevelBasedPermissionSet`.
- `ResourceLocation` heißt `Identifier`; Spielregeln liegen in `world.level.gamerules`, der Sync hängt an `CraftEventFactory.handleGameRuleSet`.
- Spawn: `LevelData.RespawnData` (mit Pitch) und `RespawnConfig` für Spieler; Raids werden per Codec gespeichert, `RaidUpdatePacket` überträgt den Codec-Zustand.
- Rüstung und Offhand liegen in `EntityEquipment`; der Inventar-Sync prüft sie im Tick und sendet Änderungen.
- Whitelist-Umschalten sitzt in `DedicatedServer.setUsingWhitelist`; der Tab-Complete-Hook in `CraftServer` entfällt (Methode gibt es nicht mehr).
- Netty darf `MinecraftServer` nicht vor dem Bootstrap anfassen (statischer Initialisierer erzeugt `GameRules`): `MultiPaperConnection.serverCreated`.
- Region-Schreiben: `RegionFileStorage.moonrise$startWrite/finishWrite` senden die Daten an den Master (`MultiPaper.writeRegionFileNBT`). Ohne das hielt der Master nach dem Entladen der Spawn-Suche-Chunks eine Lese-Sperre 60 s lang, und gleichzeitiges Laden auf zwei Servern hing.
- `RequestChunkPacket` serialisiert den eingepackten Chunk (`ImposterProtoChunk` ist nicht serialisierbar); `onCurrentChunkLoaded` und der Entity-Wiederholversuch laufen über den Chunk-Executor (läuft auch während `syncLoad`).
- Test-Client: `ClientboundAddEntityPacket` wird per Klassenname erkannt (Paket in MCProtocolLib verschoben); Client `1.21.11-1`.

Prüfung:
- `applyAllPatches` erneut: Bäume identisch (minecraft `af5832c5cc89bd2737a2d8b909a2b6ed161d3dc8`, paper-server `60d657908b6c217109616e73a67341d411d0bc77`, paper-api `3191e58619db8bc5189154df0b81ae2e45943a91`).
- Test `test/12111k`: SYNC TEST PASSED, PLAYER TEST PASSED, keine MultiPaperIO-Zeitüberschreitungen, der Master hat jetzt `region`-Daten.
- Test `test/12111final` (mit den Jars unten): SYNC TEST PASSED, alle Spieler-, Sicht- und Entity-Prüfungen ok; nur „keine Exceptions im Log von s1“ schlägt fehl (Warnung unten).

Offen:
- Entity-ID-Race: Laden beide Server denselben Bereich gleichzeitig, entsteht eine Kisten-Lore aus der Weltgenerierung (gleiche UUID) auf beiden mit verschiedenen Entity-IDs; der Abgleich meldet `Failed to sync entity id … for MinecartChest`. Tritt nicht auf, wenn die Server nacheinander laden; ähnlich schon in `test/1211e` (1.21.1). Ein Fix braucht, dass Proto-Chunk-Entities nur auf einem Server entstehen.
- `PlayerDataStorage.load(Player)` und der Spielerdaten-Hook vor `placeNewPlayer` sind in 1.21.11 anders verdrahtet (Laden über `NameAndId`); im Test unauffällig, nicht tiefer geprüft.

## 26.1.2: Ergebnis

Upstream Purpur `ver/26.1.2` (Commit `405ad831d5eb783cb0c8a21a36387f1633dd3eb4`), paperweight 2.0.0-beta.21, Gradle 9.4.1, Java 25 (Toolchain und `release` 25; der Master bleibt bei `release` 17). Minecraft 26.1 kommt ohne Verschleierung: die Jar-Tasks heißen `createBundlerJar` und `createPaperclipJar` (kein `Mojmap` mehr). Der Testcontainer (`debian:12`) braucht ein JDK mit älterer glibc: Temurin 25 aus `~/.gradle/jdks` statt des Arch-OpenJDK 25.

Portierung: 3-Wege-Merge der MultiPaper-Änderungen aus 1.21.11 (Basis Purpur 1.21.11) auf Purpur 26.1.2. Konflikte: 72 Minecraft-Dateien, 3 Paper-Server, 0 Paper-API. Vier Dateien gibt es nicht mehr: `EndDragonFight` heißt jetzt `EnderDragonFight` (SavedData mit Codec), `DimensionDataStorage` heißt `SavedDataStorage`, `LegacyStructureDataHandler` ist weg (Hook entfällt), `WorldUUID` ist durch `PaperWorldLoader` ersetzt (UID kommt vom Master). Wichtigste Anpassungen:

- `ChunkPos` ist ein Record (`x()`, `z()`, `pack()`, `containing()`, `unpack()`); `ServerLevel.levelStorageAccess` ist weg, MultiPaper nutzt den Bukkit-Weltnamen.
- Neues Ordnerlayout `world/dimensions/<namespace>/<dimension>/…`: `MultiPaper.getWorld(File)` bildet den Dimensionsordner auf den Bukkit-Weltnamen ab (sonst passten Region-Schreibzugriffe und Chunk-Sperren beim Master nicht zusammen). `LevelStorageSource.readExistingSavedData` und die Migrationsprüfung (`WorldFolderMigration.hasCurrentPaperData`) lesen über den Master; vorher startete der zweite Server eine Weltmigration und brach mit `Overworld settings missing` ab.
- Wetter liegt in `WeatherData` (SavedData je Welt): Hook in `setRaining`/`setThundering`, `MultiPaperRainHandler` und `WeatherUpdatePacket` arbeiten darauf. Zeit läuft über Welt-Uhren: `TimeUpdatePacket` nutzt `getDefaultClockTime()` und `clockManager().setTotalTicks`, die Spielzeit über `serverLevelData`.
- Angriffe kommen in einem eigenen Paket (`ServerboundAttackPacket`); `handleAttack` leitet sie wie Interaktionen an den Besitzer-Server weiter. `ServerboundInteractPacket` ist ein Record ohne Action.
- `SimpleContainer` hat keine Listener mehr: `PlayerEnderChestContainer.setChanged()` ruft den `MultiPaperEnderChestHandler`.
- `ChunkMap.newTrackerTick` überspringt Entities ohne Chunk-Daten; ein externer Spieler auf s2 ließ den Server sonst abstürzen (NPE auf `moonrise$getChunkData()`). Ursache offen.

Neu angewendet und gegengeprüft: die Bäume sind identisch (Minecraft-Baum und Paper-Bäume nach `applyAllPatches` unverändert).

Test `test/2612d` (Velocity 4.4.1, MCProtocolLib 26.1-1): Sync-Test bestanden; Spielertest: Join über Velocity auf s1 und s2, Tab-Liste und Spieler-Entity in beide Richtungen, Schwein von s1 bei bob auf s2 sichtbar, alles ok. Der Master hat `world/region` und `world/entities`, 0 Lese-Timeouts. Einziger Fehlschlag: im Log von s1 die bekannte Entity-ID-Race-Warnung (`Failed to sync entity id 8192 for MinecartChest`), siehe 1.21.11; wird nur dokumentiert (Entscheidung in M11a).

Jars (`dist/26.1.2`, SHA-256):

- `multipaper-bundler-26.1.2-R0.1-SNAPSHOT.jar`: `2d97a4c19fd34bb6ac458564d80c102ef25a770f81eee934646f0561ca098efe`
- `multipaper-paperclip-26.1.2-R0.1-SNAPSHOT.jar`: `1aa07a4caf9555187074af9b452a864c3a06082d4fd03af8890a283ccfaac041`
- `multipaper-master-2.12.3-26.1.2.jar`: `2967f2f6c48b949b1edad2ac074c1d19bcce5821153d8cff518fc03d6ed02f4f`

Offen: Ursache der fehlenden Chunk-Daten beim externen Spieler; `TimeUpdatePacket` synchronisiert nur die Standard-Uhr der Welt; `poi` beim Master nicht geprüft; Saved-Data-Cache in `MultiPaper.readData` ist nur nach Dateinamen geschlüsselt (gleiche Namen in mehreren Dimensionen).

## 26.2: Ergebnis

Upstream Purpur `ver/26.2` (Commit `3f5d9c0e80b56812c1694e014d44fabf540a4cad`), paperweight 2.0.0-beta.21, Gradle 9.4.1, Java 25. Purpur hat ein neues Teilprojekt `purpur-checkstyle`; MultiPaper baut es nicht mit (`tools/mkbuild1214.py` entfernt Checkstyle aus dem API-Build, die Javadoc-Tags stehen direkt drin).

Portierung: 3-Wege-Merge der MultiPaper-Änderungen aus 26.1.2 auf Purpur 26.2. Konflikte: 17 Minecraft-Dateien, 3 Paper-Server, 0 Paper-API. Anpassungen:

- Entity-IDs werden jetzt im Konstruktor vergeben; dort steht nun `MultiPaperEntityIdManager.next()`.
- Paper macht einige Felder nicht mehr öffentlich; MultiPaper macht `LevelChunk.level`/`loaded`, `ServerLevel.chunkSource`, `LevelStorageAccess.levelDirectory`, `LevelChunkSection.states`, `FoodData.foodLevel`/`saturationLevel` und `Mob.goalSelector` selbst öffentlich.
- Der Versions-Check liegt jetzt in `PaperServerInternalAPIBridge.getVersionFetcher`; `Leashable.forceDrops` gibt es nicht mehr (MultiPaper-Zeile entfällt).
- `ClientboundSetPlayerTeamPacket.Parameters` ist ein Record; `loadEntityRecursive` nimmt eine `EntitySpawnRequest`.

Neu angewendet und gegengeprüft: identisch. Test `test/262a` (MCProtocolLib 26.2): Sync-Test und alle Spielerprüfungen bestanden, beide Logs ohne Exceptions; Master hat `world/region` und `world/entities`.

Jars (`dist/26.2`, SHA-256):

- `multipaper-bundler-26.2-R0.1-SNAPSHOT.jar`: `67301304cdf147b47e94c69e673b1473a73b9f2fc61a28f7c6f05420d72e362c`
- `multipaper-paperclip-26.2-R0.1-SNAPSHOT.jar`: `d19129a5f1909d88c9fcbf47898de6dd45f65f29fad3437152ec0ae10c704919`
- `multipaper-master-2.12.3-26.2.jar`: `49e9fcec255592d1c34824a69314b3170aef3ccbc391f5e4c6d72425d30c0610`

Offen wie 26.1.2; dazu: andere Aufrufer von `ServerLevel.getNextEntityId()` nutzen den Vanilla-Zähler.


## Entity-ID-Race und externe Spieler im Tracker (2026-12-18)

Auf Wunsch des Eigentümers („alle Versionen ab 1.20.1 ohne Fehler nutzbar“) behoben statt nur dokumentiert.

- Entity-ID-Race: Lädt ein Server eine Entity, die schon in seiner Welt ist, mit der ID des besitzenden Servers, stand vorher „Failed to sync entity id“ im Log und die ID blieb falsch. Jetzt übernimmt die Entity die ID: `EntityLookup.multiPaperChangeEntityId` verschiebt den Eintrag atomar (`putIfAbsent`), der Tracker wird ab- und wieder angemeldet (`Entity.multiPaperSyncId`). Ist die ID schon von einer anderen Entity belegt, bleibt die alte ID und es gibt eine Warnung. Werkzeug: `tools/fix-entityid.py` (Arbeitsordner).
- Tracker: Ein externer Spieler kann im Tracker stehen, bevor seine Chunk-Daten existieren (Absturz mit NPE in `ChunkMap.newTrackerTick`). Ein einfaches Überspringen versteckte ihn dauerhaft (bob sah alice nicht). Jetzt sucht der Tracker die Spieler in der Nähe über die Chunk-Position, und der Chunk-Status wird auf null geprüft. Werkzeug: `tools/fix-trackerguard.py`.

| Linie | Zweig | Commit | Test |
|---|---|---|---|
| 1.21.4 | `feat/m11b-1214-writefix` | `001e7b4` | `test/1214fix2` grün |
| 1.21.11 | `feat/m11b-12111-trackerguard` | `1a03085` (ID-Fix in `f168d13`) | `test/12111fix2` grün |
| 26.1.2 | `feat/m11b-2612-fixes` | `9de1e53` | `test/2612fix` grün |
| 26.2 | `feat/m11b-multipaper-ports` | `314edda` | `test/262d` grün |

Jeweils: Patches identisch neu angewendet, Logs ohne „Failed to sync entity id“.

Nachtrag für die älteren Linien (gleicher Fix; bei 1.20.x über Papers altes Chunk-System mit `StampedLock`, Werkzeug `tools/fix-entityid-120.py`):

| Linie | Zweig | Commit | Test |
|---|---|---|---|
| 1.20.1 | `feat/m11b-1201-idfix` (ab `main`) | `2d44dbd` | `test/1201fix4` grün |
| 1.20.6 | `feat/m11b-1206-idfix` | `1a89289` | `test/1206fix2` und `test/1206fix3` grün |
| 1.21.1 | `feat/m11b-1211-idfix` | `ace7c72` | `test/1211fix` grün |

- 1.20.6 brauchte zusätzlich eine Absicherung im Chunk-Loader: Ein Chunk in der Generierungs-Warteschlange kann gerade mit den Daten eines anderen Servers neu geladen werden (s2 stürzte beim Join mit einer NPE ab). Die Warteschlange wartet jetzt einen Tick; 1.21.1 hatte das schon.
- 1.20.1 baut hier mit Gradle 8.8 und Java 21 statt 8.3 und 17 (kein JDK 17 auf dem Rechner). Das ist nur eine lokale Einstellung im Worktree und nicht committet; der Commit enthält nur den Patch.
- Test-Client für 1.20.1: MCProtocolLib 1.20-2 (alte Paketnamen, Spieler kommen über `ClientboundAddPlayerPacket`). Die angepasste Kopie liegt im Arbeitsordner (`mc-client-120`).
- Testumgebung: `tools/m11b-test/start.sh` hängt den Zertifikatsspeicher des Hosts schreibgeschützt ein. Temurin verweist auf `/etc/ssl/certs/java/cacerts`, das in debian:12 fehlt; 1.20.1 meldete sonst beim Start eine Exception der Mojang-Anmeldung.

## 26.3: Ergebnis

Upstream Purpur `ver/26.3` (Commit `f819952d96ff5fa5304ddcd0a15616a0bfb58174`), paperweight 2.0.0-beta.24, Gradle 9.8.0, Java 25. Purpur nutzt Checkstyle jetzt auch im Server-Build; `tools/mkbuild1214.py` entfernt es dort ebenfalls.

Merge aus 26.2: Konflikte in 18 Minecraft-Dateien und 2 Paper-Server-Dateien, Paper-API ohne. Anpassungen:

- Viele Pakete sind Records (`id()`, `hand()`, `hitResult()`, Licht-Paket); `FriendlyByteBuf`-Helfer ersetzt durch Stream-Codecs (`AddPendingMessagePacket`, `SetPlayerChatStatePacket`).
- `ServerEntity.updateInterval` ist ein `UpdateInterval`-Objekt; der inaktive Tracker nutzt `nextInterval`.
- Die Bewegung kommt als Positionspfad; MultiPaper übernimmt die Endposition.
- `ServerboundAcceptTeleportationPacket` trägt eine Position; MultiPaper sendet die Position nach dem lokalen Teleport.
- `DedicatedServer`: MultiPaper-Befehle werden nach `PurpurConfig.registerCommands()` registriert.

Test `test/263a` (MCProtocolLib 26.3-4): Sync- und Spielertest bestanden, Logs ohne Exceptions. Commit `e0ccbb7`.

Jars (`dist/26.3`, SHA-256):

- `multipaper-bundler-26.3-R0.1-SNAPSHOT.jar`: `eddf573982e53bfd582f29e1e8a9b1d7108be99aaa64eac38282786d0f36d6dd`
- `multipaper-paperclip-26.3-R0.1-SNAPSHOT.jar`: `e21c08b31512c6f02001a5fa03f24dfe6c0de7df706669e0e6f7d371799f5ac3`
- `multipaper-master-2.12.3-26.3.jar`: `0e83a42f52c1aceef598721937eb51a687aed6dbbf3ec1022a30edf1b69a34b9`

Offen: Pause und Rate der neuen Uhren (`setClockPaused`/`setClockRate`) werden nicht zwischen Servern synchronisiert; Teleport eines Spielers durch einen externen Server nicht eigens getestet.

## 26.4: Ergebnis

Upstream Purpur `ver/26.4` (Commit `5b3847156492ca6b602466d857fb08b31cd84b30`), paperweight 2.0.0-beta.24, Gradle 9.9.3, Java 25.

Merge aus 26.3: Konflikte in 24 Minecraft-, 4 Paper-Server- und 1 Paper-API-Datei. Anpassungen:

- Befehlsargumente sind `SerializableArgument`; `BanListGameProfileArgument` neu geschrieben (meldet sich als Game-Profile-Argument); die Registrierung in `ArgumentTypeInfos` entfällt.
- `spigot.yml` ist in die Paper-Konfiguration gewandert; die MultiPaper-Overrides per Systemeigenschaft `spigot.*` entfallen, `paper.global.*`/`paper.world.*` bleiben.
- Der Tracker sendet Änderungen in einem eigenen Durchlauf; MultiPaper überspringt ihn an Ticks des inaktiven Trackers.
- Paper-Konfiguration nutzt `org.geysermc.configurate`.
- Der Handshake prüft das Peer-Geheimnis von MultiPaper vor der neuen 26.4-Annahmeprüfung.

Test `test/264a` (MCProtocolLib 26.4-SNAPSHOT): Sync- und Spielertest bestanden, Logs ohne Exceptions. Commit `79c69b9`.

Jars (`dist/26.4`, SHA-256):

- `multipaper-bundler-26.4-R0.1-SNAPSHOT.jar`: `f1607b0cdaa4f2e5086e8e9a325e46c8fc2a6d5641bd147ab1cb14a2a540b45a`
- `multipaper-paperclip-26.4-R0.1-SNAPSHOT.jar`: `52255b98ddbb12dd6e5c200277eb362f482be7f72061f313b6636360d59056df`
- `multipaper-master-2.12.3-26.4.jar`: `4c4d2e4092c8fa97b1ec0f41778ec0da7b257aa5be7c6a2a40a2ba9e4579721e`

Offen: `/pardon` mit dem neuen Argument im Spiel prüfen; Test-Client ist ein Snapshot (kein MCProtocolLib-Release für 26.4).

## Stand `-4` (2026-12-30 bis 2027-01-01)

Neu in allen neun Linien: mehrere Master mit Übernahme (`server/cluster`), Passwort und Verschlüsselung (Noise NNpsk2, `mastermessagingprotocol/secure`), Plugin-Ordner auf dem Master (`PluginFolder`), Wechsel mit `/server` (`PlayerHandover`), Verschieben der Spieler beim Stoppen (`PlayerEvacuation`), `/tick sprint` auf allen Servern (ab 1.20.6). Der Master ist in allen Linien dieselbe Datei. Server und Master müssen zusammen aktualisiert werden.

Behobene Fehler, die erst in den Dauertests auftraten:

- **Zwei Server warten aufeinander:** Während der Hauptthread in `syncLoad` wartet, laufen nur Aufgaben des `mainThreadProcessor`. Antworten an andere Server, die auf anderem Weg in den Hauptthread kamen, standen still. Sie laufen jetzt alle über den `mainThreadProcessor`; Entity-Anfragen belegen keinen der 16 Lese-Plätze mehr.
- **Abgebrochene Chunk-Erzeugung:** `NewChunkHolder.onChunkGenComplete` beendete `onCurrentChunkLoaded` beim Abbruch nicht. Der andere Server wartete 15 Sekunden.
- **Absturz „Exception ticking world“:** Ein Netzwerk-Thread hat einen Chunk gelesen, während der Hauptthread ihn fertigstellte. Solche Chunks werden jetzt im Hauptthread gelesen.
- **Chunk ohne Besitzer:** Gehört ein Chunk gerade keinem Server, hat jeder Server Schaden nur bei sich angewendet. Ein dort getötetes Tier lebte auf dem anderen Server weiter. Die Gesundheit wird jetzt gesendet, und eine ältere Nachricht belebt ein totes Tier nicht wieder.
- **Boote, Loren, Aussteigen an der Grenze, Kolben, Trichter, schnelle Änderungen am selben Block:** siehe README, Abschnitt "New in the `-4` releases".

Ergebnis der Tests mit den Dateien des Releases (Zwischenstand `m21`): 135 von 135 Spielertests (15 Arten, 9 Linien), 33 von 33 Master-Fälle, 9 von 9 Abgleiche des Plugin-Ordners, keine Absturzberichte. Ein Master-Fall (26.3, Passwort) lief beim ersten Mal nicht gültig, weil alte Container denselben Namen hatten, und bestand in der Wiederholung. Der Passwort-Fall für 1.20.1 wurde zuletzt mit `m17` geprüft.

Lasttest mit SoulFire (60 Java- und 2 Bedrock-Spieler, drei Server): 1.21.1 und 26.2 im Mittel bei 20 TPS, alle Blockprüfungen richtig. Kurz nach dem gleichzeitigen Beitritt wurden 4 (1.21.1) und 13 (26.2) Test-Spieler mit "Flying is not enabled" getrennt. Dasselbe geschieht mit normalem Purpur 26.2 (3 Spieler) und nicht mit 20 Spielern: Die Test-Clients bleiben unter Last mitten im Sprung stehen. Auf Servern mit vielen gleichzeitigen Beitritten hilft `allow-flight=true`.

Bekannt und beabsichtigt: Ein Server, der stoppt, während kein Master erreichbar ist, wartet auf einen Master. Deshalb zuerst die Server stoppen, dann die Master.
