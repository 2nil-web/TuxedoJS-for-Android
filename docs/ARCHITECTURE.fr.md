# TuxedoJS — architecture

**Statut :** proposition de conception · **Version :** 0.1 · **Date :** 2026-12-03

Ce document décrit l’architecture commune aux deux applications **TuxedoJS for PC** (C++/FLTK)
et **TuxedoJS for Android** (Kotlin/Compose). Les deux bases de code restent **indépendantes** :
elles partagent un contrat (le protocole TuxedoUI et l’API JavaScript décrite dans
[`JS-API.fr.md`](JS-API.fr.md)), pas du code.

---

## 1. Objectif

TuxedoJS exécute **localement** un script JavaScript qui décrit son interface avec
TuxedoUI protocol v1. L’application est à la fois :

- le **moteur Tuxedo** : elle analyse, valide, met en page, affiche et distribue les événements ;
- l’**hôte JavaScript** : elle embarque QuickJS (Fabrice Bellard) et expose une API locale ;
- le **requêteur** : le script n’a pas besoin d’un serveur pour afficher son écran ;
- un **client SSH** : le script peut ouvrir des sessions SSH en utilisant les clés privées
  stockées par l’application, sans jamais recevoir le matériel de clé.

### Non-objectifs de la v1

- Exécuter des scripts distants ou non fiables sans confirmation de l’utilisateur.
- Exposer un terminal interactif complet à JavaScript.
- Remplacer TuxedoSSH : TuxedoJS est un runtime local, pas un client SSH généraliste.
- Harmoniser les sources PC et Android.

---

## 2. Contraintes et principes

1. **Un seul script pour les deux plateformes.** Aucune variante `if (android)` dans les
   scripts. Les différences sont exposées sous forme de données (`tux.platform`), jamais
   sous forme d’API divergentes.
2. **TuxedoUI protocol v1 est la seule description d’IHM.** Le script produit des documents
   conformes (`v`, `id`, `widgets`, `layout`, `on`, …). Les documents peuvent être fournis
   en objet JavaScript ou en chaîne JSON stricte / JSON5.
3. **QuickJS est le seul moteur de script.** Pas de WebView, pas de JSRuntime alternatif.
4. **Le contexte QuickJS est mono-thread.** Toute entrée/sortie bloquante (SSH, DNS) est
   déportée ; les résultats reviennent dans le contexte par une boucle d’événements.
5. **Le matériel de clé ne traverse jamais la frontière JS.** Un script référence un profil
   ou un identifiant de clé ; il ne peut ni lire, ni exporter, ni copier une clé privée.
6. **Le deny par défaut.** Un script sans permission déclarée ne peut pas utiliser SSH.
7. **Les deux implémentations restent simples et lisibles.** Pas de couche d’abstraction
   commune aux deux langages ; la compatibilité est assurée par les tests et la spécification.

---

## 3. Vue d’ensemble

```text
┌──────────────────────────── Application ────────────────────────────┐
│                                                                    │
│  ┌──────────────┐      documents TuxedoUI       ┌───────────────┐  │
│  │  QuickJS     │ ─────────────────────────────▶ │  UiStore      │  │
│  │  (script JS) │ ◀───────────────────────────── │  (écrans,     │  │
│  │              │      événements + ctx          │   valeurs)    │  │
│  └──────┬───────┘                                └───────┬───────┘  │
│         │ tux.ssh                                         │          │
│         ▼                                                 ▼          │
│  ┌──────────────┐                                ┌───────────────┐  │
│  │  SshManager  │  requêtes/résultats asynchrones │  Rendu natif  │  │
│  │  (worker)    │ ◀────────────────────────────▶ │  FLTK/Compose │  │
│  └──────┬───────┘                                └───────────────┘  │
│         │                                                          │
│         ▼                                                          │
│  ┌──────────────┐   clés privées, known_hosts, profils             │
│  │  KeyStore    │   (stockage privé de l’application)              │
│  └──────────────┘                                                  │
└────────────────────────────────────────────────────────────────────┘
```

Le script est évalué une fois. Il appelle `tux.render(...)` pour créer un écran. Les
événements d’interface sont renvoyés au script via les gestionnaires `on` du document,
avec un objet `ctx` conforme au §5.3 du protocole. Les appels SSH sont des promesses :
le script continue à tourner, l’application exécute l’I/O hors du thread JS, puis résout
la promesse lors du prochain `pump()`.

---

## 4. Cycle de vie d’un script

1. **Chargement** — l’utilisateur choisit un fichier `.js` (ou un exemple embarqué).
2. **Analyse des permissions** — l’en-tête `// tuxedo:permissions [...]` est lu avant
   l’exécution. Les permissions inconnues sont refusées.
3. **Création du contexte** — `JSRuntime` + `JSContext`, limites mémoire/pile, API `tux`
   installée, aucun module `std`/`os`/`fs`.
4. **Évaluation** — le source est évalué avec un budget de démarrage (5 s par défaut,
   plafond 10 s). Les erreurs sont affichées dans une carte d’erreur, pas dans la console.
5. **Démarrage** — si le script définit `function main()`, elle est appelée. Elle peut être
   `async`. Le script peut aussi appeler `tux.render(...)` au niveau supérieur.
6. **Boucle** — `pump()` est appelé par le timer de l’interface (≈ 60 Hz). Il :
   - exécute les jobs QuickJS en attente (`JS_ExecutePendingJob`) ;
   - traite les timers (`setTimeout`/`setInterval`) ;
   - draine les résultats natifs (SSH, confirmations) et résout les promesses ;
   - vérifie les budgets d’exécution et les handles asynchrones.
7. **Événements** — un clic / une saisie / un changement de viewport est converti en
   événement TuxedoUI, les gestionnaires `on` correspondants sont exécutés, puis les
   correctifs retournés sont appliqués à l’`UiStore`.
8. **Arrêt** — `tux.exit()`, fermeture de la fenêtre ou rechargement : les SSH sont fermés,
   les timers annulés, le contexte libéré.

### Règle importante : pas de réentrance

Un gestionnaire JS ne doit pas rappeler `tux.render` de manière réentrante pendant que
l’`UiStore` distribue déjà un événement. Les appels `ctx.update`/`ctx.setWidget` sont
mis en file et appliqués après le retour du gestionnaire. `tux.render` appelé depuis un
gestionnaire est autorisé mais planifié pour la fin de la distribution.

---

## 5. Intégration TuxedoUI

### 5.1 Documents acceptés

`tux.render(document)` accepte :

- un objet JavaScript (recommandé) ;
- une chaîne JSON stricte ;
- une chaîne JSON5 si le réglage de l’application l’autorise.

La validation et la mise en page réutilisent le modèle de widgets de TuxedoSSH :
`text`, `divider`, `table`, `kv`, `button`, `input`, `select`, `checkbox`, `progress`,
`image`, conteneurs `row`, `column`, `stack`, `grid`, `tabs`.

Les champs inconnus sont ignorés. Les limites du protocole s’appliquent (1 MiB par
document, icônes de quelques kilo-octets).

### 5.2 Modes

`mode` est honoré : `replace`, `append`, `clear`, `update`, ainsi que `reset` et `state`.
Un document sans `widgets` ne crée pas d’écran (comme dans le protocole).

### 5.3 Événements

Les événements du §5.1 du protocole sont pris en charge :

`mount`, `unmount`, `click`, `change`, `input`, `focus`, `blur`, `submit`, `resize`,
`error`, et les événements personnalisés émis par `ctx.emit` ou `tux.emit`.

L’ordre de distribution est celui du protocole : gestionnaires de l’élément d’abord,
puis ceux du document ; `stopPropagation` et `preventDefault` sont respectés.

### 5.4 Gestionnaires

Un gestionnaire peut être :

```json
{ "match": "#inc", "lang": "js", "call": "onIncrement" }
{ "match": "#inc", "lang": "js", "code": "ctx.state.n++;" }
```

- `call` résout une fonction globale du script. Le code du script est le registre `js` :
  il n’y a pas de table `scripts.js` séparée à charger, mais si un document en fournit
  une, elle est évaluée avant les gestionnaires.
- `code` est compilé en `(function (ctx) { ... })` et exécuté avec le `ctx` courant.
- Un gestionnaire peut être `async` ; sa promesse est suivie et son résultat appliqué
  lorsqu’elle se résout, dans la limite du budget asynchrone.
- Les valeurs de retour suivent le protocole : `false` = `preventDefault`, objet =
  correctif d’écran, chaîne = événement `script`.

### 5.5 Contexte `ctx`

Le `ctx` local implémente exactement le §5.3 du protocole :

`event`, `state`, `values`, `language`, `setWidget`, `update`, `render`, `emit`, `send`,
`log`, `preventDefault`, `stopPropagation`.

Extensions locales, documentées comme telles :

- `ctx.screen` : identifiant de l’écran courant.
- `ctx.widget` : identifiant de l’élément courant (chaîne vide si l’événement vise l’écran).
- `ctx.ssh` : raccourci vers `tux.ssh` (soumis aux permissions).
- `ctx.exit()` : ferme la session locale.

`ctx.send(text, newline)` écrit sur le shell SSH **attaché** via `tux.ssh.attach(shell)`.
Sans shell attaché, le texte est émis comme événement local `send` et journalisé ; cela
permet aux scripts de rester testables sans SSH.

---

## 6. Runtime QuickJS

### 6.1 Configuration

| Réglage | Valeur par défaut | Remarque |
|---|---|---|
| Version QuickJS | 2026-06-04 | source officielle Bellard, MIT |
| Mémoire | 64 MiB | `JS_SetMemoryLimit` |
| Pile | 1 MiB | `JS_SetMaxStackSize` |
| Taille de script | 1 MiB | avant évaluation |
| Budget démarrage | 5 s | plafond 10 s |
| Budget gestionnaire sync | 100 ms | plafond 1 s, comme le protocole |
| Budget gestionnaire async | 5 s | annulé si la promesse ne se résout pas |
| Budget `pump` | 16 ms | au-delà, on rend la main à l’UI |
| Sortie `exec` max | 1 MiB | stdout + stderr, tronqué avec drapeau |
| Événement `data` max | 64 KiB | découpage UTF-8 sûr |

### 6.2 Interruption

`JS_SetInterruptHandler` compare l’horloge monotone à l’échéance courante. En cas de
dépassement, le handler lève une exception `InterruptedError`, l’application émet un
événement `error` et poursuit l’affichage (le protocole impose de ne pas casser l’écran).

### 6.3 Modules

Aucun module Node.js. Les scripts sont des scripts classiques (pas de `import`/`export`
dans la v1) pour rester compatibles avec l’évaluation simple de QuickJS. Une évolution
pourra ajouter des modules QuickJS explicites.

### 6.4 API installée

L’objet global `tux` est créé à partir de fonctions C (PC) ou JNI (Android). Il ne donne
accès à aucune primitive dangereuse :

- pas de `std`, `os`, `require`, `process`, `fetch`, `XMLHttpRequest` ;
- pas d’accès direct au système de fichiers ;
- pas d’accès aux variables d’environnement ;
- pas d’accès aux clés privées.

Le détail des signatures est dans [`JS-API.fr.md`](JS-API.fr.md).

---

## 7. Modèle asynchrone

QuickJS n’a pas de boucle d’événements intégrée. TuxedoJS fournit :

- des promesses pour `tux.ssh.connect`, `conn.exec`, `conn.shell` ;
- `tux.setTimeout` / `tux.setInterval` ;
- une file de résultats natifs drainée par `pump()`.

### Séquence d’un `exec`

```text
script                runtime                SshManager (worker)
  │ tux.ssh.connect()    │                         │
  │─────────────────────▶│  requête native         │
  │  Promise (pending)   │────────────────────────▶│  TCP + handshake + auth
  │                      │                         │  (clé lue dans le KeyStore)
  │                      │◀────────────────────────│  résultat
  │                      │  resolve + pump         │
  │◀─────────────────────│                         │
  │ conn.exec("uname")   │                         │
  │─────────────────────▶│  requête native         │
  │  Promise (pending)   │────────────────────────▶│  canal exec
  │                      │◀────────────────────────│  stdout/stderr/code
  │◀─────────────────────│  resolve                │
```

Aucune fonction JS n’est appelée depuis le worker. Le worker ne touche jamais au
`JSContext`. Sur Android, le worker est Kotlin (`Dispatchers.IO`, sshlib) ; sur PC, c’est
un thread C++ (`libssh2`).

---

## 8. SSH et clés embarquées

### 8.1 Profils

Un profil contient : `id`, `name`, `host`, `port`, `user`, `auth` (`key` ou `password`),
et une référence à une clé stockée. **Le script ne voit que `id`, `name`, `host`, `port`,
`user`, `auth`, `hasSecret`.**

Les profils sont gérés par l’application (écran « Connexions »), comme dans TuxedoSSH.
Un script peut lister les profils et se connecter par identifiant :

```js
const p = tux.ssh.profiles().find(p => p.name === "NAS");
const ssh = await tux.ssh.connect(p.id);
```

### 8.2 Clés

- **Android** : clés importées ou embarquées dans `assets/keys/`, copiées dans le stockage
  privé (`filesDir/keys`) au premier lancement. Les métadonnées sont dans les préférences
  privées. Une évolution chiffrera les clés avec Android Keystore (AES-GCM).
- **PC** : clés importées dans `%APPDATA%\TuxedoJS\keys` (Windows) ou
  `$XDG_DATA_HOME/tuxedojs/keys` (Linux), permissions 0600. Des clés peuvent être
  compilées dans le binaire pour un usage « appliance » ; c’est explicitement signalé
  comme moins sûr.

Le matériel de clé n’est jamais exposé à `tux.ssh`. Les fonctions acceptent un
`profileId`, jamais un chemin ni une chaîne PEM.

### 8.3 Vérification de l’hôte

Les empreintes sont conservées dans un `known_hosts` applicatif. À la première connexion,
l’application demande confirmation (empreinte SHA-256). Un changement d’empreinte bloque
la connexion et émet une erreur explicite. Le script ne peut pas contourner ce contrôle.

### 8.4 Permissions SSH

Permissions reconnues :

| Permission | Effet |
|---|---|
| `ssh.connect` | autorise `tux.ssh.connect` |
| `ssh.exec` | autorise `conn.exec` |
| `ssh.shell` | autorise `conn.shell` et `shell.write` |
| `net.media` | autorise les images `http(s)` (désactivé par défaut) |
| `net.wol` | autorise `tux.net.wakeOnLan` (UDP broadcast, paquet magique) |

Sans permission, l’appel rejette la promesse avec `PermissionError`. L’application peut
accorder une permission pour un script donné (mémorisée par hash du source) après
confirmation de l’utilisateur.

---

## 9. Spécificités PC (C++ / FLTK)

- **Thread JS = thread principal FLTK.** Les callbacks FLTK, les timers et les documents
  sont traités sur ce thread. Un `Fl::add_timeout(0.016, pump)` assure la boucle.
- **UiStore** : magasin d’écrans indépendant du terminal, inspiré de `SessionModel` mais
  sans `StreamParser`/`TerminalBuffer`.
- **Rendu** : réutilisation de `WidgetRender` (FLTK) avec une interface hôte minimale
  (`values`, callbacks de valeur et de bouton) pour supprimer le couplage à `SessionModel`.
- **SSH** : `SshManager` + `libssh2` (comme TuxedoSSH), avec canaux `exec` et `shell`.
  Un thread I/O par connexion ou un thread unique avec `poll` ; les résultats sont
  déposés dans une file protégée par mutex, drainée par `pump()`.
- **Fenêtre principale** : barre d’outils (Ouvrir, Recharger, journaux, profils SSH),
  zone d’écran défilante, panneau de diagnostics repliable.
- **Build** : Makefile MSYS2 (UCRT64) + projet Visual Studio optionnel ; QuickJS compilé
  en bibliothèque statique ; FLTK et libssh2 comme TuxedoSSH.

## 10. Spécificités Android (Kotlin / Compose)

- **Thread moteur dédié** (`HandlerThread`) pour QuickJS. Les appels JNI sont sérialisés.
  Les documents et diagnostics sont renvoyés à l’UI sous forme de JSON, appliqués sur le
  thread principal.
- **UiStore Kotlin** : équivalent du magasin PC, avec le modèle `Widget`/`Screen` existant
  et le rendu Compose de `WidgetViews.kt`.
- **JNI** : `libtuxjs.so` contient QuickJS + `quickjs_jni.c`. Le pont expose
  `nativeCreate`, `nativeEval`, `nativeDispatch`, `nativePump`, `nativeResolve`,
  `nativeSetViewport`, `nativeDestroy`.
- **SSH** : ConnectBot `sshlib` (comme TuxedoSSH Android) sur `Dispatchers.IO`. Le natif
  émet des requêtes `onSshRequest` ; Kotlin les exécute et appelle `nativeResolve`.
- **Stockage** : `filesDir/keys`, `SharedPreferences` pour profils/known_hosts ; import
  via `ACTION_OPEN_DOCUMENT`, comme TuxedoSSH.
- **UI** : `MainActivity` Compose, écran de script, sélecteur de fichier, écran des
  profils, panneau de journaux.

---

## 11. Structure des dépôts

### `.5-TuxedoJS-for-PC`

```text
docs/                  architecture, API JS, décisions
examples/              scripts .js identiques aux exemples Android
src/
  main.cpp
  core/                Json, Widgets, UiStore, Interpolation, QuickJS host
  ssh/                 SshManager, SshTransport (libssh2)
  ui/                  MainWindow, WidgetRender, ProfilesDialog
  data/                Store (profils, clés, known_hosts)
third_party/quickjs/   source QuickJS (vendorisée)
tools/                 scripts de vendorisation, harnais de test
Makefile
```

### `.4-TuxedoJS-for-Android`

```text
docs/                  mêmes documents de contrat
examples/              mêmes scripts
app/src/main/cpp/      quickjs_jni.c, CMakeLists.txt, third_party/quickjs
app/src/main/kotlin/org/tuxjs/
  MainActivity.kt
  engine/              JsEngine (JNI), ScriptHost, UiStore
  core/                Json, Widgets, Layout, Icons, Interpolation
  ssh/                 SshManager (sshlib), KeyStore
  ui/                  Compose screens
app/src/main/res/      thème, chaînes, icônes
```

Les scripts d’exemple sont **copiés à l’identique** dans les deux dépôts. Un test de
compatibilité vérifie que les deux runtimes produisent les mêmes documents pour les
mêmes entrées.

---

## 12. Sécurité

| Risque | Mesure |
|---|---|
| Script malveillant | permissions explicites, pas d’I/O implicite, timeouts, limites mémoire |
| Exfiltration de clé | clés jamais exposées ; profils référencés par id ; pas de lecture de fichier |
| Hôte usurpé | known_hosts + confirmation d’empreinte |
| Déni de service | budgets d’exécution, taille max des sorties, backpressure |
| Injection de commande | `exec` reçoit une chaîne unique ; le script est responsable de son contenu ; pas d’interpolation shell côté hôte |
| Journaux | pas de secret dans les logs ; `ctx.log` filtre les champs sensibles connus |
| Scripts non fiables | exécution locale uniquement après action de l’utilisateur ; pas de chargement réseau |

---

## 13. Jalons

| Jalon | Contenu | Critère de sortie |
|---|---|---|
| **M0** | Spécifications, structure, exemples, scripts de vendorisation | Les deux dépôts contiennent le contrat et les exemples |
| **M1** | PC : QuickJS + UiStore + rendu + événements | `hello.js` et `dashboard.js` fonctionnent sans SSH |
| **M2** | PC : profils, clés, known_hosts, `exec`/`shell` | Un script se connecte à une machine réelle et affiche `uname -a` |
| **M3** | Android : JNI QuickJS + UiStore + Compose | Les mêmes scripts fonctionnent sur Android |
| **M4** | Android : profils, clés, `exec`/`shell` | Connexion réelle depuis Android |
| **M5** | Finition : permissions, erreurs, i18n, paquetage | Builds reproductibles, harnais de conformité |

---

## 14. Décisions à valider

1. **Style de script** : `tux.render(...)` au niveau supérieur + `main()` optionnelle
   (choisi), ou uniquement une fonction `main(tux)` ?
2. **Promesses** : API SSH entièrement asynchrone (choisi), ou callbacks uniquement ?
3. **Thread Android** : moteur sur thread dédié (choisi) ou thread principal avec timeouts ?
4. **Clés embarquées** : support des clés dans `assets/keys` (choisi) avec avertissement,
   ou seulement import utilisateur ?
5. **Nom du paquet Android** : `org.tuxjs` (proposé).
6. **Binaire PC** : `tuxjs` (proposé).
