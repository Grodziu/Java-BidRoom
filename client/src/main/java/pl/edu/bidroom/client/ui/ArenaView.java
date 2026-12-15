package pl.edu.bidroom.client.ui;

import javafx.animation.PauseTransition;
import javafx.animation.ScaleTransition;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.TilePane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import pl.edu.bidroom.client.ClientGateway;
import pl.edu.bidroom.common.Models.Auction;
import pl.edu.bidroom.common.Models.Status;
import pl.edu.bidroom.common.Models.User;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/** Live multi-auction monitor subscribing to up to 4 concurrent auctions over one TCP session. */
final class ArenaView extends VBox {
    private final ClientGateway gateway;
    private final SoundEffects sounds;
    private final Consumer<UUID> onOpen;
    private final Consumer<UUID> onRemove;
    private final BiConsumer<String, Boolean> onMessage;
    private final Function<String, String> categoryName;
    private final Function<Status, String> statusName;
    private final TilePane grid = new TilePane(16, 16);
    private final Map<UUID, Tile> tiles = new LinkedHashMap<>();

    ArenaView(ClientGateway gateway, SoundEffects sounds,
              Runnable onPick, Runnable onAutoFill,
              Consumer<UUID> onOpen, Consumer<UUID> onRemove,
              BiConsumer<String, Boolean> onMessage,
              Function<String, String> categoryName,
              Function<Status, String> statusName) {
        this.gateway = gateway;
        this.sounds = sounds;
        this.onOpen = onOpen;
        this.onRemove = onRemove;
        this.onMessage = onMessage;
        this.categoryName = categoryName;
        this.statusName = statusName;

        Label intro = label("Obserwuj i licytuj równocześnie do 4 aktywnych aukcji na jednym ekranie (równoległe subskrypcje TCP).", "subtitle");
        Button pick = new Button("+ Wybierz aukcje (max 4)");
        pick.setId("arenaPick");
        pick.setOnAction(e -> onPick.run());
        Button autoFill = new Button("Auto-uzupełnij aktywne");
        autoFill.setId("arenaAutoFill");
        autoFill.getStyleClass().add("secondary");
        autoFill.setOnAction(e -> onAutoFill.run());
        FlowPane bar = new FlowPane(10, 10, pick, autoFill);
        bar.setAlignment(Pos.CENTER_LEFT);

        grid.setId("arenaGrid");
        grid.setMinWidth(0);
        grid.setTileAlignment(Pos.TOP_LEFT);
        grid.prefTileWidthProperty().bind(Bindings.createDoubleBinding(() -> {
            double width = grid.getWidth();
            int count = Math.max(1, tiles.size());
            int cols = width >= 660 && count > 1 ? 2 : 1;
            return Math.clamp(Math.floor((width - (cols - 1) * 16) / cols), 290, 560);
        }, grid.widthProperty(), grid.getChildren()));

        setSpacing(14);
        setMinWidth(0);
        getChildren().addAll(intro, bar, grid);
    }

    void renderAuctions(List<Auction> auctions) {
        tiles.values().forEach(Tile::dispose);
        tiles.clear();
        grid.getChildren().clear();
        if (auctions.isEmpty()) {
            Label empty = label("Brak przypiętych aukcji w Arenie. Kliknij „Auto-uzupełnij aktywne” lub „+ Wybierz aukcje (max 4)”.", "empty-catalog");
            grid.getChildren().add(empty);
            return;
        }
        for (Auction a : auctions) {
            Tile tile = new Tile(a);
            tiles.put(a.auctionId(), tile);
            grid.getChildren().add(tile.card);
        }
    }

    void applySnapshots(Map<UUID, Auction> incoming) {
        for (var entry : incoming.entrySet()) {
            Tile tile = tiles.get(entry.getKey());
            if (tile != null) tile.update(entry.getValue());
        }
    }

    void tick() {
        for (Tile tile : tiles.values()) {
            tile.tick();
        }
    }

    void dispose() {
        tiles.values().forEach(Tile::dispose);
    }

    private final class Tile {
        private Auction current;
        private boolean awaiting;
        private PauseTransition flashHide;
        private final VBox card;
        private final Label statusBadge = label("", "auction-status");
        private final Label roleBadge = label("", "badge-leading");
        private final Label watchersBadge = label("Ogląda: 1 osoba", "watchers-pill");
        private final Label priceLabel = label("", "arena-price");
        private final Label timerLabel = label("", "arena-timer");
        private final Label extendFlash = label("+30 s!", "extend-flash");
        private final ProgressBar timeBar = new ProgressBar(1.0);
        private final Label leaderLabel = label("", "subtitle");
        private final Label metaLabel = label("", "card-caption");
        private final Button minBidBtn = new Button("Min");
        private final Button plusBidBtn = new Button("+1×");

        Tile(Auction initial) {
            this.current = initial;
            Label catBadge = label(categoryName.apply(initial.category()), "card-category");
            catBadge.getStyleClass().add(Visuals.categoryStyle(initial.category()));
            Button removeBtn = new Button("×");
            removeBtn.getStyleClass().addAll("secondary", "arena-remove");
            removeBtn.setOnAction(e -> onRemove.accept(current.auctionId()));

            FlowPane badges = new FlowPane(6, 6, statusBadge, catBadge, roleBadge, watchersBadge);
            badges.setAlignment(Pos.CENTER_LEFT);
            Region spacer = new Region();
            HBox.setHgrow(spacer, Priority.ALWAYS);
            HBox top = new HBox(8, badges, spacer, removeBtn);
            top.setAlignment(Pos.TOP_LEFT);
            HBox.setHgrow(badges, Priority.ALWAYS);

            Label title = label("#" + initial.auctionNumber() + " · " + initial.title(), "card-title");
            Label seller = label("Wystawia: " + initial.ownerName(), "card-caption");

            extendFlash.setVisible(false);
            extendFlash.setManaged(false);
            HBox numbers = new HBox(12, priceLabel, spacerRegion(), timerLabel, extendFlash);
            numbers.setAlignment(Pos.CENTER_LEFT);

            timeBar.setMaxWidth(Double.MAX_VALUE);
            timeBar.getStyleClass().add("time-bar");

            minBidBtn.getStyleClass().add("arena-bid-primary");
            plusBidBtn.getStyleClass().addAll("secondary", "quick-bid");
            Button detailsBtn = new Button("Szczegóły →");
            detailsBtn.getStyleClass().addAll("secondary", "quick-bid");
            detailsBtn.setOnAction(e -> onOpen.accept(current.auctionId()));

            minBidBtn.setOnAction(e -> submitBid(minimum(current)));
            plusBidBtn.setOnAction(e -> submitBid(Math.addExact(minimum(current), current.minIncrement())));

            FlowPane actions = new FlowPane(8, 8, minBidBtn, plusBidBtn, detailsBtn);
            actions.setAlignment(Pos.CENTER_LEFT);

            card = new VBox(10, top, title, seller, numbers, timeBar, leaderLabel, metaLabel, actions);
            card.setId("arena-card-" + initial.auctionId());
            card.setMinWidth(0);
            card.prefWidthProperty().bind(grid.prefTileWidthProperty());
            card.setMaxWidth(Double.MAX_VALUE);
            card.getStyleClass().addAll("card", "arena-card", Visuals.categoryStyle(initial.category()));
            refreshStatic();
            tick();
        }

        void update(Auction next) {
            if (next.version() < current.version()) return;
            Auction old = current;
            current = next;
            boolean extended = old.endAt() != null && next.endAt() != null && next.endAt().isAfter(old.endAt());
            if (extended) {
                triggerFlash();
                sounds.playExtend();
            } else if (old.bidCount() != next.bidCount()) {
                pulse(priceLabel);
                sounds.playBid();
            }
            refreshStatic();
            tick();
        }

        private void refreshStatic() {
            statusBadge.setText(statusName.apply(current.status()));
            statusBadge.getStyleClass().removeAll("status-draft", "status-scheduled", "status-active", "status-finished", "status-cancelled");
            statusBadge.getStyleClass().add("status-" + current.status().name().toLowerCase(Locale.ROOT));

            User viewer = gateway.user();
            roleBadge.getStyleClass().removeAll("badge-leading", "badge-outbid", "badge-hot");
            if (viewer != null && current.ownerId().equals(viewer.id())) {
                roleBadge.setText("Twoja aukcja");
                roleBadge.getStyleClass().add("badge-hot");
                setShown(roleBadge, true);
            } else if (viewer != null && viewer.id().equals(current.leaderId())) {
                roleBadge.setText(current.status() == Status.FINISHED ? "Wygrana" : "Prowadzisz");
                roleBadge.getStyleClass().add("badge-leading");
                setShown(roleBadge, true);
            } else if (current.status() == Status.ACTIVE && current.bidCount() >= 3) {
                roleBadge.setText("★ Gorąca");
                roleBadge.getStyleClass().add("badge-hot");
                setShown(roleBadge, true);
            } else {
                setShown(roleBadge, false);
            }

            long shownPrice = current.currentPrice() == null ? current.startingPrice() : current.currentPrice();
            priceLabel.setText(MainController.points(shownPrice));

            if (current.status() == Status.FINISHED) {
                leaderLabel.setText(current.leaderId() == null ? "Zakończona bez ofert." : "Zwycięzca: " + current.leaderName());
            } else if (current.status() == Status.CANCELLED) {
                leaderLabel.setText("Anulowana: " + (current.cancelReason() == null ? "—" : current.cancelReason()));
            } else if (current.leaderId() == null) {
                leaderLabel.setText("Brak ofert — pierwsza może być równa startowej.");
            } else {
                leaderLabel.setText("Prowadzi: " + current.leaderName());
            }

            long min = minimum(current);
            long plus = safeAdd(min, current.minIncrement());
            metaLabel.setText(MainController.offersCount(current.bidCount()) + " · min. przebicie " + MainController.points(current.minIncrement()));
            minBidBtn.setText("Min (" + MainController.points(min) + ")");
            plusBidBtn.setText("+1× (" + MainController.points(plus) + ")");
            boolean canBid = current.status() == Status.ACTIVE && viewer != null && !current.ownerId().equals(viewer.id());
            setShown(minBidBtn, canBid);
            setShown(plusBidBtn, canBid);
            setShown(timeBar, current.status() == Status.ACTIVE);
        }

        void tick() {
            int count = gateway.arenaWatchers(current.auctionId());
            watchersBadge.setText(watchersText(count));
            timerLabel.getStyleClass().removeAll("timer-overtime", "timer-critical");
            timeBar.getStyleClass().removeAll("bar-overtime", "bar-critical");
            if (current.status() == Status.ACTIVE && current.endAt() != null) {
                long left = secondsLeft(current.endAt());
                timerLabel.setText(left == 0 ? "Rozstrzyganie…" : clockText(left));
                if (left > 0 && left <= 15) {
                    timerLabel.getStyleClass().add("timer-critical");
                    timeBar.getStyleClass().add("bar-critical");
                    timeBar.setProgress(Math.clamp(left / 60.0, 0.0, 1.0));
                } else if (left > 0 && left < 60) {
                    timerLabel.getStyleClass().add("timer-overtime");
                    timeBar.getStyleClass().add("bar-overtime");
                    timeBar.setProgress(Math.clamp(left / 60.0, 0.0, 1.0));
                } else {
                    double total = Math.max(60.0, current.durationSeconds());
                    timeBar.setProgress(Math.clamp(left / total, 0.0, 1.0));
                }
            } else if (current.status() == Status.SCHEDULED && current.startAt() != null) {
                timerLabel.setText("Start za " + clockText(secondsLeft(current.startAt())));
            } else {
                timerLabel.setText(statusName.apply(current.status()));
            }
            User viewer = gateway.user();
            boolean disabled = awaiting || !gateway.online() || viewer == null
                || current.ownerId().equals(viewer.id()) || current.status() != Status.ACTIVE;
            minBidBtn.setDisable(disabled);
            plusBidBtn.setDisable(disabled);
        }

        private void submitBid(long targetAmount) {
            if (awaiting || current.status() != Status.ACTIVE) return;
            awaiting = true;
            minBidBtn.setDisable(true);
            plusBidBtn.setDisable(true);
            UUID id = current.auctionId();
            onMessage.accept("Wysyłanie oferty na #" + current.auctionNumber() + "…", false);
            gateway.submit(() -> gateway.bid(id, targetAmount), (receipt, error) -> Platform.runLater(() -> {
                awaiting = false;
                if (error != null) {
                    onMessage.accept(error.getMessage() == null ? "Nie udało się złożyć oferty." : error.getMessage(), true);
                    tick();
                    return;
                }
                update(receipt.auction());
                onMessage.accept("Przyjęto ofertę " + MainController.points(receipt.amount()) + " w aukcji #" + current.auctionNumber() + ".", false);
            }));
        }

        private void triggerFlash() {
            setShown(extendFlash, true);
            pulse(extendFlash);
            if (flashHide != null) flashHide.stop();
            flashHide = new PauseTransition(Duration.seconds(4));
            flashHide.setOnFinished(e -> setShown(extendFlash, false));
            flashHide.play();
        }

        void dispose() {
            if (flashHide != null) flashHide.stop();
        }
    }

    private long secondsLeft(Instant end) {
        return Math.max(0, java.time.Duration.between(gateway.estimatedNow(), end).getSeconds());
    }

    private static String clockText(long seconds) {
        return String.format("%02d:%02d:%02d", seconds / 3600, (seconds / 60) % 60, seconds % 60);
    }

    private static long minimum(Auction a) {
        return a.currentPrice() == null ? a.startingPrice() : Math.addExact(a.currentPrice(), a.minIncrement());
    }

    private static long safeAdd(long a, long b) {
        try { return Math.addExact(a, b); } catch (ArithmeticException e) { return 1_000_000_000_000L; }
    }

    private static String watchersText(int count) {
        if (count <= 1) return "Ogląda: 1 osoba";
        int mod100 = count % 100, mod10 = count % 10;
        if (mod10 >= 2 && mod10 <= 4 && (mod100 < 12 || mod100 > 14)) return "Ogląda: " + count + " osoby";
        return "Ogląda: " + count + " osób";
    }

    private static void pulse(Node node) {
        ScaleTransition st = new ScaleTransition(Duration.millis(150), node);
        st.setFromX(1.0); st.setFromY(1.0); st.setToX(1.08); st.setToY(1.08);
        st.setAutoReverse(true); st.setCycleCount(2); st.play();
    }

    private static Region spacerRegion() {
        Region r = new Region();
        HBox.setHgrow(r, Priority.ALWAYS);
        return r;
    }

    private static void setShown(Node node, boolean visible) {
        node.setVisible(visible);
        node.setManaged(visible);
    }

    private static Label label(String text, String style) {
        Label l = new Label(text);
        l.getStyleClass().add(style);
        l.setWrapText(true);
        return l;
    }
}
