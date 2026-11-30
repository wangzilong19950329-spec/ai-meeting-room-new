import { readFileSync } from 'node:fs'
import { parse, compileScript } from '@vue/compiler-sfc'
import { createSSRApp, h } from 'vue'
import { renderToString } from '@vue/server-renderer'
import ElementPlus, { ID_INJECTION_KEY } from 'element-plus'

const modules = new Map()
function componentUrl(url) {
  if (modules.has(url.href)) return modules.get(url.href)
  const { descriptor, errors } = parse(readFileSync(url, 'utf8'), { filename: url.pathname })
  if (errors.length) throw errors[0]
  const compiled = compileScript(descriptor, { id: url.pathname, inlineTemplate: true }).content
    .replace(/from (['"])([^'"]+)\1/g, (_, quote, specifier) => {
      let resolved
      if (specifier.startsWith('@/')) resolved = new URL(`../../../${specifier.slice(2)}`, import.meta.url).href
      else if (specifier.startsWith('.')) resolved = new URL(specifier, url).href
      else resolved = import.meta.resolve(specifier)
      if (resolved.endsWith('.vue')) resolved = componentUrl(new URL(resolved))
      return `from ${JSON.stringify(resolved)}`
    })
  const result = `data:text/javascript;base64,${Buffer.from(compiled).toString('base64')}`
  modules.set(url.href, result)
  return result
}

// Render the actual SFC and Element Plus components without a browser or server.
export async function renderAuditComponent(name, props) {
  const url = new URL(`../../../components/${name}.vue`, import.meta.url)
  const { default: Component } = await import(componentUrl(url))
  const app = createSSRApp(Component, props)
  app.use(ElementPlus)
  app.provide(ID_INJECTION_KEY, { prefix: 601, current: 0 })
  app.component('RouterLink', { props: ['to'], setup(p, { slots }) {
    return () => h('a', { href: p.to }, slots.default?.())
  } })
  const context = {}
  const html = await renderToString(app, context)
  return html + Object.values(context.teleports || {}).join('')
}
