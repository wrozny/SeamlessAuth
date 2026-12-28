# Seamless Auth

A Minecraft mod (Forge 1.20.1) that adds password login to servers running in offline mode (`online-mode=false`). Without it, anyone can join such a server under any name.

| Player | First join | Every later join |
| --- | --- | --- |
| with the mod | a password is generated and registered automatically | automatic login |
| without the mod | `/register <password> <password>` | `/login <password>` |

- **Until they log in, players can do nothing:** no moving, digging, chatting or touching the inventory. Other players do not see them, and mobs do not attack them. They wait at the world spawn, so nobody learns where the owner of a name left the game.
- **Nobody can kick a logged-in player** by joining under the same name.
- **The server stores only password hashes**, and a client with the mod sends the password encrypted.
- **An operator can unlock a player** who lost their password: `/seamlessauth unlock <name>`.

### Two modes

The table above describes the normal mode. The operator can choose a stricter one with `forceSeamlessLogin = true` in `config/seamlessauth-server.toml`:

| | Normal mode (default) | `forceSeamlessLogin = true` |
| --- | --- | --- |
| Password checked | after joining | while connecting |
| Right password saved | logs in automatically | joins at once |
| No saved password for a taken name | waits at the spawn and must type `/login` | refused, never enters the world |
| Player without the mod | `/register` and `/login` | refused |

In both modes, a new name belongs to the first person who joins with it. Use the whitelist to decide who may do that.

The mod shows a hint about `/register` or `/login` only to a player who has to type it. A successful login shows no message.

The mod does not need any other mods. It was made with the TerraFirmaGreg-Modern 0.13.21 modpack (Forge 47.4.13) in mind.

> **Project status:** the mod works on a real Forge 47.4.13 server, for clients with and without the mod. It has not yet been tested with the full TerraFirmaGreg-Modern modpack or on a server with many players. Before relying on it, go through the [in-game test list](docs/DESIGN.md#6-in-game-tests).

## Installation

You need Minecraft 1.20.1 with Forge 47. The same `.jar` file works on both sides. You can [build it yourself](#building) or [download it from GitHub Actions](#prebuilt-file-from-github-actions).

**Server**

1. Put the file in the `mods/` folder.
2. Set `online-mode=false` in `server.properties`.
3. Start the server. The log should show `Seamless Auth: 0 accounts, server key fingerprint ...`.
4. Register the operators' names first. The next steps, configuration and backups are covered in the [operator guide](docs/OPERATOR.md).

**Client (optional)**

Put the file in the `mods/` folder of your game instance. After updating a modpack, check that it is still there. With `forceSeamlessLogin = true`, every player needs the mod.

**Updating:** replace the file on the server and on all clients at the same time. A player with a different version of the mod may not be able to join.

## For players with the mod

Passwords are stored in `seamlessauth/client/credentials.json` in the instance folder. **Do not share this file, and keep a backup of it.** When you move the game to another computer, copy this file too.

To see, copy or change a password, open **Mods**, select **Seamless Auth** and click **Config**. This works from the main menu and from the pause menu. To change a password, first join the server it belongs to. You can type your own or generate one.

Generated passwords have 24 letters and digits, without the ones that are easy to confuse (`I`, `l`, `1`, `O`, `o`, `0`). Longer passwords created by earlier versions keep working.

| Command | What it does |
| --- | --- |
| `/authclient password` | copies the password to the clipboard, so you can log in from a computer without the mod |
| `/authclient trust` | confirms a new server key or address |

If you set your password earlier without the mod, type `/login <password>` one more time. The mod will remember it. This works only in the normal mode; with `forceSeamlessLogin = true`, ask an operator to unlock your name.

If the server's key or address has changed, the mod does not send the password until you confirm it: with `/authclient trust`, or on the screen shown when `forceSeamlessLogin` is on.

## Building

### Requirements

- **JDK 17 or 21**, for example [Eclipse Temurin](https://adoptium.net/temurin/releases/?version=17). Check with `java -version`. If you only have 21, Gradle downloads Java 17 for compilation by itself.
- **An internet connection** for the first build. Gradle downloads itself, Minecraft and Forge.
- **About 4 GB of free RAM.**

### Step by step

1. Get the code and enter its folder:

   ```
   git clone https://github.com/wrozny/SeamlessAuth.git
   cd SeamlessAuth
   ```

2. Build the mod. This also runs the tests.

   Windows:

   ```
   .\gradlew.bat build
   ```

   Linux and macOS:

   ```
   ./gradlew build
   ```

3. The finished mod is `build/libs/seamlessauth-forge-1.20.1-1.0.0.jar`.

The first build takes a few minutes, later ones are much faster. Do not use the file from `build/devlibs/`: it does not work in the game.

### Prebuilt file from GitHub Actions

GitHub builds the mod after every change, so you do not have to install anything. If there is no successful run, [build the mod yourself](#step-by-step).

1. Open the [Actions](https://github.com/wrozny/SeamlessAuth/actions) tab and select the latest successful **Build** run.
2. Download `seamlessauth` from the **Artifacts** section and unpack it. The `.jar` file is inside.

You must be signed in to GitHub. Files are kept for 7 days.

### Running from source

| Command | What it does |
| --- | --- |
| `gradlew runServer` | test server in `run/server` |
| `gradlew runClient` | game with the mod in `run/client` |
| `gradlew test` | tests only |

The server stops the first time. Accept the EULA in `run/server/eula.txt`, set `online-mode=false` in `run/server/server.properties` and start it again. Then connect to `localhost` in the game.

### If the build fails

| Symptom | What to do |
| --- | --- |
| `JAVA_HOME is not set` or `Unsupported class file major version` | install JDK 17 and point `JAVA_HOME` to it |
| `Permission denied` when running `./gradlew` | `chmod +x gradlew` |
| download error | check your internet connection, firewall and VPN, then run `gradlew build --refresh-dependencies` |
| out of memory | close other programs or lower `-Xmx3G` in `gradle.properties` |

## Documentation

- [Operator guide](docs/OPERATOR.md): configuration, commands, backups, common problems
- [Design](docs/DESIGN.md): login flow, cryptography, threats, tests
- [Publishing on CurseForge](docs/CURSEFORGE.md)
- [AGENTS.md](AGENTS.md): rules for people working on the code

The mod does not encrypt the whole connection and has not had an external audit. See [what it does not protect against](docs/OPERATOR.md#what-the-mod-does-not-protect-against).

## Contributing and license

The mod is released under the [MIT](LICENSE) license: you may use, change and redistribute it, including in modpacks. Forks and pull requests are welcome. Read [AGENTS.md](AGENTS.md) before changing the code.
