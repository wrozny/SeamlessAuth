# Projekt i plan wdrożenia

## 1. Założenia

| Wymaganie | Rozwiązanie |
| --- | --- |
| `/register` i `/login` na serwerze | komendy serwera; działają u gracza bez żadnego moda |
| Hasło generowane automatycznie | 256 losowych bitów, osobne dla każdego serwera i nicku |
| Logowanie bez pytania | serwer wysyła powitanie, klient odpowiada zapisanym hasłem |
| Bezpieczeństwo w trybie offline | hash na serwerze, szyfrowane hasło w sieci, blokada pakietów przed logowaniem |
| Odblokowanie przez operatora | `/seamlessauth unlock <nick>` usuwa hash |
| Działa bez paczki | brak zależności innych niż Forge 47 |

## 2. Przebieg logowania

1. **Faza logowania Minecrafta** (`PlayerNegotiationEvent`), zanim gracz pojawi się w świecie. Serwer sprawdza nick, odrzuca drugie połączenie na nick zalogowanego gracza, zamyka wcześniejsze niezalogowane połączenie na ten nick, czeka, aż jego postać zniknie, i wstawia do połączenia bramkę pakietów.
2. **Wejście do świata** (`PlayerLoggedInEvent`). Klient z modem dostaje klucz serwera, klucz jednorazowy i losową wartość. Klient bez moda dostaje podpowiedź na czacie.
3. **Klient** porównuje klucz i adres serwera z zapamiętanymi. Jeśli się zgadzają, wysyła zaszyfrowane hasło. Nowe hasło trafia na dysk przed wysłaniem, żeby awaria gry nie zgubiła jedynej kopii.
4. **Serwer** liczy hash w osobnym wątku, więc nie przycina gry, i odsyła zaszyfrowany wynik.
5. **Po sukcesie** bramka się otwiera, zatrzymane pakiety innych modów trafiają do gry, a klient dostaje ekwipunek.

## 3. Kryptografia

Mod używa wyłącznie algorytmów wbudowanych w Javę 17. Własny jest tylko HKDF, sprawdzony wektorem z RFC 5869.

- **Hash:** PBKDF2-HMAC-SHA512, 210 000 iteracji, 16 bajtów losowej soli. Liczba iteracji jest zapisana w hashu, więc można ją później podnieść.
- **Szyfrowanie hasła w sieci:** X25519 z długoterminowym i jednorazowym kluczem serwera → HKDF-SHA256 → AES-256-GCM.
  - Klucz długoterminowy: tylko prawdziwy serwer odczyta hasło i potwierdzi wynik.
  - Klucz jednorazowy: późniejsza kradzież klucza serwera nie odszyfruje nagranych logowań.
  - Nick i wszystkie wymienione wartości są częścią klucza, więc pakietu nie da się użyć w innym połączeniu ani dla innego nicku.
  - Każde żądanie ma stałą długość, więc nie zdradza długości hasła.
- **Tożsamość serwera:** klient zapamiętuje klucz przy pierwszym połączeniu, tak jak SSH. Zmiana klucza albo znany klucz pod nowym adresem wstrzymuje automatyczne logowanie. Drugi przypadek blokuje atak, w którym obcy serwer przekazuje połączenie do prawdziwego.

## 4. Zagrożenia i zabezpieczenia

| Atak | Zabezpieczenie |
| --- | --- |
| Wejście na cudzy nick | bez hasła gracz stoi w miejscu; przechodzą tylko pakiety z krótkiej listy |
| Klikanie w ekwipunku lub pakiety innych modów | bramka odrzuca wszystko spoza listy, także pakiety nieznanych modów |
| Wyrzucenie zalogowanego gracza przez wejście na jego nick | drugie połączenie jest odrzucane przed wejściem do świata |
| Czytanie prywatnych wiadomości z cudzego nicku | czat graczy i ekwipunek są wysyłane dopiero po zalogowaniu |
| Zawieszenie serwera dwoma wejściami na ten sam nick (błąd Minecrafta 1.20.1) | nowe połączenie czeka w fazie logowania, aż poprzednia postać zniknie ze świata |
| `steve` zamiast `Steve` | nicki nie rozróżniają wielkości liter |
| Zgadywanie haseł | limit na połączenie i na adres IP |
| Przeciążenie hashowaniem | dwa wątki i ograniczona kolejka |
| Kradzież `accounts.json` | zawiera tylko hashe z solą |
| Podsłuch, powtórzenie pakietu, podstawiony serwer | szyfrowanie i pamiętanie klucza (tylko klient z modem) |

Czego mod nie rozwiązuje: [instrukcja operatora](OPERATOR.md#przed-czym-mod-nie-chroni).

## 5. Kod

| Plik | Odpowiada za |
| --- | --- |
| `core/PasswordHasher`, `Handshake`, `Hkdf`, `X25519`, `ServerIdentity` | kryptografię |
| `core/AccountStore`, `CredentialStore`, `SecureFiles` | zapis kont i haseł |
| `core/NameClaims`, `AttemptLimiter`, `Passwords` | własność nicku, limity, zasady haseł |
| `net/Network` | trzy pakiety: powitanie, żądanie, odpowiedź |
| `server/PacketGate` | blokadę pakietów przed logowaniem |
| `server/ServerAuth`, `AuthSession`, `AuthCommands` | przebieg logowania i komendy |
| `client/ClientAuth` | automatyczne logowanie i komendy klienta |

Pakiet `core` nie korzysta z Minecrafta, dlatego da się go testować bez uruchamiania gry.

## 6. Testy w prawdziwej grze

Sprawdzone 28.12.2026 na serwerze Forge 47.4.13, bez innych modów: kroki 1–3 i 5–7, a także przekazywanie połączenia, zmiana klucza serwera, uszkodzone pliki, limity prób, `requireClientMod`, serwer bez moda i gra jednoosobowa. Serwer używał gotowego `.jar`, a klient działał w środowisku deweloperskim (`runClient`). **Nie sprawdzono jeszcze** kroków 4 i 8, czyli pracy z paczką TerraFirmaGreg-Modern.

Po większych zmianach wykonaj wszystko po kolei. Kroki 1–3 zrób na samym Forge, zanim przejdziesz do paczki.

1. `gradlew build` kończy się bez błędów i przechodzi 21 testów.
2. `gradlew runServer`: za pierwszym razem zaakceptuj EULA w `run/server/eula.txt`, ustaw `online-mode=false` w `run/server/server.properties` i uruchom ponownie. W logu jest `Seamless Auth: 0 accounts`.
3. `gradlew runClient`, wejdź na `localhost`:
   - [ ] pierwsze wejście pokazuje „Account created” (albo „Konto utworzone”, gdy gra jest po polsku), drugie loguje bez pytania;
   - [ ] w `accounts.json` jest hash, a nie hasło.
4. Skopiuj `.jar` z `build/libs` do `mods/` serwera i klienta TerraFirmaGreg-Modern. Powtórz krok 3.
5. Klient paczki **bez** moda:
   - [ ] może wejść i dostaje podpowiedź na czacie;
   - [ ] przed logowaniem nie może chodzić, kopać, pisać na czacie ani ruszać ekwipunku;
   - [ ] `/register`, a po ponownym wejściu `/login` działa;
   - [ ] pięć złych haseł rozłącza.
6. Dwa klienty jednocześnie:
   - [ ] wejście z innego komputera na nick zalogowanego gracza jest odrzucane, a gracz zostaje na serwerze.
7. Operator:
   - [ ] `/seamlessauth unlock <nick>` rozłącza gracza, a następne wejście ustawia nowe hasło;
   - [ ] gracz bez uprawnień nie może użyć tej komendy.
8. Zgodność z modami z paczki, po zalogowaniu:
   - [ ] Simple Voice Chat się łączy;
   - [ ] mapa, zadania FTB i terminale AE2 działają;
   - [ ] w logach nie ma błędów od Krypton Reno i Packet Fixer, bo te mody też zmieniają obsługę sieci.

Gdy coś się nie uda, potrzebny jest `logs/latest.log` z serwera i z klienta.

## 7. Możliwy dalszy rozwój

- `/changepassword` dla gracza i `/authclient forget` do usunięcia jednego zapisanego hasła.
- Ukrycie położenia postaci przed zalogowaniem. Wymaga ingerencji w kolejność pakietów wejścia do świata i osobnych testów z paczką.
