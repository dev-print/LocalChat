import Foundation
import Network

struct DiscoveredHost: Identifiable, Hashable {
    let id: String
    let name: String
    let ip: String
    let webPort: Int

    var urlString: String {
        "http://\(ip):\(webPort)"
    }
}

final class HostBrowser: ObservableObject {
    @Published var hosts: [DiscoveredHost] = []
    @Published var isSearching: Bool = false

    private var browser: NWBrowser?
    private var activeConnections: [NWConnection] = []
    private let queue = DispatchQueue(label: "com.the2use.localchat.bonjour")
    private let webPort = 8080

    func start() {
        stop()
        let descriptor = NWBrowser.Descriptor.bonjour(type: "_localchat._tcp", domain: nil)
        let params = NWParameters()
        let newBrowser = NWBrowser(for: descriptor, using: params)

        newBrowser.stateUpdateHandler = { [weak self] state in
            DispatchQueue.main.async {
                switch state {
                case .ready:
                    self?.isSearching = true
                case .failed, .cancelled:
                    self?.isSearching = false
                default:
                    break
                }
            }
        }

        newBrowser.browseResultsChangedHandler = { [weak self] results, _ in
            self?.resolveResults(results)
        }

        browser = newBrowser
        newBrowser.start(queue: queue)
    }

    func stop() {
        browser?.cancel()
        browser = nil
        activeConnections.forEach { $0.cancel() }
        activeConnections.removeAll()
        DispatchQueue.main.async {
            self.isSearching = false
        }
    }

    private func resolveResults(_ results: Set<NWBrowser.Result>) {
        activeConnections.forEach { $0.cancel() }
        activeConnections.removeAll()

        let currentIds = Set(results.compactMap { serviceName(from: $0.endpoint) })
        DispatchQueue.main.async {
            self.hosts.removeAll { !currentIds.contains($0.id) }
        }

        for result in results {
            guard let name = serviceName(from: result.endpoint) else { continue }
            let conn = NWConnection(to: result.endpoint, using: .tcp)
            activeConnections.append(conn)

            conn.stateUpdateHandler = { [weak self, weak conn] state in
                guard let self = self, let conn = conn else { return }
                if case .ready = state {
                    if let ip = self.extractIPv4(from: conn.currentPath?.remoteEndpoint) {
                        let friendly = self.prettifyServiceName(name)
                        let host = DiscoveredHost(id: name, name: friendly, ip: ip, webPort: self.webPort)
                        DispatchQueue.main.async {
                            if let idx = self.hosts.firstIndex(where: { $0.id == host.id }) {
                                self.hosts[idx] = host
                            } else {
                                self.hosts.append(host)
                            }
                        }
                    }
                    conn.cancel()
                } else if case .failed = state {
                    conn.cancel()
                }
            }
            conn.start(queue: queue)
        }
    }

    private func serviceName(from endpoint: NWEndpoint) -> String? {
        if case .service(let name, _, _, _) = endpoint {
            return name
        }
        return nil
    }

    private func extractIPv4(from endpoint: NWEndpoint?) -> String? {
        guard case .hostPort(let host, _) = endpoint else { return nil }
        let raw: String
        switch host {
        case .ipv4(let addr):
            raw = "\(addr)"
        case .ipv6(let addr):
            raw = "\(addr)"
        case .name(let name, _):
            raw = name
        @unknown default:
            return nil
        }
        // Strip interface zone suffix like "%en0"
        let clean = raw.components(separatedBy: "%").first ?? raw
        return clean.isEmpty ? nil : clean
    }

    private func prettifyServiceName(_ raw: String) -> String {
        var name = raw
        if name.hasPrefix("LocalChat-") {
            name = String(name.dropFirst("LocalChat-".count))
        }
        if let dash = name.lastIndex(of: "-") {
            let suffix = name[name.index(after: dash)...]
            if suffix.count == 6 {
                name = String(name[..<dash])
            }
        }
        return name.isEmpty ? "LocalChat Host" : name
    }
}
