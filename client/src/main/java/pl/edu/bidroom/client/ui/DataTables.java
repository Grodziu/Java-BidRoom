package pl.edu.bidroom.client.ui;

import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import java.util.function.Function;

final class DataTables {
    private DataTables() { }

    static <T> TableView<T> table(String id, String emptyText, double height) {
        TableView<T> table = new TableView<>();
        table.setId(id);
        table.setPrefHeight(height);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        Label empty = new Label(emptyText);
        empty.getStyleClass().add("subtitle");
        table.setPlaceholder(empty);
        return table;
    }

    static <T,V> TableColumn<T,V> column(TableView<T> table, String title, int width, Function<T,V> value) {
        TableColumn<T,V> column = new TableColumn<>(title);
        column.setCellValueFactory(row -> new ReadOnlyObjectWrapper<>(value.apply(row.getValue())));
        column.setPrefWidth(width);
        column.setReorderable(false);
        table.getColumns().add(column);
        return column;
    }

    static <T,V> void format(TableColumn<T,V> column, Function<V,String> text) {
        column.setCellFactory(ignored -> new TableCell<>() {
            @Override protected void updateItem(V value, boolean empty) {
                super.updateItem(value, empty);
                setText(empty ? null : text.apply(value));
            }
        });
    }
}
