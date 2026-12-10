// TuxedoJS — sonde « netcat -z host 22 » via le handshake SSH.
// TuxedoJS n'expose pas de socket TCP brut : on utilise tux.ssh.connect().
// Un refus d'authentification après le handshake signifie aussi : port actif.
// Ce fichier est identique dans les dépôts Android et PC.

// tuxedo:permissions ["ssh.connect"]

const HOST = "home.dplalanne.fr";
const PORT = 22;
const USER = "probe";        // utilisateur fictif : on teste le service, pas un compte
const PASSWORD = "probe";    // idem

tux.render({
  v: 1,
  spec: "tuxedo-ui/1",
  id: "netcat22",
  title: "Sonde port 22",
  layout: { type: "column", gap: "sm", density: "compact" },
  state: { host: HOST, port: PORT },
  widgets: [
    { type: "text", id: "target", text: HOST + ":" + PORT, style: "title" },
    { type: "text", id: "state", text: "Sonde en cours…", style: "subtitle" },
    { type: "text", id: "detail", text: "", style: "code" },
    { type: "button", id: "retry", label: "Re-tester", style: "primary" }
  ],
  on: {
    click: { match: "#retry", lang: "js", call: "probe" }
  }
});

async function main() {
  await probe();
}

function setResult(text, detail, style) {
  tux.setWidget("netcat22", "state", { text, style: style || "subtitle" });
  tux.setWidget("netcat22", "detail", { text: detail || "" });
}

async function probe() {
  setResult("Sonde en cours…", "Connexion TCP + handshake SSH sur " + HOST + ":" + PORT);
  tux.log("info", "Test de " + HOST + ":" + PORT + "…");

  let conn = null;
  try {
    conn = await tux.ssh.connect({
      host: HOST,
      port: PORT,
      user: USER,
      password: PASSWORD,
      knownHost: "ignore" // ne pas écrire dans known_hosts pour une simple sonde
    });

    setResult("ACTIF ✅", "Handshake SSH réussi — le serveur répond sur le port " + PORT);
    tux.log("info", HOST + ":" + PORT + " ACTIF (handshake SSH OK)");
  } catch (err) {
    const name = String((err && err.name) || "Error");
    const msg = String((err && err.message) || err);

    // Le handshake a eu lieu mais l'authentification a été refusée :
    // c'est exactement ce qu'on attend d'une sonde « netcat -z ».
    if (name === "AuthError" || /auth|password|publickey|keyboard/i.test(msg)) {
      setResult("ACTIF ✅", "SSH a répondu (authentification refusée — normal pour une sonde)");
      tux.log("info", HOST + ":" + PORT + " ACTIF (SSH a répondu : " + name + ")");
    } else {
      setResult("INACTIF ❌", name + " — " + msg, "danger");
      tux.log("warn", HOST + ":" + PORT + " INACTIF : " + name + " — " + msg);
    }
  } finally {
    if (conn) {
      try { conn.close(); } catch (e) { /* connexion déjà fermée */ }
    }
  }
}
