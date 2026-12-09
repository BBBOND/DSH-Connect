import UIKit
import UniformTypeIdentifiers

/// Instantiated by NSExtensionPrincipalClass; must be visible to the ObjC runtime.
@objc(ShareViewController)
final class ShareViewController: UIViewController {
    private let statusLabel = UILabel()
    private let saveButton = UIButton(type: .system)
    private var pendingURL: String?
    override func viewDidLoad() {
        super.viewDidLoad(); view.backgroundColor = .systemBackground
        statusLabel.numberOfLines = 0; statusLabel.textAlignment = .center
        statusLabel.text = String(localized: "正在读取分享链接…")
        saveButton.setTitle(String(localized: "确认加密保存"), for: .normal)
        saveButton.isEnabled = false
        saveButton.addTarget(self, action: #selector(save), for: .touchUpInside)
        let cancel = UIButton(type: .system); cancel.setTitle(String(localized: "取消"), for: .normal)
        cancel.addTarget(self, action: #selector(close), for: .touchUpInside)
        let stack = UIStackView(arrangedSubviews: [statusLabel, saveButton, cancel])
        stack.axis = .vertical; stack.spacing = 20; stack.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(stack)
        NSLayoutConstraint.activate([stack.centerXAnchor.constraint(equalTo: view.centerXAnchor), stack.centerYAnchor.constraint(equalTo: view.centerYAnchor),
                                     stack.widthAnchor.constraint(equalTo: view.widthAnchor, multiplier: 0.85)])
        Task { @MainActor in
            guard let raw = await extract(), let parsed = TokenURL.parse(raw) else { statusLabel.text = String(localized: "未找到有效的 http/https 链接。"); return }
            pendingURL = raw
            statusLabel.text = String(localized: "保存来自 \(String(describing: URL(string: parsed.baseURL)?.host ?? "DSH")) 的连接？凭据将加密存入本机收件箱，下次打开 DSH Connect 时确认导入。")
            saveButton.isEnabled = true
        }
    }
    private func extract() async -> String? {
        for item in extensionContext?.inputItems as? [NSExtensionItem] ?? [] {
            for provider in item.attachments ?? [] {
                for type in [UTType.url.identifier, UTType.plainText.identifier] where provider.hasItemConformingToTypeIdentifier(type) {
                    if let item = try? await provider.loadItem(forTypeIdentifier: type) {
                        if let url = item as? URL { return url.absoluteString }
                        if let text = item as? String { return text }
                    }
                }
            }
        }
        return nil
    }
    @objc private func save() {
        guard let pendingURL else { return }
        do {
            try ShareInbox.enqueue(pendingURL)
            self.pendingURL = nil; saveButton.isEnabled = false
            statusLabel.text = String(localized: "已加密保存。下次打开 DSH Connect 即可导入。")
        } catch { statusLabel.text = String(localized: "保存失败。请先打开并解锁 DSH Connect 完成初始化，再重新分享。") }
    }
    @objc private func close() { extensionContext?.completeRequest(returningItems: nil) }
}
