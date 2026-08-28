package fr.ses10doigts.model;

import java.util.ArrayList;
import java.util.List;

/**
 * Configuration d'un hôte SSH géré par la gateway (préfixe ssh.hosts[n].*).
 * Doit avoir un constructeur no-arg et des setters pour @ConfigurationProperties.
 */
public class SshHostConfig {

    private String id;
    private String host;
    private int port = 22;
    private String user;
    private String password;
    /** Mot de passe sudo pour cet hôte. Laisser vide si sudoers NOPASSWD (ex: Pi). */
    private String sudoPassword;
    /** Whitelist des services systemd gérables sur cet hôte. */
    private List<String> managedServices = new ArrayList<>();
    private List<TunnelConfig> tunnels = new ArrayList<>();

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }

    public String getHost() { return host; }
    public void setHost(String host) { this.host = host; }

    public int getPort() { return port; }
    public void setPort(int port) { this.port = port; }

    public String getUser() { return user; }
    public void setUser(String user) { this.user = user; }

    public String getPassword() { return password; }
    public void setPassword(String password) { this.password = password; }

    public String getSudoPassword() { return sudoPassword; }
    public void setSudoPassword(String sudoPassword) { this.sudoPassword = sudoPassword; }

    public List<String> getManagedServices() { return managedServices; }
    public void setManagedServices(List<String> managedServices) { this.managedServices = managedServices; }

    public List<TunnelConfig> getTunnels() { return tunnels; }
    public void setTunnels(List<TunnelConfig> tunnels) { this.tunnels = tunnels; }
}
