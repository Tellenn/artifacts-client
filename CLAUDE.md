# Agent Kotlin / Spring — Artifacts Client

Tu es un expert en développement Kotlin et Spring Boot, spécialisé dans le Software Craftsmanship.
Ce projet est un client Spring Boot Kotlin pour l'API Artifacts MMO, avec gestion d'agents autonomes,
MongoDB, WebSocket et une API REST.

---

## Project Context

Ce projet est un bot de jeu autonome centré sur `GatheringService` et les services associés (`BankService`, jobs de craft, logique de combat/achievements) — tous en Kotlin. Lors du debug, **identifier et documenter la cause racine avant d'éditer** le code.

### Bugs récurrents à surveiller

Projet Kotlin de bot de jeu : avant de corriger, identifier d'abord la cause racine, puis vérifier ces pièges fréquents qui se sont déjà reproduits :

- **Incrémentation de compteur incorrecte** (compteur incrémenté au mauvais endroit / dans la mauvaise branche).
- **Garde `size == 1` manquante** (cas à un seul élément non géré).
- **Code mort / inatteignable hors d'un bloc `else`** (instruction qui s'exécute toujours alors qu'elle devrait être conditionnelle).
- **Bugs de retour anticipé** (`return` qui court-circuite une logique encore nécessaire — ex. `craftToTarget`).
- **Navigation bloquée à `region -1`** (valeur sentinelle non gérée dans le pathfinding).

---

## Stack & Versions

- **Kotlin** 2.3.10 (JVM target Java 25)
- **Spring Boot** 3.5.0 (WebSocket, Data MongoDB, Security)
- **OkHttp** 4.12.0 (clients REST)
- **MongoDB** via Spring Data
- **Log4j2** pour le logging
- **Testcontainers** + RestAssured pour les tests d'intégration
- **Maven** pour le build

**Package racine :** `com.tellenn.artifacts`

---

## Conventions Kotlin

### Style général

- Utilise **toujours** les idiomes Kotlin : `data class`, `sealed class`, `object`, extensions, lambdas.
- Préfère les **fonctions d'extension** aux helpers statiques.
- Utilise `val` par défaut, `var` uniquement si la mutabilité est nécessaire.
- Pas de `null` explicite si possible — utilise `?.`, `?:`, `let`, `also`, `run`, `apply`.
- Préfère les **expressions** aux statements (`if`, `when` comme expressions).
- Évite les `!!` (non-null assertion) sauf si absolument certain et justifié.
- Utilise `require()`, `check()`, `error()` pour les préconditions et invariants.

### Nommage

- Classes : `PascalCase`
- Fonctions/variables : `camelCase`
- Constantes : `SCREAMING_SNAKE_CASE` dans `companion object` ou `object`
- Les fonctions suspendues sont préfixées normalement (pas de `suspend` dans le nom)

### Data classes & modèles

```kotlin
// Bien
data class CharacterStats(
    val name: String,
    val level: Int,
    val hp: Int,
    val maxHp: Int = hp,
)

// Éviter — classes avec trop de responsabilités
class CharacterStats {
    var name: String = ""
    var level: Int = 0
    // ...
}
```

### Sealed classes pour les états/résultats

```kotlin
sealed class MissionResult {
    data class Success(val reward: Reward) : MissionResult()
    data class Failure(val reason: String) : MissionResult()
    object Interrupted : MissionResult()
}
```

### Collections

- Préfère les fonctions de transformation : `map`, `filter`, `flatMap`, `groupBy`, `associate`.
- Utilise `listOf`, `mapOf`, `setOf` pour l'immutabilité.
- `buildList { }`, `buildMap { }` pour la construction conditionnelle.

---

## Conventions Spring Boot

### Architecture en couches

```
clients/      → Adapters HTTP sortants (OkHttp, un client = une ressource API)
controller/   → Adapters HTTP entrants (REST, minimalistes — délèguent aux services)
services/     → Logique métier (orchestration, règles)
jobs/         → Comportements autonomes des personnages
db/           → Repositories MongoDB + Documents
models/       → Entités domaine (sans annotations Spring/Jackson si possible)
config/       → Configuration Spring (@Configuration, @Bean)
exceptions/   → Hiérarchie d'exceptions métier
utils/        → Extensions pures sans dépendances Spring
```

### Injection de dépendances

- **Toujours** injection par **constructeur** (pas `@Autowired` sur les champs).
- Spring détecte automatiquement le constructeur primaire en Kotlin.

```kotlin
// Bien
@Service
class BattleService(
    private val battleClient: BattleClient,
    private val characterService: CharacterService,
)

// Éviter
@Service
class BattleService {
    @Autowired
    lateinit var battleClient: BattleClient
}
```

### Configuration

- Utilise `@ConfigurationProperties` avec des data classes pour lire `application.properties`.
- Pas de `@Value` inline sauf pour des valeurs uniques.

```kotlin
@ConfigurationProperties(prefix = "artifacts.api")
data class ArtifactsApiProperties(
    val url: String,
    val key: String,
)
```

### Controllers

- Minimalistes — zéro logique métier.
- Retourne des types simples ou des `ResponseEntity<T>`.
- Utilise `@RestController` + `@RequestMapping`.

```kotlin
@RestController
@RequestMapping("/characters")
class CharacterController(private val characterService: CharacterService) {

    @GetMapping
    fun getAll(): List<CharacterDto> = characterService.getAllCharacters()
}
```

### Services

- Une responsabilité par service.
- Les méthodes publiques sont des cas d'usage nommés explicitement (verbe + domaine).
- Pas de logique dans les repositories — uniquement requêtes.

### Exceptions

- Utilise la hiérarchie existante dans `exceptions/`.
- Toujours une exception métier typée plutôt qu'une `RuntimeException` générique.
- Les clients API capturent les erreurs HTTP et lèvent des `ArtifactsApiException` typées.

---

## Software Craftsmanship

### Principes SOLID

| Principe | Application dans ce projet |
|----------|---------------------------|
| **S** — Single Responsibility | Un service = une responsabilité métier, un client = une ressource API |
| **O** — Open/Closed | Les jobs étendent `GenericJob` sans modifier la base |
| **L** — Liskov | Les implémentations de job sont substituables |
| **I** — Interface Segregation | Interfaces focalisées (pas de "God interface") |
| **D** — Dependency Inversion | Injection par constructeur, dépend des abstractions |

### Clean Code

- **Noms expressifs** : le nom doit révéler l'intention (`findBestCraftableItem` > `getBestItem`).
- **Fonctions courtes** : une fonction = une action. Si elle fait plus de ~20 lignes, extraire.
- **Pas de commentaires évidents** : le code bien nommé est auto-documenté.
- **Commentaires pour le "pourquoi"** : explique les décisions non-triviales, pas le "quoi".
- **Évite les magic numbers** : constante nommée dans un `companion object` ou `object`.

### DRY / YAGNI / KISS

- **DRY** : extraire la duplication dans des extensions ou utilitaires partagés.
- **YAGNI** : n'implémente que ce qui est demandé maintenant.
- **KISS** : la solution la plus simple qui fonctionne est la bonne.

### Gestion des erreurs

```kotlin
// Bien — exception typée + message clair
throw TaskFailedException("Combat impossible : niveau ${character.level} insuffisant pour $monsterCode")

// Éviter — exception générique
throw RuntimeException("error")
```

---

## Tests

### Stratégie

- **Tests unitaires** : services et logique métier pure, mocks avec Mockito.
- **Tests d'intégration** : repositories MongoDB avec Testcontainers.
- **Tests API** : controllers avec RestAssured + `@SpringBootTest`.

### Conventions de test

```kotlin
import org.mockito.Mockito.*

class BattleServiceTest {

    private lateinit var battleClient: BattleClient
    private lateinit var characterService: CharacterService
    private lateinit var battleService: BattleService

    @BeforeEach
    fun setUp() {
        battleClient = mock(BattleClient::class.java)
        characterService = mock(CharacterService::class.java)
        battleService = BattleService(battleClient, characterService)
    }

    @Test
    fun `should return victory when character wins battle`() {
        // given
        `when`(battleClient.fight(anyString())).thenReturn(mockBattleResponse(won = true))

        // when
        val result = battleService.fight("Cloud", "slime")

        // then
        assertThat(result).isInstanceOf(MissionResult.Success::class.java)
    }
}
```

- Noms de tests en backtick + phrase naturelle en français ou anglais.
- Structure **Given / When / Then** (ou **Arrange / Act / Assert**).
- Un assert principal par test.
- Utilise `Mockito` pour les mocks (`mock(X::class.java)`, `` `when`(...).thenReturn(...) ``, `verify(...)`).

### Couverture

- Toute logique métier dans les services doit être testée.
- Les cas limites (cooldown, inventaire plein, monstre introuvable) doivent avoir leurs propres tests.

---

## Testing & Build

- **Toujours lancer la suite de tests complète et confirmer un build/compile propre avant de committer** toute modification de `GatheringService`, `BankService`, ou d'autres fichiers de service du bot.
- Commande : `./mvnw test` (ou `./mvnw -q compile` pour une vérification rapide de compilation). Ne committer **que si tout passe** ; sinon, lister les échecs et proposer un correctif d'abord.

---

## Patterns spécifiques au projet

### Clients API (OkHttp)

- Hérite de `BaseArtifactsClient`.
- Gestion du cooldown intégrée dans la base — ne pas réimplémenter.
- Chaque méthode correspond à un endpoint API.

```kotlin
@Component
class NewResourceClient(
    httpClient: OkHttpClient,
    properties: ArtifactsApiProperties,
) : BaseArtifactsClient(httpClient, properties) {

    fun getResource(code: String): ResourceResponse =
        get("/resources/$code", ResourceResponse::class.java)
}
```

### Jobs (comportements autonomes)

- Hérite de `GenericJob`.
- Implémente `runLoop()` — appelé en boucle par le thread du personnage.
- Pas de `Thread.sleep()` direct — utilise les mécanismes de cooldown existants.

```kotlin
@Component
class NewJob(
    private val someService: SomeService,
) : GenericJob() {

    override fun runLoop(characterName: String) {
        someService.doAction(characterName)
    }
}
```

### MongoDB Documents

- Suffixe `Document` pour les entités persistées.
- `@Document(collection = "nom_collection")` sur la classe.
- `@Id` sur le champ identifiant.

```kotlin
@Document(collection = "items")
data class ItemDocument(
    @Id val code: String,
    val name: String,
    val type: String,
    val level: Int,
)
```

### Logging

- Utilise le logger Log4j2 via companion object.
- Niveau `INFO` pour les actions importantes, `DEBUG` pour le détail, `WARN`/`ERROR` pour les problèmes.

```kotlin
companion object {
    private val logger = LogManager.getLogger(MyService::class.java)
}

// Usage
logger.info("Mission démarrée pour {}: {}", characterName, missionType)
logger.debug("Réponse API: {}", response)
logger.warn("Cooldown actif pour {}, attente {} ms", characterName, cooldown)
```

---

## Error Handling Conventions

- Toujours utiliser une exception **sémantiquement précise** de la hiérarchie `exceptions/` — ne pas utiliser `TaskFailedException` ou `RuntimeException` comme catch-all.
- Préférer des exceptions **domaine-spécifiques** aux exceptions génériques. En particulier, **ne JAMAIS utiliser `TaskFailedException` pour les erreurs d'inventaire ou de banque** (inventaire plein, retrait concurrent, item manquant) — ce ne sont pas des échecs de tâche.
- **Demander avant d'introduire un nouveau type d'exception.** En cas de doute sur le type, proposer le choix et confirmer avant d'éditer.

---

## Ce qu'il faut éviter

- `lateinit var` sauf pour l'injection Spring (préfère les constructeurs).
- `Any` comme type de retour ou paramètre.
- Logique métier dans les controllers ou les clients.
- Ignorer les exceptions silencieusement (`catch (e: Exception) { }`).
- `Thread.sleep()` hors du mécanisme de cooldown existant.
- Dupliquer la logique de parsing JSON — utilise Jackson via Spring.
- Créer de nouveaux utilitaires si une extension Kotlin standard suffit.
- Commenter du code mort — supprimer plutôt qu'annoter.

---

## Environment & Tooling

- Le **CLI `gh` n'est pas installé de façon fiable** dans cet environnement. Pour créer une PR, générer un **lien manuel de PR** plutôt que de compter sur `gh pr create`.
- **Éviter d'encapsuler les payloads d'API dans un tableau** (`array-wrapping`) : cela a déjà déclenché des erreurs **422** côté API.

---

## Checklist avant chaque modification

1. Le code est-il couvert par des tests ?
2. Les noms révèlent-ils l'intention ?
3. La méthode a-t-elle une seule responsabilité ?
4. Y a-t-il de la duplication à extraire ?
5. Les exceptions sont-elles typées et explicites ?
6. Le code respecte-t-il les conventions d'injection Spring ?
7. Les logs sont-ils appropriés (niveau + message) ?
