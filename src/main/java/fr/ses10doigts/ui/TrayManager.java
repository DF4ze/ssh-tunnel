package fr.ses10doigts.ui;

import fr.ses10doigts.config.GatewayProperties;
import fr.ses10doigts.logging.LogWindowSink;
import fr.ses10doigts.model.TunnelConfig;
import fr.ses10doigts.service.MaintenanceService;
import fr.ses10doigts.service.SshConnectionManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Gestion de l'icône systray Windows.
 */
@Component
public class TrayManager {

    private static final Logger log = LoggerFactory.getLogger(TrayManager.class);

    /** La systray pilote uniquement l'hôte historique (VPS) — pas encore multi-hôtes. */
    private static final String HOST = SshConnectionManager.DEFAULT_HOST;

    private final SshConnectionManager connectionManager;
    private final LogWindow logWindow;
    private final GatewayProperties gatewayProperties;

    private TrayIcon trayIcon;
    private final PopupMenu popupMenu = new PopupMenu();
    private final Menu tunnelsMenu = new Menu("Tunnels");

    private Image iconGreen;
    private Image iconRed;

    public TrayManager(SshConnectionManager connectionManager, MaintenanceService maintenanceService,
                       LogWindow logWindow, GatewayProperties gatewayProperties) {
        this.connectionManager = connectionManager;
        this.logWindow = logWindow;
        this.gatewayProperties = gatewayProperties;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void init() {
        LogWindowSink.setConsumer(logWindow::appendLogLine);

        if (!SystemTray.isSupported()) {
            System.err.println("SystemTray non supporte");
            return;
        }

        Image iconDefault = loadImage("/icon.png");
        iconGreen = loadImage("/icon-green.png");
        iconRed = loadImage("/icon-red.png");

        trayIcon = new TrayIcon(
                iconDefault != null ? iconDefault : new java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB),
                "SSH Tunnel Gateway"
        );
        trayIcon.setImageAutoSize(true);

        popupMenu.add(tunnelsMenu);

        MenuItem logsItem = new MenuItem("Afficher les logs");
        logsItem.addActionListener(e -> logWindow.showWindow());
        popupMenu.add(logsItem);

        MenuItem disconnectItem = new MenuItem("Deconnecter");
        disconnectItem.addActionListener(e -> {
            log.info("Deconnexion manuelle demandee depuis la systray.");
            connectionManager.disconnect(HOST);
            updateStatus();
        });
        popupMenu.add(disconnectItem);

        MenuItem reconnectItem = new MenuItem("Reconnecter");
        reconnectItem.addActionListener(e -> {
            log.info("Reconnexion manuelle demandee depuis la systray.");
            connectionManager.reconnect(HOST);
        });
        popupMenu.add(reconnectItem);

        MenuItem restartTorItem = new MenuItem("Restart Tor");
        restartTorItem.addActionListener(e -> {
            log.info("Redemarrage de Tor demande depuis la systray.");
            new Thread(() -> {
                try {
                    String sudoPassword = connectionManager.getConfig(HOST).getSudoPassword();
                    String result = connectionManager.executeCommand(HOST, "systemctl restart tor", sudoPassword);
                    log.info("Tor redemarre. {}", result.isEmpty() ? "OK" : result);
                } catch (Exception ex) {
                    log.error("Erreur pendant le redemarrage de Tor : {}", ex.getMessage());
                }
            }, "tray-restart-tor").start();
        });
        popupMenu.add(restartTorItem);

        popupMenu.addSeparator();

        MenuItem restartGatewayItem = new MenuItem("Redemarrer le gateway");
        restartGatewayItem.addActionListener(e -> {
            log.info("Redemarrage du gateway demande via systray.");
            try {
                Path trigger = Path.of(gatewayProperties.getRestartTriggerPath());
                Files.writeString(trigger, "restart requested at " + LocalDateTime.now(), StandardCharsets.UTF_8);
                log.info("Trigger de redemarrage ecrit. Arret du process dans 1 seconde.");
                new Thread(() -> {
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    System.exit(0);
                }, "restart-thread").start();
            } catch (Exception ex) {
                log.error("Impossible de redemarrer le gateway : {}", ex.getMessage());
            }
        });
        popupMenu.add(restartGatewayItem);

        MenuItem quitItem = new MenuItem("Quitter");
        quitItem.addActionListener(e -> {
            log.info("Arret de la gateway demande depuis la systray.");
            System.exit(0);
        });
        popupMenu.add(quitItem);

        trayIcon.setPopupMenu(popupMenu);

        try {
            SystemTray.getSystemTray().add(trayIcon);
        } catch (AWTException e) {
            System.err.println("Impossible d'ajouter l'icone systray : " + e.getMessage());
        }

        new Thread(this::statusUpdateLoop, "tray-status-updater").start();
    }

    private void statusUpdateLoop() {
        while (true) {
            try {
                updateStatus();
                Thread.sleep(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    public void updateStatus() {
        if (trayIcon == null) {
            return;
        }

        boolean connected = connectionManager.isConnected(HOST);
        List<TunnelConfig> tunnels = connectionManager.getTunnels(HOST);

        EventQueue.invokeLater(() -> {
            trayIcon.setToolTip("SSH Tunnel Gateway - " + (connected ? "Connecte" : "Deconnecte"));

            tunnelsMenu.removeAll();
            for (TunnelConfig tunnel : tunnels) {
                tunnelsMenu.add("localhost:" + tunnel.getLocalPort()
                        + " -> " + tunnel.getRemoteHost() + ":" + tunnel.getRemotePort());
            }

            Image icon = connected ? iconGreen : iconRed;
            if (icon != null) {
                trayIcon.setImage(icon);
            }
        });
    }

    private Image loadImage(String resource) {
        try {
            var url = TrayManager.class.getResource(resource);
            if (url == null) {
                System.err.println("Ressource introuvable : " + resource);
                return null;
            }
            return ImageIO.read(url);
        } catch (IOException e) {
            System.err.println("Erreur chargement image " + resource + " : " + e.getMessage());
            return null;
        }
    }
}
