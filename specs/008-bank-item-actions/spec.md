# Feature Specification: Bank item destroy and use actions

**Feature Branch**: `n/a` (no branch hook configured; feature directory `specs/008-bank-item-actions`)

**Created**: 2026-12-18

**Status**: Draft

**Input**: User description: "Je veux ajouter deux actions possible depuis le front end : Détruire un item de la banque, et utiliser un item de la banque"

## Clarifications

### Session 2026-12-18

- Q: When no crew member is free to carry out a confirmed destroy or use, should the request wait in the queue or be refused immediately? → A: Queue it - the request waits in the manual lane, stays visible and cancellable, and re-validates the bank stock before acting.
- Q: When the requested quantity does not fit the carrier's free bag space, should the system split it across trips, act on what fits, or refuse? → A: Refuse with details - report how many units would fit; never split, clamp or strand items in the bag.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Destroy a bank item deliberately (Priority: P1)

From the bank view of the report front-end, I pick a stack and choose to destroy part of it (or all of it). Nothing happens until I confirm a summary that names the exact item and quantity; after confirming, exactly that quantity is gone and the bank view reflects it.

**Why this priority**: It is half of the request, and the irreversible one. Getting the confirmation and the exact-quantity guarantees right is what makes the feature safe to ship at all.

**Independent Test**: With a known stack in the bank, trigger destroy from the bank view, verify the confirmation names the item and quantity, cancel once (nothing changes), then confirm and verify the bank shows exactly the requested quantity removed.

**Acceptance Scenarios**:

1. **Given** a bank stack, **When** I trigger destroy, **Then** a confirmation appears naming the item (name and code) and the quantity, and nothing has been destroyed yet.
2. **Given** the destroy confirmation, **When** I cancel or close it, **Then** the bank and every inventory are unchanged.
3. **Given** the destroy confirmation, **When** I confirm, **Then** exactly the confirmed quantity is destroyed and the bank view updates accordingly (the row disappears when its quantity reaches zero).
4. **Given** a stack of N units, **When** I enter a quantity, **Then** it is bounded to 1..N (N still present at submission), with a whole-stack shortcut.
5. **Given** the crew is busy, **When** I confirm, **Then** the request is accepted and its progress and final result stay visible; it is never silently dropped.

---

### User Story 2 - Use a bank item on a crew member (Priority: P2)

From the bank view, I pick a consumable stack (a potion, some food) and choose to use some of it. The requested quantity leaves the bank, is used by one crew member, and I am told what happened. The report front-end never asks me to withdraw by hand first.

**Why this priority**: It is the second half of the request; it is less dangerous than destroy (the item is consumed for its effect, not lost), but it still depends on the same bank accounting as story 1.

**Independent Test**: With a consumable in the bank, trigger use from the bank view, confirm, and verify the bank quantity decreased by the used amount and the outcome (effect applied, or refusal reason) is reported.

**Acceptance Scenarios**:

1. **Given** a bank stack, **When** I trigger use, **Then** I can choose a quantity and, optionally, which crew member uses it, and the submission is confirmed like any bank-changing action.
2. **Given** a successful use, **Then** exactly the requested quantity left the bank, the crew member's state reflects the effect, and the outcome is reported.
3. **Given** an item the game refuses to use (equipment, wrong context, no effect), **Then** the request fails with a specific reason and the withdrawn units are back in the bank.
4. **Given** no crew member is available to carry the action, **Then** the request waits in the queue with an explicit queued state and reason, stays cancellable, and is never a silent no-op.

---

### User Story 3 - Honest, recoverable outcomes (Priority: P3)

When something goes wrong between display and execution - the stack shrank, the bag is full, the character is stuck, the game refuses, the backend restarts - I am told exactly what happened and every unit is still accounted for. No half-executed destruction, no lost item.

**Why this priority**: These are failure paths, rarer than the happy path, but the whole feature is untrustworthy without them because it spends a shared, persistent bank.

**Independent Test**: Inject each failure (concurrent withdrawal, full bag, refused use, unreachable backend) and verify the report states the outcome and the bank plus bags still hold every unit that was not destroyed or used.

**Acceptance Scenarios**:

1. **Given** a confirmed destroy of Q units, **When** the bank only holds fewer than Q at execution time, **Then** the action fails with a message stating what remains, and no different quantity is destroyed.
2. **Given** a withdrawn item whose use is refused, **Then** it is banked back and the failure names the reason.
3. **Given** a double click or a retried submission, **Then** it executes at most once.
4. **Given** a failure anywhere after withdrawal, **Then** the item ends in the bank (or its exact location is reported), never lost or duplicated.
5. **Given** any completed request, **Then** its report shows the kind (destroy/use), item, quantity, crew member, final state and error if any, and the bank view agrees with the bank mirror.

---

### Edge Cases

- The stack is emptied by another crew member between display and submission: the action fails explicitly; the requested quantity is never silently reduced or substituted.
- The carrier's bag has no room for the requested quantity: the request is refused stating how many units would fit (a system-picked carrier prefers one with room); nothing is destroyed or used.
- The chosen crew member is busy or unreachable: the request waits in the manual lane with a visible queued state and can be cancelled; it is never executed later without its report.
- The backend restarts while an action is queued or running: the request ends in an explicit state (failed or recovered after resync), never half-executed silently.
- The item is not a consumable: use is refused with an explanation, and the item returns to the bank.
- The bank mirror and the game disagree: the mirror resyncs and the view shows the real contents.
- The game rate-limits or returns a timegate error: retries are bounded and the final report says whether the action eventually ran.
- The quantity requested is larger than the carrier's free bag space: the request is refused stating how many units would fit; it is never split, clamped or left stranded in the bag.
- Two operators submit the same action at once: both are reported, and the bank never goes negative or double-counts.

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: The bank view MUST offer two actions on each bank stack: destroy and use.
- **FR-002**: Both actions MUST let the operator choose a quantity bounded by the stack's bank stock at submission (default 1, whole-stack shortcut), and use MAY let them choose the crew member.
- **FR-003**: Both actions MUST require an explicit confirmation summarizing the exact item (name and code), the quantity and the crew member; for destroy the confirmation MUST be unmistakable, and cancelling MUST leave bank and inventories unchanged.
- **FR-004**: A confirmed destroy MUST remove exactly the confirmed quantity, no more and no less.
- **FR-005**: A use MUST consume exactly the requested quantity and apply the game's use effect to one identified crew member; on success the outcome MUST be reported.
- **FR-006**: When no crew member is named, the system MUST pick an available one and state which carried the action; when none is available the request waits in the queue (FR-016).
- **FR-007**: The front-end MUST only submit an intent to the backend; the backend (this application) MUST perform the bank withdrawal and the destroy/use against the game API, never the browser.
- **FR-008**: A repeated submission (double click, retried request) MUST execute at most once.
- **FR-009**: After a completed action the bank view MUST reflect the removal (next refresh at the latest) and the action MUST appear in the activity history.
- **FR-010**: On any failure after a withdrawal, the withdrawn units MUST be returned to the bank; if that is impossible, the exact location of every unit MUST be reported. No unit may be lost or duplicated.
- **FR-011**: If the bank no longer holds the requested quantity when the action runs, the action MUST fail with an explicit message and MUST NOT destroy or use a different quantity.
- **FR-012**: If the game refuses to use an item, the request MUST fail with a specific reason and the item MUST be banked back.
- **FR-013**: Every request MUST expose a visible state (queued, running, succeeded, failed, cancelled) and a final report containing kind, item code, quantity, crew member and error if any.
- **FR-014**: The shared bank accounting (local mirror kept exact by deltas, resync on failed bank calls) MUST remain correct across these actions; a concurrent bank change MUST never make the mirror or the view disagree with the game.
- **FR-015**: The destroy confirmation MUST be keyboard-operable, focus-managed and dismissible, and the bank view MUST remain usable at phone widths.
- **FR-016**: When no crew member is free, the request MUST wait in the manual lane with a visible queued state and reason, remain cancellable, and re-validate the bank stock before acting.
- **FR-017**: A request larger than the carrier's free bag space MUST be refused stating how many units would fit; it MUST NOT be split across trips, silently clamped, or leave items stranded in the bag.

### Key Entities *(include if feature involves data)*

- **Bank stack**: one item in the shared account bank: code, display name, quantity, catalog metadata (type, level, description).
- **Item action request**: the operator's intent: kind (destroy or use), item code, quantity, optional crew member, idempotency identity, submitter.
- **Action report**: the request's lifecycle and outcome: state, crew member, error reason, resulting bank quantity, effect summary for a use.
- **Crew member (carrier)**: the character that goes to the bank, withdraws the units and performs the action.
- **Bank contents**: the shared account bank as shown to the operator, backed by the local mirror that must stay exact.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: An operator can destroy a chosen stack from the bank view in under 30 seconds, confirmation included.
- **SC-002**: Across 100 destroy attempts, 0 units are destroyed without a confirmation naming the item and quantity.
- **SC-003**: In fault-injection runs (concurrent withdrawal, full bag, refused use, backend restart), 100% of units are accounted for in bank or bag afterwards - 0 lost, 0 duplicated.
- **SC-004**: After every completed action, the bank view matches the bank's real contents within one refresh.
- **SC-005**: 100% of use submissions either apply their effect or display a specific refusal reason; 0 silent no-ops.
- **SC-006**: Double submission and retried requests produce exactly one execution in 100% of trials.
- **SC-007**: Every submitted action is visible with its state in the command report within one refresh of the view, including when the crew is busy.

## Assumptions

- The front-end is the sibling report application (`artifacts-front`) and the backend is this repository's `/report` and `/commands` API; the feature may span both, and this spec describes the user-visible behaviour regardless of where each part is implemented.
- "Use" means the game's consumable use action (potions, food, teleport items); equipping gear or reading books is out of scope unless the game treats them as usable consumables.
- The bank is shared by the whole account and the game offers no direct bank-destroy or bank-use action: one crew member withdraws the units, then destroys or uses them in their bag.
- Whether an item is usable is ultimately decided by the game; the shared item catalog can warn beforehand but never replaces that answer.
- Requests reuse the existing manual command lane pattern (accepted request, asynchronous execution, visible report), like gather, fight or merchant orders.
- Destroy is permanent: the confirmation is the only safeguard; no trash or undo is requested.
- The report surface is a single-operator internal dashboard: no authentication or permission change is involved.
- The local bank mirror remains the source of the displayed bank contents and is kept exact by deltas, with a resync after any failed bank call.
