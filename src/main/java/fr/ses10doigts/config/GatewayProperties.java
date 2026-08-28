package fr.ses10doigts.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Propriétés de la gateway lues depuis application.properties (préfixe "gateway").
 *
 * Les propriétés spécifiques à un hôte SSH (mot de passe sudo, services gérables)
 * sont portées par SshHostConfig (voir ssh.hosts[n].*) — pas ici, elles varient par hôte.
 */
@Component
@ConfigurationProperties(prefix = "gateway")
public class GatewayProperties {

    /**
     * Chemin du fichier trigger pour le redémarrage du gateway.
     * Quand ce fichier est créé, gateway-watcher.ps1 tue et relance le process.
     */
    private String restartTriggerPath = "D:\\Installs\\Ssh-tunnel\\restart.trigger";

    public String getRestartTriggerPath() { return restartTriggerPath; }
    public void setRestartTriggerPath(String restartTriggerPath) { this.restartTriggerPath = restartTriggerPath; }
}
