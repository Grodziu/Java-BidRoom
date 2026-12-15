package pl.edu.bidroom.client.ui;

import javafx.scene.chart.AreaChart;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;
import pl.edu.bidroom.common.Models.Bid;

import java.util.List;

final class BidChart extends VBox {
    private final NumberAxis xAxis = new NumberAxis();
    private final NumberAxis yAxis = new NumberAxis();
    private final AreaChart<Number, Number> chart = new AreaChart<>(xAxis, yAxis);
    private final XYChart.Series<Number, Number> series = new XYChart.Series<>();
    private final long startingPrice;

    BidChart(long startingPrice) {
        this.startingPrice = startingPrice;
        setId("bidChartBox");
        setSpacing(8);
        getStyleClass().add("card");

        Label heading = new Label("Przebieg ceny");
        heading.getStyleClass().add("card-title");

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
        chart.setPrefHeight(185);
        chart.setMinHeight(150);
        chart.setMaxHeight(200);
        chart.getStyleClass().add("bid-chart");
        chart.getData().add(series);

        getChildren().addAll(heading, chart);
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
        series.getData().clear();

        long minX = bids.getFirst().sequence();
        long maxX = bids.getLast().sequence();
        if (minX == 1) {
            minX = 0;
            XYChart.Data<Number, Number> startPoint = new XYChart.Data<>(0, startingPrice);
            series.getData().add(startPoint);
            installTooltip(startPoint, "Cena wywoławcza: " + MainController.points(startingPrice));
        }
        for (Bid bid : bids) {
            XYChart.Data<Number, Number> point = new XYChart.Data<>(bid.sequence(), bid.amount());
            series.getData().add(point);
            installTooltip(point, "#" + bid.sequence() + " · " + bid.bidderName() + " · " + MainController.points(bid.amount()));
        }

        xAxis.setLowerBound(minX);
        xAxis.setUpperBound(Math.max(minX + 1, maxX));
        xAxis.setTickUnit(Math.max(1, Math.ceil((maxX - minX) / 8.0)));
    }

    private static void installTooltip(XYChart.Data<Number, Number> point, String text) {
        point.nodeProperty().addListener((obs, oldNode, node) -> {
            if (node != null) Tooltip.install(node, new Tooltip(text));
        });
        if (point.getNode() != null) Tooltip.install(point.getNode(), new Tooltip(text));
    }
}
