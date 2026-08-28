package fr.ses10doigts.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Propriétés de connexion à la base de données locale (lecture seule),
 * lues depuis application.properties (préfixe "local-db").
 */
@Component
@ConfigurationProperties(prefix = "local-db")
public class LocalDbProperties {

    /** JDBC URL, ex: jdbc:mysql://localhost:3306/tradeio5?rewriteBatchedStatements=true */
    private String url;
    private String username;
    private String password;

    /** Nombre maximum de lignes retournées par requête (protection contre les gros résultats). */
    private int maxRows = 200;

    /** Timeout d'exécution d'une requête, en secondes. */
    private int queryTimeoutSeconds = 10;

    /** Timeout d'obtention d'une connexion depuis le pool, en millisecondes (échec rapide si la DB est arrêtée). */
    private long connectionTimeoutMs = 3000;

    /** Taille max du pool de connexions (usage occasionnel en lecture seule → petit pool suffit). */
    private int maxPoolSize = 3;

    public String getUrl() { return url; }
    public void setUrl(String url) { this.url = url; }

    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }

    public String getPassword() { return password; }
    public void setPassword(String password) { this.password = password; }

    public int getMaxRows() { return maxRows; }
    public void setMaxRows(int maxRows) { this.maxRows = maxRows; }

    public int getQueryTimeoutSeconds() { return queryTimeoutSeconds; }
    public void setQueryTimeoutSeconds(int queryTimeoutSeconds) { this.queryTimeoutSeconds = queryTimeoutSeconds; }

    public long getConnectionTimeoutMs() { return connectionTimeoutMs; }
    public void setConnectionTimeoutMs(long connectionTimeoutMs) { this.connectionTimeoutMs = connectionTimeoutMs; }

    public int getMaxPoolSize() { return maxPoolSize; }
    public void setMaxPoolSize(int maxPoolSize) { this.maxPoolSize = maxPoolSize; }

    /** True si l'URL est configurée (permet de désactiver proprement l'outil si absente). */
    public boolean isConfigured() {
        return url != null && !url.isBlank();
    }
}
