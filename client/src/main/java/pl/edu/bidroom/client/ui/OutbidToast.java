package pl.edu.bidroom.client.ui;

import com.fasterxml.jackson.databind.JsonNode;
import javafx.animation.FadeTransition;
import javafx.animation.PauseTransition;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import java.util.UUID;
import java.util.function.Consumer;

final class OutbidToast {
    private final StackPane host;
    private final Consumer<UUID> openAuction;
    private VBox popup;
    private PauseTransition autoHide;

    OutbidToast(StackPane host, Consumer<UUID> openAuction) {
        this.host = host;
        this.openAuction = openAuction;
    }

    void show(JsonNode payload) {
        UUID auctionId = UUID.fromString(payload.path("auctionId").asText());
        long number = payload.path("auctionNumber").asLong();
        String auctionTitle = payload.path("title").asText();
        long amount = payload.path("amount").asLong();
        String leaderName = payload.path("leaderName").asText("");
        String by = leaderName.isBlank() ? "" : " (" + leaderName + ")";
        showCard("outbidToast", "outbid-notice", "outbid-title",
            "Przebito Twoją ofertę!",
            auctionTitle + "\nAukcja #" + number + " · Nowa cena: " + MainController.points(amount) + by,
            "Podbij teraz", auctionId);
    }

    void showOwnerEnded(JsonNode payload) {
        UUID auctionId = UUID.fromString(payload.path("auctionId").asText());
        long number = payload.path("auctionNumber").asLong();
        String auctionTitle = payload.path("title").asText();
        long bids = payload.path("bidCount").asLong();
        String summary = bids == 0
            ? auctionTitle + "\nAukcja #" + number + " · Zakończona bez ofert."
            : auctionTitle + "\nAukcja #" + number + " · Zwycięzca: " + payload.path("winnerName").asText()
              + " (" + MainController.points(payload.path("finalPrice").asLong()) + ")";
        showCard("ownerEndedToast", "owner-ended-notice", "owner-ended-title",
            "Twoja aukcja zakończona!", summary, "Zobacz podsumowanie", auctionId);
    }

    private void showCard(String id, String boxStyle, String titleStyle, String heading,
                          String body, String actionLabel, UUID auctionId) {
        close();
        Label title = new Label(heading);
        title.getStyleClass().add(titleStyle);
        Label details = new Label(body);
        details.setWrapText(true);
        details.getStyleClass().add("subtitle");

        Button jump = new Button(actionLabel);
        jump.setId("openToastAuction");
        Button dismiss = new Button("Zamknij");
        dismiss.getStyleClass().add("secondary");

        jump.setOnAction(e -> {
            close();
            openAuction.accept(auctionId);
        });
        dismiss.setOnAction(e -> close());

        popup = new VBox(10, title, details, new HBox(8, jump, dismiss));
        popup.setId(id);
        popup.getStyleClass().add(boxStyle);
        popup.setMaxSize(390, StackPane.USE_PREF_SIZE);
        StackPane.setAlignment(popup, Pos.TOP_RIGHT);
        StackPane.setMargin(popup, new Insets(74, 23, 16, 16));
        popup.setOpacity(0.0);
        host.getChildren().add(popup);
        FadeTransition fadeIn = new FadeTransition(Duration.millis(160), popup);
        fadeIn.setFromValue(0.0);
        fadeIn.setToValue(1.0);
        fadeIn.play();

        autoHide = new PauseTransition(Duration.seconds(12));
        autoHide.setOnFinished(e -> close());
        autoHide.play();
    }

    void close() {
        if (autoHide != null) {
            autoHide.stop();
            autoHide = null;
        }
        if (popup != null) {
            host.getChildren().remove(popup);
            popup = null;
        }
    }
}
