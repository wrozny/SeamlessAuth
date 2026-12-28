# Publikacja na CurseForge

Najpierw wykonaj [testy w prawdziwej grze](PROJEKT.md#6-testy-w-prawdziwej-grze).

## Przed zbudowaniem

1. Zdecyduj o licencji. Teraz w `mods.toml` jest `All Rights Reserved`; ustaw to samo co na stronie projektu.
2. Ustaw angielski jako domyślny język wiadomości: w `ServerConfig.java` zmień `Language.PL` na `Language.EN` w linii `defineEnum`.
3. Przy każdym wydaniu podnieś `mod_version` w `gradle.properties`.

## Formularz

- **Name:** Seamless Auth (nazwa ma być po angielsku, bez nazwy gry i numeru wersji)
- **Plik:** `build/libs/seamlessauth-forge-1.20.1-1.0.0.jar`
- **Loader i wersja:** Forge, 1.20.1, Java 17
- **Środowisko:** serwer wymagany, klient opcjonalny
- **Logo:** 400×400 px, własne, nie w formacie .webp
- **Changelog:** wymagany przy każdym pliku

Opis musi zaczynać się po angielsku. Polski można dodać pod spodem.

## Opis do wklejenia

> **Seamless Auth** adds password protection to servers that run in offline mode, where anyone can otherwise join under any name.
>
> - **With the mod on the client:** a strong password is generated and registered on the first join. Every later login is automatic. The password is encrypted in transit and unique to each server.
> - **Without it:** players can still join, and use `/register <password> <password>` and `/login <password>`.
> - **For operators:** `/seamlessauth unlock <name>` deletes a forgotten password. Passwords are stored only as salted PBKDF2-HMAC-SHA512 hashes.
>
> Until a player logs in, they cannot move, interact, chat, or see their inventory, and nobody can kick a logged-in player by joining with the same name.
>
> **Limits:** offline-mode connections are not encrypted. Passwords typed by players without the client mod can be read on the network; set `requireClientMod = true` to admit only players who have the mod. The mod has not had an external security audit.

## Changelog do wklejenia

> 1.0.0 – First release: `/register`, `/login`, automatic encrypted login with the client mod, and `/seamlessauth unlock`.
