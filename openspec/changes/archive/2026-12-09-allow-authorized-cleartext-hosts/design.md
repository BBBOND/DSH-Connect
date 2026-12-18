# Design

## Context

明文 HTTP 此前按地址分类放行：回环地址免授权，其他地址必须是私有网段并显式勾选。这个规则来自"只在内网使用明文"的假设，但用户实际会用到公网域名、公网 IP 与内网穿透地址。地址分类无法覆盖这些场景，还会在私有网段判断上产生误拦。

## Goals / Non-Goals

**Goals**

- 由用户显式授权决定是否允许明文 HTTP，而不是由地址范围推断。
- 未授权的非回环 HTTP 继续被拒绝。
- 放开地址范围后，凭据与 Cookie 的边界保持原来的"精确同源"。
- 旧配置的授权值与连接数据不受影响。

**Non-Goals**

- 不提供全局"允许所有明文"开关。
- 不改变 TLS 校验策略（仍然不忽略证书错误）。
- 不自动为用户开启授权。

## Decisions

### D1. 授权是逐连接的布尔值

沿用已有存储键 `allowPrivateHttp` 与布尔类型，仅改变语义为"允许此连接使用明文 HTTP"，避免迁移连接库 schema。缺失字段按关闭处理。

### D2. 去掉地址范围判断，保留地址合法性校验

策略收敛为四态：`secure`（https）、`allowedHttp`（http 且已授权）、`blockedNotConfirmed`（http 未授权）、`blockedInvalid`（非法地址、非 http(s)、含 userInfo、端口非法）。判断只看 scheme 与授权值，不再解析私有网段或域名后缀。

### D3. 回环地址保持免授权

回环视为设备内部地址，维持原有例外，便于本地开发和自托管联调；其他主机一律要求授权。

### D4. 保存与授权分离

扫码与手填都可以保存合法 HTTP 地址，但不自动开启授权；列表与工作台对未授权连接显示"需要确认明文访问"提示，用户在编辑页显式开启后才可打开。

### D5. 同源边界不随地址范围放开

下载逐跳校验、WebView 子资源、Cookie 与令牌发送仍然要求与已选连接的精确 Origin；放开只影响"这个连接能不能用明文"，不影响"能不能跨源"。

### D6. iOS ATS 与内容规则

主 App 配置 `NSAllowsArbitraryLoads=true` 让 URLSession 与 WebKit 能访问用户授权的 HTTP 地址；`ConnectionPolicy` 在发起请求前做逐连接授权检查；WKContentRuleList 继续阻断未授权连接的 HTTP 子资源。`NSAllowsLocalNetworking` 与 `NSAllowsArbitraryLoadsInWebContent` 不能与 `NSAllowsArbitraryLoads` 同时使用，否则前者会覆盖后者。

## Risks / Trade-offs

- 公网明文流量可被中间人读取和篡改；这是用户显式授权的已知代价，提示文案需要说明。
- 地址范围不再限制后，用户可能对公网主机误开授权；缓解方式是默认关闭、逐连接开启、并在列表中标注。
- iOS 的 ATS 放宽是 App 级开关，实际约束依赖应用层策略与内容规则；需要保证新增的网络路径都经过 `ConnectionPolicy`。
- 回环免授权意味着本机其他进程可访问该地址；与既有行为一致，未扩大。

## Migration Plan

无数据迁移。旧连接的 `allowPrivateHttp` 值原样保留：已开启的连接在新的语义下可访问任意合法 HTTP 主机；未开启的连接行为不变。

## Open Questions

- 是否需要在授权时展示一次性的风险确认对话框，而不只是开关。
- 是否把"明文 HTTP"提示从编辑页扩展到工作区常驻角标。
