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
    }
}
