package pl.edu.bidroom.client.ui;

import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import pl.edu.bidroom.client.ClientGateway;
import pl.edu.bidroom.common.Models.Auction;
import pl.edu.bidroom.common.Models.ChatMessage;

import java.util.UUID;
import java.util.function.BiConsumer;

/** Docked live chat sidebar mounted on the right edge of the main application window. */
final class RightChatDock extends VBox {
    private static final PseudoClass CURRENT = PseudoClass.getPseudoClass("current");

    private final Button auctionTab = new Button();
    private final Button globalTab = new Button("Ogólny");
    private final Button privateBtn = new Button("Osoby ↗");
    private final Label dockHeading = new Label("Czat na żywo");
    private final HBox modeRow;
    private final ChatPanel chatPanel;

    private Auction contextAuction;
    private boolean showingAuction;

    RightChatDock(ClientGateway gateway, BiConsumer<String, Boolean> onMessage,
                  Runnable onOpenDirectChat, Runnable onCloseDock) {
        setId("rightChatDock");
        setSpacing(10);
        setMinWidth(0);
        getStyleClass().add("right-chat-dock");

        dockHeading.getStyleClass().add("right-chat-heading");

        privateBtn.setId("rightChatOpenUsers");
        privateBtn.getStyleClass().addAll("secondary", "right-chat-action");
        privateBtn.setTooltip(new Tooltip("Wybierz konkretnego użytkownika do rozmowy prywatnej"));
        privateBtn.setOnAction(e -> onOpenDirectChat.run());

        Button closeBtn = new Button("×");
        closeBtn.setId("rightChatClose");
        closeBtn.getStyleClass().addAll("secondary", "right-chat-close");
        closeBtn.setTooltip(new Tooltip("Ukryj boczny czat"));
        closeBtn.setOnAction(e -> onCloseDock.run());

        HBox topRow = new HBox(6, dockHeading, spacer(), privateBtn, closeBtn);
        topRow.setAlignment(Pos.CENTER_LEFT);

        auctionTab.setId("rightChatAuctionTab");
        auctionTab.getStyleClass().addAll("secondary", "right-chat-tab");
        auctionTab.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(auctionTab, Priority.ALWAYS);
        auctionTab.setOnAction(e -> {
            if (contextAuction != null) activateAuctionChat(contextAuction);
        });

        globalTab.setId("rightChatGlobalTab");
        globalTab.getStyleClass().addAll("secondary", "right-chat-tab");
        globalTab.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(globalTab, Priority.ALWAYS);
        globalTab.setOnAction(e -> activateGlobalChat());

        modeRow = new HBox(6, auctionTab, globalTab);
        modeRow.setAlignment(Pos.CENTER_LEFT);
        setVisibleAndManaged(modeRow, false);

        chatPanel = new ChatPanel(
            gateway, null, null,
            "", "Czat ogólny wszystkich użytkowników 😊",
            0, true, "dockChat", onMessage
        );
        VBox.setVgrow(chatPanel, Priority.ALWAYS);

        getChildren().addAll(topRow, modeRow, chatPanel);
        syncModeStyles();
    }

    void setAuctionContext(Auction auction) {
        boolean hadSame = contextAuction != null && auction != null
            && contextAuction.auctionId().equals(auction.auctionId());
        this.contextAuction = auction;
        if (auction != null) {
            auctionTab.setText("Aukcja #" + auction.auctionNumber());
            setVisibleAndManaged(modeRow, true);
            if (!hadSame || !showingAuction) {
                activateAuctionChat(auction);
            }
        } else {
            setVisibleAndManaged(modeRow, false);
            if (showingAuction || chatPanel.auctionId() != null) {
                activateGlobalChat();
            }
        }
    }

    void activateAuctionChat(Auction auction) {
        if (auction == null) {
            activateGlobalChat();
            return;
        }
        this.contextAuction = auction;
        this.showingAuction = true;
        dockHeading.setText("Czat aukcji #" + auction.auctionNumber());
        chatPanel.switchScope(
            auction.auctionId(), null, null,
            "", "Rozmawiaj na żywo podczas licytacji",
            "auctionChat", false
        );
        syncModeStyles();
    }

    void activateGlobalChat() {
        this.showingAuction = false;
        dockHeading.setText("Czat na żywo");
        chatPanel.switchScope(
            null, null, null,
            "", "Czat ogólny użytkowników · kliknij „Osoby ↗” dla PW",
            "dockChat", false
        );
        syncModeStyles();
    }

    boolean isShowingGlobal() {
        return !showingAuction && chatPanel.auctionId() == null;
    }

    UUID activeAuctionId() {
        return showingAuction ? chatPanel.auctionId() : null;
    }

    boolean handleIncoming(ChatMessage msg) {
        if (msg == null || msg.recipientId() != null) return false;
        if (chatPanel.matches(msg)) {
            chatPanel.appendMessage(msg);
            return true;
        }
        return false;
    }

    void syncUnreadDirectCount(int directUnread) {
        String text = directUnread > 0
            ? "Osoby (" + (directUnread > 99 ? "99+" : directUnread) + ") ↗"
            : "Osoby ↗";
        if (!text.equals(privateBtn.getText())) privateBtn.setText(text);
    }

    void reload() {
        chatPanel.reload();
    }

    void syncOnline() {
        chatPanel.syncOnline();
    }

    private void syncModeStyles() {
        auctionTab.pseudoClassStateChanged(CURRENT, showingAuction);
        globalTab.pseudoClassStateChanged(CURRENT, !showingAuction);
    }

    private static void setVisibleAndManaged(Region node, boolean visible) {
        node.setVisible(visible);
        node.setManaged(visible);
    }

    private static Region spacer() {
        Region r = new Region();
        HBox.setHgrow(r, Priority.ALWAYS);
        return r;
    }
}
