# SSH Tunnel Gateway

Gateway Spring Boot exposant un serveur MCP (Model Context Protocol) pour permettre a Claude (Cowork) de gerer le serveur distant et les builds locaux.

## Demarrage

Le gateway se lance via `launch.vbs` (dans le dossier Startup Windows pour un demarrage automatique a la session).

```
D:\Installs\Ssh-tunnel\
|-- launch.vbs             -> demarre le gateway (avec systray), lance au demarrage Windows
|-- startTunnels.bat       -> lance par launch.vbs, boucle de restart integree
|-- ssh-tunnel-gateway.jar -> JAR deploye (nom stable, sans version)
|-- application.properties -> configuration complete
|-- playbook.json          -> operations CI/CD par projet
|-- local-safe.json        -> commandes locales autorisees (PERMANENT)
`-- logs/
    `-- gateway.log        -> log applicatif principal (HTTP/MCP, SSH/tunnels, systray)
```

La fenetre de logs du systray affiche le meme flux que celui ecrit dans `logs/gateway.log`
via le pipeline unique `SLF4J -> Logback`.

## Fonctionnalites MCP

### Statut & connexion SSH

| Tool | Description |
|------|-------------|
| `getStatus()` | Statut global : connexion SSH, tunnels actifs, services gerables |
| `reconnect()` | Force la reconnexion SSH si la connexion est tombee |
| `disconnect()` | Deconnecte manuellement (suspend la reconnexion automatique) |

### Services systemd (serveur distant)

| Tool | Description |
|------|-------------|
| `getAllServicesStatus()` | Etat de tous les services whitelist en une passe |
| `getServiceLogs(name, lines)` | `journalctl` - N dernieres lignes |

Les services autorises sont definis dans `application.properties` (`gateway.managed-services`).

### Acces local (machine Windows)

| Tool | Description |
|------|-------------|
| `readLocalFile(path)` | Lecture d'un fichier local (max 512 KB) |
| `listLocalDir(path)` | Listage d'un repertoire local |
| `getLocalSystemInfo()` | CPU, RAM, disques de la machine locale |
| `getLocalSafeList()` | Affiche les commandes/chemins approuves |
| `execLocalCommand(cmd, scope)` | Execute une commande locale (workflow de permission) |
| `writeLocalFile(path, content, scope)` | Ecrit un fichier local (workflow de permission) |

Les commandes locales necessitent une approbation : `ONCE`, `SESSION` ou `PERMANENT`.
Les commandes PERMANENT sont persistees dans `local-safe.json`.

### Transfert de fichiers

| Tool | Description |
|------|-------------|
| `uploadFile(localPath, remotePath)` | Transfere un fichier local -> serveur distant via SFTP |

### CI/CD - Playbook

| Tool | Description |
|------|-------------|
| `listOperations()` | Liste les operations configurees dans `playbook.json` |
| `executeOperation(name)` | Lance une operation en arriere-plan (async) |
| `checkOperation(name, lines)` | Statut + dernieres lignes de log |

#### Structure du playbook.json

```json
{
  "operations": {
    "build:mon-projet": {
      "description": "Build Maven local",
      "steps": [
        { "type": "local",  "command": "..." },
        { "type": "remote", "command": "systemctl restart mon-service" },
        { "type": "upload", "localPath": "...", "remotePath": "..." }
      ]
    }
  }
}
```

Types de step : `local` (Windows), `remote` (SSH), `upload` (SFTP).
La version du JAR est lue automatiquement depuis le `pom.xml` du projet.

Les logs d'execution des operations sont ecrits dans `C:\temp\gateway-ops\{nom-operation}\output.log`.

### Logging

Toutes les requetes `HTTP/MCP`, les evenements `SSH/tunnels` et les actions `systray`
passent par un pipeline unique `SLF4J -> Logback`.

Le fichier principal est configure via :

```properties
gateway.log.path=D:\\Installs\\Ssh-tunnel\\logs\\gateway.log
```

### Redemarrage du gateway

| Tool | Description |
|------|-------------|
| `restartGateway()` | Demande un redemarrage via le watcher (connexion MCP coupee ~3s puis retablie) |

Le redemarrage fonctionne via un fichier trigger (`restart.trigger`) et une boucle dans `startTunnels.bat` :
1. Le gateway ecrit `restart.trigger` puis appelle `System.exit(0)`
2. Le bat detecte le trigger, le supprime, et relance le JAR automatiquement

Aucun processus externe requis - la boucle est integree au lanceur.

## Configuration (application.properties)

```properties
# SSH
ssh.host=...
ssh.port=22
ssh.user=...
ssh.password=...
ssh.check-interval=10

# Tunnels port-forwarding
ssh.tunnels[0].local-port=3307
ssh.tunnels[0].remote-host=127.0.0.1
ssh.tunnels[0].remote-port=3306

# Gateway
gateway.managed-services=tor,mariadb
gateway.sudo-password=...
gateway.restart-trigger-path=D:\\Installs\\Ssh-tunnel\\restart.trigger
gateway.log.path=D:\\Installs\\Ssh-tunnel\\logs\\gateway.log

# Acces local
local.safe-list-path=D:\\Installs\\Ssh-tunnel\\local-safe.json

# CI/CD Playbook
playbook.path=D:\\Installs\\Ssh-tunnel\\playbook.json
playbook.output-dir=C:\\temp\\gateway-ops
```

## Build

```bash
mvn clean package -DskipTests
```
