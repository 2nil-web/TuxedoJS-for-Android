// TuxedoJS — exemple minimal.
// Aucune permission SSH n'est nécessaire.
// Ce fichier est identique dans les dépôts Android et PC.

tux.render({
  v: 1,
  spec: "tuxedo-ui/1",
  id: "hello",
  title: "TuxedoJS",
  layout: { type: "flow", gap: "md", density: "normal" },
  state: { count: 0 },
  widgets: [
    { type: "text", text: "Bonjour depuis TuxedoJS", style: "title" },
    {
      type: "text",
      id: "counter",
      text: "Compteur : 0",
      style: "subtitle"
    },
    {
      type: "text",
      text: "Ce script est exécuté localement par QuickJS. Aucun serveur n’est nécessaire.",
      style: "muted"
    },
    { type: "button", id: "inc", label: "Incrémenter", style: "primary" },
    { type: "button", id: "reset", label: "Réinitialiser", style: "outline" }
  ],
  on: {
    click: [
      { match: "#inc", lang: "js", call: "increment" },
      { match: "#reset", lang: "js", call: "reset" }
    ],
    mount: { lang: "js", code: "tux.log('info', 'écran hello monté');" }
  }
});

function increment(ctx) {
  ctx.state.count = (ctx.state.count || 0) + 1;
  ctx.setWidget("counter", { text: "Compteur : " + ctx.state.count });
}

function reset(ctx) {
  ctx.state.count = 0;
  ctx.setWidget("counter", { text: "Compteur : 0" });
}
