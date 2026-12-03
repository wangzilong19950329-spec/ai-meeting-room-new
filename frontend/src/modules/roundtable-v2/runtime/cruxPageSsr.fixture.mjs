import { readFileSync } from 'node:fs'
import { parse, compileScript } from '@vue/compiler-sfc'
import { createSSRApp, defineComponent, h, nextTick } from 'vue'
import { renderToString } from '@vue/server-renderer'
import ElementPlus, { ElButton as RealButton, ID_INJECTION_KEY } from 'element-plus'

export * from 'element-plus'
export { default } from 'element-plus'

let buttons = []
const text = value => Array.isArray(value) ? value.map(text).join('')
  : typeof value === 'string' ? value : text(value?.children || '')
const remember = (props, label) => buttons.push({ label: props?.['aria-label'] || label,
  text: label, click: props?.onClick, disabled: props?.disabled, expanded: props?.['aria-expanded'] })

// Retain real Element Plus output and the handlers discarded by server rendering.
export const ElButton = defineComponent({ inheritAttrs: false, setup(_, { attrs, slots }) {
  return () => { remember(attrs, text(slots.default?.())); return h(RealButton, attrs, slots) }
} })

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

function nativeButtons(node) {
  if (Array.isArray(node)) return node.forEach(nativeButtons)
  if (!node || typeof node !== 'object') return
  if (node.type === 'button') remember(node.props, text(node.children))
  if (Array.isArray(node.children)) node.children.forEach(nativeButtons)
}

export async function renderCruxPage(props, fallback) {
  const url = new URL('../../../components/RoundtableV2CruxPage.vue', import.meta.url)
  // The component deliberately does not exist in the tests phase.
  const { default: Component } = await import(componentUrl(url))
  let render
  const Root = { ...Component, setup(p, context) {
    render = Component.setup(p, context)
    return (...args) => { const tree = render(...args); nativeButtons(tree); return tree }
  } }
  async function snapshot(root, rootProps) {
    buttons = []
    const app = createSSRApp({ render: () => h(root, rootProps, fallback ? { default: fallback } : undefined) })
    app.provide(ID_INJECTION_KEY, { prefix: 503, current: 0 })
    app.use(ElementPlus)
    app.component('ElButton', ElButton)
    app.component('RouterLink', { props: ['to'], setup(p, { slots }) { return () => h('a', { href: p.to }, slots.default?.()) } })
    const context = {}
    const html = await renderToString(app, context)
    return html + Object.values(context.teleports || {}).join('')
  }
  return {
    html: await snapshot(Root, props),
    buttons: () => buttons,
    async click(label, index = 0) {
      const button = buttons.filter(b => b.label.trim() === label || b.text.trim() === label)[index]
      if (!button) throw new Error(`Missing rendered button: ${label}`)
      if (button.disabled || !button.click) throw new Error(`Rendered button is not actionable: ${label}`)
      for (const handler of [].concat(button.click)) await handler()
      await nextTick()
      return snapshot({ render(...args) { const tree = render(...args); nativeButtons(tree); return tree } })
    }
  }
}

export async function legacyReportComponent() {
  return (await import(componentUrl(new URL('../../../components/RoundtableV2Report.vue', import.meta.url)))).default
}

export const visibleText = html => html.replace(/<style\b[^>]*>[\s\S]*?<\/style>/g, '').replace(/<[^>]*>/g, '')
  .replaceAll('&quot;', '"').replaceAll('&#39;', "'").replaceAll('&lt;', '<').replaceAll('&gt;', '>').replaceAll('&amp;', '&')
