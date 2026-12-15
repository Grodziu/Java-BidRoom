package pl.edu.bidroom.client.ui;

import com.fasterxml.jackson.databind.JsonNode;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.SortedList;
import javafx.scene.chart.AreaChart;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import pl.edu.bidroom.client.ClientGateway;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

final class ServerMonitor extends VBox {
    private static final int MAX_SAMPLES = 30;
    private final ClientGateway gateway;
    private final List<Label> values = new ArrayList<>();
    private final ObservableList<JsonNode> tasks = FXCollections.observableArrayList();
    private final Label status = label("Pobieranie stanu serwera…","subtitle");
    private final Label details = label("","subtitle");
    private final NumberAxis cpuX = new NumberAxis(0, MAX_SAMPLES - 1, 5);
    private final NumberAxis cpuY = new NumberAxis(0, 100, 25);
    private final NumberAxis memX = new NumberAxis(0, MAX_SAMPLES - 1, 5);
    private final NumberAxis memY = new NumberAxis();
    private final XYChart.Series<Number, Number> cpuSeries = new XYChart.Series<>();
    private final XYChart.Series<Number, Number> memSeries = new XYChart.Series<>();
    private int sampleIndex;
    private long nextPoll = System.nanoTime();
    private boolean polling;

    ServerMonitor(ClientGateway gateway, Function<Instant,String> formatDate) {
        this.gateway = gateway;
        FlowPane metrics = new FlowPane(12,12);
        List<String> names = List.of("Połączenia klientów", "Automaty aukcji", "Wątki aplikacji", "Pamięć JVM", "CPU procesu", "Połączenia JDBC");
        List<String> accents = List.of("accent-cyan", "accent-lime", "accent-violet", "accent-pink", "accent-amber", "accent-mint");
        for (int i=0;i<names.size();i++) {
            Label value=label("—","metric-value");
            VBox tile=new VBox(5,label(names.get(i),"subtitle"),value);
            tile.getStyleClass().addAll("metric",accents.get(i));
            metrics.getChildren().add(tile);
            values.add(value);
        }

        VBox cpuCard = chartCard("CPU procesu (%)", cpuX, cpuY, cpuSeries, "monitor-chart-cpu");
        VBox memCard = chartCard("Pamięć JVM (MB)", memX, memY, memSeries, "monitor-chart-mem");
        cpuY.setAutoRanging(false);
        memY.setForceZeroInRange(true);
        HBox charts = new HBox(12, cpuCard, memCard);
        charts.setMinWidth(0);
        HBox.setHgrow(cpuCard, Priority.ALWAYS);
        HBox.setHgrow(memCard, Priority.ALWAYS);

        var threadTable=DataTables.<JsonNode>table("threadTable","Brak aktywnych zadań.",268);
        var id=DataTables.column(threadTable,"ID wątku",92,n->n.path("threadId").asLong());
        DataTables.column(threadTable,"Zadanie",105,n->n.path("role").asText()).setSortable(false);
        DataTables.column(threadTable,"Opis",225,n->n.path("name").asText()).setSortable(false);
        DataTables.column(threadTable,"Typ",105,n->n.path("virtual").asBoolean()?"Wirtualny":"Platformowy").setSortable(false);
        DataTables.format(DataTables.column(threadTable,"Uruchomiono",182,n->Instant.parse(n.path("startedAt").asText())),formatDate);
        var sorted = new SortedList<>(tasks);
        sorted.comparatorProperty().bind(threadTable.comparatorProperty());
        threadTable.setItems(sorted);
        id.setSortType(TableColumn.SortType.ASCENDING);
        threadTable.getSortOrder().add(id);

        setSpacing(15);
        setMinWidth(0);
        getChildren().addAll(metrics,charts,status,label("Aktywne zadania aplikacji","card-title"),threadTable,details);
    }

    private static VBox chartCard(String title, NumberAxis xAxis, NumberAxis yAxis,
                                  XYChart.Series<Number, Number> series, String styleClass) {
        xAxis.setAutoRanging(false);
        xAxis.setTickLabelsVisible(false);
        xAxis.setTickMarkVisible(false);
        xAxis.setMinorTickVisible(false);
        yAxis.setMinorTickVisible(false);
        AreaChart<Number, Number> chart = new AreaChart<>(xAxis, yAxis);
        chart.setAnimated(false);
        chart.setLegendVisible(false);
        chart.setCreateSymbols(false);
        chart.setPrefHeight(140);
        chart.setMinHeight(120);
        chart.setMaxHeight(150);
        chart.setMinWidth(0);
        chart.getStyleClass().addAll("monitor-chart", styleClass);
        chart.getData().add(series);
        VBox box = new VBox(6, label(title, "subtitle"), chart);
        box.setMinWidth(0);
        box.getStyleClass().addAll("card", "chart-card");
        return box;
    }

    void refresh() {
        if (polling||!gateway.online()||System.nanoTime()-nextPoll<0) return;
        polling=true;
        nextPoll=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
        gateway.submit(() -> gateway.request("ADMIN_SERVER_STATS",Map.of()),(result,error) -> Platform.runLater(() -> {
            polling=false;
            if (getScene()==null) return;
            if (error==null) render(result);
            else status.setText("Nie udało się odświeżyć stanu serwera. Ponowienie za chwilę.");
        }));
    }

    private void render(JsonNode result) {
        values.get(0).setText(result.path("clients")+" / "+result.path("maxClients"));
        values.get(1).setText(result.path("liveAuctions")+" / "+result.path("maxAuctions"));
        values.get(2).setText(result.path("tasks").path("total").asText());
        long usedMb = result.path("heapUsedBytes").asLong()/1048576;
        long maxMb = result.path("heapMaxBytes").asLong()/1048576;
        values.get(3).setText(usedMb+" / "+maxMb+" MB");
        double cpu=result.path("cpuPercent").asDouble();
        values.get(4).setText(cpu<0 ? "Pomiar…" : String.format(Locale.forLanguageTag("pl-PL"),"%.1f%%",cpu));
        values.get(5).setText(result.path("databaseActive")+" / "+result.path("databasePoolMax"));

        int x = sampleIndex++;
        double cpuVal = cpu < 0 ? 0.0 : Math.clamp(cpu, 0.0, 100.0);
        if (x == 0) {
            appendSample(cpuSeries, cpuX, 0, cpuVal);
            appendSample(memSeries, memX, 0, usedMb);
            x = sampleIndex++;
        }
        appendSample(cpuSeries, cpuX, x, cpuVal);
        appendSample(memSeries, memX, x, usedMb);

        status.setText("Działa od "+result.path("uptimeSeconds").asLong()/60+" min · "+(result.path("tls").asBoolean()?"TCP z TLS":"Lokalne TCP")+" · Odświeżanie co 2 s");
        var active=result.path("tasks").path("items").valueStream().toList();
        if (!tasks.equals(active)) tasks.setAll(active);
        JsonNode counts=result.path("counts");
        details.setText("Wątki platformowe JVM: "+result.path("platformThreads")+"\n"
            +"Baza: "+counts.path("users")+" kont · "+counts.path("auctions")+" aukcji · "+counts.path("bids")+" ofert · "+counts.path("photos")+" zdjęć · "+counts.path("reports")+" raportów\n"
            +"Raporty na serwerze: "+result.path("reportsPath").asText()+" · Rejestr raport-ogolny.txt");
    }

    private static void appendSample(XYChart.Series<Number, Number> series, NumberAxis xAxis, int x, double value) {
        series.getData().add(new XYChart.Data<>(x, value));
        if (series.getData().size() > MAX_SAMPLES) series.getData().removeFirst();
        int lower = Math.max(0, x - MAX_SAMPLES + 1);
        xAxis.setLowerBound(lower);
        xAxis.setUpperBound(Math.max(lower + MAX_SAMPLES - 1, x));
    }

    private static Label label(String text,String style) {
        Label label=new Label(text);
        label.setWrapText(true);
        label.getStyleClass().add(style);
        return label;
    }
}
