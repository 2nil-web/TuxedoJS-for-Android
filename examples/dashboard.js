// TuxedoJS — tableau de bord responsive.
// Aucune permission SSH n'est nécessaire.
// Ce fichier est identique dans les dépôts Android et PC.

tux.render({
  v: 1,
  spec: "tuxedo-ui/1",
  id: "dashboard",
  title: "Tableau de bord",
  layout: {
    type: "grid",
    columns: { xs: 1, md: 2 },
    gap: "md",
    density: "normal"
  },
  theme: { accent: "#3f6ea8", radius: "md", spacing: "md" },
  state: { clicks: 0, started: "—", platform: "—", breakpoint: "—" },
  widgets: [
    {
      type: "text",
      id: "clicks",
      text: "Clics : 0",
      style: "title",
      span: { md: 2 }
    },
    {
      type: "text",
      text: "La grille passe à deux colonnes à partir du point de rupture md.",
      style: "muted",
      span: { md: 2 }
    },
    {
      type: "kv",
      items: [
        ["Plateforme", "{{state.platform}}"],
        ["Point de rupture", "{{state.breakpoint}}"],
        ["Démarré", "{{state.started}}"]
      ]
    },
    {
      type: "table",
      columns: ["Élément", "État"],
      rows: [
        ["QuickJS", "actif"],
        ["TuxedoUI", "v1"],
        ["SSH", "inactif"]
      ],
      dense: true
    },
    { type: "button", id: "tap", label: "Compter", style: "primary" },
    { type: "button", id: "time", label: "Heure locale", style: "secondary" },
    { type: "button", id: "clear", label: "Effacer le journal", style: "outline" }
  ],
  on: {
    click: [
      { match: "#tap", lang: "js", call: "tap" },
      { match: "#time", lang: "js", call: "showTime" },
      { match: "#clear", lang: "js", call: "clearLog" }
    ],
    mount: { lang: "js", call: "mounted" }
  }
});

function mounted(ctx) {
  ctx.state.started = new Date().toISOString().replace("T", " ").slice(0, 19);
  ctx.state.platform = tux.platform.name + " / " + tux.platform.os;
  ctx.state.breakpoint = tux.platform.breakpoint;
  ctx.render("dashboard");
  tux.log("info", "tableau de bord prêt sur " + tux.platform.name);
}

function tap(ctx) {
  ctx.state.clicks = (ctx.state.clicks || 0) + 1;
  ctx.setWidget("clicks", { text: "Clics : " + ctx.state.clicks });
  tux.log("debug", "clic " + ctx.state.clicks);
}

function showTime(ctx) {
  const now = new Date().toISOString().replace("T", " ").slice(0, 19);
  ctx.setWidget("clicks", { text: "Heure : " + now });
}

function clearLog(ctx) {
  tux.log("info", "journal applicatif : rien à effacer côté script");
  ctx.emit("audit", { source: "dashboard", at: Date.now() });
}
