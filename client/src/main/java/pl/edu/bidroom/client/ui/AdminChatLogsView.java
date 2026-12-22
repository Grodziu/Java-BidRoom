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
import pl.edu.bidroom.common.Models.User;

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

/** Live chat moderation log console for administrators with sender ban/unban actions and CSV/TXT export. */
final class AdminChatLogsView extends VBox {
    @FunctionalInterface
    interface ModerationHandler {
        void toggleUserStatus(long userId, String login, String displayName, boolean currentlyEnabled,
                              String defaultReason, Runnable onCompleted);
    }

    private static final int PAGE_SIZE = 25;
    private static final int MAX_EXPORT_ROWS = 5000;
    private static final long POLL_FALLBACK_NANOS = 3_500_000_000L;
    private static final long PUSH_DEBOUNCE_NANOS = 400_000_000L;
    private static final ZoneId ZONE = ZoneId.of("Europe/Warsaw");
    private static final DateTimeFormatter SHORT_DATE = DateTimeFormatter.ofPattern("dd.MM HH:mm:ss").withZone(ZONE);
    private static final DateTimeFormatter FULL_DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss").withZone(ZONE);
    private static final DateTimeFormatter FILE_DATE = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZONE);
    private static final DateTimeFormatter TIME_ONLY = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZONE);

    private final ClientGateway gateway;
    private final Stage stage;
    private final BiConsumer<String, Boolean> onMessage;
    private final ModerationHandler moderationHandler;

    private final ToggleButton liveToggle = new ToggleButton("● Na żywo");
    private final Label liveStatus = new Label("");
    private final Button exportCsvBtn = new Button("Pobierz .csv");
    private final Button exportTxtBtn = new Button("Pobierz .txt");

    private final TextField searchField = new TextField();
    private final ComboBox<String> scopeBox = new ComboBox<>();
    private final TextField userField = new TextField();
    private final TextField auctionField = new TextField();

    private final TableView<JsonNode> table;
    private final Button prevBtn = new Button("‹ Poprzednia");
    private final Button nextBtn = new Button("Następna ›");
    private final Label rangeLabel = new Label("");
    private final Label errorLabel = new Label("");

    private final VBox detailCard = new VBox(8);
    private final FlowPane detailMeta = new FlowPane(8, 6);
    private final TextArea detailBody = new TextArea();
    private final Label detailEmpty = new Label("Kliknij dowolną wiadomość w tabeli, aby zobaczyć pełny kontekst oraz móc zablokować lub odblokować nadawcę.");
    private final Button copyBtn = new Button("Kopiuj wiadomość");
    private final Button banToggleBtn = new Button("Zablokuj nadawcę");

    private final Deque<Integer> previousOffsets = new ArrayDeque<>();
    private PauseTransition searchDebounce;
    private boolean loading;
    private boolean exporting;
    private boolean hasMore;
    private int offset;
    private int nextOffset;
    private long revision;
    private long lastFetchNanos;
    private String lastSignature = "";

    AdminChatLogsView(ClientGateway gateway, Stage stage, BiConsumer<String, Boolean> onMessage,
                      ModerationHandler moderationHandler) {
        this.gateway = gateway;
        this.stage = stage;
        this.onMessage = onMessage;
        this.moderationHandler = moderationHandler;

        setSpacing(12);
        setMinWidth(0);

        liveToggle.setId("chatLogsLiveToggle");
        liveToggle.setSelected(true);
        liveToggle.getStyleClass().addAll("secondary", "logs-live-toggle");
        liveToggle.setTooltip(new Tooltip("Automatycznie odświeżaj logi czatu, gdy pojawi się nowa wiadomość"));
        liveToggle.setOnAction(e -> {
            boolean on = liveToggle.isSelected();
            liveToggle.setText(on ? "● Na żywo" : "⏸ Wstrzymano");
            if (on && offset == 0) load(0, true);
            updateLiveStatus();
        });

        Button refreshBtn = new Button("Odśwież");
        refreshBtn.setId("chatLogsRefresh");
        refreshBtn.getStyleClass().add("secondary");
        refreshBtn.setOnAction(e -> load(offset, false));

        Button clearBtn = new Button("Wyczyść filtry");
        clearBtn.setId("chatLogsClear");
        clearBtn.getStyleClass().add("secondary");
        clearBtn.setOnAction(e -> clearFilters());

        exportCsvBtn.setId("chatLogsExportCsv");
        exportCsvBtn.getStyleClass().add("secondary");
        exportCsvBtn.setTooltip(new Tooltip("Pobierz przefiltrowane wiadomości czatu jako CSV (Excel UTF-8)"));
        exportCsvBtn.setOnAction(e -> exportChatLogs(true));

        exportTxtBtn.setId("chatLogsExportTxt");
        exportTxtBtn.getStyleClass().add("secondary");
        exportTxtBtn.setTooltip(new Tooltip("Pobierz przefiltrowane wiadomości czatu jako raport tekstowy .txt"));
        exportTxtBtn.setOnAction(e -> exportChatLogs(false));

        liveStatus.setId("chatLogsLiveStatus");
        liveStatus.getStyleClass().add("card-caption");

        FlowPane topBar = new FlowPane(8, 8, liveToggle, refreshBtn, clearBtn, exportCsvBtn, exportTxtBtn, liveStatus);
        topBar.setAlignment(Pos.CENTER_LEFT);
        topBar.setRowValignment(VPos.CENTER);

        searchField.setId("chatLogsSearch");
        searchField.setPromptText("Szukaj w treści wiadomości…");
        searchField.setPrefColumnCount(22);
        searchField.textProperty().addListener((o, ov, nv) -> scheduleSearch());

        scopeBox.getItems().addAll("Wszystkie czaty", "Czat ogólny", "Prywatne (PW)", "Czat aukcji");
        scopeBox.getSelectionModel().selectFirst();
        scopeBox.setOnAction(e -> applyFilters());

        userField.setId("chatLogsUser");
        userField.setPromptText("ID lub login…");
        userField.setPrefColumnCount(11);
        userField.setOnAction(e -> applyFilters());

        auctionField.setId("chatLogsAuction");
        auctionField.setPromptText("#nr lub UUID");
        auctionField.setPrefColumnCount(11);
        auctionField.setOnAction(e -> applyFilters());

        Button filterBtn = new Button("Filtruj");
        filterBtn.setId("chatLogsFilter");
        filterBtn.getStyleClass().add("secondary");
        filterBtn.setOnAction(e -> applyFilters());

        FlowPane filters = new FlowPane(10, 8,
            labelled("Treść", searchField),
            labelled("Zakres", scopeBox),
            labelled("Użytkownik", userField),
            labelled("Aukcja", auctionField),
            filterBtn
        );
        filters.setRowValignment(VPos.BOTTOM);

        table = DataTables.<JsonNode>table("chatLogTable", "Brak wiadomości czatu pasujących do filtrów.", 280);

        TableColumn<JsonNode, Instant> timeCol = new TableColumn<>("Czas (Warszawa)");
        timeCol.setPrefWidth(134);
        timeCol.setMinWidth(120);
        timeCol.setSortable(false);
        timeCol.setCellValueFactory(d -> new SimpleObjectProperty<>(parseInstant(d.getValue().path("createdAt").asText(""))));
        timeCol.setCellFactory(c -> new TableCell<>() {
            @Override protected void updateItem(Instant item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? "" : SHORT_DATE.format(item));
                getStyleClass().remove("mono-cell");
                if (!empty && item != null) getStyleClass().add("mono-cell");
            }
        });

        TableColumn<JsonNode, JsonNode> scopeCol = new TableColumn<>("Zakres");
        scopeCol.setPrefWidth(102);
        scopeCol.setMinWidth(96);
        scopeCol.setSortable(false);
        scopeCol.setCellValueFactory(d -> new SimpleObjectProperty<>(d.getValue()));
        scopeCol.setCellFactory(c -> new TableCell<>() {
            private final Label badge = new Label();
            {
                badge.getStyleClass().add("log-badge");
                badge.setMinWidth(Region.USE_PREF_SIZE);
            }
            @Override protected void updateItem(JsonNode row, boolean empty) {
                super.updateItem(row, empty);
                if (empty || row == null) {
                    setGraphic(null);
                    setText(null);
                } else {
                    String kind = row.path("scope").asText("GLOBAL");
                    badge.setText(scopeBadgeText(row));
                    badge.getStyleClass().removeAll("log-badge-server", "log-badge-client", "log-badge-warn");
                    badge.getStyleClass().add(switch (kind) {
                        case "DIRECT" -> "log-badge-client";
                        case "AUCTION" -> "log-badge-warn";
                        default -> "log-badge-server";
                    });
                    setGraphic(badge);
                    setText(null);
                }
            }
        });

        TableColumn<JsonNode, String> senderCol = new TableColumn<>("Nadawca");
        senderCol.setPrefWidth(164);
        senderCol.setMinWidth(130);
        senderCol.setSortable(false);
        senderCol.setCellValueFactory(d -> new SimpleStringProperty(formatSender(d.getValue())));

        TableColumn<JsonNode, String> targetCol = new TableColumn<>("Odbiorca / Aukcja");
        targetCol.setPrefWidth(168);
        targetCol.setMinWidth(130);
        targetCol.setSortable(false);
        targetCol.setCellValueFactory(d -> new SimpleStringProperty(formatTarget(d.getValue())));

        TableColumn<JsonNode, String> bodyCol = new TableColumn<>("Treść wiadomości");
        bodyCol.setPrefWidth(320);
        bodyCol.setMinWidth(200);
        bodyCol.setSortable(false);
        bodyCol.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().path("body").asText("")));
        bodyCol.setCellFactory(c -> new TableCell<>() {
            @Override protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? "" : item);
                getStyleClass().remove("chat-log-body-cell");
                if (!empty && item != null) getStyleClass().add("chat-log-body-cell");
            }
        });

        TableColumn<JsonNode, Boolean> statusCol = new TableColumn<>("Konto");
        statusCol.setPrefWidth(104);
        statusCol.setMinWidth(98);
        statusCol.setSortable(false);
        statusCol.setCellValueFactory(d -> new SimpleObjectProperty<>(d.getValue().path("senderEnabled").asBoolean(true)));
        statusCol.setCellFactory(c -> new TableCell<>() {
            private final Label badge = new Label();
            {
                badge.getStyleClass().add("log-badge");
                badge.setMinWidth(Region.USE_PREF_SIZE);
            }
            @Override protected void updateItem(Boolean enabled, boolean empty) {
                super.updateItem(enabled, empty);
                if (empty || enabled == null) {
                    setGraphic(null);
                    setText(null);
                } else {
                    badge.setText(enabled ? "Aktywne" : "Zablokowane");
                    badge.getStyleClass().removeAll("log-badge-info", "log-badge-error");
                    badge.getStyleClass().add(enabled ? "log-badge-info" : "log-badge-error");
                    setGraphic(badge);
                    setText(null);
                }
            }
        });

        table.getColumns().setAll(List.of(timeCol, scopeCol, senderCol, targetCol, bodyCol, statusCol));
        table.getSelectionModel().selectedItemProperty().addListener((obs, o, n) -> showDetail(n));

        prevBtn.setId("chatLogTablePrevious");
        nextBtn.setId("chatLogTableNext");
        prevBtn.getStyleClass().add("secondary");
        nextBtn.getStyleClass().add("secondary");
        prevBtn.setOnAction(e -> {
            if (previousOffsets.isEmpty()) return;
            load(previousOffsets.pop(), false);
        });
        nextBtn.setOnAction(e -> {
            if (!hasMore) return;
            previousOffsets.push(offset);
            load(nextOffset, false);
        });

        rangeLabel.getStyleClass().add("subtitle");
        errorLabel.setWrapText(true);
        errorLabel.getStyleClass().add("error");
        errorLabel.visibleProperty().bind(errorLabel.textProperty().isNotEmpty());
        errorLabel.managedProperty().bind(errorLabel.visibleProperty());

        HBox navRow = new HBox(10, prevBtn, nextBtn, rangeLabel);
        navRow.setAlignment(Pos.CENTER_LEFT);

        // Moderation & detail card
        detailCard.setId("chatLogModerationCard");
        detailCard.getStyleClass().addAll("card", "log-detail-card");
        Label detailHeading = new Label("Moderacja wybranej wiadomości");
        detailHeading.getStyleClass().add("chat-dock-title");

        copyBtn.setId("chatLogCopy");
        copyBtn.getStyleClass().addAll("secondary", "right-chat-action");
        copyBtn.setDisable(true);
        copyBtn.setOnAction(e -> copySelected());

        banToggleBtn.setId("chatLogBanSender");
        banToggleBtn.getStyleClass().add("danger");
        banToggleBtn.setDisable(true);
        banToggleBtn.setOnAction(e -> moderateSelectedSender());

        HBox detailHeader = new HBox(8, detailHeading, spacer(), copyBtn, banToggleBtn);
        detailHeader.setAlignment(Pos.CENTER_LEFT);

        detailEmpty.getStyleClass().add("subtitle");
        detailEmpty.setWrapText(true);

        detailBody.setEditable(false);
        detailBody.setWrapText(true);
        detailBody.setPrefRowCount(2);
        detailBody.setMaxHeight(82);
        detailBody.getStyleClass().addAll("log-detail-message", "chat-input");
        detailBody.setVisible(false);
        detailBody.setManaged(false);
        detailMeta.setVisible(false);
        detailMeta.setManaged(false);

        detailCard.getChildren().addAll(detailHeader, detailEmpty, detailMeta, detailBody);

        Label subtitle = new Label("Pełna historia wiadomości z czatu ogólnego, rozmów prywatnych i czatów aukcji — z możliwością natychmiastowego zablokowania nadawcy.");
        subtitle.getStyleClass().add("subtitle");
        subtitle.setWrapText(true);

        getChildren().addAll(subtitle, topBar, filters, table, navRow, errorLabel, detailCard);
        updateNavigation();
        applyFilters();
    }

    void tick() {
        if (!gateway.online() || loading || exporting || !liveToggle.isSelected() || offset != 0) return;
        long now = System.nanoTime();
        boolean pushed = gateway.pollAdminChatLogsDirty();
        if (pushed && now - lastFetchNanos >= PUSH_DEBOUNCE_NANOS) {
            load(0, true);
        } else if (now - lastFetchNanos >= POLL_FALLBACK_NANOS) {
            load(0, true);
        }
    }

    void refreshNow() {
        load(offset, false);
    }

    void dispose() {
        if (searchDebounce != null) searchDebounce.stop();
    }

    private void scheduleSearch() {
        if (searchDebounce != null) searchDebounce.stop();
        searchDebounce = new PauseTransition(Duration.millis(280));
        searchDebounce.setOnFinished(e -> applyFilters());
        searchDebounce.play();
    }

    private void clearFilters() {
        searchField.clear();
        scopeBox.getSelectionModel().selectFirst();
        userField.clear();
        auctionField.clear();
        applyFilters();
    }

    private void applyFilters() {
        previousOffsets.clear();
        offset = 0;
        hasMore = false;
        load(0, false);
    }

    private Map<String, Object> buildFilterParams() {
        Map<String, Object> params = new HashMap<>();
        String scope = switch (scopeBox.getSelectionModel().getSelectedIndex()) {
            case 1 -> "GLOBAL";
            case 2 -> "DIRECT";
            case 3 -> "AUCTION";
            default -> "";
        };
        if (!scope.isEmpty()) params.put("scope", scope);
        if (!searchField.getText().isBlank()) params.put("query", searchField.getText().strip());
        if (!userField.getText().isBlank()) params.put("user", userField.getText().strip());
        if (!auctionField.getText().isBlank()) params.put("auction", auctionField.getText().strip());
        return params;
    }

    private void load(int targetOffset, boolean silent) {
        if (!gateway.online()) return;
        Map<String, Object> params = buildFilterParams();
        params.put("offset", targetOffset);
        params.put("pageSize", PAGE_SIZE);

        long req = ++revision;
        loading = true;
        lastFetchNanos = System.nanoTime();
        if (!silent) {
            errorLabel.setText("");
            updateNavigation();
        }

        gateway.submit(() -> gateway.request("ADMIN_GET_CHAT_LOGS", params), (result, failure) -> Platform.runLater(() -> {
            if (req != revision || getScene() == null) return;
            loading = false;
            if (failure != null) {
                if (!silent) {
                    errorLabel.setText(failure.getMessage() == null ? "Nie udało się pobrać logów czatu." : failure.getMessage());
                }
                updateNavigation();
                return;
            }
            errorLabel.setText("");
            offset = targetOffset;
            hasMore = result.path("hasMore").asBoolean();
            nextOffset = result.path("nextOffset").asInt();

            List<JsonNode> items = result.path("items").valueStream().toList();
            String sig = signature(items);
            if (!silent || !sig.equals(lastSignature)) {
                lastSignature = sig;
                JsonNode prevSel = table.getSelectionModel().getSelectedItem();
                long prevId = prevSel == null ? -1 : prevSel.path("id").asLong(-1);
                table.getItems().setAll(items);
                if (prevId > 0) {
                    for (int i = 0; i < items.size(); i++) {
                        if (items.get(i).path("id").asLong(-1) == prevId) {
                            table.getSelectionModel().select(i);
                            showDetail(items.get(i));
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

    private void moderateSelectedSender() {
        JsonNode row = table.getSelectionModel().getSelectedItem();
        if (row == null || moderationHandler == null) return;
        long senderId = row.path("senderId").asLong();
        String senderLogin = row.path("senderLogin").asText("");
        String senderName = row.path("senderName").asText("");
        boolean enabled = row.path("senderEnabled").asBoolean(true);
        long msgId = row.path("id").asLong();
        String defaultReason = enabled
            ? "Naruszenie zasad czatu (wiadomość #" + msgId + ")"
            : "Zdjęcie blokady po weryfikacji czatu";
        moderationHandler.toggleUserStatus(senderId, senderLogin, senderName, enabled, defaultReason, () -> {
            lastSignature = "";
            load(offset, false);
        });
    }

    private void exportChatLogs(boolean asCsv) {
        if (exporting || !gateway.online()) return;
        FileChooser chooser = new FileChooser();
        chooser.setTitle(asCsv ? "Zapisz logi czatu jako CSV" : "Zapisz logi czatu jako raport TXT");
        String stamp = FILE_DATE.format(Instant.now());
        chooser.setInitialFileName("bidroom-logi-czatu-" + stamp + (asCsv ? ".csv" : ".txt"));
        chooser.getExtensionFilters().add(asCsv
            ? new FileChooser.ExtensionFilter("Plik CSV (Excel UTF-8)", "*.csv")
            : new FileChooser.ExtensionFilter("Raport tekstowy (.txt)", "*.txt"));
        File file = chooser.showSaveDialog(stage);
        if (file == null) return;

        exporting = true;
        exportCsvBtn.setDisable(true);
        exportTxtBtn.setDisable(true);
        Map<String, Object> baseParams = buildFilterParams();
        String summary = describeActiveFilters();
        onMessage.accept("Pobieranie logów czatu do eksportu…", false);

        gateway.submit(() -> {
            List<JsonNode> all = new ArrayList<>();
            int curOffset = 0;
            while (all.size() < MAX_EXPORT_ROWS) {
                Map<String, Object> req = new HashMap<>(baseParams);
                req.put("offset", curOffset);
                req.put("pageSize", 100);
                JsonNode res = gateway.request("ADMIN_GET_CHAT_LOGS", req);
                List<JsonNode> chunk = res.path("items").valueStream().toList();
                all.addAll(chunk);
                if (!res.path("hasMore").asBoolean() || chunk.isEmpty()) break;
                curOffset = res.path("nextOffset").asInt();
            }
            String out = asCsv
                ? CsvExporter.chatLogsCsv(all, AdminChatLogsView::formatFullDate, AdminChatLogsView::scopeLabel, AdminChatLogsView::formatTarget)
                : CsvExporter.chatLogsText(all, FULL_DATE.format(Instant.now()), summary,
                    AdminChatLogsView::formatFullDate, AdminChatLogsView::scopeLabel, AdminChatLogsView::formatTarget);
            CsvExporter.write(file.toPath(), out);
            return all.size();
        }, (count, error) -> Platform.runLater(() -> {
            exporting = false;
            exportCsvBtn.setDisable(false);
            exportTxtBtn.setDisable(false);
            if (error != null) {
                onMessage.accept("Nie udało się zapisać logów czatu: " + (error.getMessage() == null ? "błąd" : error.getMessage()), true);
                return;
            }
            onMessage.accept("Zapisano logi czatu (" + count + " wiadomości): " + file.getName(), false);
        }));
    }

    private void showDetail(JsonNode row) {
        if (row == null) {
            detailEmpty.setVisible(true);
            detailEmpty.setManaged(true);
            detailMeta.setVisible(false);
            detailMeta.setManaged(false);
            detailBody.setVisible(false);
            detailBody.setManaged(false);
            copyBtn.setDisable(true);
            banToggleBtn.setDisable(true);
            banToggleBtn.setText("Zablokuj nadawcę");
            return;
        }
        detailEmpty.setVisible(false);
        detailEmpty.setManaged(false);
        detailMeta.setVisible(true);
        detailMeta.setManaged(true);
        detailBody.setVisible(true);
        detailBody.setManaged(true);
        copyBtn.setDisable(false);

        detailMeta.getChildren().clear();
        addMetaChip("ID", "#" + row.path("id").asLong());
        addMetaChip("Czas", formatFullDate(row.path("createdAt").asText("")));
        addMetaChip("Zakres", scopeLabel(row));
        addMetaChip("Nadawca", formatSender(row) + " (ID #" + row.path("senderId").asLong() + ")");
        addMetaChip("Odbiorca / Aukcja", formatTarget(row));
        boolean enabled = row.path("senderEnabled").asBoolean(true);
        addMetaChip("Status nadawcy", enabled ? "Aktywne" : "Zablokowane");

        detailBody.setText(row.path("body").asText(""));

        User me = gateway.user();
        long senderId = row.path("senderId").asLong();
        boolean isSelf = me != null && me.id().equals(senderId);
        banToggleBtn.setDisable(isSelf);
        banToggleBtn.getStyleClass().removeAll("danger", "secondary");
        if (enabled) {
            banToggleBtn.setText("Zablokuj nadawcę");
            banToggleBtn.getStyleClass().add("danger");
            banToggleBtn.setTooltip(new Tooltip(isSelf ? "Nie możesz zablokować własnego konta" : "Zablokuj konto nadawcy i natychmiast wyloguj jego sesję"));
        } else {
            banToggleBtn.setText("Odblokuj nadawcę");
            banToggleBtn.getStyleClass().add("secondary");
            banToggleBtn.setTooltip(new Tooltip("Przywróć dostęp do konta nadawcy"));
        }
    }

    private void copySelected() {
        JsonNode row = table.getSelectionModel().getSelectedItem();
        if (row == null) return;
        String text = CsvExporter.chatLogsText(List.of(row), FULL_DATE.format(Instant.now()), "Pojedyncza wiadomość",
            AdminChatLogsView::formatFullDate, AdminChatLogsView::scopeLabel, AdminChatLogsView::formatTarget);
        ClipboardContent content = new ClipboardContent();
        content.putString(text);
        Clipboard.getSystemClipboard().setContent(content);
        onMessage.accept("Skopiowano wiadomość z logów czatu do schowka.", false);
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
            : count == 0 ? "Brak wiadomości"
            : "Wiersze " + (offset + 1) + "–" + (offset + count));
    }

    private void updateLiveStatus() {
        if (!liveToggle.isSelected()) {
            liveStatus.setText("Podgląd wstrzymany");
        } else if (offset > 0) {
            liveStatus.setText("Na żywo wstrzymane na dalszej stronie (wróć na str. 1)");
        } else {
            liveStatus.setText("Zaktualizowano " + TIME_ONLY.format(Instant.now()));
        }
    }

    private String describeActiveFilters() {
        List<String> parts = new ArrayList<>();
        if (scopeBox.getSelectionModel().getSelectedIndex() > 0) parts.add("zakres=" + scopeBox.getValue());
        if (!searchField.getText().isBlank()) parts.add("treść=\"" + searchField.getText().strip() + "\"");
        if (!userField.getText().isBlank()) parts.add("użytkownik=" + userField.getText().strip());
        if (!auctionField.getText().isBlank()) parts.add("aukcja=" + auctionField.getText().strip());
        return parts.isEmpty() ? "brak (wszystkie wiadomości)" : String.join(", ", parts);
    }

    private static String signature(List<JsonNode> items) {
        if (items.isEmpty()) return "0";
        StringBuilder sb = new StringBuilder().append(items.size()).append('|');
        sb.append(items.getFirst().path("id").asLong()).append('|').append(items.getLast().path("id").asLong()).append('|');
        for (JsonNode n : items) sb.append(n.path("senderEnabled").asBoolean(true) ? '1' : '0');
        return sb.toString();
    }

    static String scopeBadgeText(JsonNode row) {
        String kind = row.path("scope").asText("GLOBAL");
        return switch (kind) {
            case "DIRECT" -> "PRYWATNY";
            case "AUCTION" -> row.hasNonNull("auctionNumber") ? "AUKCJA #" + row.path("auctionNumber").asLong() : "AUKCJA";
            default -> "OGÓLNY";
        };
    }

    static String scopeLabel(JsonNode row) {
        return switch (row.path("scope").asText("GLOBAL")) {
            case "DIRECT" -> "Prywatny (PW)";
            case "AUCTION" -> row.hasNonNull("auctionNumber") ? "Aukcja #" + row.path("auctionNumber").asLong() : "Czat aukcji";
            default -> "Czat ogólny";
        };
    }

    static String formatSender(JsonNode row) {
        String name = row.path("senderName").asText("");
        String login = row.path("senderLogin").asText("");
        if (!name.isBlank() && !login.isBlank()) return name + " (@" + login + ")";
        if (!login.isBlank()) return "@" + login;
        return "Użytkownik #" + row.path("senderId").asLong();
    }

    static String formatTarget(JsonNode row) {
        String kind = row.path("scope").asText("GLOBAL");
        if ("DIRECT".equals(kind)) {
            String name = row.path("recipientName").asText("");
            String login = row.path("recipientLogin").asText("");
            if (!name.isBlank() && !login.isBlank()) return "→ " + name + " (@" + login + ")";
            return "→ Użytkownik #" + row.path("recipientId").asLong();
        }
        if ("AUCTION".equals(kind)) {
            if (row.hasNonNull("auctionNumber")) {
                String title = row.path("auctionTitle").asText("");
                return "Aukcja #" + row.path("auctionNumber").asLong() + (title.isBlank() ? "" : " · " + title);
            }
            return "Aukcja " + row.path("auctionId").asText("");
        }
        return "Wszyscy użytkownicy";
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
