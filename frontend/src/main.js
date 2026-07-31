import { createApp } from 'vue';
import App from './App.vue';
import { router } from './router';
import { clearAuth } from './lib/auth';
import './styles/tokens.css';
import './styles/base.css';

const app = createApp(App);
app.use(router);
app.mount('#app');

window.addEventListener('fl:unauthorized', () => {
    clearAuth();
    if (router.currentRoute.value.name !== 'login') {
        router.replace({ name: 'login' });
    }
});