import UIKit
import UniformTypeIdentifiers

/// EUC Planet in the share sheet: a place shared from a map app or a browser,
/// as Android takes it on a Share intent (MainActivity.consumeShareIntent).
///
/// iOS does not let an extension open its app, so what was shared is kept in
/// the app group and the rider is told to open EUC Planet. The app reads it
/// there each time it comes to the front (IosSharedPlaces), through the same
/// parser Android uses, and the route builder opens with the place. A second
/// share before that replaces the first, as on Android.
final class ShareViewController: UIViewController {
    static let group = "group.com.eried.eucplanet.ios"
    static let file = "shared-place.txt"

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .systemBackground
        // Reading what was shared can take a moment: say something is happening.
        let spinner = UIActivityIndicatorView(style: .large)
        spinner.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(spinner)
        NSLayoutConstraint.activate([
            spinner.centerXAnchor.constraint(equalTo: view.centerXAnchor),
            spinner.centerYAnchor.constraint(equalTo: view.centerYAnchor),
        ])
        spinner.startAnimating()
        Task { @MainActor in
            let text = await collect()
            spinner.removeFromSuperview()
            if text.isEmpty || !keep(text) {
                close()
                return
            }
            showSent()
        }
    }

    /// The shared links and text, one per line, links first.
    private func collect() async -> String {
        var links: [String] = []
        var texts: [String] = []
        let items = extensionContext?.inputItems as? [NSExtensionItem] ?? []
        for item in items {
            if let t = item.attributedContentText?.string, !t.isEmpty { texts.append(t) }
            for provider in item.attachments ?? [] {
                if provider.hasItemConformingToTypeIdentifier(UTType.url.identifier),
                   let url = await load(provider, UTType.url) as? URL, !url.isFileURL {
                    links.append(url.absoluteString)
                } else if provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier),
                          let t = await load(provider, UTType.plainText) as? String {
                    texts.append(t)
                }
            }
        }
        var seen = Set<String>()
        return (links + texts)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty && seen.insert($0).inserted }
            .joined(separator: "\n")
    }

    private func load(_ provider: NSItemProvider, _ type: UTType) async -> NSSecureCoding? {
        await withCheckedContinuation { done in
            provider.loadItem(forTypeIdentifier: type.identifier, options: nil) { item, _ in
                done.resume(returning: item)
            }
        }
    }

    private func keep(_ text: String) -> Bool {
        guard let dir = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: Self.group) else {
            return false
        }
        do {
            try text.write(to: dir.appendingPathComponent(Self.file), atomically: true, encoding: .utf8)
            return true
        } catch {
            return false
        }
    }

    private func showSent() {
        let bar = UINavigationBar()
        let navItem = UINavigationItem()
        navItem.rightBarButtonItem = UIBarButtonItem(
            barButtonSystemItem: .done, target: self, action: #selector(done))
        bar.setItems([navItem], animated: false)

        let icon = UIImageView(image: UIImage(systemName: "checkmark.circle.fill"))
        icon.tintColor = .systemGreen
        icon.contentMode = .scaleAspectFit
        icon.heightAnchor.constraint(equalToConstant: 56).isActive = true

        let title = UILabel()
        title.text = NSLocalizedString("ShareSentTitle", comment: "")
        title.font = .preferredFont(forTextStyle: .title2)
        title.textColor = .label
        title.textAlignment = .center
        title.numberOfLines = 0

        let body = UILabel()
        body.text = NSLocalizedString("ShareSentBody", comment: "")
        body.font = .preferredFont(forTextStyle: .body)
        body.textColor = .secondaryLabel
        body.textAlignment = .center
        body.numberOfLines = 0

        let stack = UIStackView(arrangedSubviews: [icon, title, body])
        stack.axis = .vertical
        stack.spacing = 12
        stack.alignment = .fill

        for v in [bar, stack] as [UIView] {
            v.translatesAutoresizingMaskIntoConstraints = false
            view.addSubview(v)
        }
        NSLayoutConstraint.activate([
            bar.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor),
            bar.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            bar.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            stack.centerYAnchor.constraint(equalTo: view.centerYAnchor),
            stack.leadingAnchor.constraint(equalTo: view.layoutMarginsGuide.leadingAnchor, constant: 16),
            stack.trailingAnchor.constraint(equalTo: view.layoutMarginsGuide.trailingAnchor, constant: -16),
        ])
    }

    @objc private func done() { close() }

    private func close() {
        extensionContext?.completeRequest(returningItems: nil)
    }
}
