package pl.edu.bidroom.client.ui;

import com.fasterxml.jackson.databind.JsonNode;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import pl.edu.bidroom.client.ClientGateway;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Paginates a server-ordered table without reordering individual pages in JavaFX. */
final class AdminTable<T> extends VBox {
    private static final int PAGE_SIZE = 20;

    private final ClientGateway gateway;
    private final String operation;
    private final TableView<T> table;
    private final Function<JsonNode,T> decode;
    private final Button previous = new Button("‹ Poprzednia");
    private final Button next = new Button("Następna ›");
    private final Label range = new Label();
    private final Label error = new Label();
    private final Deque<Integer> previousOffsets = new ArrayDeque<>();
    private Map<String,Object> filters = Map.of();
    private String order;
    private boolean descending, adjustingSort, loading, hasMore;
    private int offset, nextOffset;
    private long revision;

    AdminTable(ClientGateway gateway, String operation, TableView<T> table, Function<JsonNode,T> decode,
               Map<TableColumn<T,?>,String> orders, TableColumn<T,?> initialColumn, boolean initialDescending) {
        this.gateway = gateway;
        this.operation = operation;
        this.table = table;
        this.decode = decode;
        order = orders.get(initialColumn);
        descending = initialDescending;
        TableColumn.SortType initialType = initialDescending ? TableColumn.SortType.DESCENDING : TableColumn.SortType.ASCENDING;
        initialColumn.setSortType(initialType);
        table.getSortOrder().setAll(List.of(initialColumn));
        table.getColumns().forEach(column -> column.setSortable(orders.containsKey(column)));
        table.setSortPolicy(source -> {
            if (adjustingSort) return true;
            var columns = source.getSortOrder();
            TableColumn<T,?> selected = columns.isEmpty() ? initialColumn : columns.getLast();
            adjustingSort = true;
            if (columns.isEmpty()) initialColumn.setSortType(initialType);
            if (columns.size()!=1) columns.setAll(List.of(selected));
            adjustingSort = false;
            order = orders.get(selected);
            descending = selected.getSortType()==TableColumn.SortType.DESCENDING;
            if (getScene()!=null) search(filters);
            return true;
        });

        previous.setId(table.getId()+"Previous");
        next.setId(table.getId()+"Next");
        previous.getStyleClass().add("secondary");
        next.getStyleClass().add("secondary");
        previous.setOnAction(event -> load(previousOffsets.peek(), () -> previousOffsets.pop()));
        next.setOnAction(event -> {
            int current = offset;
            load(nextOffset, () -> previousOffsets.push(current));
        });
        error.setWrapText(true);
        error.getStyleClass().add("error");
        error.visibleProperty().bind(error.textProperty().isNotEmpty());
        error.managedProperty().bind(error.visibleProperty());
        range.getStyleClass().add("subtitle");
        HBox navigation = new HBox(10, previous, next, range);
        navigation.setAlignment(Pos.CENTER_LEFT);
        setSpacing(10);
        getChildren().addAll(table, navigation, error);
        updateNavigation();
    }

    void search(Map<String,Object> values) {
        filters = Map.copyOf(values);
        previousOffsets.clear();
        hasMore = false;
        offset = 0;
        table.getItems().clear();
        load(offset, () -> {});
    }

    void reload() { load(offset, () -> {}); }

    private void load(int target, Runnable onLoaded) {
        var params = new HashMap<>(filters);
        params.put("offset",target);
        params.put("pageSize",PAGE_SIZE);
        params.put("orderBy",order);
        params.put("descending",descending);
        long request = ++revision;
        error.setText("");
        loading = true;
        updateNavigation();
        gateway.submit(() -> gateway.request(operation,params),(result,failure) -> Platform.runLater(() -> {
            if (request!=revision || getScene()==null) return;
            loading = false;
            if (failure!=null) {
                error.setText(failure.getMessage()==null ? "Nie udało się pobrać danych. Użyj filtra, aby ponowić." : failure.getMessage());
                updateNavigation();
                return;
            }
            if (result.hasNonNull("asOf")) {
                // Keep one log time window across pages even while new diagnostics arrive.
                var pinned = new HashMap<>(filters);
                pinned.put("to",result.get("asOf").asText());
                filters = Map.copyOf(pinned);
            }
            onLoaded.run();
            offset = target;
            hasMore = result.path("hasMore").asBoolean();
            nextOffset = result.path("nextOffset").asInt();
            table.getItems().setAll(result.path("items").valueStream().map(decode).toList());
            table.scrollTo(0);
            updateNavigation();
        }));
    }

    private void updateNavigation() {
        previous.setDisable(loading || previousOffsets.isEmpty());
        next.setDisable(loading || !hasMore);
        int count = table.getItems().size();
        range.setText(loading ? "Pobieranie…" : count==0 ? "" : "Wiersze "+(offset+1)+"–"+(offset+count));
    }
}
