// TuxedoJS — formulaire et valeurs.
// Aucune permission SSH n'est nécessaire.
// Ce fichier est identique dans les dépôts Android et PC.

tux.render({
  v: 1,
  spec: "tuxedo-ui/1",
  id: "form",
  title: "Formulaire",
  layout: { type: "column", gap: "md", density: "comfortable" },
  state: { submitted: false },
  widgets: [
    { type: "text", text: "Profil de déploiement", style: "title" },
    {
      type: "input",
      id: "name",
      label: "Nom",
      placeholder: "ex. sauvegarde",
      default: "",
      kind: "text"
    },
    {
      type: "select",
      id: "mode",
      label: "Mode",
      options: [
        { label: "Rapide", value: "fast" },
        { label: "Complet", value: "full" },
        { label: "Simulation", value: "dry" }
      ],
      default: "fast"
    },
    { type: "checkbox", id: "confirm", label: "Confirmer les opérations", default: true },
    { type: "text", id: "preview", text: "Aperçu : —", style: "code" },
    { type: "button", id: "submit", label: "Valider", style: "primary" },
    { type: "button", id: "cancel", label: "Annuler", style: "outline" }
  ],
  on: {
    input: [{ match: "#name", lang: "js", call: "preview" }],
    change: [
      { match: "#mode", lang: "js", call: "preview" },
      { match: "#confirm", lang: "js", call: "preview" }
    ],
    click: [
      { match: "#submit", lang: "js", call: "submit" },
      { match: "#cancel", lang: "js", call: "cancel" }
    ]
  }
});

function preview(ctx) {
  const v = ctx.values;
  const confirmed = v.confirm ? "oui" : "non";
  ctx.setWidget("preview", {
    text: "Aperçu : " + (v.name || "(sans nom)") + " / " + (v.mode || "fast") + " / confirmé : " + confirmed
  });
}

function submit(ctx) {
  const v = ctx.values;
  ctx.state.submitted = true;
  tux.log("info", "formulaire validé : " + JSON.stringify(v));
  ctx.setWidget("preview", {
    text: "Validé : " + (v.name || "(sans nom)") + " / " + (v.mode || "fast")
  });
  ctx.emit("form-result", { values: v, at: new Date().toISOString() });
}

function cancel(ctx) {
  ctx.state.submitted = false;
  ctx.setWidget("preview", { text: "Aperçu : annulé" });
}
