package pl.edu.bidroom.client.ui;

import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import pl.edu.bidroom.client.ClientGateway;
import pl.edu.bidroom.common.Json;
import pl.edu.bidroom.common.Models.Bid;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

final class OfferHistory extends VBox {
    private static final int PAGE_SIZE = 20;

    private final ClientGateway gateway;
    private final UUID auctionId;
    private final java.util.function.Consumer<java.util.List<Bid>> onLoadedCallback;
    private final TableView<Bid> table = DataTables.table("offerHistory", "Nie przyjęto jeszcze żadnej oferty.", 114);
    private final Button previous = new Button("‹ Poprzednie oferty");
    private final Button next = new Button("Kolejne oferty ›");
    private final Label range = new Label();
    private final Label feedback = new Label();
    private final Deque<Long> previousCursors = new ArrayDeque<>();
    private long cursor, nextCursor;
    private boolean loading, refreshQueued, hasMore;

    OfferHistory(ClientGateway gateway, UUID auctionId, Function<Instant,String> formatDate) {
        this(gateway, auctionId, formatDate, bids -> {});
    }

    OfferHistory(ClientGateway gateway, UUID auctionId, Function<Instant,String> formatDate,
                 java.util.function.Consumer<java.util.List<Bid>> onLoadedCallback) {
        this.gateway = gateway;
        this.auctionId = auctionId;
        this.onLoadedCallback = onLoadedCallback;
        table.setFixedCellSize(42);
        DataTables.column(table, "Nr", 54, Bid::sequence);
        var participant = DataTables.column(table, "Uczestnik", 208, bid -> bid);
        participant.setCellFactory(ignored -> new TableCell<>() {
            @Override protected void updateItem(Bid bid, boolean empty) {
                super.updateItem(bid, empty);
                setGraphic(empty || bid==null ? null : Visuals.person(bid.bidderId(), bid.bidderName()));
            }
        });
        DataTables.format(DataTables.column(table, "Oferta", 108, Bid::amount), MainController::points);
        DataTables.format(DataTables.column(table, "Czas (Europe/Warsaw)", 186, Bid::acceptedAt), formatDate);
        table.getColumns().forEach(column -> column.setSortable(false));

        previous.setId("offersPrevious");
        next.setId("offersNext");
        previous.getStyleClass().add("secondary");
        next.getStyleClass().add("secondary");
        previous.setOnAction(event -> load(previousCursors.peek(), () -> previousCursors.pop(), true));
        next.setOnAction(event -> {
            long current = cursor;
            load(nextCursor, () -> previousCursors.push(current), true);
        });
        range.getStyleClass().add("subtitle");
        HBox heading = new HBox(12,styledLabel("Historia ofert", "card-title"), range);
        heading.setAlignment(Pos.BASELINE_LEFT);
        feedback.getStyleClass().add("subtitle");
        feedback.setWrapText(true);
        feedback.visibleProperty().bind(feedback.textProperty().isNotEmpty());
        feedback.managedProperty().bind(feedback.visibleProperty());
        HBox navigation = new HBox(10, previous, next);
        navigation.visibleProperty().bind(previous.visibleProperty().or(next.visibleProperty()));
        navigation.managedProperty().bind(navigation.visibleProperty());
        setSpacing(10);
        getChildren().addAll(heading, table, navigation, feedback);
        updateNavigation();
    }

    void refresh() {
        if (loading) refreshQueued = true;
        else load(cursor, () -> {}, false);
    }

    private void load(long target, Runnable onLoaded, boolean pageChanged) {
        loading = true;
        if (table.getItems().isEmpty()) feedback.setText("Pobieranie ofert…");
        updateNavigation();
        gateway.submit(() -> gateway.request("GET_BIDS", Map.of("auctionId",auctionId,"afterSequence",target,"limit",PAGE_SIZE)),
            (result,failure) -> Platform.runLater(() -> {
                if (getScene()==null) return;
                loading = false;
                if (failure!=null) {
                    feedback.setText(failure.getMessage()==null ? "Nie udało się pobrać ofert." : failure.getMessage());
                } else {
                    feedback.setText("");
                    onLoaded.run();
                    cursor = target;
                    hasMore = result.path("hasMore").asBoolean();
                    nextCursor = result.path("nextSequence").asLong();
                    var items = result.path("items").valueStream().map(n -> Json.read(n,Bid.class)).toList();
                    if (!items.equals(table.getItems())) table.getItems().setAll(items);
                    onLoadedCallback.accept(items);
                    if (pageChanged) table.scrollTo(0);
                    table.setPrefHeight(38+42*Math.clamp(items.size(),1,6));
                    range.setText(items.isEmpty() ? "" : "Nr "+items.getFirst().sequence()+"–"+items.getLast().sequence());
                }
                updateNavigation();
                if (refreshQueued) {
                    refreshQueued = false;
                    refresh();
                }
            }));
    }

    private void updateNavigation() {
        previous.setVisible(!previousCursors.isEmpty());
        previous.setManaged(previous.isVisible());
        next.setVisible(hasMore);
        next.setManaged(next.isVisible());
        previous.setDisable(loading);
        next.setDisable(loading);
    }

    private static Label styledLabel(String text, String style) {
        Label label = new Label(text);
        label.getStyleClass().add(style);
        return label;
    }
}
