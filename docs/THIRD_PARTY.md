# Zależności i zasoby

Wersja aplikacji 1.3.0. Dokładne wersje bibliotek są w nadrzędnym `pom.xml`.

| Składnik | Licencja / źródło |
|---|---|
| Eclipse Temurin JDK 21.0.13 | GPLv2 z Classpath Exception; [Adoptium](https://adoptium.net/temurin/releases/?version=21) |
| JavaFX 21.0.13 | GPLv2 z Classpath Exception; [OpenJFX](https://openjfx.io/) |
| Jackson 2.22.4 | Apache 2.0; [FasterXML](https://github.com/FasterXML/jackson) |
| PostgreSQL JDBC 42.7.14 | BSD-2-Clause; [pgjdbc](https://jdbc.postgresql.org/) |
| HikariCP 7.0.2 | Apache 2.0; [HikariCP](https://github.com/brettwooldridge/HikariCP) |
| Flyway 13.12.1 | Apache 2.0; [Flyway](https://github.com/flyway/flyway) |
| SLF4J 2.0.17 | MIT; [SLF4J](https://www.slf4j.org/) |
| JUnit 6.1.3 | EPL 2.0; [JUnit](https://junit.org/) |
| Apache Maven 3.9.16 / Wrapper 3.3.4 | Apache 2.0; [Maven](https://maven.apache.org/) |
| WiX 3.14.1 | Microsoft Reciprocal License; [WiX](https://github.com/wixtoolset/wix3/releases/tag/wix3141rtm) |
| PostgreSQL 17.11 | PostgreSQL License; [PostgreSQL](https://www.postgresql.org/about/licence/) |

Klient zawiera tylko JavaFX, Jackson, moduł common i runtime. Licencje bibliotek pozostają w dystrybuowanych plikach JAR oraz katalogu runtime/legal. Serwer dodatkowo korzysta z zależności JDBC i migracji. JUnit i Maven są narzędziami budowania/testów, nie zależnościami klienta.

Interfejs to własny układ FXML/CSS z wektorowymi awatarami i ilustracjami kategorii. Paleta jest inspirowana materiałami PK w `docs/reference/design/`. Znaki i grafiki PK mają odrębne prawa od licencji bibliotek. Ikonę aplikacji pobrano 11.11.2026 z oficjalnej witryny PK, a plik ICO zachowuje piksele oryginalnego PNG. [Źródło ikony PK](https://pk.edu.pl/wp-content/uploads/2026/07/cropped-PK-192x192.png)

Zdjęcia katalogowe i z lookbooka wykorzystano w projekcie za zgodą wskazaną przez użytkownika. Źródłem jest Sklep Politechniki Krakowskiej. Zdjęcia produktowe są zasobami serwera i przy publikacji trafiają do PostgreSQL. Zdjęcia kolekcji są zasobami klienta.

| Zasób | Źródło |
|---|---|
| `hoodie.jpg` | [Bluza z kapturem](https://sklep.pk.edu.pl/produkt/bluza-z-kapturem/) |
| `notebook.jpg` | [Notes A5 na 80-lecie PK](https://sklep.pk.edu.pl/produkt/notes-z-grafika/) |
| `bag.jpg` | [Torba bawełniana z grafiką](https://sklep.pk.edu.pl/produkt/biala-torba-bawelniana-z-grafika-dwa-warianty/) |
| `thermos.png` | [Kubek termiczny](https://sklep.pk.edu.pl/produkt/kubek-termiczny-rozne-kolory/) |
| `lookbook-093.jpg`, `lookbook-028.jpg` | [Lookbook PK](https://sklep.pk.edu.pl/lookbook/) |
