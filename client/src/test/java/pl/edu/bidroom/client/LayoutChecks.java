package pl.edu.bidroom.client;

import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.layout.Region;
import java.util.List;

final class LayoutChecks {
    private LayoutChecks() { }
    static void verify(Scene scene) {
        scene.getRoot().applyCss();scene.getRoot().layout();
        if(scene.lookup("#loginColumns")!=null) {
            require(scene.lookup(".brand-artwork-image")==null,"Wklejona grafika pojawiła się na ekranie logowania");
            require(scene.lookup("#projectCredits").isVisible(),"Brak danych projektu na ekranie logowania");
        }
        ScrollPane content=(ScrollPane)scene.lookup("#scroll");
        require(((Region)content.getContent()).getWidth()<=content.getViewportBounds().getWidth()+1,"Zawartość szersza niż widoczny obszar");
        List<Node> nav=scene.getRoot().lookupAll(".nav").stream().filter(Node::isManaged).toList();
        if(scene.lookup("#sidebarPane").isManaged()&&!nav.isEmpty()) {
            double width=nav.getFirst().getLayoutBounds().getWidth();
            for(Node node:nav)require(Math.abs(node.getLayoutBounds().getWidth()-width)<1,"Różne szerokości przycisków menu");
        }
        Node retry=scene.lookup("#retryButton"),status=scene.lookup("#connectionLabel");
        var buttonBounds=retry.localToScene(retry.getBoundsInLocal());var statusBounds=status.localToScene(status.getBoundsInLocal());
        require(Math.abs(buttonBounds.getCenterY()-statusBounds.getCenterY())<1,"Komunikat połączenia i Ponów nie są wyrównane");
        Node user=scene.lookup("#userName"),logout=scene.lookup("#logoutButton");
        if (user.isVisible()) {
            double center=user.localToScene(user.getBoundsInLocal()).getCenterY();
            require(Math.abs(buttonBounds.getCenterY()-center)<1,"Nazwa konta nie jest wyrównana z przyciskami");
            require(logout.localToScene(logout.getBoundsInLocal()).getMaxX()<=scene.getWidth(),"Wylogowanie wychodzi poza okno");
        }
    }
    private static void require(boolean condition,String message){if(!condition)throw new AssertionError(message);}
}
