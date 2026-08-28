package fr.ses10doigts.config;

import fr.ses10doigts.model.SshHostConfig;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Propriétés SSH lues depuis application.properties (préfixe "ssh").
 *
 * ssh.check-interval  : intervalle global de vérification/reconnexion (secondes), tous hôtes confondus
 * ssh.hosts[n].*      : un hôte SSH géré par la gateway (voir SshHostConfig) — ex: vps, pi, ...
 */
@Component
@ConfigurationProperties(prefix = "ssh")
public class SshProperties {

    /** Intervalle de vérification de la connexion en secondes (tous hôtes). */
    private int checkInterval = 10;
    private List<SshHostConfig> hosts = new ArrayList<>();

    public int getCheckInterval() { return checkInterval; }
    public void setCheckInterval(int checkInterval) { this.checkInterval = checkInterval; }

    public List<SshHostConfig> getHosts() { return hosts; }
    public void setHosts(List<SshHostConfig> hosts) { this.hosts = hosts; }
}
