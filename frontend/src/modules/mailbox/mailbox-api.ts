import { api, apiResponse } from '../../shared/api/client'

export type MailProvider = 'alibaba' | 'gmail' | 'qq'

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
}

export interface MailSummary {
  id: string
  receivedAt: string
  sender: string
  subject: string
  recipient: string
  recipients: string[]
  code: string | null
  sourceFolder: 'inbox' | 'spam'
}

export interface MailDetail {
  message: MailSummary
  body: string
  raw: string | null
  detailStatus: 'available' | 'too-large' | 'decode-failed'
  verificationLinks: string[]
}

export interface MailboxStatus {
  listening: boolean
  credentialStorageReady: boolean
  accounts: MailboxAccount[]
  latestCode: MailSummary | null
  latestUnfilteredCode: MailSummary | null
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

export const mailFolderLabels = { inbox: '收件箱', spam: '垃圾邮件' } satisfies Record<MailSummary['sourceFolder'], string>

const accountPath = (id: string) => `/mailbox/accounts/${encodeURIComponent(id)}`
const messagePath = (id: string) => `/mailbox/messages/${encodeURIComponent(id)}`
const query = (recipient: string) => recipient ? { recipient } : {} as Record<string, string>

export const mailboxApi = {
  status: (recipient: string, signal: AbortSignal) =>
    api<MailboxStatus>(`/mailbox?${new URLSearchParams(query(recipient))}`, { signal }),
  history: (recipient: string, page: number, signal: AbortSignal) =>
    api<MailHistory>(`/mailbox/messages?${new URLSearchParams({ ...query(recipient), page: String(page) })}`, { signal }),
  detail: (id: string, signal: AbortSignal) => api<MailDetail>(messagePath(id), { signal }),
  add: (body: { provider: MailProvider; email: string; aliases: string[]; credential: string; watchSpam: boolean }) =>
    api<MailboxAccount>('/mailbox/accounts', { method: 'POST', body: JSON.stringify(body) }),
  edit: (id: string, body: { aliases: string[]; credential?: string; watchSpam: boolean }) =>
    api<MailboxAccount>(accountPath(id), { method: 'PUT', body: JSON.stringify(body) }),
  test: (id: string) => api<MailboxAccount>(`${accountPath(id)}/test`, { method: 'POST' }),
  enable: (id: string, enabled: boolean) =>
    api<MailboxAccount>(accountPath(id), { method: 'PATCH', body: JSON.stringify({ enabled }) }),
  remove: (id: string) => apiResponse(accountPath(id), { method: 'DELETE' }),
  monitor: (listening: boolean) =>
    apiResponse('/mailbox/monitor', { method: 'PUT', body: JSON.stringify({ listening }) }),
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
