import { Component, type ReactNode } from 'react'

type Props = { children: ReactNode; t: (key: string) => string }

export class ErrorBoundary extends Component<Props, { failed: boolean; message: string }> {
  state = { failed: false, message: '' }
  static getDerivedStateFromError(error: unknown) {
    return { failed: true, message: error instanceof Error ? error.message : String(error) }
  }
  render() {
    const { t, children } = this.props
    if (!this.state.failed) return children
    return (
      <div className="notice" role="alert">
        <p>{t('This page could not be shown. Check your connection and reload.')}</p>
        {this.state.message && <p><small>{this.state.message}</small></p>}
        {/* A part of the app that failed to load is only asked for again after a reload. */}
        <button type="button" onClick={() => location.reload()}>{t('Reload')}</button>{' '}
        <a
          href="#/library"
          onClick={() => {
            // The app starts again on the address it finds: leave the broken page first.
            location.hash = '#/library'
            this.setState({ failed: false })
          }}
        >
          {t('Back to library')}
        </a>
      </div>
    )
  }
}
