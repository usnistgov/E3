# Refactor Plan: Plugin Architecture → core / cli / web

## 0. Status

**Phases 1+2, 3, 4, 5 and 6 are DONE.** Phase 1+2 shipped as commit `02bc31e`, Phase 3 as `035c616`, the Gradle/Boot downgrade as `2de5bb6`. Phases 4–6 are complete but **uncommitted**. Phase 7 is unchanged in intent.

Both pre-existing breakages recorded below were fixed in Phase 2b and are no longer blockers. **Neither was a regression from this refactor**, and both predated it:

| Blocker | Detail | Resolution |
|---|---|---|
| ~~`:web:bootJar` fails~~ **FIXED** | Spring Boot plugin `3.3.2` was incompatible with the `9.8.0` wrapper — `CopyProcessingSpec.getDirMode()` was removed in Gradle 9. Introduced by `db2ab68 "Update gradle and plugins"`; the two versions had never worked together. | Wrapper → `8.14.3`, Boot → `3.5.16`. **The earlier claim that "3.5.x is the first line supporting Gradle 9" was wrong** — Boot 3.5.x supports only Gradle 7.6.4+/8.4+; Gradle 9 support landed in Boot 4.x. Also had to drop `com.gradleup.shadow` `9.6.1` → `8.3.9` in `cli/build.gradle`, because shadow 9.x hard-requires Gradle 9 (`addVariantsFromConfiguration`) — that plugin, not Boot, was the real reason `db2ab68` bumped the wrapper. |
| ~~5 of 85 `:core:test` tests fail~~ **FIXED** | Invisible until now because `:core:test` had never compiled. 2 were Mockito 4.8.1 unable to mock `java.util.function.BiFunction` on Java 23.0.1; 3 were stale test data. | Mockito → `5.24.0`. The 3 quantity failures were **stale tests, not product bugs** — see Phase 2b for the diagnosis. `:core:test` is now 94 tests, 0 failed, 2 skipped. |

Also note: the whole test source set had drifted two steps behind the records and had **never been compiled** — 13 sites were repaired in Phase 1+2. Details in §4.

## 1. What's actually there

**Discovery chain (all in core, all deletable):**

| Stage | Location | Mechanism |
|---|---|---|
| Directory scan | `core/.../plugin/PluginLoader.java:109` | `Files.newDirectoryStream(dir, "*.jar")` |
| Classloader | `PluginLoader.java:81` | `new URLClassLoader(urls, PluginLoader.class.getClassLoader())` — **never `close()`d** |
| Reload trigger | `PluginLoader.java:39` | `Watcher` (JDK `WatchService`, 5s poll) + `CellUtils.withCleanup` |
| Pipeline discovery | `PluginLoader.java:129` (shared helper, `ServiceLoader.load(clazz, loader)`) | `ServiceLoader.load(IPipeline.class, loader)` |
| Mapper discovery | `PluginLoader.java:129` (same helper) | `ServiceLoader.load(IOutputMapper.class, loader)` |
| Extension discovery | `PluginLoader.java:93` | `ClassIndex.getAnnotated(InputExtension.class, loader)` |
| Config path | `Config.java:14` — **now deleted in Phase 4** | hardcoded `Path.of("../config.yml")` + `FileWatcher` + snakeyaml, replaced by `E3Settings` |
| Ordering | `E3.java:174-182` | `@Pipeline(dependencies=…)` → Dexecutor DAG, `SameThreadExecutorService` |
| Wiring | `E3.java:122-170` | anonymous `Task` invoking `IWithAssignableInputs` / `IWithDependency` / `IWithInput`, then `define()` or stash in `synchronousPipelines` |

**Module layout:** 45 `main` java files across 10 plugin modules, 4 test files, 3 JSON schemas. Zero dependency cycles — the DAG is a chain, so a package-preserving `git mv` is a mechanical merge with **no import churn**:

```
quantity → value → residualvalue → discounted → {required, optional} → measures → {edges, sensitivity, uncertainty}
```

**What breaks every request:** `ApiController.java:270` does `new E3()` → `PluginLoader` instance init → new `Watcher` thread + a new `Runtime.addShutdownHook` thread. Two threads per request, never reclaimed.

**What already doesn't compile:** `cli/.../E3.java:61` calls `e3.addListener(...)`; `gov.nist.eee.E3` has no such method (`E3.java:33-233` is its entire surface). `-o/--output` is declared and unused. `readValue(json, Input.class)` can't bind `analysisObject` — only `ApiController` does that hand-mapping.

---

## 2. Target architecture

```
settings.gradle → include 'core', 'cli', 'web', 'validation'
                             ▲ ▲       ▲
                             └─────────┴───────┘   (cli and web both depend on core)
                                        validation ──► core   (for InputParser only)
```

| Project | Owns |
|---|---|
| **core** (142 main = 97 + 45 moved, 8 test, 5 fixtures) ✅ verified | sodium FRP engine, `Input`/`Analysis`/`Alternative`/`Bcn`/`Tree`, all 12 pipelines, all output records, output mappers, `PipelineRegistry`, `E3Settings`, the 3 JSON schemas (`e3-request-schema`, `sensitivity-schema`, `uncertainty-schema`). **No Jackson** (stays pure). |
| **validation** (unchanged scope, +parser) | `JsonSchemaValidator` + new `gov.nist.eee.validation.InputParser`. Depends on core for `Input`/records. This is where the duplicated hand-rolled `analysisObject` mapping lands, once, for both consumers. |
| **cli** | picocli entry point. Renamed `gov.nist.eee.cli.E3` → `E3Cli` (it currently shadows `gov.nist.eee.E3` and forces a fully-qualified call at line 60). |
| **web** | Spring Boot: `ApiController`, security, JPA token store, Thymeleaf, Docker. |

**Deleted outright** (✅ = already done in Phase 1+2, ✅✅ = Phase 3, ✅✅✅ = Phase 4): `plugin/PluginLoader.java` (P3 ✅✅), ✅✅✅ `config/Config.java`, ✅✅✅ `fileutils/Watcher.java`, ✅✅✅ `fileutils/FileWatcher.java`, `ComputeModel.java` (dead dup of `E3.setup` — P7, and **now** zero references: its last importer `SensitivityPipelineTest.java` was deleted in Phase 2b), `Subscription.java` (zero references), `State.java` (P7 — but **is** read at `E3.java:39`/`:61`, see P7), `IMappedPipeline.java` (implemented by nothing), `core/src/main/java/nz/sodium/time/**` (8 files, zero references — P7), ✅ `core/src/main/resources/logback.xml` (`root=trace` shipping onto web+cli classpath), ✅ all 13 `META-INF/services` files, ✅ the stale `cli/.../e3-request-schema.json` (2020 draft, typo `interesteRate`, has `altIds` that core's `Bcn` record no longer has), ✅✅✅ root `config.yml` + `web/src/main/resources/config.yml`, `gov/nist/eee/object/OptionalKey.java` (duplicate of `optional/OptionalKey.java`), ✅✅ `IPipeline.getInstances()` (the last `ServiceLoader` caller in the tree, itself uncalled).

**Package names do not change.** `gov.nist.eee.pipeline.<stage>.*` is preserved, so the 45 moved files and their 4 tests keep working with unmodified imports. Verified: 48 files relocated, all detected by git as renames, no package collisions.

---

## 3. Env var contract (replaces `config.yml`, snakeyaml, and both watchers)

Read **once** into a `final` holder; defaults baked in. `System.getenv()` as the default source, `E3Settings.from(Map<String,String>)` for tests.

| Variable | Default | Effect |
|---|---|---|
| `E3_ENABLE_UNCERTAINTY` | `true` | registers `UncertaintyPipeline` + the `uncertainty` input extension |
| `E3_ENABLE_SENSITIVITY` | `true` | registers `SensitivityPipeline` + `sensitivityObjects` extension |
| `E3_ENABLE_EDGES` | `true` | registers `EdgesPipeline` + `EdgesBaselinePipeline` |
| `E3_UNCERTAINTY_MAX_ITERATIONS` | `10000` | replaces `uncertainty.maxIterations` |
| `E3_UNCERTAINTY_MIN_ITERATIONS` | `500` | replaces `uncertainty.minIterations` |
| `E3_UNCERTAINTY_STRIDE` | `100` | replaces `uncertainty.stride` |
| `E3_UNCERTAINTY_TOLERANCE` | `0.0001` | replaces `uncertainty.tolerance` |

This table is **live** as of Phase 4. `E3_SENSITIVITY_MAX_ITERATIONS` was removed from it — see Phase 4's third correction; it
replaced a `config.yml` key that had no reader.

Flag effects are **threefold**, all required for consistency:

1. the pipeline is absent from `PipelineRegistry` → output key `uncertainty` no longer exists;
2. its `@InputExtension` is absent from `InputExtensionRegistry` → a request containing `"uncertainty"` gets an explicit **400** naming the disabled feature, instead of today's silent `log.warn("Propety: ... does not have a validator, ignoring")` + drop;
3. Dexecutor can't see a dangling `dependencies` reference, because nothing declares one (verified: nothing depends on edges/sensitivity/uncertainty).

Core-chain stages (`quantity`, `values`, `residualvalue`, `discounted`, `required`, `optional`, `baseline-measure`, `measure`) are **not** env-switchable. `PipelineRegistry` asserts at construction that all 12 `@Pipeline.dependencies` entries resolve against the registered set and throws with the offending edge named — so a bad edit fails at startup, not as an NPE inside `E3.setup` at `E3.java:125`.

`web` adds an `ApplicationRunner` that constructs and discards one `E3` so misconfiguration fails at boot rather than on first request.

---

## 4. Execution phases

Each phase ends green or is reverted.

### Phase 1+2 — Gradle skeleton + relocate sources (DONE)

Executed as **one commit**. Merging them was deliberate: once `settings.gradle` excludes the ten plugin modules their `build.gradle` files are inert, so editing them is churn that Phase 2 immediately deletes.

`settings.gradle` → 4 modules. Root `build.gradle` collapsed to an aggregator (`id 'base'`). Three things *had* to go or configuration fails outright: the `application` plugin + block (`mainClass = 'gov.nist.eee.Main'` names a class that does not exist, and root `src/` is empty), the `dependencies {}` and `test {}` blocks (neither configuration exists without `java`), and `org.gradlex.extra-java-module-info` — its `automaticModule("sodium-1.2.0.jar", "nz.sodium")` is dead config, because sodium is vendored as 25 source files at `core/src/main/java/nz/sodium/`, not a jar. `allprojects { repositories; printAllDependencies }` kept.

`core/build.gradle`:
- `snakeyaml`, `classindex` + its `annotationProcessor` — *not* dropped here. The original plan said to drop both in Phase 1; that cannot compile. `Config.java:5` imports snakeyaml (deleted Phase 4); `E3.java:22` and `plugin/PluginLoader.java:11` import `ClassIndex`, and `@IndexAnnotated` sits on `object/InputExtension.java:3` and `pipeline/Pipeline.java:8` (both Phase 3). **snakeyaml dropped in Phase 4 ✅, classindex in Phase 3 ✅.**
- keep `dexecutor`, `commons-math3` (`RiddersSolver`), `commons-lang3` (`Util.java:13`), `jetbrains annotations`. `slf4j-api` is **not** lost when the two above eventually go: it arrives transitively from `dexecutor-core` at compile scope.
- `-parameters` promoted `compileTestJava` → `compileJava`. The original rationale was wrong — javac emits `MethodParameters` for record canonical constructors unconditionally (verified: `Bcn.class`/`Input.class` have the attribute, plain class `E3.class` does not, same `compileJava` run with no `-parameters`), and `Clone.clone` is bounded `<T extends Record>` so it only ever reads record constructors. Kept as harmless future-proofing, not as a fix.

`web/build.gradle`: ten `bootRun.dependsOn ':<module>:jar'` lines deleted — mandatory, those project paths no longer resolve.

`git mv` each module's `src/main/java/gov/nist/eee/pipeline/<stage>/` into core, same for `src/test`. 48 files, all detected as renames. Package names preserved, so no import churn: `@Pipeline.dependencies()` is `Class<?>[]` (`pipeline/Pipeline.java:13`), resolved at compile time. No package collisions — core's `pipeline/` held only the SPI; `object/OptionalKey` vs `pipeline/optional/OptionalKey` and `error/ErrorCode` vs `pipeline/quantity/ErrorCode` stay in separate packages.

Move `sensitivity-schema.json` + `uncertainty-schema.json` into `core/src/main/resources/`; discard all 13 `META-INF/services`. Also deleted in this phase: `core/src/main/resources/logback.xml`, `cli/src/main/resources/e3-request-schema.json`, and the 7 committed jars in `web/plugins/`. That last one matters — `web/plugins` was tracked, was missing `edges`/`sensitivity`/`uncertainty`, and `PluginLoader` scans that directory, so leaving it would have loaded stale pipeline classes and corrupted every Phase 3+ regression check. Same for cli's schema: it sat at the *same classpath path* as core's, and `E3.java:48` resolves it via the **context** classloader, so classpath order picked the 2020 draft with the `interesteRate` typo.

`cli/src/main/java/gov/nist/eee/cli/E3.java:61` — deleted `e3.addListener(System.out::println);`. `:cli:compileJava` had **never compiled**: `gov.nist.eee.E3` has no such method and the listener machinery is already commented out at `E3.java:100-101`. Zero behaviour change.

**Test repair (was not in the original plan).** The test source set had drifted two steps behind the records and had never been compiled — invisible because `:core:test` was never buildable. 13 sites, all mechanical, no semantics changed:
- 2 × `setup(inputStream, )` — a trailing comma, i.e. a hard syntax error. `IPipeline.setup` takes one arg.
- 7 × `new Bcn(` — dropped the `List.of(N)` arg (`altIds`, commented out at `Bcn.java:9`) **and** appended the missing trailing `null` for `@Nullable Double timestepOffset` (`Bcn.java:26`). Net arity was *unchanged* at 18, so the arity error only surfaced after the type error was fixed. Fix type errors first, then re-read the arity.
- 4 × `new Input(` — added the missing `alternativeObjects` (`Input.java:8`) and `extensions` (`Input.java:10`) args, plus an `import java.util.Map;`.

**Gate — use this, not `./gradlew build`:**
```
./gradlew :core:classes :core:compileTestJava :cli:classes :validation:classes :web:classes
```
`./gradlew build` passes as of Phase 2b. It could not before: `:web:bootJar` died on the Gradle 9 incompatibility and `:core:test` had 5 pre-existing failures (§0). The original gate `./gradlew :core:test` passes; 8 test classes was never achievable.

### Phase 2b — Unblock the web build and the test suite (DONE)

Landed after Phase 3 rather than before it, at the user's direction. Its premise was wrong and is corrected below.

1. **Wrapper `9.8.0` → `8.14.3`, Boot `3.3.2` → `3.5.16`.** The original note claimed 3.5.x was the first line supporting Gradle 9 — **false**. Boot 3.5.x supports Gradle 7.6.4+/8.4+ only; Gradle 9 support arrived in Boot 4.x, which would have meant a Framework 7 / Security 7 / Tomcat 11 migration. Going to 8.14.3 keeps Spring Framework 6.2 and `thymeleaf-extras-springsecurity6` valid.
2. **`cli/build.gradle`: `com.gradleup.shadow` `9.6.1` → `8.3.9` — a forced consequence, not a preference.** Shadow 9.x requires Gradle 9 (`AdhocComponentWithVariants.addVariantsFromConfiguration`); on 8.14.3 it fails at configuration time. 8.3.9 is the last 8.x line and supports Gradle 8.3+. The `cli` module uses no shadow task customisation, so this was a zero-risk change. **This means `db2ab68`'s Gradle 9 bump was driven by Shadow, not by Boot** — the reverse is not true.
3. **`io.spring.dependency-management` 1.1.6 deleted, replaced by native BOM support** — `implementation platform('org.springframework.boot:spring-boot-dependencies:3.5.16')` in `web/build.gradle`. The Boot plugin does *not* import the BOM on its own; without this the starters resolve to an empty version. Native `platform()` is preferred over the third-party plugin because it also works on Gradle 9, which eases any later Boot 4 move.
4. **Dropped the hardcoded `2.15.2` pins** on the 7 `com.fasterxml.jackson.*` artifacts and the `5.8.1` JUnit pins, so Boot's BOM governs them. Jackson now resolves to `2.21.4` — note that `json-schema-validator:1.0.86` is compiled against `2.15.2` and was verified to still work at that gap (exercised `JsonSchemaFactory` + `validate` on the real web runtime classpath: valid → 0 messages, invalid → 1). Left alone deliberately: `postgresql`, `commons-lang3`, `json-schema-validator`, `annotations`.
5. **`mockito-core` `4.8.1` → `5.24.0`; `mockito-inline` deleted** (the inline maker is the default from 5.0). The real cause was not a Mockito limitation but the bundled ByteBuddy ~1.12, which cannot read Java 23 class files. Added `-XX:+EnableDynamicAgentLoading` to `test { jvmArgs }` for the JDK 21+ self-attach warning.

**The three "product mismatches" were all stale tests, not product bugs.** All three were off-by-one/left-over artifacts, and none justified a product-behaviour call:

- `singleVarValue` — the expected literal had **25** elements; the pipeline emits **26**. `getValues` (`QuantityPipeline.java:237-240`) loops `i < studyPeriod + 1` and `inflateVarValue` (`QuantityPipeline.java:210`) is called with `s + 1`, so `studyPeriod = 25` → 26 slots. The 25 values were otherwise an exact match, including the correct growth series and the 15 trailing zeros. Fix: one appended `0.0`. (Note the inverse of what §0 originally recorded — expected was short, not long.)
- `multipleVarValue` — the author's bare `fail()` at line 478 was a `Result.Failure`, not an assertion mismatch: `inflateVarValue(value, 26)` receives 25 var values and rejects anything that is neither length 1 nor length 26 with `E7104_PARTIALLY_DEFINED_VAR_VALUE`. Fix: 26 var values (`0.0`, 1.0×10, `0.0`×15) plus the same appended `0.0` in its expected literal.
  These two tests now validate each other, which is what the doc comments always intended: a single `1.0` var value and the explicit `[0.0, 1.0×10, 0.0×15]` list must produce identical output.
- `SensitivityPipelineTest.java` — **deleted** (163 lines). Not a test: 0 assertions, large commented-out bodies, and six `Transaction.runVoid` sends inside one outer transaction, which `StreamSink` forbids. Deleting it also removes the last `ComputeModel` import, unblocking Phase 7's class deletion with no rewrite needed.

**Gate now:**

```bash
./gradlew :web:bootJar                          # BUILD SUCCESSFUL — 71 MB fat jar, Boot 3.5.16, Tomcat 10.1.55
./gradlew :core:test                             # 94 tests, 0 failed, 2 skipped
./gradlew :core:classes :core:compileTestJava :cli:classes :cli:shadowJar :validation:classes :web:classes
```

The host app is back: `:web:bootRun` reaches `Started E3Application in 3.185 seconds` on Spring Boot 3.5.16 / Spring 6.2.19 against the compose Postgres, and `/api/v2/analysis` returns proper typed `API_TOKEN_ERROR` 401s for both a bad header format and an unknown prefix. **The authenticated analysis round-trip was left to the user** — it needs a real row in the `api_token` table.

### Phase 3 — Replace discovery (DONE)

New `core/.../pipeline/PipelineRegistry.java`: one `List<Supplier<IPipeline<?>>>` in topological order (leaf-first), filtered by `E3Settings`, with the dangling-dependency assertion.

New `OutputMapperRegistry.java`: hardcoded `Map<Class<?>, IOutputMapper>` over the 4 core + 3 in-module mappers.

New `object/InputExtensionRegistry.java`: `key → (Class<?>, container, Supplier<InputStream> schema)`, feature-gated; leaves Jackson types out of core.

`E3.java` changes confined to lines 36, 45-47, 53, 57-59, 88:
- swap `plugins.cPipelines` for `PipelineRegistry.pipelines()` (a static final list, no `Cell`)
- drop the `Transaction.run(PluginLoader::new)` initializer
- keep `setup()` / `analyze()` / `createPipelineOutputs()` / `getOutputMapper()` bodies byte-identical

**Finish the classindex removal here** (deferred from Phase 1). Once `PluginLoader` is gone the last three consumers are: strip `@IndexAnnotated` from `pipeline/Pipeline.java:8` and `object/InputExtension.java:3` (and their `org.atteo.classindex` imports), drop the `ClassIndex` import at `E3.java:22`, then remove `classindex` + its `annotationProcessor` from `core/build.gradle`. Do not touch snakeyaml — that is Phase 4.

#### What Phase 3 actually shipped

All 12 pipelines resolve, in order: `quantity, values, residualvalue, discounted, required, optional, baseline-measure, measure, edges-baseline, edges, sensitivity, uncertainty`. Deletions: `plugin/PluginLoader.java`, `IPipeline.getInstances()` (`IPipeline.java:14-20`) and its `ServiceLoader` import — the last `ServiceLoader` caller in the tree, not named in the original plan.

Five deviations from the phase as written above, all deliberate:

1. **`E3Settings` + `Feature` were created in Phase 3, not Phase 4.** The original text contradicted itself (Phase 3 said "filtered by `E3Settings`", Phase 4 said "New `E3Settings`"). Phase 4 is now just the `Config`/`Watcher` teardown. `E3Settings.getInstance()` reads `System.getenv()` once into a `final` holder; `from(Map<String,String>)` is the test entry point. An unparseable value warns and falls back rather than throwing, so a typo in a Docker env block cannot take the host down.
2. **`InputExtensionRegistry` took the key-first shape and `ApiController` was patched in the same phase** rather than deferred to Phase 6, because the two shapes are incompatible. `@InputExtension` remains the single source of truth for key/container/schema, so the two extensions cannot drift from their annotations. This pre-empts the singleton's non-final mutable `extensions` field (`ApiController.java:54`, written at `:293` while other request threads read it at `:125`/`:177` — a live `HashMap` data race) by threading the map through `validateExtensions`/`createInputObject` as a parameter. Per-request validator construction is **kept**: sharing `JsonSchemaValidator` across threads would need a thread-safety argument this phase has not established, so hoisting it to a `@Component` stays in Phase 6.
3. **`E3.java:64-72` `addDefaultOutputMappers` was deleted, not ported.** It mutated its argument map. Harmless while `PluginLoader` handed back a fresh map per classloader reload, but it would corrupt the shared static registry across request threads. The registry map is now immutable. `E3.java:55`'s `cOutputMappers.listen(System.out::println)` went with it — it printed the mapper map to stdout on every request. All 7 mappers were checked and are stateless.
4. **The dangling-dependency assertion covers `inputDependencies` as well as `dependencies`.** The original only named `dependencies`, but a dangling input dependency hits `modelCache.get(dependency)` at `E3.java:147` → `null` → `CellUtils.sequence([null])`, an NPE rather than a clean failure. No flag combination can actually dangle: `E3_ENABLE_EDGES` gates `EdgesPipeline` *and* `EdgesBaselinePipeline` together, and sensitivity/uncertainty depend only on the always-on core chain.
5. **`PipelineRegistry.pipelines()` returns fresh instances per call, never a shared list.** `ApiController.java:270` constructs an `E3` per request and pipelines hold mutable cell state wired by `setup()`; sharing them would cross-contaminate concurrent requests. This is asserted by `PipelineRegistryTest.everyCallReturnsFreshInstances`.

**New verification, since the host app is still unbuildable.** `core/src/test/java/gov/nist/eee/pipeline/PipelineRegistryTest.java` (11 tests) is the first end-to-end `E3` test in the repo — `E3Test.java:14-21` is still fully commented out. It covers the registry contents and order, per-call freshness, feature filtering, mapper resolution, extension gating, `E3Settings` fallbacks, a real `E3.analyze()` returning all 10 requested output keys, and a thread-leak assertion. *(Count corrected in Phase 4: this line originally said "96 tests, 5 failed, 2 skipped". The real figures after Phase 3 were **94 tests, 0 failed, 2 skipped** — Phase 2b had already fixed the five failures §0 refers to, and this test class's 11 tests were already included in the 94. Phase 4 added 3, giving 97.)*

**What the thread-leak test proves.** `plan.md` §1 line 38 claimed 2 threads per request. That is now measurably zero: constructing 100 `E3` instances leaves the live-thread count unchanged (10 → 10, all JVM infrastructure). The one remaining watch thread in core is `Config`'s static `FileWatcher` — one per JVM, not per request, and it dies with Phase 4.

**Left behind, now deleted:** `Watcher.java` was unreferenced at the end of Phase 3 (`FileWatcher extends Watcher` was the only remaining edge, reached only from `Config`), as was `config.yml:1-2`'s `core.pluginDirectory` key. **Phase 4 deleted all four** (`Config`, `Watcher`, `FileWatcher`, both `config.yml`s).

**Not done, deliberately:** §6 items 1, 2, 3 and 4. With a feature disabled its key is simply absent from the registry, so a request naming it still falls through to the existing silent `log.warn("Propety: ... ignoring")` at `ApiController.java:180`. Behaviour is unchanged from today; the 400 needs §6 sign-off.

**Gate — both green at the time of writing:**
```
./gradlew :core:classes :core:compileTestJava :cli:classes :validation:classes :web:classes
./gradlew :core:test    # 94 tests, 0 failed, 2 skipped (PipelineRegistryTest's 11 included; the count this phase misreported as 96/5-failed)
```

### Phase 4 — Config to env (DONE)

`config/E3Settings.java` and `config/Feature.java` already existed from Phase 3, so this phase was only the teardown.

**`UncertaintyPipeline.java`** — the sole reader of `Config` in the entire tree. `:45-53`'s
`Cell<UncertaintyConfig> cConfig = Config.cConfigs.map(…)` became `private final UncertaintyConfig cConfig =
UncertaintyConfig.from(E3Settings.getInstance())`, and `:83`'s `var config = cConfig.sample()` was deleted, leaving 6 call
sites (`:106-109` tolerance, `:121`/`:124`/`:125` max/min/stride) reading `cConfig.…` instead of `config.…`. The
`Cell` wrapper went with it: settings are read once and immutable, so there was nothing left for a stream to carry.
`UncertaintyConfig` gained a `from(E3Settings)` factory rather than being deleted — the loop's iteration bounds are a
pipeline-local value, and this kept `run()`'s body otherwise byte-identical.

**Deleted:** `config/Config.java`, `fileutils/Watcher.java`, `fileutils/FileWatcher.java` (the whole `fileutils` package,
which held nothing else), root `config.yml`, and `web/src/main/resources/config.yml`. `snakeyaml` then dropped from
`core/build.gradle` — verified absent from `:core`'s `runtimeClasspath`.

#### Three corrections to this phase as originally written

1. **`docker-compose.yml` needed no change at all.** The original text said to delete "docker-compose.yml's implicit
   reliance on it". There is no such reliance: the file mounts only `application.properties` and `oauth2.properties` as
   `configs:` (`docker-compose.yml:10-14`, `:28-32`), and never mentions config. No env block was added either, because
   the defaults now baked into `E3Settings` are identical to the `config.yml` values the container effectively used, so
   container behaviour is unchanged with no configuration at all.
2. **`E3_SENSITIVITY_MAX_ITERATIONS` was deleted as a phantom.** `E3Settings` carried the field and plan.md §3 documented it
   as replacing `sensitivity.maxIterations`, but that `config.yml` key **had no reader** — grepping `maxIterations` hit only
   `config.yml` and `UncertaintyPipeline` — and `SensitivityPipeline` has no iteration cap of any kind. It was a setting
   that did nothing. Field and §3 row both removed rather than documented as a contract.
3. **The container was almost certainly never reading `config.yml` at all.** `Config.java:14`'s hardcoded
   `Path.of("../config.yml")` resolves against the process working directory, and the Dockerfile sets no `WORKDIR`, so CWD
   is `/` and the path is `/config.yml` — while `web/src/main/resources/config.yml` is packaged into `BOOT-INF/classes` and
   `COPY`d to `/app/config.yml` (`Dockerfile:15`). `FileWatcher.java:14-15` throws `IllegalArgumentException` when the file
   is not a regular file, and that is inside `Config`'s **static** initializer, so it would surface as
   `ExceptionInInitializerError` the moment `PipelineRegistry` constructs `UncertaintyPipeline` — i.e. on every request.
   Locally it worked, because `./gradlew :web:bootRun` runs with CWD `web/`, making `../config.yml` the repo root. Not
   confirmed against a running container, but the CWD dependency is now gone regardless.

#### The defaults question, settled

`UncertaintyPipeline.java:49-51`'s in-code defaults were `minIterations=1000, stride=500, tolerance=0.001`, but
`config.yml` used `500 / 100 / 0.0001` and, since the file always existed, its values were what actually ran; the code
defaults were unreachable. `E3Settings` matches `config.yml`, so **no deployed behaviour changed**. `uncertaintyDefaults
MatchTheFormerConfigFile` now pins those four numbers so the two cannot drift.

#### Test correction worth recording

The tightened thread test **cannot** work by thread name. `Watcher.java:40` started `new Thread(this::callback).start()` —
an *unnamed* thread, so its name was `"Thread-N"` and a `name.contains("watch")` assertion would have passed even with the
watcher alive. Verified empirically with a standalone probe: a thread blocked in a `gov.nist.eee.fileutils` callback has
name `Thread-0` (name match `false`) but is found via stack-trace inspection (`true`). `noWatcherThreadExists` therefore
walks `Thread.getAllStackTraces()` and asserts no live frame starts with `gov.nist.eee.fileutils`, which catches the
regression at the point of reintroduction rather than only as a per-request count delta.

`e3ConstructionStartsNoThreads` also lost its priming `new E3()` — that call existed only to initialise `Config`'s static
watcher *before* the baseline was taken, so the test could not have detected a watcher that was already running. It now
measures from a cold JVM.

**Also corrected: the test counts.** Two figures in this document were wrong. Phase 3's gate claimed **96 tests, 5 failed**; the real post-Phase-3 figures were **94 tests, 0 failed, 2 skipped** (Phase 2b had already fixed the five failures §0 refers to, and `PipelineRegistryTest`'s 11 tests were already inside that 94 — the two numbers were never additive). Phase 4 added 3 tests, so the suite is now **97 tests, 0 failed, 2 skipped**, verified against the JUnit XML rather than by addition.

**Gate — both green at the time of writing:**
```
./gradlew :core:classes :core:compileTestJava :cli:classes :cli:shadowJar :validation:classes :web:classes :web:bootJar
./gradlew :core:test    # 97 tests, 0 failed, 2 skipped
```

`README.md` gained a Configuration section documenting all 8 surviving variables, so the replacement surface for
`config.yml` is documented in the same change that removes it.

### Phase 5 — Fix the CLI (DONE)

`cli/.../E3Cli.java`:
- ~~drop `addListener`~~ — **already done in Phase 1+2**; `cli/.../E3.java:61` was deleted so `:cli:compileJava` builds. Remaining: capture `analyze()`'s return map
- actually honour `-o/--output`
- use `InputParser` for binding
- read the schema from core (the colliding cli's copy of `e3-request-schema.json` is already deleted, so `E3.java:48`'s context-classloader lookup now resolves core's copy deterministically)
- add `@Parameters(index="1", arity="0..1") String outputObjects` and an `--enable/--disable` pair that only overrides the same env vars the rest of the system reads

**Phase 5 is done.** What landed, and what the tests then found:

| Change | Where |
|---|---|
| `IWithSettings` capability, `E3(E3Settings)`, `E3()` delegating | `core/E3.java`, `core/.../IWithSettings.java`, `UncertaintyPipeline` |
| `InputParser` (validates, then binds the three parts + registry-driven extensions) | `validation/.../InputParser.java`, `InvalidRequestException` |
| `-o/--output`, positional `OUTPUT_OBJECTS`, repeatable `--enable/--disable`, clean exit codes | `cli/.../E3Cli.java` |
| stderr-only WARN logging, so stdout stays pure JSON | `cli/src/main/resources/logback.xml` |
| Shared valid request fixture, used by both modules' tests | `core/src/testFixtures/resources/sample-request.json` |

Four defects that only surfaced by running it, not by reading it:
- **Serialization was completely broken.** The output records keep their values in `private`/`protected` fields with no accessors. Spring Boot is configured with `spring.jackson.visibility.all=any` (`web/src/main/resources/application.properties:3`), so web serializes them; the CLI's mapper did not, so every run died with `NoSerializerFound … RequiredCashflow`. The CLI mapper now mirrors the web configuration. This is §5's wire-contract rule, and it is the reason response keys are Java field names.
- **`-o/--output` never worked.** `names = {"-o, --output"}` registers one literal name, so `--output` was rejected as an unknown option. The synopsis rendered it plausibly, which is why it survived. Now `{"-o", "--output"}`.
- **Expected failures printed a colored stack trace.** picocli hands an execution-exception handler the *cause*, discarding the wrapper's message, so a missing file reported only its own path. Causes are now logged at debug and the user-facing message is kept.
- **Colour leaked into redirected logs.** `Ansi.AUTO` consults `System.console()`, which on a current JDK is non-null even when redirected. Now `Ansi.OFF` throughout.

Verified by running both paths on the same request: CLI and web produce **byte-identical** output (`optional`/`required`/`measure`, 24 series + `altId` per alternative). Tests: core 97 (unchanged), validation 8 new, cli 9 new.

Left open, deliberately:
- `cli` and `validation` resolve **Jackson 2.15.2** (pulled in by `json-schema-validator:1.0.86`) while `web` resolves **2.21.4** from Spring Boot. Output currently matches, but the two paths are not provably running the same mapper version. Worth aligning `json-schema-validator` in its own phase.
- ~~`InputParser`'s public constructor does `new E3().getValidationSchema()`, building a whole default `E3` just to reach a classpath resource, and using the environment settings rather than the ones passed in.~~ — **fixed in Phase 6**: it calls `E3.validationSchema()` and honours the passed settings.
- The `ResultNonSequenceOutputMapper` warnings (`Error 0x0000: This region is unreachable in normal execution`) appear on **both** paths for this request, so they are pre-existing product behaviour, not a Phase 5 regression.

### Phase 6 — Web (DONE)

`ApiController`: replace the per-request validator construction with a `@Component` built once at startup from `InputExtensionRegistry` + `InputParser`. Add the warmup `ApplicationRunner`. Keep `new E3()` per request — once the watcher, classloader, and config watcher are gone, construction is a field graph with zero threads (measured in Phase 3: 100 constructions leak zero threads). **Halved by Phase 3:** the non-final mutable `extensions` field is already gone, so the `HashMap` data race on the singleton is fixed. What remains here is only the *hoisting* to a startup-built `@Component`, which needs a thread-safety argument for sharing one `JsonSchemaValidator` across requests — Phase 3 deliberately kept per-request construction rather than assume it.

`Dockerfile`: drop `ARG PLUGINS`, `RUN mkdir -p /app/plugins`, `COPY ${PLUGINS} /app/plugins`.
`build-docker.sh`: drop `--build-arg PLUGINS=./plugins`.

This also lands the fix for the shipped-image bug where `web/plugins/` was missing `edges`, `sensitivity`, and `uncertainty` — those 7 stale jars were tracked in git and were **deleted in Phase 1+2**, along with the root `plugins/` output directory.

**Phase 6 is done.** `ApiController` shed 185 lines and 13 imports: `getExtensionType`, `buildExtensionValidators`, `validateMainNode`, `validateExtensions`, `createInputObject` and the `mapper` field all went, replaced by one `parser.parse(payload)` call and a `Result.on(success, failure)`. Every claim Phase 5 made about CLI/web parity now holds through the same code path rather than by parallel implementation.

| Change | Where |
|---|---|
| `@Bean InputParser`, built once with Spring's `ObjectMapper` | `web/config/E3RequestParserConfig.java` |
| Warmup `ApplicationRunner`; one `new E3(settings)` built and discarded | `web/config/E3WarmupRunner.java` |
| `InvalidRequestException` → 400 `PARSE_ERROR` | `web/ExceptionTranslator.java` |
| `E3.getValidationSchema()` → `static E3.validationSchema()` | `core/E3.java` |
| `initializeValidators()` at construction | `validation/JsonSchemaValidator.java` |
| Concurrency proof for the shared parser (2 tests) | `validation/src/test/.../InputParserConcurrencyTest.java` |

**The thread-safety argument Phase 3 said it lacked, established.** `InputParser` is immutable after construction and `JsonSchema` documents itself as safe for concurrent use once built, but that only covers *using* a validator. Building one was still unsynchronized: `JsonSchema`'s validator map is filled lazily on first use, so N request threads racing on a shared parser could each populate it. `JsonSchemaValidator.getJsonSchema` now calls `initializeValidators()` so that map is published on the startup thread instead. This is safe here only because all three schemas contain **zero `$ref` and zero `discriminator`** — networknt keeps `$ref` parsing state on the schema itself, which its own javadoc does not promise is safe to share; a future `$ref` would reintroduce the hazard and needs a look before it lands.

`InputParserConcurrencyTest` was checked by fault injection, not just by passing. Injecting a shared mutable accumulator into `bind` — precisely the shape an unsynchronized per-call structure would have — made `oneParserBindsIdenticallyOnEveryThread` fail; both tests pass again once reverted. Neither parser is warmed before its threads start, so the first-use race stays inside the measured window rather than being hidden by an earlier parse.

**Two fixes for the Phase 5 leftover this phase inherited.** `InputParser`'s constructor built an entire default `E3` just to reach a classpath resource, and ignored the `E3Settings` it was handed; it now calls `E3.validationSchema()` and honours the passed settings. The accessor became `static` for that reason, which also makes the dependency obvious to the compiler instead of invisible.

**Verified by running the real thing, not only by tests.** With the container's Postgres and a temporary bcrypt token: warmup logged `E3 engine warmed up. uncertainty=true, sensitivity=true, edges=true`; a valid request returned 200 with `optional`/`required` output; 24 concurrent requests through the one shared parser all returned 200; bad token → 401 `API_TOKEN_ERROR`; missing `bcnObjects` → 400 `VALIDATION_ERROR` with `[$.bcnObjects: is missing but it is required]`; malformed extension binding → 400 (was a 500 before this phase); non-JSON body → 400 `PARSE_ERROR`. The temporary token row was deleted afterwards.

**Left open, deliberately:**
- §6 items 1–4 remain untouched: a property with no registered validator is still silently skipped with `log.warn("Propety: ...")` — now in `InputParser.java:161`, typo included. Making it a 400 still needs §6 sign-off.
- `cli`/`validation` still resolve Jackson 2.15.2 while `web` resolves 2.21.4. Phase 6 makes this *safer* rather than fixed: the web path now shares the CLI's `InputParser` code, so only the mapper version differs.
- **The container image cannot run the current build.** `docker build` succeeds, but the image is `eclipse-temurin:21.0.2_13-jre` while the build compiles to class file version 67 (Java 23) — `UnsupportedClassVersionError` at startup. Pre-existing, unrelated to Phase 6, and left for the phase that owns the Dockerfile.

**Gate — green:**
```
./gradlew :core:classes :core:compileTestJava :cli:classes :cli:shadowJar :validation:classes :web:classes :web:bootJar
./gradlew :core:test    # 97 tests, 0 failed, 2 skipped
./gradlew :validation:test    # 10 tests, 0 failed (8 from Phase 5, 2 new)
./gradlew :cli:test    # 9 tests, 0 failed
```

### Phase 7 — Cleanup

Delete root `build/` fossil. (`plugins/`, the ten module dirs, and `web/plugins/` are **already gone** — removed in Phase 1+2 once nothing tracked remained under them.)

Dead-code sweep — re-verified against the merged tree, with two corrections:
- `nz/sodium/time` (8 files) — confirmed zero references outside the package itself. The other 25 files under `nz/sodium/` are the live FRP engine and stay.
- `Subscription`, `IMappedPipeline` — confirmed zero references.
- `ComputeModel` — **import cleared** in Phase 2b: `SensitivityPipelineTest.java` was deleted, so nothing imports it any more. Deleting the class in Phase 7 is now mechanical.
- `State` — **not** "written, never read" as previously claimed: `E3.java:39` initialises `cState` with `State.INIT` and `E3.java:61` sends `State.OUTPUT`. Only the *decision* use is dead — the gate that would read it is commented out at `E3.java:100`. Delete the field, both sends, and the commented line together.
- `Formula.annulaizedROI` (`edges/.../Formula.java:4`) — misspelled and uncalled; live path is `EdgesPipeline.annualizedROI:194`
- `SensitivityPipeline.createAccumulator` (`:158-164`, no callers)
- `UncertaintyErrorCode.E0003` (static-imported at `UncertaintyPipeline.java:29`, never thrown)
- `Pipeline.internal()` (declared at `Pipeline.java:12`, never read — so `quantity` is currently emittable as an output key and will remain so)

---

## 5. Wire-contract rules — do not violate

- **JSON keys are Java field names**, because `application.properties:3` sets `spring.jackson.visibility.all=any`. `MeasureSummary` (21 components), `EdgesSummary` (28), `NormalizedRequiredCashflow`'s 24 protected lists, `OptionalCashflow`, `RequiredCashflow` — no renames, no field reordering, no visibility changes.
- Required output = **24 series per alternative** (cost/benefit × discounted/non-discounted × 6 axes), non-applicable series as zeros, never absent.
- Optional output keyed on `(alternative, tag)`; `units` taken from the first BCN in the group with no consistency check; `OptionalCashflow.add` is dead because the pipeline calls `Util.elementwiseAdd` directly.
- Values keep their entered sign; `COST` vs `BENEFIT` carries direction. No sign flip in the value stage.
- `irr` is Ridders at `MeasureSummaryPipeline.java:537`, not a generic root-finder: both brackets, 100 iterations, tol `0.0001`, `sumIrr` = `values[i]/FastMath.pow(1+r, i)`, `NoBracketingException` → `null` + `warn`. Untouched by this refactor — do not "clean it up."
- Failure modes differ per output and are client-visible: `ResultOutputMapper` and `ResultNonSequenceOutputMapper` emit **`null`** for the whole value (`logger.warn`), `ResultListMapper` **throws**. And the synchronous path never applies its `@OutputMapper` at all — the mapper call at `E3.java:216-218` is commented out, so a `Result.Failure` from uncertainty is **silently dropped** (no key in the response, no log).

---

## 6. Behaviour changes needing sign-off

These are improvements, not refactor necessities. Each is a one-line-ish change; say which to take.

1. **Unknown `outputObjects` key → 400.** Today `Util.toMap(x -> x, outputs::get).apply(requested)` (`E3.java:97`) puts a **literal `null`** into the response for any unrecognised key. Related: the schema description at `e3-request-schema.json:21-27` claims keys are "case insensitive" — they are not; matching is exact `String.equals`. Proposed: validate `outputObjects` against the registered names at request time, 400 with the valid list.
2. **Disabled feature + request references it → 400** (was silent drop). Part of §3.
3. **Response key order becomes deterministic** (registry order rather than `HashMap` order). JSON object ordering isn't semantically meaningful, but any manual comparison will need key-order normalisation.
4. **`uncertainty` failures become visible.** A `Result.Failure` currently vanishes silently; uncommenting `E3.java:216-218` to apply `ResultListMapper` would instead surface the error — but `ResultListMapper` *throws*, turning a soft failure into a 500. Needs a real decision, not a mechanical uncomment.

---

## 7. Risk register

Regression checking is **manual** — there is no end-to-end test anywhere in the repo, and `E3Test.java:14-21` is fully commented out. Treat every phase as requiring a hand-run comparison against a known-good client request.

> **A host app now exists (Phase 2b).** `:web:bootJar` builds and `:web:bootRun` starts against the compose Postgres, so §7's hand-run comparison is possible again — it just needs a valid `api_token` row. Note also that `:core:test` had never compiled before Phase 1+2 — the original "85 tests" were not a regression baseline, they were a first run.

| Risk | Evidence | Mitigation |
|---|---|---|
| ~~**No working host app for the manual regression check**~~ | `:web:bootJar` → `CopyProcessingSpec.getDirMode()` | **Resolved in Phase 2b** — `bootJar` builds, `bootRun` serves |
| ~~**The 5 failing tests get misread as refactor regressions**~~ | They predated the refactor and were hidden because `:core:test` never compiled | **Resolved in Phase 2b** — all 5 fixed as stale tests + Mockito bump. 94 tests, 0 failed, 2 skipped |
| Boot 4 / Gradle 9 deferred, not abandoned | Boot 3.5.x cannot run on Gradle 9 (see Phase 2b), and shadow 9.x cannot run on Gradle 8.14 | Both are pinned back one line. Revisit together, not piecemeal — Boot 4 means Framework 7 / Security 7 / Tomcat 11 |
| Output silently changes during the merge | No end-to-end test exists; manual verification only | Change one phase at a time; re-run a known-good request after Phases 3, 4, and 6 (Phase 2's check is moot — it has no pipeline loading yet). **Partly mitigated in Phase 3** — `PipelineRegistryTest.e3AnalyzesThroughTheRegistry` is now the first real `E3` end-to-end test, but it is a structural check, not a golden-output comparison, so it catches broken wiring and not a changed number. **Phase 4 is the lowest-risk phase so far** — it changed no arithmetic, only where four iteration bounds are read from, and `uncertaintyDefaultsMatchTheFormerConfigFile` pins those numbers to the values `config.yml` actually used |
| Uncertainty not reproducible when checking by hand | `UncertaintyPipeline.java:182`/`:185` reseed per draw from a seeded root | `JDKRandomGenerator(seed)` at `:222` is deterministic — always pass an explicit `seed` when comparing. Do not bump commons-math3 |
| Name collision on merge | `gov.nist.eee.object.OptionalKey` vs `gov.nist.eee.pipeline.optional.OptionalKey`; `gov.nist.eee.error.ErrorCode` vs `quantity/ErrorCode` | **Resolved** — both survived the Phase 1+2 merge in separate packages with no conflict. Delete only the `OptionalKey` dup. `util.Result` vs `validation.Result` are already coexisting |
| `Model` merge throws on path conflict | `Tree.combine` → `IllegalStateException("Cannot add a leave to an already existing node")`, reached via `E3.java:151-158` | Merge order for `inputDependencies` is preserved byte-identically |
| Stale plugin jars shadow the new registry | `PluginLoader` scans `web/plugins/`, which was **tracked in git** and held 7 jars missing `edges`/`sensitivity`/`uncertainty` | **Resolved** — deleted in Phase 1+2, along with the root `plugins/` output dir |
| ~~`ComputeModel` deletion breaks a test build~~ | `SensitivityPipelineTest.java:3` imported it | **Resolved in Phase 2b** — that file was deleted; `ComputeModel` now has zero importers |
| Committed secrets in scope | `web/src/main/resources/oauth2.properties:2` has a live Google client **secret**; `application.properties:20-22` hardcodes Postgres creds with `ddl-auto=update` and TRACE SQL logging on | Out of scope for this refactor, but flagging — this secret should be rotated regardless |