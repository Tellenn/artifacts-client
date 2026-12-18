# Feature Specification: Rate-limit indicator in the header

**Feature Branch**: `n/a` (no branch hook configured; feature directory `specs/007-rate-limit-header`)

**Created**: 2026-12-18

**Status**: Draft

**Input**: User description: "J'aimerais pouvoir voir le rate limit sur mon front-end, rafraichi une fois toute les minutes, dans le header en haut. Attention, je crois que ça coute du rate limite de l'utiliser donc on veux pas que ça boucle ! Passer par le backend avec un cache ?"

## Clarifications

### Session 2026-12-18

- Q: What should the header show at a glance for the allowance? → A: Three small chips always visible (second / minute / hour), each with remaining and countdown, no interaction.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - See the allowance without spending it (Priority: P1)

I open the report front-end and, in the top header, I see how much game-API allowance is left. It refreshes by itself about once a minute, and simply looking at it never consumes the allowance it shows.

**Why this priority**: This is the whole request: awareness of the shared allowance while the crew is playing. If the display itself burned allowance, it would make the very situation it reports worse.

**Independent Test**: Open the front-end, note the header value, keep it open for several minutes and confirm it updates about once a minute while the number of outgoing game calls attributable to it stays at zero (or at most the one shared minute read when nothing has been observed yet).

**Acceptance Scenarios**:

1. **Given** the front-end is open, **When** the page loads, **Then** the header shows the current allowance (remaining and limit per window) within one second if the backend already has data.
2. **Given** the header is displayed, **When** one minute passes, **Then** it refreshes with the newest known value, at most once per minute and never in a tighter loop.
3. **Given** the header is displayed for ten minutes, **When** the backend has already observed allowance data, **Then** viewing it causes zero additional game-API calls.
4. **Given** several browser tabs or several users have the front-end open, **When** they all display the header, **Then** the backend still performs at most one upstream allowance read per minute in total.

---

### User Story 2 - Know when capacity comes back (Priority: P2)

The header shows the allowance as three small chips, always visible: per second, per minute and per hour, each with what is left, the window's maximum and how long until it resets - no hover or click needed. That way I can tell whether I should wait a few seconds or a few minutes before launching something.

**Why this priority**: A single bare number would tell me I am limited but not when it will clear; the countdown is what makes the indicator actionable. It is less critical than the indicator existing at all.

**Independent Test**: Exhaust a window (or feed an exhausted snapshot), open the header and confirm the affected window shows zero remaining and a countdown to its reset, while the other windows keep their own numbers.

**Acceptance Scenarios**:

1. **Given** allowance data, **Then** each window (second, minute, hour) is a small chip always visible in the header showing remaining, limit and a countdown to its reset time, with no interaction required.
2. **Given** a window with zero remaining, **Then** it is visually distinguishable (not by color alone) from windows that still have capacity.
3. **Given** a window whose reset time has passed, **Then** its countdown shows zero (never a negative number) and the value is refreshed at the next allowed refresh.
4. **Given** the browser and server clocks disagree, **Then** every countdown is computed from the server-provided reset information, so it stays correct.

---

### User Story 3 - An honest indicator, never a broken page (Priority: P3)

When the backend has no allowance data yet, when the data is old, or when the backend cannot be reached, the header says so explicitly instead of showing a stale number as if it were live, and the rest of the page keeps working normally.

**Why this priority**: An indicator that silently lies is worse than none, but these are failure states, less frequent than the happy path.

**Independent Test**: Start with no data and confirm the header shows an explicit unknown state; stop the backend and confirm the header shows unavailable while every other page feature keeps working; age the data past one minute and confirm it is labelled with its age.

**Acceptance Scenarios**:

1. **Given** no allowance has ever been observed, **Then** the header shows an explicit "unknown" state, not zero and not a fabricated number.
2. **Given** the last known data is older than the refresh interval, **Then** the header marks it as stale and shows its age, keeping the last value visible.
3. **Given** the backend is unreachable or answers an error, **Then** the header shows an unavailable state and the rest of the page keeps working.
4. **Given** a backgrounded tab comes back to the foreground after several minutes, **Then** it performs a single refresh (no burst of catch-up requests) and immediately shows the result.

### Edge Cases

- The backend restarted and lost its in-memory allowance state: the header shows unknown until the next observation, then fills in on its own.
- Every window is exhausted (remaining zero everywhere): the header shows it clearly and countdowns to the nearest reset.
- A reset time is in the past but no newer observation exists: countdowns clamp to zero and the value is marked as awaiting refresh, never negative.
- The upstream allowance read itself gets rate-limited: the backend keeps serving its last known cached value, labelled with its age.
- Multiple front-end instances (or tabs) refresh at the same instant: they share one backend refresh; the upstream is never called once per viewer.
- The browser tab is hidden for a long time: refreshes stop while hidden (or are coalesced on return), so no requests accumulate.
- The front-end is opened while the crew is idle and no game call has happened for a while: the last observation is old but real; it is shown as stale rather than re-read in a loop.
- The numeric limits change between observations: the newest complete observation replaces the older one wholesale, never a partial merge across windows.

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: The front-end header on every page MUST display the current game-API allowance.
- **FR-002**: The header MUST refresh at most once per minute, automatically, with no tighter polling and no retry loop on failure.
- **FR-003**: Consulting the display MUST NOT consume game-API allowance: the backend MUST serve it from allowance information it has already observed, or from an upstream read it performs at most once per minute and shares with every viewer.
- **FR-004**: All viewers (tabs, users, front-end instances) MUST share the backend's single cached value; the upstream cost MUST NOT grow with the number of viewers.
- **FR-005**: The backend MUST answer the allowance request from its cache even when the upstream is unavailable or rate-limited, returning the last known value with its age.
- **FR-006**: For each window (per second, per minute, per hour) the header MUST show a small always-visible chip with remaining, limit and time until reset; no interaction (hover, click, expansion) is required to see them.
- **FR-007**: Before any allowance has been observed, the header MUST show an explicit unknown state, never a fabricated or assumed number.
- **FR-008**: When the newest value is older than the refresh interval, the header MUST mark it as stale and show its age.
- **FR-009**: Countdowns MUST be computed from server-provided reset information, clamped at zero, and MUST never display negative values.
- **FR-010**: A failure of the allowance feature (backend down, bad payload, upstream limited) MUST NOT block or degrade any other page feature.
- **FR-011**: The front-end MUST obtain the allowance only from the backend; it MUST never call the game API directly.
- **FR-012**: A backgrounded tab returning to the foreground MUST perform a single refresh, not a burst of catch-up requests.

### Key Entities *(include if feature involves data)*

- **Allowance window**: one of the game API's throttling scopes (per second, per minute, per hour) with its maximum, remaining amount and reset moment.
- **Allowance snapshot**: the complete set of windows as last observed, plus when it was observed and where it came from (observed from normal traffic versus a dedicated upstream read). Wholeness matters: a snapshot is replaced wholesale, never patched window by window.
- **Freshness**: the age of the snapshot relative to the refresh interval, deciding whether the header shows it as live, stale or unknown.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: Opening any front-end page shows the allowance in the header within one second when the backend has data.
- **SC-002**: Ten minutes of viewing the header causes zero additional game-API calls when allowance data has already been observed, and at most ten shared upstream reads (one per minute) in the worst case when it has not.
- **SC-003**: With ten simultaneous viewers, upstream allowance reads stay at or below one per minute.
- **SC-004**: 100% of displayed countdowns are non-negative and match the server-provided reset times within one second of clock skew.
- **SC-005**: When the backend is stopped, every other front-end feature still works and the header shows the unavailable state within one refresh interval.

## Assumptions

- The front-end is the separate report front-end that consumes this backend's REST API; it never talks to the game API directly.
- The backend already sees rate-limit metadata on every game response, so normal crew activity keeps the cached snapshot fresh for free; the dedicated upstream allowance read is only a fallback when nothing has been observed.
- The user's suspicion that reading the allowance upstream costs allowance is treated as true; the design must be safe under that assumption whether or not it holds.
- One-minute refresh is the agreed cadence; finer windows (per second) are shown as values with countdowns, not by polling faster.
- The report API stays unauthenticated like its other surfaces, behind the deployment's reverse proxy.
- No historical chart is requested: the indicator shows the current snapshot only.
