import { describe, it, expect, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import PrimeVue from 'primevue/config'
import { InputNumber, Select, ToggleSwitch } from 'primevue'

vi.mock('vue-i18n', () => ({
  useI18n: () => ({ t: (key) => key, locale: { value: 'es' } }),
}))

import ParamsRender from '@/components/paramsRenderer/ParamsRender.vue'

// El Select de PrimeVue lo consulta al montarse y jsdom no lo trae.
window.matchMedia ??= () => ({ matches: false, addEventListener: () => {}, removeEventListener: () => {} })

function render(param) {
  return mount(ParamsRender, { props: { params: [{ enabled: true, ...param }] }, global: { plugins: [PrimeVue] } })
}

describe('ParamsRender', () => {
  it('un parámetro sin valor por defecto aparece como automático y vacío', () => {
    const wrapper = render({ name: 'seed', type: 'INTEGER', minimum: 0, maximum: 1000, default: null, value: null })

    expect(wrapper.text()).toContain('common.defaultValue: common.automatic')
    expect(wrapper.find('input').element.value).toBe('')
  })

  it('un valor por defecto 0 se muestra como 0', () => {
    const wrapper = render({ name: 'maxLevels', type: 'INTEGER', minimum: 0, maximum: 1000, default: 0, value: 0 })

    expect(wrapper.text()).toContain('common.defaultValue: 0')
    expect(wrapper.find('input').element.value).toBe('0')
  })

  it('muestra la descripción del parámetro', () => {
    const wrapper = render({ name: 'seed', type: 'INTEGER', description: 'Random generator seed', default: null, value: null })

    expect(wrapper.find('.param-description').text()).toBe('Random generator seed')
  })

  it('sin descripción no deja un hueco', () => {
    const wrapper = render({ name: 'seed', type: 'INTEGER', default: null, value: null })

    expect(wrapper.find('.param-description').exists()).toBe(false)
  })

  it.each([
    ['una lista', { name: 'vehicleStrategy', type: 'ENUM', enum: ['load', 'hybrid'], default: 'hybrid', value: 'hybrid' }, Select, 'load'],
    ['un interruptor', { name: 'includeMtz', type: 'BOOLEAN', default: false, value: false }, ToggleSwitch, true],
    ['un número sin valor por defecto', { name: 'seed', type: 'INTEGER', default: null, value: null }, InputNumber, 7],
  ])('el botón devuelve %s a su valor por defecto', async (_case, param, field, changed) => {
    const wrapper = render(param)

    await wrapper.findComponent(field).vm.$emit('update:modelValue', changed)
    expect(wrapper.emitted('change').at(-1)).toEqual([{ [param.name]: changed }])

    await wrapper.find('button[aria-label^="common.restoreDefault"]').trigger('click')

    expect(wrapper.emitted('change').at(-1)).toEqual([{ [param.name]: param.default }])
    expect(wrapper.findComponent(field).props('modelValue')).toBe(param.default)
  })

  it('un interruptor muestra su valor por defecto con palabras', () => {
    const wrapper = render({ name: 'includeMtz', type: 'BOOLEAN', default: false, value: true })

    expect(wrapper.text()).toContain('common.defaultValue: common.deactive')
  })

  it('un interruptor sin valor por defecto aparece como automático', () => {
    const wrapper = render({ name: 'flag', type: 'BOOLEAN', default: null, value: null })

    expect(wrapper.text()).toContain('common.defaultValue: common.automatic')
  })

  it('una lista vacía se muestra como automática', () => {
    const wrapper = render({ name: 'vehicleStrategy', type: 'ENUM', enum: ['load'], default: null, value: null })

    expect(wrapper.findComponent(Select).props('placeholder')).toBe('common.automatic')
  })
})
