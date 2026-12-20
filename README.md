# 拾页 · 自托管阅读器

在电脑上整理订阅，用 Android 手机接着读，在桌面组件里瞥一眼最新几条。双击底部「阅读」回到当前栏目顶部并刷新。订阅源支持粘贴公开主页或分享文案，读取昵称后可自行修改。打开原文优先尝试对应平台应用。

同一账号的网页和设备共享已读与收藏，阅读位置、字号和栏目别名留在手机上。

[架构与接口](docs/架构与接口.md) · [部署与配对](docs/部署与配对.md) · [协作与测试](docs/协作与测试.md) · [Hermes 投递](docs/Hermes投递.md)

**Android 8+**　·　**0.30.0**　·　**Python / Flask / SQLite**

| 场景 | 动手入口 |
| --- | --- |
| 首次安装 | 在 Hub 网页下载安装包 → 登录或凭邀请注册阅读账号。可选用[局域网 HTTP 网页](docs/部署与配对.md)，App 保留其独立的 HTTPS 地址 |
| 个人日报 | 在「订阅源 → 添加订阅 → Agent 投递 → 下一步」授权。用阅读账号登录 App，在家和外出都能打开本人的日报。新私人栏目默认不进桌面，详见[接入指南](docs/Agent接入指南.md) |
| 账号与数据 | 在 App「连接」查看用量，点「个人数据与配额」导出或注销。管理员在「管理用户」调整配额或协助恢复 |
| 在外阅读 | [可选手机入口](docs/部署与配对.md)默认关闭。授权后优先走内网，其次 IPv6 直连，最后使用可选的备用 HTTPS 地址 |
| 接入其他 Agent | [优先订阅 RSS 或 Atom](docs/Agent接入指南.md)，个人任务由收件人单独授权，原有通道由管理员维护 |
| 把散落的订阅集中起来 | [Hub](server/) 接收 RSS、Atom、本地快照和受控路由，支持网页管理、批量导入和分组 |
| 通勤时读长文 | [Android](android/app/src/main/) 支持左右切栏、缓存、正文排版和续读 |
| 回到 Telegram 频道 | 在公开频道文章详情点「在 Telegram 打开」，优先定位原消息，客户端不可用时显示网页 |
| 补读往期 | 从订阅列表顶部或文章详情打开科技爱好者周刊、Tw93、潮流周刊及张鑫旭的公开目录，搜索后在线阅读图文 |
| 把旧文补进订阅 | 在支持历史分页的 Hub 管理页手动补取，适用于提供分页链接的 RSS、Atom 与符合条件的 WordPress 来源 |
| 不打开应用看更新 | 桌面组件可以选择分组，点标题直达文章。后台刷新受限时可在应用前台补齐 |
| 接入私人笔记 | [FeedBridge](https://github.com/Super-Ivan/feedbridge) 先筛选内容，再交给 Hub 或 [Radio](https://github.com/Super-Ivan/obsidian-radio) |

## 连接与设备

1. 用 `admin` 登录内网管理页或已启用的公网控制台，在「管理用户」为主阅读账号单独设置密码。新建用户从空白订阅开始。
2. App 输入内网 IP 或已启用登录的公网域名，再输入阅读账号和密码。也可点「注册账号」，按站点要求填写邀请码，注册后自动登录。预配置版可直接使用默认地址。在内网也可以用阅读账号生成配对码。
3. 首页「连接」展示当前账号和自动选路状态。手动选择、重新检测和更新配置在「连接详情」。勾选记住后，「切换账号」可选不同账号和 Hub。共享设备请勿记住账号。

原有订阅、已读、收藏和设备保留在主阅读空间。注册默认关闭。私有 Hub 推荐邀请码模式，每个用户可自主添加和管理自己的订阅。配对码只在内网使用。系统管理默认仅内网，可单独启用公网控制台。见[部署与配对](docs/部署与配对.md)和[后续规划](docs/账号与部署规划.md)。

## 本地验证

[干净克隆复验与验收范围](docs/协作与测试.md)。Python 3.11，建议在虚拟环境执行。测试使用临时库与样例数据。

```sh
python -m pip install -r server/requirements.txt
python -B -m unittest discover -s server
```

Android 构建使用 JDK 17、Android SDK 34、Gradle 8.7。配置好 `ANDROID_HOME` 后，从仓库根目录执行下列命令。仓库未提供 Gradle Wrapper，可改用本机 Gradle 8.7 的绝对路径。设备测试和跨仓库命令见 [协作与测试](docs/协作与测试.md)。

```sh
gradle -p android :app:assembleDebug :app:assembleDebugAndroidTest
```

## 连接自己的 Hub

1. 将 [.env.example](.env.example) 复制为本机 `.env`，按[部署说明](docs/部署与配对.md)设置地址、端口和证书目录。阅读 [Compose 配置](compose.yaml)，准备 `tls/hub.crt` 与 `tls/hub.key`，证书需覆盖访问地址。创建 `data`、`accounts`、`browser`、`backups`、`releases` 目录，前四者需允许容器用户 `1000:1001` 写入。
2. 在仓库根目录执行 `docker compose up -d --build hub`，再用 `docker compose exec hub python manage.py reset-admin` 设置管理员口令。默认仅绑定本机。接入手机前核对 `HUB_BIND`、`HUB_NETWORK` 和防火墙。
3. 在可信浏览器打开自己的 HTTPS 地址，默认端口 `18443`。登录后下载连接配置，独立核对证书指纹，在手机导入后配对。

可选[公网部署](docs/部署与配对.md)支持单域名、管理页、手机个人操作和签名投递。管理员入口为站点的 `/api/v1/console/`，需要单独启用。

仓库不分发部署证书、签名文件和用户数据。初始连接只使用回环地址。远程阅读和任务收件分别配置。请勿将管理端口发布到公网。
