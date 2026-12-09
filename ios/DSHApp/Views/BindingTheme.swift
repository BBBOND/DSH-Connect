import SwiftUI

/// Liquid Glass 操作层与 Smartisan 内容表面的语义样式。
/// 尺寸只是设计基准，实际布局按可用宽度与 Dynamic Type 自适应。
enum DSHTheme {
    // MARK: 颜色

    private static func dynamic(light: UInt32, dark: UInt32) -> Color {
        Color(uiColor: UIColor { trait in
            UIColor(hex: trait.userInterfaceStyle == .dark ? dark : light)
        })
    }

    /// 品牌蓝：图标、必填标记、粘贴等强调元素。
    static let accent = Color.accentColor
    /// 主 CTA 实色：为白字 4.5:1 对比度做了加深，不改品牌色本身。
    static var cta: Color { (DSHAccent(rawValue: UserDefaults.standard.string(forKey: "appearance.accent") ?? "blue") ?? .blue).color }
    /// 粘贴按钮的浅底。
    static let accentSoft = Color.accentColor.opacity(0.12)

    static let page = dynamic(light: 0xF2F2F1, dark: 0x24272C)
    static let surface = dynamic(light: 0xFFFFFF, dark: 0x30343A)
    static let separator = dynamic(light: 0xE0E1E2, dark: 0x444A53)
    static let text = dynamic(light: 0x333333, dark: 0xE1E3E6)
    static let recess = dynamic(light: 0xECEEEF, dark: 0x202329)
    static let tileTop = dynamic(light: 0xFCFCFC, dark: 0x444951)
    static let tileBottom = dynamic(light: 0xF0F1F2, dark: 0x393E46)
    static let secondaryText = dynamic(light: 0x6D7075, dark: 0xB0B5BD)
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
        static let fieldHeight: CGFloat = 48
        static let fieldRadius: CGFloat = 8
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

/// 输入框采用实体底色和内凹边界。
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
                    .strokeBorder(DSHTheme.separator, lineWidth: 0.8)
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
            Text(title).font(.footnote).foregroundStyle(DSHTheme.secondaryText)
            if required {
                Text("*")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(DSHTheme.accent)
                    .accessibilityLabel(String(localized: "必填"))
            }
            Spacer(minLength: 8)
            if optional {
                Text(String(localized: "可选"))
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
// MARK: - 外观与材质

enum DSHAppearance: String, CaseIterable, Identifiable {
    case system, light, dark

    static let storageKey = "appearance.mode"
    static let reduceTransparencyKey = "appearance.reduceTransparency"
    var id: String { rawValue }
    var title: String {
        switch self {
        case .system: String(localized: "跟随系统")
        case .light: String(localized: "浅色")
        case .dark: String(localized: "深色")
        }
    }
    var colorScheme: ColorScheme? {
        switch self {
        case .system: nil
        case .light: .light
        case .dark: .dark
        }
    }
}

struct DSHCardSurface: ViewModifier {
    var radius: CGFloat = 18
    @Environment(\.colorSchemeContrast) private var contrast

    func body(content: Content) -> some View {
        content
            .background(DSHTheme.surface, in: RoundedRectangle(cornerRadius: radius))
            .overlay {
                RoundedRectangle(cornerRadius: radius)
                    .strokeBorder(DSHTheme.separator, lineWidth: contrast == .increased ? 1.5 : 0.8)
                    .allowsHitTesting(false)
            }
            .shadow(color: .black.opacity(0.035), radius: 1, y: 1)
    }
}

/// 原生主操作使用系统玻璃按钮，系统负责按压和禁用反馈。
struct DSHPrimaryActionStyle: ViewModifier {
    @AppStorage("appearance.accent") private var accent = DSHAccent.blue.rawValue
    @Environment(\.isEnabled) private var enabled
    @Environment(\.accessibilityReduceTransparency) private var systemReduceTransparency
    @AppStorage(DSHAppearance.reduceTransparencyKey) private var reduceTransparency = false

    func body(content: Content) -> some View {
        Group {
            if #available(iOS 26.0, *), !systemReduceTransparency && !reduceTransparency {
                content.buttonStyle(.glassProminent)
            } else {
                content.buttonStyle(.borderedProminent)
            }
        }
        .controlSize(.large)
        .buttonBorderShape(.capsule)
        .tint((DSHAccent(rawValue: accent) ?? .blue).color)
        .font(.body.weight(.semibold))
        .foregroundStyle(enabled ? Color.white : DSHTheme.secondaryText)
    }
}

struct DSHSecondaryButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.subheadline.weight(.medium))
            .padding(.horizontal, 12)
            .frame(minHeight: 36)
            .foregroundStyle(DSHTheme.accent)
            .background(configuration.isPressed ? DSHTheme.recess : DSHTheme.surface, in: RoundedRectangle(cornerRadius: 8))
            .overlay {
                RoundedRectangle(cornerRadius: 8).strokeBorder(DSHTheme.separator, lineWidth: 0.8)
            }
    }
}

struct DSHSectionTitle: View {
    let title: String
    init(_ title: String) { self.title = title }

    var body: some View {
        Text(title)
            .font(.footnote.weight(.medium))
            .foregroundStyle(DSHTheme.secondaryText)
            .padding(.horizontal, 12)
            .accessibilityAddTraits(.isHeader)
    }
}

struct DSHAppTile: View {
    var size: CGFloat = 44

    var body: some View {
        Image("DSHLogo")
            .resizable().scaledToFit()
            .padding(size * 0.16)
            .frame(width: size, height: size)
            .background(LinearGradient(colors: [DSHTheme.tileTop, DSHTheme.tileBottom], startPoint: .top, endPoint: .bottom),
                        in: RoundedRectangle(cornerRadius: size * 0.25))
            .overlay {
                RoundedRectangle(cornerRadius: size * 0.25).strokeBorder(DSHTheme.separator, lineWidth: 0.8)
            }
            .shadow(color: .black.opacity(0.06), radius: 1, y: 1)
            .accessibilityHidden(true)
    }
}
