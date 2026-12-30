import Foundation
import Security

public struct ServerConfig: Hashable, Sendable {
    public let baseURL: URL
    public let apiKey: String

    public init(baseURL: URL, apiKey: String) {
        self.baseURL = baseURL
        self.apiKey = apiKey
    }

    /// Accepts `https://…` and `http://…` (local network, for development), without a trailing `/api`.
    public static func parseURL(_ string: String) -> URL? {
        var trimmed = string.trimmingCharacters(in: .whitespacesAndNewlines)
        while trimmed.hasSuffix("/") { trimmed.removeLast() }
        guard let url = URL(string: trimmed),
              let scheme = url.scheme?.lowercased(), scheme == "https" || scheme == "http",
              url.host() != nil
        else { return nil }
        return url
    }

    /// The dashboard's QR code (`/connect`): `koun://setup?url=<server>&key=<API key>`.
    public init?(setupLink: URL) {
        guard setupLink.scheme == "koun", setupLink.host() == "setup",
              let items = URLComponents(url: setupLink, resolvingAgainstBaseURL: false)?.queryItems,
              let baseURL = items.first(where: { $0.name == "url" })?.value.flatMap(Self.parseURL),
              let apiKey = items.first(where: { $0.name == "key" })?.value, !apiKey.isEmpty
        else { return nil }
        self.init(baseURL: baseURL, apiKey: apiKey)
    }

    public func url(_ path: String, query: [URLQueryItem] = []) -> URL {
        let url = baseURL.appending(path: path)
        return query.isEmpty ? url : url.appending(queryItems: query)
    }
}

/// The server URL lives in the user defaults, the API key in the Keychain. Neither is in the repository.
public struct ServerConfigStore: Sendable {
    private let defaultsKey = "server_url"
    private let service = "koun"
    private let account = "api_key"

    public init() {}

    public func load() -> ServerConfig? {
        guard let string = UserDefaults.standard.string(forKey: defaultsKey),
              let url = ServerConfig.parseURL(string),
              let key = readKey(), !key.isEmpty
        else { return nil }
        return ServerConfig(baseURL: url, apiKey: key)
    }

    public var savedURL: String? { UserDefaults.standard.string(forKey: defaultsKey) }
    public var hasKey: Bool { readKey()?.isEmpty == false }

    public func save(url: URL, apiKey: String?) throws {
        UserDefaults.standard.set(url.absoluteString, forKey: defaultsKey)
        if let apiKey { try writeKey(apiKey) }
    }

    private var query: [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: service,
         kSecAttrAccount as String: account]
    }

    private func readKey() -> String? {
        var query = query
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: AnyObject?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess,
              let data = result as? Data
        else { return nil }
        return String(data: data, encoding: .utf8)
    }

    private func writeKey(_ key: String) throws {
        SecItemDelete(query as CFDictionary)
        var item = query
        item[kSecValueData as String] = Data(key.utf8)
        // Uploads are scheduled in the background, possibly while the phone is locked.
        item[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        let status = SecItemAdd(item as CFDictionary, nil)
        guard status == errSecSuccess else {
            throw NSError(domain: NSOSStatusErrorDomain, code: Int(status))
        }
    }
}
