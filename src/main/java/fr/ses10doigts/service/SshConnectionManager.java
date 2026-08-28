package fr.ses10doigts.service;

import fr.ses10doigts.config.SshProperties;
import fr.ses10doigts.model.SshHostConfig;
import fr.ses10doigts.model.TunnelConfig;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Gère les sessions SSH vers tous les hôtes distants configurés (ssh.hosts[n].*
 * dans application.properties — ex: "vps", "pi"). Une SshHostSession par hôte,
 * avec reconnexion automatique périodique pour chacune.
 *
 * Remplace l'ancien SshTunnelService (mono-hôte, VPS uniquement). Toute l'API
 * publique prend désormais un hostId explicite — pas de surcharge implicite,
 * pour éviter toute ambiguïté sur l'hôte réellement visé.
 */
@Service
public class SshConnectionManager {

    private static final Logger log = LoggerFactory.getLogger(SshConnectionManager.class);

    /**
     * Id de l'hôte historique, utilisé par les fonctionnalités qui ne sont pas
     * (encore) multi-hôtes : systray (TrayManager) et CI/CD (PlaybookService).
     */
    public static final String DEFAULT_HOST = "vps";

    private final SshProperties props;
    private final Map<String, SshHostSession> sessions = new LinkedHashMap<>();

    public SshConnectionManager(SshProperties props) {
        this.props = props;
    }

    @PostConstruct
    void init() {
        for (SshHostConfig cfg : props.getHosts()) {
            sessions.put(cfg.getId(), new SshHostSession(cfg));
        }
        log.info("Hôtes SSH configurés : {}", sessions.keySet());
    }

    private SshHostSession session(String hostId) {
        SshHostSession s = sessions.get(hostId);
        if (s == null) {
            throw new IllegalArgumentException(
                "Hôte SSH inconnu : '" + hostId + "'. Hôtes configurés : " + sessions.keySet()
            );
        }
        return s;
    }

    public List<String> getHostIds() {
        return new ArrayList<>(sessions.keySet());
    }

    public SshHostConfig getConfig(String hostId) {
        return session(hostId).getConfig();
    }

    public void connect(String hostId) throws Exception {
        session(hostId).connect();
    }

    public void disconnect(String hostId) {
        session(hostId).disconnect();
    }

    public void reconnect(String hostId) {
        session(hostId).reconnect();
    }

    public boolean isConnected(String hostId) {
        return session(hostId).isConnected();
    }

    public boolean isManualDisconnect(String hostId) {
        return session(hostId).isManualDisconnect();
    }

    public List<TunnelConfig> getTunnels(String hostId) {
        return session(hostId).getTunnels();
    }

    public String executeCommand(String hostId, String command) throws Exception {
        return session(hostId).executeCommand(command);
    }

    public String executeCommand(String hostId, String command, String sudoPassword) throws Exception {
        return session(hostId).executeCommand(command, sudoPassword);
    }

    public String uploadFile(String hostId, String localPath, String remotePath) throws Exception {
        return session(hostId).uploadFile(localPath, remotePath);
    }

    @Scheduled(fixedDelayString = "#{sshProperties.checkInterval * 1000}")
    void checkAllConnections() {
        sessions.values().forEach(SshHostSession::checkConnection);
    }
}
