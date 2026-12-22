# DI-20 Solver Validation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A `POST /api/v1/fms/routing/validate` operation in the fms-gateway that tells whether a solver can solve a problem with the given parameters, and a `/solve` that refuses with 422 when it cannot.

**Architecture:** The gateway collects issues instead of throwing: parameter checks against the manifest (in `SolverRegistry`) and capacity checks (in a new `SolverValidator`). `/validate` also merges the engine's own `analyze-path` verdict through a `warnings`/`errors` convention; `/solve` runs only the gateway checks before dispatching. The quantum engine reports `QUANTUM_NOT_VIABLE` as a warning in its v2 analysis.

**Tech Stack:** Java 22, Spring Boot 3.2 (web + webflux `WebClient`), JUnit 5 + AssertJ, `@WebMvcTest` + `@MockBean`; Python 3 + FastAPI + unittest for the quantum engine.

**Spec:** `docs/superpowers/specs/2026-12-04-di20-solver-validation-design.md`

## Global Constraints

- Work only in `Solver-FMS/` (fms-gateway, quantum engine, docs). Do not touch `data-service/` or `frontend/`.
- `/analyze` keeps its path, body and response; the frontend reads `analysis.is_viable` and `analysis.features` from it.
- `ValidationReport` JSON fields, exactly: `solverType`, `solvable`, `errors`, `warnings`, `engine`. Each issue: `code`, `message`.
- Codes, exactly: `PARAMETER_UNKNOWN` (warning), `PARAMETER_REQUIRED`, `PARAMETER_INVALID`, `PARAMETER_OUT_OF_RANGE`, `CUSTOMER_DEMAND_EXCEEDS_CAPACITY` (errors), `FLEET_CAPACITY_EXCEEDED`, `ENGINE_ANALYSIS_UNAVAILABLE`, `QUANTUM_NOT_VIABLE` (warnings).
- `QUANTUM_NOT_VIABLE` is never an error: a non-viable quantum run still falls back to PyVRP.
- `/validate`: 200 for any well-formed request; 400 when malformed (existing `validateConsistency` + bean validation); 404 for an unregistered solver (existing `SolverNotFoundException`).
- `/solve` with errors: 422 with the `ValidationReport` as body, engine not called. It never calls the engine's analysis.
- `resolveParameters` keeps throwing `IllegalArgumentException` with today's messages (existing tests in `QuantumSolversCatalogTest` assert them).
- Commits in English, Conventional Commits style, ending with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Push nothing.
- Java comments and Javadoc in Spanish without accents, as the existing gateway code; docs in English. No em dashes in docs.

## Review Focus

- `parameters` null or `{}` on a solver whose parameters all have defaults: no issues, defaults filled. Test in Task 1.
- `vehicles` null or empty list: capacity checks skipped, no NPE. Test in Task 2.
- Very large demands: totals summed as `long`, no overflow into a false "fits". Test in Task 2.
- Engine analysis whose `warnings` is not a list, or holds non-object entries: ignored, `/validate` still 200. Test in Task 2.
- `/validate` for a solver that is switched off (RANDOM by default): 404 like `/solve`, not 500. Test in Task 3.

---

### Task 1: Collect parameter issues instead of throwing

**Files:**
- Create: `Solver-FMS/fms-gateway/src/main/java/com/delivera/fms/routing/dto/ValidationIssue.java`
- Create: `Solver-FMS/fms-gateway/src/main/java/com/delivera/fms/routing/service/ParameterCheck.java`
- Modify: `Solver-FMS/fms-gateway/src/main/java/com/delivera/fms/routing/service/SolverRegistry.java` (`resolveParameters`, `checked`, `outOfRange`, lines ~178-251)
- Test: `Solver-FMS/fms-gateway/src/test/java/com/delivera/fms/routing/service/SolverRegistryParameterCheckTest.java`

**Interfaces:**
- Produces:
  - `record ValidationIssue(String code, String message)` with `public static final String` constants for every code in Global Constraints, and `@Schema` annotations.
  - `record ParameterCheck(Map<String, Object> effective, List<ValidationIssue> errors, List<ValidationIssue> warnings)`.
  - `ParameterCheck SolverRegistry.checkParameters(TypeSolver type, Map<String, Object> requested)`: never throws for bad values; throws `SolverNotFoundException` for an unregistered type.
  - `resolveParameters(...)` unchanged signature: calls `checkParameters`, throws `IllegalArgumentException(errors.get(0).message())` if any error, else returns `effective`.

- [ ] **Step 1: Run the gateway suite as a baseline**

Run: `mvn -q test` in `Solver-FMS/fms-gateway`
Expected: BUILD SUCCESS (the benchmark test is skipped without `-Dbenchmark=true`).

- [ ] **Step 2: Write the failing tests**

Build a `SolverRegistry` by hand as `EngineDispatcherPathsTest` does, with one engine (`TypeSolver.GENETIC`) declaring: `populationSize` INTEGER default 150 min 10 max 2000; `crossoverProbability` DOUBLE default 0.9 min 0 max 1; `seed` INTEGER, no default, `required=false`; `budget` INTEGER, no default, `required=true`. Tests:

```java
@Test void unknownParameterIsAWarningAndIsDropped()
// checkParameters(GENETIC, Map.of("budget", 1, "foo", 3)): errors empty;
// warnings codes == [PARAMETER_UNKNOWN], message contains "foo"; effective has no "foo".

@Test void missingRequiredParameterIsAnError()
// checkParameters(GENETIC, Map.of()): errors codes == [PARAMETER_REQUIRED], message contains "budget".

@Test void nonConvertibleValueIsAnError()
// Map.of("budget", 1, "populationSize", "many") -> errors codes == [PARAMETER_INVALID].

@Test void outOfRangeValueIsAnError()
// Map.of("budget", 1, "populationSize", 5) -> errors codes == [PARAMETER_OUT_OF_RANGE], message contains "minimum is 10".

@Test void everyBadParameterIsReportedAtOnce()
// Map.of("populationSize", 5, "crossoverProbability", 2.0) -> 3 errors
// (OUT_OF_RANGE x2 and REQUIRED for budget), in declaration order.

@Test void nullOrEmptyParametersOnlyFillDefaults()
// Engine without `budget`: checkParameters(type, null) and (type, Map.of()) ->
// no errors, no warnings, effective == {populationSize=150, crossoverProbability=0.9}.

@Test void resolveParametersStillThrowsTheFirstError()
// resolveParameters(GENETIC, Map.of("budget", 1, "populationSize", 5)) throws
// IllegalArgumentException with message containing "minimum is 10".
```

- [ ] **Step 3: Run them to verify they fail**

Run: `mvn -q test -Dtest=SolverRegistryParameterCheckTest`
Expected: compilation failure (`checkParameters`, `ValidationIssue` missing).

- [ ] **Step 4: Implement `ValidationIssue`, `ParameterCheck` and `SolverRegistry.checkParameters`**

Move today's loop into `checkParameters`, turning each `throw` into an issue with the same message text; the unknown-parameter `log.warn` stays and also adds a warning ("Solver X does not declare parameter 'foo'; it will be ignored"). A value that fails the type check is not range-checked and not put in `effective`.

- [ ] **Step 5: Run the new tests and the existing suite**

Run: `mvn -q test`
Expected: BUILD SUCCESS, including `QuantumSolversCatalogTest`.

- [ ] **Step 6: Commit**

```bash
git add Solver-FMS/fms-gateway/src docs/superpowers
git commit -m "feat(solver-fms): collect solver parameter issues instead of throwing"
```

---

### Task 2: SolverValidator with capacity checks and engine analysis

**Files:**
- Create: `Solver-FMS/fms-gateway/src/main/java/com/delivera/fms/routing/dto/ValidationReport.java`
- Create: `Solver-FMS/fms-gateway/src/main/java/com/delivera/fms/routing/service/SolverValidator.java`
- Test: `Solver-FMS/fms-gateway/src/test/java/com/delivera/fms/routing/service/SolverValidatorTest.java`

**Interfaces:**
- Consumes: `SolverRegistry.checkParameters`, `SolverRegistry.analyzePathFor`, `EngineDispatcher.analyze(RoutingRequest): Map<String, Object>` (throws `EngineUnavailableException` or `WebClientResponseException` on engine failure), `ValidationIssue` constants.
- Produces:
  - `record ValidationReport(TypeSolver solverType, boolean solvable, List<ValidationIssue> errors, List<ValidationIssue> warnings, Map<String, Object> engine)` with `static ValidationReport of(TypeSolver, List<ValidationIssue> errors, List<ValidationIssue> warnings, Map<String, Object> engine)` setting `solvable = errors.isEmpty()`; `@Schema` on every field.
  - `@Service SolverValidator(SolverRegistry registry, EngineDispatcher dispatcher)` with `ValidationReport validate(RoutingRequest request, boolean includeEngineAnalysis)`.

- [ ] **Step 1: Write the failing tests**

Same fake `HttpServer` setup as `EngineDispatcherPathsTest`: `TypeSolver.HGS` with `analyze-path` `/custom/analyze`, `TypeSolver.GREEDY` without one, plus a handler that can answer 500. Tests:

```java
@Test void customerAboveTheLargestVehicleIsAnError()
// vehicles capacity 100 and 80, customer C2 demand 120 -> solvable false,
// errors codes == [CUSTOMER_DEMAND_EXCEEDS_CAPACITY], message contains "C2" and "100".

@Test void demandAboveTheFleetIsOnlyAWarning()
// two vehicles of 50, customers 40 + 40 + 40 -> solvable true,
// warnings codes == [FLEET_CAPACITY_EXCEEDED], message contains "120" and "100".

@Test void withoutVehiclesCapacityIsNotChecked()
// vehicles null, then List.of() -> no errors, no warnings.

@Test void largeDemandsDoNotOverflow()
// two vehicles of Integer.MAX_VALUE, customers 3 x Integer.MAX_VALUE ->
// warnings codes == [FLEET_CAPACITY_EXCEEDED], no errors.

@Test void parameterIssuesAreIncluded()
// solver with a declared INTEGER parameter max 10 sent as 50 -> errors codes == [PARAMETER_OUT_OF_RANGE].

@Test void engineAnalysisIsMergedAndKept()
// /custom/analyze answers {"analysis":{"is_viable":false},
//   "warnings":[{"code":"QUANTUM_NOT_VIABLE","message":"m"}]}
// validate(HGS request, true) -> warnings codes contain QUANTUM_NOT_VIABLE,
// solvable true, engine.get("analysis") is a map with is_viable false.

@Test void malformedEngineIssuesAreIgnored()
// analysis {"warnings":"nope","errors":[42,{"code":"X"}]} -> no merged issues
// (an entry needs both code and message), engine kept.

@Test void solverWithoutAnalysisIsNotCalled()
// validate(GREEDY request, true) -> engine null, no request reached the server.

@Test void engineAnalysisIsSkippedWhenNotRequested()
// validate(HGS request, false) -> engine null, /custom/analyze not called.

@Test void failingEngineIsAWarning()
// /custom/analyze answers 500 -> warnings codes == [ENGINE_ANALYSIS_UNAVAILABLE], solvable true;
// same after server.stop(0) (unreachable).
```

- [ ] **Step 2: Run them to verify they fail**

Run: `mvn -q test -Dtest=SolverValidatorTest`
Expected: compilation failure (`SolverValidator`, `ValidationReport` missing).

- [ ] **Step 3: Implement `ValidationReport` and `SolverValidator.validate`**

Order of issues: parameters, then capacity, then engine. Capacity checks only when `vehicles` is non-null and non-empty; totals as `long`. Engine analysis only when `includeEngineAnalysis` and `analyzePathFor(type).isPresent()`; catch `EngineUnavailableException` and `WebClientResponseException` into the warning. Merge top-level `errors`/`warnings` lists whose entries are maps with string `code` and `message`.

- [ ] **Step 4: Run the tests**

Run: `mvn -q test`
Expected: BUILD SUCCESS.

- [ ] **Step 5: Commit**

```bash
git add Solver-FMS/fms-gateway/src
git commit -m "feat(solver-fms): validate whether a solver can solve a problem"
```

---

### Task 3: `/validate` endpoint, 422 on `/solve`, docs

**Files:**
- Create: `Solver-FMS/fms-gateway/src/main/java/com/delivera/fms/routing/config/SolverValidationException.java`
- Modify: `Solver-FMS/fms-gateway/src/main/java/com/delivera/fms/routing/controller/RoutingController.java`
- Modify: `Solver-FMS/fms-gateway/src/main/java/com/delivera/fms/routing/config/GlobalExceptionHandler.java`
- Modify: `Solver-FMS/docs/solver-metadata.md` (new section on the operation and the codes table from the spec; note invalid parameters now answer 422)
- Test: `Solver-FMS/fms-gateway/src/test/java/com/delivera/fms/routing/controller/RoutingControllerValidationTest.java`

**Interfaces:**
- Consumes: `SolverValidator.validate(RoutingRequest, boolean)`, `ValidationReport`.
- Produces:
  - `SolverValidationException extends RuntimeException` holding `ValidationReport report()`; message joins the error messages.
  - `GlobalExceptionHandler.handleSolverValidation(SolverValidationException)` -> `ResponseEntity<ValidationReport>` with 422.
  - `RoutingController(EngineDispatcher, SolverValidator)`; `POST /validate` -> `ResponseEntity<ValidationReport>`; `/solve` calls `validate(request, false)` after `validateConsistency` and throws `SolverValidationException` when `!solvable`, logging warnings.

- [ ] **Step 1: Write the failing tests**

`@WebMvcTest(RoutingController.class)` with `@MockBean SolverValidator` and `@MockBean EngineDispatcher`, a consistent two-node request JSON:

```java
@Test void validateAnswers200WithTheReport()
// validator returns report with one error -> 200, $.solvable false,
// $.errors[0].code "PARAMETER_OUT_OF_RANGE"; verify validate(any, true).

@Test void validateRejectsAnInconsistentMatrix()
// 3x3 matrix for 2 nodes -> 400; validator never called.

@Test void validateOfADisabledSolverIs404()
// validator throws SolverNotFoundException -> 404.

@Test void solveWithErrorsIs422AndDoesNotDispatch()
// validator returns a report with an error -> 422, $.errors[0].code present;
// verify(dispatcher, never()).dispatch(any()); verify validate(any, false).

@Test void solveWithOnlyWarningsDispatches()
// report with a warning only -> 200, dispatch called once.
```

- [ ] **Step 2: Run them to verify they fail**

Run: `mvn -q test -Dtest=RoutingControllerValidationTest`
Expected: FAIL (no `/validate` mapping, `/solve` does not consult the validator).

- [ ] **Step 3: Implement the exception, handler and controller changes**

Add `@Operation`/`@ApiResponse` for `/validate` (200, 400, 404) and a 422 `@ApiResponse` on `/solve` with schema `ValidationReport`.

- [ ] **Step 4: Update `Solver-FMS/docs/solver-metadata.md`**

- [ ] **Step 5: Run the whole suite, including the context test**

Run: `mvn -q test`
Expected: BUILD SUCCESS (`GatewayContextTest` proves Spring can build `SolverValidator`).

- [ ] **Step 6: Commit**

```bash
git add Solver-FMS/fms-gateway/src Solver-FMS/docs/solver-metadata.md
git commit -m "feat(solver-fms): add /validate and reject unsolvable problems on /solve"
```

---

### Task 4: Quantum engine reports `QUANTUM_NOT_VIABLE`

**Files:**
- Create: `Solver-FMS/engines/quantum-solver-ms/api/validation.py`
- Modify: `Solver-FMS/engines/quantum-solver-ms/api/main.py` (`analyze_quantum_route_v2` only)
- Modify: `Solver-FMS/docs/engines/quantum-engine.md` (the warning and that it means classical fallback)
- Test: `Solver-FMS/engines/quantum-solver-ms/tests/test_validation.py`

**Interfaces:**
- Produces: `quantum_viability_warnings(viability: dict) -> list[dict]` returning `[{"code": "QUANTUM_NOT_VIABLE", "message": ...}]` when `viability.get("is_viable") is False`, else `[]`. The v2 analyze response gains a top-level `"warnings"` key with that list; the other keys stay.

- [ ] **Step 1: Write the failing tests**

```python
def test_non_viable_analysis_warns_about_the_classical_fallback():
    warnings = quantum_viability_warnings({"is_viable": False, "features": {}})
    assert [w["code"] for w in warnings] == ["QUANTUM_NOT_VIABLE"]
    assert "fallback" in warnings[0]["message"].lower()

def test_viable_or_unknown_analysis_has_no_warnings():
    assert quantum_viability_warnings({"is_viable": True}) == []
    assert quantum_viability_warnings({}) == []
```

`api/validation.py` imports nothing from the solvers, so the test runs without Qiskit.

- [ ] **Step 2: Run them to verify they fail**

Run: `python -m pytest tests/test_validation.py -q` in `Solver-FMS/engines/quantum-solver-ms`
Expected: FAIL (`ModuleNotFoundError: api.validation`).

- [ ] **Step 3: Implement `quantum_viability_warnings` and add `"warnings"` to the v2 analyze response**

- [ ] **Step 4: Run the tests**

Run: `python -m pytest tests/test_validation.py -q`; then, if the engine's dependencies are available (venv or Docker image), `python -m pytest tests/test_api.py -q`.
Expected: PASS. If the dependencies are not available, say so in the report.

- [ ] **Step 5: Update `Solver-FMS/docs/engines/quantum-engine.md`**

- [ ] **Step 6: Commit**

```bash
git add Solver-FMS/engines/quantum-solver-ms/api Solver-FMS/engines/quantum-solver-ms/tests/test_validation.py Solver-FMS/docs/engines/quantum-engine.md
git commit -m "feat(quantum-engine): warn when the analysis falls back to classical"
```
