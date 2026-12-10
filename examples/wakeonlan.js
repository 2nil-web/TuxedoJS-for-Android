// TuxedoJS — Wake-on-LAN : envoie le paquet magique vers une adresse MAC.
// Nécessite la permission `net.wol` (API tux.net.wakeOnLan).
// Ce fichier est identique dans les dépôts Android et PC.

// tuxedo:permissions ["net.wol"]

const MAC = "AA:BB:CC:DD:EE:FF";        // <-- remplacer par la MAC cible
const BROADCAST = "255.255.255.255";    // ou "192.168.1.255" (broadcast dirigé)
const PORT = 9;
const COUNT = 3;                        // plusieurs envois = plus fiable

tux.render({
  v: 1,
  spec: "tuxedo-ui/1",
  id: "wol",
  title: "Wake-on-LAN",
  layout: { type: "column", gap: "sm", density: "compact" },
  state: { mac: MAC, sent: 0 },
  widgets: [
    { type: "text", id: "target", text: "Cible : " + MAC, style: "title" },
    { type: "text", id: "state", text: "Prêt", style: "subtitle" },
    { type: "text", id: "detail", text: "Broadcast " + BROADCAST + ":" + PORT, style: "code" },
    { type: "button", id: "wake", label: "Réveiller", style: "primary" }
  ],
  on: {
    click: { match: "#wake", lang: "js", call: "wake" }
  }
});

function wake(ctx) {
  let sent = 0;

  function sendOne() {
    try {
      const result = tux.net.wakeOnLan(MAC, { broadcast: BROADCAST, port: PORT });
      sent++;
      ctx.state.sent = sent;
      ctx.setWidget("state", {
        text: "Paquet envoyé ✅ (" + sent + "/" + COUNT + ")",
        style: "success"
      });
      ctx.setWidget("detail", {
        text: result.bytes + " octets → " + result.target + " — MAC " + result.mac,
        style: "code"
      });
      tux.log("info", "WOL " + MAC + " → " + result.target + ":" + PORT +
                      " (" + result.bytes + " octets)");
    } catch (err) {
      const name = String((err && err.name) || "Error");
      const message = String((err && err.message) || err);
      ctx.setWidget("state", { text: "Échec ❌", style: "danger" });
      ctx.setWidget("detail", { text: name + " — " + message, style: "code" });
      tux.log("error", name + " — " + message);
    }
  }

  sendOne();
  for (let i = 1; i < COUNT; i++) {
    setTimeout(sendOne, i * 250);
  }
}
