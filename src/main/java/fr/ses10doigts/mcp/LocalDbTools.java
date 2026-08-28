package fr.ses10doigts.mcp;

import fr.ses10doigts.service.LocalDbService;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/**
 * Outil MCP d'accès en LECTURE SEULE à la base de données MySQL locale (tradeio5).
 * Toujours autorisé, aucune permission requise (comme readLocalFile / listLocalDir) :
 * la lecture seule est garantie par validation applicative de la requête dans
 * {@link LocalDbService}, pas par un compte MySQL dédié.
 */
@Component
public class LocalDbTools {

    private final LocalDbService dbService;

    public LocalDbTools(LocalDbService dbService) {
        this.dbService = dbService;
    }

    @Tool(description = """
            Exécute une requête SQL en LECTURE SEULE sur la base MySQL locale (tradeio5, localhost:3306).
            Lecture seule — aucune permission requise.

            Requêtes autorisées : SELECT, SHOW, DESCRIBE/DESC, EXPLAIN. Une seule instruction à la fois,
            sans commentaire SQL ('--', '/*', '#'). Toute requête d'écriture (INSERT/UPDATE/DELETE/DDL)
            est rejetée avant exécution — le message d'erreur précise le motif du refus.

            Résultat renvoyé en tableau texte (colonnes séparées par ' | '), limité à un nombre de lignes
            configurable (200 par défaut) — utiliser LIMIT/WHERE côté SQL pour affiner si le résultat est tronqué.

            Si le service MySQL local n'est pas démarré, l'outil renvoie un message d'erreur explicite
            (ex: "Le service MySQL est probablement arrêté") au lieu de planter — la gateway elle-même
            n'est jamais affectée par l'indisponibilité de la DB, que ce soit au démarrage ou en cours d'usage.
            """)
    public String queryLocalDb(
            @ToolParam(description = "Requête SQL en lecture seule (SELECT/SHOW/DESCRIBE/EXPLAIN), une seule instruction") String sql) {
        return dbService.executeReadOnlyQuery(sql);
    }
}
