package app.kite

/**
 * V2 A1 Part 2: on-device AI is iPhone-only in this slice. Android honestly reports no bridge;
 * shared code degrades to deterministic standard search. No cloud fallback is ever substituted.
 */
actual val kiteAiBridge: KiteAiBridge? = null
