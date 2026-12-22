package pl.edu.bidroom.client.ui;

import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Circle;
import pl.edu.bidroom.client.ClientGateway;
import pl.edu.bidroom.common.Models.ChatMessage;
import pl.edu.bidroom.common.Models.ChatPeer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Two-column chat view: conversation & user picker on the left, live ChatPanel with emojis on the right. */
final class ChatRoomView extends HBox {
    private static final PseudoClass CURRENT = PseudoClass.getPseudoClass("current");
    private static final long PEER_REFRESH_INTERVAL_NANOS = 8_000_000_000L;

    private final ClientGateway gateway;
    private final Consumer<Long> onConversationSelected;
    private final VBox sidebar = new VBox(10);
    private final TextField searchField = new TextField();
    private final Button globalBtn = new Button();
    private final Label globalBadge = new Label();
    private final Label usersHeading = new Label("Użytkownicy");
    private final VBox peersContainer = new VBox(6);
    private final ScrollPane peersScroll = new ScrollPane();
    private final ChatPanel chatPanel;

    private List<ChatPeer> peers = List.of();
    private Long selectedPeerId;
    private Long pendingSelectPeerId;
    private int unreadGlobal;
    private Map<Long, Integer> unreadByPeer = new HashMap<>();
    private long lastPeersFetch;
    private boolean loadingPeers;

    ChatRoomView(ClientGateway gateway, double listPrefHeight, BiConsumer<String, Boolean> onMessage,
                 Consumer<Long> onConversationSelected) {
        this.gateway = gateway;
        this.onConversationSelected = onConversationSelected;

        setId("chatRoomView");
        setSpacing(14);
        setMinWidth(0);
        setMaxWidth(Double.MAX_VALUE);

        Label heading = new Label("Rozmówcy");
        heading.getStyleClass().add("card-title");
        Label hintSub = new Label("Kliknij osobę, aby pisać prywatnie 1-na-1");
        hintSub.getStyleClass().add("card-caption");
        hintSub.setWrapText(true);
        Button refreshBtn = new Button("↻");
        refreshBtn.setId("chatPeersRefresh");
        refreshBtn.getStyleClass().addAll("secondary", "chat-refresh-btn");
        refreshBtn.setTooltip(new Tooltip("Odśwież listę użytkowników i statusy online"));
        refreshBtn.setOnAction(e -> loadPeers(true));
        HBox topRow = new HBox(8, heading, spacer(), refreshBtn);
        topRow.setAlignment(Pos.CENTER_LEFT);
        VBox topHeader = new VBox(2, topRow, hintSub);

        searchField.setId("chatPeerSearch");
        searchField.setPromptText("Szukaj użytkownika…");
        searchField.setMinWidth(0);
        searchField.textProperty().addListener((obs, o, n) -> renderPeers());

        globalBtn.setId("chatRoomGlobal");
        globalBtn.setMaxWidth(Double.MAX_VALUE);
        globalBtn.getStyleClass().addAll("chat-peer-row");
        globalBtn.setOnAction(e -> selectGlobal());
        buildGlobalButtonGraphic();

        usersHeading.getStyleClass().add("chat-section-label");

        peersContainer.setFillWidth(true);
        peersScroll.setId("chatPeersScroll");
        peersScroll.setContent(peersContainer);
        peersScroll.setFitToWidth(true);
        peersScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        peersScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        peersScroll.setPrefViewportHeight(Math.max(180, listPrefHeight - 40));
        peersScroll.getStyleClass().add("chat-peers-scroll");
        VBox.setVgrow(peersScroll, Priority.ALWAYS);

        sidebar.setId("chatPeerList");
        sidebar.setMinWidth(185);
        sidebar.prefWidthProperty().bind(Bindings.createDoubleBinding(
            () -> {
                double w = getWidth();
                if (w <= 0) return 240.0;
                if (w < 680) return 190.0;
                if (w < 900) return 225.0;
                return 255.0;
            },
            widthProperty()
        ));
        sidebar.maxWidthProperty().bind(sidebar.prefWidthProperty());
        sidebar.getStyleClass().addAll("card", "chat-sidebar");
        sidebar.getChildren().addAll(topHeader, searchField, globalBtn, usersHeading, peersScroll);

        chatPanel = new ChatPanel(
            gateway, null, null,
            "Czat ogólny użytkowników",
            "Pisz na żywo ze wszystkimi zalogowanymi użytkownikami BidRoom — dostępne są emotki 😊",
            listPrefHeight,
            onMessage
        );
        HBox.setHgrow(chatPanel, Priority.ALWAYS);

        getChildren().addAll(sidebar, chatPanel);
        updateSelectionHighlight();
        loadPeers(true);
    }

    Long selectedPeerId() {
        return selectedPeerId;
    }

    void focusUserSearch() {
        Platform.runLater(searchField::requestFocus);
    }

    void selectPeerById(Long peerId) {
        if (peerId == null) {
            selectGlobal();
            return;
        }
        ChatPeer found = peers.stream().filter(p -> peerId.equals(p.id())).findFirst().orElse(null);
        if (found != null) {
            pendingSelectPeerId = null;
            selectPeer(found);
        } else {
            pendingSelectPeerId = peerId;
            loadPeers(true);
        }
    }

    void syncOnline() {
        chatPanel.syncOnline();
        if (gateway.online() && System.nanoTime() - lastPeersFetch > PEER_REFRESH_INTERVAL_NANOS) {
            loadPeers(false);
        }
    }

    void refreshAll() {
        loadPeers(true);
        chatPanel.reload();
    }

    void syncUnread(int globalCount, Map<Long, Integer> peerCounts) {
        this.unreadGlobal = Math.max(0, globalCount);
        this.unreadByPeer = peerCounts == null ? Map.of() : new HashMap<>(peerCounts);
        updateBadge(globalBadge, unreadGlobal);
        renderPeers();
    }

    boolean handleIncoming(ChatMessage msg) {
        if (msg == null || msg.auctionId() != null) return false;
        boolean matched = chatPanel.matches(msg);
        if (matched) {
            chatPanel.appendMessage(msg);
        }
        if (msg.recipientId() != null) {
            // Someone sent or received a DM — refresh peer order/online status shortly.
            loadPeers(false);
        }
        return matched;
    }

    private void selectGlobal() {
        selectedPeerId = null;
        updateSelectionHighlight();
        chatPanel.switchDirectTarget(
            null, null,
            "Czat ogólny użytkowników",
            "Pisz na żywo ze wszystkimi zalogowanymi użytkownikami BidRoom — dostępne są emotki 😊"
        );
        if (onConversationSelected != null) onConversationSelected.accept(null);
    }

    private void selectPeer(ChatPeer peer) {
        if (peer == null) return;
        selectedPeerId = peer.id();
        updateSelectionHighlight();
        chatPanel.switchDirectTarget(
            peer.id(),
            peer.displayName(),
            "Czat prywatny · " + peer.displayName(),
            peerSubtitle(peer)
        );
        if (onConversationSelected != null) onConversationSelected.accept(peer.id());
    }

    private static String peerSubtitle(ChatPeer peer) {
        String state = peer.online() ? "Online" : "Offline";
        return "@" + peer.login() + " · " + state + " · Prywatna rozmowa 1-na-1";
    }

    private void loadPeers(boolean force) {
        if (!gateway.online() || gateway.user() == null) return;
        if (loadingPeers && !force) return;
        loadingPeers = true;
        lastPeersFetch = System.nanoTime();
        gateway.submit(gateway::loadChatPeers, (items, error) -> Platform.runLater(() -> {
            loadingPeers = false;
            if (getScene() == null) return;
            if (error != null) {
                if (peers.isEmpty()) {
                    Label hint = new Label(error.getMessage() != null && error.getMessage().contains("Nieznane polecenie")
                        ? "Uruchom ponownie 1-Start-serwera.cmd, aby włączyć listę użytkowników."
                        : "Nie udało się pobrać listy użytkowników.");
                    hint.getStyleClass().add("chat-empty");
                    hint.setWrapText(true);
                    peersContainer.getChildren().setAll(hint);
                }
                return;
            }
            peers = items == null ? List.of() : List.copyOf(items);
            if (pendingSelectPeerId != null) {
                Long target = pendingSelectPeerId;
                pendingSelectPeerId = null;
                peers.stream().filter(p -> target.equals(p.id())).findFirst().ifPresent(this::selectPeer);
            }
            if (selectedPeerId != null) {
                peers.stream().filter(p -> p.id().equals(selectedPeerId)).findFirst()
                    .ifPresent(p -> chatPanel.updateHeaderSubtitle(peerSubtitle(p)));
            }
            renderPeers();
        }));
    }

    private void renderPeers() {
        String filter = searchField.getText() == null ? "" : searchField.getText().strip().toLowerCase(Locale.ROOT);
        long onlineCount = peers.stream().filter(ChatPeer::online).count();
        usersHeading.setText(peers.isEmpty()
            ? "Użytkownicy"
            : onlineCount > 0
                ? "Użytkownicy (" + peers.size() + " · " + onlineCount + " online)"
                : "Użytkownicy (" + peers.size() + ")");

        List<ChatPeer> filtered = new ArrayList<>();
        for (ChatPeer peer : peers) {
            if (filter.isEmpty()
                || (peer.displayName() != null && peer.displayName().toLowerCase(Locale.ROOT).contains(filter))
                || (peer.login() != null && peer.login().toLowerCase(Locale.ROOT).contains(filter))) {
                filtered.add(peer);
            }
        }

        if (filtered.isEmpty()) {
            Label empty = new Label(peers.isEmpty() ? "Brak innych użytkowników." : "Brak pasujących użytkowników.");
            empty.getStyleClass().add("chat-empty");
            empty.setWrapText(true);
            peersContainer.getChildren().setAll(empty);
            return;
        }

        List<Button> rows = new ArrayList<>(filtered.size());
        for (ChatPeer peer : filtered) {
            rows.add(peerRow(peer));
        }
        peersContainer.getChildren().setAll(rows);
        updateSelectionHighlight();
    }

    private Button peerRow(ChatPeer peer) {
        StackPane avatarWrap = new StackPane(Visuals.avatar(peer.id(), 26));
        Circle dot = new Circle(4.5);
        dot.getStyleClass().add(peer.online() ? "peer-dot-online" : "peer-dot-offline");
        StackPane.setAlignment(dot, Pos.BOTTOM_RIGHT);
        avatarWrap.getChildren().add(dot);

        Label name = new Label(peer.displayName());
        name.getStyleClass().add("chat-peer-name");
        name.setMaxWidth(Double.MAX_VALUE);

        HBox nameRow = new HBox(5, name);
        nameRow.setAlignment(Pos.CENTER_LEFT);
        if (peer.admin()) {
            Label badge = new Label("ADMIN");
            badge.getStyleClass().add("chat-admin-badge");
            badge.setMinWidth(Region.USE_PREF_SIZE);
            nameRow.getChildren().add(badge);
        }

        Label meta = new Label("@" + peer.login() + (peer.online() ? " · online" : ""));
        meta.getStyleClass().add(peer.online() ? "chat-peer-meta-online" : "chat-peer-meta");

        VBox text = new VBox(1, nameRow, meta);
        text.setMinWidth(0);
        HBox.setHgrow(text, Priority.ALWAYS);

        Label unread = new Label();
        unread.getStyleClass().add("chat-unread-pill");
        updateBadge(unread, unreadByPeer.getOrDefault(peer.id(), 0));

        HBox box = new HBox(8, avatarWrap, text, unread);
        box.setAlignment(Pos.CENTER_LEFT);
        box.setMinWidth(0);

        Button btn = new Button();
        btn.setId("chatPeer-" + peer.id());
        btn.setUserData(peer.id());
        btn.setMaxWidth(Double.MAX_VALUE);
        btn.setGraphic(box);
        btn.getStyleClass().add("chat-peer-row");
        btn.pseudoClassStateChanged(CURRENT, Objects.equals(selectedPeerId, peer.id()));
        btn.setOnAction(e -> selectPeer(peer));
        return btn;
    }

    private void buildGlobalButtonGraphic() {
        Label icon = new Label("🌐");
        icon.getStyleClass().add("chat-global-icon");
        Label name = new Label("Czat ogólny");
        name.getStyleClass().add("chat-peer-name");
        Label sub = new Label("Wszyscy użytkownicy");
        sub.getStyleClass().add("chat-peer-meta");
        VBox text = new VBox(1, name, sub);
        text.setMinWidth(0);
        HBox.setHgrow(text, Priority.ALWAYS);

        globalBadge.getStyleClass().add("chat-unread-pill");
        updateBadge(globalBadge, unreadGlobal);

        HBox row = new HBox(8, icon, text, globalBadge);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setMinWidth(0);
        globalBtn.setGraphic(row);
    }

    private void updateSelectionHighlight() {
        globalBtn.pseudoClassStateChanged(CURRENT, selectedPeerId == null);
        for (var node : peersContainer.getChildren()) {
            if (node instanceof Button btn && btn.getUserData() instanceof Long id) {
                btn.pseudoClassStateChanged(CURRENT, Objects.equals(selectedPeerId, id));
            }
        }
    }

    private static void updateBadge(Label badge, int count) {
        boolean show = count > 0;
        badge.setText(show ? (count > 99 ? "99+" : String.valueOf(count)) : "");
        badge.setVisible(show);
        badge.setManaged(show);
    }

    private static Region spacer() {
        Region r = new Region();
        HBox.setHgrow(r, Priority.ALWAYS);
        return r;
    }
}
