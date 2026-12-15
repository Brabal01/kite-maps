package app.kite

import app.kite.core.FuelCredentialProvider

/**
 * Stage I Checkpoint 2: user-configured fuel-provider API keys (MapaPump, HERE, TomTom).
 * Secrets live ONLY in the platform secure store (iOS Keychain) — never in UserDefaults,
 * never in a URL/query string, never in logs, never hardcoded. [FuelNativeCredentialBridge]
 * adapts the bridge to the pure-core [FuelCredentialProvider] the adapters consume.
 */
interface FuelCredentialBridge {
    fun getCredential(providerId: String): String?
    fun setCredential(providerId: String, secret: String)
    fun deleteCredential(providerId: String)
}

/** Primitive native store seam (Swift Keychain on iOS; in-memory elsewhere). */
interface FuelNativeCredentialStore {
    fun get(account: String): String?
    fun set(account: String, value: String)
    fun delete(account: String)
}

/** Non-persistent fallback store (previews/Android stub): process-lifetime secrets only. */
class InMemoryFuelCredentialStore : FuelNativeCredentialStore {
    private val values = mutableMapOf<String, String>()
    override fun get(account: String): String? = values[account]
    override fun set(account: String, value: String) { values[account] = value }
    override fun delete(account: String) { values.remove(account) }
}

/**
 * Bridges the native secure store into both the settings UI ([FuelCredentialBridge]) and
 * the pure-core adapters ([FuelCredentialProvider]). A missing native store reads as
 * "no key configured" — adapters then report REQUIRES_CREDENTIALS honestly.
 */
class FuelNativeCredentialBridge(
    private val nativeStore: () -> FuelNativeCredentialStore?,
) : FuelCredentialBridge, FuelCredentialProvider {

    override fun getCredential(providerId: String): String? =
        nativeStore()?.get(providerId)

    override fun setCredential(providerId: String, secret: String) {
        nativeStore()?.set(providerId, secret)
    }

    override fun deleteCredential(providerId: String) {
        nativeStore()?.delete(providerId)
    }

    override fun credentialFor(providerId: String): String? = getCredential(providerId)
}

/** The platform credential bridge (iOS Keychain; in-memory stub on Android). */
expect val fuelCredentialBridge: FuelCredentialBridge
