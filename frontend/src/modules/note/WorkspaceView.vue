<script setup lang="ts">
import DocumentWorkspace from '../document/DocumentWorkspace.vue'
import { Button as AButton, Dropdown as ADropdown, Menu as AMenu, MenuItem as AMenuItem, Input as AInput, Slider as ASlider } from 'ant-design-vue'
import AppDialog from '../../shared/AppDialog.vue'
import FileTypeIcon from '../../shared/FileTypeIcon.vue'
import EmptyIllustration from '../../shared/EmptyIllustration.vue'
import BrandMark from '../../shared/BrandMark.vue'

import { defineAsyncComponent, computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { FileText, FolderPlus, Plus, Search, Shield, RefreshCw, Trash2, Settings, LogOut,
  ChevronsLeft, PanelLeft, Columns2, Code2, Eye, Clock3, Star, Upload, X, ChevronRight, ListTree, Save,
  FilePlus2, Paperclip, Menu, RotateCcw, Download, House, BookOpen, GraduationCap, GitBranch, MessageSquareText, Mail } from 'lucide-vue-next'
import { diffLines } from 'diff'
import { api, write, uploadRequest, type UploadProgress, listNotes, ApiError, type Note, type Revision, type RevisionPage, type DeletePreview, type RecycleCandidates, type RecycleRequest, type RecyclePreview, type RecycleResult } from '../../shared/api/client'
import MarkdownEditor from './MarkdownEditor.vue'
import MarkdownPreview from './MarkdownPreview'
import FileTree from './FileTree.vue'
import FileContextMenu from './FileContextMenu.vue'
import CreateItemDialog from './CreateItemDialog.vue'
import MoveNoteDialog from './MoveNoteDialog.vue'
import ImportDirectoryDialog from './ImportDirectoryDialog.vue'
import RecycleRestoreDialog from './RecycleRestoreDialog.vue'
import ExportNotesDialog from './ExportNotesDialog.vue'
import UploadProgressBar from '../../shared/UploadProgressBar.vue'
import ConfirmDialog from '../../shared/ConfirmDialog.vue'
import AppMessage from '../../shared/AppMessage.vue'
import HomeView from '../home/HomeView.vue'
import SyncCenterView from '../sync/SyncCenterView.vue'
import AccountSettingsView from '../settings/AccountSettingsView.vue'
import ContentLoading from '../../shared/ContentLoading.vue'
import ContentLoadError from '../../shared/ContentLoadError.vue'
import { vContentMotion } from '../../shared/content-motion'
import { appearancePreferences } from '../settings/appearance-preferences'

const VaultView = defineAsyncComponent({ loader: () => import('../vault/VaultView.vue'), loadingComponent: ContentLoading, errorComponent: ContentLoadError, delay: 120 })
const ReadingView = defineAsyncComponent({ loader: () => import('../reader/ReadingView.vue'), loadingComponent: ContentLoading, errorComponent: ContentLoadError, delay: 120 })
const readingView = ref<{ prepareLeave: () => Promise<boolean> }>()
const LearningView = defineAsyncComponent({loader:()=>import('../english/LearningView.vue'),loadingComponent:ContentLoading,errorComponent:ContentLoadError,delay:120})
const AiChatView = defineAsyncComponent({ loader: () => import('../ai/AiChatView.vue'), loadingComponent: ContentLoading, errorComponent: ContentLoadError, delay: 120 })
const MailboxView = defineAsyncComponent({ loader: () => import('../mailbox/MailboxView.vue'), loadingComponent: ContentLoading, errorComponent: ContentLoadError, delay: 120 })
const DiagramWorkspace = defineAsyncComponent({loader:()=>import('../mindmap/DiagramWorkspace.vue'),loadingComponent:ContentLoading,errorComponent:ContentLoadError,delay:120})
const mindmapView = ref<{prepareLeave:()=>Promise<boolean>;persistDraft:()=>boolean;save:()=>Promise<void>}>()
const requestedBook = ref<Note>()
const AddToNovelDialog = defineAsyncComponent(()=>import('../reader/AddToNovelDialog.vue'))
const novelCopy = ref<Note>()
const vaultView = ref<{ prepareLeave: () => Promise<boolean>; lock: (reason?: string) => Promise<boolean> }>()

const props = defineProps<{ username: string }>()
const emit = defineEmits<{ logout: []; sessionExpired: [] }>()
const linkedNotePath = new URLSearchParams(window.location.search).get('note')
const section = ref<'home' | 'notes' | 'reading' | 'learning' | 'ai' | 'mailbox' | 'mindmap' | 'sync' | 'settings' | 'vault'>(linkedNotePath ? 'notes' : 'home')
const settingsTab = ref('appearance')
const items = ref<Note[]>([])
const current = ref<Note>()
const favorites = ref(new Map<string, { desired: boolean; confirmed: boolean; pending: boolean; working: boolean }>())
const favoritePending = computed(() => current.value ? favorites.value.get(current.value.id)?.pending : false)
const favoriteWorking = computed(() => current.value ? favorites.value.get(current.value.id)?.working : false)
function applyFavorite(id: string, value: boolean) {
  for (const note of [...items.value, ...searchResults.value]) if (note.id === id) note.favorite = value
  if (current.value?.id === id) current.value.favorite = value
}
function overlayFavorites() {
  for (const [id, state] of favorites.value) if (state.pending) applyFavorite(id, state.desired)
}
let favoritesRestored = false
function persistFavorites() {
  try {
    const pending = [...favorites.value].filter(([, state]) => state.pending).map(([id, state]) => ({ id, value: state.desired }))
    if (pending.length) sessionStorage.setItem(`workbench-favorites:${props.username}`, JSON.stringify(pending))
    else sessionStorage.removeItem(`workbench-favorites:${props.username}`)
    return true
  } catch { problem.value = '收藏选择暂存失败，请重试，尚未确认的操作不能视为已保存。'; return false }
}
function restoreFavorites() {
  if (favoritesRestored) return
  favoritesRestored = true
  try {
    const stored: unknown = JSON.parse(sessionStorage.getItem(`workbench-favorites:${props.username}`) || '[]')
    if (!Array.isArray(stored)) throw new Error('Invalid favorites')
    for (const entry of stored) {
      const note = items.value.find(item => item.id === entry?.id && !item.deleted)
      if (note && typeof entry.value === 'boolean') favorites.value.set(note.id, { desired: entry.value, confirmed: note.favorite, pending: true, working: false })
    }
    overlayFavorites()
    retryFavorites()
  } catch { favoritesRestored = false; throw new Error('无法读取本机待同步收藏，请保留浏览器数据并重试。') }
}
function retryFavorites() { for (const [id, state] of favorites.value) if (state.pending) void syncFavorite(id) }
window.addEventListener('online', retryFavorites)
onBeforeUnmount(() => { sessionEnded = true; window.removeEventListener('online', retryFavorites) })
const text = ref('')
const savedText = ref('')
const status = ref('请选择或新建一篇笔记')
const problem = ref('')
const loading = ref(true)
const saving = ref(false)
const opening = ref(false)
let openSerial = 0
let openController: AbortController | undefined
const saveFeedback = ref<{ kind: 'saving' | 'success' | 'error' | 'info'; text: string; duration?: number }>()
const conflict = ref(false)
const view = ref<'notes' | 'favorites' | 'recent' | 'trash'>('notes')
const mode = ref<'split' | 'edit' | 'preview'>('split')
const splitPercent = ref(50)
const resizing = ref(false)
let resizePointer: number | undefined

function resizeSplit(event: PointerEvent) {
  if (resizePointer !== event.pointerId) return
  const bounds = (event.currentTarget as HTMLElement).parentElement!.getBoundingClientRect()
  splitPercent.value = Math.max(20, Math.min(80, Math.round((event.clientX - bounds.left - 4) / (bounds.width - 8) * 100)))
}
function startResize(event: PointerEvent) {
  if (event.button !== 0 || resizePointer !== undefined) return
  event.preventDefault()
  resizePointer = event.pointerId
  resizing.value = true
  const divider = event.currentTarget as HTMLElement
  divider.setPointerCapture(event.pointerId)
}
function endResize() { resizePointer = undefined; resizing.value = false }
function resizeKey(event: KeyboardEvent) {
  if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return
  event.preventDefault()
  if (event.key === 'Home') splitPercent.value = 20
  else if (event.key === 'End') splitPercent.value = 80
  else splitPercent.value = Math.max(20, Math.min(80, splitPercent.value + (event.key === 'ArrowRight' ? 2 : -2)))
}
const query = ref('')
const searchResults = ref<Note[]>([])
const folder = ref('')
const treeSelection = ref('')
function selectFolder(path: string) {
  folder.value = path
  treeSelection.value = items.value.find(item => item.type === 'folder' && item.path === path)?.id ?? ''
}
const treeVisible = ref(true)
const outlineVisible = ref(true)
const mobileNav = ref(false)
async function toggleFileTree() {
  treeVisible.value = !treeVisible.value
  if (treeVisible.value && window.matchMedia('(max-width: 767px)').matches) mobileNav.value = true
  await nextTick()
  document.getElementById(treeVisible.value ? 'close-note-files' : 'open-note-files')?.focus({ preventScroll: true })
}
const modal = ref<'history' | 'conflict' | null>(null)
const createRequest = ref<{ type: 'note' | 'folder'; destination: string }>()
const revealPath = ref('')
const treeScroll = ref<HTMLElement>()
const modalBusy = ref(false)
const revisions = ref<Revision[]>([])
const historic = ref<Note>()
const historyPage = ref(0)
const historyCursors = ref([''])
const historyNextCursor = ref<string | null>(null)
const serverCopy = ref<Note>()
const activeDocument = ref<Note>()
const documentView = ref<{ save: () => Promise<boolean>; prepareLeave: () => Promise<boolean>; hasUnsaved: () => boolean; persistDraft: () => boolean }>()
const documentInput = ref<HTMLInputElement>()
const attachmentInput = ref<HTMLInputElement>()
const importInput = ref<HTMLInputElement>()
const folderUploadInput = ref<HTMLInputElement>()
let folderUploadDestination = ''
const directoryImport = ref<{ destination: string; initialFiles?: File[] }>()
const exporting = ref(false)
const transferMenuOpen = ref(false)
let transferFrame: number | undefined
watch(transferMenuOpen, async opened => {
  if (transferFrame !== undefined) cancelAnimationFrame(transferFrame)
  if (!opened) return
  await nextTick()
  transferFrame = requestAnimationFrame(() => {
    if (transferMenuOpen.value) document.querySelector<HTMLElement>('.transfer-menu [role="menuitem"]')?.focus()
  })
})
function transferKey(event: KeyboardEvent) {
  if (event.key !== 'Escape' && event.key !== 'Tab') return
  transferMenuOpen.value = false
  if (event.key === 'Escape') {
    event.preventDefault(); event.stopPropagation()
    document.querySelector<HTMLElement>('.import-area button')?.focus()
  }
}
onBeforeUnmount(() => { if (transferFrame !== undefined) cancelAnimationFrame(transferFrame) })
function transferAction(action: 'markdown' | 'directory' | 'export') {
  transferMenuOpen.value = false
  if (action === 'markdown') importInput.value?.click()
  else if (action === 'directory') directoryImport.value = { destination: folder.value }
  else void exportNotes()
}
function folderFilesSelected(event: Event) {
  const input = event.target as HTMLInputElement
  const files = Array.from(input.files ?? [])
  input.value = ''
  if (files.length) directoryImport.value = { destination: folderUploadDestination, initialFiles: files }
}

async function directoryImported() {
  const request = directoryImport.value
  if (request?.initialFiles) revealPath.value = ''
  if (await refresh() && request?.initialFiles) revealPath.value = request.destination
}
const uploadProgress = ref<UploadProgress>()
const exportDialog = ref(false)
const recycleRequest = ref<Note>()
const restoring = ref(false)
const confirmation = ref<{ message: string; title: string; confirmLabel: string; answer: (value: boolean) => void }>()
function confirmAction(message: string, title = '确认操作', confirmLabel = '确认') {
  return new Promise<boolean>(resolve => {
    confirmation.value = { message, title, confirmLabel, answer: value => { confirmation.value = undefined; resolve(value) } }
  })
}
async function fileAction(action: 'rename' | 'move' | 'delete' | 'restore' | 'new-note' | 'new-folder' | 'copy-novel' | 'upload') {
  const note = contextMenu.value?.note
  const destination = note?.type === 'folder' ? note.path : contextMenu.value?.destination ?? ''
  contextMenu.value?.anchor.focus()
  contextMenu.value = undefined
  if (action === 'new-note' || action === 'new-folder') { await openCreate(action === 'new-note' ? 'note' : 'folder', destination); return }
  if (action === 'upload') {
    folderUploadDestination = destination
    folderUploadInput.value?.click()
    return
  }
  if (!note) return
  if(action==='copy-novel') {
    if(note.id===current.value?.id && !await saveNow())return
    if(note.id===activeDocument.value?.id && documentView.value && !await documentView.value.save())return
    novelCopy.value=note;return
  }
  if (action === 'restore') { await beginRecycle(note); return }
  if (action === 'delete') await removeNote(note)
  else await beginMove(note, action)
}
const exportFeedback = ref('')
const previewArea = ref<HTMLElement>()
const contextMenu = ref<{ note?: Note; destination?: string; x: number; y: number; anchor: HTMLElement }>()
const moveRequest = ref<{ note: Note; mode: 'rename' | 'move'; destination?: string; draftIds: string[] }>()
const rootDragOver = ref(false)
function blankContext(event: MouseEvent | KeyboardEvent, destination = folder.value) {
  if (view.value === 'trash') return
  if (event instanceof KeyboardEvent && (event.target !== event.currentTarget || event.key !== 'ContextMenu' && !(event.shiftKey && event.key === 'F10'))) return
  event.preventDefault(); event.stopPropagation()
  const anchor = event.currentTarget as HTMLElement
  const bounds = anchor.getBoundingClientRect()
  const mouse = event instanceof MouseEvent ? event : undefined
  contextMenu.value = { destination, x: mouse?.clientX || bounds.left + 20, y: mouse?.clientY || bounds.top + 20, anchor }
}
function resultContext(event: MouseEvent | KeyboardEvent, note: Note) {
  if (event instanceof KeyboardEvent && event.key !== 'ContextMenu' && !(event.shiftKey && event.key === 'F10')) return
  event.preventDefault(); event.stopPropagation()
  const anchor = event.currentTarget as HTMLElement
  const bounds = anchor.getBoundingClientRect()
  const mouse = event instanceof MouseEvent ? event : undefined
  contextMenu.value = { note, x: mouse?.clientX || bounds.left + 20, y: mouse?.clientY || bounds.bottom, anchor }
}

async function beginRecycle(note: Note) {
  if (restoring.value) return
  if (note.type === 'folder') { recycleRequest.value = note; return }
  restoring.value = true; problem.value = ''; status.value = '正在恢复文件…'
  try {
    const candidate = await api<RecycleCandidates>(`/recycle/${note.id}`)
    const request: RecycleRequest = { baseVersion: candidate.baseVersion, mode: 'files', ids: [note.id], destination: 'original', target: '' }
    const reviewed = await api<RecyclePreview>(`/recycle/${note.id}/preview`, { method: 'POST', body: JSON.stringify(request) })
    await recovered(await write<RecycleResult>(`/recycle/${note.id}/restore`, 'POST', { ...request, fingerprint: reviewed.fingerprint }))
  } catch (cause) { problem.value = message(cause); status.value = '恢复未完成，请核对回收站' }
  finally { restoring.value = false }
}
async function recovered(result: RecycleResult) {
  recycleRequest.value = undefined
  let readProblem = ''
  if (current.value?.deleted && result.ids.includes(current.value.id)) {
    try { applyNote(await api<Note>(`/notes/${current.value.id}`)); modal.value = null }
    catch (cause) { readProblem = '恢复已完成，但刷新内容失败：' + message(cause) }
  }
  await refresh()
  if (readProblem) problem.value = readProblem
  status.value = `已恢复 ${result.filesRestored} 个文件，补齐或恢复 ${result.foldersRestored} 个目录。`
  saveFeedback.value = { kind: 'success', text: `已恢复 ${result.filesRestored} 个文件，补齐或恢复 ${result.foldersRestored} 个目录。` }
}

async function beginMove(note: Note, action: 'rename' | 'move', destination?: string) {
  contextMenu.value?.anchor.focus()
  contextMenu.value = undefined
  if (!await saveNow()) { problem.value = '请先保存或解决当前草稿冲突，再移动或重命名。'; return }
  persistDraft()
  await refresh()
  if (!await saveNow()) return
  persistDraft()
  const latest = items.value.find(item => item.id === note.id)
  if (!latest || latest.deleted) { problem.value = '文件已变化，请刷新目录后重试。'; return }
  const draftIds: string[] = []
  try { for (const item of items.value) if (localStorage.getItem(draftKey(item.id))) draftIds.push(item.id) }
  catch { problem.value = '无法检查本机草稿，暂未开始移动。'; return }
  moveRequest.value = { note: latest, mode: action, destination, draftIds }
}
function moveDropped(id: string, destination: string) {
  const note = items.value.find(item => item.id === id)
  if (!note) return
  if (note.type === 'folder' && (destination.toLowerCase() === note.path.toLowerCase() || destination.toLowerCase().startsWith(note.path.toLowerCase() + '/'))) {
    problem.value = '不能把文件夹移动到自身或子文件夹中。'; return
  }
  void beginMove(note, 'move', destination)
}
function rootDrop(event: DragEvent) {
  if (!event.dataTransfer?.types.includes('application/x-private-space-file')) return
  event.preventDefault(); rootDragOver.value = false
  moveDropped(event.dataTransfer.getData('application/x-private-space-file'), '')
}
function rootOver(event: DragEvent) {
  if (!event.dataTransfer?.types.includes('application/x-private-space-file')) return
  event.preventDefault(); event.dataTransfer.dropEffect = 'move'; rootDragOver.value = true
}
async function moved(note: Note) {
  moveRequest.value = undefined
  folder.value = note.path.split('/').slice(0, -1).join('/')
  await refresh()
  if (current.value) {
    try { applyNote(await api<Note>(`/notes/${current.value.id}`)) }
    catch (error) { problem.value = message(error) }
  }
  treeSelection.value = note.id
  saveFeedback.value = { kind: 'success', text: '路径和可修复的相对链接已保存到服务器。' }
}
const dirty = computed(() => !!current.value && text.value !== savedText.value)
const outline = computed(() => {
  let fenced = false
  return text.value.split(/\r?\n/).flatMap((line, index) => {
    if (/^\s*(```|~~~)/.test(line)) { fenced = !fenced; return [] }
    const match = !fenced && /^(#{1,6})\s+(.+)$/.exec(line)
    return match ? [{ title: match[2]!, depth: match[1]!.length, line: index }] : []
  })
})
const activeItems = computed(() => items.value.filter(item => !item.deleted))
const visibleItems = computed(() => {
  const active = activeItems.value
  if (view.value === 'favorites') return active.filter((item) => item.favorite)
  if (view.value === 'recent') return active.filter((item) => item.type === 'note' && item.lastOpenedAt)
    .sort((a, b) => (b.lastOpenedAt ?? '').localeCompare(a.lastOpenedAt ?? '')).slice(0, 20)
  return active
})
const currentTitle = computed(() => (activeDocument.value ?? current.value)?.path.split('/').at(-1) ?? '我的笔记')
const difference = computed(() => diffLines(serverCopy.value?.content ?? historic.value?.content ?? '', text.value))
const historyDifference = computed(() => diffLines(historic.value?.content ?? '', savedText.value))
type Pending = { id: string; path: string; content: string; baseVersion: string; operation: string }
let pending: Pending | undefined
let savePromise: Promise<boolean> | undefined
let timer: ReturnType<typeof setTimeout> | undefined
let searchTimer: ReturnType<typeof setTimeout> | undefined
let feedbackTimer: ReturnType<typeof setTimeout> | undefined
let querySerial = 0
let draftStored = true
let sessionEnded = false
let previousFocus: HTMLElement | null = null
watch(modal, async (value, previous) => {
  if (value && !previous) previousFocus = document.activeElement as HTMLElement
  await nextTick()
  if (value) document.querySelector<HTMLElement>('.modal input, .modal button')?.focus()
  else previousFocus?.focus()
})
watch(saveFeedback, value => {
  window.clearTimeout(feedbackTimer)
  if (!value || value.kind === 'saving') return
  const displayed = value
  feedbackTimer = setTimeout(() => { if (saveFeedback.value === displayed) saveFeedback.value = undefined }, value.duration ?? (value.kind === 'error' ? 8000 : 4000))
})

function draftKey(id: string) { return `private-space:draft:${props.username}:${id}` }
function persistDraft() {
  if (!current.value) return
  try {
    if (dirty.value || pending) localStorage.setItem(draftKey(current.value.id), JSON.stringify({ text: text.value, baseVersion: current.value.version, pending }))
    else localStorage.removeItem(draftKey(current.value.id))
    draftStored = true
  } catch { draftStored = false; problem.value = '本机草稿暂存失败，请立即保存到服务器或下载草稿。' }
}

async function refresh() {
  try {
    items.value = await listNotes()
    restoreFavorites()
    overlayFavorites()
    if (query.value || view.value === 'trash') {
      const serial = ++querySerial
      const result = await listNotes(view.value === 'trash', query.value)
      if (serial === querySerial) searchResults.value = result
      overlayFavorites()
    }
    problem.value = ''
    return true
  }
  catch (error) { problem.value = message(error); return false }
  finally { loading.value = false }
}

const refreshingDirectory = ref(false)
async function refreshDirectory() {
  if (refreshingDirectory.value) return
  refreshingDirectory.value = true
  try {
    // Refresh metadata only. Keep the open document, its version and any draft intact.
    const success = await refresh()
    saveFeedback.value = success
      ? { kind: 'success', text: '刷新成功', duration: 2000 }
      : { kind: 'error', text: '刷新失败，请重试。', duration: 2000 }
  } finally { refreshingDirectory.value = false }
}

function applyNote(note: Note) {
  const favorite = favorites.value.get(note.id)
  if (favorite?.pending) note.favorite = favorite.desired
  saveFeedback.value = undefined
  current.value = note
  treeSelection.value = note.id
  text.value = note.content ?? ''
  savedText.value = text.value
  pending = undefined
  conflict.value = false
  status.value = '服务器已保存'
  try {
    const cached = localStorage.getItem(draftKey(note.id))
    if (cached) {
      const draft = JSON.parse(cached) as { text: string; baseVersion: string; pending?: Pending }
      text.value = draft.text
      pending = draft.pending
      if (draft.baseVersion !== note.version && draft.text !== savedText.value) {
        conflict.value = true
        status.value = '本机草稿与服务器版本不同，等待处理'
      } else if (dirty.value || pending) status.value = '已恢复本机草稿，等待保存'
    }
  } catch { problem.value = '无法读取本机草稿，请保留当前内容后重试。' }
}

async function documentStored(file: Note) { activeDocument.value = file; await refresh() }
async function documentCreated(file: Note) { activeDocument.value = undefined; await refresh(); await openNote(file) }
async function importDocument(event: Event) {
  if (!(event.target instanceof HTMLInputElement)) return
  const file = event.target.files?.[0]; event.target.value = ''
  if (!file || !await leaveNote()) return
  if (!await confirmAction(`将“${file.name}”上传到当前目录？同名文件不会覆盖。`, '上传文档', '确认上传')) return
  try {
    const data = new FormData(); data.append('path', folder.value ? `${folder.value}/${file.name}` : file.name); data.append('file', file)
    const saved = await uploadRequest<Note>('/files', data, value => { uploadProgress.value = value }, { 'Idempotency-Key': crypto.randomUUID() })
    uploadProgress.value = undefined; await refresh(); await openNote(saved)
  } catch (cause) { uploadProgress.value = undefined; problem.value = message(cause) }
}
async function openNote(note: Note) {
  const serial = ++openSerial
  openController?.abort()
  opening.value = false
  if (note.type === 'attachment') {
    if (!/\.(txt|epub|pdf|docx?|xlsx?)$/i.test(note.path)) { treeSelection.value = note.id; window.open(`/api/v1/files/content?path=${encodeURIComponent(note.path)}`, '_blank', 'noopener,noreferrer'); return }
    if (/\.epub$/i.test(note.path)) { await showReading(note); return }
    opening.value = true
    try {
      if (!await leaveNote(() => serial === openSerial) || serial !== openSerial) return
      const controller = openController = new AbortController()
      const loaded = await api<Note>(`/notes/${note.id}`, { signal: AbortSignal.any([controller.signal, AbortSignal.timeout(20_000)]) })
      if (serial !== openSerial) return
        if (activeDocument.value?.id === loaded.id) {
          activeDocument.value = undefined
          await nextTick()
          if (serial !== openSerial) return
        }
      activeDocument.value = loaded; treeSelection.value = loaded.id; mobileNav.value = false
    } catch (cause) { if (serial === openSerial) problem.value = message(cause) }
    finally { if (serial === openSerial) { opening.value = false; openController = undefined } }
    return
  }
  if (note.type === 'folder') { selectFolder(note.path); return }
  if (note.id === current.value?.id) { treeSelection.value = note.id; return }
  const controller = openController = new AbortController()
  opening.value = true
  // Release old image connections before a pending save or the new note request needs them.
  await nextTick()
  try {
    if (!await leaveNote(() => serial === openSerial) || serial !== openSerial) return
    problem.value = ''
    const loaded = await api<Note>(`/notes/${note.id}`, { signal: AbortSignal.any([controller.signal, AbortSignal.timeout(20_000)]) })
    if (serial !== openSerial || !await leaveNote(() => serial === openSerial) || serial !== openSerial) return
    activeDocument.value = undefined; applyNote(loaded); mobileNav.value = false
  } catch (error) {
    if (serial === openSerial) problem.value = error instanceof DOMException && (error.name === 'TimeoutError' || error.name === 'AbortError')
      ? '笔记读取超时，请重试或选择其他笔记。当前内容和草稿已保留。' : message(error)
  } finally { if (serial === openSerial) { opening.value = false; openController = undefined } }
}

async function leaveNote(stillSelected = () => true) {
  if (section.value === 'mindmap' && mindmapView.value && !await mindmapView.value.prepareLeave()) return false
  if (section.value === 'reading' && readingView.value && !await readingView.value.prepareLeave()) return false
  if (activeDocument.value && documentView.value && !await documentView.value.prepareLeave()) return false
  if (section.value === 'vault' && vaultView.value && !await vaultView.value.prepareLeave()) return false
  if (!dirty.value && !pending) return true
  if (await saveNow()) return true
  persistDraft()
  if (!stillSelected()) return false
  return confirmAction(draftStored ? '未提交内容已暂存在本浏览器。仍要切换吗？' : '草稿暂存失败，切换可能丢失内容。仍要切换吗？', '切换笔记', '仍要切换')
}

async function saveNow(): Promise<boolean> {
  if (sessionEnded) return false
  if (savePromise) return savePromise
  if (!current.value || current.value.deleted || current.value.type !== 'note') return true
  if (conflict.value) return false
  if (!dirty.value && !pending) { status.value = '服务器已保存'; return true }
  const task = (async () => {
    saving.value = true
    problem.value = ''
    try {
      while (!sessionEnded && (dirty.value || pending) && current.value) {
        const attempt: Pending = pending ?? { id: current.value.id, path: current.value.path, content: text.value,
          baseVersion: current.value.version, operation: crypto.randomUUID() }
        pending = attempt
        persistDraft()
        status.value = '正在保存…'
        const saved = await write<Note>(`/notes/${attempt.id}`, 'PUT', { path: attempt.path, type: 'note', content: attempt.content, baseVersion: attempt.baseVersion }, attempt.operation, AbortSignal.timeout(30_000))
        if (sessionEnded) return false
        const favorite = favorites.value.get(saved.id)
        if (favorite) saved.favorite = favorite.desired
        current.value = saved
        savedText.value = attempt.content
        pending = undefined
        const index = items.value.findIndex((item) => item.id === saved.id)
        if (index >= 0) items.value[index] = saved
        persistDraft()
      }
      status.value = '服务器已保存'
      return true
    } catch (error) {
      if (sessionEnded) return false
      if (error instanceof ApiError && error.status === 409) {
        conflict.value = true
        status.value = '存在冲突，双方版本已保留'
      } else status.value = '保存失败，本机草稿待提交'
      problem.value = message(error)
      persistDraft()
      return false
    } finally { saving.value = false }
  })()
  // Clear after assignment, even when the task finishes without an awaited write.
  // Clearing inside the async body can leave an already-resolved promise cached.
  savePromise = task
  try { return await task }
  finally { if (savePromise === task) savePromise = undefined }
}

async function manualSave() {
  window.clearTimeout(timer)
  if (!current.value || current.value.deleted || current.value.type !== 'note') {
    saveFeedback.value = { kind: 'info', text: '请先打开一篇可编辑的笔记。' }
    return
  }
  const hadChanges = dirty.value || !!pending || saving.value
  saveFeedback.value = { kind: 'saving', text: '正在保存到服务器…' }
  if (await saveNow()) {
    saveFeedback.value = hadChanges
      ? { kind: 'success', text: `已保存到服务器 · ${displayTime(new Date().toISOString())}` }
      : { kind: 'info', text: '当前没有未保存的修改。' }
  } else {
    saveFeedback.value = { kind: 'error', text: conflict.value
      ? '保存未完成：存在版本冲突，请对比并处理。'
      : `保存失败：${problem.value || '请检查连接后重试。'}` }
  }
}

function edit(value: string) {
  saveFeedback.value = undefined
  text.value = value
  persistDraft()
  status.value = conflict.value ? '存在冲突，当前编辑保留在本机' : '本机草稿已暂存'
  window.clearTimeout(timer)
  if (!conflict.value) timer = setTimeout(() => void saveNow(), 1000)
}

async function openCreate(type: 'note' | 'folder', destination = folder.value) {
  if (createRequest.value || !await leaveNote()) return
  createRequest.value = { type, destination }
}
async function created(note: Note) {
  createRequest.value = undefined
  view.value = 'notes'; query.value = ''
  folder.value = note.type === 'folder' ? note.path : note.path.split('/').slice(0, -1).join('/')
  await refresh()
  if (note.type === 'note') applyNote(note)
  treeSelection.value = note.id
  revealPath.value = note.path
  saveFeedback.value = { kind: 'success', text: `已创建${note.type === 'folder' ? '文件夹' : '笔记'}：${note.path}` }
  await nextTick()
  const row = treeScroll.value?.querySelector<HTMLElement>(`[data-file-id="${note.id}"]`)
  row?.scrollIntoView({ block: 'nearest' }); row?.focus({ preventScroll: true })
}

async function switchView(next: typeof view.value) {
  if (!await leaveNote()) return
  const toggle = section.value === 'notes' && view.value === next
  section.value = 'notes'
  view.value = next !== 'notes' && toggle ? 'notes' : next
  selectFolder('')
  query.value = ''
  mobileNav.value = false
  if (view.value === 'trash') {
    try { searchResults.value = await listNotes(true) } catch (error) { problem.value = message(error) }
  }
}

async function showHome() {
  if (!await leaveNote()) return
  section.value = 'home'
  mobileNav.value = false
  loading.value = true
  await refresh()
}

async function showSync() {
  if (!await leaveNote()) return
  section.value = 'sync'
  mobileNav.value = false
}
async function showLearning() { if (!await leaveNote()) return; section.value='learning';mobileNav.value=false }
async function showAi() {
  if (!await leaveNote()) return
  section.value = 'ai'
  mobileNav.value = false
}
async function showMailbox() {
  if (!await leaveNote()) return
  section.value = 'mailbox'
  mobileNav.value = false
}
async function showMindmap() { if (!await leaveNote()) return; section.value='mindmap';mobileNav.value=false }

async function showReading(file?: Note) {
  if (!await leaveNote()) return
  requestedBook.value = file
  section.value = 'reading'
  mobileNav.value = false
}
async function bookUploaded(_file: Note) { await refresh() }

async function showVault() {
  if (section.value === 'vault') return
  if (!await leaveNote()) return
  section.value = 'vault'
  mobileNav.value = false
}

async function showSettings(tab = 'appearance') {
  if (!await leaveNote()) return
  settingsTab.value = tab
  section.value = 'settings'
  mobileNav.value = false
}

async function openHomeNote(note: Note) {
  if (!await leaveNote()) return
  section.value = 'notes'
  view.value = 'notes'
  query.value = ''
  folder.value = note.path.split('/').slice(0, -1).join('/')
  revealPath.value = note.path
  await openNote(note)
}

async function history(note = current.value) {
  if (!note) return
  if (note.id !== current.value?.id && !await leaveNote()) return
  if (note.id === current.value?.id && !await saveNow()) return
  // Refresh the server copy even for the currently open note: another device may have appended versions.
  applyNote(await api<Note>(`/notes/${note.id}`))
  modalBusy.value = true
  modal.value = 'history'
  historic.value = undefined
  historyPage.value = 0
  historyCursors.value = ['']
  historyNextCursor.value = null
  try {
    await loadHistoryPage(0)
  }
  catch (error) { problem.value = message(error) }
  finally { modalBusy.value = false }
}

async function loadHistoryPage(index: number) {
  if (!current.value || index < 0 || historyCursors.value[index] === undefined) return
  modalBusy.value = true
  historic.value = undefined
  try {
    const cursor = historyCursors.value[index]!
    const page = await api<RevisionPage>(`/notes/${current.value.id}/history?limit=30&cursor=${encodeURIComponent(cursor)}`)
    revisions.value = page.items
    historyPage.value = index
    historyNextCursor.value = page.nextCursor
    if (page.nextCursor && !historyCursors.value[index + 1]) historyCursors.value[index + 1] = page.nextCursor
    const restoreVersion = current.value.type === 'folder' && current.value.deleted
      ? String(Number(current.value.version) - 1) : undefined
    const initial = page.items.find(revision => revision.version === restoreVersion && !revision.deleted) ?? page.items[0]
    if (initial) historic.value = await api<Note>(`/notes/${current.value.id}/history/${initial.version}`)
  } catch (error) {
    problem.value = message(error)
  } finally { modalBusy.value = false }
}

async function selectRevision(version: string) {
  if (!current.value) return
  modalBusy.value = true
  try { historic.value = await api<Note>(`/notes/${current.value.id}/history/${version}`) }
  catch (error) { problem.value = message(error) }
  finally { modalBusy.value = false }
}

async function restore() {
  if (!current.value || !historic.value || !await confirmAction(current.value.type === 'folder'
    ? `将“${current.value.path}”及本次删除的全部子目录、文件恢复到删除前的位置和内容？遇到路径或版本冲突时整批停止。`
    : '恢复将创建一个新版本，已有历史继续保留。确认恢复？', '恢复历史版本', '确认恢复')) return
  modalBusy.value = true
  try {
    const restored = await write<Note>(`/notes/${current.value.id}/restore?version=${historic.value.version}&baseVersion=${current.value.version}`, 'POST')
    localStorage.removeItem(draftKey(restored.id))
    applyNote(restored)
    view.value = 'notes'
    modal.value = null
    await refresh()
  } catch (error) { problem.value = message(error) }
  finally { modalBusy.value = false }
}

async function removeCurrent() {
  if (current.value) await removeNote(current.value)
}

async function removeNote(note: Note) {
  if ((note.id === current.value?.id || note.type === 'folder' && current.value?.path.startsWith(note.path + '/')) && !await saveNow()) return
  try {
    if (note.type === 'note' && note.id !== current.value?.id && localStorage.getItem(draftKey(note.id))) {
      problem.value = '该笔记有本机草稿，请先打开并保存或处理草稿，再删除。'; return
    }
    const target = await api<Note>(`/notes/${note.id}`)
    if (target.deleted) { problem.value = '内容已删除，请刷新目录。'; return }
    let plan = await api<DeletePreview>(`/notes/${target.id}/delete-preview?baseVersion=${target.version}`)
    if (plan.targets.some(item => item.id === current.value?.id) && (dirty.value || pending)) {
      if (!await saveNow()) return
      plan = await api<DeletePreview>(`/notes/${target.id}/delete-preview?baseVersion=${target.version}`)
    }
    for (const item of plan.targets) {
      if (item.type === 'note' && item.id !== current.value?.id && localStorage.getItem(draftKey(item.id))) {
        problem.value = `“${item.path}”有本机草稿，请先打开并处理后再删除目录。`; return
      }
    }
    const detail = target.type === 'folder'
      ? `确定将目录“${target.path}”及其中 ${plan.targets.filter(item => item.type !== 'folder').length} 个文件、${plan.targets.filter(item => item.type === 'folder').length - 1} 个子目录一起移入回收站？恢复时将还原本次删除的层级和内容。`
      : `将“${target.path}”移入回收站？不会永久删除，历史和未删除的附件仍将保留。`
    if (!await confirmAction(detail, '删除文件', '移入回收站')) return
    await write(`/notes/${target.id}?baseVersion=${target.version}&fingerprint=${plan.fingerprint}`, 'DELETE')
    for (const item of plan.targets) localStorage.removeItem(draftKey(item.id))
    if (plan.targets.some(item => item.id === treeSelection.value)) treeSelection.value = ''
    if (plan.targets.some(item => item.id === activeDocument.value?.id)) activeDocument.value = undefined
    if (plan.targets.some(item => item.id === current.value?.id)) {
      current.value = undefined
      text.value = ''; savedText.value = ''; status.value = '已移入回收站'
    }
    if (folder.value === target.path || folder.value.startsWith(target.path + '/')) folder.value = ''
    await refresh()
    await nextTick()
    document.querySelector<HTMLElement>('[aria-label="刷新目录"]')?.focus()
  } catch (error) { problem.value = message(error) }
}

async function toggleFavorite() {
  if (!current.value) return
  const note = current.value
  let state = favorites.value.get(note.id)
  if (!state) { state = { desired: note.favorite, confirmed: note.favorite, pending: false, working: false }; favorites.value.set(note.id, state) }
  state = favorites.value.get(note.id)!
  if (!state.pending) { state.confirmed = note.favorite; state.desired = note.favorite }
  const previous = state.desired
  const wasPending = state.pending
  state.desired = !note.favorite
  state.pending = true
  if (!persistFavorites()) { state.desired = previous; state.pending = wasPending; return }
  applyFavorite(note.id, state.desired)
  void syncFavorite(note.id)
}

async function syncFavorite(id: string) {
  const state = favorites.value.get(id)
  if (!state || state.working || !state.pending || sessionEnded) return
  state.working = true
  try {
    while (state.pending && !sessionEnded) {
      const desired = state.desired
      await write(`/notes/${id}/favorite?value=${desired}`, 'PUT', undefined, undefined, AbortSignal.timeout(15000))
      if (sessionEnded) return
      state.confirmed = desired
      state.pending = state.desired !== desired
      persistFavorites()
      applyFavorite(id, state.desired)
    }
  } catch (error) {
    if (sessionEnded) return
    if (error instanceof ApiError && error.status >= 400 && error.status < 500) {
      state.desired = state.confirmed; state.pending = false; applyFavorite(id, state.confirmed)
      persistFavorites()
      problem.value = message(error)
    } else problem.value = '收藏状态尚未确认，当前选择已保留。请点击待同步旁的重试。'
  } finally { state.working = false }
}

async function showConflict() {
  if (!current.value) return
  try { serverCopy.value = await api<Note>(`/notes/${current.value.id}`); modal.value = 'conflict' }
  catch (error) { problem.value = message(error) }
}

async function resolveConflict(useServer: boolean) {
  if (!serverCopy.value || !current.value) return
  if (!await confirmAction(useServer ? '采用服务器版本将放弃本机草稿。确认？' : '将以最新服务器版本为基线提交当前草稿。请先确认已在编辑区完成合并。', '处理版本冲突', useServer ? '采用服务器版本' : '使用当前草稿')) return
  const local = text.value
  localStorage.removeItem(draftKey(current.value.id))
  applyNote(serverCopy.value)
  pending = undefined
  modal.value = null
  if (!useServer) edit(local)
}

async function upload(file: File) {
  if (!current.value || current.value.deleted) return
  if (file.size > 50 * 1024 * 1024) { problem.value = '附件最大 50 MiB。'; return }
  modalBusy.value = true
  try {
    const base = current.value.path.split('/').slice(0, -1).join('/')
    const assetFolder = (base ? base + '/' : '') + 'assets'
    if (!items.value.some((item) => item.path === assetFolder && item.type === 'folder')) {
      try { await write('/notes', 'POST', { path: assetFolder, type: 'folder', content: '' }) }
      catch (error) { if (!(error instanceof ApiError) || error.status !== 409) throw error }
    }
    const extension = file.name.includes('.') ? file.name.split('.').at(-1)!.toLowerCase().replace(/[^a-z0-9]/g, '') : 'bin'
    const name = `${crypto.randomUUID()}.${extension}`
    const form = new FormData()
    form.append('file', file)
    await uploadRequest(`/files?path=${encodeURIComponent(assetFolder + '/' + name)}`, form, value => { uploadProgress.value = value }, { 'Idempotency-Key': crypto.randomUUID() })
    const image = /^(png|jpg|jpeg|webp)$/.test(extension)
    const label = file.name.replace(/[\[\]\\]/g, '_')
    const newline = text.value.includes('\r\n') ? '\r\n' : '\n'
    edit(text.value + `${newline}${image ? '!' : ''}[${label}](assets/${name})${newline}`)
    await refresh()
  } catch (error) { problem.value = message(error) }
  finally { modalBusy.value = false; uploadProgress.value = undefined }
}

async function imported(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) return
  try {
    if (file.size > 1024 * 1024) throw new Error('Markdown 最大 1 MiB。')
    if (!await leaveNote() || !await confirmAction(`将“${file.name}”导入当前文件夹？同名文件不会被覆盖。`, '确认导入', '确认导入')) return
    const content = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(await file.arrayBuffer())
    const note = await uploadRequest<Note>('/notes', JSON.stringify({ path: (folder.value ? folder.value + '/' : '') + file.name, type: 'note', content }), value => { uploadProgress.value = value }, { 'Idempotency-Key': crypto.randomUUID() })
    await refresh(); applyNote(note)
  } catch (error) { problem.value = message(error) }
  finally { input.value = ''; uploadProgress.value = undefined }
}

async function exportNotes() {
  if (!await saveNow()) { problem.value = '当前笔记未保存，请先处理保存问题后再导出。'; return }
  await refresh()
  exportDialog.value = true
}
function exported() { exportDialog.value = false; exportFeedback.value = 'ZIP 已生成，已发起下载。' }

function downloadDraft() {
  const url = URL.createObjectURL(new Blob([text.value], { type: 'text/markdown;charset=utf-8' }))
  const link = document.createElement('a'); link.href = url; link.download = currentTitle.value
  link.click(); setTimeout(() => URL.revokeObjectURL(url), 1000)
}

async function logout() {
  if (!await leaveNote()) return
  if (dirty.value && !await confirmAction('退出会保留本机普通笔记草稿，此电脑上的同一账户重新登录后可恢复。确认退出？', '退出登录', '确认退出')) return
  emit('logout')
}

async function prepareSessionExpiry(): Promise<boolean> {
  sessionEnded = true
  window.clearTimeout(timer)
  ++openSerial; openController?.abort()
  persistDraft()
  const documentStored = documentView.value?.persistDraft() ?? true
  const mindmapStored = mindmapView.value?.persistDraft() ?? true
  const vaultStored = await (vaultView.value?.lock('') ?? Promise.resolve(true))
  return draftStored && vaultStored && documentStored && mindmapStored
}
defineExpose({ prepareSessionExpiry })

function message(error: unknown) {
  if (error instanceof DOMException && (error.name === 'TimeoutError' || error.name === 'AbortError')) return '保存等待超过 30 秒，服务器结果尚未确认。草稿和本次操作已保留，请重试确认。'
  if (error instanceof TypeError && /fetch|network|load failed/i.test(error.message)) return '连接中断，请检查网络和后端服务后重试；尚未收到服务器成功确认。'
  return error instanceof Error ? error.message : '操作失败，请重试。'
}
function displayTime(value?: string | null) { return value ? new Date(value).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai' }) : '—' }
function beforeUnload(event: BeforeUnloadEvent) { if (documentView.value?.hasUnsaved()) { documentView.value.persistDraft(); event.preventDefault(); event.returnValue = '' } if (dirty.value || pending) { persistDraft(); event.preventDefault(); event.returnValue = '' } }
function shortcut(event: KeyboardEvent) {
  if (createRequest.value || moveRequest.value || contextMenu.value || directoryImport.value || exportDialog.value || confirmation.value || recycleRequest.value || restoring.value) return
  if (modal.value && event.key === 'Tab') {
    const controls = [...document.querySelectorAll<HTMLElement>('.modal button:not(:disabled), .modal input, .modal [tabindex="0"]')]
    const first = controls[0]
    const last = controls.at(-1)
    if (event.shiftKey && document.activeElement === first) { event.preventDefault(); last?.focus() }
    else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first?.focus() }
  }
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 's') {
    if (event.defaultPrevented) return
    if (section.value === 'reading') { event.preventDefault(); void readingView.value?.prepareLeave(); return }
    if (section.value === 'mindmap') { event.preventDefault(); if(!event.repeat)void mindmapView.value?.save();return }
    if (activeDocument.value) { event.preventDefault(); void documentView.value?.save(); return }
    event.preventDefault()
    if (!event.repeat && !modal.value) void manualSave()
  }
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'k') { event.preventDefault(); document.getElementById('note-search')?.focus() }
  if (event.key === 'Escape') { modal.value = null; mobileNav.value = false }
}
function clearOutlineHighlight() { previewArea.value?.querySelectorAll('.outline-highlight').forEach(element => element.classList.remove('outline-highlight')) }
async function jumpHeading(index: number) {
  if (mode.value === 'edit' || innerWidth < 1024) mode.value = 'preview'
  await nextTick()
  clearOutlineHighlight()
  const line = outline.value[index]?.line
  const heading = previewArea.value?.querySelector<HTMLElement>(`[data-source-line="${line}"]`)
  if (!heading) return
  heading.classList.add('outline-highlight')
  heading.scrollIntoView({ behavior: 'auto', block: 'start' })
}
function previewClick() {
  clearOutlineHighlight()
}

watch(query, () => {
  window.clearTimeout(searchTimer)
  const serial = ++querySerial
  searchTimer = setTimeout(async () => {
    try { const result = await listNotes(view.value === 'trash', query.value); if (serial === querySerial) { searchResults.value = result; overlayFavorites() } }
    catch (error) { if (serial === querySerial) problem.value = message(error) }
  }, 250)
})
async function loadWorkspace() {
  await refresh()
  if (!linkedNotePath) return
  const linked = items.value.find(note => note.type === 'note' && !note.deleted && note.path === linkedNotePath)
  if (!linked) { if (!problem.value) problem.value = '链接指向的笔记不存在或已删除。'; return }
  folder.value = linked.path.split('/').slice(0, -1).join('/')
  revealPath.value = linked.path
  await openNote(linked)
}
onMounted(() => { void loadWorkspace(); window.addEventListener('beforeunload', beforeUnload); window.addEventListener('keydown', shortcut) })
onBeforeUnmount(() => { ++openSerial; openController?.abort(); window.clearTimeout(timer); window.clearTimeout(searchTimer); window.clearTimeout(feedbackTimer); window.removeEventListener('beforeunload', beforeUnload); window.removeEventListener('keydown', shortcut) })
</script>

<template>
  <div class="workspace" :class="{ 'mobile-nav-open': mobileNav, 'notes-soft-surface': appearancePreferences.notes === 'soft', 'mindmap-soft-surface': appearancePreferences.mindmap === 'soft' }">
    <aside class="global-sidebar">
      <div class="brand"><BrandMark /><strong>私有空间</strong></div>
      <p class="nav-section-label">工作空间</p>
      <nav aria-label="主要导航">
        <AButton data-nav="home" :class="{ active: section === 'home' }" :aria-current="section === 'home' ? 'page' : undefined" @click="showHome"><House :size="18" aria-hidden="true" />工作台</AButton>
        <AButton data-nav="notes" :class="{ active: section === 'notes' && view !== 'trash' }" :aria-current="section === 'notes' && view !== 'trash' ? 'page' : undefined" @click="switchView('notes')"><FileText :size="18" />笔记</AButton>
        <AButton data-nav="reading" :class="{ active: section === 'reading' }" :aria-current="section === 'reading' ? 'page' : undefined" @click="showReading()"><BookOpen :size="18" />阅读</AButton>
        <AButton data-nav="learning" :class="{ active: section === 'learning' }" :aria-current="section === 'learning' ? 'page' : undefined" @click="showLearning"><GraduationCap :size="18" />学习</AButton>
        <AButton data-nav="ai" :class="{ active: section === 'ai' }" :aria-current="section === 'ai' ? 'page' : undefined" @click="showAi"><MessageSquareText :size="18" aria-hidden="true" />AI 聊天</AButton>
        <AButton data-nav="mailbox" :class="{ active: section === 'mailbox' }" :aria-current="section === 'mailbox' ? 'page' : undefined" @click="showMailbox"><Mail :size="18" aria-hidden="true" />邮箱控制台</AButton>
        <AButton data-nav="mindmap" :class="{ active: section === 'mindmap' }" :aria-current="section === 'mindmap' ? 'page' : undefined" @click="showMindmap"><GitBranch :size="18" />图表</AButton>
        <AButton data-nav="vault" :class="{ active: section === 'vault' }" :aria-current="section === 'vault' ? 'page' : undefined" @click="showVault"><Shield :size="18" />密码保险库</AButton>
        <AButton data-nav="sync" :class="{ active: section === 'sync' }" :aria-current="section === 'sync' ? 'page' : undefined" @click="showSync"><RefreshCw :size="18" />同步中心</AButton>
        <AButton data-nav="trash" :class="{ active: section === 'notes' && view === 'trash' }" :aria-current="section === 'notes' && view === 'trash' ? 'page' : undefined" @click="switchView('trash')"><Trash2 :size="18" />回收站</AButton>
      </nav>
      <div class="sidebar-bottom"><AButton data-nav="settings" :class="{ active: section === 'settings' }" :aria-current="section === 'settings' ? 'page' : undefined" @click="showSettings()"><Settings :size="18" />设置</AButton><div class="account"><span class="avatar">{{ username.slice(0, 1).toUpperCase() }}</span><span>{{ username }}<small>个人空间</small></span><AButton type="text" class="icon-button" @click="logout" aria-label="退出登录" title="退出登录"><LogOut :size="16" /></AButton></div></div>
    </aside>

    <main v-if="section === 'home'" v-content-motion="section" class="home-main">
      <header class="workspace-topbar"><div class="breadcrumb"><AButton type="text" class="icon-button mobile-menu" @click="mobileNav = !mobileNav" title="显示导航" aria-label="显示导航"><Menu :size="20" /></AButton><span>工作台</span></div><span class="private-label"><Shield :size="13" />个人工作空间</span></header>
      <HomeView :username="username" :items="items" :loading="loading" :error="problem" @notes="switchView('notes')" @favorites="switchView('favorites')" @open="openHomeNote" @refresh="refresh" @learning="showLearning" />
    </main>

    <main v-if="section === 'learning'" v-content-motion="section" class="home-main"><header class="workspace-topbar"><div class="breadcrumb"><AButton type="text" class="icon-button mobile-menu" @click="mobileNav=!mobileNav" aria-label="显示导航"><Menu :size="20" /></AButton><span>学习</span></div></header><LearningView :username="username" /></main>
    <main v-if="section === 'ai'" v-content-motion="section" class="home-main">
      <AiChatView :username="username" :navigation-open="mobileNav"
        @toggle-navigation="mobileNav = !mobileNav" @settings="showSettings('ai')" />
    </main>
    <main v-if="section === 'mailbox'" v-content-motion="section" class="home-main">
      <header class="workspace-topbar"><div class="breadcrumb"><AButton type="text" class="icon-button mobile-menu" @click="mobileNav = !mobileNav" aria-label="显示导航"><Menu :size="20" /></AButton><span>邮箱控制台</span></div></header>
      <MailboxView />
    </main>
    <main v-if="section === 'mindmap'" v-content-motion="section" class="home-main mindmap-main"><header class="workspace-topbar"><div class="breadcrumb"><AButton type="text" class="icon-button mobile-menu" @click="mobileNav=!mobileNav" aria-label="显示导航"><Menu :size="20" /></AButton><span>图表</span></div></header><DiagramWorkspace ref="mindmapView" :username="username" /></main>
    <main v-if="section === 'reading'" v-content-motion="section" class="home-main">
      <header class="workspace-topbar"><div class="breadcrumb"><AButton type="text" class="icon-button mobile-menu" @click="mobileNav = !mobileNav" title="显示导航" aria-label="显示导航"><Menu :size="20" /></AButton><span>阅读</span></div><span class="private-label"><Shield :size="13" />个人工作空间</span></header>
      <ReadingView ref="readingView" :username="username" :requested-file="requestedBook" @uploaded="bookUploaded" />
    </main>

    <main v-if="section === 'sync'" v-content-motion="section" class="home-main">
      <header class="workspace-topbar"><div class="breadcrumb"><AButton type="text" class="icon-button mobile-menu" @click="mobileNav = !mobileNav" title="显示导航" aria-label="显示导航"><Menu :size="20" /></AButton><span>同步中心</span></div><span class="private-label"><Shield :size="13" />个人工作空间</span></header>
      <SyncCenterView />
    </main>

    <main v-if="section === 'vault'" v-content-motion="section" class="home-main">
      <header class="workspace-topbar"><div class="breadcrumb"><AButton type="text" class="icon-button mobile-menu" @click="mobileNav = !mobileNav" title="显示导航" aria-label="显示导航"><Menu :size="20" /></AButton><span>密码保险库</span></div><span class="private-label"><Shield :size="13" />个人工作空间</span></header>
      <VaultView ref="vaultView" :username="props.username" />
    </main>

    <main v-if="section === 'settings'" v-content-motion="section" class="home-main">
      <header class="workspace-topbar"><div class="breadcrumb"><AButton type="text" class="icon-button mobile-menu" @click="mobileNav = !mobileNav" title="显示导航" aria-label="显示导航"><Menu :size="20" /></AButton><span>设置</span></div><span class="private-label"><Shield :size="13" />个人工作空间</span></header>
      <AccountSettingsView :initial-tab="settingsTab" @session-expired="emit('sessionExpired')" />
    </main>

    <aside v-show="section === 'notes'" id="note-files" class="workspace-panel-viewport note-files-viewport" :class="{ 'is-collapsed': !treeVisible }" :inert="!treeVisible" :aria-label="view === 'trash' ? '回收站' : '笔记文件树'">
      <div class="workspace-panel-card file-sidebar">
        <div class="file-sidebar-title"><strong>{{ view === 'trash' ? '回收站' : '我的笔记' }}</strong><AButton id="close-note-files" type="text" class="icon-button" title="收起文件树" aria-label="收起文件树" aria-controls="note-files" :aria-expanded="treeVisible" @click="toggleFileTree"><ChevronsLeft :size="17" aria-hidden="true" /></AButton></div>
        <div class="search-field"><Search :size="16" /><AInput id="note-search" v-model:value="query" placeholder="搜索笔记…" aria-label="搜索笔记" /><kbd>⌘ K</kbd></div>
        <div v-if="view !== 'trash'" class="file-actions"><AButton @click="openCreate('note')"><Plus :size="16" />新建笔记</AButton><AButton type="text" class="icon-button" @click="openCreate('folder')" title="新建文件夹" aria-label="新建文件夹"><FolderPlus :size="17" /></AButton></div>
        <div v-if="view !== 'trash' && !query" class="quick-filters"><AButton :class="{ active: view === 'favorites' }" @click="switchView('favorites')"><Star :size="14" />收藏</AButton><AButton :class="{ active: view === 'recent' }" @click="switchView('recent')"><Clock3 :size="14" />最近访问</AButton></div>
        <div class="tree-heading"><span>{{ query ? '搜索结果' : view === 'trash' ? '已删除的内容' : '文件目录' }}</span><AButton type="text" class="icon-button" @click="refreshDirectory" :disabled="refreshingDirectory" :aria-busy="refreshingDirectory" :title="refreshingDirectory ? '正在刷新目录' : '刷新目录'" aria-label="刷新目录"><RefreshCw :size="13" :class="{ 'message-loading': refreshingDirectory }" aria-hidden="true" /></AButton></div>
        <AButton type="text" v-if="view === 'notes' && !query" class="root-drop-target" :class="{ 'drop-target': rootDragOver, active: !treeSelection }" :aria-pressed="!treeSelection" @contextmenu="blankContext($event, '')" @keydown="blankContext($event, '')" @click="selectFolder('')" @dragover="rootOver" @dragleave="rootDragOver = false" @drop="rootDrop" title="点击切换根目录，或将文件拖到这里移回根目录">根目录 /</AButton>
        <p v-if="view !== 'trash'" class="current-folder" :title="folder || '根目录 /'" role="status">新建位置：{{ folder || '根目录 /' }}</p>
        <div ref="treeScroll" class="tree-scroll" tabindex="0" aria-label="文件目录空白区域" @contextmenu="blankContext($event)" @keydown="blankContext($event)">
          <ContentLoading v-if="loading && !items.length" skeleton label="正在加载目录…" />
          <template v-else-if="query || view !== 'notes'">
            <AButton type="text" v-for="note in (query || view === 'trash' ? searchResults : visibleItems)" :key="note.id" class="result-row" :data-file-path="note.path" @contextmenu="resultContext($event, note)" @keydown="resultContext($event, note)" aria-haspopup="menu" @click="view === 'trash' ? (note.type === 'folder' ? beginRecycle(note) : history(note)) : openNote(note)"><FileTypeIcon :path="note.path" :type="note.type" /><span>{{ note.path }}<small v-if="view === 'trash' && !note.deleted"> · 尚有待恢复子项</small></span></AButton>
            <p v-if="!(query || view === 'trash' ? searchResults : visibleItems).length" class="sidebar-empty">{{ view === 'trash' ? '回收站为空' : '暂无匹配的笔记' }}</p>
          </template>
          <template v-else><FileTree :items="activeItems" :selected="treeSelection" :reveal-path="revealPath" @open="openNote" @folder="selectFolder" @context="contextMenu = $event" @move="moveDropped" /><p v-if="!items.length" class="sidebar-empty">还没有笔记，<br />从一个新的想法开始。</p></template>
        </div>
        <div class="import-area">
          <ADropdown v-model:open="transferMenuOpen" :trigger="['click']" placement="topLeft">
            <AButton :aria-expanded="transferMenuOpen" aria-haspopup="menu" @keydown="transferKey"><Upload :size="15" aria-hidden="true" />导入/导出</AButton>
            <template #overlay><AMenu class="transfer-menu" aria-label="导入导出操作" @keydown="transferKey">
              <AMenuItem key="document" @click="documentInput?.click()"><Upload :size="15" />上传文档（TXT / EPUB / PDF / Office）</AMenuItem>
              <AMenuItem key="markdown" @click="transferAction('markdown')"><Upload :size="15" />导入 Markdown</AMenuItem>
              <AMenuItem key="directory" @click="transferAction('directory')"><FolderPlus :size="15" />批量导入目录</AMenuItem>
              <AMenuItem key="export" :disabled="exporting" @click="transferAction('export')"><Download :size="15" />{{ exporting ? '正在生成 ZIP…' : '导出笔记 ZIP' }}</AMenuItem>
            </AMenu></template>
          </ADropdown>
          <small v-if="exportFeedback" role="status">{{ exportFeedback }}</small>
        </div>
        <input ref="documentInput" type="file" accept=".txt,.epub,.pdf,.doc,.docx,.xls,.xlsx" hidden @change="importDocument" />
        <input ref="importInput" type="file" accept=".md" hidden @change="imported" />
      </div>
    </aside>

    <main v-show="section === 'notes'" v-content-motion="section + ':' + view" class="note-main" :aria-busy="opening">
      <header class="workspace-topbar"><div class="breadcrumb"><AButton type="text" class="icon-button mobile-menu" @click="mobileNav = !mobileNav" title="显示导航" aria-label="显示导航"><Menu :size="20" /></AButton><AButton v-if="!treeVisible" id="open-note-files" type="text" class="icon-button" @click="toggleFileTree" title="展开文件树" aria-label="展开文件树" aria-controls="note-files" :aria-expanded="treeVisible"><PanelLeft :size="18" aria-hidden="true" /></AButton><span>我的笔记</span><ChevronRight :size="13" /><strong>{{ currentTitle }}</strong></div><span class="private-label"><Shield :size="13" />个人工作空间</span></header>
      <div v-if="problem" class="workspace-error" role="alert"><span>{{ problem }}</span><AButton type="text" class="icon-button" @click="problem = ''" title="关闭错误提示" aria-label="关闭错误提示"><X :size="15" /></AButton></div>
      <AppMessage :notice="saveFeedback" test-id="save-feedback" @close="saveFeedback = undefined" />
      <UploadProgressBar v-if="uploadProgress" :progress="uploadProgress" label="文件上传" />
      <div class="note-pending"><ContentLoading :pending="opening" label="正在切换笔记，可继续选择其他笔记…" /></div>
      <DocumentWorkspace v-if="activeDocument" v-content-motion="activeDocument.id" ref="documentView" :key="activeDocument.id" :file="activeDocument" :username="username" @stored="documentStored" @created="documentCreated" />
      <template v-else-if="current && current.type === 'note' && !current.deleted">
        <div class="document-tab"><span><FileTypeIcon :path="current.path" :type="current.type" :size="14" />{{ currentTitle }}<span v-if="dirty" class="unsaved-dot" title="有未提交修改" /></span></div>
        <div class="editor-toolbar"><div class="mode-switch" aria-label="编辑模式"><AButton :class="{ active: mode === 'split' }" @click="mode = 'split'"><Columns2 :size="14" />分栏</AButton><AButton :class="{ active: mode === 'edit' }" @click="mode = 'edit'"><Code2 :size="14" />编辑</AButton><AButton :class="{ active: mode === 'preview' }" @click="mode = 'preview'"><Eye :size="14" />预览</AButton></div><label v-if="mode === 'split'" class="split-width-control" title="点击滑轨调整编辑区宽度"><span>宽度</span><ASlider aria-label-for-handle="编辑区宽度" v-model:value="splitPercent" :min="20" :max="80" aria-label="编辑区宽度" /></label><div class="editor-actions"><AButton type="text" class="icon-button" @click="toggleFavorite" :title="current.favorite ? '取消收藏' : '收藏笔记'" :aria-label="current.favorite ? '取消收藏' : '收藏笔记'" :class="{ starred: current.favorite }"><Star :size="17" /></AButton><AButton type="text" class="icon-button" @click="attachmentInput?.click()" title="上传附件" aria-label="上传附件" :disabled="modalBusy"><Paperclip :size="17" /></AButton><AButton title="查看笔记历史" @click="history()"><Clock3 :size="15" /><span>历史</span></AButton><AButton type="text" class="icon-button" @click="manualSave" title="保存笔记 (Ctrl+S)" aria-label="保存笔记" :disabled="saving"><Save :size="17" /></AButton><AButton type="text" class="icon-button" @click="removeCurrent" title="删除笔记" aria-label="删除笔记"><Trash2 :size="16" /></AButton><AButton type="text" class="icon-button" @click="outlineVisible = !outlineVisible" title="显示或隐藏大纲" aria-label="显示或隐藏大纲" aria-controls="note-outline" :aria-expanded="outlineVisible"><ListTree :size="17" /></AButton></div></div>
        <div v-if="conflict" class="conflict-bar"><span>检测到版本冲突，服务器与本机草稿均已保留。</span><AButton @click="showConflict">对比并处理</AButton><AButton @click="downloadDraft">下载本机草稿</AButton></div>
        <div v-content-motion="current.id" class="editor-panels" :class="['mode-' + mode, { resizing }]" :style="{ '--split-ratio': splitPercent / 100 }" @dragover.prevent @drop.prevent="($event.dataTransfer?.files[0]) && upload($event.dataTransfer.files[0])" @paste.capture="($event.clipboardData?.files[0]) && ($event.preventDefault(), upload($event.clipboardData.files[0]))">
          <section v-show="mode !== 'preview'" class="source-panel" aria-label="Markdown 编辑区"><div class="panel-label">MARKDOWN</div><MarkdownEditor :key="current.id" :model-value="text" @update:model-value="edit" @save="manualSave" /></section>
          <div v-if="mode === 'split'" class="split-divider" role="separator" tabindex="0" aria-label="调整编辑区和预览区宽度" title="拖动调整宽度，双击恢复各半；方向键微调" aria-orientation="vertical" aria-valuemin="20" aria-valuemax="80" :aria-valuenow="splitPercent" :aria-valuetext="`编辑区 ${splitPercent}%，预览区 ${100 - splitPercent}%`" @pointerdown="startResize" @pointermove="resizeSplit" @pointerup="endResize" @pointercancel="endResize" @lostpointercapture="endResize" @keydown="resizeKey" @dblclick="splitPercent = 50" />
          <section v-show="mode !== 'edit'" class="preview-panel" aria-label="笔记预览"><div class="panel-label">预览</div><article ref="previewArea" class="markdown-preview" @click="previewClick"><MarkdownPreview :key="current.id" :source="text" :path="current.path" :enabled="section === 'notes' && mode !== 'edit' && !opening" /></article></section>
        </div>
      </template>
      <section v-else class="workspace-empty"><EmptyIllustration :kind="view === 'trash' ? 'trash' : 'notes'" /><p class="eyebrow">YOUR NOTES, YOUR SPACE</p><h1>{{ view === 'trash' ? '找回值得保留的记录' : '让每一个想法，都有归处' }}</h1><p>{{ view === 'trash' ? '从左侧选择已删除的笔记，查看历史并恢复。' : '新建一篇笔记，或导入已有的 Markdown 文件。' }}</p><AButton type="primary" v-if="view !== 'trash'" class="primary" @click="openCreate('note')"><FilePlus2 :size="17" />写下第一篇笔记</AButton><p class="plaintext-note">普通笔记以明文保存，请勿在此记录密码或其他秘密。</p></section>
      <footer class="statusbar"><span role="status" aria-live="polite" :class="{ warning: conflict || dirty }"><span class="status-dot" />{{ activeDocument ? '文件已打开，保存状态见上方' : status }}</span><span v-if="activeDocument">{{ activeDocument.size.toLocaleString() }} 字节 · {{ activeDocument.path.split('.').at(-1)?.toUpperCase() }}</span><span v-else-if="current">{{ text.length.toLocaleString() }} 字符<span class="status-separator">·</span>Markdown<span class="status-separator">·</span>UTF-8</span><span class="device-status">设备同步尚未启用</span><span v-if="favoritePending" class="favorite-sync-status"><span role="status">收藏待同步</span><AButton v-if="!favoriteWorking" type="link" size="small" @click="current &amp;&amp; syncFavorite(current.id)">重试</AButton></span></footer>
    </main>

    <aside v-if="section === 'notes' && !activeDocument && current && !current.deleted" id="note-outline" class="workspace-panel-viewport outline-viewport" :class="{ 'is-collapsed': !outlineVisible }" :inert="!outlineVisible" aria-label="笔记大纲">
      <div class="workspace-panel-card outline-sidebar"><div><ListTree :size="15" /><strong>大纲</strong></div><AButton v-for="(heading, index) in outline" :key="heading.line" :style="{ paddingLeft: `${12 + (heading.depth - 1) * 10}px` }" @click="jumpHeading(index)">{{ heading.title }}</AButton><p v-if="!outline.length">使用标题组织你的笔记</p><p class="saved-time">服务器确认时间<br />{{ displayTime(current.updatedAt) }}</p></div>
    </aside>

    <ConfirmDialog v-if="confirmation" :title="confirmation.title" :message="confirmation.message" :confirm-label="confirmation.confirmLabel" @answer="confirmation.answer" />
    <CreateItemDialog v-if="createRequest" v-bind="createRequest" :items="items" @close="createRequest = undefined" @created="created" @secure-note="createRequest = undefined; showVault()" />
    <ExportNotesDialog v-if="exportDialog" :items="items" @close="exportDialog = false" @exported="exported" />
    <RecycleRestoreDialog v-if="recycleRequest" :note="recycleRequest" :items="items" @close="recycleRequest = undefined" @restored="recovered" />
    <FileContextMenu v-if="contextMenu" v-bind="contextMenu" :trash="view === 'trash'" @close="contextMenu = undefined" @action="fileAction" />
    <AddToNovelDialog v-if="novelCopy" :file="novelCopy" @close="novelCopy=undefined" @added="novelCopy=undefined;saveFeedback={kind:'success',text:'已加入书籍，正文与源文件保持关联。',duration:2000}" />
    <MoveNoteDialog v-if="moveRequest" v-bind="moveRequest" :items="items" @close="moveRequest = undefined" @moved="moved" />
    <ImportDirectoryDialog v-if="directoryImport" v-bind="directoryImport" :items="items" @close="directoryImport = undefined" @imported="directoryImported" />
    <input ref="folderUploadInput" type="file" multiple hidden @change="folderFilesSelected" />
    <input ref="attachmentInput" type="file" hidden @change="($event.target as HTMLInputElement).files?.[0] && upload(($event.target as HTMLInputElement).files![0]!)" />
    <AppDialog :label="modal === 'history' ? '笔记历史' : '处理冲突'" wide v-if="modal">
      <section class="modal wide-modal"   >
        <header><h2>{{ modal === 'history' ? '历史与恢复' : '对比并处理冲突' }}</h2><AButton type="text" class="icon-button" @click="modal = null" title="关闭对话框" aria-label="关闭对话框"><X :size="19" /></AButton></header>
        <div v-if="modal === 'history'" class="history-layout">
          <aside class="revision-pane" aria-label="历史版本列表">
            <div class="revision-list">
              <p v-if="modalBusy && !revisions.length" role="status">正在读取历史…</p>
              <AButton v-for="revision in revisions" :key="revision.version" :class="{ active: historic?.version === revision.version }" :aria-pressed="historic?.version === revision.version" :disabled="modalBusy" @click="selectRevision(revision.version)">
                <strong>版本 {{ revision.version }} {{ revision.deleted ? '· 删除记录' : '' }}</strong>
                <small>{{ displayTime(revision.createdAt) }}</small>
              </AButton>
              <p v-if="!modalBusy && !revisions.length" class="field-help">暂无历史版本</p>
            </div>
            <nav class="history-pagination" aria-label="历史版本分页">
              <AButton :disabled="modalBusy || historyPage === 0" @click="loadHistoryPage(historyPage - 1)">上一页</AButton>
              <span>第 {{ historyPage + 1 }} 页</span>
              <AButton :disabled="modalBusy || !historyNextCursor" @click="loadHistoryPage(historyPage + 1)">下一页</AButton>
            </nav>
          </aside>
          <div class="history-detail">
            <template v-if="historic">
              <div class="history-heading"><div><strong>版本 {{ historic.version }}</strong><small>{{ historic.path }}</small></div><span v-if="current">对比服务器当前版本 {{ current.version }}</span></div>
              <p v-if="current?.type === 'folder'" class="field-help">目录恢复使用删除前的整树快照，包含本次一起删除的全部文件和子目录。</p>
              <template v-else>
                <div class="diff-legend" aria-label="差异说明"><span class="removed-mark">历史版本内容</span><span class="added-mark">当前版本新增</span></div>
                <p v-if="historic.version === current?.version" class="field-help">所选版本就是服务器当前版本，无版本差异。</p>
                <pre class="history-diff" aria-label="所选历史版本与服务器当前版本的文本差异"><template v-for="(part, index) in historyDifference" :key="index"><ins v-if="part.added" class="diff-added">{{ part.value }}</ins><del v-else-if="part.removed" class="diff-removed">{{ part.value }}</del><span v-else>{{ part.value }}</span></template></pre>
              </template>
              <AButton type="primary" class="primary" @click="restore" :disabled="historic.deleted || modalBusy || (current?.type === 'folder' && historic.version !== String(Number(current.version) - 1))"><RotateCcw :size="16" />{{ current?.type === 'folder' ? '恢复整个目录' : '恢复为新版本' }}</AButton>
            </template>
            <p v-else>{{ modalBusy ? '正在读取版本内容…' : '选择一个历史版本查看内容' }}</p>
          </div>
        </div>
        <div v-else class="conflict-detail"><p>删除线为服务器内容，新增内容为本机草稿。可关闭对话框，在编辑区完成手动合并后再提交。</p><pre><template v-for="(part, index) in difference" :key="index"><span :class="{ 'diff-added': part.added, 'diff-removed': part.removed }">{{ part.value }}</span></template></pre><footer><AButton @click="resolveConflict(true)">采用服务器版本</AButton><AButton type="primary" class="primary" @click="resolveConflict(false)">提交当前草稿（以最新版本为基线）</AButton></footer></div>
      </section>
    </AppDialog>
  </div>
</template>
