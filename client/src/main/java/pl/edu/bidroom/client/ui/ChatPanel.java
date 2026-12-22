package pl.edu.bidroom.client.ui;

import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import pl.edu.bidroom.client.ClientGateway;
import pl.edu.bidroom.common.Models.ChatMessage;
import pl.edu.bidroom.common.Models.User;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;

/** Reusable real-time chat panel with emoji picker for global chat, direct messages, and live auction rooms. */
final class ChatPanel extends VBox {
    private static final DateTimeFormatter TIME_FMT =
        DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.of("Europe/Warsaw"));
    private static final List<String> EMOJIS = List.of(
        "😀", "😂", "😊", "😍", "😎", "🤩", "😮", "🤔",
        "😅", "🙌", "👏", "👍", "👎", "💖", "🔥", "⚡",
        "💰", "💎", "🏆", "🎉", "🚀", "🤝", "👀", "⏳",
        "🔔", "🎁", "🎧", "💻", "🎒", "☕", "🎓", "✨"
    );

    private final ClientGateway gateway;
    private UUID auctionId;
    private Long peerId;
    private final boolean compact;
    private final BiConsumer<String, Boolean> onMessage;
    private final Label titleLabel = new Label();
    private final Label subtitleLabel = new Label();
    private final ScrollPane listScroll = new ScrollPane();
    private final VBox messagesBox = new VBox(10);
    private final Label emptyLabel = new Label("Brak wiadomości — napisz pierwszy! 👋");
    private final Label statusLabel = new Label("");
    private final FlowPane emojiTray = new FlowPane(5, 5);
    private final ToggleButton emojiToggle = new ToggleButton("😊");
    private final TextField input = new TextField();
    private final Button sendBtn = new Button("Wyślij");
    private final Set<Long> seenIds = new HashSet<>();
    private int loadStamp;
    private boolean sending;

    ChatPanel(ClientGateway gateway, UUID auctionId, String heading, String subtitle,
              double listPrefHeight, BiConsumer<String, Boolean> onMessage) {
        this(gateway, auctionId, null, heading, subtitle, listPrefHeight, false, null, onMessage);
    }

    ChatPanel(ClientGateway gateway, UUID auctionId, Long peerId, String heading, String subtitle,
              double listPrefHeight, BiConsumer<String, Boolean> onMessage) {
        this(gateway, auctionId, peerId, heading, subtitle, listPrefHeight, false, null, onMessage);
    }

    ChatPanel(ClientGateway gateway, UUID auctionId, Long peerId, String heading, String subtitle,
              double listPrefHeight, boolean compact, String idPrefix, BiConsumer<String, Boolean> onMessage) {
        this.gateway = gateway;
        this.auctionId = auctionId;
        this.peerId = peerId;
        this.compact = compact;
        this.onMessage = onMessage;

        String prefix = idPrefix != null ? idPrefix : (auctionId == null ? "globalChat" : "auctionChat");
        applyIds(prefix);
        setSpacing(compact ? 8 : 10);
        setMinWidth(0);
        setMaxWidth(Double.MAX_VALUE);
        getStyleClass().addAll(compact ? List.of("chat-panel", "chat-panel-compact") : List.of("card", "chat-panel"));

        titleLabel.setText(heading);
        titleLabel.getStyleClass().add(compact ? "chat-dock-title" : "card-title");
        subtitleLabel.setText(subtitle);
        subtitleLabel.getStyleClass().add("subtitle");
        subtitleLabel.setWrapText(true);
        subtitleLabel.visibleProperty().bind(subtitleLabel.textProperty().isNotEmpty());
        subtitleLabel.managedProperty().bind(subtitleLabel.visibleProperty());
        statusLabel.getStyleClass().add("card-caption");
        statusLabel.visibleProperty().bind(statusLabel.textProperty().isNotEmpty());
        statusLabel.managedProperty().bind(statusLabel.visibleProperty());

        HBox headerRow = new HBox(8, titleLabel, spacer(), statusLabel);
        headerRow.setAlignment(Pos.CENTER_LEFT);
        VBox header = new VBox(2, headerRow, subtitleLabel);
        if (compact) {
            header.visibleProperty().bind(titleLabel.textProperty().isNotEmpty().or(subtitleLabel.textProperty().isNotEmpty()));
            header.managedProperty().bind(header.visibleProperty());
        }

        emptyLabel.getStyleClass().add("chat-empty");
        emptyLabel.setWrapText(true);

        messagesBox.setFillWidth(true);
        messagesBox.setSpacing(compact ? 8 : 10);
        messagesBox.getStyleClass().add("chat-messages");
        messagesBox.getChildren().add(emptyLabel);

        listScroll.setContent(messagesBox);
        listScroll.setFitToWidth(true);
        listScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        listScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        if (listPrefHeight > 0) {
            listScroll.setPrefViewportHeight(listPrefHeight);
            listScroll.setMinViewportHeight(Math.min(180, listPrefHeight));
        } else {
            listScroll.setMinViewportHeight(140);
        }
        listScroll.getStyleClass().add("chat-scroll");
        VBox.setVgrow(listScroll, Priority.ALWAYS);

        emojiTray.setHgap(compact ? 4 : 5);
        emojiTray.setVgap(compact ? 4 : 5);
        emojiTray.getStyleClass().add("emoji-tray");
        emojiTray.setAlignment(Pos.CENTER_LEFT);
        for (String emoji : EMOJIS) {
            Button btn = new Button(emoji);
            btn.getStyleClass().addAll("secondary", compact ? "emoji-button-compact" : "emoji-button");
            btn.setFocusTraversable(false);
            btn.setOnAction(e -> insertEmoji(emoji));
            emojiTray.getChildren().add(btn);
        }
        emojiTray.setVisible(false);
        emojiTray.setManaged(false);

        emojiToggle.getStyleClass().addAll("secondary", "chat-emoji-toggle");
        emojiToggle.setTooltip(new Tooltip("Wstaw emotkę"));
        emojiToggle.setOnAction(e -> {
            boolean open = emojiToggle.isSelected();
            emojiTray.setVisible(open);
            emojiTray.setManaged(open);
        });

        updatePromptText(null);
        input.getStyleClass().add("chat-input");
        input.setMinWidth(0);
        HBox.setHgrow(input, Priority.ALWAYS);
        input.setOnAction(e -> sendCurrent());

        sendBtn.setText(compact ? "➤" : "Wyślij");
        if (compact) {
            sendBtn.getStyleClass().add("chat-send-compact");
            sendBtn.setTooltip(new Tooltip("Wyślij wiadomość (Enter)"));
        }
        sendBtn.setOnAction(e -> sendCurrent());

        HBox composer = new HBox(compact ? 6 : 8, input, emojiToggle, sendBtn);
        composer.setAlignment(Pos.CENTER_LEFT);

        getChildren().addAll(header, listScroll, emojiTray, composer);
        syncOnline();
        reload();
    }

    private void applyIds(String prefix) {
        setId(prefix + "Panel");
        emojiToggle.setId(prefix + "Emoji");
        input.setId(prefix + "Input");
        sendBtn.setId(prefix + "Send");
    }

    UUID auctionId() {
        return auctionId;
    }

    void switchDirectTarget(Long newPeerId, String peerDisplayName, String heading, String subtitle) {
        switchScope(null, newPeerId, peerDisplayName, heading, subtitle, "globalChat", true);
    }

    void switchScope(UUID newAuctionId, Long newPeerId, String peerDisplayName,
                     String heading, String subtitle, String idPrefix, boolean focusInput) {
        boolean sameScope = Objects.equals(this.auctionId, newAuctionId) && Objects.equals(this.peerId, newPeerId);
        this.auctionId = newAuctionId;
        this.peerId = newPeerId;
        if (idPrefix != null) applyIds(idPrefix);
        titleLabel.setText(heading == null ? "" : heading);
        subtitleLabel.setText(subtitle == null ? "" : subtitle);
        updatePromptText(peerDisplayName);
        if (!sameScope) {
            seenIds.clear();
            messagesBox.getChildren().setAll(emptyLabel);
            statusLabel.setText("");
            reload();
        }
        if (focusInput) Platform.runLater(input::requestFocus);
    }

    void updateHeaderSubtitle(String subtitle) {
        if (subtitle != null && !subtitle.equals(subtitleLabel.getText())) {
            subtitleLabel.setText(subtitle);
        }
    }

    private void updatePromptText(String peerDisplayName) {
        if (auctionId != null) {
            input.setPromptText(compact ? "Napisz na czacie aukcji…" : "Napisz na czacie tej aukcji… (Enter, aby wysłać)");
        } else if (peerId != null && peerDisplayName != null && !peerDisplayName.isBlank()) {
            input.setPromptText("Wiadomość prywatna do " + peerDisplayName + "… (Enter, aby wysłać)");
        } else {
            input.setPromptText(compact ? "Napisz do wszystkich…" : "Napisz wiadomość do wszystkich użytkowników… (Enter, aby wysłać)");
        }
    }

    boolean matches(ChatMessage msg) {
        if (msg == null) return false;
        if (auctionId != null) {
            return Objects.equals(msg.auctionId(), auctionId) && msg.recipientId() == null;
        }
        if (msg.auctionId() != null) return false;
        if (peerId == null) {
            return msg.recipientId() == null;
        }
        User viewer = gateway.user();
        if (viewer == null || msg.recipientId() == null) return false;
        return (peerId.equals(msg.senderId()) && viewer.id().equals(msg.recipientId()))
            || (viewer.id().equals(msg.senderId()) && peerId.equals(msg.recipientId()));
    }

    void reload() {
        if (!gateway.online() || gateway.user() == null) return;
        int stamp = ++loadStamp;
        UUID targetAuction = auctionId;
        Long targetPeer = peerId;
        statusLabel.setText("Ładowanie…");
        gateway.submit(() -> gateway.loadChat(targetAuction, targetPeer, 80), (items, error) -> Platform.runLater(() -> {
            if (stamp != loadStamp || getScene() == null) return;
            if (error != null) {
                statusLabel.setText(friendlyError(error.getMessage(), "Nie pobrano historii czatu."));
                return;
            }
            statusLabel.setText(items.isEmpty() ? "" : items.size() + " wiad.");
            seenIds.clear();
            messagesBox.getChildren().clear();
            if (items.isEmpty()) {
                messagesBox.getChildren().add(emptyLabel);
            } else {
                for (ChatMessage msg : items) {
                    if (seenIds.add(msg.id())) messagesBox.getChildren().add(bubbleFor(msg));
                }
                scrollToBottom();
            }
        }));
    }

    void appendMessage(ChatMessage msg) {
        if (!matches(msg)) return;
        if (!seenIds.add(msg.id())) return;
        boolean nearBottom = listScroll.getVvalue() >= 0.88 || messagesBox.getChildren().size() <= 3;
        User viewer = gateway.user();
        boolean isOwn = viewer != null && viewer.id().equals(msg.senderId());
        messagesBox.getChildren().remove(emptyLabel);
        messagesBox.getChildren().add(bubbleFor(msg));
        while (messagesBox.getChildren().size() > 150) {
            messagesBox.getChildren().removeFirst();
        }
        statusLabel.setText(seenIds.size() + " wiad.");
        if (nearBottom || isOwn) scrollToBottom();
    }

    void syncOnline() {
        boolean disabled = sending || !gateway.online() || gateway.user() == null;
        if (sendBtn.isDisable() != disabled) sendBtn.setDisable(disabled);
    }

    private void insertEmoji(String emoji) {
        int pos = input.getCaretPosition();
        String current = input.getText() == null ? "" : input.getText();
        int safePos = Math.clamp(pos, 0, current.length());
        String next = current.substring(0, safePos) + emoji + current.substring(safePos);
        if (next.length() <= 500) {
            input.setText(next);
            input.positionCaret(safePos + emoji.length());
        }
        input.requestFocus();
    }

    private void sendCurrent() {
        if (sending || !gateway.online() || gateway.user() == null) return;
        String text = input.getText() == null ? "" : input.getText().strip();
        if (text.isEmpty()) return;
        if (text.length() > 500) {
            onMessage.accept("Wiadomość może mieć maksymalnie 500 znaków.", true);
            return;
        }
        sending = true;
        UUID targetAuction = auctionId;
        Long targetPeer = peerId;
        syncOnline();
        gateway.submit(() -> gateway.sendChat(targetAuction, targetPeer, text), (saved, error) -> Platform.runLater(() -> {
            sending = false;
            syncOnline();
            if (getScene() == null) return;
            if (error != null) {
                onMessage.accept(friendlyError(error.getMessage(), "Nie udało się wysłać wiadomości."), true);
                return;
            }
            input.clear();
            appendMessage(saved);
            input.requestFocus();
        }));
    }

    private static String friendlyError(String raw, String fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        if (raw.contains("Nieznane polecenie")) {
            return "Serwer działa w starszej wersji bez czatu — uruchom ponownie 1-Start-serwera.cmd.";
        }
        return raw;
    }

    private HBox bubbleFor(ChatMessage msg) {
        User viewer = gateway.user();
        boolean own = viewer != null && viewer.id().equals(msg.senderId());

        Label sender = new Label(own ? "Ty" : msg.senderName());
        sender.getStyleClass().add("chat-sender");
        Label time = new Label(formatTime(msg.createdAt()));
        time.getStyleClass().add("chat-time");

        HBox meta = new HBox(6, sender);
        if (msg.senderAdmin()) {
            Label badge = new Label("ADMIN");
            badge.getStyleClass().add("chat-admin-badge");
            badge.setMinWidth(Region.USE_PREF_SIZE);
            meta.getChildren().add(badge);
        }
        meta.getChildren().add(time);
        meta.setAlignment(Pos.CENTER_LEFT);

        Label body = new Label(msg.body());
        body.setWrapText(true);
        body.getStyleClass().add("chat-body");
        body.setMaxWidth(Double.MAX_VALUE);

        VBox bubble = new VBox(3, meta, body);
        bubble.getStyleClass().addAll("chat-bubble", own ? "chat-bubble-own" : "chat-bubble-other");
        double ratio = compact ? 0.80 : 0.74;
        double minW = compact ? 150.0 : 180.0;
        double maxW = compact ? 245.0 : 520.0;
        bubble.maxWidthProperty().bind(Bindings.createDoubleBinding(
            () -> Math.clamp(listScroll.getWidth() * ratio, minW, maxW),
            listScroll.widthProperty()
        ));

        HBox row = new HBox(compact ? 6 : 8);
        row.setFillHeight(false);
        if (own) {
            row.setAlignment(Pos.TOP_RIGHT);
            row.getChildren().addAll(spacer(), bubble);
        } else {
            row.setAlignment(Pos.TOP_LEFT);
            row.getChildren().addAll(Visuals.avatar(msg.senderId(), compact ? 22 : 26), bubble, spacer());
        }
        return row;
    }

    private void scrollToBottom() {
        Platform.runLater(() -> {
            messagesBox.applyCss();
            messagesBox.layout();
            listScroll.setVvalue(1.0);
        });
    }

    private static Region spacer() {
        Region r = new Region();
        HBox.setHgrow(r, Priority.ALWAYS);
        return r;
    }

    private static String formatTime(Instant instant) {
        return instant == null ? "" : TIME_FMT.format(instant);
    }
}
