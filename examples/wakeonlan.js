// TuxedoJS - Wake-on-LAN.
// Deux chemins possibles :
//   - "lan"   : broadcast dirige du LAN (PC derriere la Freebox)
//   - "proxy" : proxy WoL public (Freebox / routeur depuis l'exterieur)
//   - "both"  : envoie aux deux (utile si le script doit tourner dans les deux contextes)
// Script identique sur PC et Android. Necessite la permission "net.wol".

// tuxedo:permissions ["net.wol"]

// --- Configuration ---
const SCREEN = "wol";

// "lan" | "proxy" | "both"
const MODE = "lan";

const MAC = "00:e0:4c:68:00:22";        // machine a reveiller
const LAN_BROADCAST = "192.168.1.255";  // broadcast du LAN (Freebox : 192.168.1.0/24)
const PROXY_HOST = "82.64.227.130";     // IP publique du proxy WoL (ta Freebox)
const PORT = 9;                         // port UDP (9 = standard, parfois 7)
const COUNT = 3;                        // paquets par cible
const GAP_MS = 250;                     // delai entre deux paquets

function targets() {
  var list = [];
  if (MODE === "lan" || MODE === "both") {
    list.push({ label: "LAN", host: LAN_BROADCAST });
  }
  if (MODE === "proxy" || MODE === "both") {
    list.push({ label: "proxy", host: PROXY_HOST });
  }
  if (list.length === 0) list.push({ label: "LAN", host: LAN_BROADCAST });
  return list;
}

tux.render({
  v: 1,
  spec: "tuxedo-ui/1",
  id: SCREEN,
  title: "Wake-on-LAN",
  layout: { type: "column", gap: "sm", density: "compact" },
  widgets: [
    { type: "text", id: "title", text: "Reveil du serveur", style: "title" },
    { type: "text", id: "mac", text: "MAC : " + MAC, style: "subtitle" },
    { type: "text", id: "route", text: "Mode : " + MODE, style: "subtitle" },
    { type: "text", id: "status", text: "Pret", style: "subtitle" },
    { type: "text", id: "detail", text: "Cibles : " + targets().map(function (t) { return t.host + ":" + PORT; }).join(", "), style: "code" },
    { type: "button", id: "wake", label: "Envoyer le paquet magique", style: "primary" }
  ],
  on: {
    click: { match: "#wake", lang: "js", call: "wake" }
  }
});

function wake() {
  var jobs = [];
  targets().forEach(function (t) {
    for (var i = 0; i < COUNT; i++) jobs.push(t);
  });

  var sent = 0;

  tux.setWidget(SCREEN, "status", { text: "Envoi en cours...", style: "subtitle" });

  function sendNext() {
    if (sent >= jobs.length) {
      tux.setWidget(SCREEN, "status", {
        text: "Termine - " + sent + " paquets envoyes",
        style: "success"
      });
      return;
    }

    var target = jobs[sent];
    try {
      var result = tux.net.wakeOnLan(MAC, { host: target.host, port: PORT });
      sent++;
      tux.setWidget(SCREEN, "status", {
        text: "Paquet " + sent + "/" + jobs.length + " -> " + target.label,
        style: "success"
      });
      tux.setWidget(SCREEN, "detail", {
        text: result.bytes + " octets vers " + result.target + ":" + PORT +
              " (MAC " + result.mac + ")"
      });
      tux.log("info", "WOL " + MAC + " -> " + target.label + " " +
                      result.target + ":" + PORT + " (" + result.bytes + " octets)");
    } catch (err) {
      var name = String((err && err.name) || "Error");
      var message = String((err && err.message) || err);
      tux.setWidget(SCREEN, "status", { text: "Echec", style: "danger" });
      tux.setWidget(SCREEN, "detail", { text: name + " : " + message });
      tux.log("error", name + " : " + message);
      return;
    }

    tux.setTimeout(sendNext, GAP_MS);
  }

  sendNext();
}
