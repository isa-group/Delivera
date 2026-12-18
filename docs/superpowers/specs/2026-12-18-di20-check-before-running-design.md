# DI-20: check before running, in the routes view

Follow-up to [2026-12-04-di20-solver-validation-design.md](2026-12-04-di20-solver-validation-design.md).
Branch: `feature/DI-20-solver-validation` (local).

## Intent

The gateway already answers "can this solver solve this problem with these parameters?"
(`POST /api/v1/fms/routing/validate`), and `/solve` rejects with the reasons. The user only
sees them after pressing Execute, and never sees the warnings (fleet too small, quantum
problem that will run on the classical fallback). The routes view should let them check every
slot and solver they marked before running, with the same parameters, and show it in one place.

Pedro chose on 18/12/2026 to absorb the per-group quantum viability panel into this check: one
panel instead of two.

## Approaches

- **Per slot x marked solver, in the solver phase (chosen).** It checks what will actually run:
  the slot's customers and depots and the parameters set for each solver. The quantum
  indicators (G, Tc, S) come from the engine analysis that the report already carries.
- Per group, in the mode phase, for every solver. Checks groups that are not what runs (a slot can
  join several groups) and without knowing which solvers will be used. Discarded.
- Keep both panels. Discarded by Pedro: they overlap.

## Design

Data-service:
- `POST /fms/routing/validate/cluster?solverType=X` and
  `POST /fms/routing/validate/benchmarks/{name}/cluster?solverType=X`, same bodies as the solve
  endpoints, answer 200 with the gateway's report (`SolverValidationReport`, now with `engine`).
- Path: controller -> `FmsOrchestrator.validate` (enrich context, matrix) ->
  `FmsSolverService.validate` -> `SolverClient.validate` -> gateway `/validate`.
- The `/analyze` endpoints stay: nothing else changes in the API.

Frontend:
- A "Check" button next to Execute in the solver phase. It validates every slot x marked solver
  in parallel.
- The "Quantum viability" panel becomes the "Check" panel: one row per slot, one column per
  solver marked in some slot. Each cell shows ok / warning / error / failed; quantum cells add
  G, Tc, S with the failing one in red. Below, the messages of every error and warning. Clicking a
  row zooms to the slot.
- The map colours each slot's groups by its worst verdict.
- The "View quantum viability" button in the mode phase goes away, with
  `useRoutesQuantumViability` (replaced by `useRoutesValidation`).
- Results are cleared when the groups or the parameters change: a check is only valid for what
  was checked.
- Execute does not skip red combinations: `/solve` rejects them anyway and the reasons appear in
  the errors panel (my call, keeps execution untouched).

## Left to the builder

Names, styles, wording, how results are keyed.
