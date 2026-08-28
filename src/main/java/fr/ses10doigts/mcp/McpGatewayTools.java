package fr.ses10doigts.mcp;

import fr.ses10doigts.config.GatewayProperties;
import fr.ses10doigts.service.MaintenanceService;
import fr.ses10doigts.service.SshConnectionManager;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;

/**
 * Outils MCP exposés à Claude via Spring AI (Streamable HTTP).
 *
 * Cette classe est la couche d'adaptation entre le protocole MCP et les services
 * métier existants. Elle ne contient pas de logique — uniquement des délégations
 * avec des descriptions claires pour que Claude sache quand et comment utiliser
 * chaque outil.
 *
 * Multi-hôtes : chaque outil qui agit sur un serveur distant prend un paramètre
 * "host" optionnel. Omis, il vise le VPS ("vps") — comportement historique inchangé.
 * Utiliser listHosts() pour connaître les ids d'hôtes disponibles (ex: "pi" pour
 * le Raspberry Pi local).
 */
@Component
public class McpGatewayTools {

    private static final String DEFAULT_HOST = SshConnectionManager.DEFAULT_HOST;

    private final SshConnectionManager connectionManager;
    private final MaintenanceService maintenanceService;
    private final GatewayProperties gatewayProperties;

    public McpGatewayTools(SshConnectionManager connectionManager, MaintenanceService maintenanceService,
                           GatewayProperties gatewayProperties) {
        this.connectionManager = connectionManager;
        this.maintenanceService = maintenanceService;
        this.gatewayProperties = gatewayProperties;
    }

    private static String resolveHost(String host) {
        return (host == null || host.isBlank()) ? DEFAULT_HOST : host;
    }

    // ─── Hôtes ─────────────────────────────────────────────────────────────────

    @Tool(description = """
            Liste les hôtes SSH configurés sur la gateway (ex: "vps", "pi").
            À appeler pour connaître les valeurs valides du paramètre "host" des autres outils.
            """)
    public String listHosts() {
        StringBuilder sb = new StringBuilder();
        for (String hostId : maintenanceService.getHostIds()) {
            var cfg = connectionManager.getConfig(hostId);
            sb.append("• ").append(hostId)
              .append(" (").append(cfg.getUser()).append("@").append(cfg.getHost()).append(":").append(cfg.getPort()).append(")")
              .append(hostId.equals(DEFAULT_HOST) ? " [défaut]" : "")
              .append("\n");
        }
        return sb.toString().trim();
    }

    // ─── Statut & connexion ───────────────────────────────────────────────────

    @Tool(description = """
            Retourne le statut complet de la gateway SSH, pour tous les hôtes configurés :
            - connexion SSH par hôte (connecté/déconnecté, déconnexion manuelle)
            - tunnels port-forwarding actifs par hôte (localPort → remoteHost:remotePort)
            - services systemd gérables par hôte (whitelist)
            Appeler en premier pour diagnostiquer l'état général du serveur (et du Pi, etc.).
            """)
    public String getStatus() {
        StringBuilder sb = new StringBuilder();
        for (String hostId : maintenanceService.getHostIds()) {
            boolean connected = connectionManager.isConnected(hostId);
            sb.append("─── ").append(hostId).append(" ───\n");
            sb.append("Connexion SSH : ").append(connected ? "✅ Connecté" : "❌ Déconnecté").append("\n");
            sb.append("Déconnexion manuelle : ").append(connectionManager.isManualDisconnect(hostId) ? "oui" : "non").append("\n");

            var tunnels = connectionManager.getTunnels(hostId);
            if (tunnels.isEmpty()) {
                sb.append("Tunnels actifs : aucun\n");
            } else {
                sb.append("Tunnels actifs :\n");
                tunnels.forEach(t ->
                    sb.append("  • localhost:").append(t.getLocalPort())
                      .append(" → ").append(t.getRemoteHost()).append(":").append(t.getRemotePort()).append("\n")
                );
            }
            sb.append("Services gérables : ").append(maintenanceService.getManagedServices(hostId)).append("\n\n");
        }
        return sb.toString().trim();
    }

    @Tool(description = """
            Force une reconnexion SSH vers un serveur distant.
            Utile si la connexion est tombée et que la reconnexion automatique n'a pas encore eu lieu,
            ou si la gateway était en mode déconnexion manuelle.
            """)
    public String reconnect(
            @ToolParam(description = "Id de l'hôte (ex: vps, pi). Omis = vps.", required = false) String host) {
        String hostId = resolveHost(host);
        connectionManager.reconnect(hostId);
        return "Reconnexion SSH demandée vers '" + hostId + "'. La connexion sera rétablie dans quelques secondes.";
    }

    // ─── Services systemd ─────────────────────────────────────────────────────

    @Tool(description = """
            Retourne l'état courant (is-active) de tous les services gérés d'un hôte, en une seule passe.
            Utile pour un aperçu rapide de la santé de tous les services d'un hôte donné.
            """)
    public String getAllServicesStatus(
            @ToolParam(description = "Id de l'hôte (ex: vps, pi). Omis = vps.", required = false) String host) {
        try {
            return maintenanceService.getAllServicesStatus(resolveHost(host));
        } catch (Exception e) {
            return "Erreur : " + e.getMessage();
        }
    }

    @Tool(description = """
            Retourne les N dernières lignes de journal (journalctl) d'un service systemd sur un hôte.
            Utile pour diagnostiquer des erreurs ou vérifier l'activité récente d'un service.
            Le service doit être dans la liste des services gérables (whitelist) de cet hôte.
            """)
    public String getServiceLogs(
            @ToolParam(description = "Nom du service systemd (ex: tor, mariadb, tailscaled)") String serviceName,
            @ToolParam(description = "Nombre de lignes à retourner (défaut: 100, max recommandé: 200)") int lines,
            @ToolParam(description = "Id de l'hôte (ex: vps, pi). Omis = vps.", required = false) String host) {
        try {
            return maintenanceService.getServiceLogs(resolveHost(host), serviceName, lines);
        } catch (Exception e) {
            return "Erreur : " + e.getMessage();
        }
    }

    // ─── Transfert de fichiers ────────────────────────────────────────────────

    @Tool(description = """
            Transfère un fichier de la machine locale vers un serveur distant via SFTP.
            Réutilise la connexion SSH existante — aucune configuration supplémentaire.
            Les répertoires distants parents sont créés automatiquement si absents.

            Retours structurés :
              ✅ Upload réussi — avec nom, destination, taille, durée et vitesse
              ❌ [CONNEXION]  — session SSH down ; appeler reconnect() puis réessayer
              ❌ [SOURCE]     — fichier local introuvable ou chemin invalide
              ❌ [SFTP]       — erreur distante (permission refusée, disque plein, etc.)

            Usage typique : déployer un JAR après mvn package.
              localPath  = D:\\Documents\\Spring\\monapp\\target\\monapp-2.1.0.jar
              remotePath = /opt/apps/monapp/monapp-2.1.0.jar
            """)
    public String uploadFile(
            @ToolParam(description = "Chemin absolu du fichier local à envoyer") String localPath,
            @ToolParam(description = "Chemin absolu de destination sur le serveur distant") String remotePath,
            @ToolParam(description = "Id de l'hôte (ex: vps, pi). Omis = vps.", required = false) String host) {
        String hostId = resolveHost(host);
        try {
            return connectionManager.uploadFile(hostId, localPath, remotePath);
        } catch (IllegalStateException e) {
            return "❌ [CONNEXION] " + e.getMessage() + " — appeler reconnect() puis réessayer.";
        } catch (IllegalArgumentException e) {
            return "❌ [SOURCE] " + e.getMessage();
        } catch (Exception e) {
            return "❌ [SFTP] Erreur de transfert : " + e.getMessage();
        }
    }

    // ─── Redémarrage du gateway ───────────────────────────────────────────────

    @Tool(description = """
            Redémarre le gateway lui-même (le process Java local, pas un hôte distant).
            Écrit un fichier trigger puis appelle System.exit(0) — le bat de lancement détecte
            le trigger et relance automatiquement le JAR.
            La connexion MCP sera coupée ~3-5 secondes puis rétablie automatiquement.
            À utiliser après un déploiement d'une nouvelle version du JAR, ou si le gateway
            se comporte anormalement et nécessite un redémarrage propre.
            """)
    public String restartGateway() {
        try {
            Path trigger = Path.of(gatewayProperties.getRestartTriggerPath());
            Files.writeString(trigger, "restart requested at " + LocalDateTime.now(), StandardCharsets.UTF_8);
            // Laisser ~1s pour que la réponse MCP soit envoyée avant l'arrêt
            new Thread(() -> {
                try { Thread.sleep(1000); } catch (InterruptedException ignored) {}
                System.exit(0);
            }, "restart-thread").start();
            return "🔄 Redémarrage en cours. Le gateway s'arrête et redémarre automatiquement.\n"
                 + "La connexion MCP sera brièvement interrompue puis rétablie.";
        } catch (Exception e) {
            return "❌ Impossible de déclencher le redémarrage : " + e.getMessage();
        }
    }

    // ─── Commandes arbitraires ────────────────────────────────────────────────

    @Tool(description = """
            Exécute une commande shell arbitraire sur un hôte distant via SSH.
            Exemples utiles : df -h, free -m, ps aux | grep java, uptime, uname -a,
            ss -tlnp, cat /var/log/syslog | tail -50, tailscale status, etc.
            Ne pas utiliser pour des commandes déjà couvertes par les autres outils
            (préférer getAllServicesStatus/getServiceLogs pour les services systemd).
            Pour exécuter la commande en tant qu'un autre utilisateur système (ex: un
            compte de service comme agentvps), renseigner runAsUser : la commande est
            alors lancée via "sudo -u <runAsUser> -- bash -c '<command>'" en réutilisant le
            sudo-password déjà configuré pour l'hôte. L'enveloppe bash -c garantit qu'une
            commande composée (&&, ;, |, etc.) s'exécute ENTIÈREMENT sous runAsUser — pas
            seulement son premier segment. Échoue proprement si aucun sudo-password n'est
            configuré pour l'hôte.
            """)
    public String execCommand(
            @ToolParam(description = "Commande shell à exécuter sur le serveur distant") String command,
            @ToolParam(description = "Id de l'hôte (ex: vps, pi). Omis = vps.", required = false) String host,
            @ToolParam(description = "Utilisateur système à impersoner via sudo -u (ex: agentvps). Omis = utilisateur SSH normal de l'hôte.", required = false) String runAsUser) {
        try {
            String resolvedHost = resolveHost(host);
            if (runAsUser != null && !runAsUser.isBlank()) {
                String sudoPassword = connectionManager.getConfig(resolvedHost).getSudoPassword();
                if (sudoPassword == null || sudoPassword.isBlank()) {
                    return "❌ Aucun sudo-password configuré pour l'hôte '" + resolvedHost
                            + "' : impossible d'exécuter en tant que '" + runAsUser + "'.";
                }
                // bash -c englobant : garantit que TOUTE la commande (y compris &&, ;, |)
                // s'exécute sous runAsUser, pas seulement le premier segment avant le premier
                // opérateur shell (sudo ne s'applique sinon qu'à la commande simple qui suit).
                String quotedCommand = "'" + command.replace("'", "'\''") + "'";
                String sudoCommand = "-u " + runAsUser + " -- bash -c " + quotedCommand;
                return connectionManager.executeCommand(resolvedHost, sudoCommand, sudoPassword);
            }
            return connectionManager.executeCommand(resolvedHost, command);
        } catch (Exception e) {
            return "Erreur : " + e.getMessage();
        }
    }
}
