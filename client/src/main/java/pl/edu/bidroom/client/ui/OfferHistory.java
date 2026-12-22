package pl.edu.bidroom.client.ui;

import com.fasterxml.jackson.databind.JsonNode;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import pl.edu.bidroom.client.ClientGateway;
import pl.edu.bidroom.common.Json;
import pl.edu.bidroom.common.Models.Bid;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

/** Continuously growing single-list offer history (no page splits) feeding all bids to BidChart. */
final class OfferHistory extends VBox {
    private static final int CHUNK_SIZE = 100;
    private static final int MAX_BIDS = 2000;
    private static final int MAX_VISIBLE_ROWS = 10;

    private final ClientGateway gateway;
    private final UUID auctionId;
    private final Consumer<List<Bid>> onLoadedCallback;
    private final TableView<Bid> table = DataTables.table("offerHistory", "Nie przyjęto jeszcze żadnej oferty.", 114);
    private final Label range = new Label();
    private final Label feedback = new Label();
    private final List<Bid> loadedBids = new ArrayList<>();
    private long lastSequence;
    private boolean loading;
    private boolean refreshQueued;

    OfferHistory(ClientGateway gateway, UUID auctionId, Function<Instant, String> formatDate,
                 Consumer<List<Bid>> onLoadedCallback) {
        this.gateway = gateway;
        this.auctionId = auctionId;
        this.onLoadedCallback = onLoadedCallback == null ? bids -> { } : onLoadedCallback;

        table.setFixedCellSize(42);
        DataTables.column(table, "Nr", 54, Bid::sequence);
        var participant = DataTables.column(table, "Uczestnik", 208, bid -> bid);
        participant.setCellFactory(ignored -> new TableCell<>() {
            @Override protected void updateItem(Bid bid, boolean empty) {
                super.updateItem(bid, empty);
                setGraphic(empty || bid == null ? null : Visuals.person(bid.bidderId(), bid.bidderName()));
            }
        });
        DataTables.format(DataTables.column(table, "Oferta", 108, Bid::amount), MainController::points);
        DataTables.format(DataTables.column(table, "Czas (Europe/Warsaw)", 186, Bid::acceptedAt), formatDate);
        table.getColumns().forEach(column -> column.setSortable(false));

        range.getStyleClass().add("subtitle");
        HBox heading = new HBox(12, styledLabel("Historia ofert", "card-title"), range);
        heading.setAlignment(Pos.BASELINE_LEFT);

        feedback.getStyleClass().add("subtitle");
        feedback.setWrapText(true);
        feedback.visibleProperty().bind(feedback.textProperty().isNotEmpty());
        feedback.managedProperty().bind(feedback.visibleProperty());

        setSpacing(10);
        getChildren().addAll(heading, table, feedback);
    }

    void refresh() {
        if (loading) {
            refreshQueued = true;
            return;
        }
        loadIncremental();
    }

    private void loadIncremental() {
        loading = true;
        if (loadedBids.isEmpty()) feedback.setText("Pobieranie ofert…");
        long startAfter = lastSequence;

        gateway.submit(() -> {
            List<Bid> delta = new ArrayList<>();
            long cursor = startAfter;
            while (loadedBids.size() + delta.size() < MAX_BIDS) {
                JsonNode res = gateway.request("GET_BIDS", Map.of(
                    "auctionId", auctionId,
                    "afterSequence", cursor,
                    "limit", CHUNK_SIZE
                ));
                List<Bid> page = res.path("items").valueStream().map(n -> Json.read(n, Bid.class)).toList();
                delta.addAll(page);
                if (!res.path("hasMore").asBoolean() || page.isEmpty()) break;
                cursor = res.path("nextSequence").asLong();
            }
            return delta;
        }, (delta, failure) -> Platform.runLater(() -> {
            if (getScene() == null) return;
            loading = false;
            if (failure != null) {
                feedback.setText(failure.getMessage() == null ? "Nie udało się pobrać ofert." : failure.getMessage());
            } else {
                feedback.setText("");
                boolean hadNew = false;
                for (Bid b : delta) {
                    if (b.sequence() > lastSequence) {
                        loadedBids.add(b);
                        lastSequence = b.sequence();
                        hadNew = true;
                    }
                }
                if (hadNew || table.getItems().size() != loadedBids.size()) {
                    table.getItems().setAll(loadedBids);
                    if (!loadedBids.isEmpty()) table.scrollTo(loadedBids.size() - 1);
                }
                List<Bid> snapshot = List.copyOf(loadedBids);
                onLoadedCallback.accept(snapshot);
                table.setPrefHeight(38 + 42 * Math.clamp(loadedBids.size(), 1, MAX_VISIBLE_ROWS));
                range.setText(formatRange(loadedBids));
            }
            if (refreshQueued) {
                refreshQueued = false;
                refresh();
            }
        }));
    }

    private static String formatRange(List<Bid> bids) {
        if (bids.isEmpty()) return "";
        int n = bids.size();
        String suffix = n == 1 ? "1 oferta"
            : (n % 10 >= 2 && n % 10 <= 4 && (n % 100 < 12 || n % 100 > 14)) ? n + " oferty"
            : n + " ofert";
        return "Nr " + bids.getFirst().sequence() + "–" + bids.getLast().sequence() + " (" + suffix + ")";
    }

    private static Label styledLabel(String text, String style) {
        Label label = new Label(text);
        label.getStyleClass().add(style);
        return label;
    }
}
