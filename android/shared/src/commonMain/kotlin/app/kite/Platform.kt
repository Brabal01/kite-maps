package app.kite

// What each phone does its own way, behind one shape the shared app uses. The Android versions are
// in androidMain, the iPhone ones in iosMain; everything else in Kite is the same code on both.

/** Small saved values (settings), in SharedPreferences on Android and UserDefaults on iPhone. */
expect class PrefStore(name: String) {
    fun contains(key: String): Boolean
    fun getString(key: String): String?
    fun getBoolean(key: String, def: Boolean): Boolean
    fun getInt(key: String, def: Int): Int
    fun getStringSet(key: String): Set<String>?
    fun putString(key: String, value: String?)
    fun putBoolean(key: String, value: Boolean)
    fun putInt(key: String, value: Int)
    fun putStringSet(key: String, value: Set<String>)
    fun remove(key: String)
}

/** Milliseconds from the phone's running timer (not its clock): for how old something is. */
expect fun elapsedRealtime(): Long

/** A folder for files Kite can rebuild (cached roads, cameras...). */
expect fun cacheDir(): String

/** A line in the phone's log (logcat on Android, the console on iPhone). */
expect fun klog(tag: String, message: String)

/** The phone's country, like "GB". */
expect fun systemCountry(): String

/** The phone's preferred language code, like "cs" or "en". */
expect fun systemLanguage(): String

/** Which phone this is. */
expect val isIos: Boolean

/** True in a debug build; used to keep diagnostic feed counts out of release logs. */
expect val isDebugBuild: Boolean

/** The phone's Reduce Motion / remove-animations accessibility setting. */
expect fun reduceMotionEnabled(): Boolean

/** The phone's Reduce Transparency accessibility setting (surfaces go opaque when on). */
expect fun reduceTransparencyEnabled(): Boolean

/** A short buzz: a tick for a tap on the map, or a longer one for a long press. */
expect fun haptic(long: Boolean = false)

/** The screen stays on while driving. */
expect fun keepScreenOn(on: Boolean)

/** The phone's own parts (the iPhone keyboard, the clock at the top) in Kite's light or dark look. */
expect fun matchSystemLook(dark: Boolean)

/** Things Kite hands to the rest of the phone: links, sharing, the clipboard, Settings. */
expect object Phone {
    /** Opens a link in whatever app handles it (browser, dialer, another maps app). */
    fun open(url: String)
    fun share(text: String)
    /** Shares a file Kite made (the diagnostics report). */
    fun shareFile(path: String, mime: String, title: String)
    fun copy(text: String)
    /** Whether something text-like was copied, without reading it (so the phone shows no paste notice). */
    fun hasCopiedText(): Boolean
    fun paste(): String?
    /** The phone's own Location settings (location turned off for the whole phone). */
    fun openLocationSettings()
    /** "0.8.0 (80)". */
    val appVersion: String
    val appId: String
    /** "Google Pixel 10 Pro, Android 16" / "iPhone, iOS 26.1". */
    val deviceName: String
}

/** Times and numbers the way the phone is set to show them (12 or 24 hour clock, separators). */
expect object LocalFormat {
    fun time(epochMillis: Long): String
    fun dateTime(epochMillis: Long): String
    fun count(n: Int): String
    /** "AM", "PM" in the phone's language. */
    val amPm: List<String>
    val is24Hour: Boolean
}

/** Why voice search ended without words, so the UI can explain it instead of failing silently. */
enum class VoiceIssue {
    /** Microphone or speech-recognition permission was denied (including "don't ask again"). */
    DENIED,
    /** A parental-controls / device-management restriction blocks speech recognition. */
    RESTRICTED,
    /** No recognizer is installed or the service cannot start on this phone. */
    UNAVAILABLE,
    /** The recognizer started but failed. */
    FAILED,
}

/** What voice search heard, or [issue] when it stopped without text. */
data class VoiceResult(val text: String? = null, val issue: VoiceIssue? = null) {
    val heard: Boolean get() = !text.isNullOrBlank()
}

/**
 * Search by voice. Gives back what was heard; when it stops without words it also says why
 * (permission, restriction, no recognizer) so the search bar can offer Settings instead of
 * silently doing nothing. Cancelling is a plain [VoiceResult] with no issue.
 */
expect object Dictation {
    fun available(): Boolean
    fun listen(onResult: (VoiceResult) -> Unit)
    fun stop()
}

/** Degrees to radians. */
fun toRadians(deg: Double): Double = deg * kotlin.math.PI / 180.0

/** A folder for files Kite keeps (police history...); not cleared by the phone. */
expect fun filesDir(): String

/** H6: contextual notification-permission request used by onboarding. */
expect object NotificationPermission {
    fun request(onResult: (Boolean) -> Unit)
}

/** Official Google Places API key configured for iOS Places UI Kit, or null if not supplied. */
expect val googlePlacesApiKey: String?

/** Whether the official Google Places UI Kit map layer (not only search) is linked and authorised. */
expect val googlePlacesMapLayerAvailable: Boolean

/** Whether the native Apple Maps (MKMapView) renderer is available on this platform. */
expect val appleMapsAvailable: Boolean
