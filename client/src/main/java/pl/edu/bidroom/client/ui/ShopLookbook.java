package pl.edu.bidroom.client.ui;

import javafx.animation.FadeTransition;
import javafx.animation.Interpolator;
import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.Timeline;
import javafx.beans.binding.Bindings;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.beans.value.ObservableDoubleValue;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Rectangle;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

final class ShopLookbook extends HBox {
    private record Slide(Image image, String heading, String copy, String description) { }

    private static final PseudoClass COMPACT = PseudoClass.getPseudoClass("compact");
    private static final PseudoClass ACTIVE_DOT = PseudoClass.getPseudoClass("active");
    private static final List<Slide> SLIDES = List.of(
        slide("lookbook-093.jpg", "Kolekcja PK",
            "Bluzy, czapki, kubki i akcesoria w aukcjach demonstracyjnych Sklepu PK.",
            "Torba, czapka, kubek i bluza z kolekcji Politechniki Krakowskiej"),
        slide("lookbook-028.jpg", "Licytacje na żywo",
            "Każda oferta poniżej 60 sekund uruchamia dogrywkę i wydłuża czas do +30 s.",
            "Granatowa czapka i szara bluza Politechniki Krakowskiej"),
        slide("pk-pattern.png", "Politechnika Krakowska",
            "Projekt studencki Java 21 · wielowątkowe automaty aukcji, TCP/TLS i PostgreSQL.",
            "Kolorowy wzór techniczny Politechniki Krakowskiej"),
        slide("pk-layout-reference.png", "Wystaw własny przedmiot",
            "Dodaj zdjęcie, określ cenę wywoławczą i śledź wykres ofert w czasie rzeczywistym.",
            "Granatowa kompozycja wizualna Politechniki Krakowskiej")
    );

    private final StackPane picture = new StackPane();
    private final Pane panCanvas = new Pane();
    private final ImageView backView = new ImageView();
    private final ImageView frontView = new ImageView();
    private final DoubleProperty panRatio = new SimpleDoubleProperty(0.0);
    private final Label title = new Label();
    private final Label description = new Label();
    private final Label position = new Label();
    private final List<Button> dots = new ArrayList<>();
    private final Button pause = control("||", "Wstrzymaj ruch i zmianę zdjęć");
    private Timeline panTimeline;
    private FadeTransition activeFade;
    private int index;
    private boolean playing = true;
    private boolean hovered;
    private double backRatio;

    ShopLookbook(ObservableDoubleValue viewportHeight, BiConsumer<Image, String> onZoom) {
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

        configurePanImage(backView);
        configurePanImage(frontView);
        backView.setVisible(false);

        panCanvas.setMinSize(0, 0);
        panCanvas.setPrefSize(0, 0);
        panCanvas.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        panCanvas.getChildren().addAll(backView, frontView);

        picture.getStyleClass().add("shop-pan-viewport");
        picture.setMinSize(160, 118);
        picture.setPrefWidth(560);
        var heroHeight = Bindings.createDoubleBinding(
            () -> Math.clamp(viewportHeight.get() * 0.27, 124, 206), viewportHeight);
        picture.prefHeightProperty().bind(heroHeight);
        picture.maxHeightProperty().bind(heroHeight);
        picture.setMaxWidth(Double.MAX_VALUE);
        picture.getChildren().add(panCanvas);

        Rectangle clip = new Rectangle();
        clip.widthProperty().bind(picture.widthProperty());
        clip.heightProperty().bind(picture.heightProperty());
        clip.setArcWidth(24);
        clip.setArcHeight(24);
        picture.setClip(clip);
        HBox.setHgrow(picture, Priority.ALWAYS);

        panRatio.addListener((obs, oldVal, newVal) -> syncViewPosition(frontView, newVal.doubleValue()));
        picture.widthProperty().addListener((obs, oldVal, newVal) -> syncBothViews());
        picture.heightProperty().addListener((obs, oldVal, newVal) -> syncBothViews());

        if (onZoom != null) {
            picture.setCursor(Cursor.HAND);
            Tooltip.install(picture, new Tooltip("Kliknij, aby powiększyć pełne zdjęcie"));
            picture.setOnMouseClicked(event -> {
                Slide current = SLIDES.get(index);
                onZoom.accept(current.image(), current.heading());
            });
        }

        getChildren().addAll(copy, picture);
        widthProperty().addListener((observable, oldWidth, current) ->
            pseudoClassStateChanged(COMPACT, current.doubleValue() < 760));

        setOnMouseEntered(event -> hovered = true);
        setOnMouseExited(event -> hovered = false);

        pause.setOnAction(event -> setPlaying(!playing));
        previous.setOnAction(event -> step(-1));
        next.setOnAction(event -> step(1));
        move(0, false);
    }

    private static void configurePanImage(ImageView view) {
        view.setManaged(false);
        view.setPreserveRatio(true);
        view.setSmooth(true);
        view.setLayoutX(0);
        view.setLayoutY(0);
    }

    private void syncBothViews() {
        syncViewPosition(frontView, panRatio.get());
        if (backView.isVisible()) syncViewPosition(backView, backRatio);
    }

    private void syncViewPosition(ImageView view, double ratio) {
        Image img = view.getImage();
        double boxW = picture.getWidth();
        double boxH = picture.getHeight();
        if (img == null || img.getWidth() <= 0 || img.getHeight() <= 0 || boxW <= 0 || boxH <= 0) return;
        double scale = Math.max(boxW / img.getWidth(), boxH / img.getHeight());
        double renderW = img.getWidth() * scale;
        double renderH = img.getHeight() * scale;
        view.setFitWidth(renderW);
        view.setFitHeight(renderH);
        double overflowX = Math.max(0, renderW - boxW);
        double overflowY = Math.max(0, renderH - boxH);
        double clamped = Math.clamp(ratio, 0.0, 1.0);
        view.setTranslateX(-overflowX * clamped);
        view.setTranslateY(-overflowY * clamped);
    }

    private void startPan(double fromRatio, double toRatio) {
        if (panTimeline != null) {
            panTimeline.stop();
            panTimeline = null;
        }
        panRatio.set(fromRatio);
        syncViewPosition(frontView, fromRatio);
        panTimeline = new Timeline(
            new KeyFrame(Duration.ZERO, new KeyValue(panRatio, fromRatio)),
            new KeyFrame(Duration.millis(600), new KeyValue(panRatio, fromRatio)),
            new KeyFrame(Duration.seconds(8.6), new KeyValue(panRatio, toRatio, Interpolator.EASE_BOTH)),
            new KeyFrame(Duration.seconds(9.6), new KeyValue(panRatio, toRatio))
        );
        panTimeline.setOnFinished(event -> {
            if (!playing) return;
            if (hovered) {
                startPan(toRatio, toRatio > 0.5 ? 0.0 : 1.0);
            } else {
                move(1, true);
            }
        });
        if (playing) panTimeline.play();
    }

    private static Slide slide(String image, String heading, String copy, String description) {
        return new Slide(
            new Image(ShopLookbook.class.getResource("/ui/assets/pk-shop/" + image).toExternalForm()),
            heading, copy, description);
    }

    private static Button control(String text, String label) {
        Button button = new Button(text);
        button.setAccessibleText(label);
        button.setTooltip(new Tooltip(label));
        button.getStyleClass().add("shop-control");
        return button;
    }

    private void jumpTo(int target) {
        if (target == index) return;
        index = target;
        applySlide(true);
    }

    private void step(int direction) {
        move(direction, true);
    }

    private void move(int direction, boolean animate) {
        index = Math.floorMod(index + direction, SLIDES.size());
        applySlide(animate);
    }

    private void applySlide(boolean animate) {
        Slide slide = SLIDES.get(index);
        if (activeFade != null) {
            activeFade.stop();
            activeFade = null;
        }
        Image previousImage = frontView.getImage();
        double previousRatio = panRatio.get();
        if (animate && previousImage != null && previousImage != slide.image()) {
            backRatio = previousRatio;
            backView.setImage(previousImage);
            syncViewPosition(backView, backRatio);
            backView.setVisible(true);

            frontView.setImage(slide.image());
            startPan(0.0, 1.0);
            frontView.setOpacity(0.25);
            activeFade = new FadeTransition(Duration.millis(240), frontView);
            activeFade.setFromValue(0.25);
            activeFade.setToValue(1.0);
            activeFade.setOnFinished(e -> {
                backView.setImage(null);
                backView.setVisible(false);
            });
            activeFade.play();
        } else {
            backView.setImage(null);
            backView.setVisible(false);
            frontView.setImage(slide.image());
            frontView.setOpacity(1.0);
            startPan(0.0, 1.0);
        }
        picture.setAccessibleText(slide.description());
        title.setText(slide.heading());
        description.setText(slide.copy());
        position.setText((index + 1) + " / " + SLIDES.size());
        for (int i = 0; i < dots.size(); i++) {
            dots.get(i).pseudoClassStateChanged(ACTIVE_DOT, i == index);
        }
    }

    private void setPlaying(boolean value) {
        playing = value;
        String label = value ? "Wstrzymaj ruch i zmianę zdjęć" : "Wznów ruch i zmianę zdjęć";
        pause.setText(value ? "||" : "▶");
        pause.setAccessibleText(label);
        pause.getTooltip().setText(label);
        if (panTimeline != null) {
            if (value) panTimeline.play();
            else panTimeline.pause();
        }
    }

    void stop() {
        if (panTimeline != null) panTimeline.stop();
        if (activeFade != null) activeFade.stop();
        picture.prefHeightProperty().unbind();
        picture.maxHeightProperty().unbind();
    }
}
