# Instrukcja operatora serwera

## Pierwsze uruchomienie

1. Włącz whitelistę (`/whitelist on`), jeśli na serwerze są już postacie graczy. Dopóki nick nie ma hasła, przejmie go pierwsza osoba, która wejdzie i je ustawi.
2. Wrzuć mod do `mods/`, ustaw `online-mode=false` i uruchom serwer. W logu powinno pojawić się `Seamless Auth: 0 accounts, server key fingerprint ...`.
3. **Zarejestruj najpierw nicki wszystkich operatorów.** Niezabezpieczony nick operatora daje obcej osobie pełną władzę nad serwerem.
4. Poproś pozostałych graczy o wejście i ustawienie haseł.

## Odblokowanie gracza

Gdy gracz zgubił hasło albo skasował instalację gry:

```
/seamlessauth unlock Nick
```

W konsoli serwera wpisz to samo bez ukośnika. Komenda usuwa hash i rozłącza gracza, jeśli jest na serwerze. Postać, ekwipunek i postępy zostają.

**Nick jest od tej chwili wolny:** przejmie go pierwsza osoba, która wejdzie i ustawi hasło. Umów się z graczem, żeby wszedł od razu.

Jeśli gracz ma mod i zapisane hasło, zarejestruje się ponownie tym samym hasłem. Jeżeli odblokowujesz konto dlatego, że hasło wyciekło, gracz musi przed wejściem usunąć u siebie `seamlessauth/client/credentials.json` (usuwa to hasła do wszystkich serwerów).

## Komendy

Wymagają uprawnień operatora poziomu 3 lub konsoli.

| Komenda | Działanie |
| --- | --- |
| `/seamlessauth unlock <nick>` | usuwa hash hasła i zwalnia nick |
| `/seamlessauth info <nick>` | pokazuje, kiedy nick został zarejestrowany |
| `/seamlessauth fingerprint` | pokazuje odcisk klucza serwera, który gracze mogą porównać |

## Pliki i kopie zapasowe

Oba pliki są w `seamlessauth/server/` w folderze serwera, poza folderem świata. **Dodaj ten folder do kopii zapasowych.**

| Plik | Zawartość | Po utracie |
| --- | --- | --- |
| `accounts.json` | nicki i hashe haseł | wszystkie nicki są wolne |
| `identity.json` | klucz prywatny serwera | gracze z modem dostają ostrzeżenie i muszą wpisać `/authclient trust` |

Nie udostępniaj żadnego z nich. Gdy plik jest uszkodzony, serwer celowo się nie uruchomi: start z pustą listą kont pozwoliłby każdemu przejąć dowolny nick. Przywróć wtedy kopię. Przy przenoszeniu serwera skopiuj cały folder. Nie edytuj `accounts.json`, gdy serwer działa.

## Konfiguracja

Plik `config/seamlessauth-server.toml`. Po zmianie uruchom serwer ponownie.

| Opcja | Domyślnie | Znaczenie |
| --- | --- | --- |
| `language` | `EN` | język wiadomości serwera, `EN` albo `PL` |
| `loginTimeoutSeconds` | `120` | czas na zalogowanie |
| `attemptsPerConnection` | `5` | błędne hasła do rozłączenia |
| `failuresPerIp` | `15` | błędne hasła z jednego IP na 10 minut, `0` wyłącza |
| `registrationsPerIp` | `5` | nowe konta z jednego IP na godzinę, `0` wyłącza |
| `minPasswordLength` | `8` | minimalna długość hasła |
| `pbkdf2Iterations` | `210000` | koszt hashowania |
| `adminPermissionLevel` | `3` | poziom operatora wymagany do komend |
| `requireClientMod` | `false` | `true` wpuszcza tylko graczy z modem |
| `sameIpTakeover` | `true` | gracz po zerwaniu połączenia wraca od razu, jeśli ma to samo IP |
| `enableInOnlineMode` | `false` | wymaga haseł także przy `online-mode=true` |

**Tunel lub proxy** (np. playit.gg, ngrok, Velocity): serwer widzi wtedy wszystkich graczy pod jednym adresem. Jeśli jest to adres tego samego komputera, mod sam dostosowuje limity. Jeśli tunel działa na innej maszynie, ustaw `failuresPerIp = 0`, `registrationsPerIp = 0` i `sameIpTakeover = false`.

## Przed czym mod nie chroni

- **Hasło gracza bez moda idzie przez sieć otwartym tekstem**, bo tryb offline nie szyfruje połączenia. Mod na kliencie szyfruje hasło. `requireClientMod = true` usuwa ten problem całkowicie.
- **Po zalogowaniu połączenie nadal nie jest szyfrowane.** Ktoś, kto kontroluje sieć między graczem a serwerem, może przejąć trwającą sesję, choć nie pozna hasła klienta z modem. Pełną ochronę daje VPN, np. WireGuard lub Tailscale.
- **Osoba, która wejdzie na cudzy nick bez hasła, przez chwilę widzi miejsce, w którym stoi postać**, aż do rozłączenia. Widzi też wiadomości systemowe, np. kto wszedł na serwer. Nie widzi ekwipunku ani czatu graczy, w tym prywatnych wiadomości, i nie może nic zrobić.
- **Kto skopiuje graczowi plik `credentials.json`, może się na niego zalogować.**
- Mod nie przeszedł zewnętrznego audytu bezpieczeństwa.

## Typowe problemy

| Objaw | Co zrobić |
| --- | --- |
| „A player with this name is already logged in” po zerwaniu połączenia | poczekaj, aż serwer zauważy utratę starego połączenia, albo wyrzuć gracza komendą `/kick` |
| „This name is registered as …” | gracz musi wpisać nick z tą samą wielkością liter |
| Klient ostrzega o zmienionym kluczu | porównaj odcisk z `/seamlessauth fingerprint`; jeśli serwer nie był instalowany od nowa, nie każ graczowi go potwierdzać |
| „Too many attempts” | poczekaj 10 minut albo uruchom serwer ponownie |
