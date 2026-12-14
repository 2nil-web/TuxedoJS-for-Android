// TuxedoJS - Wake-on-LAN adaptatif (PC / Android).
//
// Le script detecte d'abord s'il tourne sur le LAN de la Freebox :
//   - interface locale dans le meme sous-reseau que LAN_BROADCAST
//       -> envoi direct au broadcast du LAN (on est derriere la Freebox)
//   - aucune interface locale sur ce reseau
//       -> envoi a l'IP publique / au proxy WoL de la Freebox
//   - API tux.net.interfaces() indisponible (ancien binaire)
//       -> envoi aux deux cibles
//
// Necessite la permission "net.wol".

// tuxedo:permissions ["net.wol"]

// --- Configuration ---
const SCREEN = "adaptative-wol";

const MAC = "00:XX:XX:XX:XX:XX";        // machine a reveiller
const LAN_BROADCAST = "192.168.1.255";  // broadcast du LAN ou se trouve le serveur
const PROXY_HOST = "XX.XX.XXX.XXX";     // IP publique / proxy WoL de la Freebox
const PORT = 9;                         // port UDP (9 = standard, parfois 7)
const COUNT = 3;                        // paquets par cible
const GAP_MS = 250;                     // delai entre deux paquets

// --- Detection reseau ---

function ipToInt(ip) {
  var parts = String(ip || "").split(".");
  if (parts.length !== 4) return null;
  var n = 0;
  for (var i = 0; i < 4; i++) {
    var v = parseInt(parts[i], 10);
    if (isNaN(v) || v < 0 || v > 255) return null;
    n = n * 256 + v;
  }
  return n >>> 0;
}

function sameSubnet(address, netmask, other) {
  var a = ipToInt(address);
  var m = ipToInt(netmask);
  var b = ipToInt(other);
  if (a === null || m === null || b === null || m === 0) return false;
  return ((a & m) >>> 0) === ((b & m) >>> 0);
}

function detect() {
  if (!tux.net || typeof tux.net.interfaces !== "function") {
    return {
      mode: "both",
      iface: null,
      reason: "tux.net.interfaces() indisponible dans ce binaire : envoi LAN + proxy."
    };
  }

  var list = [];
  try { list = tux.net.interfaces() || []; } catch (e) {
    return {
      mode: "both",
      iface: null,
      reason: "Lecture des interfaces impossible : envoi LAN + proxy."
    };
  }

  for (var i = 0; i < list.length; i++) {
    var it = list[i] || {};
    if (!it.address || !it.netmask) continue;
    if (sameSubnet(it.address, it.netmask, LAN_BROADCAST)) {
      return {
        mode: "lan",
        iface: it,
        reason: "Interface " + it.address + "/" + it.prefix +
                " detectee sur le LAN cible : envoi direct (broadcast)."
      };
    }
  }

  if (list.length === 0) {
    return {
      mode: "both",
      iface: null,
      reason: "Aucune interface exploitable : envoi LAN + proxy par securite."
    };
  }

  return {
    mode: "proxy",
    iface: null,
    reason: "Aucune interface locale sur " + LAN_BROADCAST +
            " : le PC est hors du LAN, envoi via la Freebox."
  };
}

function targetsFor(route) {
  if (route.mode === "lan") {
    var host = (route.iface && route.iface.broadcast) ? route.iface.broadcast : LAN_BROADCAST;
    return [{ label: "LAN", host: host }];
  }
  if (route.mode === "proxy") {
    return [{ label: "proxy", host: PROXY_HOST }];
  }
  return [
    { label: "LAN", host: LAN_BROADCAST },
    { label: "proxy", host: PROXY_HOST }
  ];
}

function modeLabel(route) {
  if (route.mode === "lan") return "Derriere la Freebox (LAN detecte)";
  if (route.mode === "proxy") return "Depuis l'exterieur (hors LAN)";
  return "Detection indisponible (LAN + proxy)";
}

function targetsLabel(route) {
  return targetsFor(route).map(function (t) {
    return t.label + " " + t.host + ":" + PORT;
  }).join(" + ");
}

function showRoute(route) {
  tux.setWidget(SCREEN, "mode", {
    text: modeLabel(route),
    style: route.mode === "proxy" ? "subtitle" : "success"
  });
  tux.setWidget(SCREEN, "targets", { text: "Cible : " + targetsLabel(route) });
  tux.setWidget(SCREEN, "detail", { text: route.reason });
}

// --- Interface ---

var ROUTE = detect();

tux.render({
  v: 1,
  spec: "tuxedo-ui/1",
  id: SCREEN,
  title: "Wake-on-LAN adaptatif",
  layout: { type: "column", gap: "sm", density: "compact" },
  widgets: [
    { type: "text", id: "title", text: "Reveil du serveur", style: "title" },
    { type: "text", id: "mac", text: "MAC : " + MAC, style: "subtitle" },
    { type: "text", id: "mode", text: modeLabel(ROUTE), style: "success" },
    { type: "text", id: "targets", text: "Cible : " + targetsLabel(ROUTE), style: "code" },
    { type: "text", id: "status", text: "Pret", style: "subtitle" },
    { type: "text", id: "detail", text: ROUTE.reason, style: "code" },
    { type: "button", id: "wake", label: "Reveiller le serveur", style: "primary" },
    { type: "button", id: "detect", label: "Redetecter le reseau", style: "secondary" }
  ],
  on: {
    click: [
      { match: "#wake", lang: "js", call: "wake" },
      { match: "#detect", lang: "js", call: "refresh" }
    ]
  }
});

// --- Actions ---

function refresh() {
  ROUTE = detect();
  showRoute(ROUTE);
  tux.setWidget(SCREEN, "status", { text: "Pret", style: "subtitle" });
  tux.log("info", "WOL detection : " + modeLabel(ROUTE) + " -> " + targetsLabel(ROUTE));
}

function wake() {
  ROUTE = detect();
  showRoute(ROUTE);

  var jobs = [];
  targetsFor(ROUTE).forEach(function (t) {
    for (var i = 0; i < COUNT; i++) jobs.push(t);
  });

  var sent = 0;
  tux.setWidget(SCREEN, "status", { text: "Envoi en cours...", style: "subtitle" });
  tux.log("info", "WOL " + modeLabel(ROUTE) + " -> " + targetsLabel(ROUTE));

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
      tux.setWidget(SCREEN, "targets", {
        text: result.bytes + " octets vers " + result.target + ":" + PORT +
              " (MAC " + result.mac + ")"
      });
      tux.log("info", "WOL " + MAC + " -> " + target.label + " " +
                      result.target + ":" + PORT + " (" + result.bytes + " octets)");
    } catch (err) {
      var name = String((err && err.name) || "Error");
      var message = String((err && err.message) || err);
      tux.setWidget(SCREEN, "status", { text: "Echec", style: "error" });
      tux.setWidget(SCREEN, "detail", { text: name + " : " + message });
      tux.log("error", name + " : " + message);
      return;
    }

    tux.setTimeout(sendNext, GAP_MS);
  }

  sendNext();
}
