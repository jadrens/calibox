import { Component, type ErrorInfo, type ReactNode } from 'react';
import { getDefaultStore } from 'jotai';
import { Button, Empty, Page } from '~/components/ui';
import { resolveLanguage, translator } from '~/i18n';
import { appSettingsAtom } from '~/store/app';

interface State {
  error: Error | null;
}

export class ErrorBoundary extends Component<{ children: ReactNode }, State> {
  state: State = { error: null };

  static getDerivedStateFromError(error: Error): State {
    return { error };
  }

  componentDidCatch(error: Error, info: ErrorInfo) {
    console.error('UI render error:', error, info.componentStack);
  }

  render() {
    if (!this.state.error) return this.props.children;
    const lang = resolveLanguage(getDefaultStore().get(appSettingsAtom).language);
    const t = translator(lang);
    return (
      <Page title={t('Something went wrong')} fill>
        <Empty title={t('Display error')} hint={this.state.error.message || t('Unexpected error')}>
          <Button kind="primary" onClick={() => this.setState({ error: null })}>
            {t('Retry')}
          </Button>
        </Empty>
      </Page>
    );
  }
}
