# Seamless Auth

Mod do Minecrafta (Forge 1.20.1), który dodaje logowanie hasłem na serwerach działających w trybie offline (`online-mode=false`). Bez niego każdy może tam wejść na dowolny nick.

| Gracz | Pierwsze wejście | Każde następne |
| --- | --- | --- |
| z modem | hasło powstaje samo i jest rejestrowane | logowanie automatyczne |
| bez moda | `/register <hasło> <hasło>` | `/login <hasło>` |

- **Do zalogowania gracz nic nie zrobi:** nie może chodzić, kopać, pisać na czacie ani ruszać ekwipunku.
- **Nikt nie wyrzuci zalogowanego gracza**, wchodząc na jego nick.
- **Serwer przechowuje tylko hashe haseł**, a klient z modem wysyła hasło zaszyfrowane.
- **Operator odblokuje gracza**, który zgubił hasło: `/seamlessauth unlock <nick>`.

Mod nie wymaga innych modów. Powstał z myślą o paczce TerraFirmaGreg-Modern 0.13.21 (Forge 47.4.13).

> **Stan projektu:** mod działa na prawdziwym serwerze Forge 47.4.13, z klientem z modem i bez niego. Nie był jeszcze sprawdzony z całą paczką TerraFirmaGreg-Modern ani na serwerze z wieloma graczami. Przed użyciem przejdź [listę testów w grze](docs/PROJEKT.md#6-testy-w-prawdziwej-grze).

## Instalacja

Potrzebujesz Minecrafta 1.20.1 z Forge 47. Ten sam plik `.jar` działa po obu stronach. Możesz go [zbudować samodzielnie](#budowanie) albo [pobrać z GitHub Actions](#gotowy-plik-z-github-actions).

**Serwer**

1. Wrzuć plik do folderu `mods/`.
2. Ustaw `online-mode=false` w `server.properties`.
3. Uruchom serwer. W logu powinno pojawić się `Seamless Auth: 0 accounts, server key fingerprint ...`.
4. Zarejestruj najpierw nicki operatorów. Dalsze kroki, konfiguracja i kopie zapasowe są w [instrukcji operatora](docs/OPERATOR.md).

**Klient (opcjonalnie)**

Wrzuć plik do folderu `mods/` w swojej instancji gry. Po aktualizacji paczki sprawdź, czy nadal tam jest.

## Dla gracza z modem

Hasła są w pliku `seamlessauth/client/credentials.json` w folderze instancji. **Nie udostępniaj go i zrób jego kopię.** Przenosząc grę na inny komputer, skopiuj też ten plik.

| Komenda | Działanie |
| --- | --- |
| `/authclient password` | kopiuje hasło do schowka, żeby zalogować się z komputera bez moda |
| `/authclient trust` | potwierdza nowy klucz albo adres serwera |

Jeśli hasło powstało wcześniej bez moda, wpisz `/login <hasło>` jeszcze jeden raz. Mod je zapamięta.

## Budowanie

### Wymagania

- **JDK 17 lub 21**, np. [Eclipse Temurin](https://adoptium.net/temurin/releases/?version=17). Sprawdzisz to poleceniem `java -version`. Jeśli masz tylko 21, Gradle sam pobierze Javę 17 do kompilacji.
- **Połączenie z internetem** przy pierwszym budowaniu. Gradle pobiera się sam, razem z Minecraftem i Forge.
- **Około 4 GB wolnej pamięci RAM.**

### Krok po kroku

1. Pobierz kod i wejdź do jego folderu:

   ```
   git clone https://github.com/wrozny/SeamlessAuth.git
   cd SeamlessAuth
   ```

2. Zbuduj mod. To polecenie uruchamia też testy.

   Windows:

   ```
   .\gradlew.bat build
   ```

   Linux i macOS:

   ```
   ./gradlew build
   ```

3. Gotowy mod to `build/libs/seamlessauth-forge-1.20.1-1.0.0.jar`.

Pierwsze budowanie trwa kilka minut, następne dużo krócej. Nie używaj pliku z `build/devlibs/`, bo nie zadziała w grze.

### Gotowy plik z GitHub Actions

GitHub buduje mod po każdej zmianie, więc nie musisz nic instalować:

1. Otwórz zakładkę [Actions](https://github.com/wrozny/SeamlessAuth/actions) i wejdź w ostatnie udane uruchomienie **Build**.
2. Pobierz `seamlessauth` z sekcji **Artifacts** i rozpakuj. W środku jest plik `.jar`.

Trzeba być zalogowanym na GitHubie.

### Uruchamianie z kodu

| Polecenie | Działanie |
| --- | --- |
| `gradlew runServer` | serwer testowy w `run/server` |
| `gradlew runClient` | gra z modem w `run/client` |
| `gradlew test` | same testy |

Serwer za pierwszym razem się zatrzyma. Zaakceptuj EULA w `run/server/eula.txt`, ustaw `online-mode=false` w `run/server/server.properties` i uruchom go ponownie. Potem w grze połącz się z `localhost`.

### Gdy budowanie się nie udaje

| Objaw | Co zrobić |
| --- | --- |
| `JAVA_HOME is not set` lub `Unsupported class file major version` | zainstaluj JDK 17 i ustaw na niego `JAVA_HOME` |
| `Permission denied` przy `./gradlew` | `chmod +x gradlew` |
| błąd pobierania | sprawdź internet, zaporę i VPN, potem uruchom `gradlew build --refresh-dependencies` |
| brak pamięci | zamknij inne programy albo zmniejsz `-Xmx3G` w `gradle.properties` |

## Dokumentacja

- [Instrukcja operatora](docs/OPERATOR.md): konfiguracja, komendy, kopie zapasowe, typowe problemy
- [Projekt i plan wdrożenia](docs/PROJEKT.md): przebieg logowania, kryptografia, zagrożenia, testy
- [Publikacja na CurseForge](docs/CURSEFORGE.md)
- [AGENTS.md](AGENTS.md): zasady dla rozwijających kod

Mod nie szyfruje całego połączenia i nie przeszedł zewnętrznego audytu. Zobacz, [przed czym nie chroni](docs/OPERATOR.md#przed-czym-mod-nie-chroni).

## Współpraca i licencja

Mod jest na licencji [MIT](LICENSE): możesz go używać, zmieniać i rozpowszechniać, także w paczkach modów. Forki i pull requesty są mile widziane. Przed zmianami w kodzie przeczytaj [AGENTS.md](AGENTS.md).
