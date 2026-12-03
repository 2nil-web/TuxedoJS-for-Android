// TuxedoJS — moniteur SSH.
// Nécessite un profil nommé « nas » dans l'application, ou adaptez PROFILE_ID.
// Ce fichier est identique dans les dépôts Android et PC.

// tuxedo:permissions ["ssh.connect", "ssh.exec", "ssh.shell"]

const PROFILE_ID = "nas";

tux.render({
  v: 1,
  spec: "tuxedo-ui/1",
  id: "monitor",
  title: "Moniteur SSH",
  layout: { type: "column", gap: "sm", density: "compact" },
  state: { connected: false },
  widgets: [
    { type: "text", id: "host", text: "Connexion…", style: "subtitle" },
    { type: "text", id: "out", text: "", style: "code" },
    { type: "progress", id: "progress", label: "État", text: "connexion" },
    { type: "button", id: "stop", label: "Arrêter", style: "danger" }
  ],
  on: {
    click: { match: "#stop", lang: "js", call: "stop" },
    unmount: { lang: "js", code: "cleanup();" }
  }
});

let ssh = null;
let shell = null;

async function main() {
  try {
    ssh = await tux.ssh.connect(PROFILE_ID);
    tux.setWidget("monitor", "host", {
      text: "Connecté à " + ssh.profile.user + "@" + ssh.profile.host
    });
    tux.setWidget("monitor", "progress", { value: 1, text: "connecté" });

    shell = await ssh.shell({ cols: 100, rows: 30 });
    tux.ssh.attach(shell);

    shell.onData(chunk => {
      const old = String(tux.ui.values("monitor").out || "");
      const next = (old + chunk).slice(-8000);
      tux.setWidget("monitor", "out", { text: next });
    });

    shell.on("close", () => {
      tux.setWidget("monitor", "host", { text: "Shell fermé" });
      tux.setWidget("monitor", "progress", { value: 0, text: "fermé" });
    });

    shell.write("while true; do date '+%H:%M:%S'; uptime; sleep 5; done\n");
  } catch (err) {
    tux.setWidget("monitor", "host", {
      text: "Erreur SSH : " + err.name + " — " + err.message
    });
    tux.setWidget("monitor", "progress", { value: 0, text: "erreur" });
    tux.log("error", String(err && err.stack || err));
  }
}

function stop(ctx) {
  cleanup();
  ctx.setWidget("host", { text: "Arrêté" });
  ctx.setWidget("progress", { value: 0, text: "arrêté" });
  ctx.state.connected = false;
}

function cleanup() {
  try { if (shell) shell.close(); } catch (e) { /* ignoré */ }
  try { if (ssh) ssh.close(); } catch (e) { /* ignoré */ }
  shell = null;
  ssh = null;
  tux.ssh.detach();
}
