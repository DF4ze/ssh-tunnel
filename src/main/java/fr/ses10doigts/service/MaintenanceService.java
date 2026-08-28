package fr.ses10doigts.service;

import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Service de maintenance : exécute des actions systemd sur un hôte distant
 * via SshConnectionManager, avec whitelist des services autorisés (par hôte —
 * chaque hôte a sa propre liste de services gérables, voir SshHostConfig).
 */
@Service
public class MaintenanceService {

    private final SshConnectionManager connectionManager;

    public MaintenanceService(SshConnectionManager connectionManager) {
        this.connectionManager = connectionManager;
    }

    /**
     * Ids des hôtes SSH configurés (ex: "vps", "pi").
     */
    public List<String> getHostIds() {
        return connectionManager.getHostIds();
    }

    /**
     * Retourne la liste des services gérables (whitelist depuis application.properties) pour un hôte.
     */
    public List<String> getManagedServices(String hostId) {
        return connectionManager.getConfig(hostId).getManagedServices();
    }

    /**
     * Vérifie que le service est dans la whitelist de l'hôte avant toute action.
     */
    private void assertServiceAllowed(String hostId, String serviceName) {
        List<String> allowed = getManagedServices(hostId);
        if (!allowed.contains(serviceName)) {
            throw new IllegalArgumentException(
                "Service '" + serviceName + "' non autorisé sur l'hôte '" + hostId + "'. Services gérables : " + allowed
            );
        }
    }

    /**
     * journalctl -n 100 -u <service> --no-pager
     */
    public String getServiceLogs(String hostId, String serviceName, int lines) throws Exception {
        assertServiceAllowed(hostId, serviceName);
        return connectionManager.executeCommand(hostId,
            "journalctl -n " + lines + " -u " + serviceName + " --no-pager"
        );
    }

    /**
     * Statut de tous les services gérés d'un hôte, en une passe.
     */
    public String getAllServicesStatus(String hostId) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (String service : getManagedServices(hostId)) {
            try {
                sb.append("=== ").append(service).append(" ===\n");
                sb.append(connectionManager.executeCommand(hostId, "systemctl is-active " + service));
                sb.append("\n\n");
            } catch (Exception e) {
                sb.append("Erreur : ").append(e.getMessage()).append("\n\n");
            }
        }
        return sb.toString().trim();
    }
}
