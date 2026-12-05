import { api, apiResponse } from '../../shared/api/client'

export type MailProvider = 'alibaba' | 'gmail' | 'qq'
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

export const providers = {
  alibaba: { label: '阿里邮箱', credential: '三方客户端安全密码' },
  gmail: { label: 'Gmail', credential: 'Google 应用专用密码' },
  qq: { label: 'QQ 邮箱', credential: 'QQ 邮箱授权码' },
} satisfies Record<MailProvider, { label: string; credential: string }>

export function mailFolderLabel(source: FolderSource, path: string) {
  if (source === 'inbox') return '收件箱'
  if (source === 'spam') return '垃圾邮件'
  return path
}

const accountPath = (id: string) => `/mailbox/accounts/${encodeURIComponent(id)}`
const messagePath = (id: string) => `/mailbox/messages/${encodeURIComponent(id)}`
function query(accountId: string, recipient: string) {
  const params = new URLSearchParams()
  if (accountId) params.set('accountId', accountId)
  if (recipient) params.set('recipient', recipient)
  return params
}

export const mailboxApi = {
  status: (accountId: string, recipient: string, signal: AbortSignal) =>
    api<MailboxStatus>(`/mailbox?${query(accountId, recipient)}`, { signal }),
  history: (accountId: string, recipient: string, folder: string, page: number, signal: AbortSignal) => {
    const params = query(accountId, recipient)
    if (folder) params.set('folder', folder)
    params.set('page', String(page))
    return api<MailHistory>(`/mailbox/messages?${params}`, { signal })
  },
  detail: (id: string, signal: AbortSignal) => api<MailDetail>(messagePath(id), { signal }),
  add: (body: { provider: MailProvider; email: string; aliases: string[]; credential: string; watchSpam: boolean; includeHistory: boolean; syncAllFolders: boolean }) =>
    api<MailboxAccount>('/mailbox/accounts', { method: 'POST', body: JSON.stringify(body) }),
  edit: (id: string, body: { aliases: string[]; credential?: string; watchSpam: boolean; syncAllFolders: boolean }) =>
    api<MailboxAccount>(accountPath(id), { method: 'PUT', body: JSON.stringify(body) }),
  test: (id: string) => api<MailboxAccount>(`${accountPath(id)}/test`, { method: 'POST' }),
  enable: (id: string, enabled: boolean) =>
    api<MailboxAccount>(accountPath(id), { method: 'PATCH', body: JSON.stringify({ enabled }) }),
  remove: (id: string) => apiResponse(accountPath(id), { method: 'DELETE' }),
  backfill: (id: string) => apiResponse(`${accountPath(id)}/backfill`, { method: 'POST' }),
  markArrivalSeen: (id: string, messageId: string) => apiResponse(`${accountPath(id)}/seen-arrival`, {
    method: 'PUT', body: JSON.stringify({ messageId }),
  }),
  monitor: (listening: boolean, resumeScope = false) =>
    apiResponse('/mailbox/monitor', { method: 'PUT', body: JSON.stringify({ listening, resumeScope }) }),
  accountMonitor: (id: string, listening: boolean) => apiResponse(`${accountPath(id)}/monitor`, {
    method: 'PUT', body: JSON.stringify({ listening }),
  }),
  refresh: () => apiResponse('/mailbox/refresh', { method: 'POST' }),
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
