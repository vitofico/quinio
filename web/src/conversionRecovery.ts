/** Version 1 of contracts/conversion-recovery.v1.json. Scheduling stays native. */
export function recoveryAction(state: string, imported: boolean): string {
  switch (state) {
    case 'created': return 'upload'
    case 'queued': case 'running': return 'poll'
    case 'ready': case 'review': return imported ? 'acknowledge' : 'import'
    case 'failed': return 'acknowledge_failure'
    case 'cancelled': return 'cancelled'
    case 'acknowledged': case 'expired': return imported ? 'done' : 'gone'
    default: return 'poll'
  }
}
