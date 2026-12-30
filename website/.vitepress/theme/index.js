import DefaultTheme from 'vitepress/theme'
import Layout from './Layout.vue'
import ContractResult from './ContractResult.vue'
import DiffLabel from './DiffLabel.vue'
import './style.css'

export default {
  extends: DefaultTheme,
  Layout,
  enhanceApp({ app }) {
    // Fail the static build instead of publishing a page with missing components.
    if (import.meta.env.SSR) app.config.throwUnhandledErrorInProduction = true
    app.component('ContractResult', ContractResult)
    app.component('DiffLabel', DiffLabel)
  }
}
