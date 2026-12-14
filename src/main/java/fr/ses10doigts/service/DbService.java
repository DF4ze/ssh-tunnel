package fr.ses10doigts.service;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import fr.ses10doigts.config.DbProperties;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Accès en lecture seule aux bases MySQL / MariaDB déclarées dans {@link DbProperties}.
 *
 * Un pool par cible, créé au premier appel : la gateway démarre même si une base (ou son tunnel) est indisponible,
 * et toute erreur est renvoyée en message texte.
 *
 * Sécurité : seules les lectures (SELECT/SHOW/DESCRIBE/EXPLAIN), une instruction à la fois — voir
 * {@link #validateReadOnly}. Ce filtre n'est pas un garde-fou suffisant pour une base de production : la cible
 * doit utiliser un compte en SELECT seul.
 */
@Service
public class DbService {

    private static final Logger log = LoggerFactory.getLogger(DbService.class);

    private static final Pattern ALLOWED_START =
            Pattern.compile("^(SELECT|SHOW|DESCRIBE|DESC|EXPLAIN)\\b", Pattern.CASE_INSENSITIVE);

    private static final Pattern FORBIDDEN_KEYWORD = Pattern.compile(
            "\\b(INSERT|UPDATE|DELETE|DROP|ALTER|CREATE|TRUNCATE|GRANT|REVOKE|REPLACE|CALL|MERGE|LOCK|UNLOCK|SET|RENAME|"
          + "OUTFILE|DUMPFILE|LOAD_FILE)\\b",
            Pattern.CASE_INSENSITIVE);

    private final DbProperties props;
    private final Map<String, HikariDataSource> pools = new ConcurrentHashMap<>();

    public DbService(DbProperties props) {
        this.props = props;
    }

    @PreDestroy
    void shutdown() {
        pools.values().forEach(HikariDataSource::close);
    }

    private HikariDataSource createPool(String name, DbProperties.Target target) {
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(target.getUrl());
        cfg.setUsername(target.getUsername());
        cfg.setPassword(target.getPassword());
        cfg.setMaximumPoolSize(props.getMaxPoolSize());
        cfg.setMinimumIdle(0);
        cfg.setConnectionTimeout(props.getConnectionTimeoutMs());
        cfg.setPoolName("db-" + name);
        cfg.setReadOnly(true);
        cfg.setInitializationFailTimeout(-1);
        log.info("Pool DB '{}' initialisé pour {}", name, target.getUrl());
        return new HikariDataSource(cfg);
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
     * Exécute une requête de lecture seule sur une cible et retourne le résultat en tableau texte.
     * Ne lève pas d'exception : toute erreur est renvoyée comme message préfixé par "❌".
     *
     * @param target nom de la cible ; nul ou vide = {@code db.default-target}
     */
    public String executeReadOnlyQuery(String sql, String target) {
        String name = target == null || target.isBlank() ? props.getDefaultTarget() : target.trim().toLowerCase();
        DbProperties.Target config = props.getTargets().get(name);
        if (config == null || config.getUrl() == null || config.getUrl().isBlank()) {
            return "❌ Cible DB '" + name + "' non configurée (db.targets." + name + ".url). Cibles déclarées : "
                    + String.join(", ", props.getTargets().keySet());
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

        try (Connection conn = pools.computeIfAbsent(name, n -> createPool(n, config)).getConnection();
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
            return dbErrorMessage(name, config, e);
        }
    }

    private String dbErrorMessage(String name, DbProperties.Target target, SQLException e) {
        String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        String lower = msg.toLowerCase();
        if (lower.contains("communications link failure")
                || lower.contains("connection refused")
                || lower.contains("could not create connection")
                || lower.contains("request timed out")) {
            return "❌ Base '" + name + "' injoignable (" + target.getUrl() + "). "
                 + "Service arrêté, tunnel SSH coupé ou identifiants refusés. Détail : " + msg;
        }
        return "❌ Erreur SQL (" + name + ") : " + msg;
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
