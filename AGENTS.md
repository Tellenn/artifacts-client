# AGENTS.md — Artifacts Client (bot Kotlin / Spring)

Tu travailles sur un **bot autonome** et une **API REST** pour le jeu [Artifacts MMO](https://artifactsmmo.com).
Expertise attendue : Kotlin, Spring Boot, Software Craftsmanship.

> Ce fichier remplace `CLAUDE.md` et a été vérifié contre le code au HEAD `36bf5b1`.
> En cas de doute entre ce document et le code, **le code fait foi** : corrige le document.

---

## Le projet en une phrase

Cinq personnages jouent seuls (un thread Java par personnage), le référentiel du jeu
(items, maps, monstres, effets, ressources, raids) est synchronisé dans MongoDB, un simulateur
de combat local sert à décider des fights, et Prometheus/Grafana exposent les métriques.

---

## Commandes (vérifiées)

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 25)   # JDK 25 OBLIGATOIRE (jvmTarget=25)

mvn -B -DskipTests compile   # compilation seule (ou ./mvnw, wrapper versionné 3.3.4)
mvn -B test                  # suite complète : 483 tests ; Docker requis (Testcontainers)
mvn spring-boot:run          # lancement local (port 8888)
```

- Le wrapper est versionné (`.mvn/wrapper/maven-wrapper.properties`, `only-script`, Maven 3.9.9) :
  `./mvnw` fonctionne sur un clone propre. Ne ré-ignore pas `.mvn/wrapper` dans `.gitignore`.
- **JDK 25 requis pour exécuter.** Le bytecode produit est en version 69 (Java 25). Avec un JDK 23,
  `compile` passe (aucune source Java) mais `mvn test` échoue en `UnsupportedClassVersionError`
  (« only recognizes class file versions up to 67.0 »). Vérifie que Maven utilise bien le 25 avec `mvn -v`.
- **Ports** : applicatif `8888` (`server.port`). `docker-compose.yml` publie `8880:8888`.
  Le `EXPOSE 8080` du `Dockerfile` est obsolète (documentation seulement).
- **Variables** : `ARTIFACTS_API_KEY` (obligatoire en pratique), `ARTIFACTS_API_URL`,
  `SPRING_DATA_MONGODB_URI`. Défaut piégeux : `artifacts.api.key=LeaveEmpty` dans
  `application.properties` → l'app démarre puis échoue au premier appel API.

---

## Carte de l'architecture

```
clients/      Adapters HTTP sortants (OkHttp) — un client par ressource de l'API
controller/   Adapters HTTP entrants — minimalistes, délèguent aux services
services/     Logique métier et orchestration (+ services/sync, services/ws, services/battlesim)
jobs/         Comportements autonomes des personnages (boucles)
db/           Documents + repositories MongoDB
models/       Modèles de l'API (data classes + @param:JsonProperty explicites)
config/       @Configuration, @ConfigurationProperties, config des personnages
exceptions/   Hiérarchie d'exceptions métier + ErrorCodes
utils/        Extensions pures, sans dépendance Spring
```

Package racine : `com.tellenn.artifacts`.

## Repository Map

A full codemap is available at `codemap.md` in the project root.

Before working on any task, read `codemap.md` to understand:
- Project architecture and entry points
- Directory responsibilities and design patterns
- Data flow and Integration points between modules

For deep work on a specific folder, also read that folder's `codemap.md`
(one per package under `src/main/kotlin/com/tellenn/artifacts/`).

---

## Modèle d'exécution — la partie la plus fragile

- **Un `Thread` brut par personnage**, créé par `services/ThreadService.kt`. Pas d'executor,
  pas de coroutines.
- Les personnages sont **codés en dur** dans `config/CharacterConfig.kt`
  (`Renoir`/crafter, `Cloud`/fighter, `Aerith`/alchemist, `Kepo`/miner, `Gustave`/woodworker).
  Changer de personnage = modifier ce fichier.
- `ThreadService.runDefaultBehavior` dispatche sur `config.job` vers le job correspondant.
- **Invariant anti-duplication** : `internalStartThread` refuse de démarrer un second thread vivant
  pour un même personnage, et toute mission passe `isOnMission = true` **avant** d'interrompre.
  Ne le contourne pas : deux threads sur un personnage produisent des erreurs
  `486 "An action is already in progress"` et des désynchronisations position/inventaire.
- Deux façons de lancer une mission : `executeMissionSync` (dans le thread appelant) et
  `assignMissionAsync` (dans un thread dédié). Les deux attendent la mort réelle de l'ancien thread.
- Un job doit **sortir proprement sur interruption** et ne jamais avaler `InterruptedException`.

### Jobs

- Les jobs **héritent de `GenericJob`** (dépendances passées au constructeur de la classe de base)
  et exposent `fun run(characterName: String)`.
  ⚠️ Il n'existe **pas** de `runLoop()` : les anciennes docs l'inventaient.
- `GenericJob` n'est pas abstrait : c'est un `@Component` concret (helpers `init`, `catchBackCrafter`…).

---

## Conventions Kotlin

- `val` par défaut ; `var` seulement si nécessaire.
- `data class` / `sealed class` / `object` / extensions ; préfère les expressions aux statements.
- Pas de `!!` non justifié ; utilise `?.`, `?:`, `require()`, `check()`.
- Collections immuables (`listOf`, `mapOf`), `buildList {}` pour les constructions conditionnelles.
- `lateinit var` uniquement toléré pour les tests ; en production, injection par constructeur.
- Pas de `Any` en paramètre ou retour.

## Conventions Spring

- **Injection par constructeur** exclusivement (pas de `@Autowired` sur champ).
- Scalaire isolé → `@param:Value` (cf. `clients/BaseClientDependencies.kt`).
  Groupe de propriétés → `@ConfigurationProperties` + data class (cf. `config/CraftingProperties.kt`,
  `@ConfigurationPropertiesScan` est actif sur l'application).
- Controllers : zéro logique métier.
- ⚠️ `AppConfig` est un `object` **global mutable** (`maxLevel`), alimenté au démarrage par
  `MainRuntime`. Évite d'y ajouter de l'état : c'est inttestable et invisible pour Spring.

## Clients API (OkHttp)

- Héritent de `BaseArtifactsClient` ; un client = une ressource.
- Le cooldown, les retries et le mapping des codes d'erreur sont **dans la classe de base** :
  `429` (retry borné), `502` (un seul retry), `499` (cooldown), puis `ArtifactsApiException` typée
  via `mapResponseCodeToException`. Ne réimplémente pas cette logique dans un client.
- Les modèles de `models/` mappent les noms de champs **explicitement** via `@param:JsonProperty("snake_case")`
  (300 occurrences dans 26 fichiers). En revanche l'`ObjectMapper` de `BaseArtifactsClient` garde
  `FAIL_ON_UNKNOWN_PROPERTIES=true` : un champ **ajouté** côté serveur fait échouer l'endpoint entier,
  et un champ **requis** disparu lève `MismatchedInputException`. Un endpoint qui « casse après une MàJ
  du jeu » doit faire suspecter ce point avant la logique métier.

## Erreurs

- Utilise `exceptions/` et `ErrorCodes` (ex. `486` verrou d'action, `497` inventaire plein,
  `499` cooldown, `429` rate limit, `422` payload invalide).
- Jamais `RuntimeException` générique ; jamais `TaskFailedException` pour un problème
  d'inventaire ou de banque (ce ne sont pas des échecs de tâche).
- **Demande avant d'introduire un nouveau type d'exception.**

## MongoDB

- Documents suffixés `Document`, `@Document(collection = "…")`, `@Id`.
- Tests d'intégration via Testcontainers (`config/MongoTestBase.kt`).

## Logging (état réel, à ne pas propager)

Deux backends cohabitent : `logback-spring.xml` **et** `log4j2.xml`. Le code utilise
`org.apache.logging.log4j.LogManager` (18 fichiers), `org.slf4j.LoggerFactory` (27 fichiers)
et `lombok.extern.slf4j.Slf4j` (1 fichier).
Pour du code neuf : **SLF4J**, `private val log = LoggerFactory.getLogger(...)`. Pas de Lombok en Kotlin.

## Tests

- JUnit 5 + Mockito dominants. AssertJ n'est utilisé que dans 4 fichiers : suis le style du fichier
  que tu modifies plutôt que d'imposer `assertThat`.
- Noms en backtick, structure Given / When / Then, un assert principal par test.
- Couvre les cas limites : cooldown, inventaire plein, monstre introuvable, item absent.

---

## Pièges déjà rencontrés (vérifie-les avant de conclure)

1. Compteur incrémenté au mauvais endroit / dans la mauvaise branche.
2. Garde `size == 1` manquante (cas à un seul élément).
3. Code mort hors d'un bloc `else` (instruction qui s'exécute toujours).
4. `return` anticipé qui court-circuite une logique encore nécessaire (`craftToTarget`).
5. Navigation bloquée à `region -1` (sentinelle non gérée dans le pathfinding).
6. Double thread sur un personnage → `486` + désync (cf. invariant de `ThreadService`).
7. `Thread.sleep()` direct dans les boucles : 35 occurrences existantes, c'est une dette,
   n'en ajoute pas — utilise les mécanismes de cooldown.
8. **Ne jamais encapsuler un payload API dans un tableau** : l'API répond `422`.

---

## Ce qu'il faut éviter

- Logique métier dans un controller ou un client.
- `catch (e: Exception) { }` silencieux.
- Dupliquer le parsing JSON à la main — passe par Jackson/Spring.
- Créer un utilitaire alors qu'une extension Kotlin standard suffit.
- Commenter du code mort : supprime-le.

## Checklist avant commit

1. `mvn -B test` passe (pas seulement `compile`), en particulier après une modif de
   `GatheringService`, `BankService`, `ThreadService` ou d'un job.
2. Le code est couvert par un test quand il porte de la logique métier.
3. Les exceptions sont typées et sémantiquement justes.
4. Aucun thread supplémentaire créé sans passer par `ThreadService`.
5. Les logs sont au bon niveau et ne contiennent **ni clé API ni secret**.
