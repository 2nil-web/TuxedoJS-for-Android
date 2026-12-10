// TuxedoJS — contrôle d'un serveur : sonde SSH (port 22), extinction SSH, réveil WoL via Freebox.
// Combine le principe de netcat22.js (sonde) et wakeonlan-freebox.js (réveil via proxy).
// Ce fichier est identique dans les dépôts Android et PC.
// tuxedo:permissions ["ssh.connect", "ssh.exec", "net.wol"]
//
// Prérequis :
// - Profil SSH dans TuxedoSSH (PROFILE_ID) pour l'utilisateur autorisé à faire
//   "sudo /usr/sbin/poweroff" sans mot de passe (NOPASSWD dans sudoers).
// - Redirection UDP sur la Freebox : port WOL_PORT -> broadcast LAN (ex. 192.168.1.255:9).
// - Wake-on-LAN activé sur la machine cible (BIOS/UEFI + carte réseau).

// --- Configuration à adapter ---
const HOST = "192.168.1.50";          // IP ou hostname du serveur à surveiller
const PORT = 22;                       // port SSH à sonder
const PROFILE_ID = "remplacer-par-id"; // profil SSH TuxedoSSH pour l'extinction
const SHUTDOWN_CMD = "sudo /usr/sbin/poweroff";

const MAC = "AA:BB:CC:DD:EE:FF";      // MAC de la machine à réveiller
const FREEBOX_PROXY = "192.168.0.254"; // IP de la Freebox (proxy Wake-on-LAN)
const WOL_PORT = 9;                    // port UDP redirigé sur la Freebox

const POLL_MS = 5000;                  // périodicité de scrutation (ms)
const PROBE_TIMEOUT_NOTE = "sonde SSH handshake/auth";

tux.render({
  v: 1,
  spec: "tuxedo-ui/1",
  id: "powerctl",
  title: "Contrôle serveur",
  layout: { type: "column", gap: "sm", density: "compact" },
  state: { status: "unknown", busy: false, polling: false },
  widgets: [
    { type: "text", id: "target", text: "Serveur : " + HOST + ":" + PORT, style: "title" },
    { type: "text", id: "status", text: "État : scrutation initiale…", style: "subtitle" },
    { type: "text", id: "detail", text: "Sonde " + PROBE_TIMEOUT_NOTE + " toutes les " + (POLL_MS / 1000) + " s.", style: "code" },
    { type: "button", id: "action", label: "Patientez…", style: "primary" },
    { type: "button", id: "refresh", label: "Re-sonder maintenant", style: "outline" }
  ],
  on: {
    click: [
      { match: "#action", lang: "js", call: "onAction" },
      { match: "#refresh", lang: "js", call: "onRefresh" }
    ],
    unmount: { lang: "js", code: "stopPolling();" }
  }
});

let pollTimer = null;
let probing = false;

async function main() {
  await probeAndRender();
}

function setStatus(text, detail, style) {
  tux.setWidget("powerctl", "status", { text: "État : " + text, style: style || "subtitle" });
  if (detail !== undefined) tux.setWidget("powerctl", "detail", { text: String(detail) });
}

function setAction(label, style) {
  tux.setWidget("powerctl", "action", { label: label, style: style || "primary" });
}

function stopPolling() {
  if (pollTimer !== null) { clearInterval(pollTimer); pollTimer = null; }
}

// Sonde "netcat-like" sur le port SSH : un handshake ou un refus d'auth = serveur actif.
// Aucune clé/compte réel n'est utilisé.
async function isServerActive() {
  let conn = null;
  try {
    conn = await tux.ssh.connect({
      host: HOST, port: PORT, user: "probe", password: "probe", knownHost: "ignore"
    });
    return { active: true, detail: "Handshake SSH réussi" };
  } catch (err) {
    const name = String((err && err.name) || "Error");
    const msg = String((err && err.message) || err);
    if (name === "AuthError" || /auth|password|publickey|keyboard|denied/i.test(msg)) {
      return { active: true, detail: "SSH répond (" + name + ")" };
    }
    return { active: false, detail: name + " — " + msg };
  } finally {
    if (conn) { try { conn.close(); } catch (e) { /* ignore */ } }
  }
}

async function probeAndRender() {
  if (probing) return;
  probing = true;
  try {
    setStatus("sonde en cours…", "Test de " + HOST + ":" + PORT + "…");
    const r = await isServerActive();
    if (r.active) {
      setStatus("ACTIF ✅", r.detail, "success");
      setAction("Éteindre le serveur", "danger");
      tux.ui.state("powerctl").status = "active";
    } else {
      setStatus("INACTIF ❌", r.detail, "danger");
      setAction("Allumer (Wake-on-LAN)", "primary");
      tux.ui.state("powerctl").status = "inactive";
    }
  } finally { probing = false; }
}

async function onRefresh() { stopPolling(); await probeAndRender(); }

async function onAction() {
  const state = tux.ui.state("powerctl");
  if (state.busy) return;
  if (state.status === "active") await shutdownThenWait();
  else if (state.status === "inactive") await wakeThenWait();
  else await probeAndRender();
}

async function shutdownThenWait() {
  const state = tux.ui.state("powerctl");
  state.busy = true;
  stopPolling();
  setAction("Extinction en cours…", "danger");
  setStatus("extinction demandée…", "Connexion SSH au profil " + PROFILE_ID + " puis " + SHUTDOWN_CMD);

  let ssh = null;
  try {
    ssh = await tux.ssh.connect(PROFILE_ID);
    // poweroff coupe souvent la session avant le retour SSH : on tolère une erreur réseau.
    try {
      const r = await ssh.exec(SHUTDOWN_CMD);
      tux.log("info", "poweroff: code=" + r.code + " stdout=" + r.stdout + " stderr=" + r.stderr);
    } catch (execErr) {
      tux.log("warn", "exec poweroff interrompu (attendu si le serveur coupe) : " +
                      String((execErr && execErr.message) || execErr));
    }
  } catch (err) {
    const name = String((err && err.name) || "Error");
    const msg = String((err && err.message) || err);
    setStatus("erreur SSH ❌", name + " — " + msg, "danger");
    setAction("Réessayer l'extinction", "danger");
    state.busy = false;
    return;
  } finally {
    if (ssh) { try { ssh.close(); } catch (e) { /* ignore */ } }
  }

  setStatus("en cours d'extinction…", "Attente de l'arrêt (scrutation toutes les " + (POLL_MS / 1000) + " s)…");
  setAction("Attente arrêt…", "outline");

  pollTimer = setInterval(async () => {
    if (probing) return;
    probing = true;
    try {
      const r = await isServerActive();
      if (!r.active) {
        stopPolling();
        setStatus("INACTIF ❌", "Serveur éteint. " + r.detail, "danger");
        setAction("Allumer (Wake-on-LAN)", "primary");
        state.status = "inactive";
        state.busy = false;
        tux.log("info", "Serveur inactif, prêt pour un Wake-on-LAN.");
      } else {
        setStatus("en cours d'extinction…", "Toujours actif : " + r.detail);
      }
    } finally { probing = false; }
  }, POLL_MS);
}

async function wakeThenWait() {
  const state = tux.ui.state("powerctl");
  state.busy = true;
  stopPolling();

  // Envoi du paquet magique via la Freebox (proxy WoL).
  let sent = 0;
  try {
    for (let i = 0; i < 3; i++) {
      const result = tux.net.wakeOnLan(MAC, { host: FREEBOX_PROXY, port: WOL_PORT });
      sent++;
      tux.log("info", "WOL " + MAC + " via " + result.target + ":" + WOL_PORT +
                      " (" + result.bytes + " octets) [" + sent + "/3]");
    }
  } catch (err) {
    const name = String((err && err.name) || "Error");
    const msg = String((err && err.message) || err);
    setStatus("erreur WOL ❌", name + " — " + msg, "danger");
    setAction("Réessayer l'allumage", "primary");
    state.busy = false;
    return;
  }

  setStatus("démarrage demandé…", "Paquet magique envoyé (" + sent + "x) via " + FREEBOX_PROXY + ". Attente du serveur…");
  setAction("Attente démarrage…", "outline");

  pollTimer = setInterval(async () => {
    if (probing) return;
    probing = true;
    try {
      const r = await isServerActive();
      if (r.active) {
        stopPolling();
        setStatus("ACTIF ✅", "Serveur démarré. " + r.detail, "success");
        setAction("Éteindre le serveur", "danger");
        state.status = "active";
        state.busy = false;
        tux.log("info", "Serveur actif, prêt pour une extinction.");
      } else {
        setStatus("démarrage en cours…", "Pas encore actif : " + r.detail);
      }
    } finally { probing = false; }
  }, POLL_MS);
}
