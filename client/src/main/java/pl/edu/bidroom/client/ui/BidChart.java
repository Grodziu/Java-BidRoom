package pl.edu.bidroom.client.ui;

import javafx.geometry.Pos;
import javafx.scene.chart.AreaChart;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;
import pl.edu.bidroom.common.Models.Bid;

import java.util.List;

/** Single continuous price chart compressing all bids (#1..#N) cleanly on one horizontal axis. */
final class BidChart extends VBox {
    private static final int SYMBOL_LIMIT = 28;

    private final NumberAxis xAxis = new NumberAxis();
    private final NumberAxis yAxis = new NumberAxis();
    private final AreaChart<Number, Number> chart = new AreaChart<>(xAxis, yAxis);
    private final XYChart.Series<Number, Number> series = new XYChart.Series<>();
    private final Label summaryLabel = new Label();
    private final long startingPrice;

    BidChart(long startingPrice) {
        this.startingPrice = startingPrice;
        setId("bidChartBox");
        setSpacing(8);
        getStyleClass().add("card");

        Label heading = new Label("Przebieg ceny");
        heading.getStyleClass().add("card-title");
        summaryLabel.getStyleClass().add("subtitle");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox header = new HBox(10, heading, spacer, summaryLabel);
        header.setAlignment(Pos.BASELINE_LEFT);

        xAxis.setLabel("Numer oferty");
        xAxis.setAutoRanging(false);
        xAxis.setMinorTickVisible(false);
        xAxis.setTickLabelFormatter(new StringConverter<>() {
            @Override public String toString(Number n) {
                long v = Math.round(n.doubleValue());
                return v == 0 ? "Start" : "#" + v;
            }
            @Override public Number fromString(String s) { return 0; }
        });

        yAxis.setLabel("Punkty");
        yAxis.setForceZeroInRange(false);
        yAxis.setMinorTickVisible(false);

        chart.setId("bidPriceChart");
        chart.setLegendVisible(false);
        chart.setAnimated(false);
        chart.setCreateSymbols(true);
        chart.setPrefHeight(195);
        chart.setMinHeight(160);
        chart.setMaxHeight(210);
        chart.getStyleClass().add("bid-chart");
        chart.getData().add(series);

        getChildren().addAll(header, chart);
        setVisible(false);
        setManaged(false);
    }

    void update(List<Bid> bids) {
        if (bids == null || bids.isEmpty()) {
            setVisible(false);
            setManaged(false);
            return;
        }
        setVisible(true);
        setManaged(true);

        boolean showSymbols = bids.size() <= SYMBOL_LIMIT;
        if (chart.getCreateSymbols() != showSymbols) {
            chart.setCreateSymbols(showSymbols);
        }

        series.getData().clear();

        long maxX = bids.getLast().sequence();
        XYChart.Data<Number, Number> startPoint = new XYChart.Data<>(0, startingPrice);
        series.getData().add(startPoint);
        if (showSymbols) {
            installTooltip(startPoint, "Cena wywoławcza: " + MainController.points(startingPrice));
        }

        for (Bid bid : bids) {
            XYChart.Data<Number, Number> point = new XYChart.Data<>(bid.sequence(), bid.amount());
            series.getData().add(point);
            if (showSymbols) {
                installTooltip(point, "#" + bid.sequence() + " · " + bid.bidderName() + " · " + MainController.points(bid.amount()));
            }
        }

        xAxis.setLowerBound(0);
        xAxis.setUpperBound(Math.max(1, maxX));
        xAxis.setTickUnit(niceStep(maxX));

        long latestAmount = bids.getLast().amount();
        summaryLabel.setText("Start: " + MainController.points(startingPrice)
            + " → " + MainController.points(latestAmount)
            + " (" + bids.size() + " ofert)");
    }

    private static double niceStep(long maxX) {
        if (maxX <= 10) return 1;
        long raw = (long) Math.ceil(maxX / 10.0);
        if (raw <= 2) return 2;
        if (raw <= 5) return 5;
        if (raw <= 10) return 10;
        if (raw <= 20) return 20;
        if (raw <= 25) return 25;
        if (raw <= 50) return 50;
        return Math.ceil(raw / 50.0) * 50.0;
    }

    private static void installTooltip(XYChart.Data<Number, Number> point, String text) {
        point.nodeProperty().addListener((obs, oldNode, node) -> {
            if (node != null) Tooltip.install(node, new Tooltip(text));
        });
        if (point.getNode() != null) Tooltip.install(point.getNode(), new Tooltip(text));
    }
}
