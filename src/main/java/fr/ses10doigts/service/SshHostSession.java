package fr.ses10doigts.service;

import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.SftpException;
import fr.ses10doigts.model.SshHostConfig;
import fr.ses10doigts.model.TunnelConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.OutputStream;
import java.util.List;

/**
 * Encapsule une session SSH (JSch) vers UN hôte distant : connexion, tunnels
 * port-forwarding, exécution de commandes et upload SFTP.
 *
 * Une instance par hôte configuré (voir SshHostConfig / ssh.hosts[n].*).
 * Gérée par SshConnectionManager — ne pas instancier directement ailleurs.
 */
public class SshHostSession {

    private static final Logger log = LoggerFactory.getLogger(SshHostSession.class);

    private final SshHostConfig config;
    private Session session;
    private boolean manualDisconnect = false;

    public SshHostSession(SshHostConfig config) {
        this.config = config;
    }

    public SshHostConfig getConfig() {
        return config;
    }

    public synchronized void connect() throws Exception {
        if (session != null && session.isConnected()) {
            return;
        }

        JSch jsch = new JSch();
        session = jsch.getSession(config.getUser(), config.getHost(), config.getPort());
        session.setPassword(config.getPassword());
        session.setConfig("StrictHostKeyChecking", "no");
        session.connect();

        for (TunnelConfig tunnel : config.getTunnels()) {
            session.setPortForwardingL(tunnel.getLocalPort(), tunnel.getRemoteHost(), tunnel.getRemotePort());
            logInfo("Tunnel actif : " + tunnel);
        }
        logInfo("Connecté à " + config.getHost() + ":" + config.getPort());
    }

    public synchronized void disconnect() {
        manualDisconnect = true;
        closeSession();
    }

    public synchronized void reconnect() {
        manualDisconnect = false;
        closeSession();
    }

    public synchronized boolean isConnected() {
        return session != null && session.isConnected();
    }

    public boolean isManualDisconnect() {
        return manualDisconnect;
    }

    public List<TunnelConfig> getTunnels() {
        return config.getTunnels();
    }

    /** Appelé périodiquement par SshConnectionManager pour la reconnexion automatique. */
    public void checkConnection() {
        if (!isConnected() && !manualDisconnect) {
            try {
                logInfo("Tentative de connexion...");
                connect();
            } catch (Exception e) {
                logInfo("Erreur de connexion : " + e.getMessage());
                closeSession();
            }
        }
    }

    public String executeCommand(String command, String sudoPassword) throws Exception {
        if (!isConnected()) {
            throw new IllegalStateException("Non connecté à l'hôte SSH '" + config.getId() + "'");
        }

        ChannelExec channel = (ChannelExec) session.openChannel("exec");
        if (sudoPassword != null) {
            channel.setCommand("sudo -S " + command);
        } else {
            channel.setCommand(command);
        }

        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        ByteArrayOutputStream errorStream = new ByteArrayOutputStream();
        channel.setOutputStream(outputStream);
        channel.setErrStream(errorStream);

        OutputStream stdin = channel.getOutputStream();
        channel.connect();

        if (sudoPassword != null) {
            stdin.write((sudoPassword + "\n").getBytes());
            stdin.flush();
        }

        int exitStatus;
        try {
            while (!channel.isClosed()) {
                Thread.sleep(100);
            }
            exitStatus = channel.getExitStatus();
        } finally {
            channel.disconnect();
        }

        String output = outputStream.toString();
        String error = errorStream.toString();

        if (sudoPassword != null && error.contains("[sudo]")) {
            // Bannière de prompt sudo ("[sudo] Mot de passe de X :") — pas toujours suivie
            // d'un \n (sudo n'en émet pas quand rien d'autre n'est écrit sur stderr après),
            // donc le \n de fin doit être optionnel pour que le nettoyage s'applique aussi
            // en cas de succès silencieux.
            error = error.replaceAll("(?m)^\\[sudo\\][^\\r\\n]*\\r?\\n?", "").trim();
        }

        String combined = (output + (error.isEmpty() ? "" : "\n[stderr] " + error)).trim();
        return exitStatus != 0
                ? "⚠️ [exit: " + exitStatus + "]\n" + combined
                : combined;
    }

    public String executeCommand(String command) throws Exception {
        return executeCommand(command, null);
    }

    public String uploadFile(String localPath, String remotePath) throws Exception {
        if (!isConnected()) {
            throw new IllegalStateException("Non connecté à l'hôte SSH '" + config.getId() + "'");
        }

        File localFile = new File(localPath);
        if (!localFile.exists()) {
            throw new IllegalArgumentException("Fichier source introuvable : " + localPath);
        }
        if (!localFile.isFile()) {
            throw new IllegalArgumentException("Le chemin source n'est pas un fichier : " + localPath);
        }

        long fileSize = localFile.length();
        long startTime = System.currentTimeMillis();

        ChannelSftp sftp = null;
        try {
            sftp = (ChannelSftp) session.openChannel("sftp");
            sftp.connect();

            int lastSlash = remotePath.lastIndexOf('/');
            if (lastSlash > 0) {
                mkdirRemote(sftp, remotePath.substring(0, lastSlash));
            }

            sftp.put(localPath, remotePath, ChannelSftp.OVERWRITE);

            long elapsed = System.currentTimeMillis() - startTime;
            double speed = elapsed > 0 ? (fileSize / 1024.0 / 1024.0) / (elapsed / 1000.0) : 0;

            String result = String.format("Upload reussi : %s -> %s (%s en %.1fs a %.1f MB/s)",
                    localFile.getName(), remotePath,
                    formatSize(fileSize), elapsed / 1000.0, speed);
            logInfo(result);
            return result;
        } finally {
            if (sftp != null && sftp.isConnected()) {
                sftp.disconnect();
            }
        }
    }

    private void mkdirRemote(ChannelSftp sftp, String remoteDir) {
        String[] parts = remoteDir.split("/");
        StringBuilder current = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) {
                current.append("/");
                continue;
            }
            if (!current.isEmpty() && current.charAt(current.length() - 1) != '/') {
                current.append("/");
            }
            current.append(part);
            try {
                sftp.mkdir(current.toString());
            } catch (SftpException ignored) {
                // Répertoire déjà existant.
            }
        }
    }

    private String formatSize(long bytes) {
        if (bytes < 1_024L) {
            return bytes + " B";
        }
        if (bytes < 1_024L * 1_024) {
            return String.format("%.1f KB", bytes / 1_024.0);
        }
        if (bytes < 1_024L * 1_024 * 1_024) {
            return String.format("%.1f MB", bytes / (1_024.0 * 1_024));
        }
        return String.format("%.1f GB", bytes / (1_024.0 * 1_024 * 1_024));
    }

    private synchronized void closeSession() {
        if (session != null && session.isConnected()) {
            session.disconnect();
            logInfo("Connexion SSH fermée.");
        }
        session = null;
    }

    private void logInfo(String message) {
        log.info("[{}] {}", config.getId(), message);
    }
}
