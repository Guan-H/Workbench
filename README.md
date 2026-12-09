# Workbench · 私有空间

Workbench 是可自托管的单用户私人工作台，将笔记、文件、阅读、英语学习和加密保险库集中在一个 Web 界面中，并通过 Windows 同步助手连接本地文件目录。

## 项目功能

- **笔记与文件**：Markdown 编辑、分栏预览、大纲、搜索、收藏、历史版本和回收站；支持目录管理、右键菜单、拖拽、批量导入与选择范围导出。
- **文档工作区**：TXT 在线编辑、PDF 只读预览；接入 ONLYOFFICE 后可编辑 Word/Excel，旧 DOC/XLS 转换为新格式另存。
- **书籍阅读**：独立书籍目录，可自定义书名，支持 TXT、EPUB、Markdown 和 PDF。文字书籍提供排版、沉浸和全屏模式；PDF 支持只读浏览、书签和页码恢复。加入书架的文档共用源文件内容。
- **图表**：「思维导图」支持分支、配色和节点自由摆放；「流程图」支持开始、步骤、判断、结束节点及有向箭头，可改接两端和手动调整走线。两种图均支持撤销重做、自动保存、版本冲突保护、回收站及 JSON 导入导出。
- **AI 聊天**：支持多轮流式聊天、会话管理、回答版本和同服务商多账号。服务商 Key 由后端加密保存，支持预设服务商和在网页配置的公网兼容服务。 [AI 配置说明](docs/DEVELOPMENT.md#本地-ai-联调)
- **邮箱控制台**支持阿里邮箱、Gmail、QQ 邮箱和 iCloud 邮箱，默认只读同步 IMAP 开放的全部文件夹。支持历史补收、按文件夹和收件地址筛选、验证码复制。启用独立生成器后，可以批量创建 iCloud 隐藏邮件地址、同步 Apple 地址列表，并批量停用或删除已停用的地址。可在确认目标域名后打开 SheerID 邮件验证链接。 [邮箱接入说明](docs/DEVELOPMENT.md#邮箱控制台)
- **Windows 同步**：通过配对连接服务器，支持全库或指定目录同步、文件改名跟随、增量同步及手动冲突处理。
- **密码保险库**：浏览器端加密的账号与安全笔记，支持独立主密码、锁定、草稿箱、恢复密钥、加密备份、历史与回收站。普通笔记和附件由服务器明文存储，不应当作保险库使用；保险库的使用边界见 [安全说明](docs/security/M3-REVIEW.md)，仅用于测试秘密。
- **工作台与学习**：主页显示日期、月历、节假日、待办/加班/调休/其他日程及工时统计、文档速览和学习摘要；独立学习页提供阅读、短句和我的积累入口，支持文章收藏、短句解析、按需理解练习及复习清单；保留 Webhook 文章、句子与单词，支持逐句/全文双语对照、例句译文展开、原生朗读、历史词库、每日计划、间隔复习、配对/拼写及双向翻译自评。

首批五篇阅读材料由 AI 辅助编写，属于原创基础/四级准备练习，非真题。阅读库支持粘贴文章及可选译文，并提供默认关闭的 NASA 原版科普同步（未分级，无自动译文或解析）；原每日推送入口保持独立。原生朗读需要设备提供英文语音。功能操作说明见 [开发与使用说明](docs/DEVELOPMENT.md)；开发进度、验收及发布记录单独保存在 [进度文档](docs/PROGRESS.md) 和 [部署记录](docs/DEPLOYMENT.md)。

## 技术组成

- 前端：Vue 3、TypeScript、Ant Design Vue 4、CodeMirror、Markdown-it、PDF.js、Mind Elixir、Vue Flow。
- 后端：Java 17、Spring Boot、MyBatis、Flyway，包名为 `com.privatespace`。
- 数据库：MySQL 8.4；普通文件对象保存于独立持久化目录或 Docker 卷。
- 同步助手：Python、Tkinter，面向 Windows。
- 保险库：浏览器 Worker 内使用 libsodium 加解密，服务器保存密文。
- 生产运行：Docker Compose 管理 MySQL、后端和 Caddy；Caddy 提供静态前端、HTTPS 和 API 反向代理。

ONLYOFFICE 是可选的独立文档服务。TXT、PDF、书籍阅读和单词练习不依赖它。

## 目录结构

```text
Workbench/
├── frontend/                 Vue Web 应用
│   ├── src/modules/          笔记、阅读、保险库、英语等业务模块
│   ├── src/shared/           公共组件和 API 客户端
│   ├── scripts/              构建辅助与浏览器验证脚本
│   └── office-host/          Office 独立来源适配页
├── backend/                  Spring Boot 后端
│   └── src/main/java/com/privatespace/
│       ├── modules/          按业务模块组织的接口和逻辑
│       ├── common/           公共基础能力
│       └── config/           认证、存储和服务配置
├── sync-client/              Windows 同步助手源码及构建配置
├── database/migrations/      Flyway 数据库迁移
├── deploy/
│   ├── production/           生产 Compose、Caddy 和配置示例
│   ├── compose.dev.yml       本地开发数据库
│   ├── compose.office.yml    ONLYOFFICE 本地联调配置
│   └── compose.integration.yml  独立集成测试数据库
├── scripts/                  本地启动、同步助手构建和集成检查
├── docs/                     需求、架构、部署、进度与验收说明
└── AGENTS.md                 Agent 开发规范入口
```

运行生成的 `data/`、密钥、真实 `.env`、依赖、构建和测试产物不提交仓库。

## 本地部署与启动

### 环境要求

- JDK 17、Maven 3.9+。
- Node.js 22.13+ 与 npm。
- Docker Desktop，用于运行本地 MySQL 和可选的 ONLYOFFICE。
- PowerShell 7，用于仓库的 Windows 启动脚本。
- Python 3.13+，仅开发或运行同步助手时需要。

### 1. 启动数据库

先启动 Docker Desktop，在项目根目录执行：

```powershell
./scripts/start-local.ps1
```

脚本首次生成 `deploy/.env` 并启动 MySQL，重复运行保留已有配置。默认数据库端口为本机 `3306`；冲突时调整该文件的 `MYSQL_PORT`，不要删除数据卷解决配置问题。

### 2. 启动后端

在另一个终端的项目根目录执行：

```powershell
./scripts/start-backend.ps1
```

后端默认监听 `http://127.0.0.1:8080`，文件对象位于 `data/objects`。就绪检查为 `GET /api/system/health/readiness`。

本地开发 AI 服务时，按[本地 AI 联调说明](docs/DEVELOPMENT.md#本地-ai-联调)准备独立加密密钥，再启动后端。服务商的 API Key 在网页“设置 → AI 服务”内填写。

本地启动脚本为邮箱控制台创建并复用 `deploy/mail-encryption-key.local`。邮箱功能随工作台启动，请按[邮箱接入说明](docs/DEVELOPMENT.md#邮箱控制台)在页面添加账号。

需要本地 Word/Excel 编辑时，先在项目根目录运行 `./scripts/start-office.ps1`，再启动或重启后端。该脚本生成不提交 Git 的 `deploy/office.local`，并启动本机 `8082` 端口上的文档服务。它需要额外的内存和镜像下载空间。

### 3. 启动前端并初始化账户

在另一个终端执行：

```powershell
cd frontend
npm ci
npm run dev
```

打开 `http://127.0.0.1:5173/`。首次启动时设置自己的账户，并在本机读取 `deploy/setup-token.local` 中的一次性初始化凭证填写到页面；不要发送凭证到聊天或提交仓库。已初始化的实例直接登录。

前端将 `/api` 代理到本机后端。需要手机或局域网访问时，来源白名单、防火墙和可信 HTTPS 的配置见 [详细运行说明](docs/DEVELOPMENT.md#本地启动)；保险库应在 localhost 或可信 HTTPS 安全上下文使用。

### 4. Windows 同步助手

同步助手在 Windows 上单独运行和更新，通过网页“同步中心”生成配对码。配置、启动和构建方式见 [同步助手说明](docs/M2-SYNC.md)。网站部署不会自动安装或更新助手。

停止本地开发数据库并保留数据卷：

```powershell
docker compose --env-file deploy/.env -f deploy/compose.dev.yml stop
```

## 生产部署

生产使用 Ubuntu 与 Docker Compose，入口配置为 `deploy/production/compose.yml`：

1. 准备确定的源码提交、已解析的域名、HTTPS 所需端口及独立持久化存储。
2. 在目标机器配置 `deploy/production/.env`，设置 `WORKBENCH_DOMAIN` 和可追溯的 `WORKBENCH_VERSION`；在受限的 `secrets/` 目录配置数据库密码与初始化凭证。
3. 分别构建后端和 Web 镜像。升级前停止本项目写入，并一致性备份数据库、文件对象和配置。
4. 使用原 Compose project 和持久化卷启动后端，核对迁移及数据，再启动 Web 并检查 HTTPS、登录与本次发布的真实业务流程。

MySQL、后端与 Web 分别运行在独立容器中，数据库和文件数据不打进应用镜像；只有 Web 映射 HTTP/HTTPS 端口。

完整的首次部署、升级、备份、回滚和验证步骤见 [Agent 部署执行指南](docs/DEPLOYMENT-AGENT.md)。生产 Compose 没有接通 ONLYOFFICE，发布 Office 编辑能力需要单独确认资源与网络接入方案。不要直接把本地 Office 配置用于公网。

## 文档入口

- [产品需求](docs/prd/PRD.md) 与 [技术架构](docs/architecture/architecture.md)。
- [开发进度与验收记录](docs/PROGRESS.md)。
- [详细运行、操作与验证说明](docs/DEVELOPMENT.md)。
- [部署指南](docs/DEPLOYMENT-AGENT.md) 与 [实际部署记录](docs/DEPLOYMENT.md)。
- [每日文章 Webhook](docs/WEBHOOK-ENGLISH.md) 与 [人工验收清单](docs/acceptance/)。
- [独立思维导图与保存格式](docs/MINDMAP.md)。
