# DI-20: "Can this solver solve it?" validation in the engine contract

Issue: isa-group/Delivera#96 ([DI-20] Operación de validación en el contrato de engines).
Branch: `feature/DI-20-solver-validation`, cut from `origin/feat/quantum-solver`
(PR #119, approved but not merged; `develop` does not have `/analyze` yet).

## Intent

When someone runs a problem with a given solver, the FMS should first check whether
that solver can solve it with those parameters, and refuse with clear reasons
instead of failing halfway or returning nonsense. The same check must be callable on
its own, without solving, so a future button in the routes view can ask it. This is
the "can you solve this?" operation agreed in the 16/10/2026 meeting, next to the
parameter manifest (DSI-17).

## Goals

- A validation operation in the fms-gateway that works for every solver and always
  answers with the same structure.
- `solve` runs it before dispatching and rejects the problem with the reasons when
  it has errors.
- Each engine can add its own checks through the existing `analyze-path`, without
  the gateway knowing its internals.

## Non-goals (for now)

- No changes to data-service or the frontend. The "check viability" button and the
  exposure through data-service come after David's `feature/update-routing-system`
  is merged; we bring it in and continue then.
- No qubit counting in the quantum engine's analysis (today only `quantum_viability.py`
  counts qubits). Possible follow-up.
- No per-engine size limits (`max-customers` and similar) until benchmarks give
  numbers for them.
- No warnings attached to the `solve` response.

## Anti-goals

- Breaking `/analyze` or the quantum viability panel that uses it.
- Blocking quantum runs that today work: when the quantum filter says "not viable",
  the quantum engine falls back to classical PyVRP and still returns routes.
- Duplicating the manifest checks in every engine.

## Approaches considered

- **A. Gateway checks, extensible by each engine (chosen).** The gateway runs the
  checks common to every solver and, if the engine declares `analyze-path`, merges
  the engine's own verdict. Keeps the logic where the manifest already lives and
  leaves `/analyze` untouched.
- **B. Each engine validates itself.** A `/validate` endpoint in every engine (Java
  through `routing-core`, Python apart) with the gateway forwarding. Each engine knows
  its limits best, but it touches five services and duplicates the manifest checks
  that live in the gateway.
- **C. Gateway checks only.** Quickest, but the quantum engine's filter would be
  left out of the verdict.

Pedro picked A on 04/12/2026.

## Design

### Endpoint

`POST /api/v1/fms/routing/validate`, same body as `/solve` (`RoutingRequest`).

- `200` with a `ValidationReport` whenever the request is well formed, whatever the
  verdict.
- `400` when the request itself is malformed (the existing `validateConsistency`
  and bean validation), as `/solve` does today.

```json
{
  "solverType": "GENETIC",
  "solvable": false,
  "errors":   [{ "code": "PARAMETER_OUT_OF_RANGE", "message": "Parameter 'populationSize' of solver GENETIC is 5 but minimum is 10" }],
  "warnings": [{ "code": "PARAMETER_UNKNOWN", "message": "Solver GENETIC does not declare parameter 'foo'; it will be ignored" }],
  "engine": null
}
```

`solvable` is `errors.isEmpty()`. `engine` holds the engine's analysis untouched
(today only QISKIT and DWAVE have one), or `null`.

### Checks

Gateway, for every solver:

| Code | Level | Rule |
|------|-------|------|
| `PARAMETER_UNKNOWN` | warning | A parameter the solver does not declare (today it is logged and ignored) |
| `PARAMETER_REQUIRED` | error | A required parameter without value or default |
| `PARAMETER_INVALID` | error | A value that does not convert to the declared type |
| `PARAMETER_OUT_OF_RANGE` | error | A numeric value outside `min`/`max` |
| `CUSTOMER_DEMAND_EXCEEDS_CAPACITY` | error | A customer demands more than the largest vehicle carries; no CVRP engine splits deliveries. Only when vehicles are sent |
| `FLEET_CAPACITY_EXCEEDED` | warning | Total demand above the sum of vehicle capacities. Warning, not error, because some engines (random, greedy) do several trips per vehicle |

Engine, only when it declares `analyze-path` (`/validate` only, see below):

- The gateway calls the engine's analysis and stores the answer in `engine`.
- Convention: if the analysis carries `errors` or `warnings` arrays of
  `{code, message}`, the gateway merges them into the report. Adding those arrays is
  backward compatible with today's consumers.
- The quantum engine's `/api/v2/quantum-routing/analyze` adds a
  `QUANTUM_NOT_VIABLE` warning when its filter fails ("it will run on the classical
  fallback"). It is never an error, per the anti-goal above.
- If the engine cannot be reached, times out or answers 5xx, the report gets an
  `ENGINE_ANALYSIS_UNAVAILABLE` warning; `/validate` still answers 200.
- Amended after the final review: a 4xx from the engine means it refused the problem
  and `/solve` would fail too, so it is an `ENGINE_REJECTED_REQUEST` error. The capacity
  checks are skipped when some depot has no vehicles, because the engines treat such a
  depot as unlimited.

### `solve`

- Runs the gateway checks before dispatching. With errors it answers **422** with the
  `ValidationReport` as body and does not call the engine. Warnings are only logged.
- It does not call the engine's analysis: the only engine with one (quantum) already
  runs its filter inside `solve`, and its verdict is only a warning.
- Invalid parameters move from 400 (today's `IllegalArgumentException`) to 422 with
  the report. Data-service will surface it through its generic error handling until
  it is adapted.

### Code shape

- `resolveParameters` in `SolverRegistry` is split so the checks collect issues
  instead of throwing; `solve` keeps receiving the completed parameter map.
- A new `SolverValidator` service in the gateway builds the report (gateway checks,
  plus engine analysis on demand through `EngineDispatcher`).
- New DTOs `ValidationReport` and `ValidationIssue`; a `SolverValidationException`
  carrying the report, mapped to 422 in `GlobalExceptionHandler`.
- OpenAPI annotations on the new endpoint and the new 422 on `/solve`.
- Docs: `Solver-FMS/docs/solver-metadata.md` (the operation and its codes) and
  `Solver-FMS/docs/engines/quantum-engine.md` (the new warning).

### Tests

- Unit tests for every check in `SolverValidator` and for the split parameter
  resolution.
- Controller tests: `/validate` 200 with and without errors, 400 for malformed
  requests, `/solve` 422 without calling the engine.
- Engine analysis merge with a mocked engine (warnings merged, unreachable engine).
- Python test for the quantum `QUANTUM_NOT_VIABLE` warning.

## Left to the builder

Class and package names, exact message wording, and how the issues are collected
inside `SolverRegistry`, as long as `solve` behaves as above.
