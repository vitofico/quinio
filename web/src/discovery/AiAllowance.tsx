import type { AiConfig } from './api'
import { interpolate, type Translate } from './translation'

/** Describe only limits the server exposes; never invent a remaining-job count. */
export function AiAllowance({config, t, showLimits = true}: {config: AiConfig; t: Translate; showLimits?: boolean}) {
  return <div className="hint">
    <p>{t('Checking saved results is free. Generating and regenerating can use your AI allowance; failed jobs may count too.')}</p>
    {showLimits && Number.isFinite(config.daily_budget) && config.daily_budget > 0 && <p>{interpolate(t,
      'Server daily generation limit: {count}.', {count: config.daily_budget})}</p>}
    {showLimits && Number.isFinite(config.regen_daily_limit) && config.regen_daily_limit >= 0 && <p>{interpolate(t,
      'Server daily regeneration limit: {count}.', {count: config.regen_daily_limit})}</p>}
    <p>{t('The server does not report your remaining allowance here. A quota refusal shows the reset time when available.')}</p>
    <p>{t('Stop waiting leaves the job running on the server. Check for a saved result before trying again.')}</p>
  </div>
}
