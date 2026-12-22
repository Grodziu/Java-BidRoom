package pl.edu.bidroom.client.ui;

import javafx.animation.FadeTransition;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.geometry.Insets;
import javafx.geometry.Rectangle2D;
import javafx.scene.Cursor;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.image.PixelReader;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.Rectangle;
import javafx.util.Duration;
import pl.edu.bidroom.client.ClientGateway;
import pl.edu.bidroom.common.Models.Auction;
import pl.edu.bidroom.common.PhotoTransfer;

import java.io.ByteArrayInputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

final class PhotoViews implements AutoCloseable {
    private static final int CACHE_LIMIT = 48;

    private record DecodedPhoto(Image image, Rectangle2D contentViewport) { }

    private final ClientGateway gateway;
    private final ExecutorService executor = new ThreadPoolExecutor(
        2, 2, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(32));
    private final Map<String, byte[]> rawCache = Collections.synchronizedMap(
        new LinkedHashMap<>(CACHE_LIMIT, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<String, byte[]> entry) {
                return size() > CACHE_LIMIT;
            }
        });
    private final Map<String, DecodedPhoto> decodedCache = Collections.synchronizedMap(
        new LinkedHashMap<>(CACHE_LIMIT, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<String, DecodedPhoto> entry) {
                return size() > CACHE_LIMIT;
            }
        });

    PhotoViews(ClientGateway gateway) {
        this.gateway = gateway;
    }

    StackPane create(Auction auction, double width, double height) {
        return create(auction, width, height, null);
    }

    StackPane create(Auction auction, double width, double height, Consumer<Image> onZoom) {
        StackPane pane = Visuals.placeholder(auction.category(), width, height);
        if (auction.photoVersion() == 0) return pane;

        pane.setStyle("");
        pane.getStyleClass().add("photo-panel");
        double pad = Math.min(8, Math.max(4, Math.floor(Math.min(width, height) * 0.04)));
        pane.setPadding(new Insets(pad));

        Rectangle clip = new Rectangle();
        clip.widthProperty().bind(pane.widthProperty());
        clip.heightProperty().bind(pane.heightProperty());
        clip.setArcWidth(18);
        clip.setArcHeight(18);
        pane.setClip(clip);

        String rawKey = auction.auctionId() + ":" + auction.photoVersion();
        int decodeW = (int) Math.round(Math.max(width, 380) * 2);
        int decodeH = (int) Math.round(Math.max(height, 300) * 2);
        String decodedKey = rawKey + ":" + decodeW + "x" + decodeH;

        DecodedPhoto cached = decodedCache.get(decodedKey);
        byte[] cachedBytes = rawCache.get(rawKey);
        if (cached != null) {
            attachImage(pane, auction, cached, cachedBytes, width, height, pad, onZoom, false);
            return pane;
        }

        Label loadingLabel = new Label(height < 70 ? "…" : "Ładowanie zdjęcia…");
        loadingLabel.getStyleClass().add("photo-loading");
        pane.getChildren().setAll(loadingLabel);

        try {
            executor.submit((Callable<Void>) () -> {
                try {
                    byte[] bytes = rawCache.get(rawKey);
                    if (bytes == null) {
                        bytes = PhotoTransfer.download(gateway::request, auction);
                        if (bytes != null) rawCache.put(rawKey, bytes);
                    }
                    if (bytes != null) {
                        byte[] fullBytes = bytes;
                        DecodedPhoto ready = decodedCache.get(decodedKey);
                        if (ready == null) {
                            Image image = new Image(new ByteArrayInputStream(fullBytes), decodeW, decodeH, true, true);
                            Rectangle2D viewport = detectStudioTrim(image);
                            ready = new DecodedPhoto(image, viewport);
                            decodedCache.put(decodedKey, ready);
                        }
                        DecodedPhoto resolved = ready;
                        Platform.runLater(() -> attachImage(pane, auction, resolved, fullBytes, width, height, pad, onZoom, true));
                    }
                } catch (Exception failure) {
                    Platform.runLater(() -> pane.getChildren().setAll(
                        new Label(height < 70 ? "Brak" : "Nie pobrano zdjęcia. Otwórz aukcję ponownie.")));
                }
                return null;
            });
        } catch (RejectedExecutionException ignored) {
            /* The next view refresh can retry a bounded queue. */
        }
        return pane;
    }

    private void attachImage(StackPane pane, Auction auction, DecodedPhoto decoded, byte[] fullBytes,
                             double initialWidth, double initialHeight,
                             double pad, Consumer<Image> onZoom, boolean animate) {
        ImageView view = new ImageView(decoded.image());
        if (decoded.contentViewport() != null) {
            view.setViewport(decoded.contentViewport());
        }
        view.setPreserveRatio(true);
        view.setSmooth(true);
        view.setId("photo-" + auction.auctionId());
        double inset = pad * 2 + 2;
        double fallbackW = Math.max(32, initialWidth - inset);
        double fallbackH = Math.max(32, initialHeight - inset);
        view.fitWidthProperty().bind(Bindings.createDoubleBinding(
            () -> pane.getWidth() > 0 ? Math.max(32, pane.getWidth() - inset) : fallbackW,
            pane.widthProperty()));
        view.fitHeightProperty().bind(Bindings.createDoubleBinding(
            () -> pane.getHeight() > 0 ? Math.max(32, pane.getHeight() - inset) : fallbackH,
            pane.heightProperty()));
        pane.getChildren().setAll(view);
        if (animate) {
            view.setOpacity(0.0);
            FadeTransition fade = new FadeTransition(Duration.millis(140), view);
            fade.setFromValue(0.0);
            fade.setToValue(1.0);
            fade.play();
        }
        if (onZoom != null) {
            pane.setCursor(Cursor.HAND);
            Tooltip.install(pane, new Tooltip("Kliknij, aby powiększyć zdjęcie"));
            pane.setOnMouseClicked(e -> {
                e.consume();
                Image zoomed = fullBytes != null ? new Image(new ByteArrayInputStream(fullBytes)) : decoded.image();
                onZoom.accept(zoomed);
            });
        }
    }

    /**
     * Trims excess uniform pure-white or transparent studio backdrop margins so products appear
     * large and centered without ever cropping a single pixel of the subject itself.
     * Regular full-frame photographs (without white/transparent borders) return null (untouched).
     */
    private static Rectangle2D detectStudioTrim(Image image) {
        int w = (int) Math.floor(image.getWidth());
        int h = (int) Math.floor(image.getHeight());
        if (w < 32 || h < 32) return null;
        PixelReader reader = image.getPixelReader();
        if (reader == null) return null;

        // Only trim studio product shots whose four corners are uniform white/transparent.
        if (!isEmptyBackdrop(reader.getArgb(1, 1))
            || !isEmptyBackdrop(reader.getArgb(w - 2, 1))
            || !isEmptyBackdrop(reader.getArgb(1, h - 2))
            || !isEmptyBackdrop(reader.getArgb(w - 2, h - 2))) {
            return null;
        }

        int step = Math.max(1, Math.min(w, h) / 220);
        int minX = w, minY = h, maxX = -1, maxY = -1;
        for (int y = 0; y < h; y += step) {
            for (int x = 0; x < w; x += step) {
                if (!isEmptyBackdrop(reader.getArgb(x, y))) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX <= minX || maxY <= minY) return null;

        // Expand slightly to exact pixel boundaries + small clean 3% breathing margin.
        int padX = Math.max(step + 2, (int) Math.round((maxX - minX) * 0.035));
        int padY = Math.max(step + 2, (int) Math.round((maxY - minY) * 0.035));
        int x0 = Math.max(0, minX - padX);
        int y0 = Math.max(0, minY - padY);
        int x1 = Math.min(w, maxX + step + padX);
        int y1 = Math.min(h, maxY + step + padY);
        int trimW = x1 - x0;
        int trimH = y1 - y0;

        // Only apply viewport if meaningful whitespace (>8% in width or height) was actually removed.
        if (trimW >= w * 0.92 && trimH >= h * 0.92) return null;
        if (trimW < 16 || trimH < 16) return null;
        return new Rectangle2D(x0, y0, trimW, trimH);
    }

    private static boolean isEmptyBackdrop(int argb) {
        int a = (argb >>> 24) & 0xFF;
        if (a < 18) return true;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        return r >= 244 && g >= 244 && b >= 244;
    }

    @Override
    public void close() {
        executor.shutdownNow();
        rawCache.clear();
        decodedCache.clear();
    }
}
