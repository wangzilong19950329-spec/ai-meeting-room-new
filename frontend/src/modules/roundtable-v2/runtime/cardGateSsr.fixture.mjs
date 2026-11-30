import { readFileSync } from 'node:fs'
import { parse, compileScript } from '@vue/compiler-sfc'
import { createSSRApp, defineComponent, h, nextTick } from 'vue'
import { renderToString } from '@vue/server-renderer'
import ElementPlus, { ElButton as RealButton, ID_INJECTION_KEY } from 'element-plus'

export * from 'element-plus'
export { default } from 'element-plus'

let buttons = []
const slotText = value => Array.isArray(value) ? value.map(slotText).join('')
  : typeof value === 'string' ? value : slotText(value?.children || '')

// Keep real Element Plus markup and retain the handlers that SSR normally discards.
export const ElButton = defineComponent({
  inheritAttrs: false,
  setup(_, { attrs, slots }) {
    return () => {
      buttons.push({ text: slotText(slots.default?.()), click: attrs.onClick, disabled: attrs.disabled })
      return h(RealButton, attrs, slots)
    }
  }
})

const modules = new Map()
function componentUrl(url) {
  if (modules.has(url.href)) return modules.get(url.href)
  const { descriptor, errors } = parse(readFileSync(url, 'utf8'), { filename: url.pathname })
  if (errors.length) throw errors[0]
  const compiled = compileScript(descriptor, { id: url.pathname, inlineTemplate: true }).content
    .replace(/from (['"])([^'"]+)\1/g, (_, quote, specifier) => {
      let resolved
      if (specifier === 'element-plus') resolved = import.meta.url
      else if (specifier.startsWith('@/')) resolved = new URL(`../../../${specifier.slice(2)}`, import.meta.url).href
      else if (specifier.startsWith('.')) resolved = new URL(specifier, url).href
      else resolved = import.meta.resolve(specifier)
      if (resolved.endsWith('.vue')) resolved = componentUrl(new URL(resolved))
      return `from ${JSON.stringify(resolved)}`
    })
  const result = `data:text/javascript;base64,${Buffer.from(compiled).toString('base64')}`
  modules.set(url.href, result)
  return result
}

export async function renderLive(props) {
  const url = new URL('../../../components/RoundtableV2Live.vue', import.meta.url)
  const { default: Component } = await import(componentUrl(url))
  let render
  const Root = { ...Component, setup(p, context) {
    render = Component.setup(p, context)
    return render
  } }
  async function snapshot(root, rootProps) {
    buttons = []
    const app = createSSRApp(root, rootProps)
    app.provide(ID_INJECTION_KEY, { prefix: 501, current: 0 })
    app.use(ElementPlus)
    app.component('ElButton', ElButton)
    app.component('RouterLink', { props: ['to'], setup(p, { slots }) {
      return () => h('a', { href: p.to }, slots.default?.())
    } })
    const context = {}
    const html = await renderToString(app, context)
    return html + Object.values(context.teleports || {}).join('')
  }
  const html = await snapshot(Root, props)
  return {
    html,
    buttons: () => buttons,
    async click(label) {
      const button = buttons.find(item => item.text.trim() === label)
      if (!button) throw new Error(`Missing rendered button: ${label}`)
      if (button.disabled) throw new Error(`Disabled rendered button: ${label}`)
      if (!button.click) throw new Error(`Rendered button has no handler: ${label}`)
      for (const handler of [].concat(button.click)) await handler()
      await nextTick()
      // Reuse the original setup closure so the real edit action's state survives the second SSR render.
      return snapshot({ render })
    }
  }
}
