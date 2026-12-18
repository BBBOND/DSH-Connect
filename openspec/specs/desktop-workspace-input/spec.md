# desktop-workspace-input Specification

## Purpose
定义桌面工作区对 macOS 函数键码与控制字符的输入兼容边界：哪些输入必须被拒绝、哪些必须保持原样，以及守卫不得触碰页面内容。

## Requirements
### Requirement: 函数键码不得进入编辑器

工作区 MUST NOT 把 AppKit `NSFunctionKey` 码位 `U+F700–U+F747`（含 Delete `U+F728`、方向键、Home/End、PageUp/PageDown、F1–F35、Insert）作为文本插入编辑器。

#### Scenario: 按 Delete 不出现方块
- **WHEN** 用户在工作区输入框中按 Delete 或 `Fn`+Delete
- **THEN** 编辑器不出现方块字符，原有的删除行为仍按浏览器默认执行

#### Scenario: 功能键不出现方块
- **WHEN** 用户依次按下方向键、Home/End、PageUp/PageDown 或 F1–F12
- **THEN** 编辑器不出现方块字符，光标或滚动按正常行为变化

### Requirement: 控制字符不得进入编辑器

工作区 MUST NOT 插入 C0 控制字符（Tab、LF、CR 除外）、C1 控制字符与 `U+007F`。

#### Scenario: 粘贴带控制字符的文本
- **WHEN** 用户粘贴含 `U+001C` 或 `U+007F` 的文本
- **THEN** 整段粘贴被拒绝，输入框原有内容与选区保持不变

### Requirement: 正常输入不受影响

守卫 MUST NOT 影响正常字符输入、中文输入法上屏、Tab 与换行，以及 `Delete`、`Backspace`、方向键等标准按键名触发的编辑行为。

#### Scenario: 正常编辑仍然可用
- **WHEN** 用户输入中英文、按 Backspace 删除、按方向键移动光标、按 `Command`+`Z` 撤销
- **THEN** 文本、光标与撤销栈按编辑器原有语义变化，无字符被吞掉

### Requirement: 守卫不修改页面内容

守卫 MUST NOT 读写页面 DOM、修改输入框 `value`、改写文本节点、改动选区，或补发合成事件。

#### Scenario: 命中后页面状态不变
- **WHEN** 一次输入被守卫拒绝
- **THEN** 页面的 DOM、编辑器状态与撤销栈与拦截前一致，只少掉这一次输入

### Requirement: 范围单一来源且可回归

拦截范围 MUST 只在一处定义，并由自动化测试验证注入脚本与常量一致；脚本不得出现页面写入 API。

#### Scenario: 范围漂移被测试发现
- **WHEN** 修改 Rust 中的范围常量但未同步脚本，或脚本中出现 `document.`、`execCommand`、`dispatchEvent`
- **THEN** 对应的 Rust 测试或行为测试失败

### Requirement: 边界输入保持可见

对于不可取消的事件与输入法组合期间的输入，守卫 SHALL 放行且不阻断页面处理器；该路径的残留风险 MUST 在设计文档中记录。

#### Scenario: 组合输入不被打断
- **WHEN** 用户使用输入法组合输入中英文
- **THEN** 组合过程不被取消，组合结束后若残留非法字符，按已记录的风险处理

