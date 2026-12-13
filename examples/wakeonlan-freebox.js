// TuxedoJS — Wake-on-LAN via une Freebox utilisée comme proxy WoL.
// Principe : on envoie le paquet magique en UDP vers le nom public de la Freebox
// (ex. mafreebox.freebox.fr) sur un port UDP redirigé par la Freebox vers le
// broadcast LAN (ex. redirection NAT UDP 9 -> 192.168.1.255:9).
// Ce fichier est identique dans les dépôts Android et PC.

// tuxedo:permissions ["net.wol"]

// --- Configuration à adapter ---
const MAC = "AA:BB:CC:DD:EE:FF";          // MAC de la machine à réveiller
const FREEBOX_HOST = "mafreebox.freebox.fr"; // nom public/DynDNS de la Freebox
const PORT = 9;                             // port UDP redirigé sur la Freebox
const COUNT = 3;                            // plusieurs envois = plus fiable

tux.render({
  v: 1,
  spec: "tuxedo-ui/1",
  id: "wol-freebox",
  title: "Wake-on-LAN (Freebox)",
  layout: { type: "column", gap: "sm", density: "compact" },
  state: { mac: MAC, host: FREEBOX_HOST, sent: 0 },
  widgets: [
    { type: "text", id: "target", text: "Cible : " + MAC, style: "title" },
    { type: "text", id: "proxy", text: "Proxy : " + FREEBOX_HOST + ":" + PORT, style: "subtitle" },
    { type: "text", id: "state", text: "Prêt", style: "subtitle" },
    { type: "text", id: "detail", text: "Le paquet magique sera envoyé à la Freebox (proxy WoL).", style: "code" },
    { type: "button", id: "wake", label: "Réveiller via Freebox", style: "primary" }
  ],
  on: {
    click: { match: "#wake", lang: "js", call: "wake" }
  }
});

function wake() {
  let sent = 0;

  function sendOne() {
    try {
      // `host` est résolu en IPv4 puis reçoit le paquet magique UDP.
      const result = tux.net.wakeOnLan(MAC, { host: FREEBOX_HOST, port: PORT });
      sent++;
      tux.setWidget("wol-freebox", "state", {
        text: "Paquet envoyé ✅ (" + sent + "/" + COUNT + ")",
        style: "success"
      });
      tux.setWidget("wol-freebox", "detail", {
        text: result.bytes + " octets → " + result.target + ":" + PORT + " (MAC " + result.mac + ")"
      });
      tux.log("info", "WOL " + MAC + " via " + result.target + ":" + PORT +
                      " (" + result.bytes + " octets)");
    } catch (err) {
      const name = String((err && err.name) || "Error");
      const message = String((err && err.message) || err);
      tux.setWidget("wol-freebox", "state", { text: "Échec ❌", style: "danger" });
      tux.setWidget("wol-freebox", "detail", { text: name + " — " + message });
      tux.log("error", name + " — " + message);
    }
  }

  sendOne();
  for (let i = 1; i < COUNT; i++) {
    tux.setTimeout(sendOne, i * 250);
  }
}
