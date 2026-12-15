package app.kite

/**
 * Stage I Checkpoint 2: iOS holder for the Swift Keychain store
 * (`App/Sources/FuelKeychainBridge.swift`), registered once by the iPhone app at launch
 * exactly like the AI host bridge. Absent store = honestly no keys configured.
 */
object FuelNativeCredentialBridges {
    /** Set by the iPhone app's Swift side at launch. */
    var store: FuelNativeCredentialStore? = null
}

actual val fuelCredentialBridge: FuelCredentialBridge =
    FuelNativeCredentialBridge { FuelNativeCredentialBridges.store }
