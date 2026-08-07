package fr.ses10doigts.logging;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Consumer;

/**
 * Pont léger entre Logback et la fenêtre Swing.
 * Tamponne les premières lignes tant que la fenêtre n'est pas encore branchée.
 */
public final class LogWindowSink {

    private static final int MAX_BUFFERED_LINES = 500;

    private static final Object LOCK = new Object();
    private static final Deque<String> BUFFER = new ArrayDeque<>();

    private static Consumer<String> consumer;

    private LogWindowSink() {
    }

    public static void setConsumer(Consumer<String> targetConsumer) {
        List<String> bufferedLines;
        synchronized (LOCK) {
            consumer = targetConsumer;
            bufferedLines = new ArrayList<>(BUFFER);
            BUFFER.clear();
        }

        if (targetConsumer != null) {
            bufferedLines.forEach(targetConsumer);
        }
    }

    public static void append(String line) {
        Consumer<String> targetConsumer;
        synchronized (LOCK) {
            targetConsumer = consumer;
            if (targetConsumer == null) {
                if (BUFFER.size() >= MAX_BUFFERED_LINES) {
                    BUFFER.removeFirst();
                }
                BUFFER.addLast(line);
                return;
            }
        }
        targetConsumer.accept(line);
    }
}
