# Contract: front-end UI (`artifacts-front`)

The operator surface lives inside the existing `SimulationForm` (client
component), used by `/simulation` and `/commands`, so both pages get it and
feature 002's navigation rework does not affect it. French labels, Tailwind,
phone-first.

## Server actions (`src/app/commands/actions.ts`)

```ts
export async function runSimulation(request: SimulationRequest): Promise<SimulationOutcome>
export async function loadGearPlan(character: string, monster: string): Promise<GearPlanOutcome>
export async function runAdvisor(query: AdvisorQuery): Promise<AdvisorOutcome>
export async function submitManualOrder(form: ManualOrderForm): Promise<CommandOutcome> // + kind "craft"
export async function cancelManualOrder(id: number): Promise<CommandOutcome>          // existing
```

- `GearPlanOutcome` = `{ ok: true; plan: GearPlanView } | { ok: false; message }`.
- `AdvisorOutcome` = `{ ok: true; report: AdvisorReportView } | { ok: false; message }`.
- The `craft` kind posts `/commands/craft`; it calls `runCommand(..., wait = false)`
  so the UI gets the initial report immediately (the order may be WAITING for a
  while) and offers a cancel control.
- The old client-side scoring (`GEAR_SLOTS`, `COMBAT_EFFECTS`, `combatScore`,
  the body of `bestGearOverlay`) is removed: the slot list and every score come
  from `loadGearPlan`.

## SimulationForm layout

```
Personnage · Monstre · Runs · Graine · Journal
[ Simuler ]  [ Meilleur stuff de la banque ]  [ Éditer le stuff ▾ ]

▼ gear editor (when opened)
  per slot: label · select (porté / empty / bank options) · [reset]
  [ Tout réinitialiser ]

── résultat ──────────────────────────────────────────────
  92.0% (92/100) · metrics · sample battle
  Stuff simulé : weapon iron_sword (overlay) · … · potions small_life_potion ×5
  [ Conseiller une amélioration ]        ← only when losses > 0
  ▼ advisor panel
     Tu pourrais gagner avec ça ▸ [popover: recette]
     … [ Faire fabriquer ]
```

Rules:

- The advisor action appears when `losses > 0`; never for a 100% result.
- Advisor request: same `character`, `monster`, `gear`, and `seed` when the form
  has one; a fresh advisor seed otherwise (the report echoes it).
- The craft action appears on winning recommendations only, not on the best
  attempt; quantity is 1 for equipment and the proposed stack for a potion.
- After a craft submission: show the order id and state, and `Annuler` while it is
  `QUEUED` or `WAITING`; after cancel show `CANCELLED`.
- Editing gear, changing the character or changing the monster clears the
  advisor panel. The last result stays until a new run replaces it (its loadout
  keeps it attributable).

## Recipe popover

- Trigger: the badge/tooltip "Tu pourrais gagner avec ça" on a recommendation item.
- Content: item name, craft skill, and one row per material: name, `×quantity`,
  `en banque: banked`, `manquant: missing` (missing highlighted, hidden when 0).
- Opens on hover (pointer devices) and on tap (touch); closes on mouse leave,
  Escape, a second tap or a tap outside. `role="tooltip"`, `aria-describedby`,
  content scrolls inside (`max-h`), never widens the page.
- With an unknown bank: `en banque: ?` and the panel's bank-unknown note.

## Gear editor

- One row per slot in canonical order; the select's options are the worn item
  (label `Porté : <name>`), `Aucun` for an empty/cleared slot, the plan's bank
  options (label `<name> (niv. X, stock N)`) and any overlay value absent from
  the options (label `<name> (choisi)`), so a value never vanishes.
- Selecting an option sets the overlay; `reset` removes that slot; `Tout
  réinitialiser` clears all.
- `Meilleur stuff de la banque` calls the plan (if not loaded) and applies
  `best` per slot. Labels of the applied pieces are shown under the form.
- Loading, empty (`Rien de mieux en banque : le stuff porté est conservé.`) and
  error (`Stuff impossible : <message>`) states are explicit.
- Every control has a touch target of at least 44×44 px and the rows wrap at
  320px.

## Loadout display

A compact list under the result: slot → name, with an `overlay` marker for the
overridden slots, empty slots shown as `(vide)`, then the potion stacks. It
reads the backend's `loadout`, never the request, so it always matches what was
simulated.

## Accessibility and mobile

- Keyboard: selects and buttons are native; the popover opens with Enter/Space
  on its trigger and closes with Escape.
- `aria-live="polite"` on the advisor and craft status lines.
- No horizontal scrolling at 320–430px; the popover is width-capped to the
  viewport.
- Reduced motion: no animation on panel/popover open.

## Verification

`npm run lint`, `npm run build`, then the quickstart's front scenarios. No new
dependency; the backend contract tests pin the data shapes this UI consumes.
