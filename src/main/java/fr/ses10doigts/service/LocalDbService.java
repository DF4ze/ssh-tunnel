package fr.ses10doigts.service;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import fr.ses10doigts.config.LocalDbProperties;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.regex.Pattern;

/**
 * Accès en lecture seule à la base de données MySQL locale (tradeio5).
 *
 * Le pool de connexions est créé au démarrage MAIS ne tente aucune connexion
 * réelle à ce moment-là (HikariConfig.initializationFailTimeout = -1) : si la
 * base n'est pas démarrée, la gateway démarre quand même normalement. La
 * connexion n'est tentée qu'au moment d'une requête effective, avec un
 * timeout court (local-db.connection-timeout-ms), et toute erreur SQL est
 * renvoyée comme un message clair plutôt que de remonter une exception qui
 * casserait l'appel MCP.
 *
 * Sécurité : seules les requêtes de lecture (SELECT/SHOW/DESCRIBE/EXPLAIN)
 * sont acceptées, une seule instruction à la fois — voir {@link #validateReadOnly}.
 * Cette validation applicative est la SEULE barrière : le compte MySQL utilisé
 * (klm) a par ailleurs des droits d'écriture sur la base. Ne pas l'affaiblir
 * sans recréer un compte MySQL dédié en lecture seule côté serveur.
 */
@Service
public class LocalDbService {

    private static final Logger log = LoggerFactory.getLogger(LocalDbService.class);

    private static final Pattern ALLOWED_START =
            Pattern.compile("^(SELECT|SHOW|DESCRIBE|DESC|EXPLAIN)\\b", Pattern.CASE_INSENSITIVE);

    private static final Pattern FORBIDDEN_KEYWORD = Pattern.compile(
            "\\b(INSERT|UPDATE|DELETE|DROP|ALTER|CREATE|TRUNCATE|GRANT|REVOKE|REPLACE|CALL|MERGE|LOCK|UNLOCK|SET|RENAME|"
          + "OUTFILE|DUMPFILE|LOAD_FILE)\\b",
            Pattern.CASE_INSENSITIVE);

    private final LocalDbProperties props;
    private volatile HikariDataSource dataSource;

    public LocalDbService(LocalDbProperties props) {
        this.props = props;
    }

    @PostConstruct
    void init() {
        if (!props.isConfigured()) {
            log.info("local-db.url non configuré — l'accès DB locale (queryLocalDb) est désactivé.");
            return;
        }
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(props.getUrl());
        cfg.setUsername(props.getUsername());
        cfg.setPassword(props.getPassword());
        cfg.setMaximumPoolSize(props.getMaxPoolSize());
        cfg.setMinimumIdle(0);
        cfg.setConnectionTimeout(props.getConnectionTimeoutMs());
        cfg.setPoolName("local-db-pool");
        // Ne jamais tester la connexion à la création du pool : si la DB est arrêtée,
        // le pool se crée quand même et la gateway démarre normalement.
        cfg.setInitializationFailTimeout(-1);
        this.dataSource = new HikariDataSource(cfg);
        log.info("Pool de connexions DB locale initialisé (lazy, connexion non testée) pour {}", props.getUrl());
    }

    @PreDestroy
    void shutdown() {
        if (dataSource != null) {
            dataSource.close();
        }
    }

    /**
     * Valide qu'une requête est bien une lecture seule et sans danger.
     * @throws IllegalArgumentException si la requête est refusée, avec le motif.
     */
    static void validateReadOnly(String sql) {
        if (sql == null || sql.isBlank()) {
            throw new IllegalArgumentException("Requête vide.");
        }
        String trimmed = sql.trim();
        // Autorise un unique ';' terminal, refuse tout ce qui ressemble à plusieurs instructions.
        String body = trimmed.endsWith(";") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
        if (body.contains(";")) {
            throw new IllegalArgumentException("Une seule instruction SQL à la fois (';' détecté au milieu de la requête).");
        }
        if (body.contains("--") || body.contains("/*") || body.contains("#")) {
            throw new IllegalArgumentException("Les commentaires SQL ne sont pas autorisés dans la requête.");
        }
        if (!ALLOWED_START.matcher(body.trim()).find()) {
            throw new IllegalArgumentException("Seules les requêtes SELECT / SHOW / DESCRIBE / EXPLAIN sont autorisées.");
        }
        if (FORBIDDEN_KEYWORD.matcher(body).find()) {
            throw new IllegalArgumentException("Mot-clé interdit détecté (écriture/DDL non autorisée).");
        }
    }

    /**
     * Exécute une requête de lecture seule et retourne le résultat formaté en tableau texte.
     * Ne lève jamais d'exception : toute erreur (validation, DB indisponible, SQL invalide)
     * est renvoyée comme message texte préfixé par "❌".
     */
    public String executeReadOnlyQuery(String sql) {
        if (!props.isConfigured()) {
            return "❌ Accès DB locale non configuré (local-db.url absent d'application.properties).";
        }
        try {
            validateReadOnly(sql);
        } catch (IllegalArgumentException e) {
            return "❌ Requête refusée : " + e.getMessage();
        }

        String cleaned = sql.trim();
        if (cleaned.endsWith(";")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }

        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {

            stmt.setQueryTimeout(props.getQueryTimeoutSeconds());
            stmt.setFetchSize(Math.min(props.getMaxRows(), 500));
            boolean hasResultSet = stmt.execute(cleaned);
            if (!hasResultSet) {
                return "✅ Requête exécutée (aucun résultat tabulaire).";
            }
            try (ResultSet rs = stmt.getResultSet()) {
                return formatResultSet(rs, props.getMaxRows());
            }

        } catch (SQLException e) {
            return dbErrorMessage(e);
        }
    }

    private String dbErrorMessage(SQLException e) {
        String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        String lower = msg.toLowerCase();
        if (lower.contains("communications link failure")
                || lower.contains("connection refused")
                || lower.contains("could not create connection")) {
            return "❌ Impossible de se connecter à la base locale (" + props.getUrl() + "). "
                 + "Le service MySQL est probablement arrêté sur la machine. Détail : " + msg;
        }
        return "❌ Erreur SQL : " + msg;
    }

    private String formatResultSet(ResultSet rs, int maxRows) throws SQLException {
        ResultSetMetaData meta = rs.getMetaData();
        int cols = meta.getColumnCount();
        StringBuilder header = new StringBuilder();
        for (int i = 1; i <= cols; i++) {
            if (i > 1) header.append(" | ");
            header.append(meta.getColumnLabel(i));
        }

        StringBuilder sb = new StringBuilder();
        sb.append(header).append('\n');
        sb.append("-".repeat(Math.min(header.length(), 200))).append('\n');

        int count = 0;
        boolean truncated = false;
        while (rs.next()) {
            if (count >= maxRows) {
                truncated = true;
                break;
            }
            for (int i = 1; i <= cols; i++) {
                if (i > 1) sb.append(" | ");
                Object val = rs.getObject(i);
                sb.append(val == null ? "NULL" : val.toString());
            }
            sb.append('\n');
            count++;
        }

        sb.append('\n').append(count).append(" ligne(s)");
        if (truncated) {
            sb.append(" (résultat tronqué à ").append(maxRows).append(" lignes — affiner avec LIMIT/WHERE)");
        }
        return sb.toString();
    }
}
