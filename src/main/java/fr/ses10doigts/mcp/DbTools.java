package fr.ses10doigts.mcp;

import fr.ses10doigts.service.DbService;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/**
 * Outil MCP d'accès en LECTURE SEULE aux bases déclarées dans la configuration (db.targets).
 * Aucune permission requise.
 */
@Component
public class DbTools {

    private final DbService dbService;

    public DbTools(DbService dbService) {
        this.dbService = dbService;
    }

    @Tool(description = """
            Exécute une requête SQL en LECTURE SEULE sur une base MySQL/MariaDB déclarée dans la gateway.
            Cibles : "local" (base du poste, défaut), "vps" (base de PRODUCTION, via le tunnel SSH).
            Requêtes autorisées : SELECT, SHOW, DESCRIBE/DESC, EXPLAIN, une seule instruction, sans commentaire SQL.
            Sur "vps", les colonnes secrètes ne sont pas lisibles : nommer les colonnes si SELECT * est refusé.
            Résultat en tableau texte, tronqué au-delà de la limite de lignes (200 par défaut).
            """)
    public String queryDb(
            @ToolParam(description = "Requête SQL en lecture seule") String sql,
            @ToolParam(required = false, description = "Cible : local (défaut) ou vps") String target) {
        return dbService.executeReadOnlyQuery(sql, target);
    }
}
