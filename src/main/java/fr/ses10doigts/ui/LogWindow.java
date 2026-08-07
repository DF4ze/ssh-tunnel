package fr.ses10doigts.ui;

import org.springframework.stereotype.Component;

import javax.swing.*;
import javax.swing.text.DefaultCaret;
import javax.swing.text.Document;
import java.awt.*;

/**
 * Fenêtre de logs Swing, accessible via le systray.
 */
@Component
public class LogWindow {

    private static final int MAX_TEXT_LENGTH = 200_000;

    private final JFrame frame;
    private final JTextArea textArea;

    public LogWindow() {
        frame = new JFrame("SSH Tunnel Gateway - Logs");
        frame.setSize(700, 450);
        frame.setDefaultCloseOperation(JFrame.HIDE_ON_CLOSE);

        textArea = new JTextArea();
        textArea.setEditable(false);
        textArea.setFont(new Font("Consolas", Font.PLAIN, 12));

        JScrollPane scrollPane = new JScrollPane(textArea);
        frame.add(scrollPane);

        DefaultCaret caret = (DefaultCaret) textArea.getCaret();
        caret.setUpdatePolicy(DefaultCaret.ALWAYS_UPDATE);
    }

    public void showWindow() {
        SwingUtilities.invokeLater(() -> frame.setVisible(true));
    }

    public void appendLogLine(String message) {
        SwingUtilities.invokeLater(() -> {
            textArea.append(message + "\n");
            trimIfNeeded();
        });
    }

    private void trimIfNeeded() {
        Document document = textArea.getDocument();
        int extraChars = document.getLength() - MAX_TEXT_LENGTH;
        if (extraChars <= 0) {
            return;
        }

        try {
            document.remove(0, extraChars);
        } catch (Exception ignored) {
            // Ne pas casser l'affichage des logs sur un échec ponctuel de trim.
        }
    }
}
