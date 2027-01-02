import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { AppShell } from './app/AppShell';
import { hideNativeMenu } from './app/contextMenu';
import { installRipple } from './app/ripple';
import { ensureLanguage, resolveLanguage } from './i18n';
import './styles/fonts';
import './styles/theme.css';

installRipple();
hideNativeMenu();

void ensureLanguage(resolveLanguage('system')).finally(() => {
  createRoot(document.getElementById('root')!).render(
    <StrictMode>
      <AppShell />
    </StrictMode>,
  );
});
