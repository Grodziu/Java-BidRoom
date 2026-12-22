package pl.edu.bidroom.client.ui;

import javafx.animation.FadeTransition;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.AccessibleRole;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import pl.edu.bidroom.client.ClientGateway;
import pl.edu.bidroom.common.Models.User;
import pl.edu.bidroom.common.Models.WinNotice;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

final class WinNotifications {
    private final StackPane host;
    private final ClientGateway gateway;
    private final Consumer<UUID> openAuction;
    private final Consumer<UUID> onWinShown;
    private Long account;
    private VBox popup;
    private boolean loading;
    private long nextCheck;

    WinNotifications(StackPane host,ClientGateway gateway,Consumer<UUID> openAuction,Consumer<UUID> onWinShown) {
        this.host = host;
        this.gateway = gateway;
        this.openAuction = openAuction;
        this.onWinShown = onWinShown == null ? id -> {} : onWinShown;
    }

    void tick(User user) {
        Long current = user==null ? null : user.id();
        if (!Objects.equals(account,current)) {
            close();
            account = current;
            nextCheck = 0;
        }
        if (account==null||popup!=null||loading||!gateway.online()||!gateway.winNoticesSupported()) return;
        long now = System.nanoTime();
        if (!gateway.pollWinDirty()&&now<nextCheck) return;

        Long expected = account;
        nextCheck = now + TimeUnit.SECONDS.toNanos(15);
        loading = true;
        gateway.submit(() -> gateway.unreadWin(expected),(notice,error) -> Platform.runLater(() -> {
            loading = false;
            if (error==null&&notice!=null&&isCurrent(expected)) show(notice,expected);
        }));
    }

    private void show(WinNotice notice,Long expected) {
        onWinShown.accept(notice.auctionId());
        Label title = new Label("Wygrana aukcja!");
        title.getStyleClass().add("win-title");
        Label result = new Label(notice.title()+"\nAukcja #"+notice.auctionNumber()+" · "+MainController.points(notice.amount()));
        result.setWrapText(true);
        result.getStyleClass().add("subtitle");
        Label feedback = new Label();
        feedback.setWrapText(true);
        feedback.getStyleClass().add("error");
        feedback.visibleProperty().bind(feedback.textProperty().isNotEmpty());
        feedback.managedProperty().bind(feedback.visibleProperty());

        Button open = new Button("Zobacz wynik");
        open.setId("openWonAuction");
        Button dismiss = new Button("Zamknij");
        dismiss.setId("dismissWinNotice");
        dismiss.getStyleClass().add("secondary");
        HBox actions = new HBox(8,open,dismiss);
        popup = new VBox(10,title,result,feedback,actions);
        popup.setId("winNotice");
        popup.getStyleClass().add("win-notice");
        popup.setMaxSize(380,StackPane.USE_PREF_SIZE);
        popup.setAccessibleRole(AccessibleRole.PARENT);
        popup.setAccessibleText(title.getText()+" "+result.getText());
        StackPane.setAlignment(popup,Pos.BOTTOM_RIGHT);
        StackPane.setMargin(popup,new Insets(16,23,20,16));
        popup.setOpacity(0.0);
        host.getChildren().add(popup);
        FadeTransition fadeIn = new FadeTransition(Duration.millis(160), popup);
        fadeIn.setFromValue(0.0);
        fadeIn.setToValue(1.0);
        fadeIn.play();

        Consumer<Boolean> acknowledge = navigate -> {
            open.setDisable(true);
            dismiss.setDisable(true);
            feedback.setText("");
            gateway.submit(() -> gateway.acknowledgeWin(expected,notice.auctionId()),
                (saved,error) -> Platform.runLater(() -> {
                    if (!isCurrent(expected)) return;
                    if (error!=null||!Boolean.TRUE.equals(saved)) {
                        feedback.setText("Poczekaj na połączenie i spróbuj ponownie.");
                        open.setDisable(false);
                        dismiss.setDisable(false);
                        return;
                    }
                    close();
                    if (navigate) openAuction.accept(notice.auctionId());
                }));
        };
        open.setOnAction(event -> acknowledge.accept(true));
        dismiss.setOnAction(event -> acknowledge.accept(false));
    }

    private boolean isCurrent(Long expected) {
        User user = gateway.user();
        return Objects.equals(account,expected)&&user!=null&&expected.equals(user.id());
    }

    void close() {
        if (popup!=null) {
            host.getChildren().remove(popup);
            popup = null;
        }
    }
}
