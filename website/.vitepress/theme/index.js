import DefaultTheme from 'vitepress/theme'
import Layout from './Layout.vue'
import ContractResult from './ContractResult.vue'
import DiffLabel from './DiffLabel.vue'
import './style.css'

export default {
  extends: DefaultTheme,
  Layout,
  enhanceApp({ app }) {
    app.component('ContractResult', ContractResult)
    app.component('DiffLabel', DiffLabel)
  }
}
