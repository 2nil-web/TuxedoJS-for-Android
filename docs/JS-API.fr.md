# TuxedoJS — API JavaScript v1

**Statut :** contrat proposé · **Version :** 1.0 · **Hôte :** TuxedoJS for PC / Android

Ce document définit l’API exposée aux scripts locaux. Elle est **identique** sur PC et
Android. Un script qui ne dépend que de cette API doit produire la même interface sur
les deux plateformes.

L’API étend TuxedoUI protocol v1 : les documents et le objet `ctx` restent conformes au
protocole. Les ajouts propres à TuxedoJS sont marqués **[extension]**.

---

## 1. Chargement d’un script

Un script est un fichier `.js` évalué dans un contexte QuickJS persistant.

```js
// tuxedo:permissions ["ssh.connect", "ssh.exec", "ssh.shell"]

function main() {
  tux.render({
    v: 1,
    spec: "tuxedo-ui/1",
    id: "main",
    title: "Bonjour",
    widgets: [
      { type: "text", text: "TuxedoJS est prêt.", style: "title" },
      { type: "button", id: "ping", label: "Ping SSH" }
    ],
    on: {
      click: { match: "#ping", lang: "js", call: "onPing" }
    }
  });
}

async function onPing(ctx) {
  const ssh = await tux.ssh.connect("nas");
  const r = await ssh.exec("uname -a");
  ctx.update("main", {
    widgets: [
      { type: "text", text: "TuxedoJS est prêt.", style: "title" },
      { type: "button", id: "ping", label: "Ping SSH" },
      { type: "text", text: r.stdout.trim(), style: "code" }
    ]
  });
}
```

Règles :

- Le source est évalué une fois. Les déclarations `const`, `let`, `function` et `class`
  de premier niveau restent accessibles aux gestionnaires.
- Si `main` existe, elle est appelée après l’évaluation. Elle peut être `async`.
- Sinon, le script doit appeler `tux.render(...)` au niveau supérieur.
- `main` ne reçoit aucun argument : l’API est disponible via le global `tux`.
- Les modules ECMAScript (`import`/`export`) ne sont pas pris en charge en v1.

### En-tête de permissions

```js
// tuxedo:permissions ["ssh.connect", "ssh.exec"]
```

L’en-tête doit être l’une des premières lignes. Sans en-tête, le script reçoit la
permission implicite `ui` uniquement.

Permissions reconnues :

| Permission | Autorise |
|---|---|
| `ui` | `tux.render`, `tux.update`, `tux.setWidget`, `tux.emit`, timers |
| `ssh.connect` | `tux.ssh.connect`, `tux.ssh.profiles` |
| `ssh.exec` | `conn.exec` |
| `ssh.shell` | `conn.shell`, `shell.write`, `shell.resize` |
| `net.media` | images `http(s)` dans les documents (désactivé par défaut) |
| `net.wol` | `tux.net.wakeOnLan` (paquet magique UDP broadcast) |

Une permission non déclarée provoque un `PermissionError` (promesse rejetée pour les
fonctions asynchrones, exception pour les fonctions synchrones).

---

## 2. Objet global `tux`

### 2.1 Identification

```ts
tux.version: string                  // "1.0"
tux.platform: {
  name: "pc" | "android";
  os: "windows" | "linux" | "macos" | "android";
  arch: string;                      // "x86_64", "arm64", …
  width: number;                     // largeur utile en dp/px
  height: number;
  breakpoint: "xs" | "sm" | "md" | "lg" | "xl";
  density: "compact" | "normal" | "comfortable";
}
tux.argv: string[]                   // arguments passés au script (peut être vide)
```

`tux.platform` est **la seule** différence légitime entre les plateformes. Un script ne
doit pas tester le nom de l’OS pour choisir une API : les API sont les mêmes.

### 2.2 Journalisation

```ts
tux.log(level: "debug" | "info" | "warn" | "error", message: string): void
tux.clearLog(): void
console.log(...args: any[]): void
console.info(...args: any[]): void
console.warn(...args: any[]): void
console.error(...args: any[]): void
console.debug(...args: any[]): void
console.clear(): void
```

Les messages apparaissent dans le panneau de diagnostics. `console.*` accepte plusieurs
arguments (séparés par un espace) et utilise le nom de méthode comme niveau. Les objets
ne sont pas sérialisés automatiquement : convertissez avec `JSON.stringify`.
`tux.clearLog()` et `console.clear()` vident la console ; `tux.clear()` sans argument
fait de même, tandis que `tux.clear(screenId)` vide un écran.

### 2.3 Sortie

```ts
tux.exit(code?: number): void
```

Ferme la session locale et rend la main à l’écran d’accueil. Les connexions SSH sont
fermées.

---

## 3. Interface — `tux.ui` et alias

`tux.ui` regroupe les fonctions d’interface. Les alias `tux.render`, `tux.update`,
`tux.setWidget`, `tux.renderScreen` et `tux.clear` sont équivalents.

```ts
tux.ui.render(document: object | string, options?: RenderOptions): void
tux.ui.update(screenId: string, patch: object): void
tux.ui.setWidget(screenId: string, widgetId: string, patch: object): void
tux.ui.renderScreen(screenId: string): void
tux.ui.clear(screenId: string): void
tux.ui.screens(): string[]
tux.ui.values(screenId?: string): Record<string, unknown>
```

### `render`

`document` peut être :

- un objet JavaScript décrivant un document TuxedoUI v1 ;
- une chaîne JSON stricte ;
- une chaîne JSON5 si l’application l’autorise.

```ts
interface RenderOptions {
  format?: "json" | "json5" | "auto";  // défaut : "auto" pour une chaîne, ignoré pour un objet
  replace?: boolean;                    // défaut : true ; false = mode "append"
}
```

Le document est validé et appliqué selon les règles du protocole (`mode`, `reset`,
`state`, `layout`, `theme`). Un document invalide produit un événement `error` et une
carte d’erreur ; il ne ferme pas l’application.

### `update`

Applique un correctif d’écran (mêmes champs qu’un bloc document), équivalent à
`ctx.update(screenId, patch)`. Les widgets sont fusionnés **par `id`** ; les `id`
inconnus sont ajoutés à la fin.

### `setWidget`

Corrige un widget par son `id`, y compris un widget imbriqué dans un conteneur.
Équivalent à `ctx.setWidget(widgetId, patch)`.

### `values`

Retourne les valeurs courantes des champs de l’écran (ou de tous les écrans) :
`input` → chaîne, `select` → valeur de l’option, `checkbox` → booléen.

### Exemple

```js
tux.render({
  v: 1, id: "compteur",
  state: { n: 0 },
  widgets: [
    { type: "text", id: "label", text: "n = {{state.n}}" },
    { type: "button", id: "inc", label: "+1" }
  ],
  on: {
    click: { match: "#inc", lang: "js", call: "inc" }
  }
});

function inc(ctx) {
  ctx.state.n = (ctx.state.n || 0) + 1;
  ctx.setWidget("label", { text: "n = " + ctx.state.n });
}
```

---

## 4. Événements et contexte

### 4.1 `tux.on` / `tux.off` **[extension]**

```ts
tux.on(event: string, handler: (data: unknown) => void): () => void
tux.off(event: string, handler: Function): void
tux.emit(name: string, data?: unknown): void
```

Événements locaux :

| Nom | Donnée | Moment |
|---|---|---|
| `start` | `{}` | après `main` |
| `stop` | `{}` | avant la destruction du contexte |
| `error` | `{ message, stack?, phase }` | erreur de script, de rendu ou de permission |
| `custom` | `{ name, data }` | `tux.emit` ou `ctx.emit` |
| `send` | `{ text, newline }` | `ctx.send` sans shell attaché |
| `resize` | `{ width, height, breakpoint }` | franchissement de point de rupture |

`tux.on` renvoie une fonction de désabonnement. Les gestionnaires sont appelés sur le
thread JS, dans l’ordre d’inscription.

> **Note :** `ctx.emit` envoie un événement au « serveur ». En local, le « serveur » est
> l’application : l’événement est journalisé et redistribué à `tux.on("custom", ...)`.
> Il n’est pas envoyé sur SSH.

### 4.2 Gestionnaires de document

Les gestionnaires `on` du document sont exécutés par le runtime. Ils reçoivent `ctx` :

```ts
interface Ctx {
  event: {
    type: string;
    screen: string;
    widget: string;
    value: unknown;
    values: Record<string, unknown>;
    breakpoint: string;
    time: string;
  };
  state: Record<string, unknown>;
  values: Record<string, unknown>;
  language: "js";
  screen: string;                   // [extension] identifiant de l’écran
  widget: string;                   // [extension] identifiant de l’élément ("" si écran)
  ssh: TuxSsh;                      // [extension] raccourci vers tux.ssh

  setWidget(id: string, patch: object): void;
  update(screenId: string, patch: object): void;
  render(screenId: string): void;
  emit(name: string, data?: unknown): void;
  send(text: string, newline?: boolean): void;
  log(level: string, message: string): void;
  preventDefault(): void;
  stopPropagation(): void;
  exit(): void;                     // [extension]
}
```

Le comportement de `setWidget`, `update`, `render`, `emit`, `send`, `log`,
`preventDefault` et `stopPropagation` est celui du protocole §5.3. Les correctifs sont
appliqués après le retour du gestionnaire.

### 4.3 Valeurs de retour

| Retour | Effet |
|---|---|
| `false` | équivalent à `ctx.preventDefault()` |
| objet | fusionné comme correctif dans l’écran courant |
| chaîne | émis comme événement `{event:"script", data:...}` |
| `Promise` | suivi ; le résultat est appliqué à la résolution |
| autre | ignoré |

---

## 5. Timers **[extension]**

```ts
tux.setTimeout(fn: () => void, delayMs: number): number
tux.clearTimeout(id: number): void
tux.setInterval(fn: () => void, delayMs: number): number
tux.clearInterval(id: number): void
```

Les timers sont exécutés par `pump()`. Une exception dans un timer est journalisée et
émise comme événement `error` ; elle n’arrête pas les autres timers.

Un script qui laisse un `setInterval` actif empêche l’arrêt propre : à la fermeture,
tous les timers sont annulés.

---

## 6. SSH

### 6.1 Profils

```ts
interface SshProfile {
  id: string;
  name: string;
  host: string;
  port: number;
  user: string;
  auth: "key" | "password";
  hasSecret: boolean;    // true si une clé/mot de passe est disponible
}

tux.ssh.profiles(): SshProfile[]
tux.ssh.profile(id: string): SshProfile | null
```

`profiles()` ne retourne jamais de clé, de phrase secrète ni de mot de passe. Les profils
sont créés dans l’application, comme dans TuxedoSSH.

### 6.2 Connexion

```ts
tux.ssh.connect(profileId: string, options?: ConnectOptions): Promise<SshConnection>
tux.ssh.connect(options: ConnectOptions): Promise<SshConnection>

interface ConnectOptions {
  profile?: string;       // identifiant du profil
  host?: string;          // [extension] connexion ad hoc, sans clé
  port?: number;          // défaut 22
  user?: string;
  password?: string;      // [extension] déconseillé : préférer une clé
  timeoutMs?: number;     // défaut 15000
  knownHost?: "strict" | "tofu" | "ignore"; // défaut : réglage de l’application
}
```

En v1, **une connexion par clé doit référencer un profil** (`profileId`). Les champs
`host`/`user`/`password` permettent une connexion ponctuelle sans clé, mais ne donnent
jamais accès aux clés stockées. Un `profileId` inconnu rejette avec `ProfileError`.

La promesse est résolue après le handshake, la vérification d’hôte et l’authentification.
Elle est rejetée avec :

| Erreur | Cause |
|---|---|
| `PermissionError` | permission `ssh.connect` absente |
| `ProfileError` | profil inconnu ou incomplet |
| `HostKeyError` | empreinte inconnue refusée ou changée |
| `AuthError` | authentification refusée |
| `NetworkError` | DNS, TCP, timeout |
| `SshError` | autre erreur SSH |

```ts
interface SshConnection {
  id: string;
  profile: SshProfile | null;
  connected: boolean;
  exec(command: string, options?: ExecOptions): Promise<ExecResult>;
  shell(options?: ShellOptions): Promise<SshShell>;
  close(): void;
  on(event: "close" | "error", handler: (data: unknown) => void): () => void;
}

interface ExecOptions {
  timeoutMs?: number;      // défaut 30000
  maxBytes?: number;       // défaut 1 MiB
  stdin?: string;          // [extension] écrit puis ferme stdin
}

interface ExecResult {
  code: number | null;     // null si le canal a été interrompu
  stdout: string;
  stderr: string;
  truncated: boolean;
}
```

### 6.3 Shell

```ts
interface ShellOptions {
  cols?: number;           // défaut 100
  rows?: number;           // défaut 30
  term?: string;           // défaut "xterm-256color"
}

interface SshShell {
  id: string;
  cols: number;
  rows: number;
  write(text: string): void;
  resize(cols: number, rows: number): void;
  close(): void;
  on(event: "data" | "close" | "error", handler: (data: unknown) => void): () => void;
  onData(handler: (chunk: string) => void): () => void;
}
```

Les données arrivent par morceaux UTF-8. Un caractère multi-octets n’est jamais coupé
entre deux appels : le transport conserve les octets incomplets jusqu’au morceau suivant.

### 6.4 Attachement pour `ctx.send`

```ts
tux.ssh.attach(shell: SshShell | null): void
tux.ssh.detach(): void
```

Le shell attaché reçoit `ctx.send(text, newline)`. Sans shell attaché, `ctx.send` émet
l’événement local `send` et journalise le texte. Cela permet de tester un script sans
SSH.

### 6.5 Exemple : moniteur

```js
// tuxedo:permissions ["ssh.connect", "ssh.exec", "ssh.shell"]

tux.render({
  v: 1, id: "monitor", title: "Moniteur",
  widgets: [
    { type: "text", id: "host", text: "Connexion…", style: "subtitle" },
    { type: "text", id: "out", text: "", style: "code" },
    { type: "button", id: "stop", label: "Arrêter", style: "danger" }
  ],
  on: { click: { match: "#stop", lang: "js", call: "stop" } }
});

let shell = null;

async function main() {
  const ssh = await tux.ssh.connect("nas");
  tux.setWidget("monitor", "host", { text: "Connecté à " + ssh.profile.host });
  shell = await ssh.shell({ cols: 100, rows: 30 });
  tux.ssh.attach(shell);
  shell.onData(chunk => {
    const current = tux.ui.values("monitor").out || "";
    tux.setWidget("monitor", "out", { text: (current + chunk).slice(-8000) });
  });
  shell.write("while true; do uptime; sleep 5; done\n");
}

function stop(ctx) {
  if (shell) { shell.close(); shell = null; }
  tux.ssh.detach();
  ctx.setWidget("host", { text: "Arrêté" });
}
```

### 6.7 Wake-on-LAN — `tux.net`

```ts
tux.net.wakeOnLan(mac: string, options?: {
  broadcast?: string;  // défaut "255.255.255.255" (alias de host)
  host?: string;       // nom d'hôte / IP cible (alias de broadcast)
  port?: number;       // défaut 9
}): { ok: boolean; bytes: number; mac: string; target: string }
```

Envoie le paquet magique (6 × `0xFF` + MAC répétée 16 fois) en UDP.
`host`/`broadcast` peut être un broadcast (`255.255.255.255`), un broadcast dirigé
(`192.168.1.255`) ou un nom d'hôte résolu en IPv4 (ex. `mafreebox.freebox.fr`).
Nécessite la permission `net.wol`. Les erreurs (MAC invalide, résolution, socket)
sont levées comme `WolError` ; une permission absente lève `PermissionError`.

Pour réveiller une machine sur un autre sous-réseau, utilisez un broadcast dirigé
ou un proxy WoL (ex. redirection UDP sur une Freebox).

---

## 7. JSON et formats

- Les objets JS sont convertis en JSON strict avant d’entrer dans l’`UiStore`.
- Les chaînes sont analysées en JSON strict par défaut ; JSON5 est accepté si le réglage
  de l’application l’autorise (`RenderOptions.format` permet de forcer).
- Les valeurs non sérialisables (`undefined`, fonctions, symboles) sont ignorées ou
  remplacées par `null` ; un `BigInt` provoque une `TypeError`.
- Les documents sont limités à 1 MiB.

---

## 8. Erreurs

Les erreurs synchrones sont des exceptions JavaScript avec un champ `name` :

| `name` | Cause |
|---|---|
| `PermissionError` | permission absente |
| `ValidationError` | document invalide |
| `TimeoutError` | budget d’exécution dépassé |
| `StateError` | opération impossible dans l’état courant |
| `NetworkError` | erreur réseau |
| `SshError` | erreur SSH |
| `InterruptedError` | script interrompu par le moteur |

Les promesses rejetées exposent `err.name`, `err.message` et, si disponible, `err.code`.

---

## 9. Compatibilité et tests

Un script conforme à ce document doit fonctionner sans modification sur PC et Android.
Le harnais de compatibilité :

1. exécute les exemples avec le même viewport (`360×740`, `xs` puis `md`) ;
2. compare les documents produits (JSON canonique) ;
3. vérifie les événements et les valeurs de `ctx` ;
4. vérifie les erreurs de permission.

Les scripts d’exemple se trouvent dans `examples/` et sont identiques dans les deux
dépôts.

---

## 10. Hors périmètre v1

- `fetch`/HTTP, accès fichiers, variables d’environnement.
- SFTP, tunnels, agent SSH, redirection de ports.
- Modules ES et `import`.
- Plusieurs contextes JS simultanés.
- Exécution de scripts non approuvés (réseau, dépôt distant).
