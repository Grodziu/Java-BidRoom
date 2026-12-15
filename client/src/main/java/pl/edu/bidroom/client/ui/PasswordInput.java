package pl.edu.bidroom.client.ui;

import javafx.geometry.Pos;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.SVGPath;

final class PasswordInput extends HBox {
    private final PasswordField masked = new PasswordField();
    private final TextField plain = new TextField();

    PasswordInput(String id, String prompt) {
        masked.setId(id);
        masked.setPromptText(prompt);
        plain.setId(id+"Visible");
        plain.setPromptText(prompt);
        plain.textProperty().bindBidirectional(masked.textProperty());
        plain.setVisible(false);
        plain.managedProperty().bind(plain.visibleProperty());
        masked.visibleProperty().bind(plain.visibleProperty().not());
        masked.managedProperty().bind(masked.visibleProperty());

        SVGPath icon = new SVGPath();
        icon.getStyleClass().add("password-eye");
        ToggleButton reveal = new ToggleButton();
        reveal.setId(id+"Reveal");
        reveal.setGraphic(icon);
        reveal.setTooltip(new Tooltip());
        reveal.getStyleClass().add("password-reveal");
        setRevealIcon(reveal, icon, false);
        reveal.setOnAction(event -> {
            TextInputControl before = editingField();
            int anchor = before.getAnchor(), caret = before.getCaretPosition();
            boolean editing = before.isFocused();
            plain.setVisible(reveal.isSelected());
            editingField().selectRange(anchor,caret);
            if (editing) editingField().requestFocus();
            setRevealIcon(reveal, icon, reveal.isSelected());
        });

        StackPane fields = new StackPane(masked,plain);
        HBox.setHgrow(fields,Priority.ALWAYS);
        setAlignment(Pos.CENTER_LEFT);
        getStyleClass().add("password-input");
        getChildren().addAll(fields,reveal);
    }

    TextInputControl editingField() { return plain.isVisible() ? plain : masked; }
    String getText() { return masked.getText(); }
    void clear() { masked.clear(); }

    private static void setRevealIcon(ToggleButton button, SVGPath icon, boolean revealed) {
        icon.setContent(revealed
            ? "M3 3 L21 21 M10.6 10.6 A2 2 0 0 0 13.4 13.4 M8 5.9 A12 12 0 0 1 22 12 Q20.7 14.4 18.5 16 M15.7 18 Q12 19.7 8.3 18 Q4 16.4 2 12 Q3.4 9.5 5.4 7.9"
            : "M2 12 C7 3 17 3 22 12 C17 21 7 21 2 12 Z M15 12 A3 3 0 1 1 9 12 A3 3 0 1 1 15 12 Z");
        String label = revealed ? "Ukryj hasło" : "Pokaż hasło";
        button.setAccessibleText(label);
        button.getTooltip().setText(label);
    }
}
