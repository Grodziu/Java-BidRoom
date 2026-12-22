package pl.edu.bidroom.client.ui;

import javafx.animation.FadeTransition;
import javafx.animation.PauseTransition;
import javafx.animation.ScaleTransition;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import pl.edu.bidroom.client.ClientGateway;
import pl.edu.bidroom.common.Models.Auction;
import pl.edu.bidroom.common.Models.Status;
import pl.edu.bidroom.common.Models.User;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/** Live multi-auction monitor subscribing to up to 4 concurrent auctions over one TCP session. */
final class ArenaView extends VBox {
    private static final double TWO_COLUMN_BREAKPOINT = 840;
    private static final double GAP = 16;

    private final ClientGateway gateway;
    private final PhotoViews photos;
    private final SoundEffects sounds;
    private final Consumer<UUID> onOpen;
    private final Consumer<UUID> onRemove;
    private final BiConsumer<String, Boolean> onMessage;
    private final BiConsumer<Image, String> onZoom;
    private final Function<String, String> categoryName;
    private final Function<Status, String> statusName;
    private final GridPane grid = new GridPane();
    private final Label statusSummary = label("", "subtitle");
    private final Map<UUID, Tile> tiles = new LinkedHashMap<>();
    private final List<Node> activeCards = new ArrayList<>();
    private double knownWidth;
    private int currentCols = -1;

    ArenaView(ClientGateway gateway, PhotoViews photos, SoundEffects sounds, double initialWidth,
              Runnable onPick, Runnable onAutoFill,
              Consumer<UUID> onOpen, Consumer<UUID> onRemove,
              BiConsumer<String, Boolean> onMessage,
              BiConsumer<Image, String> onZoom,
              Function<String, String> categoryName,
              Function<Status, String> statusName) {
        this.gateway = gateway;
        this.photos = photos;
        this.sounds = sounds;
        this.knownWidth = Math.max(0, initialWidth);
        this.onOpen = onOpen;
        this.onRemove = onRemove;
        this.onMessage = onMessage;
        this.onZoom = onZoom;
        this.categoryName = categoryName;
        this.statusName = statusName;

        Label intro = label("Obserwuj i licytuj równocześnie do 4 aktywnych aukcji na jednym ekranie (równoległe subskrypcje TCP).", "subtitle");
        Button pick = new Button("+ Wybierz aukcje (max 4)");
        pick.setId("arenaPick");
        pick.setTooltip(new Tooltip("Wybierz ręcznie od 1 do 4 aktywnych aukcji"));
        pick.setOnAction(e -> onPick.run());
        Button autoFill = new Button("Auto-uzupełnij aktywne");
        autoFill.setId("arenaAutoFill");
        autoFill.getStyleClass().add("secondary");
        autoFill.setTooltip(new Tooltip("Automatycznie przypnij do 4 najszybciej kończących się aukcji"));
        autoFill.setOnAction(e -> onAutoFill.run());

        FlowPane bar = new FlowPane(10, 8, pick, autoFill, statusSummary);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setMinWidth(0);

        grid.setId("arenaGrid");
        grid.setHgap(GAP);
        grid.setVgap(GAP);
        grid.setMinWidth(0);
        grid.setMaxWidth(Double.MAX_VALUE);
        grid.widthProperty().addListener((obs, oldVal, newVal) -> {
            double w = newVal.doubleValue();
            if (w > 0) {
                knownWidth = w;
                int desired = desiredColumns(activeCards.size());
                if (desired != currentCols) layoutCards(desired);
                updatePhotoSizes();
            }
        });

        setSpacing(14);
        setMinWidth(0);
        setMaxWidth(Double.MAX_VALUE);
        getChildren().addAll(intro, bar, grid);
    }

    void showLoading(int placeholderCount) {
        if (!tiles.isEmpty()) return;
        statusSummary.setText("Ładowanie Areny…");
        activeCards.clear();
        int count = Math.clamp(placeholderCount, 1, 4);
        for (int i = 0; i < count; i++) {
            HBox skeleton = new HBox(14);
            skeleton.getStyleClass().addAll("card", "arena-card", "arena-skeleton");
            skeleton.setMinWidth(0);
            skeleton.setMinHeight(220);
            skeleton.setMaxWidth(Double.MAX_VALUE);
            Region thumbStub = skeletonBar(160, 176);
            thumbStub.setMinWidth(140);
            VBox rightStub = new VBox(12,
                skeletonBar(160, 14),
                skeletonBar(240, 20),
                skeletonBar(130, 28),
                skeletonBar(Double.MAX_VALUE, 7));
            HBox.setHgrow(rightStub, Priority.ALWAYS);
            skeleton.getChildren().addAll(thumbStub, rightStub);
            activeCards.add(skeleton);
        }
        currentCols = -1;
        layoutCards(desiredColumns(activeCards.size()));
    }

    void syncAuctions(List<Auction> auctions) {
        if (auctions.isEmpty()) {
            tiles.values().forEach(Tile::dispose);
            tiles.clear();
            activeCards.clear();
            statusSummary.setText("Przypięte: 0 / 4");
            Label empty = label("Brak przypiętych aukcji w Arenie. Kliknij „Auto-uzupełnij aktywne” lub „+ Wybierz aukcje (max 4)”.", "empty-catalog");
            empty.setMaxWidth(Double.MAX_VALUE);
            activeCards.add(empty);
            currentCols = -1;
            layoutCards(1);
            return;
        }

        statusSummary.setText("Aktywne kafle: " + auctions.size() + " / 4");
        List<UUID> incomingOrder = auctions.stream().map(Auction::auctionId).toList();
        if (incomingOrder.equals(List.copyOf(tiles.keySet()))) {
            for (Auction a : auctions) {
                Tile existing = tiles.get(a.auctionId());
                if (existing != null) existing.update(a);
            }
            return;
        }

        int targetCols = desiredColumns(auctions.size());
        double estCardWidth = estimatedCardWidth(targetCols);

        Map<UUID, Tile> nextTiles = new LinkedHashMap<>();
        for (Auction a : auctions) {
            Tile existing = tiles.remove(a.auctionId());
            if (existing != null) {
                existing.update(a);
                existing.resizePhotoForCardWidth(estCardWidth);
                nextTiles.put(a.auctionId(), existing);
            } else {
                nextTiles.put(a.auctionId(), new Tile(a, estCardWidth));
            }
        }
        tiles.values().forEach(Tile::dispose);
        tiles.clear();
        tiles.putAll(nextTiles);

        activeCards.clear();
        for (Tile tile : tiles.values()) {
            activeCards.add(tile.card);
        }
        currentCols = -1;
        layoutCards(targetCols);
    }

    void setStatusNote(String text) {
        if (text != null && !text.isBlank()) {
            statusSummary.setText(text);
        }
    }

    private int desiredColumns(int count) {
        if (count <= 1) return 1;
        double width = grid.getWidth() > 0 ? grid.getWidth() : knownWidth;
        return width >= TWO_COLUMN_BREAKPOINT ? 2 : 1;
    }

    private double estimatedCardWidth(int cols) {
        double width = grid.getWidth() > 0 ? grid.getWidth() : knownWidth;
        if (width <= 0) return 560;
        return Math.max(300, (width - (cols - 1) * GAP) / Math.max(1, cols));
    }

    private void updatePhotoSizes() {
        if (tiles.isEmpty()) return;
        double cardWidth = estimatedCardWidth(Math.max(1, currentCols));
        for (Tile tile : tiles.values()) {
            tile.resizePhotoForCardWidth(cardWidth);
        }
    }

    private void layoutCards(int cols) {
        currentCols = cols;
        grid.getChildren().clear();
        grid.getColumnConstraints().clear();
        for (int c = 0; c < cols; c++) {
            ColumnConstraints cc = new ColumnConstraints();
            cc.setPercentWidth(100.0 / cols);
            cc.setHgrow(Priority.ALWAYS);
            cc.setFillWidth(true);
            grid.getColumnConstraints().add(cc);
        }
        for (int i = 0; i < activeCards.size(); i++) {
            Node card = activeCards.get(i);
            int col = i % cols;
            int row = i / cols;
            GridPane.setHgrow(card, Priority.ALWAYS);
            GridPane.setFillWidth(card, true);
            GridPane.setFillHeight(card, true);
            grid.add(card, col, row);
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
        tiles.clear();
    }

    private enum Urgency { NONE, NORMAL, OVERTIME, CRITICAL }

    private final class Tile {
        private Auction current;
        private boolean awaiting;
        private PauseTransition flashHide;
        private Urgency urgency = Urgency.NONE;
        private String lastWatchersText = "";
        private String lastTimerText = "";
        private double lastProgress = -1.0;
        private Boolean lastDisabled;
        private double appliedPhotoWidth = -1;

        private final HBox card;
        private final StackPane photoBox;
        private final Label statusBadge = label("", "auction-status");
        private final Label roleBadge = label("", "badge-leading");
        private final Label watchersBadge = label("Ogląda: 1 osoba", "watchers-pill");
        private final Label titleLabel = label("", "card-title");
        private final Label priceLabel = label("", "arena-price");
        private final Label timerLabel = label("", "arena-timer");
        private final Label extendFlash = label("+30 s!", "extend-flash");
        private final ProgressBar timeBar = new ProgressBar(1.0);
        private final Label leaderLabel = label("", "subtitle");
        private final Label metaLabel = label("", "card-caption");
        private final Button minBidBtn = new Button("Min");
        private final Button plusBidBtn = new Button("+1×");

        Tile(Auction initial, double initialCardWidth) {
            this.current = initial;
            double initPhotoW = photoWidthFor(initialCardWidth);
            double initPhotoH = photoHeightFor(initialCardWidth);
            this.photoBox = photos.create(initial, initPhotoW, initPhotoH,
                onZoom == null ? null : img -> onZoom.accept(img, current.title()));
            this.photoBox.getStyleClass().add("arena-photo");
            resizePhotoForCardWidth(initialCardWidth);

            Label catBadge = label(categoryName.apply(initial.category()), "card-category");
            catBadge.getStyleClass().add(Visuals.categoryStyle(initial.category()));
            Button removeBtn = new Button("×");
            removeBtn.getStyleClass().addAll("secondary", "arena-remove");
            removeBtn.setTooltip(new Tooltip("Usuń tę aukcję z Areny"));
            removeBtn.setAccessibleText("Usuń z Areny");
            removeBtn.setOnAction(e -> onRemove.accept(current.auctionId()));

            FlowPane badges = new FlowPane(6, 6, statusBadge, catBadge, roleBadge, watchersBadge);
            badges.setAlignment(Pos.CENTER_LEFT);
            badges.setMinHeight(26);
            HBox top = new HBox(8, badges, removeBtn);
            top.setAlignment(Pos.TOP_LEFT);
            HBox.setHgrow(badges, Priority.ALWAYS);

            titleLabel.setText("#" + initial.auctionNumber() + " · " + initial.title());
            titleLabel.setMinWidth(0);
            titleLabel.setCursor(Cursor.HAND);
            titleLabel.setTooltip(new Tooltip("Otwórz szczegóły aukcji"));
            titleLabel.setOnMouseClicked(e -> onOpen.accept(current.auctionId()));
            Label seller = label("Wystawia: " + initial.ownerName(), "card-caption");
            VBox headingText = new VBox(2, titleLabel, seller);
            headingText.setMinWidth(0);

            timerLabel.getStyleClass().add("mono-timer");
            extendFlash.setVisible(false);
            extendFlash.setMouseTransparent(true);
            HBox numbersRow = new HBox(12, priceLabel, spacerRegion(), timerLabel);
            numbersRow.setAlignment(Pos.CENTER_LEFT);
            StackPane numbersWrap = new StackPane(numbersRow, extendFlash);
            StackPane.setAlignment(extendFlash, Pos.CENTER_RIGHT);

            timeBar.setMaxWidth(Double.MAX_VALUE);
            timeBar.getStyleClass().add("time-bar");

            minBidBtn.getStyleClass().add("arena-bid-primary");
            minBidBtn.setTooltip(new Tooltip("Złóż minimalną wymaganą ofertę"));
            plusBidBtn.getStyleClass().addAll("secondary", "quick-bid");
            plusBidBtn.setTooltip(new Tooltip("Złóż ofertę o jedno przebicie wyższą od minimum"));
            Button detailsBtn = new Button("Szczegóły →");
            detailsBtn.getStyleClass().addAll("secondary", "quick-bid");
            detailsBtn.setTooltip(new Tooltip("Otwórz pełny widok aukcji i wykres ceny"));
            detailsBtn.setOnAction(e -> onOpen.accept(current.auctionId()));

            minBidBtn.setOnAction(e -> submitBid(minimum(current)));
            plusBidBtn.setOnAction(e -> submitBid(safeAdd(minimum(current), current.minIncrement())));

            FlowPane actions = new FlowPane(8, 6, minBidBtn, plusBidBtn, detailsBtn);
            actions.setAlignment(Pos.CENTER_LEFT);

            Region bottomSpacer = new Region();
            VBox.setVgrow(bottomSpacer, Priority.ALWAYS);

            VBox infoColumn = new VBox(8, top, headingText, numbersWrap, timeBar, leaderLabel, metaLabel, bottomSpacer, actions);
            infoColumn.setMinWidth(0);
            infoColumn.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(infoColumn, Priority.ALWAYS);

            card = new HBox(15, photoBox, infoColumn);
            card.setAlignment(Pos.CENTER_LEFT);
            card.setId("arena-card-" + initial.auctionId());
            card.setMinWidth(0);
            card.setMinHeight(216);
            card.setMaxWidth(Double.MAX_VALUE);
            card.setMaxHeight(Double.MAX_VALUE);
            card.getStyleClass().addAll("card", "arena-card", Visuals.categoryStyle(initial.category()));
            refreshStatic();
            tick();
        }

        void resizePhotoForCardWidth(double cardWidth) {
            double pw = photoWidthFor(cardWidth);
            double ph = photoHeightFor(cardWidth);
            if (Math.abs(pw - appliedPhotoWidth) < 1) return;
            appliedPhotoWidth = pw;
            photoBox.setMinSize(pw, ph);
            photoBox.setPrefSize(pw, ph);
            photoBox.setMaxSize(pw, ph);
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
            if (!old.equals(next)) {
                refreshStatic();
            }
            tick();
        }

        private void refreshStatic() {
            String nextTitle = "#" + current.auctionNumber() + " · " + current.title();
            if (!nextTitle.equals(titleLabel.getText())) titleLabel.setText(nextTitle);

            String nextStatusText = statusName.apply(current.status());
            if (!nextStatusText.equals(statusBadge.getText())) statusBadge.setText(nextStatusText);
            String statusClass = "status-" + current.status().name().toLowerCase(Locale.ROOT);
            if (!statusBadge.getStyleClass().contains(statusClass)) {
                statusBadge.getStyleClass().removeAll("status-draft", "status-scheduled", "status-active", "status-finished", "status-cancelled");
                statusBadge.getStyleClass().add(statusClass);
            }

            User viewer = gateway.user();
            String roleText = null;
            String roleClass = null;
            if (viewer != null && current.ownerId().equals(viewer.id())) {
                roleText = "Twoja aukcja";
                roleClass = "badge-hot";
            } else if (viewer != null && viewer.id().equals(current.leaderId())) {
                roleText = current.status() == Status.FINISHED ? "Wygrana" : "Prowadzisz";
                roleClass = "badge-leading";
            } else if (current.status() == Status.ACTIVE && current.bidCount() >= 3) {
                roleText = "★ Gorąca";
                roleClass = "badge-hot";
            }
            if (roleText != null) {
                if (!roleText.equals(roleBadge.getText())) roleBadge.setText(roleText);
                if (!roleBadge.getStyleClass().contains(roleClass)) {
                    roleBadge.getStyleClass().removeAll("badge-leading", "badge-outbid", "badge-hot");
                    roleBadge.getStyleClass().add(roleClass);
                }
                setShown(roleBadge, true);
            } else {
                setShown(roleBadge, false);
            }

            long shownPrice = current.currentPrice() == null ? current.startingPrice() : current.currentPrice();
            String nextPrice = MainController.points(shownPrice);
            if (!nextPrice.equals(priceLabel.getText())) priceLabel.setText(nextPrice);

            String nextLeader;
            if (current.status() == Status.FINISHED) {
                nextLeader = current.leaderId() == null ? "Zakończona bez ofert." : "Zwycięzca: " + current.leaderName();
            } else if (current.status() == Status.CANCELLED) {
                nextLeader = "Anulowana: " + (current.cancelReason() == null ? "—" : current.cancelReason());
            } else if (current.leaderId() == null) {
                nextLeader = "Brak ofert — pierwsza może być równa startowej.";
            } else {
                nextLeader = "Prowadzi: " + current.leaderName();
            }
            if (!nextLeader.equals(leaderLabel.getText())) leaderLabel.setText(nextLeader);

            long min = minimum(current);
            long plus = safeAdd(min, current.minIncrement());
            String nextMeta = MainController.offersCount(current.bidCount()) + " · min. przebicie " + MainController.points(current.minIncrement());
            if (!nextMeta.equals(metaLabel.getText())) metaLabel.setText(nextMeta);
            String minText = "Min (" + MainController.points(min) + ")";
            String plusText = "+1× (" + MainController.points(plus) + ")";
            if (!minText.equals(minBidBtn.getText())) minBidBtn.setText(minText);
            if (!plusText.equals(plusBidBtn.getText())) plusBidBtn.setText(plusText);

            boolean canBid = current.status() == Status.ACTIVE && viewer != null && !current.ownerId().equals(viewer.id());
            setShown(minBidBtn, canBid);
            setShown(plusBidBtn, canBid);
            setShown(timeBar, current.status() == Status.ACTIVE);
        }

        void tick() {
            int count = gateway.arenaWatchers(current.auctionId());
            String nextWatchers = watchersText(count);
            if (!nextWatchers.equals(lastWatchersText)) {
                lastWatchersText = nextWatchers;
                watchersBadge.setText(nextWatchers);
            }

            Urgency nextUrgency = Urgency.NORMAL;
            String nextTimer;
            double nextProgress = lastProgress;
            if (current.status() == Status.ACTIVE && current.endAt() != null) {
                long left = secondsLeft(current.endAt());
                nextTimer = left == 0 ? "Rozstrzyganie…" : clockText(left);
                if (left > 0 && left <= 15) {
                    nextUrgency = Urgency.CRITICAL;
                    nextProgress = Math.clamp(left / 60.0, 0.0, 1.0);
                } else if (left > 0 && left < 60) {
                    nextUrgency = Urgency.OVERTIME;
                    nextProgress = Math.clamp(left / 60.0, 0.0, 1.0);
                } else {
                    double total = Math.max(60.0, current.durationSeconds());
                    nextProgress = Math.clamp(left / total, 0.0, 1.0);
                }
            } else if (current.status() == Status.SCHEDULED && current.startAt() != null) {
                nextTimer = "Start za " + clockText(secondsLeft(current.startAt()));
            } else {
                nextTimer = statusName.apply(current.status());
            }

            if (!nextTimer.equals(lastTimerText)) {
                lastTimerText = nextTimer;
                timerLabel.setText(nextTimer);
            }
            if (nextUrgency != urgency) {
                urgency = nextUrgency;
                timerLabel.getStyleClass().removeAll("timer-overtime", "timer-critical");
                timeBar.getStyleClass().removeAll("bar-overtime", "bar-critical");
                if (urgency == Urgency.CRITICAL) {
                    timerLabel.getStyleClass().add("timer-critical");
                    timeBar.getStyleClass().add("bar-critical");
                } else if (urgency == Urgency.OVERTIME) {
                    timerLabel.getStyleClass().add("timer-overtime");
                    timeBar.getStyleClass().add("bar-overtime");
                }
            }
            if (current.status() == Status.ACTIVE && Math.abs(nextProgress - lastProgress) > 0.002) {
                lastProgress = nextProgress;
                timeBar.setProgress(nextProgress);
            }

            User viewer = gateway.user();
            boolean disabled = awaiting || !gateway.online() || viewer == null
                || current.ownerId().equals(viewer.id()) || current.status() != Status.ACTIVE;
            if (!Objects.equals(lastDisabled, disabled)) {
                lastDisabled = disabled;
                minBidBtn.setDisable(disabled);
                plusBidBtn.setDisable(disabled);
            }
        }

        private void submitBid(long targetAmount) {
            if (awaiting || current.status() != Status.ACTIVE) return;
            awaiting = true;
            lastDisabled = true;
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
            extendFlash.setVisible(true);
            extendFlash.setOpacity(1.0);
            pulse(extendFlash);
            if (flashHide != null) flashHide.stop();
            flashHide = new PauseTransition(Duration.seconds(3.5));
            flashHide.setOnFinished(e -> {
                FadeTransition out = new FadeTransition(Duration.millis(220), extendFlash);
                out.setFromValue(1.0);
                out.setToValue(0.0);
                out.setOnFinished(ev -> extendFlash.setVisible(false));
                out.play();
            });
            flashHide.play();
        }

        void dispose() {
            if (flashHide != null) flashHide.stop();
        }
    }

    private static double photoWidthFor(double cardWidth) {
        if (cardWidth >= 620) return 196;
        if (cardWidth >= 500) return 164;
        if (cardWidth >= 420) return 134;
        return 108;
    }

    private static double photoHeightFor(double cardWidth) {
        if (cardWidth >= 620) return 196;
        if (cardWidth >= 500) return 176;
        if (cardWidth >= 420) return 156;
        return 134;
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
        st.setFromX(1.0); st.setFromY(1.0); st.setToX(1.07); st.setToY(1.07);
        st.setAutoReverse(true); st.setCycleCount(2); st.play();
    }

    private static Region spacerRegion() {
        Region r = new Region();
        HBox.setHgrow(r, Priority.ALWAYS);
        return r;
    }

    private static Region skeletonBar(double width, double height) {
        Region r = new Region();
        r.setPrefHeight(height);
        r.setMinHeight(height);
        r.setMaxHeight(height);
        r.setMaxWidth(width);
        r.getStyleClass().add("skeleton-bar");
        return r;
    }

    private static void setShown(Node node, boolean visible) {
        if (node.isVisible() != visible) node.setVisible(visible);
        if (node.isManaged() != visible) node.setManaged(visible);
    }

    private static Label label(String text, String style) {
        Label l = new Label(text);
        l.getStyleClass().add(style);
        l.setWrapText(true);
        return l;
    }
}
