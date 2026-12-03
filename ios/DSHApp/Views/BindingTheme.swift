import SwiftUI

/// 设计常量（来自 DSH iOS Binding UI Handoff v1.0 的 design-tokens.json）。
/// 尺寸只是设计基准，实际布局按可用宽度与 Dynamic Type 自适应。
enum DSHTheme {
    // MARK: 颜色

    private static func dynamic(light: UInt32, dark: UInt32) -> Color {
        Color(uiColor: UIColor { trait in
            UIColor(hex: trait.userInterfaceStyle == .dark ? dark : light)
        })
    }

    /// 品牌蓝：图标、必填标记、粘贴等强调元素。
    static let accent = dynamic(light: 0x4176E6, dark: 0x7AAAFF)
    /// 主 CTA 实色：为白字 4.5:1 对比度做了加深，不改品牌色本身。
    static let cta = dynamic(light: 0x315FC6, dark: 0x3265CA)
    /// 粘贴按钮的浅底。
    static let accentSoft = dynamic(light: 0xEAF1FF, dark: 0x29416D)

    static let page = Color(uiColor: .systemGroupedBackground)
    static let surface = Color(uiColor: .secondarySystemGroupedBackground)
    static let separator = Color(uiColor: .separator)
    static let secondaryText = Color(uiColor: .secondaryLabel)
    static let placeholder = Color(uiColor: .placeholderText)

    // MARK: 几何

    enum Metrics {
        static let compactMax: CGFloat = 600      // < 600 单列
        static let wideMin: CGFloat = 900         // >= 900 两区块
        static let formMax: CGFloat = 560
        static let containerMax: CGFloat = 1000
        static let introMin: CGFloat = 280
        static let introMax: CGFloat = 340
        static let wideGap: CGFloat = 56
        static let compactPadding: CGFloat = 20
        static let regularPadding: CGFloat = 32
        static let sectionGap: CGFloat = 24
        static let fieldHeight: CGFloat = 56
        static let fieldRadius: CGFloat = 15
        static let ctaHeight: CGFloat = 54
        static let hitTarget: CGFloat = 44
    }
}

extension UIColor {
    convenience init(hex: UInt32) {
        self.init(
            red: CGFloat((hex >> 16) & 0xFF) / 255,
            green: CGFloat((hex >> 8) & 0xFF) / 255,
            blue: CGFloat(hex & 0xFF) / 255,
            alpha: 1
        )
    }
}

// MARK: - 分组卡片

/// 输入容器：系统卡片色 + 细描边 + 15pt 圆角，不叠加玻璃特效。
struct FieldCard<Content: View>: View {
    var minHeight: CGFloat = DSHTheme.Metrics.fieldHeight
    @ViewBuilder var content: () -> Content

    var body: some View {
        HStack(spacing: 12, content: content)
            .padding(.horizontal, 13)
            .frame(minHeight: minHeight)
            .background(DSHTheme.surface, in: RoundedRectangle(cornerRadius: DSHTheme.Metrics.fieldRadius, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: DSHTheme.Metrics.fieldRadius, style: .continuous)
                    .strokeBorder(DSHTheme.separator, lineWidth: 1)
            )
    }
}

/// 字段标题 + 可选标记。
struct FieldLabel: View {
    let title: String
    var required: Bool = false
    var optional: Bool = false

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 4) {
            Text(title).font(.subheadline.weight(.semibold))
            if required {
                Text("*")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(DSHTheme.accent)
                    .accessibilityLabel("必填")
            }
            Spacer(minLength: 8)
            if optional {
                Text("可选")
                    .font(.caption)
                    .foregroundStyle(DSHTheme.secondaryText)
            }
        }
    }
}

/// 字段下方唯一的帮助文字，语义次级色，不染成蓝色以免误认为链接。
struct FieldHint: View {
    let text: String
    var body: some View {
        Text(text)
            .font(.footnote)
            .foregroundStyle(DSHTheme.secondaryText)
            .fixedSize(horizontal: false, vertical: true)
    }
}