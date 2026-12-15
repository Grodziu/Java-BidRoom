package pl.edu.bidroom.client.ui;

import javafx.animation.FadeTransition;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.beans.binding.Bindings;
import javafx.beans.value.ObservableDoubleValue;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.geometry.Side;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.layout.Background;
import javafx.scene.layout.BackgroundImage;
import javafx.scene.layout.BackgroundPosition;
import javafx.scene.layout.BackgroundRepeat;
import javafx.scene.layout.BackgroundSize;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Rectangle;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.List;

final class ShopLookbook extends HBox {
    private record Slide(Image image, String heading, String copy, String description, double hPos, double vPos) { }
    private static final BackgroundSize COVER = new BackgroundSize(
        BackgroundSize.AUTO, BackgroundSize.AUTO, false, false, false, true);
    private static final PseudoClass COMPACT = PseudoClass.getPseudoClass("compact");
    private static final PseudoClass ACTIVE_DOT = PseudoClass.getPseudoClass("active");
    private static final List<Slide> SLIDES = List.of(
        slide("lookbook-093.jpg", "Kolekcja PK",
            "Bluzy, czapki, kubki i akcesoria w aukcjach demonstracyjnych Sklepu PK.",
            "Torba, czapka, kubek i bluza z kolekcji Politechniki Krakowskiej", 0.50, 0.30),
        slide("lookbook-028.jpg", "Licytacje na żywo",
            "Każda oferta poniżej 60 sekund uruchamia dogrywkę i wydłuża czas do +30 s.",
            "Granatowa czapka i szara bluza Politechniki Krakowskiej", 0.50, 0.24),
        slide("pk-pattern.png", "Politechnika Krakowska",
            "Projekt studencki Java 21 · wielowątkowe automaty aukcji, TCP/TLS i PostgreSQL.",
            "Kolorowy wzór techniczny Politechniki Krakowskiej", 0.50, 0.48),
        slide("pk-layout-reference.png", "Wystaw własny przedmiot",
            "Dodaj zdjęcie, określ cenę wywoławczą i śledź wykres ofert w czasie rzeczywistym.",
            "Granatowa kompozycja wizualna Politechniki Krakowskiej", 0.68, 0.50)
    );

    private final Region picture = new Region();
    private final Label title = new Label();
    private final Label description = new Label();
    private final Label position = new Label();
    private final List<Button> dots = new ArrayList<>();
    private final Timeline rotation = new Timeline(new KeyFrame(Duration.seconds(7), event -> move(1, true)));
    private final Button pause = control("||", "Wstrzymaj zmianę zdjęć");
    private int index;
    private boolean playing = true;

    ShopLookbook(ObservableDoubleValue viewportHeight) {
        setId("shopLookbook");
        getStyleClass().add("shop-hero");
        setMinWidth(0);
        setAlignment(Pos.CENTER_LEFT);
        title.getStyleClass().add("shop-title");
        title.setWrapText(true);
        description.getStyleClass().add("shop-copy");
        description.setWrapText(true);
        Button previous = control("‹", "Poprzednie zdjęcie");
        Button next = control("›", "Następne zdjęcie");
        next.setId("lookbookNext");
        pause.setId("lookbookPause");
        position.setId("lookbookPosition");
        position.getStyleClass().add("shop-position");

        HBox dotBox = new HBox(5);
        dotBox.setAlignment(Pos.CENTER_LEFT);
        for (int i = 0; i < SLIDES.size(); i++) {
            int target = i;
            Button dot = new Button();
            dot.getStyleClass().add("shop-dot");
            dot.setAccessibleText("Slajd " + (i + 1));
            dot.setOnAction(event -> jumpTo(target));
            dots.add(dot);
            dotBox.getChildren().add(dot);
        }

        HBox controls = new HBox(6, previous, next, pause, dotBox, position);
        controls.setAlignment(Pos.CENTER_LEFT);
        VBox copy = new VBox(8, title, description, controls);
        copy.getStyleClass().add("shop-copy-box");
        copy.setAlignment(Pos.CENTER_LEFT);
        copy.setMinWidth(220);
        copy.setPrefWidth(340);
        copy.setMaxWidth(420);

        picture.setMinSize(120, 110);
        picture.setPrefWidth(540);
        picture.prefHeightProperty().bind(Bindings.createDoubleBinding(
            () -> Math.clamp(viewportHeight.get() * 0.26, 112, 184), viewportHeight));
        picture.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        Rectangle clip = new Rectangle();
        clip.widthProperty().bind(picture.widthProperty());
        clip.heightProperty().bind(picture.heightProperty());
        clip.setArcWidth(24);
        clip.setArcHeight(24);
        picture.setClip(clip);
        HBox.setHgrow(picture, Priority.ALWAYS);
        getChildren().addAll(copy, picture);
        widthProperty().addListener((observable, oldWidth, current) ->
            pseudoClassStateChanged(COMPACT, current.doubleValue() < 760));

        rotation.setCycleCount(Timeline.INDEFINITE);
        pause.setOnAction(event -> setPlaying(!playing));
        previous.setOnAction(event -> step(-1));
        next.setOnAction(event -> step(1));
        move(0, false);
        rotation.play();
    }

    private static Slide slide(String image, String heading, String copy, String description, double hPos, double vPos) {
        return new Slide(
            new Image(ShopLookbook.class.getResource("/ui/assets/pk-shop/" + image).toExternalForm()),
            heading, copy, description, hPos, vPos);
    }

    private static Button control(String text, String label) {
        Button button = new Button(text);
        button.setAccessibleText(label);
        button.setTooltip(new javafx.scene.control.Tooltip(label));
        button.getStyleClass().add("shop-control");
        return button;
    }

    private void jumpTo(int target) {
        if (target == index) return;
        index = target;
        applySlide(true);
        if (playing) rotation.playFromStart();
    }

    private void step(int direction) {
        move(direction, true);
        if (playing) rotation.playFromStart();
    }

    private void move(int direction, boolean animate) {
        index = Math.floorMod(index + direction, SLIDES.size());
        applySlide(animate);
    }

    private void applySlide(boolean animate) {
        Slide slide = SLIDES.get(index);
        BackgroundPosition pos = new BackgroundPosition(
            Side.LEFT, slide.hPos(), true, Side.TOP, slide.vPos(), true);
        picture.setBackground(new Background(new BackgroundImage(
            slide.image(), BackgroundRepeat.NO_REPEAT, BackgroundRepeat.NO_REPEAT, pos, COVER)));
        picture.setAccessibleText(slide.description());
        title.setText(slide.heading());
        description.setText(slide.copy());
        position.setText((index + 1) + " / " + SLIDES.size());
        for (int i = 0; i < dots.size(); i++) {
            dots.get(i).pseudoClassStateChanged(ACTIVE_DOT, i == index);
        }
        if (animate) {
            FadeTransition fade = new FadeTransition(Duration.millis(220), picture);
            fade.setFromValue(0.68);
            fade.setToValue(1.0);
            fade.play();
        }
    }

    private void setPlaying(boolean value) {
        playing = value;
        String label = value ? "Wstrzymaj zmianę zdjęć" : "Wznów zmianę zdjęć";
        pause.setText(value ? "||" : "▶");
        pause.setAccessibleText(label);
        pause.getTooltip().setText(label);
        if (value) rotation.playFromStart();
        else rotation.pause();
    }

    void stop() {
        rotation.stop();
        picture.prefHeightProperty().unbind();
    }
}
