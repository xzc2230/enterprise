import { createApp } from 'vue'
import { createPinia } from 'pinia'
import ElementPlus from 'element-plus'
import 'element-plus/dist/index.css'
import * as ElementPlusIconsVue from '@element-plus/icons-vue'
import App from './App.vue'
import router from './router'
import { installAuthFailureHandler } from './router/guard'
import { setupDirectives } from './directives/permission'
import Pagination from './components/Pagination/index.vue'
import RightToolbar from './components/RightToolbar/index.vue'

const app = createApp(App)
const pinia = createPinia()
for (const [key, component] of Object.entries(ElementPlusIconsVue)) {
  app.component(key, component)
}
app.component('Pagination', Pagination)
app.component('RightToolbar', RightToolbar)
app.use(pinia)
installAuthFailureHandler(router, pinia)
setupDirectives(app)
app.use(ElementPlus)
app.use(router)
app.mount('#app')
