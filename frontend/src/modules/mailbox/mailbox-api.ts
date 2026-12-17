import { api, apiResponse } from '../../shared/api/client'

export type MailProvider = 'alibaba' | 'gmail' | 'qq' | 'icloud'
type FolderSource = 'inbox' | 'spam' | 'other'

export interface MailboxAccount {
  id: string
  provider: MailProvider
  email: string
  aliases: string[]
  enabled: boolean
  lastCheckedAt: string | null
  connectionError: string | null
  watchSpam: boolean
  spamReady: boolean
  spamError: string | null
  syncAllFolders: boolean
  folderDiscoveryError: string | null
  backfillState: 'running' | 'complete' | 'failed' | null
  backfillError: string | null
  backfillLatest?: boolean
}

export interface MailSummary {
  id: string
  receivedAt: string
  sender: string
  subject: string
  recipient: string
  recipients: string[]
  code: string | null
  sourceFolder: FolderSource
  remoteFolder: string
  hiddenRecipient?: string | null
}

export interface MailDetail {
  message: MailSummary
  body: string
  bodyHtml?: string | null
  raw: string | null
  detailStatus: 'available' | 'too-large' | 'decode-failed'
  verificationLinks: string[]
}

export interface MailboxStatus {
  listening: boolean
  focusedAccountId: string | null
  selectedOnly: boolean
  selectedAccountIds: string[]
  credentialStorageReady: boolean
  hideMyEmailAvailable: boolean
  accounts: MailboxAccount[]
  latestCode: MailSummary | null
  latestUnfilteredCode: MailSummary | null
  latestMessage: MailSummary | null
  latestArrival: MailSummary | null
  folders: { path: string; source: FolderSource; error: string | null }[]
  newArrivals: { accountId: string; messageId: string }[]
}

export interface MailHistory {
  items: MailSummary[]
  total: number
  page: number
  pageSize: number
}

export interface HiddenMailAddress {
  poolAccountId: string
  address: string
  mailboxId: string
  createdAt: string
  poolState: 'review' | 'available' | 'claimed' | 'consumed' | 'unavailable'
  claimedAt: string | null
  claimNote: string | null
  consumedAt: string | null
  consumptionSource: 'sheerid' | 'manual' | null
}

export type HiddenMailPoolFilter = 'all' | 'review' | 'available' | 'awaiting' | 'consumed'
export type HiddenMailExportRequest = { requestId: string; addresses?: string[]; poolAccountId?: string }

export type AppleAddressState = 'active' | 'inactive' | 'deleted' | 'unknown'
export type AppleAddressFilter = 'all' | AppleAddressState
export type AppleAddressAction = 'deactivate' | 'delete'

export interface AppleAddress {
  id: string
  address: string
  label: string
  note: string
  forwardTo: string
  createdAt: number | null
  state: AppleAddressState
  poolUsed: boolean
}

export interface AppleAddressPage {
  items: AppleAddress[]
  page: number
  total: number
  pageSize: number
}

export interface HiddenMailStatus {
  available: boolean
  mailboxId: string | null
  region: 'global' | 'china' | null
  needsAuth: boolean
  connectionId: string | null
  historicalAccountIds: string[]
  connections: { id: string; mailboxId: string; region: 'global' | 'china'; displayName: string; needsAuth: boolean }[]
  latestJob: {
    id: string
    label: string
    requestedCount: number
    completedCount: number
    state: 'queued' | 'waiting' | 'auth_required' | 'complete' | 'failed' | 'cancelled'
    error: string | null
    nextAttemptAt: string
  } | null
  addresses: HiddenMailAddress[]
  page: number
  total: number
  availableCount: number
}

export const providers = {
  alibaba: { label: '阿里邮箱', credential: '三方客户端安全密码' },
  gmail: { label: 'Gmail', credential: 'Google 应用专用密码' },
  qq: { label: 'QQ 邮箱', credential: 'QQ 邮箱授权码' },
  icloud: { label: 'iCloud 邮箱', credential: 'Apple App 专用密码' },
} satisfies Record<MailProvider, { label: string; credential: string }>

export function mailFolderLabel(source: FolderSource, path: string) {
  if (source === 'inbox') return '收件箱'
  if (source === 'spam') return '垃圾邮件'
  return path
}

const accountPath = (id: string) => `/mailbox/accounts/${encodeURIComponent(id)}`
const messagePath = (id: string) => `/mailbox/messages/${encodeURIComponent(id)}`
const appleAddressesPath = '/mailbox/hide-my-email/apple-addresses'
function connectionPath(path: string, connectionId?: string) {
  return connectionId ? `${path}?${new URLSearchParams({ connectionId })}` : path
}
function query(accountId: string, recipient: string) {
  const params = new URLSearchParams()
  if (accountId) params.set('accountId', accountId)
  if (recipient) params.set('recipient', recipient)
  return params
}

export const mailboxApi = {
  hiddenStatus: (page: number, signal: AbortSignal, filter: HiddenMailPoolFilter = 'all', q = '', connectionId?: string, poolAccountId?: string) =>
    api<HiddenMailStatus>(`/mailbox/hide-my-email?${new URLSearchParams({ page: String(page), filter, q,
      ...(poolAccountId ? { poolAccountId } : {}),
      ...(connectionId ? { connectionId } : {}),
    })}`, { signal }),
  claimHiddenAddress: (requestId: string, note: string, poolAccountId?: string) =>
    api<HiddenMailAddress>('/mailbox/hide-my-email/pool/claim', { method: 'POST', body: JSON.stringify({ requestId, note, poolAccountId }) }),
  removeHiddenAddresses: (addresses: string[], poolAccountId?: string) =>
    api<{ removed: number }>('/mailbox/hide-my-email/pool/remove', {
      method: 'POST', body: JSON.stringify({ addresses, poolAccountId }),
    }),
  admitHiddenAddresses: (addresses: string[]) =>
    api<{ added: number }>('/mailbox/hide-my-email/pool/admit', { method: 'POST', body: JSON.stringify({ addresses }) }),
  markHiddenAddressesUsed: (addresses: string[]) =>
    api<{ marked: number }>('/mailbox/hide-my-email/pool/mark-used', { method: 'POST', body: JSON.stringify({ addresses }) }),
  copyHiddenAvailable: (poolAccountId?: string) => apiResponse('/mailbox/hide-my-email/pool/export'
    + (poolAccountId ? '?poolAccountId=' + encodeURIComponent(poolAccountId) : '')),
  markCopiedHiddenAddressesUsed: (addresses: string[], poolAccountId?: string) =>
    api<{ marked: number }>('/mailbox/hide-my-email/pool/available/mark-used', { method: 'POST', body: JSON.stringify({ addresses, poolAccountId }) }),
  exportHiddenAvailable: (request: HiddenMailExportRequest) =>
    apiResponse('/mailbox/hide-my-email/pool/export-and-mark', { method: 'POST', body: JSON.stringify(request) }),
  connectHidden: (body: { mailboxId: string; region: 'global' | 'china'; cookie: string; displayName: string; connectionId?: string }) =>
    apiResponse('/mailbox/hide-my-email/connection', { method: 'PUT', body: JSON.stringify(body) }),
  generateHidden: (body: { label: string; count: number }, connectionId?: string) =>
    apiResponse(connectionPath('/mailbox/hide-my-email/jobs', connectionId), { method: 'POST', body: JSON.stringify(body) }),
  retryHidden: (connectionId?: string) => apiResponse(connectionPath('/mailbox/hide-my-email/jobs/retry', connectionId), { method: 'POST' }),
  cancelHiddenRetry: (id: string) => apiResponse(`/mailbox/hide-my-email/jobs/${encodeURIComponent(id)}/cancel-retry`, { method: 'POST' }),
  appleAddresses: (page: number, filter: AppleAddressFilter, poolUsedOnly: boolean, q: string, signal: AbortSignal, connectionId?: string) =>
    api<AppleAddressPage>(`${appleAddressesPath}?${new URLSearchParams({ page: String(page), filter, poolUsedOnly: String(poolUsedOnly), q,
      ...(connectionId ? { connectionId } : {}),
    })}`, { signal }),
  syncAppleAddresses: (connectionId?: string) => apiResponse(connectionPath(`${appleAddressesPath}/sync`, connectionId), { method: 'POST' }),
  changeAppleAddress: (id: string, action: AppleAddressAction, connectionId?: string, removeFromPool = false) => {
    const path = connectionPath(`${appleAddressesPath}/${encodeURIComponent(id)}/${action}`, connectionId)
    const cleanup = action === 'delete' && removeFromPool ? (connectionId ? '&' : '?') + 'removeFromPool=true' : ''
    return apiResponse(path + cleanup, { method: 'POST' })
  },
  status: (accountId: string, recipient: string, signal: AbortSignal) =>
    api<MailboxStatus>(`/mailbox?${query(accountId, recipient)}`, { signal }),
  history: (accountId: string, recipient: string, folder: string, page: number, signal: AbortSignal, pageSize?: number) => {
    const params = query(accountId, recipient)
    if (folder) params.set('folder', folder)
    params.set('page', String(page))
    if (pageSize) params.set('pageSize', String(pageSize))
    return api<MailHistory>(`/mailbox/messages?${params}`, { signal })
  },
  detail: (id: string, signal: AbortSignal, includeSource = true) =>
    api<MailDetail>(includeSource ? messagePath(id) : `${messagePath(id)}?includeSource=false`, { signal }),
  deleteMessages: (ids: string[]) => api<{ deleted: number }>('/mailbox/messages/batch-delete', { method: 'POST', body: JSON.stringify({ ids }) }),
  add: (body: { provider: MailProvider; email: string; aliases: string[]; credential: string; watchSpam: boolean; includeHistory: boolean; syncAllFolders: boolean }) =>
    api<MailboxAccount>('/mailbox/accounts', { method: 'POST', body: JSON.stringify(body) }),
  edit: (id: string, body: { aliases: string[]; credential?: string; watchSpam: boolean; syncAllFolders: boolean }) =>
    api<MailboxAccount>(accountPath(id), { method: 'PUT', body: JSON.stringify(body) }),
  test: (id: string) => api<MailboxAccount>(`${accountPath(id)}/test`, { method: 'POST' }),
  enable: (id: string, enabled: boolean) =>
    api<MailboxAccount>(accountPath(id), { method: 'PATCH', body: JSON.stringify({ enabled }) }),
  remove: (id: string, deleteHistory = false) =>
    apiResponse(`${accountPath(id)}?deleteHistory=${deleteHistory}`, { method: 'DELETE' }),
  removeAccounts: (ids: string[], deleteHistory = false) =>
    apiResponse('/mailbox/accounts/batch-remove', { method: 'POST', body: JSON.stringify({ ids, deleteHistory }) }),
  clearLocalMessages: (id: string) => apiResponse(`${accountPath(id)}/messages`, { method: 'DELETE' }),
  backfill: (id: string) => apiResponse(`${accountPath(id)}/backfill`, { method: 'POST' }),
  backfillLatest: (id: string) => apiResponse(`${accountPath(id)}/backfill/latest`, { method: 'POST' }),
  markArrivalSeen: (id: string, messageId: string) => apiResponse(`${accountPath(id)}/seen-arrival`, {
    method: 'PUT', body: JSON.stringify({ messageId }),
  }),
  monitor: (listening: boolean, resumeScope = false) =>
    apiResponse('/mailbox/monitor', { method: 'PUT', body: JSON.stringify({ listening, resumeScope }) }),
  accountMonitor: (id: string, listening: boolean) => apiResponse(`${accountPath(id)}/monitor`, {
    method: 'PUT', body: JSON.stringify({ listening }),
  }),
  refresh: (accountId?: string) => apiResponse(accountId ? `/mailbox/refresh?${query(accountId, '')}` : '/mailbox/refresh', { method: 'POST' }),
}

export function mailboxError(error: unknown) {
  return error instanceof Error ? error.message : '邮箱操作未能完成，请稍后重试。'
}

export function verificationHost(link: string): string | null {
  try {
    const url = new URL(link)
    if (url.protocol === 'https:' && url.hostname === 'services.sheerid.com' && !url.port &&
        !url.username && !url.password && url.pathname.startsWith('/verify/') && url.pathname.length > 8) {
      return url.hostname
    }
  } catch {
    return null
  }
  return null
}
