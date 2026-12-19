# 拾页 · 自托管阅读器

在电脑上整理订阅，用 Android 手机接着读，在桌面组件里瞥一眼最新几条。同一账号的网页和设备共享已读与收藏，阅读位置、字号和栏目别名留在手机上。

[架构与接口](docs/架构与接口.md) · [部署与配对](docs/部署与配对.md) · [协作与测试](docs/协作与测试.md) · [Hermes 投递](docs/Hermes投递.md)

**Android 8+**　·　**0.15.0**　·　**Python / Flask / SQLite**

| 场景 | 动手入口 |
| --- | --- |
| 首次安装 | 在家庭 Hub 网页登录 → 下载安装包 → 配对手机。可选用[局域网 HTTP 网页](docs/部署与配对.md)，App 保留其独立的 HTTPS 地址 |
| 在外阅读 | [可选手机入口](docs/部署与配对.md)默认关闭。授权后优先走内网，其次 IPv6 直连，最后使用可选的备用 HTTPS 地址 |
| 接入其他 Agent | [优先订阅 RSS 或 Atom](docs/Agent接入指南.md)，需要签收时再由管理员单独授权 |
| 把散落的订阅集中起来 | [Hub](server/) 接收 RSS、Atom、本地快照和受控路由，支持网页管理、批量导入和分组 |
| 通勤时读长文 | [Android](android/app/src/main/) 支持左右切栏、缓存、正文排版和续读 |
| 回到 Telegram 频道 | 在公开频道文章详情点「在 Telegram 打开」，优先定位原消息，客户端不可用时显示网页 |
| 补读往期 | 从订阅列表顶部或文章详情打开科技爱好者周刊、Tw93、潮流周刊及张鑫旭的公开目录，搜索后在线阅读图文 |
| 把旧文补进订阅 | 在支持历史分页的 Hub 管理页手动补取，适用于提供分页链接的 RSS、Atom 与符合条件的 WordPress 来源 |
| 不打开应用看更新 | 桌面组件可以选择分组，点标题直达文章。后台刷新受限时可在应用前台补齐 |
| 接入私人笔记 | [FeedBridge](https://github.com/Super-Ivan/feedbridge) 先筛选内容，再交给 Hub 或 [Radio](https://github.com/Super-Ivan/obsidian-radio) |

## 连接与设备

可从首页「连接」查看当前线路、切换已验证的域名，或使用新配对码换到另一台 Hub。同一配对换线路保留阅读数据。自建管理员可启用配对后跟随订阅，新加入的订阅也会同步。现有自定义范围保持不变。

**家庭账号**　原管理密码对应 `admin`，原有订阅和配对保持不变。在网页「管理家庭成员」创建独立账号，成员从空白订阅开始。App 初次连接可选「使用账号密码登录」或输入本账号的一次性配对码。切换账号时，在家庭网络打开首页「连接 → 切换账号」，重新输入目标账号密码。

网页和 App 首次登录、配对和管理限家庭网络。已授权设备可在外阅读自己的订阅。公共注册和纯公网首次登录见[后续规划](docs/账号与部署规划.md)。

## 本地验证

Python 3.11，建议在虚拟环境执行。测试使用临时库与样例数据。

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

仓库不分发家庭证书、签名文件和用户数据。初始连接只使用回环地址。远程阅读和任务收件分别配置。请勿将管理端口发布到公网。
