package pl.edu.bidroom.client;

import org.junit.jupiter.api.Test;
import pl.edu.bidroom.client.ui.CsvExporter;
import pl.edu.bidroom.common.Models.Auction;
import pl.edu.bidroom.common.Models.Bid;
import pl.edu.bidroom.common.Models.Status;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class CsvExporterTest {
    @Test void exportsAuctionsAndBidsWithUtf8BomAndEscaping() {
        Instant now = Instant.parse("2026-12-15T18:00:00Z");
        Auction a = new Auction(UUID.randomUUID(), 1L, "Piotr; \"Tester\"", "Klawiatura; \"75%\"",
            "Opis", "ELECTRONICS", Status.FINISHED, 100, 10, now, now, now, 300,
            150L, 2L, "Alicja Żółć", 2, 3, now, now, null, 42, 1);
        String csv = CsvExporter.auctionsCsv(List.of(a), c -> "Elektronika", s -> "Zakończona", Instant::toString);
        assertTrue(csv.startsWith("\uFEFFNr;Tytuł;"));
        assertTrue(csv.contains("\"Klawiatura; \"\"75%\"\"\""));
        assertTrue(csv.contains("Alicja Żółć"));

        Bid bid = new Bid(UUID.randomUUID(), 1, 2L, "Alicja Żółć", 150, now);
        String bidsCsv = CsvExporter.bidsCsv(a, List.of(bid), Instant::toString);
        assertTrue(bidsCsv.startsWith("\uFEFFAukcja;Lp;"));
        assertTrue(bidsCsv.contains(";1;Alicja Żółć;2;150;"));

        var log = pl.edu.bidroom.common.Json.object();
        log.put("receivedAt", now.toString());
        log.put("clientOccurredAt", now.toString());
        log.put("origin", "SERVER");
        log.put("level", "INFO");
        log.put("eventType", "LOGIN");
        log.put("reportedByUserId", "7");
        log.put("userLogin", "marcin");
        log.put("userDisplayName", "Marcin");
        log.put("auctionNumber", 42);
        log.put("auctionTitle", "Klawiatura; 75%");
        log.put("message", "Zalogowano: Marcin (@marcin) z 10.38.48.55");
        String logsCsv = CsvExporter.logsCsv(List.of(log), s -> s, t -> "Logowanie", n -> "Marcin (@marcin)");
        assertTrue(logsCsv.startsWith("\uFEFFOtrzymano (Europe/Warsaw);"));
        assertTrue(logsCsv.contains("Marcin (@marcin);7;Logowanie;LOGIN;\"#42 Klawiatura; 75%\""));

        String logsTxt = CsvExporter.logsText(List.of(log), "19.12.2026 12:15:00", "poziom=INFO",
            s -> s, t -> "Logowanie", n -> "Marcin (@marcin)");
        assertTrue(logsTxt.contains("BidRoom — Eksport logów diagnostycznych"));
        assertTrue(logsTxt.contains("Marcin (@marcin)"));
        assertTrue(logsTxt.contains("Zalogowano: Marcin (@marcin) z 10.38.48.55"));

        var chatLog = pl.edu.bidroom.common.Json.object();
        chatLog.put("id", 99L);
        chatLog.put("createdAt", now.toString());
        chatLog.put("scope", "DIRECT");
        chatLog.put("senderId", 7L);
        chatLog.put("senderLogin", "marcin");
        chatLog.put("senderName", "Marcin");
        chatLog.put("senderEnabled", false);
        chatLog.put("recipientName", "Piotr");
        chatLog.put("recipientLogin", "piotr");
        chatLog.put("body", "Wiadomość testowa; moderacja");
        String chatCsv = CsvExporter.chatLogsCsv(List.of(chatLog), s -> s, n -> "Prywatny (PW)", n -> "→ Piotr (@piotr)");
        assertTrue(chatCsv.startsWith("\uFEFFID;Czas (Europe/Warsaw);"));
        assertTrue(chatCsv.contains("Zablokowane;→ Piotr (@piotr);\"Wiadomość testowa; moderacja\""));

        String chatTxt = CsvExporter.chatLogsText(List.of(chatLog), "20.12.2026 11:05:00", "zakres=Prywatny",
            s -> s, n -> "Prywatny (PW)", n -> "→ Piotr (@piotr)");
        assertTrue(chatTxt.contains("BidRoom — Eksport logów czatu (moderacja)"));
        assertTrue(chatTxt.contains("[ZABLOKOWANE]"));
        assertTrue(chatTxt.contains("Wiadomość testowa; moderacja"));
    }

    @Test void neutralizesCsvFormulaInjectionAndControlCharacters() {
        Instant now = Instant.parse("2026-12-20T12:00:00Z");
        Auction malicious = new Auction(UUID.randomUUID(), 1L, "@SUM(1+1)", "=HYPERLINK(\"http://example.invalid\",\"Klik\")",
            "Opis", "OTHER", Status.ACTIVE, 100, 10, now, now, now, 300,
            120L, 2L, "+cmd|' /C calc'!A0", 1, 1, now, null, null, 7, 1);
        String csv = CsvExporter.auctionsCsv(List.of(malicious), c -> "Inne", s -> "Aktywna", Instant::toString);
        assertTrue(csv.contains("\"'=HYPERLINK("), "Formuła = musi zostać zneutralizowana apostrofem");
        assertTrue(csv.contains("'@SUM(1+1)"), "Formuła @ musi zostać zneutralizowana apostrofem");
        assertTrue(csv.contains("'+cmd|' /C calc'!A0"), "Formuła + musi zostać zneutralizowana apostrofem");

        var chatLog = pl.edu.bidroom.common.Json.object();
        chatLog.put("id", 101L);
        chatLog.put("createdAt", now.toString());
        chatLog.put("scope", "GLOBAL");
        chatLog.put("senderId", 9L);
        chatLog.put("senderLogin", "tester");
        chatLog.put("senderName", "Tester\u001B[31m\u202E");
        chatLog.put("senderEnabled", true);
        chatLog.put("body", "-1+1\u0000\u001B[31m");
        String chatCsv = CsvExporter.chatLogsCsv(List.of(chatLog), s -> s, n -> "Czat ogólny", n -> "Wszyscy");
        assertTrue(chatCsv.contains(";-1+1") == false && chatCsv.contains("'-1+1"), "Formuła -1+1 musi zostać zneutralizowana");
        assertFalse(chatCsv.contains("\u001B"), "Sekwencje sterujące ESC muszą zostać usunięte");
        assertFalse(chatCsv.contains("\u202E"), "Znaki Unicode Bidi override muszą zostać usunięte");
        assertFalse(chatCsv.contains("\u0000"), "Bajt NUL musi zostać usunięty");

        String chatTxt = CsvExporter.chatLogsText(List.of(chatLog), "20.12.2026 12:00:00", "brak",
            s -> s, n -> "Czat ogólny", n -> "Wszyscy");
        assertFalse(chatTxt.contains("\u001B"));
        assertFalse(chatTxt.contains("\u202E"));
    }
}
