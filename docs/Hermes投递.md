# Hermes 局域网投递

本文说明旧任务与原阅读库的兼容路径。新用户的个人日报请用[个人授权](Agent接入指南.md)，不要复用旧密钥。从 0.43.2 起，站点来源和新个人授权默认允许桌面展示。原阅读账号可在「我的投递」分别设置站点栏目的提醒和桌面展示，旧任务继续使用原通道与原密钥，历史和回执不迁移。关闭展示不影响接收；停用或归档来源会阻止新批次入库。

## 其他 Agent 怎样接入

| 目标 | 优先方式 | 边界 |
|---|---|---|
| 发布供人浏览的公开文章 | RSS 2.0 或 Atom，稳定 GUID 或 Atom ID、标题、发布日期、正文和原文地址 | Hub 订阅通过校验的公开 HTTPS 地址。私人内容不能为了接入而开放公网 |
| 提供本地笔记 | FeedBridge 筛选后的本地快照或受控手动导入 | 不把任意本地路径交给抓取器，不把普通 RSS 当作 FeedBridge 手动包 |
| 需要确认收件、任务授权或重试去重 | 复用签名投递协议和发送端实现 | 新 Agent 独立授权、队列和目标绑定，先用虚构报告验证。不能借用 Hermes 身份 |

普通订阅不需要启用这一服务。先看[接入指南](Agent接入指南.md)和[虚构报告](Agent投递示例.json)。接收入口负责网络和请求限制，写入进程无网络、独立验签，二者通过本机套接字通信。多个获准 Agent 共享这一组服务。

## 受信任管理员操作

默认 LAN_AGENT_MODE=hermes，只允许原 Hermes 两项任务。在已更新的镜像中，把入口和写入端的 LAN_AGENT_MODE 同时设为 policy，写入端仍保留 HERMES_ONLY=1。不要把该设置拼进发送端三项地址文件。授权以接收端只读挂载的 agents.json 为准，每次请求重读。新身份需要 lan、enabled 均为真，且任务已列入该身份的 tasks。旧 Hermes 始终限 topics 和 ai-projects，原版发送工具继续可用。模板的镜像标签由部署方核对，旧镜像不认识新开关。

以下命令仅供已获批准的管理员在接收机的受限配置目录中使用。需备份原策略、身份和队列，先在隔离环境练习。不要在生产环境直接创建示例身份。新账号和任务名用小写英文字母开头，后续只用小写字母、数字、下划线或短横线，共 1～48 位。选择跨通道不重复的账号。不传 --agent 时按原规则管理 Hermes。

```sh
python3 -B hermes_admin.py init --agent bookbot
python3 -B hermes_admin.py allow --agent bookbot --task daily --name "书讯日报"
python3 -B hermes_admin.py profile --agent bookbot --task daily
python3 -B hermes_admin.py status --agent bookbot
```

初始身份未启用。把仅属于该 Agent 的 private/agent-bookbot.json 和 private/profile-bookbot.daily.json、已审核的 hermes.local.env 与同版本客户端，通过可信途径交给该发送者，分别核对证书指纹和目标。不要给出整个 private、policy、服务器私钥或其他账号。确认后执行 `python3 -B hermes_admin.py enable --agent bookbot`。收件权限按任务控制，管理工具不会发送邮件或向其他应用推送内容。但拾页的启用来源可进入桌面组件，不能把 widget=false 当作隐私开关。

撤销单一任务使用 `remove --agent bookbot --task daily`，移除最后一个任务会停用新账号。停用整个账号使用 `disable --agent bookbot`。轮换前先检查未签收队列，执行 `rotate --agent bookbot` 后账号停用。通过可信途径重新交付新身份，确认后再启用。以上子命令均以 `python3 -B hermes_admin.py` 开头。不要用旧管理工具保存多身份策略。

[架构和接口](架构与接口.md) · [端点模板](../server/hermes.env.example)

## 谁决定目标

管理员在发送工具所在目录放置 `hermes.local.env`，从模板复制，只填写三项。发送工具启动时从自己的目录读取。缺省时仅使用回环地址。不能依据报告、命令行输入文件、回执或重定向决定下一跳。

| 参数 | 约束 |
| --- | --- |
| HERMES_BIND | 接收机的内网 IPv4 地址，必须落在下列网段中 |
| HERMES_PORT | 对外 HTTPS 端口，1024 到 65535。容器内仍使用 19546 |
| HERMES_NETWORK | 允许的最小直连 IPv4 子网，限制在私有网段或单一回环地址 |

每行一个大写键与值，以等号连接。不使用引号、变量展开或行内注释。接收机使用同一份已审核参数。部署前在仓库根目录只解析编排，不启动服务：

```sh
docker compose --env-file server/hermes.local.env -f server/hermes.compose.yaml config --quiet
```

编排默认使用隔离样本库。写入进程不对外联网，入口只挂载转交目录和 TLS 材料。环境文件只提供端点，不能授予任务权限。不要将正式身份、密钥、队列、地址或证书提交到仓库。

## 兼容与回退

- 独立发送工具同时携带同版本的 `agent_sender.py`、`inbox_protocol.py` 与管理员提供的端点文件。核对投递描述、证书指纹和独立身份绑定的地址。普通回环通道与 Access 通道仍使用原入口。
- 只允许已授权任务。建立 HTTPS 连接时验证证书、主机和指纹，不跟随重定向。请求仍须有签名、时间戳和随机值，回执仍须通过验证。
- 修改地址、端口或身份前先处理原队列，换目的地使用独立新队列。不可删改原队列绑定。身份授权、轮换及撤权仍由受信任的管理员在接收机操作。
- 保留原分发包、原身份、策略和镜像，先用虚构任务和临时证书验证完整链路，再安排切换。未更新的客户端无需重装。回退使用原版本的整套文件，不能用旧模板覆盖新数据。
