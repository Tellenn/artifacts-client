# Quickstart: Advisor-driven loadout and craft loop

How to prove the feature works end to end. Shapes live in
[contracts/](./contracts/) and [data-model.md](./data-model.md); this file is
only the run guide.

## Prerequisites

- Backend: JDK 25, `ARTIFACTS_API_TOKEN` exported, MongoDB reachable at
  `localhost:27017` (the game catalogs and bank cache live there). The test
  context needs none of this.
- Front end: `../artifacts-front` checked out with its dependencies installed
  (`npm install`), and a reachable backend (`API_BASE`).
- A crew with a stocked bank (gear, materials) and a fighter with a monster
  it cannot beat yet.

## Backend

```bash
cd /Users/kyllian.perrin/IdeaProjects/artifacts-client
./mvnw test                     # the gate: all unit + contract tests green
./mvnw spring-boot:run           # or run ArtifactsClientApplication from the IDE
```

### Scenario B1 - the loadout echo

```bash
curl -s localhost:8080/simulation/local -H 'Content-Type: application/json' -d '{
  "character": "<fighter>", "monster": "chicken", "runs": 30, "seed": 1,
  "gear": { "weapon": "<banked weapon>" }
}'
```

Expected: the response's `loadout.slots` has all 13 slots, the weapon has
`source: "OVERLAY"`, the other occupied slots `WORN`, and `loadout.potions`
matches the equipped stacks. Without `gear`, every slot is `WORN`.

### Scenario B2 - the gear plan

```bash
curl -s localhost:8080/simulation/gear-plan -H 'Content-Type: application/json' \
  -d '{"character": "<fighter>", "monster": "chicken"}'
```

Expected: `bankKnown: true`, per-slot `options` ranked by score against the
chicken, `best` set only where an option beats the worn score, and no code used
twice across `ring1`/`ring2` or the three artifact slots. Compare a resistant
monster: its resistant element's items rank lower.

### Scenario B3 - the advisor with the same overlay

```bash
curl -s localhost:8080/advisor/crafts -H 'Content-Type: application/json' -d '{
  "monster": "chicken", "character": "<fighter>", "maxSetSize": 1, "seed": 7,
  "gear": { "weapon": "<banked weapon>" }
}'
```

Expected: `query.gear` echoes the overlay; the weapon never appears as a
recommendation; each recommended item carries `craftSkill` and `recipe` lines
whose `quantity = banked + missing`.

### Scenario B4 - craft an item with banked materials

```bash
curl -s -i localhost:8080/commands/craft -H 'Content-Type: application/json' \
  -d '{"code": "<craftable item>", "quantity": 1}'
```

Expected: `202`, a report with `order: "CRAFT"`, a runner (crafter or
alchemist per the recipe), `state: "QUEUED"`. Within the runner's next passes,
`GET /commands/craft` shows `DONE` with `crafted 1 ×"<item>"`, and the item is
in the bank.

### Scenario B5 - craft an item with missing materials

Pick an item whose recipe needs a material the crew can gather but the bank
lacks. Submit it, then:

- `GET /commands/craft` → the order is `WAITING` with
  `waiting for materials: <item> ×n`;
- `GET /report/queue` → chunks for that material exist with `goal` = the item;
- once a gatherer banks them (or you bank them by hand), the next pass crafts
  it → `DONE`, no new submission.

Then submit another one and cancel it:

```bash
curl -s -X DELETE localhost:8080/commands/manual/<id>
```

Expected: `CANCELLED`, and the order's OPEN chunks are gone from
`GET /report/queue` (a locked chunk may still finish).

### Scenario B6 - refusals

- `{"code": "unknown_item"}` → `404`/`400` with a clear message, no order.
- An item the runner's skill level cannot craft → the order ends `FAILED` with
  the skill reason and no pool chunks.
- `{"code": "<item already in bank>", "quantity": 1}` → `DONE`
  `already in bank`, no craft.

## Front end

```bash
cd ../artifacts-front
npm run lint
npm run build
npm run dev            # http://localhost:3000
```

### Scenario F1 - see the simulated loadout

Open `/simulation`, pick the fighter and a monster, tick `Essayer de le stuffer`
(or edit a slot), run. Expected: the result lists the slots with the overlay
marker on the edited ones, `(vide)` for empty slots, and the potion stacks.

### Scenario F2 - edit gear and take the best set

Open the gear editor: each slot offers the worn item and the bank options.
Pick one item, run, and confirm the loadout shows it as overlay. Reset it, press
`Meilleur stuff de la banque`: improving slots fill, unchanged slots keep
`Porté`, the applied labels list under the form. Clear the bank (or stop the
backend) and press again: an explicit error, the overlay is kept.

### Scenario F3 - advise a losing fight

Choose a monster the fighter loses to, run. Expected: `Conseiller une
amélioration` appears (a 100% run does not show it). Click it: a loading state,
then either ranked recommendations or the explicit no-winner/unsupported
verdict plus the best attempt and the notes. Every winner shows
`Tu pourrais gagner avec ça`; hover (or tap) it: the recipe lists each
material with its required, banked and missing quantities; Escape closes it.

### Scenario F4 - craft from the advisor

On a recommendation, press `Faire fabriquer`. Expected: an order id and
`QUEUED`, then `WAITING` or `DONE` (refresh or revisit `/commands`). `Annuler`
while queued/waiting → `CANCELLED`. A second submission of the same item while
the bank now holds it → `already in bank`.

### Scenario F5 - mobile

At 390×844 (devtools): the gear editor, the advisor panel and the recipe
popover are usable without horizontal scrolling, every control is tappable, and
the popover never exceeds the viewport width.

## Done when

- `./mvnw test`, `npm run lint` and `npm run build` pass;
- scenarios B1–B6 and F1–F5 behave as described;
- `docs/roadmap.md` #25 and `docs/objects.md` describe what landed;
- no existing endpoint changed shape other than the additive fields listed in
  the contracts.
