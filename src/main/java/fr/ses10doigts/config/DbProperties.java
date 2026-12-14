package fr.ses10doigts.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Bases interrogeables en lecture seule par queryDb (préfixe "db") : une entrée {@code db.targets.<nom>} par base,
 * réglages de pool et de résultat communs.
 */
@Component
@ConfigurationProperties(prefix = "db")
public class DbProperties {

    /** Cible utilisée quand l'appel n'en précise pas. */
    private String defaultTarget = "local";

    private Map<String, Target> targets = new LinkedHashMap<>();

    /** Nombre maximum de lignes retournées par requête. */
    private int maxRows = 200;

    /** Timeout d'exécution d'une requête, en secondes. */
    private int queryTimeoutSeconds = 10;

    /** Timeout d'obtention d'une connexion, en millisecondes (échec rapide si la base est injoignable). */
    private long connectionTimeoutMs = 3000;

    /** Taille max du pool de chaque cible. */
    private int maxPoolSize = 3;

    public static class Target {
        private String url;
        private String username;
        private String password;

        public String getUrl() { return url; }
        public void setUrl(String url) { this.url = url; }

        public String getUsername() { return username; }
        public void setUsername(String username) { this.username = username; }

        public String getPassword() { return password; }
        public void setPassword(String password) { this.password = password; }
    }

    public String getDefaultTarget() { return defaultTarget; }
    public void setDefaultTarget(String defaultTarget) { this.defaultTarget = defaultTarget; }

    public Map<String, Target> getTargets() { return targets; }
    public void setTargets(Map<String, Target> targets) { this.targets = targets; }

    public int getMaxRows() { return maxRows; }
    public void setMaxRows(int maxRows) { this.maxRows = maxRows; }

    public int getQueryTimeoutSeconds() { return queryTimeoutSeconds; }
    public void setQueryTimeoutSeconds(int queryTimeoutSeconds) { this.queryTimeoutSeconds = queryTimeoutSeconds; }

    public long getConnectionTimeoutMs() { return connectionTimeoutMs; }
    public void setConnectionTimeoutMs(long connectionTimeoutMs) { this.connectionTimeoutMs = connectionTimeoutMs; }

    public int getMaxPoolSize() { return maxPoolSize; }
    public void setMaxPoolSize(int maxPoolSize) { this.maxPoolSize = maxPoolSize; }
}
