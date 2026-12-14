# SWLegende Moderation (Velocity Proxy Plugin)

Professionelles, netzwerkweites **Ban-, Mute- und Moderationssystem** für **Velocity Proxy (3.3 / 3.4+)** mit **vollständiger LuckPerms-Unterstützung**, **SQLite & MySQL/MariaDB** sowie einem **direkt im Plugin integrierten Discord-Bot (JDA)**.

## Features

- **Vordefinierte Ban- & Mute-Gründe mit IDs**:
  - `/ban` zeigt alle erlaubten Ban-Gründe (ID `1` bis `11`) im sauberen Format `↳ 1 » CLIENT-MODS [∞]` inklusive Klick-Vorschlag.
  - `/mute` zeigt alle erlaubten Mute-Gründe (ID `1` bis `8`) im Format `↳ 1 » SLIGHTLY [12h 0m 0s]`.
  - `/ban <Spieler> <ID>` & `/mute <Spieler> <ID>` (sowie optional `custom <Dauer|perm> <Grund...>` für Admins).
  - Unterstützt Online- und Offline-Spieler (Datenbank + automatischer Mojang-API-Lookup).
- **Modernes MiniMessage-Design**:
  - **Prefix**: Fetter Rot-Schwarz-Gradient **Moderation** (`<gradient:#FF2020:#2B0505><bold>Moderation</bold></gradient>`).
  - **Ban-Screen**: Durchgestrichene Trennlinien, grün-türkiser Gradient **swlegende.de**, Dauer & verbleibende Zeit, Grund, Ban-ID und Entbannungsantrag (`www.swlegende.de/go/ea`).
  - **Mute-Nachricht**: Chat-Block + Blockieren konfigurierbarer Chat-Befehle (`/msg`, `/tell`, `/r`, `/me`, ...) mit verbleibender Zeit, Grund und klickbarem Link `www.swlegende.de/go/ea`.
- **Integrierter Discord-Bot (läuft direkt auf dem Proxy-Server)**:
  - Erstellt automatisch pro Ban/Mute einen eigenen **Discord-Thread** (`<Spieler>-<Timestamp>`) im konfigurierten Kanal und postet das ausführliche **SWLegende Ban/Mute Embed** inkl. Spielerkopf-Thumbnail, ID, Staff, Grund, Zeitraum & Footer.
  - Postet kompakte **Log-Embeds** im Ban-Log- und Mute-Log-Kanal (Rot = Ban/Mute, Grün = Unban/Unmute, Gelb = Verkürzung) sowie Updates im bestehenden Fall-Thread.
- **Team-Benachrichtigungen (`/notify on` / `/notify off`)**:
  - Live-Meldungen im Chat bei Ban, Mute, Unban, Unmute und Verkürzung (pro Teammitglied dauerhaft in der Datenbank gespeichert).
- **Lückenlose LuckPerms-Permissions** für jeden Befehl, jeden einzelnen Grund und jeden Bypass.

---

## Befehle & LuckPerms Permissions

| Befehl | Beschreibung | Permission |
| --- | --- | --- |
| `/ban` | Zeigt alle erlaubten Ban-Gründe | `moderation.ban` |
| `/ban <Spieler> <ID>` | Bannt Spieler mit Grund-ID | `moderation.ban` + `moderation.ban.reason.<id>` (oder `moderation.ban.reason.*`) |
| `/ban <Spieler> custom <Dauer\|perm> <Grund>` | Custom-Ban | `moderation.ban` + `moderation.ban.custom` |
| `/mute` | Zeigt alle erlaubten Mute-Gründe | `moderation.mute` |
| `/mute <Spieler> <ID>` | Mutet Spieler mit Grund-ID | `moderation.mute` + `moderation.mute.reason.<id>` (oder `moderation.mute.reason.*`) |
| `/mute <Spieler> custom <Dauer\|perm> <Grund>` | Custom-Mute | `moderation.mute` + `moderation.mute.custom` |
| `/unban <Spieler\|#ID> [Notiz]` | Hebt einen aktiven Ban auf | `moderation.unban` |
| `/unmute <Spieler\|#ID> [Notiz]` | Hebt einen aktiven Mute auf | `moderation.unmute` |
| `/shorten ban <Spieler\|#ID> <Dauer>` (oder `/shortenban`) | Verkürzt einen Ban (`[VERKÜRZT]`) | `moderation.shorten.ban` (oder `moderation.shorten.*`) |
| `/shorten mute <Spieler\|#ID> <Dauer>` (oder `/shortenmute`) | Verkürzt einen Mute (`[VERKÜRZT]`) | `moderation.shorten.mute` (oder `moderation.shorten.*`) |
| `/notify [on\|off]` | Team-Benachrichtigungen an-/ausschalten | `moderation.notify` |
| `/check <Spieler\|#ID>` (Aliases: `/baninfo`, `/history`) | Aktive Strafen & Verlauf einsehen | `moderation.check` (+ `moderation.history` für Verlauf) |
| `/report <Spieler> [Grund]` | Spieler melden (GUI-Fenster / Auswahlmenü) | *(keine Permission nötig)* |
| `/reports [accept\|deny <ID> [Notiz]]` | Offene Reports ansehen & bearbeiten | `moderation.report.see` / `moderation.report.manage` |
| `/moderation status` / `/moderation permissions` | Status & Permissions anzeigen | `moderation.admin` |
| `/moderation reload` | Lädt `config.yml` & Discord-Bot neu | `moderation.reload` |
| *(Schutz)* | Schutz vor Ban / Mute / Report | `moderation.ban.bypass` / `moderation.mute.bypass` / `moderation.report.bypass` |
| *(Override)* | Darf geschützte Spieler bestrafen | `moderation.ban.bypass.override` / `moderation.mute.bypass.override` |
| *(Vollzugriff)* | Alle Moderationsrechte | `moderation.*` |

---

## Report-System (GUI, Discord-Thread & Staff-Webseite)

- **`/report <Spieler>`**: Öffnet über den Plugin-Messaging-Channel `swlegende:moderation` das Report-GUI auf dem Backend-Server (`IRON_SWORD` = Hacking / `CLIENT-MODS`, `PAPER` = `CHAT`, `PISTON` = `BUG-USING`, `GOLDEN_APPLE` = `TEAMING`, `LEATHER_CHESTPLATE` = `SKIN`, `NAME_TAG` = `USERNAME`, `BARRIER` = `BEHAVIOUR`). Antwortet der Backend-Server nicht binnen 350ms mit `REPORT:ACK`, erscheint automatisch ein farbiges klickbares Auswahlmenü im Chat.
  - **Backend-Protokoll (`swlegende:moderation`):**
    - Velocity → Backend: `REPORT:OPEN|<targetUuid>|<targetName>|<guiTitle>|<id~key~name~material~slot~color~desc;;...>`
    - Backend → Velocity (sofort beim Öffnen): `REPORT:ACK|<targetUuid>`
    - Backend → Velocity (bei Item-Klick): `REPORT:SUBMIT|<targetUuid>|<targetName>|<reasonKey>`
- **Discord-Thread & Embed**: Erstellt im Kanal `discord.channels.report-threads-channel-id` einen eigenen Thread (`Report-<Spieler>-<ID>`) mit dem roten SWLegende-Report-Embed (Spielername, Ersteller, Grund, Servername, Report-ID, Status) und pingt direkt darunter die konfigurierten Rollen (`discord.report-ping-role-ids`: `1579441004187090954`, `1579441007177502800`).
- **Staff-Webseite (`/ea/staff`)**: Eigener Bereich **Reports** unterhalb der Trennlinie in der Sidebar (`Offene Reports`, `Deine Reports`, `Abgeschlossene Reports`) mit Claim/Unclaim, Team-Notizen, 24h-Chatlog des gemeldeten Spielers sowie Annahme/Ablehnung inkl. Live-Sync zu Discord & Minecraft.

---

## Installation & Einrichtung

1. **Plugin bauen oder fertige `.jar` kopieren**:
   ```bash
   mvn clean package
   ```
   Die fertige Plugin-Datei liegt unter `target/swlegende-moderation-1.0.0.jar`.
2. In den `plugins/`-Ordner deines **Velocity-Proxys** legen und Proxy starten.
3. `plugins/swlegende-moderation/config.yml` öffnen und deine **Discord-Bot-Daten** (und optional MySQL/MariaDB) eintragen:
   - `discord.bot-token`
   - `discord.channels.ban-threads-channel-id`
   - `discord.channels.mute-threads-channel-id`
   - `discord.channels.ban-log-channel-id`
   - `discord.channels.mute-log-channel-id`
   - `discord.channels.report-threads-channel-id`
   - Optional: `discord.brand-icon-url` (Direktlink zu eurem SWLegende-Logo)
4. Ingame `/moderation reload` ausführen (oder Proxy neu starten) und mit `/moderation status` prüfen!

> **Hinweis für Minecraft 1.19.1+ Chat-Mutes auf Velocity:**  
> Da Velocity bei signiertem Chat (MC 1.19.1+) standardmäßig keine Chat-Pakete direkt abbrechen darf, empfiehlt sich auf modernen Velocity-Netzwerken das kostenlose Begleit-Plugin **SignedVelocity** (oder deaktiviertes Chat-Signing auf den Backend-Servern).
