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
| 1.20.6 | offen | offen | offen | offen | offen |
| 1.21.1 | offen | offen | offen | offen | offen |
| 1.21.4 | offen | offen | offen | offen | offen |
| 1.21.11 | offen | offen | offen | offen | offen |
| 26.1.2 | offen | offen | offen | offen | offen |
| 26.2 | offen | offen | offen | offen | offen |
| 26.3 | offen | offen | offen | offen | offen |
| 26.4 | offen | offen | offen | offen | offen |
