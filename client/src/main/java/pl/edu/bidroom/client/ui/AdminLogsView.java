package pl.edu.bidroom.client.ui;

import com.fasterxml.jackson.databind.JsonNode;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.geometry.Pos;
import javafx.geometry.VPos;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;
import pl.edu.bidroom.client.ClientGateway;

import java.io.File;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/** Live-updating, human-readable diagnostic log console for administrators with detail inspector and CSV/TXT export. */
final class AdminLogsView extends VBox {
    private static final int PAGE_SIZE = 25;
    private static final int MAX_EXPORT_ROWS = 5000;
    private static final long POLL_FALLBACK_NANOS = 3_500_000_000L;
    private static final long PUSH_DEBOUNCE_NANOS = 400_000_000L;
    private static final ZoneId ZONE = ZoneId.of("Europe/Warsaw");
    private static final DateTimeFormatter SHORT_DATE = DateTimeFormatter.ofPattern("dd.MM HH:mm:ss").withZone(ZONE);
    private static final DateTimeFormatter FULL_DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss.SSS").withZone(ZONE);
    private static final DateTimeFormatter FILE_DATE = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZONE);
    private static final DateTimeFormatter TIME_ONLY = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZONE);

    private final ClientGateway gateway;
    private final Stage stage;
    private final BiConsumer<String, Boolean> onMessage;

    private final ToggleButton liveToggle = new ToggleButton("● Na żywo");
    private final Label liveStatus = new Label("");
    private final Button exportCsvBtn = new Button("Pobierz .csv");
    private final Button exportTxtBtn = new Button("Pobierz .txt");

    private final TextField searchField = new TextField();
    private final ComboBox<String> originBox = new ComboBox<>();
    private final ComboBox<String> levelBox = new ComboBox<>();
    private final TextField userField = new TextField();
    private final TextField auctionField = new TextField();
    private final ToggleButton datesToggle = new ToggleButton("Daty UTC ▾");
    private final TextField fromField = new TextField();
    private final TextField toField = new TextField();
    private final FlowPane datesRow = new FlowPane(10, 8);

    private final TableView<JsonNode> table;
    private final Button prevBtn = new Button("‹ Poprzednia");
    private final Button nextBtn = new Button("Następna ›");
    private final Label rangeLabel = new Label("");
    private final Label errorLabel = new Label("");

    private final VBox detailCard = new VBox(8);
    private final FlowPane detailMeta = new FlowPane(8, 6);
    private final TextArea detailMessage = new TextArea();
    private final Label detailEmpty = new Label("Kliknij dowolny wiersz w tabeli, aby zobaczyć pełne szczegóły wpisu i móc go skopiować.");
    private final Button copyDetailBtn = new Button("Kopiuj wpis");

    private final Deque<Integer> previousOffsets = new ArrayDeque<>();
    private PauseTransition searchDebounce;
    private String orderBy = "RECEIVED_AT";
    private boolean descending = true;
    private boolean adjustingSort;
    private boolean loading;
    private boolean exporting;
    private boolean hasMore;
    private int offset;
    private int nextOffset;
    private String pinnedAsOf;
    private long revision;
    private long lastFetchNanos;
    private String lastSignature = "";

    AdminLogsView(ClientGateway gateway, Stage stage, BiConsumer<String, Boolean> onMessage) {
        this.gateway = gateway;
        this.stage = stage;
        this.onMessage = onMessage;

        setSpacing(12);
        setMinWidth(0);

        // 1. Live & export toolbar
        liveToggle.setId("logsLiveToggle");
        liveToggle.setSelected(true);
        liveToggle.getStyleClass().addAll("secondary", "logs-live-toggle");
        liveToggle.setTooltip(new Tooltip("Automatycznie odświeżaj logi na żywo, gdy pojawią się nowe zdarzenia"));
        liveToggle.setOnAction(e -> {
            boolean on = liveToggle.isSelected();
            liveToggle.setText(on ? "● Na żywo" : "⏸ Wstrzymano");
            if (on && offset == 0) load(0, false, true);
            updateLiveStatus();
        });

        Button refreshBtn = new Button("Odśwież");
        refreshBtn.setId("logsRefresh");
        refreshBtn.getStyleClass().add("secondary");
        refreshBtn.setOnAction(e -> load(offset, offset > 0, false));

        Button clearBtn = new Button("Wyczyść filtry");
        clearBtn.setId("logsClearFilters");
        clearBtn.getStyleClass().add("secondary");
        clearBtn.setOnAction(e -> clearFilters());

        exportCsvBtn.setId("logsExportCsv");
        exportCsvBtn.getStyleClass().add("secondary");
        exportCsvBtn.setTooltip(new Tooltip("Pobierz przefiltrowane logi jako plik CSV (Excel UTF-8)"));
        exportCsvBtn.setOnAction(e -> exportLogs(true));

        exportTxtBtn.setId("logsExportTxt");
        exportTxtBtn.getStyleClass().add("secondary");
        exportTxtBtn.setTooltip(new Tooltip("Pobierz przefiltrowane logi jako czytelny raport tekstowy .txt"));
        exportTxtBtn.setOnAction(e -> exportLogs(false));

        liveStatus.setId("logsLiveStatus");
        liveStatus.getStyleClass().add("card-caption");

        FlowPane topBar = new FlowPane(8, 8, liveToggle, refreshBtn, clearBtn, exportCsvBtn, exportTxtBtn, liveStatus);
        topBar.setAlignment(Pos.CENTER_LEFT);
        topBar.setRowValignment(VPos.CENTER);

        // 2. Clean filters
        searchField.setId("logsSearch");
        searchField.setPromptText("Szukaj w treści, loginie, aukcji…");
        searchField.setPrefColumnCount(20);
        searchField.textProperty().addListener((o, ov, nv) -> scheduleSearch());

        originBox.getItems().addAll("Wszystkie źródła", "SERWER", "KLIENT");
        originBox.getSelectionModel().selectFirst();
        originBox.setOnAction(e -> applyFilters());

        levelBox.getItems().addAll("Wszystkie poziomy", "INFO", "WARN", "ERROR");
        levelBox.getSelectionModel().selectFirst();
        levelBox.setOnAction(e -> applyFilters());

        userField.setId("logsUser");
        userField.setPromptText("ID lub login…");
        userField.setPrefColumnCount(10);
        userField.setOnAction(e -> applyFilters());

        auctionField.setId("logsAuction");
        auctionField.setPromptText("#nr lub UUID");
        auctionField.setPrefColumnCount(11);
        auctionField.setOnAction(e -> applyFilters());

        datesToggle.setId("logsDatesToggle");
        datesToggle.getStyleClass().add("secondary");
        datesToggle.setOnAction(e -> {
            boolean show = datesToggle.isSelected();
            datesRow.setVisible(show);
            datesRow.setManaged(show);
            datesToggle.setText(show ? "Daty UTC ▴" : "Daty UTC ▾");
        });

        Button filterBtn = new Button("Filtruj");
        filterBtn.setId("logsFilter");
        filterBtn.getStyleClass().add("secondary");
        filterBtn.setOnAction(e -> applyFilters());

        FlowPane filters = new FlowPane(10, 8,
            labelled("Szukaj", searchField),
            labelled("Źródło", originBox),
            labelled("Poziom", levelBox),
            labelled("Użytkownik", userField),
            labelled("Aukcja", auctionField),
            datesToggle,
            filterBtn
        );
        filters.setRowValignment(VPos.BOTTOM);

        fromField.setPromptText("np. 2026-12-19T10:00:00Z");
        fromField.setPrefColumnCount(20);
        fromField.setOnAction(e -> applyFilters());
        toField.setPromptText("Opcjonalnie (UTC)");
        toField.setPrefColumnCount(20);
        toField.setOnAction(e -> applyFilters());
        datesRow.getChildren().addAll(labelled("Od (UTC)", fromField), labelled("Do (UTC)", toField));
        datesRow.setRowValignment(VPos.BOTTOM);
        datesRow.setVisible(false);
        datesRow.setManaged(false);

        // 3. Readable log table
        table = DataTables.<JsonNode>table("logTable", "Brak zdarzeń w podanym zakresie.", 380);

        TableColumn<JsonNode, Instant> receivedCol = new TableColumn<>("Czas (Warszawa)");
        receivedCol.setPrefWidth(134);
        receivedCol.setMinWidth(120);
        receivedCol.setCellValueFactory(d -> new SimpleObjectProperty<>(parseInstant(d.getValue().path("receivedAt").asText(""))));
        receivedCol.setCellFactory(c -> new TableCell<>() {
            @Override protected void updateItem(Instant item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? "" : SHORT_DATE.format(item));
                getStyleClass().remove("mono-cell");
                if (!empty && item != null) getStyleClass().add("mono-cell");
            }
        });

        TableColumn<JsonNode, String> originCol = new TableColumn<>("Źródło");
        originCol.setPrefWidth(92);
        originCol.setMinWidth(88);
        originCol.setSortable(false);
        originCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().path("origin").asText("")));
        originCol.setCellFactory(c -> badgeCell(val -> "SERVER".equals(val) ? "SERWER" : "CLIENT".equals(val) ? "KLIENT" : val,
            val -> "SERVER".equals(val) ? "log-badge-server" : "log-badge-client"));

        TableColumn<JsonNode, String> levelCol = new TableColumn<>("Poziom");
        levelCol.setPrefWidth(74);
        levelCol.setMinWidth(68);
        levelCol.setSortable(false);
        levelCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().path("level").asText("")));
        levelCol.setCellFactory(c -> badgeCell(val -> val, val -> switch (val) {
            case "ERROR" -> "log-badge-error";
            case "WARN" -> "log-badge-warn";
            default -> "log-badge-info";
        }));

        TableColumn<JsonNode, String> userCol = new TableColumn<>("Użytkownik");
        userCol.setPrefWidth(168);
        userCol.setMinWidth(130);
        userCol.setSortable(false);
        userCol.setCellValueFactory(d -> new SimpleStringProperty(formatUser(d.getValue())));

        TableColumn<JsonNode, String> eventCol = new TableColumn<>("Zdarzenie");
        eventCol.setPrefWidth(156);
        eventCol.setMinWidth(120);
        eventCol.setSortable(false);
        eventCol.setCellValueFactory(d -> new SimpleStringProperty(friendlyEvent(d.getValue().path("eventType").asText(""))));

        TableColumn<JsonNode, String> messageCol = new TableColumn<>("Szczegóły");
        messageCol.setPrefWidth(360);
        messageCol.setMinWidth(220);
        messageCol.setSortable(false);
        messageCol.setCellValueFactory(d -> new SimpleStringProperty(formatMessagePreview(d.getValue())));

        table.getColumns().setAll(List.of(receivedCol, originCol, levelCol, userCol, eventCol, messageCol));
        receivedCol.setSortType(TableColumn.SortType.DESCENDING);
        table.getSortOrder().setAll(List.of(receivedCol));
        table.setSortPolicy(source -> {
            if (adjustingSort) return true;
            var cols = source.getSortOrder();
            adjustingSort = true;
            if (cols.isEmpty() || cols.getFirst() != receivedCol) {
                receivedCol.setSortType(TableColumn.SortType.DESCENDING);
                cols.setAll(List.of(receivedCol));
            }
            adjustingSort = false;
            orderBy = "RECEIVED_AT";
            descending = receivedCol.getSortType() == TableColumn.SortType.DESCENDING;
            if (getScene() != null) applyFilters();
            return true;
        });

        table.getSelectionModel().selectedItemProperty().addListener((obs, oldRow, newRow) -> showDetail(newRow));

        // 4. Pagination row
        prevBtn.setId("logTablePrevious");
        nextBtn.setId("logTableNext");
        prevBtn.getStyleClass().add("secondary");
        nextBtn.getStyleClass().add("secondary");
        prevBtn.setOnAction(e -> {
            if (previousOffsets.isEmpty()) return;
            int target = previousOffsets.pop();
            if (target == 0) pinnedAsOf = null;
            load(target, target > 0, false);
        });
        nextBtn.setOnAction(e -> {
            if (!hasMore) return;
            previousOffsets.push(offset);
            load(nextOffset, true, false);
        });

        rangeLabel.getStyleClass().add("subtitle");
        errorLabel.setWrapText(true);
        errorLabel.getStyleClass().add("error");
        errorLabel.visibleProperty().bind(errorLabel.textProperty().isNotEmpty());
        errorLabel.managedProperty().bind(errorLabel.visibleProperty());

        HBox navRow = new HBox(10, prevBtn, nextBtn, rangeLabel);
        navRow.setAlignment(Pos.CENTER_LEFT);

        // 5. Detail inspector card
        detailCard.setId("logDetailCard");
        detailCard.getStyleClass().addAll("card", "log-detail-card");
        Label detailHeading = new Label("Szczegóły wybranego wpisu");
        detailHeading.getStyleClass().add("chat-dock-title");
        copyDetailBtn.setId("logCopyDetail");
        copyDetailBtn.getStyleClass().addAll("secondary", "right-chat-action");
        copyDetailBtn.setDisable(true);
        copyDetailBtn.setOnAction(e -> copySelectedDetail());
        HBox detailHeader = new HBox(8, detailHeading, spacer(), copyDetailBtn);
        detailHeader.setAlignment(Pos.CENTER_LEFT);

        detailEmpty.getStyleClass().add("subtitle");
        detailEmpty.setWrapText(true);

        detailMessage.setEditable(false);
        detailMessage.setWrapText(true);
        detailMessage.setPrefRowCount(2);
        detailMessage.setMaxHeight(82);
        detailMessage.getStyleClass().add("log-detail-message");
        detailMessage.setVisible(false);
        detailMessage.setManaged(false);
        detailMeta.setVisible(false);
        detailMeta.setManaged(false);

        detailCard.getChildren().addAll(detailHeader, detailEmpty, detailMeta, detailMessage);

        Label subtitle = new Label("Podgląd zdarzeń serwera i klientów w czasie rzeczywistym (strefa Europe/Warsaw). Kliknij wiersz, aby zobaczyć pełny kontekst.");
        subtitle.getStyleClass().add("subtitle");
        subtitle.setWrapText(true);

        getChildren().addAll(subtitle, topBar, filters, datesRow, table, navRow, errorLabel, detailCard);
        updateNavigation();
        applyFilters();
    }

    void tick() {
        if (!gateway.online() || loading || exporting || !liveToggle.isSelected()) return;
        if (!canLiveRefresh()) return;
        long now = System.nanoTime();
        boolean pushed = gateway.pollAdminLogsDirty();
        if (pushed && now - lastFetchNanos >= PUSH_DEBOUNCE_NANOS) {
            load(0, false, true);
        } else if (now - lastFetchNanos >= POLL_FALLBACK_NANOS) {
            load(0, false, true);
        }
    }

    void refreshNow() {
        load(offset, offset > 0, false);
    }

    void dispose() {
        if (searchDebounce != null) searchDebounce.stop();
    }

    private boolean canLiveRefresh() {
        return offset == 0 && descending && toField.getText().isBlank();
    }

    private void scheduleSearch() {
        if (searchDebounce != null) searchDebounce.stop();
        searchDebounce = new PauseTransition(Duration.millis(280));
        searchDebounce.setOnFinished(e -> applyFilters());
        searchDebounce.play();
    }

    private void clearFilters() {
        searchField.clear();
        originBox.getSelectionModel().selectFirst();
        levelBox.getSelectionModel().selectFirst();
        userField.clear();
        auctionField.clear();
        fromField.clear();
        toField.clear();
        applyFilters();
    }

    private void applyFilters() {
        previousOffsets.clear();
        pinnedAsOf = null;
        offset = 0;
        hasMore = false;
        load(0, false, false);
    }

    private Map<String, Object> buildFilterParams(boolean usePinnedAsOf) {
        Map<String, Object> params = new HashMap<>();
        int origIdx = originBox.getSelectionModel().getSelectedIndex();
        if (origIdx == 1) params.put("origin", "SERVER");
        else if (origIdx == 2) params.put("origin", "CLIENT");

        if (levelBox.getSelectionModel().getSelectedIndex() > 0) {
            params.put("level", levelBox.getValue());
        }
        if (!searchField.getText().isBlank()) params.put("query", searchField.getText().strip());
        if (!userField.getText().isBlank()) params.put("userId", userField.getText().strip());
        if (!auctionField.getText().isBlank()) params.put("auctionId", auctionField.getText().strip());
        if (!fromField.getText().isBlank()) params.put("from", fromField.getText().strip());
        if (!toField.getText().isBlank()) params.put("to", toField.getText().strip());
        else if (usePinnedAsOf && pinnedAsOf != null) params.put("to", pinnedAsOf);
        return params;
    }

    private void load(int targetOffset, boolean usePinnedAsOf, boolean silent) {
        if (!gateway.online()) return;
        Map<String, Object> params = buildFilterParams(usePinnedAsOf);
        params.put("offset", targetOffset);
        params.put("pageSize", PAGE_SIZE);
        params.put("orderBy", orderBy);
        params.put("descending", descending);

        long req = ++revision;
        loading = true;
        lastFetchNanos = System.nanoTime();
        if (!silent) {
            errorLabel.setText("");
            updateNavigation();
        }

        gateway.submit(() -> gateway.request("ADMIN_GET_LOGS", params), (result, failure) -> Platform.runLater(() -> {
            if (req != revision || getScene() == null) return;
            loading = false;
            if (failure != null) {
                if (!silent) {
                    errorLabel.setText(failure.getMessage() == null ? "Nie udało się pobrać logów." : failure.getMessage());
                }
                updateNavigation();
                return;
            }
            errorLabel.setText("");
            if (result.hasNonNull("asOf") && (targetOffset > 0 || pinnedAsOf == null)) {
                pinnedAsOf = result.get("asOf").asText();
            }
            offset = targetOffset;
            hasMore = result.path("hasMore").asBoolean();
            nextOffset = result.path("nextOffset").asInt();

            List<JsonNode> items = result.path("items").valueStream().toList();
            String sig = signature(items);
            if (!silent || !sig.equals(lastSignature)) {
                lastSignature = sig;
                JsonNode prevSel = table.getSelectionModel().getSelectedItem();
                String prevId = prevSel == null ? null : prevSel.path("id").asText(null);
                table.getItems().setAll(items);
                if (prevId != null) {
                    for (int i = 0; i < items.size(); i++) {
                        if (prevId.equals(items.get(i).path("id").asText(null))) {
                            table.getSelectionModel().select(i);
                            break;
                        }
                    }
                }
                if (!silent) table.scrollTo(0);
            }
            updateNavigation();
            updateLiveStatus();
        }));
    }

    private void exportLogs(boolean asCsv) {
        if (exporting || !gateway.online()) return;
        FileChooser chooser = new FileChooser();
        chooser.setTitle(asCsv ? "Zapisz logi jako CSV" : "Zapisz logi jako raport TXT");
        String stamp = FILE_DATE.format(Instant.now());
        chooser.setInitialFileName("bidroom-logi-" + stamp + (asCsv ? ".csv" : ".txt"));
        chooser.getExtensionFilters().add(asCsv
            ? new FileChooser.ExtensionFilter("Plik CSV (Excel UTF-8)", "*.csv")
            : new FileChooser.ExtensionFilter("Raport tekstowy (.txt)", "*.txt"));
        File file = chooser.showSaveDialog(stage);
        if (file == null) return;

        exporting = true;
        exportCsvBtn.setDisable(true);
        exportTxtBtn.setDisable(true);
        Map<String, Object> baseParams = buildFilterParams(false);
        String summary = describeActiveFilters();
        onMessage.accept("Pobieranie logów do eksportu…", false);

        gateway.submit(() -> {
            List<JsonNode> all = new ArrayList<>();
            int curOffset = 0;
            String windowAsOf = null;
            while (all.size() < MAX_EXPORT_ROWS) {
                Map<String, Object> req = new HashMap<>(baseParams);
                req.put("offset", curOffset);
                req.put("pageSize", 100);
                req.put("orderBy", orderBy);
                req.put("descending", descending);
                if (windowAsOf != null && !req.containsKey("to")) req.put("to", windowAsOf);
                JsonNode res = gateway.request("ADMIN_GET_LOGS", req);
                if (windowAsOf == null && res.hasNonNull("asOf")) windowAsOf = res.get("asOf").asText();
                List<JsonNode> chunk = res.path("items").valueStream().toList();
                all.addAll(chunk);
                if (!res.path("hasMore").asBoolean() || chunk.isEmpty()) break;
                curOffset = res.path("nextOffset").asInt();
            }
            String out = asCsv
                ? CsvExporter.logsCsv(all, AdminLogsView::formatFullDate, AdminLogsView::friendlyEvent, AdminLogsView::formatUser)
                : CsvExporter.logsText(all, FULL_DATE.format(Instant.now()), summary,
                    AdminLogsView::formatFullDate, AdminLogsView::friendlyEvent, AdminLogsView::formatUser);
            CsvExporter.write(file.toPath(), out);
            return all.size();
        }, (count, error) -> Platform.runLater(() -> {
            exporting = false;
            exportCsvBtn.setDisable(false);
            exportTxtBtn.setDisable(false);
            if (error != null) {
                onMessage.accept("Nie udało się zapisać logów: " + (error.getMessage() == null ? "błąd" : error.getMessage()), true);
                return;
            }
            onMessage.accept("Zapisano logi (" + count + " wpisów): " + file.getName(), false);
        }));
    }

    private void showDetail(JsonNode row) {
        if (row == null) {
            detailEmpty.setVisible(true);
            detailEmpty.setManaged(true);
            detailMeta.setVisible(false);
            detailMeta.setManaged(false);
            detailMessage.setVisible(false);
            detailMessage.setManaged(false);
            copyDetailBtn.setDisable(true);
            return;
        }
        detailEmpty.setVisible(false);
        detailEmpty.setManaged(false);
        detailMeta.setVisible(true);
        detailMeta.setManaged(true);
        detailMessage.setVisible(true);
        detailMessage.setManaged(true);
        copyDetailBtn.setDisable(false);

        detailMeta.getChildren().clear();
        addMetaChip("Otrzymano", formatFullDate(row.path("receivedAt").asText("")));
        if (row.hasNonNull("clientOccurredAt")) {
            addMetaChip("Czas źródła", formatFullDate(row.path("clientOccurredAt").asText("")));
        }
        addMetaChip("Źródło", "SERVER".equals(row.path("origin").asText()) ? "SERWER" : "KLIENT");
        addMetaChip("Poziom", row.path("level").asText(""));
        addMetaChip("Użytkownik", formatUser(row));
        String rawType = row.path("eventType").asText("");
        addMetaChip("Zdarzenie", friendlyEvent(rawType) + " (" + rawType + ")");
        if (row.hasNonNull("auctionNumber")) {
            addMetaChip("Aukcja", "#" + row.path("auctionNumber").asLong() + " " + row.path("auctionTitle").asText(""));
        } else if (row.hasNonNull("auctionId")) {
            addMetaChip("Aukcja UUID", row.path("auctionId").asText(""));
        }
        if (row.hasNonNull("commandRequestId")) {
            addMetaChip("ID żądania", row.path("commandRequestId").asText(""));
        }
        detailMessage.setText(row.path("message").asText(""));
    }

    private void copySelectedDetail() {
        JsonNode row = table.getSelectionModel().getSelectedItem();
        if (row == null) return;
        String text = CsvExporter.logsText(List.of(row), FULL_DATE.format(Instant.now()), "Pojedynczy wpis",
            AdminLogsView::formatFullDate, AdminLogsView::friendlyEvent, AdminLogsView::formatUser);
        ClipboardContent content = new ClipboardContent();
        content.putString(text);
        Clipboard.getSystemClipboard().setContent(content);
        onMessage.accept("Skopiowano wybrany wpis logu do schowka.", false);
    }

    private void addMetaChip(String key, String value) {
        if (value == null || value.isBlank()) return;
        Label chip = new Label(key + ": " + value);
        chip.getStyleClass().add("log-meta-chip");
        detailMeta.getChildren().add(chip);
    }

    private void updateNavigation() {
        prevBtn.setDisable(loading || previousOffsets.isEmpty());
        nextBtn.setDisable(loading || !hasMore);
        int count = table.getItems().size();
        rangeLabel.setText(loading && count == 0 ? "Pobieranie…"
            : count == 0 ? "Brak wpisów"
            : "Wiersze " + (offset + 1) + "–" + (offset + count));
    }

    private void updateLiveStatus() {
        if (!liveToggle.isSelected()) {
            liveStatus.setText("Podgląd wstrzymany");
        } else if (!canLiveRefresh()) {
            liveStatus.setText("Na żywo wstrzymane (strona > 1 lub filtr daty/sortowanie)");
        } else {
            liveStatus.setText("Zaktualizowano " + TIME_ONLY.format(Instant.now()));
        }
    }

    private String describeActiveFilters() {
        List<String> parts = new ArrayList<>();
        if (originBox.getSelectionModel().getSelectedIndex() > 0) parts.add("źródło=" + originBox.getValue());
        if (levelBox.getSelectionModel().getSelectedIndex() > 0) parts.add("poziom=" + levelBox.getValue());
        if (!searchField.getText().isBlank()) parts.add("szukaj=\"" + searchField.getText().strip() + "\"");
        if (!userField.getText().isBlank()) parts.add("użytkownik=" + userField.getText().strip());
        if (!auctionField.getText().isBlank()) parts.add("aukcja=" + auctionField.getText().strip());
        if (!fromField.getText().isBlank()) parts.add("od=" + fromField.getText().strip());
        if (!toField.getText().isBlank()) parts.add("do=" + toField.getText().strip());
        return parts.isEmpty() ? "brak (wszystkie zdarzenia)" : String.join(", ", parts);
    }

    private static String signature(List<JsonNode> items) {
        if (items.isEmpty()) return "0";
        return items.size() + "|" + items.getFirst().path("id").asText("") + "|" + items.getLast().path("id").asText("");
    }

    private static TableCell<JsonNode, String> badgeCell(java.util.function.Function<String, String> labelFn,
                                                         java.util.function.Function<String, String> styleFn) {
        return new TableCell<>() {
            private final Label badge = new Label();
            {
                badge.getStyleClass().add("log-badge");
                badge.setMinWidth(Region.USE_PREF_SIZE);
            }
            @Override protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null || item.isBlank()) {
                    setGraphic(null);
                    setText(null);
                } else {
                    badge.setText(labelFn.apply(item));
                    badge.getStyleClass().removeAll("log-badge-server", "log-badge-client", "log-badge-info", "log-badge-warn", "log-badge-error");
                    badge.getStyleClass().add(styleFn.apply(item));
                    setGraphic(badge);
                    setText(null);
                }
            }
        };
    }

    static String formatUser(JsonNode row) {
        String display = row.path("userDisplayName").asText("");
        String login = row.path("userLogin").asText("");
        String uid = row.path("reportedByUserId").asText("");
        if (!display.isBlank() && !login.isBlank()) {
            return display + " (@" + login + ")";
        }
        if (!login.isBlank()) return "@" + login;
        if (!uid.isBlank()) return "Użytkownik #" + uid;
        return "System";
    }

    static String friendlyEvent(String raw) {
        if (raw == null || raw.isBlank()) return "Zdarzenie";
        return switch (raw) {
            case "LOGIN" -> "Logowanie";
            case "LOGIN_FAILED" -> "Błąd logowania";
            case "LOGOUT" -> "Wylogowanie";
            case "REGISTER" -> "Rejestracja";
            case "SESSION_RESUME" -> "Wznowienie sesji";
            case "SESSION_RESUME_FAILED" -> "Błąd wznowienia sesji";
            case "CLIENT_CONNECTED" -> "Połączenie TCP";
            case "CLIENT_DISCONNECTED" -> "Rozłączenie";
            case "CONNECTION_RATE_LIMITED" -> "Limit połączeń IP";
            case "BID_PLACED" -> "Nowa oferta";
            case "AUCTION_PUBLISHED" -> "Publikacja aukcji";
            case "AUCTION_CANCELLED" -> "Anulowanie aukcji";
            case "ADMIN_CREATE_USER" -> "Nowe konto (admin)";
            case "ADMIN_USER_STATUS" -> "Status konta";
            case "RACE_SIMULATED" -> "Symulacja wyścigu";
            case "SERVER_STARTED" -> "Start serwera";
            case "SERVER_STOPPED" -> "Stop serwera";
            case "CLIENT_STARTED" -> "Start klienta";
            case "CONNECTED" -> "Klient połączony";
            case "COMMAND_RESULT" -> "Polecenie klienta";
            case "DEMO_AUCTIONS_STARTED" -> "Aukcje demo";
            case "LAN_DISCOVERY_UNAVAILABLE" -> "Sieć LAN UDP";
            default -> raw;
        };
    }

    private static String formatMessagePreview(JsonNode row) {
        String msg = row.path("message").asText("");
        if (row.hasNonNull("auctionNumber")) {
            String tag = "#" + row.path("auctionNumber").asLong();
            if (!msg.contains(tag)) {
                String title = row.path("auctionTitle").asText("");
                return msg + "  [Aukcja " + tag + (title.isBlank() ? "" : " · " + title) + "]";
            }
        }
        return msg;
    }

    private static Instant parseInstant(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try { return Instant.parse(raw); } catch (Exception e) { return null; }
    }

    private static String formatFullDate(String raw) {
        Instant inst = parseInstant(raw);
        return inst == null ? "" : FULL_DATE.format(inst);
    }

    private static VBox labelled(String name, javafx.scene.Node control) {
        Label l = new Label(name);
        l.getStyleClass().add("field-label");
        return new VBox(4, l, control);
    }

    private static Region spacer() {
        Region r = new Region();
        HBox.setHgrow(r, Priority.ALWAYS);
        return r;
    }
}
