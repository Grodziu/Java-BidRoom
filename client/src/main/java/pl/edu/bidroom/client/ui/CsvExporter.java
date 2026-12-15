package pl.edu.bidroom.client.ui;

import pl.edu.bidroom.common.Models.Auction;
import pl.edu.bidroom.common.Models.Bid;
import pl.edu.bidroom.common.Models.Status;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.function.Function;

/** UTF-8 BOM semicolon-delimited CSV exporter compatible with Polish Excel. */
public final class CsvExporter {
    private static final String UTF8_BOM = "\uFEFF";
    private static final String SEP = ";";

    private CsvExporter() { }

    public static String auctionsCsv(List<Auction> auctions,
                                     Function<String, String> categoryName,
                                     Function<Status, String> statusName,
                                     Function<Instant, String> formatDate) {
        StringBuilder sb = new StringBuilder(UTF8_BOM);
        row(sb, "Nr", "Tytuł", "Kategoria", "Stan", "Wystawiający",
            "Cena wywoławcza (pkt)", "Cena aktualna/końcowa (pkt)",
            "Liczba ofert", "Lider / Zwycięzca", "Termin (Europe/Warsaw)");
        for (Auction a : auctions) {
            String leader = a.status() == Status.CANCELLED || a.leaderName() == null ? "—" : a.leaderName();
            long price = a.currentPrice() == null ? a.startingPrice() : a.currentPrice();
            row(sb,
                String.valueOf(a.auctionNumber()),
                a.title(),
                categoryName.apply(a.category()),
                statusName.apply(a.status()),
                a.ownerName(),
                String.valueOf(a.startingPrice()),
                String.valueOf(price),
                String.valueOf(a.bidCount()),
                leader,
                formatDate.apply(a.endAt()));
        }
        return sb.toString();
    }

    public static String bidsCsv(Auction auction, List<Bid> bids, Function<Instant, String> formatDate) {
        StringBuilder sb = new StringBuilder(UTF8_BOM);
        row(sb, "Aukcja", "Lp", "Licytujący", "ID licytującego", "Kwota (pkt)", "Czas przyjęcia (Europe/Warsaw)");
        String label = "#" + auction.auctionNumber() + " " + auction.title();
        for (Bid b : bids) {
            row(sb,
                label,
                String.valueOf(b.sequence()),
                b.bidderName(),
                String.valueOf(b.bidderId()),
                String.valueOf(b.amount()),
                formatDate.apply(b.acceptedAt()));
        }
        return sb.toString();
    }

    public static void write(Path destination, String csv) throws IOException {
        Files.writeString(destination, csv, StandardCharsets.UTF_8);
    }

    private static void row(StringBuilder sb, String... cells) {
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) sb.append(SEP);
            sb.append(escape(cells[i]));
        }
        sb.append("\r\n");
    }

    static String escape(String value) {
        if (value == null) return "";
        boolean needsQuotes = value.contains(SEP) || value.contains("\"")
            || value.contains("\n") || value.contains("\r");
        if (!needsQuotes) return value;
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }
}
