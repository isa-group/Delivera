import { describe, it, expect, vi } from 'vitest'
import { readFileSync } from 'node:fs'
// La URL de jsdom no entiende rutas de fichero: se usa la de Node.
import { fileURLToPath, URL as NodeURL } from 'node:url'
import { nextTick } from 'vue'
import { mount } from '@vue/test-utils'
import { parse } from 'yaml'

vi.mock('vue-i18n', () => ({
  useI18n: () => ({ t: (key) => key, te: () => false, locale: { value: 'es' } }),
}))
const { postMock, executeLoadMock } = vi.hoisted(() => ({
  postMock: vi.fn(),
  executeLoadMock: vi.fn(() => Promise.resolve()),
}))
vi.mock('@/composables/useLoad', () => ({
  useLoad: () => ({ post: postMock, executeLoad: executeLoadMock }),
}))
vi.mock('@/composables/useServices', () => ({
  useServices: () => ({}),
}))
// El mapa arrastra Leaflet; aquí solo interesa la lista de solvers.
vi.mock('@/composables/useDeliveraMap', () => ({
  addlayer: vi.fn(),
  initSolverLayer: vi.fn(),
}))

import { useRoutesSolver } from '@/composables/useRoutesSolver'

const QUANTUM_SOLVERS = ['QISKIT', 'DWAVE']

function setup({ comparison = true } = {}) {
  const phases = {
    disabledNextPhases: vi.fn(),
    goToPhase: vi.fn(),
    allowNextPhase: vi.fn(),
    getCurrentPhaseName: () => 'selectSolvers',
  }
  const modes = { isComparisonMode: () => comparison, isCustomMode: () => !comparison }
  const groups = { groupsRows: { value: [] }, getSlotInstance: vi.fn(), countSlots: () => 0 }
  return { phases, ...useRoutesSolver(phases, modes, groups) }
}

function loadLocale(name) {
  const path = fileURLToPath(new NodeURL(`../locales/${name}.yml`, import.meta.url))
  return parse(readFileSync(path, 'utf-8')).routes
}

describe('useRoutesSolver — solvers cuánticos', () => {
  // allSolvers es el catálogo completo; solvers, solo los que el usuario tiene contratados.
  it('ofrece QISKIT, DWAVE y HGS junto a los clásicos', () => {
    const { allSolvers, getSolverNames } = setup()

    expect(allSolvers.map((solver) => solver.type)).toEqual(['GREEDY', 'GENETIC', 'ANNEALING', 'QISKIT', 'DWAVE', 'HGS'])
    expect(getSolverNames()).toEqual(expect.arrayContaining(QUANTUM_SOLVERS))
  })

  it('cada solver cuántico tiene id único, icono y textos propios', () => {
    const { allSolvers } = setup()
    const ids = allSolvers.map((solver) => solver.id)

    expect(new Set(ids).size).toBe(ids.length)
    for (const type of QUANTUM_SOLVERS) {
      const solver = allSolvers.find((item) => item.type === type)
      expect(solver.icon).toMatch(/^pi pi-/)
      expect(solver.name).toBe(`routes.solvers.${type}.name`)
      expect(solver.description).toBe(`routes.solvers.${type}.description`)
    }
  })

  it('en modo comparación se pueden marcar los dos a la vez', () => {
    const { allSolvers, selectSolver, selectedSolversId, phases } = setup({ comparison: true })
    const idOf = (type) => allSolvers.find((solver) => solver.type === type).id

    selectSolver(idOf('QISKIT'))
    selectSolver(idOf('DWAVE'))

    expect([...selectedSolversId.value]).toEqual([idOf('QISKIT'), idOf('DWAVE')])
    expect(phases.allowNextPhase).toHaveBeenCalledTimes(2)
  })

  it.each(['es', 'en'])('todos los solvers tienen nombre, descripción y capa en %s', (language) => {
    const routes = loadLocale(language)
    const { getSolverNames } = setup()

    for (const type of getSolverNames()) {
      expect(routes.solvers[type]?.name, `${language}: routes.solvers.${type}.name`).toBeTruthy()
      expect(routes.solvers[type]?.description, `${language}: routes.solvers.${type}.description`).toBeTruthy()
      expect(routes.layers[type], `${language}: routes.layers.${type}`).toBeTruthy()
    }
  })
})

describe('useRoutesSolver — solver que rechaza el problema', () => {
  // post() guarda en routesErrors lo que devuelve la función de error.
  function errorFunctionFor(solverType) {
    postMock.mockClear()
    const utils = setup()
    utils.promiseExecuteSolver('slot-1', { customers: [], depots: [] }, solverType)
    const errorFunction = postMock.mock.calls[0][7]
    return { utils, errorFunction }
  }

  it('muestra los motivos del informe de validación del 422', () => {
    const { errorFunction } = errorFunctionFor('GENETIC')

    const errors = errorFunction({
      solverType: 'GENETIC',
      solvable: false,
      errors: [
        { code: 'PARAMETER_OUT_OF_RANGE', message: "Parameter 'populationSize' of solver GENETIC is 5 but minimum is 10" },
        { code: 'CUSTOMER_DEMAND_EXCEEDS_CAPACITY', message: 'Customer C2 demands 120 but the largest vehicle carries 100' },
      ],
      warnings: [],
    })

    expect(errors).toHaveLength(1)
    expect(errors[0].source).toBe('executingSolvers')
    expect(errors[0].error).toContain('minimum is 10')
    expect(errors[0].error).toContain('largest vehicle carries 100')
  })

  it('conserva los errores de otros solvers', () => {
    const { utils, errorFunction } = errorFunctionFor('GREEDY')
    utils.routesErrors.value = [{ source: 'executingSolvers', error: 'previo' }]

    const errors = errorFunction({ code: 'NOT_FOUND' })

    expect(errors.map((error) => error.error)).toEqual(['previo', expect.stringContaining('NOT_FOUND')])
  })
})

describe('useRoutesSolver — parámetros enviados al solver', () => {
  // El catálogo se pide en onMounted, así que hace falta un componente que lo monte.
  async function setupWithCatalog(catalog) {
    executeLoadMock.mockImplementation((_api, _url, target) => {
      target.value = catalog
      return Promise.resolve()
    })
    let utils
    mount({ setup() { utils = setup(); return () => null } })
    await nextTick()
    executeLoadMock.mockImplementation(() => Promise.resolve())
    return utils
  }

  const QISKIT = {
    solver: 'QISKIT',
    parameters: [
      { name: 'maxQubits', type: 'INTEGER', defaultValue: 24, min: 1, max: 24 },
      { name: 'quantumTimeoutSeconds', type: 'DECIMAL', min: 1, max: 300 },
      { name: 'includeMtz', type: 'BOOLEAN', defaultValue: false },
    ],
  }

  it('no envía los parámetros sin valor por defecto que nadie ha tocado', async () => {
    const { getSolverParamsValues } = await setupWithCatalog([QISKIT])

    expect(getSolverParamsValues('QISKIT')).toEqual({ maxQubits: 24, includeMtz: false })
  })

  it('los envía cuando el usuario les da un valor, y deja de hacerlo si lo borra', async () => {
    const { getSolverParamsValues, updateSolverValues } = await setupWithCatalog([QISKIT])

    updateSolverValues('QISKIT', { quantumTimeoutSeconds: 90 })
    expect(getSolverParamsValues('QISKIT').quantumTimeoutSeconds).toBe(90)

    updateSolverValues('QISKIT', { quantumTimeoutSeconds: null })
    expect(getSolverParamsValues('QISKIT')).not.toHaveProperty('quantumTimeoutSeconds')
  })

  it('un 0 elegido por el usuario sí se envía', async () => {
    const { getSolverParamsValues, updateSolverValues } = await setupWithCatalog([
      { solver: 'GENETIC', parameters: [{ name: 'seed', type: 'INTEGER', min: 0, max: 1000 }] },
    ])

    updateSolverValues('GENETIC', { seed: 0 })

    expect(getSolverParamsValues('GENETIC')).toEqual({ seed: 0 })
  })
})
