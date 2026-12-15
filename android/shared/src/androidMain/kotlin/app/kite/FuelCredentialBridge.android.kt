package app.kite

/**
 * Android has no Keychain equivalent wired yet (Checkpoint 2 targets iOS): keys live in
 * process memory only and never persist. The iOS build's Keychain bridge is authoritative.
 */
private object InMemoryFuelCredentialStoreRef {
    val store = InMemoryFuelCredentialStore()
}

actual val fuelCredentialBridge: FuelCredentialBridge =
    FuelNativeCredentialBridge { InMemoryFuelCredentialStoreRef.store }
