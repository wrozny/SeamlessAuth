# AGENTS.md

Wskazówki dla osób i agentów rozwijających ten projekt. Opis dla użytkownika jest w [README](README.md).

## Czym jest projekt

Mod Forge 1.20.1 (Java 17) z logowaniem hasłem dla serwerów `online-mode=false`. Jeden `.jar` na serwer i klienta:

- **na serwerze jest wymagany**, na kliencie opcjonalny;
- klient z modem rejestruje się i loguje sam, szyfrowanym hasłem;
- klient bez moda używa `/register <hasło> <hasło>` i `/login <hasło>`;
- operator zwalnia nick komendą `/seamlessauth unlock <nick>`.

Docelowa paczka to TerraFirmaGreg-Modern 0.13.21 (Forge 47.4.13), ale mod ma działać na każdym Forge 47 i nie może wymagać innych modów.

## Polecenia

Na Windows `gradlew.bat`, na Linuksie i macOS `./gradlew`.

| Polecenie | Działanie |
| --- | --- |
| `gradlew build` | kompilacja, testy i gotowy mod w `build/libs/` |
| `gradlew test` | same testy `core` |
| `gradlew runServer` | serwer deweloperski w `run/server` |
| `gradlew runClient` | klient deweloperski w `run/client` |

Do gry nadaje się tylko plik z `build/libs/`. Ten z `build/devlibs/` nie zadziała poza środowiskiem deweloperskim.
CI (`.github/workflows/build.yml`) uruchamia `gradlew build` przy każdym pushu i zapisuje `.jar` jako artefakt `seamlessauth`.

## Układ kodu

Wszystko jest w `src/main/java/seamlessauth/`.

| Miejsce | Odpowiada za |
| --- | --- |
| `core/` | kryptografię, zapis plików, własność nicków, limity i zasady haseł |
| `net/Network` | kanał `seamlessauth:main` i trzy pakiety: powitanie, żądanie, odpowiedź |
| `server/ServerAuth` | cykl życia serwera i przebieg logowania, od `PlayerNegotiationEvent` do otwarcia bramki |
| `server/PacketGate` | handler Netty przepuszczający przed logowaniem tylko pakiety z listy |
| `server/AuthSession` | stan jednego połączenia, trzymany w atrybucie kanału Netty |
| `server/AuthCommands`, `Messages`, `ServerConfig` | komendy, teksty serwera, konfigurację |
| `client/ClientAuth` | automatyczne logowanie i komendy klienta |

`core/` nie może importować Minecrafta ani Forge. Dzięki temu testy JUnit działają bez gry. Logikę, którą da się oddzielić od gry, umieszczaj właśnie tam.

## Zasady bezpieczeństwa

Zmiana, która łamie którąś z nich, jest błędem, nawet jeśli wszystko działa.

1. **Bramka blokuje domyślnie.** Nowy typ pakietu trafia na `ALWAYS_ALLOWED` tylko wtedy, gdy bez niego gracz nie utrzyma połączenia albo się nie zaloguje, a sam pakiet nie wpływa na świat. Anulowanie zdarzeń Forge nie wystarcza, bo kliknięcia w ekwipunku i pakiety innych modów ich nie wywołują.
2. **Pakiety innych modów są wstrzymywane, a nie gubione**, i trafiają do gry po zalogowaniu. Inaczej np. Simple Voice Chat nie połączy się aż do ponownego wejścia. Bufory wstrzymanych pakietów trzeba zwalniać.
3. **Uszkodzony plik zatrzymuje działanie.** Serwer nie startuje z nieczytelnym `accounts.json` lub `identity.json`, a klient nie nadpisuje nieczytelnego `credentials.json`. Pusta lista kont pozwoliłaby przejąć każdy nick.
4. **Hasła nigdy nie trafiają do logów ani na czat.** `/authclient password` tylko kopiuje je do schowka.
5. **Klient zapisuje nowe hasło na dysk przed wysłaniem** (`savePending`), a potwierdza je po odpowiedzi serwera (`confirm`).
6. **Klient wysyła hasło tylko zaufanemu serwerowi.** Hasło należy do klucza serwera, nie do adresu. `NEW_ADDRESS` i `KEY_CHANGED` wstrzymują logowanie do `/authclient trust`.
7. **Drugie połączenie na zajęty nick jest odrzucane w fazie logowania**, zanim gra wyrzuci zalogowanego gracza. Pilnuje tego `NameClaims`.
8. **W świecie nie mogą istnieć dwie postacie o tym samym nicku**, nawet przez jeden tick, bo Minecraft 1.20.1 wtedy pada: obie dzielą jeden obiekt osiągnięć. Dlatego `ServerAuth.replaceEarlier` wstrzymuje nowe połączenie w fazie logowania, aż poprzednia postać zniknie.
9. **Przed zalogowaniem nie wysyłaj danych właściciela nicku**: ekwipunku ani czatu graczy (`PacketGate.isPrivate`).
10. **Nicki porównuj przez `AccountStore.key`.** `steve` nie może podszyć się pod `Steve`.
11. **Pliki z sekretami zapisuj przez `SecureFiles.writePrivate`**, bo robi to atomowo i z prawami tylko dla właściciela.
12. **Tylko algorytmy z Javy 17.** Własny jest wyłącznie HKDF, sprawdzany wektorem z RFC 5869.

## Wątki

- Pola `AuthSession` należą do wątku serwera, chyba że są `volatile`.
- Pola `PacketGate` (`held`, `hotbarSlot`) należą do wątku sieciowego kanału. Z zewnątrz używaj `ctx.executor()`.
- Hash liczą dwa wątki robocze z kolejką na 64 zadania. Nie licz PBKDF2 na wątku serwera. Wynik wraca przez `server.execute`.
- `AccountStore`, `CredentialStore`, `NameClaims` i `AttemptLimiter` są synchronizowane.

## Na co uważać przy zmianach

- **Protokół:** `AuthStatus` jest wysyłany jako `ordinal()`, więc nowe wartości dopisuj na końcu. Każda zmiana pakietów, `AuthStatus` lub `Handshake` wymaga podniesienia `Network.PROTOCOL`, a zmiana wyliczania kluczy także etykiety `seamlessauth-v1`.
- **Formaty plików** mają pole `version`, którego kod jeszcze nie sprawdza. Przy zmianie formatu dodaj odczyt starego.
- **Teksty serwera** są w enumie `Messages` w dwóch językach (domyślny EN oraz PL), bo gracz bez moda nie ma plików językowych. **Teksty klienta** są w `assets/seamlessauth/lang/`. Klucze w `pl_pl.json` i `en_us.json` muszą być te same.
- **Konfiguracja** `config/seamlessauth-server.toml` jest mimo nazwy typu `COMMON`. Nową opcję opisz też w `docs/OPERATOR.md`.
- **Klasy klienta** nie mogą ładować się na serwerze dedykowanym. `ClientAuth` wywołuj tylko przez `DistExecutor`, tak jak w `Network`.
- **Klient bez moda musi móc wejść.** Dlatego kanał używa `acceptMissingOr`, a `mods.toml` ma `displayTest="IGNORE_ALL_VERSION"`.
- **`/login` i `/register`** są po obu stronach. Klient przejmuje je tylko na serwerze z modem, żeby zaszyfrować hasło. Dziwna nazwa argumentu `password> <password` jest celowa: gra pokazuje ją jako `<password> <password>`.
- **Adresy lokalne** (tunel, proxy) nie podlegają limitom na IP ani `sameIpTakeover`; błędne hasła liczą się wtedy na nick.
- Mod celowo nic nie robi w grze jednoosobowej i LAN oraz przy `online-mode=true`, chyba że włączono `enableInOnlineMode`.

## Testy

- Zmiana w `core/` wymaga testu w `src/test/java/seamlessauth/core/`.
- Zmian w `net/`, `server/` i `client/` testy JUnit nie obejmują. Sprawdź je w grze według [listy testów](docs/PROJEKT.md#6-testy-w-prawdziwej-grze), osobno klientem z modem i bez niego.
- Przy zmianach w fazie logowania otwórz wiele razy po dwa połączenia naraz na ten sam nowy nick. Serwer musi to przetrwać. Bez `replaceEarlier` padał w drugiej próbie.
- Na Windows jeden test (`secretFilesArePrivate`) jest pomijany, bo sprawdza prawa plików POSIX.

## Styl

- **Cała zawartość repozytorium widoczna dla użytkownika ma być po angielsku:** README, `docs/`, teksty moda, opisy wydań, commity i pull requesty. Kod, nazwy i komentarze też.
- Wyjątkiem są tłumaczenia dodawane obok angielskiego, np. `pl_pl.json` i polskie teksty w `Messages`. Angielski jest zawsze domyślny.
- README i `docs/` są jeszcze po polsku i czekają na przetłumaczenie. Nowych polskich treści nie dodawaj.
- Komentarz wyjaśnia powód, a nie powtarza kod.
- Klasy `final`, dane w rekordach, brak zależności poza Forge.

## Wydanie

1. Podnieś `mod_version` w `gradle.properties` i nazwę pliku `.jar` w README oraz `docs/CURSEFORGE.md`.
2. Wykonaj testy w grze.
3. Dalej według [docs/CURSEFORGE.md](docs/CURSEFORGE.md).

Licencja to MIT. Musi być taka sama w `LICENSE`, `mods.toml` i na stronie CurseForge.

## Znane ograniczenia i pomysły

- Hasło gracza bez moda idzie przez sieć otwartym tekstem, a po zalogowaniu połączenie nadal nie jest szyfrowane.
- Osoba na cudzym nicku widzi przed rozłączeniem miejsce, w którym stoi postać. Ukrycie go wymaga ingerencji w kolejność pakietów wejścia do świata.
- Planowane: `/changepassword` dla gracza, `/authclient forget` do usuwania jednego zapisanego hasła.

## Dokumentacja

- [docs/PROJEKT.md](docs/PROJEKT.md): założenia, kryptografia, model zagrożeń, lista testów
- [docs/OPERATOR.md](docs/OPERATOR.md): instalacja, konfiguracja, kopie zapasowe, typowe problemy
- [docs/CURSEFORGE.md](docs/CURSEFORGE.md): publikacja

Zmiana zachowania wymaga aktualizacji odpowiedniego dokumentu w tym samym commicie.
