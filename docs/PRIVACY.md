# 隐私与数据存放

DSH Connect 的客户端连接你填写的 DSH Web 或 `dshctl` 网关。工作区页面、会话和文件由相应的 DeepSeek Harness 服务处理。桌面端查询或安装 DSH 版本时会访问 npm registry。Tailscale 和 WireGuard 的网络行为取决于所用客户端及配置。

## 本机存放的数据

| 组件 | 数据 | 存放位置与保护 |
| --- | --- | --- |
| iOS | 连接配置、启动令牌、导入的 WireGuard 配置 | 连接库由 AES-GCM 加密，密钥及 VPN 凭据由 Keychain 管理。网页数据由 WKWebView 管理。 |
| Android | 连接地址、偏好、启动令牌、导入的 WireGuard 配置 | 地址和偏好保存在应用的 DataStore。令牌和 VPN 配置由 Android Keystore 支持的加密层保护。网页数据由 WebView 管理。 |
| 桌面端 | 语言偏好和保存的远程连接 | macOS 使用 `~/Library/Application Support/DSH Desktop/`，Linux 使用 `$XDG_CONFIG_HOME/dsh-desktop/` 或 `~/.config/dsh-desktop/`。带令牌的配对链接保存在仅当前用户可读写的 `remote-connections/connections.json`，该文件本身为明文。 |
| `dshctl` | 网关设置、令牌摘要、用于会话与桌面令牌的本机密钥 | 默认目录为 `~/.dshctl/`，可用 `DSHCTL_STATE_DIR` 覆盖。DeepSeek Harness 自身的数据目录由其配置决定，默认使用 `~/.dsh/`。 |

连接列表和状态栏只显示地址。配对二维码、复制的配对链接和 `dshctl token create` 的输出含真实访问令牌。需要撤销时，在服务所在机器使用 `dshctl token list` 查找对应 ID，再运行 `dshctl token revoke TOKEN_ID`。客户端的「移除连接」会删除本机保存的条目。

## 分享日志、截图或测试文件

报告问题时，用 `https://dsh.example.com:8443/` 代替真实地址，使用临时测试连接重新截图。检查画面中可见的地址、用户名、工作区名和配对码，随后检查文件元数据。日志和测试记录应移除 URL 中的令牌、Cookie、设备序列号、开发机绝对路径及内网拓扑细节。

本机签名配置、密钥、VPN 配置、连接数据和 DSH 运行目录应留在私人环境。准备公开源码和安装包时，分别按[发布说明](RELEASING.md)检查。
