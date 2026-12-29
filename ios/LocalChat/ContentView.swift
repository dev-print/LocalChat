import SwiftUI

struct ContentView: View {
    @StateObject private var browser = HostBrowser()
    @AppStorage("localchat_last_url") private var savedURLString: String = ""
    @State private var activeURL: URL?
    @State private var manualInput: String = ""
    @State private var reloadToken: Int = 0
    @State private var showSwitchAlert: Bool = false

    var body: some View {
        Group {
            if let url = activeURL {
                ZStack(alignment: .bottomTrailing) {
                    WebChatView(url: url, reloadToken: reloadToken)
                        .ignoresSafeArea(edges: .bottom)

                    Button {
                        showSwitchAlert = true
                    } label: {
                        Image(systemName: "wifi")
                            .font(.system(size: 14, weight: .semibold))
                            .foregroundColor(.white)
                            .frame(width: 34, height: 34)
                            .background(Color(red: 0.31, green: 0.27, blue: 0.90).opacity(0.9))
                            .clipShape(Circle())
                            .shadow(radius: 3)
                    }
                    .padding(.trailing, 12)
                    .padding(.bottom, 68)
                }
                .alert("LocalChat Host", isPresented: $showSwitchAlert) {
                    Button("Reload") {
                        reloadToken += 1
                    }
                    Button("Switch Host") {
                        activeURL = nil
                        browser.start()
                    }
                    Button("Cancel", role: .cancel) {}
                } message: {
                    Text(url.absoluteString)
                }
            } else {
                connectView
            }
        }
        .onAppear {
            if manualInput.isEmpty && !savedURLString.isEmpty {
                manualInput = savedURLString
            }
            browser.start()
        }
        .onDisappear {
            browser.stop()
        }
    }

    private var connectView: some View {
        NavigationView {
            List {
                if !savedURLString.isEmpty, let lastURL = URL(string: savedURLString) {
                    Section(header: Text("Recent Host")) {
                        Button {
                            connect(to: lastURL)
                        } label: {
                            HStack {
                                Image(systemName: "clock.arrow.circlepath")
                                    .foregroundColor(.accentColor)
                                VStack(alignment: .leading) {
                                    Text("Reconnect")
                                        .font(.headline)
                                    Text(savedURLString)
                                        .font(.caption)
                                        .foregroundColor(.secondary)
                                }
                            }
                        }
                    }
                }

                Section(header: HStack {
                    Text("Nearby Devices")
                    Spacer()
                    if browser.isSearching {
                        ProgressView()
                            .scaleEffect(0.75)
                    }
                }) {
                    if browser.hosts.isEmpty {
                        Text("Open LocalChat on your Android phone on the same Wi-Fi network.")
                            .font(.subheadline)
                            .foregroundColor(.secondary)
                    } else {
                        ForEach(browser.hosts) { host in
                            Button {
                                if let url = URL(string: host.urlString) {
                                    connect(to: url)
                                }
                            } label: {
                                HStack {
                                    Image(systemName: "iphone.radiowaves.left.and.right")
                                        .foregroundColor(Color(red: 0.31, green: 0.27, blue: 0.90))
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(host.name)
                                            .font(.headline)
                                            .foregroundColor(.primary)
                                        Text(host.urlString)
                                            .font(.caption)
                                            .foregroundColor(.secondary)
                                    }
                                    Spacer()
                                    Text("Connect")
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundColor(Color(red: 0.31, green: 0.27, blue: 0.90))
                                }
                            }
                        }
                    }
                }

                Section(header: Text("Connect by IP / URL")) {
                    TextField("192.168.1.42:8080", text: $manualInput)
                        .keyboardType(.URL)
                        .autocapitalization(.none)
                        .disableAutocorrection(true)

                    Button {
                        if let url = normalizeURL(manualInput) {
                            connect(to: url)
                        }
                    } label: {
                        HStack {
                            Spacer()
                            Text("Open LocalChat")
                                .fontWeight(.semibold)
                            Spacer()
                        }
                    }
                    .disabled(normalizeURL(manualInput) == nil)
                }
            }
            .navigationTitle("LocalChat")
            .toolbar {
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button {
                        browser.start()
                    } label: {
                        Image(systemName: "arrow.clockwise")
                    }
                }
            }
        }
        .navigationViewStyle(StackNavigationViewStyle())
    }

    private func connect(to url: URL) {
        savedURLString = url.absoluteString
        activeURL = url
        browser.stop()
    }

    private func normalizeURL(_ input: String) -> URL? {
        var trimmed = input.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty { return nil }
        if !trimmed.lowercased().hasPrefix("http://") && !trimmed.lowercased().hasPrefix("https://") {
            trimmed = "http://" + trimmed
        }
        if let components = URLComponents(string: trimmed), components.host != nil {
            if components.port == nil && !trimmed.lowercased().hasPrefix("https://") {
                var updated = components
                updated.port = 8080
                return updated.url
            }
            return components.url
        }
        return nil
    }
}
