# Publishing on CurseForge

First run the [in-game tests](DESIGN.md#6-in-game-tests).

## Before building

1. On the project page select the **MIT** license, the same as in `LICENSE` and `mods.toml`.
2. Raise `mod_version` in `gradle.properties` for every release.

## Form

- **Name:** Seamless Auth (the name should be in English, without the game name or version number)
- **File:** `build/libs/seamlessauth-forge-1.20.1-1.0.0.jar`
- **Loader and version:** Forge, 1.20.1, Java 17
- **Environment:** server required, client optional
- **Logo:** 400×400 px, your own, not in .webp format
- **Changelog:** required for every file

The description must start in English. Translations can be added below it.

## Description to paste

> **Seamless Auth** adds password protection to servers that run in offline mode, where anyone can otherwise join under any name.
>
> - **With the mod on the client:** a strong password is generated and registered on the first join. Every later login is automatic. The password is encrypted in transit and unique to each server.
> - **Without it:** players can still join, and use `/register <password> <password>` and `/login <password>`.
> - **For operators:** `/seamlessauth unlock <name>` deletes a forgotten password. Passwords are stored only as salted PBKDF2-HMAC-SHA512 hashes.
>
> Until a player logs in, they cannot move, interact, chat, or see their inventory, and nobody can kick a logged-in player by joining with the same name.
>
> **Limits:** offline-mode connections are not encrypted. Passwords typed by players without the client mod can be read on the network; set `requireClientMod = true` to admit only players who have the mod. The mod has not had an external security audit.

## Changelog to paste

> 1.0.0 – First release: `/register`, `/login`, automatic encrypted login with the client mod, and `/seamlessauth unlock`.
