package fr.ses10doigts.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import fr.ses10doigts.config.PlaybookProperties;
import fr.ses10doigts.model.PlaybookOperation;
import fr.ses10doigts.model.PlaybookStep;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;

/**
 * Service CI/CD — charge playbook.json (rechargé auto si modifié) et orchestre les opérations.
 *
 * Chaque opération tourne dans un thread dédié. Fichiers par opération dans {outputDir}/{nom}/ :
 *   output.log  : sortie complète
 *   status.json : état (RUNNING, SUCCESS, FAILED, CANCELLED), step courant, durée, args
 *   status.txt  : état seul (compat)
 *
 * Placeholder {args} dans command/localPath/remotePath, remplacé par l'argument d'executeOperation.
 */
@Service
public class PlaybookService {

    private static final Logger log = LoggerFactory.getLogger(PlaybookService.class);
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String HOST = SshConnectionManager.DEFAULT_HOST;

    /** Arguments autorisés (pas de métacaractères shell : & | ^ " % < > ; $ `). */
    private static final Pattern SAFE_ARGS = Pattern.compile("[\\w.,:=+\\-/ ]{0,300}");
    private static final int DEFAULT_LOCAL_TIMEOUT_SEC  = 2400;
    private static final int DEFAULT_REMOTE_TIMEOUT_SEC = 300;
    private static final int MAX_WAIT_SEC = 55;

    private static final Pattern P_TOTALS  = Pattern.compile("^\\[(INFO|WARNING|ERROR)\\] Tests run: \\d+.*");
    private static final Pattern P_COMPILE = Pattern.compile("^\\[ERROR\\].*\\.java:\\[\\d+.*");
    private static final Pattern P_TESTFAIL = Pattern.compile("^\\[ERROR\\]\\s+\\S+\\.\\S+(:\\d+)?\\s.*");

    private final PlaybookProperties   props;
    private final SshConnectionManager connectionManager;
    private final ObjectMapper         mapper = new ObjectMapper();

    private volatile Map<String, PlaybookOperation> operations = new LinkedHashMap<>();
    private volatile long loadedModified = -1;

    /** Opérations en cours. */
    private final Map<String, RunState> runs = new ConcurrentHashMap<>();

    private static final class RunState {
        final long startMs = System.currentTimeMillis();
        volatile Process process;
        volatile boolean cancelled;
        volatile int step;
        volatile int total;
        volatile String stepDesc = "";
    }

    public PlaybookService(PlaybookProperties props, SshConnectionManager connectionManager) {
        this.props = props;
        this.connectionManager = connectionManager;
    }

    // ─── Chargement ──────────────────────────────────────────────────────────

    @PostConstruct
    public void load() {
        reload();
    }

    public synchronized String reload() {
        File f = new File(props.getPath());
        if (!f.exists()) {
            log.warn("Playbook introuvable : {}", props.getPath());
            return "⚠️ Playbook introuvable : " + props.getPath();
        }
        try {
            PlaybookFile pf = mapper.readValue(f, PlaybookFile.class);
            operations = pf.operations != null ? pf.operations : new LinkedHashMap<>();
            loadedModified = f.lastModified();
            log.info("Playbook chargé : {} opération(s) depuis {}", operations.size(), props.getPath());
            return "✅ Playbook rechargé : " + operations.size() + " opération(s)";
        } catch (Exception e) {
            log.error("Erreur de chargement du playbook {} : {}", props.getPath(), e.getMessage());
            return "❌ Playbook invalide (ancienne version conservée) : " + e.getMessage();
        }
    }

    private void reloadIfChanged() {
        File f = new File(props.getPath());
        if (f.exists() && f.lastModified() != loadedModified) {
            reload();
        }
    }

    // ─── API publique ─────────────────────────────────────────────────────────

    public String listOperations() {
        reloadIfChanged();
        if (operations.isEmpty()) {
            return "⚠️ Aucune opération configurée. Vérifiez " + props.getPath();
        }
        StringBuilder sb = new StringBuilder();
        operations.forEach((name, op) -> {
            boolean hasArgs = op.getSteps().stream().anyMatch(s ->
                    contains(s.getCommand(), "{args}") || contains(s.getLocalPath(), "{args}")
                            || contains(s.getRemotePath(), "{args}"));
            sb.append("• ").append(name);
            if (hasArgs) sb.append(" (args)");
            if (runs.containsKey(name)) sb.append(" 🔄");
            sb.append(" — ").append(op.getDescription() == null ? "" : op.getDescription())
              .append(" [").append(op.getSteps().size()).append(" steps]\n");
        });
        return sb.toString().trim();
    }

    public String executeOperation(String name, String args) {
        reloadIfChanged();
        PlaybookOperation op = operations.get(name);
        if (op == null) {
            return "❌ Opération inconnue : '" + name + "'. Disponibles : " + String.join(", ", operations.keySet());
        }
        String a = args == null ? "" : args.trim();
        if (!SAFE_ARGS.matcher(a).matches()) {
            return "❌ args refusés (caractères autorisés : lettres chiffres _ . , : = + - / espace).";
        }
        RunState state = new RunState();
        state.total = op.getSteps().size();
        if (runs.putIfAbsent(name, state) != null) {
            return "⚠️ '" + name + "' déjà en cours → waitOperation(\"" + name + "\").";
        }

        Path outDir = operationDir(name);
        try {
            Files.createDirectories(outDir);
            Files.writeString(outDir.resolve("output.log"), "", StandardCharsets.UTF_8);
            writeStatus(outDir, name, a, "RUNNING", state, null);
        } catch (IOException e) {
            runs.remove(name);
            return "❌ Impossible de créer le répertoire de log : " + e.getMessage();
        }

        Thread thread = new Thread(() -> runOperation(name, op, a, outDir, state), "playbook-" + sanitize(name));
        thread.setDaemon(true);
        thread.start();
        return "🚀 '" + name + "' lancée" + (a.isEmpty() ? "" : " (args: " + a + ")")
                + " → waitOperation(\"" + name + "\")";
    }

    public String waitOperation(String name, int maxSeconds, int tailLines) {
        int max = Math.max(1, Math.min(maxSeconds, MAX_WAIT_SEC));
        long end = System.currentTimeMillis() + max * 1000L;
        while (runs.containsKey(name) && System.currentTimeMillis() < end) {
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        String res = checkOperation(name, tailLines);
        if (runs.containsKey(name)) {
            res += "\n⏳ Toujours en cours → rappeler waitOperation(\"" + name + "\").";
        }
        return res;
    }

    public String cancelOperation(String name) {
        RunState st = runs.get(name);
        if (st == null) return "ℹ️ '" + name + "' n'est pas en cours.";
        st.cancelled = true;
        Process p = st.process;
        if (p != null) killTree(p);
        return "🛑 Annulation demandée pour '" + name + "'.";
    }

    public String checkOperation(String name, int tailLines) {
        Path outDir = operationDir(name);
        Path statusFile = outDir.resolve("status.json");
        Path logFile = outDir.resolve("output.log");

        if (!Files.exists(statusFile)) {
            reloadIfChanged();
            return operations.containsKey(name)
                    ? "⏸ '" + name + "' jamais lancée."
                    : "❌ Opération inconnue : '" + name + "'";
        }
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> st = mapper.readValue(statusFile.toFile(), Map.class);
            String state = String.valueOf(st.get("state"));
            RunState live = runs.get(name);
            if ("RUNNING".equals(state) && live == null) {
                state = "INTERROMPU";
            }
            String icon = switch (state) {
                case "SUCCESS" -> "✅";
                case "FAILED" -> "❌";
                case "RUNNING" -> "🔄";
                case "CANCELLED" -> "🛑";
                default -> "❓";
            };
            StringBuilder sb = new StringBuilder();
            sb.append(icon).append(' ').append(state).append(" — ").append(name);
            Object args = st.get("args");
            if (args != null && !String.valueOf(args).isEmpty()) sb.append(" [").append(args).append("]");
            if (live != null) {
                sb.append(" | step ").append(live.step).append('/').append(live.total)
                  .append(" ").append(live.stepDesc)
                  .append(" | ").append((System.currentTimeMillis() - live.startMs) / 1000).append("s");
            } else {
                sb.append(" | ").append(st.get("durationSec")).append("s");
                if (st.get("failedStep") != null) {
                    sb.append(" | échec step ").append(st.get("failedStep"));
                }
                if ("INTERROMPU".equals(state)) sb.append(" | gateway redémarrée pendant l'exécution");
            }
            sb.append('\n');

            if (Files.exists(logFile)) {
                List<String> summary = new ArrayList<>();
                List<String> tail = summarize(logFile, tailLines, summary);
                if (!summary.isEmpty()) {
                    sb.append("— résumé —\n");
                    summary.forEach(l -> sb.append(l).append('\n'));
                }
                if (!tail.isEmpty()) {
                    sb.append("— fin du log —\n");
                    tail.forEach(l -> sb.append(l).append('\n'));
                }
            }
            return sb.toString().trim();
        } catch (IOException e) {
            return "❌ Erreur de lecture du statut : " + e.getMessage();
        }
    }

    // ─── Exécution ────────────────────────────────────────────────────────────

    private void runOperation(String name, PlaybookOperation op, String args, Path outDir, RunState state) {
        Path logFile = outDir.resolve("output.log");
        String finalState = "FAILED";
        Integer failedStep = null;
        try (PrintWriter out = new PrintWriter(new FileWriter(logFile.toFile(), StandardCharsets.UTF_8, true))) {
            out.println(ts() + " ═══ " + name + (args.isEmpty() ? "" : " [" + args + "]") + " ═══");
            out.flush();

            for (int i = 0; i < op.getSteps().size(); i++) {
                PlaybookStep step = op.getSteps().get(i);
                state.step = i + 1;
                state.stepDesc = step.getDescription() == null ? "" : step.getDescription();
                writeStatus(outDir, name, args, "RUNNING", state, null);
                out.println(ts() + " ── Step " + (i + 1) + "/" + op.getSteps().size() + " : "
                        + (step.getDescription() != null ? step.getDescription() : step));
                out.flush();
                try {
                    String result = executeStep(step, args, state, out);
                    out.println(result);
                    out.flush();
                } catch (Exception e) {
                    out.println("❌ ERREUR : " + e.getMessage());
                    out.flush();
                    failedStep = i + 1;
                    finalState = state.cancelled ? "CANCELLED" : "FAILED";
                    log.error("Playbook '{}' - échec step {} : {}", name, i + 1, e.getMessage());
                    return;
                }
                if (state.cancelled) {
                    finalState = "CANCELLED";
                    return;
                }
            }
            out.println(ts() + " ═══ OK : " + name + " ═══");
            out.flush();
            finalState = "SUCCESS";
        } catch (IOException e) {
            log.error("Playbook '{}' - erreur d'écriture des logs : {}", name, e.getMessage());
        } finally {
            writeStatus(outDir, name, args, finalState, state, failedStep);
            runs.remove(name);
        }
    }

    private String executeStep(PlaybookStep step, String args, RunState state, PrintWriter logOut) throws Exception {
        return switch (step.getType()) {
            case "local" -> executeLocal(sub(step.getCommand(), args),
                    step.getTimeoutSec() != null ? step.getTimeoutSec() : DEFAULT_LOCAL_TIMEOUT_SEC, state, logOut);
            case "remote" -> executeRemote(step, args);
            case "upload" -> connectionManager.uploadFile(HOST, sub(step.getLocalPath(), args), sub(step.getRemotePath(), args));
            default -> throw new IllegalArgumentException("Type de step inconnu : '" + step.getType() + "'");
        };
    }

    private String executeLocal(String command, int timeoutSec, RunState state, PrintWriter logOut)
            throws IOException, InterruptedException {
        boolean isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");
        ProcessBuilder pb = isWindows
                ? new ProcessBuilder("cmd.exe", "/c", command)
                : new ProcessBuilder("/bin/sh", "-c", command);
        pb.redirectErrorStream(true);
        Process process = pb.start();
        state.process = process;

        var inputStream = process.getInputStream();
        Thread reader = new Thread(() -> {
            byte[] buffer = new byte[4096];
            try {
                int n;
                while ((n = inputStream.read(buffer)) != -1) {
                    logOut.print(new String(buffer, 0, n, isWindows ? "Cp1252" : "UTF-8"));
                    logOut.flush();
                }
            } catch (IOException ignored) {
                // flux fermé
            }
        });
        reader.setDaemon(true);
        reader.start();

        boolean done = process.waitFor(timeoutSec, TimeUnit.SECONDS);
        if (!done) {
            killTree(process);
            reader.join(3000);
            throw new RuntimeException("Timeout " + timeoutSec + "s — process tué");
        }
        reader.join(5000);
        state.process = null;
        if (state.cancelled) throw new RuntimeException("Annulée");
        int exit = process.exitValue();
        if (exit != 0) throw new RuntimeException("Exit code " + exit);
        return "✅ exit 0";
    }

    /** Commande SSH avec timeout, runAsUser optionnel, et échec si exit code != 0. */
    private String executeRemote(PlaybookStep step, String args) throws Exception {
        String cmd = sub(step.getCommand(), args);
        int timeout = step.getTimeoutSec() != null ? step.getTimeoutSec() : DEFAULT_REMOTE_TIMEOUT_SEC;
        String runAs = step.getRunAsUser();
        Callable<String> call = () -> {
            if (runAs != null && !runAs.isBlank()) {
                String pwd = connectionManager.getConfig(HOST).getSudoPassword();
                if (pwd == null || pwd.isBlank()) {
                    throw new IllegalStateException("Aucun sudo-password configuré pour runAsUser");
                }
                String quoted = "'" + cmd.replace("'", "'\\''") + "'";
                return connectionManager.executeCommand(HOST, "-u " + runAs + " -- bash -c " + quoted, pwd);
            }
            return connectionManager.executeCommand(HOST, cmd);
        };
        ExecutorService ex = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "playbook-remote");
            t.setDaemon(true);
            return t;
        });
        Future<String> f = ex.submit(call);
        String res;
        try {
            res = f.get(timeout, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            f.cancel(true);
            throw new RuntimeException("Timeout remote " + timeout + "s");
        } catch (ExecutionException e) {
            throw new RuntimeException(e.getCause() != null ? e.getCause().getMessage() : e.getMessage());
        } finally {
            ex.shutdownNow();
        }
        if (res != null && res.startsWith("⚠️ [exit:")) {
            throw new RuntimeException(res);
        }
        return res;
    }

    private static void killTree(Process p) {
        p.descendants().forEach(ProcessHandle::destroyForcibly);
        p.destroyForcibly();
    }

    // ─── Résumé de log ────────────────────────────────────────────────────────

    /** Parcourt le log une fois : remplit summary, retourne les tailLines dernières lignes. */
    private List<String> summarize(Path logFile, int tailLines, List<String> summary) {
        Deque<String> tail = new ArrayDeque<>();
        String build = null, totals = null, totalTime = null, doneExit = null;
        List<String> compile = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                Files.newInputStream(logFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (tailLines > 0) {
                    tail.addLast(cut(line));
                    if (tail.size() > tailLines) tail.removeFirst();
                }
                if (line.contains("BUILD SUCCESS") || line.contains("BUILD FAILURE")) build = line;
                else if (line.contains("Total time:")) totalTime = line;
                else if (line.contains("DONE_EXIT")) doneExit = line;
                else if (P_TOTALS.matcher(line).matches() && !line.contains(" - in ")) totals = line;
                else if (P_COMPILE.matcher(line).matches() && compile.size() < 8) compile.add(cut(line));
                else if (line.startsWith("[ERROR]") && P_TESTFAIL.matcher(line).matches()
                        && !line.contains(".java:[") && failures.size() < 12
                        && (line.contains("Test") || line.contains(":"))) failures.add(cut(line));
            }
        } catch (IOException e) {
            summary.add("(log illisible : " + e.getMessage() + ")");
        }
        if (build != null) summary.add(build);
        if (totals != null) summary.add(totals);
        if (totalTime != null) summary.add(totalTime);
        if (doneExit != null) summary.add(doneExit);
        summary.addAll(compile);
        if (build != null && build.contains("FAILURE")) summary.addAll(failures);
        return new ArrayList<>(tail);
    }

    private static String cut(String s) {
        return s.length() > 220 ? s.substring(0, 220) + "…" : s;
    }

    // ─── Utilitaires ──────────────────────────────────────────────────────────

    private static boolean contains(String s, String sub) {
        return s != null && s.contains(sub);
    }

    private static String sub(String s, String args) {
        return s == null ? null : s.replace("{args}", args);
    }

    private Path operationDir(String name) {
        return Path.of(props.getOutputDir(), sanitize(name));
    }

    private void writeStatus(Path outDir, String name, String args, String state, RunState rs, Integer failedStep) {
        try {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("op", name);
            m.put("args", args);
            m.put("state", state);
            m.put("step", rs.step);
            m.put("totalSteps", rs.total);
            m.put("startedAt", TS.format(LocalDateTime.now().minusSeconds((System.currentTimeMillis() - rs.startMs) / 1000)));
            m.put("durationSec", (System.currentTimeMillis() - rs.startMs) / 1000);
            if (failedStep != null) m.put("failedStep", failedStep);
            mapper.writeValue(outDir.resolve("status.json").toFile(), m);
            Files.writeString(outDir.resolve("status.txt"), state, StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.error("Impossible d'écrire le status '{}' : {}", state, e.getMessage());
        }
    }

    private String sanitize(String name) {
        return name.replaceAll("[^a-zA-Z0-9_-]", "-");
    }

    private String ts() {
        return "[" + LocalDateTime.now().format(TS) + "]";
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class PlaybookFile {
        public Map<String, PlaybookOperation> operations;
    }
}
