package fr.ses10doigts.mcp;

import fr.ses10doigts.service.PlaybookService;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/**
 * Outils MCP CI/CD (playbook.json, rechargé automatiquement quand le fichier change).
 *
 * Workflow : listOperations -> executeOperation(name, args) -> waitOperation(name) (répéter jusqu'à fin).
 * Aucun script ni commande à créer côté Claude : si une opération manque, l'ajouter dans playbook.json.
 */
@Component
public class PlaybookTools {

    private final PlaybookService playbookService;

    public PlaybookTools(PlaybookService playbookService) {
        this.playbookService = playbookService;
    }

    @Tool(description = """
            Liste les opérations CI/CD du playbook (nom, description, nb de steps, 'args' si l'opération accepte des arguments).
            Le playbook est rechargé automatiquement s'il a changé sur disque.
            """)
    public String listOperations() {
        return playbookService.listOperations();
    }

    @Tool(description = """
            Lance une opération CI/CD en arrière-plan (asynchrone, retour immédiat).
            args (optionnel) remplace le placeholder {args} des steps, ex. "MaClasseTest,AutreTest" ou "--sans-recette".
            Caractères autorisés dans args : lettres, chiffres, _ . , : = + - / espace.
            Ensuite appeler waitOperation(name) : il rend la main dès que l'opération se termine.
            """)
    public String executeOperation(
            @ToolParam(description = "Nom exact de l'opération (voir listOperations)") String name,
            @ToolParam(description = "Arguments pour {args} (optionnel)", required = false) String args) {
        return playbookService.executeOperation(name, args);
    }

    @Tool(description = """
            Attend la fin d'une opération (long-poll, max 55 s par appel) puis renvoie statut + résumé extrait du log
            (BUILD SUCCESS/FAILURE, totaux de tests, tests en échec, erreurs de compilation) + dernières lignes.
            Si l'opération tourne encore, le résultat l'indique : rappeler waitOperation. Remplace tout sleep/ping de polling.
            """)
    public String waitOperation(
            @ToolParam(description = "Nom exact de l'opération") String name,
            @ToolParam(description = "Durée max d'attente en secondes (défaut 55, plafonné à 55)", required = false) Integer maxSeconds,
            @ToolParam(description = "Lignes de log finales à joindre (défaut 12)", required = false) Integer tailLines) {
        return playbookService.waitOperation(name,
                maxSeconds != null ? maxSeconds : 55,
                tailLines != null ? tailLines : 12);
    }

    @Tool(description = """
            Statut instantané d'une opération (sans attendre) : état, step courant, durée, résumé extrait du log, dernières lignes.
            Préférer waitOperation pour suivre une opération en cours.
            """)
    public String checkOperation(
            @ToolParam(description = "Nom exact de l'opération") String name,
            @ToolParam(description = "Lignes de log finales (défaut 25)", required = false) Integer tailLines) {
        return playbookService.checkOperation(name, tailLines != null ? tailLines : 25);
    }

    @Tool(description = "Annule une opération en cours (tue le process Maven/script et ses enfants).")
    public String cancelOperation(
            @ToolParam(description = "Nom exact de l'opération") String name) {
        return playbookService.cancelOperation(name);
    }

    @Tool(description = "Force le rechargement de playbook.json (normalement automatique).")
    public String reloadPlaybook() {
        return playbookService.reload();
    }
}
