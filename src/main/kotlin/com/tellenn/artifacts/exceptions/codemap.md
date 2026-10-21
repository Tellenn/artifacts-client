# src/main/kotlin/com/tellenn/artifacts/exceptions/

## Responsibility

The error vocabulary of the project: a constants table mirroring the Artifacts API error codes
(`ErrorCodes`), one typed exception per API code, plus a handful of local `RuntimeException`
subclasses for bot-internal failures (lost battle, corrupt bank, unknown job, unreachable map).

## Design

- `ErrorCodes` — `object` of `const val Int`. Mixes real HTTP statuses (404, 422, 429, 500) with
  the API's proprietary codes 431–499, 550–562 and 597/598. It is the single source of truth used
  both by `BaseArtifactsClient` (response dispatch) and as the `code` of every exception.
- `ArtifactsApiException(val code: Int, message: String) : RuntimeException` — the only base class;
  its message is always rebranded as `"API Error $code: $message"`. Not sealed, no hierarchy
  levels below domain families.
- 59 one-line subclasses grouped by domain file: `AccountExceptions` (10), `EmailTokenExceptions`
  (3), `CharacterExceptions` (20), `ItemExceptions` (5), `GrandExchangeExceptions` (10),
  `BankExceptions` (3), `MapExceptions` (2), `NPCExceptions` (2), `GeneralExceptions` (4). Each
  exposes a default English message, so call sites can `throw CharacterLockedException()`.
- Local, non-API exceptions (plain `RuntimeException`, **no code**): `TaskFailedException`,
  `BattleLostException(monsterCode)`, `BankCorruptedException`, `NoCraftableItemException`,
  `UnknownJobException`, `UnknownMapException`, `UnreachableMapException`.
- Deviations worth knowing: `CharacterSkillTooLow` hard-codes code `1001`, outside `ErrorCodes`
  and outside the API's range; `CharacterMax…Utilites…Equiped` / `…ITEM_ALREADY_EQUIPED` keep the
  API's original `equiped` typo; several KDoc comments are copy-pasted and wrong (both
  `CharacterInCooldownException` and `UnknownMapException` carry a foreign description);
  `CharacterInCooldownException` is reachable again since the 499 retry budget is bounded to 3;
  `CharacterLockedException` (486) and `CharacterNotFoundException` (498) are
  never caught outside the mapping — a 486 kills the character thread and falls into the restart
  backoff of `ThreadService`, which is exactly the double-thread risk the lock signals.

## Flow

`BaseArtifactsClient.sendGetRequest` / `sendPostRequest`:

1. Non-2xx response → `499` is slept on (`handle499Cooldown`, "N seconds remaining", floor 1 s) and
   retried at most 3 times before `CharacterInCooldownException`;
   `502` retried once (GET only, never POST); `429` retried with bounded backoff; rate-limit headers
   (`x-ratelimit-remaining-{hour,minute,second}`) trigger a sleep + replay **before** the code is
   inspected.
2. Any other failure → `mapResponseCodeToException(code, "Request failed with status code $code")`,
   a single exhaustive `when` over `ErrorCodes`; unknown codes fall back to
   `ArtifactsApiException(code, message)`.
3. `logAndThrowError` re-maps the code, logs, resolves the character whose name appears in the
   path, persists a `ClientErrorDocument` (`clientErrors` collection) through `ClientErrorService`,
   then rethrows. The response body is stored in Mongo, **not** carried by the exception, so a
   caller only sees the numeric code.
4. The POST path maps twice (throw inside `try`, caught, delegated to `logAndThrowError`), which
   doubles the mapping but not the persistence.

## Integration

Thrown by every `clients/` implementation (via the base class) and consumed by services/jobs:
`CharacterInventoryFullException` (full inventory → stop gathering), `CharacterSkillTooLow` and
`NoCraftableItemException` (level too low → change target), `BattleLostException` (flee/abort),
`UnknownMapException` (find another map), `TaskFailedException` (task worker abandons),
`BankCorruptedException` (bank desync), while `MainRuntime` catches the generic
`ArtifactsApiException`. No `@ControllerAdvice` exists, so an exception reaching `controller/`
becomes a plain Spring 500 with no `code` in the body.
