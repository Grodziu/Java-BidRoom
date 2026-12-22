# BidRoom 1.4.0

Wieloosobowy system aukcji sieciowych w czasie rzeczywistym napisany w języku **Java 21**, oparty o desktopowego klienta **JavaFX 21**, własny protokół **TCP/TLS + UDP LAN Discovery**, wielowątkowość **java.util.concurrent** (wątki wirtualne JDK 21) oraz relacyjną bazę danych **PostgreSQL 17** z migracjami **Flyway**.

Aplikacja działa jako symulator licytacji w wirtualnych punktach (bez realnych płatności), z czystą separacją warstw, pełną transakcyjnością ACID, trwałą idempotencją operacji oraz automatycznym raportowaniem wyników do plików `.txt`.

---

## Najważniejsze funkcje wersji 1.4.0

- **Współbieżność (`java.util.concurrent` + JDK 21):**
  - osobny wątek wirtualny (`Executors.newVirtualThreadPerTaskExecutor()`, `Callable<V>`) dla każdego podłączonego klienta oraz osobny automat cyklu życia (`AuctionLifecycleTask`) dla każdej opublikowanej niezakończonej aukcji,
  - drobnoziarnista synchronizacja per aukcja (`ReentrantLock` + `Condition.awaitNanos()`), semafory limitów (`Semaphore`) oraz brak własnych klas `extends Thread` i ręcznego `wait/notify`,
  - wbudowany **symulator wyścigu 2 wątków** (`CountDownLatch`) w panelu administratora potwierdzający przyjęcie dokładnie jednej z dwóch równoczesnych ofert o tę samą kwotę.
- **Komunikacja sieciowa TCP/IP, TLS 1.2/1.3 i LAN Discovery:**
  - jawny protokół binarnego ramkowania `4B długość + JSON` (protokół v2, bez `ObjectInputStream`), obsługujący zarówno synchroniczne polecenia RPC, jak i zdarzenia *push* w czasie rzeczywistym,
  - automatyczne wykrywanie serwera w sieci lokalnej Wi-Fi/LAN przez **UDP :5002** (z limitem 30 odp./s) oraz pełne szyfrowanie **TLS 1.2/1.3 (JSSE)** w profilu produkcyjnym,
  - ochrona przed wolnym odbiorcą (*slow-consumer*): ograniczona kolejka `ArrayBlockingQueue(128)` oraz globalny budżet kolejek `16 MiB`.
- **Relacyjna baza danych PostgreSQL 17 i JDBC:**
  - baza dostępna wyłącznie po stronie serwera (klient JavaFX nie posiada sterownika JDBC),
  - **11 tabel relacyjnych** zarządzanych przez 6 migracji **Flyway (`V001–V006`)**, pula połączeń **HikariCP**, wyłącznie parametryzowane zapytania `PreparedStatement`, blokady wierszowe `SELECT ... FOR UPDATE`, blokada instancji `pg_try_advisory_lock(710000)` oraz trwała idempotencja (`command_result` + HMAC-SHA256 + `Savepoint`).
- **Desktopowy interfejs użytkownika JavaFX 21:**
  - separacja sieci od wątku UI (`ClientGateway` + `Platform.runLater`), motyw **Ciemny** i **Jasny PK (`#003571`)** z natywnym paskiem tytułu Windows DWM,
  - katalog aukcji z wyszukiwaniem na żywo, filtrami (*Aukcje*, *Licytowane*, *Wygrane*, *Moje aukcje*) i banerem prezentacyjnym,
  - zakładka **Arena (2–4 aukcje)** do równoległego licytowania z szybkimi przyciskami podbicia, wykresem historii ceny i strefą dogrywki (`+30 s` w ostatnich `60 s`),
  - wbudowany **czat na żywo** (ogólny, przypisany do aukcji oraz prywatne rozmowy 1-na-1) z moderacją,
  - **panel Administracji**: metryki CPU/JVM, tabela aktywnych wątków serwera (`TaskRegistry`), konsola logów klienta i serwera w trybie *Na żywo*, logi czatu oraz zarządzanie kontami i aukcjami.
- **Raporty wynikowe `.txt`, eksport CSV i bezpieczeństwo:**
  - automatyczne generowanie raportu tekstowego po zakończeniu każdej aukcji (izolacja `REPEATABLE READ`, atomowy zapis `.tmp → move`, suma kontrolna SHA-256) oraz zbiorczy `raport-ogolny.txt`,
  - eksport zestawień aukcji, ofert i logów do CSV (UTF-8 BOM) z ochroną przed **CSV Formula Injection (CWE-1236)**,
  - hashowanie haseł **PBKDF2-HMAC-SHA256** (600 000 iteracji), weryfikacja RBAC po stronie serwera, ochrona przed bajtem NUL (`\u0000`), rate-limiting i izolacja danych poza repozytorium (`%USERPROFILE%/BidRoomData`).

---

## Architektura systemu

![Architektura warstwowa BidRoom 1.4.0](docs/architecture.png)

### Struktura modułów Maven

| Moduł | Rola i zawartość | Izolacja zależności |
|---|---|---|
| `common` | Niemutowalne rekordy DTO (`Models`), ramkowanie `FrameCodec`, `Protocol`, `LanDiscovery`, narzędzia kryptograficzne (`SecurityUtil`). | Brak zależności od JavaFX i JDBC. |
| `server` | Rdzeń domenowy (`BidPolicy`), usługi (`AuctionService`, `AuthService`, `CommandService`, `ChatService`, `ReportService`, `LogService`), warstwa JDBC/HikariCP/Flyway oraz transport TCP/TLS i UDP. | Brak zależności od JavaFX. |
| `client` | Aplikacja desktopowa JavaFX 21 (FXML/CSS, `MainController`, `ArenaView`, czat, panel admina, `PhotoViews`, `CsvExporter`) i asynchroniczna brama `ClientGateway`. | Całkowity brak sterownika JDBC i dostępu do bazy danych. |
| `loadtest` | Niezależne narzędzia testów obciążeniowych, odzyskiwania po awarii i wieloprocesowego pokazu. | Uruchamiane osobno na dedykowanym porcie i bazie testowej. |

---

## Schemat bazy danych (PostgreSQL 17, Flyway V001–V006)

![Diagram związków encji ERD bazy danych BidRoom](docs/erd-schema.png)

---

## Szybki start (Windows x64)

Narzędzia uruchomieniowe oraz aktywna baza PostgreSQL są utrzymywane lokalnie w **`%USERPROFILE%\BidRoomData`** (poza repozytorium i chmurą). Nie trzeba ręcznie instalować JDK ani PostgreSQL.

1. Sklonuj repozytorium:
   ```powershell
   git clone https://github.com/Grodziu/Java-projects.git
   ```
   *(Jeśli pobierasz archiwum ZIP z GitHuba: kliknij prawym przyciskiem → **Właściwości → Odblokuj** przed rozpakowaniem.)*
2. **Jednorazowo** uruchom **`0-Przygotuj-projekt.cmd`** — pobierze przenośne JDK 21, Mavena i PostgreSQL 17, utworzy lokalną bazę z losowymi sekretami i zbuduje wszystkie moduły.
3. Uruchom **`1-Start-serwera.cmd`** i poczekaj na komunikat **`SERWER GOTOWY (1.4.0)`**.
4. Uruchom **`2-Start-klienta.cmd`** (na tym samym komputerze lub na drugim komputerze w tej samej sieci Wi-Fi/LAN — klient automatycznie wykryje serwer przez UDP 5002).
5. Po zakończeniu pracy zamknij klienta i uruchom **`Stop-BidRoom.cmd`**.

> Podgląd bazy danych w trybie tylko do odczytu (`psql`): **`Baza-BidRoom.cmd`**. Szczegóły konfiguracji oraz hasło startowe konta `administrator` (z lokalnego pliku `%USERPROFILE%\BidRoomData\server-secrets.json`) opisano w [NAJPIERW-PRZECZYTAJ.txt](NAJPIERW-PRZECZYTAJ.txt).

---

## Dokumentacja techniczna

| Temat | Dokument |
|---|---|
| Architektura, współbieżność i blokady | [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) |
| Baza danych PostgreSQL i migracje Flyway | [docs/DATABASE.md](docs/DATABASE.md), [docs/DATABASE_SCHEMA.md](docs/DATABASE_SCHEMA.md) |
| Podgląd rekordów (`psql` / pgAdmin) | [docs/POSTGRESQL.md](docs/POSTGRESQL.md) |
| Protokół sieciowy TCP/JSON v2 i zdarzenia push | [docs/PROTOCOL.md](docs/PROTOCOL.md) |
| Uruchamianie lokalne, skrypty i testy | [docs/RUNNING.md](docs/RUNNING.md) |
| Praca z projektem w IntelliJ IDEA | [docs/INTELLIJ.md](docs/INTELLIJ.md) |
| Wdrożenie produkcyjne (VPS Linux / Docker / TLS) | [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md) |
| Projekt interfejsu JavaFX i motywy PK | [docs/UI_DESIGN.md](docs/UI_DESIGN.md) |
| Wykorzystane biblioteki i licencje | [docs/THIRD_PARTY.md](docs/THIRD_PARTY.md) |
