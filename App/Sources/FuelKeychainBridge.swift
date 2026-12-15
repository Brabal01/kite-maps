import Foundation
import Security
import KiteShared

/**
 * Stage I Checkpoint 2: iOS Keychain store for user-configured fuel-provider API keys
 * (MapaPump, HERE, TomTom). Registered once at launch by KiteApp, exactly like the AI
 * host bridge. Secrets live ONLY here: never UserDefaults, never a query string, never
 * logged. `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly` keeps keys device-bound and
 * unavailable before first unlock.
 */
final class FuelKeychainBridge: NSObject, FuelNativeCredentialStore {

    private let service = "app.kite.maps.fuel.credentials"

    private func baseQuery(account: String) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
    }

    func get(account: String) -> String? {
        var query = baseQuery(account: account)
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        guard status == errSecSuccess, let data = item as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    func set(account: String, value: String) {
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, let data = trimmed.data(using: .utf8) else {
            delete(account: account)
            return
        }
        let query = baseQuery(account: account)
        let attributes: [String: Any] = [kSecValueData as String: data]
        let updateStatus = SecItemUpdate(query as CFDictionary, attributes as CFDictionary)
        if updateStatus == errSecItemNotFound {
            var addQuery = query
            addQuery[kSecValueData as String] = data
            addQuery[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            _ = SecItemAdd(addQuery as CFDictionary, nil)
        }
    }

    func delete(account: String) {
        _ = SecItemDelete(baseQuery(account: account) as CFDictionary)
    }
}
