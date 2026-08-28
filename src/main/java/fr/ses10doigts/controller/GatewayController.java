package fr.ses10doigts.controller;

import fr.ses10doigts.model.TunnelConfig;
import fr.ses10doigts.service.MaintenanceService;
import fr.ses10doigts.service.SshConnectionManager;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * API REST de maintenance - écoute sur 127.0.0.1 uniquement (voir application.properties).
 * Tous les endpoints sont sous /api/.
 *
 * Multi-hôtes : les endpoints qui agissent sur un serveur distant acceptent un
 * paramètre de requête "host" (défaut : "vps", pour compatibilité avec l'existant).
 * GET /api/hosts liste les ids d'hôtes disponibles.
 */
@RestController
@RequestMapping("/api")
public class GatewayController {

    private final SshConnectionManager connectionManager;
    private final MaintenanceService maintenanceService;

    public GatewayController(SshConnectionManager connectionManager, MaintenanceService maintenanceService) {
        this.connectionManager = connectionManager;
        this.maintenanceService = maintenanceService;
    }

    // ─── Hôtes ─────────────────────────────────────────────────────────────────

    /**
     * GET /api/hosts
     * Liste les ids d'hôtes SSH configurés (ex: ["vps", "pi"]).
     */
    @GetMapping("/hosts")
    public List<String> getHosts() {
        return maintenanceService.getHostIds();
    }

    // ─── Statut général ───────────────────────────────────────────────────────

    /**
     * GET /api/status?host=vps
     * Retourne l'état de la connexion SSH, les tunnels et l'heure serveur, pour un hôte.
     */
    @GetMapping("/status")
    public Map<String, Object> getStatus(@RequestParam(defaultValue = "vps") String host) {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("host", host);
        status.put("connected", connectionManager.isConnected(host));
        status.put("manualDisconnect", connectionManager.isManualDisconnect(host));
        status.put("timestamp", LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));

        List<Map<String, Object>> tunnelList = connectionManager.getTunnels(host).stream()
            .map(t -> {
                Map<String, Object> tm = new LinkedHashMap<>();
                tm.put("localPort", t.getLocalPort());
                tm.put("remoteHost", t.getRemoteHost());
                tm.put("remotePort", t.getRemotePort());
                return tm;
            })
            .toList();
        status.put("tunnels", tunnelList);
        status.put("managedServices", maintenanceService.getManagedServices(host));
        return status;
    }

    // ─── Tunnels ──────────────────────────────────────────────────────────────

    /**
     * GET /api/tunnels?host=vps
     * Liste des tunnels port-forwarding configurés pour un hôte.
     */
    @GetMapping("/tunnels")
    public List<TunnelConfig> getTunnels(@RequestParam(defaultValue = "vps") String host) {
        return connectionManager.getTunnels(host);
    }

    // ─── Connexion SSH ────────────────────────────────────────────────────────

    /**
     * POST /api/connect?host=vps
     * Force une reconnexion SSH.
     */
    @PostMapping("/connect")
    public ResponseEntity<Map<String, String>> connect(@RequestParam(defaultValue = "vps") String host) {
        connectionManager.reconnect(host);
        return ok("Reconnexion demandée pour '" + host + "'");
    }

    /**
     * POST /api/disconnect?host=vps
     * Déconnecte la session SSH (mode manuel, pas de reconnexion auto).
     */
    @PostMapping("/disconnect")
    public ResponseEntity<Map<String, String>> disconnect(@RequestParam(defaultValue = "vps") String host) {
        connectionManager.disconnect(host);
        return ok("Déconnexion effectuée pour '" + host + "'");
    }

    // ─── Services systemd ─────────────────────────────────────────────────────

    /**
     * GET /api/services?host=vps
     * Statut de tous les services gérés d'un hôte.
     */
    @GetMapping("/services")
    public ResponseEntity<Map<String, Object>> getAllServices(@RequestParam(defaultValue = "vps") String host) {
        try {
            String output = maintenanceService.getAllServicesStatus(host);
            return ResponseEntity.ok(Map.of("host", host, "result", output));
        } catch (Exception e) {
            return error(e.getMessage());
        }
    }

    /**
     * GET /api/service/{name}/logs?lines=100&host=vps
     * journalctl -n <lines> -u <service>
     */
    @GetMapping("/service/{name}/logs")
    public ResponseEntity<Map<String, Object>> getServiceLogs(
            @PathVariable String name,
            @RequestParam(defaultValue = "100") int lines,
            @RequestParam(defaultValue = "vps") String host) {
        try {
            String output = maintenanceService.getServiceLogs(host, name, lines);
            return ResponseEntity.ok(Map.of("host", host, "service", name, "lines", lines, "result", output));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return error(e.getMessage());
        }
    }

    /**
     * POST /api/exec?host=vps
     * Exécute une commande SSH arbitraire.
     * Body JSON : { "command": "df -h" }
     */
    @PostMapping("/exec")
    public ResponseEntity<Map<String, Object>> exec(@RequestParam(defaultValue = "vps") String host,
                                                      @RequestBody Map<String, String> body) {
        String command = body.get("command");
        if (command == null || command.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Paramètre 'command' manquant"));
        }
        try {
            String output = connectionManager.executeCommand(host, command);
            return ResponseEntity.ok(Map.of("host", host, "command", command, "result", output));
        } catch (Exception e) {
            return error(e.getMessage());
        }
    }

    // ─── Helpers ─────────────────────────────────────────────────────────────

    private ResponseEntity<Map<String, String>> ok(String message) {
        return ResponseEntity.ok(Map.of("message", message));
    }

    private ResponseEntity<Map<String, Object>> error(String message) {
        return ResponseEntity.internalServerError().body(Map.of("error", message));
    }
}
