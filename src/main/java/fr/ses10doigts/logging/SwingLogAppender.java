package fr.ses10doigts.logging;

import ch.qos.logback.classic.PatternLayout;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;

/**
 * Appender Logback qui duplique les logs vers la fenêtre systray.
 */
public class SwingLogAppender extends AppenderBase<ILoggingEvent> {

    private PatternLayout layout;

    @Override
    public void start() {
        layout = new PatternLayout();
        layout.setContext(getContext());
        String pattern = "%d{yyyy/MM/dd HH:mm:ss} %-5level [%thread] %logger{36} - %msg%n";
        layout.setPattern(pattern);
        layout.start();
        super.start();
    }

    @Override
    protected void append(ILoggingEvent eventObject) {
        if (layout == null) {
            return;
        }
        LogWindowSink.append(layout.doLayout(eventObject).stripTrailing());
    }
}
