import Foundation
import KiteShared
import MapKit
import CoreLocation
import QuartzCore
import UIKit

/**
 * Native Apple Maps (MKMapView) renderer for Nova Maps Aurora on Kite.
 * Single long-lived MKMapView per active renderer session; zero duplicate CoreLocation subscriptions
 * (user dot and nav arrow are driven from Kite's shared LocationService).
 */
final class AppleMapHostBridge: NSObject, AppleMapBridge {
    func createController(callbacks: any AppleMapCallbacks) -> any AppleMapController {
        AppleMapHostController(callbacks: callbacks)
    }
}

private final class AuroraAnnotation: NSObject, MKAnnotation {
    dynamic var coordinate: CLLocationCoordinate2D
    var title: String?
    var subtitle: String?
    let pinId: String
    var kind: String
    var colorHex: Int64
    var isSelectedPin: Bool
    var stale: Bool = false
    var bearing: Double = 0.0
    var coneOpacity: Double = 0.0

    init(
        pinId: String,
        coordinate: CLLocationCoordinate2D,
        title: String?,
        subtitle: String?,
        kind: String,
        colorHex: Int64,
        isSelectedPin: Bool,
        stale: Bool = false,
        bearing: Double = 0.0
    ) {
        self.pinId = pinId
        self.coordinate = coordinate
        self.title = title
        self.subtitle = subtitle
        self.kind = kind
        self.colorHex = colorHex
        self.isSelectedPin = isSelectedPin
        self.stale = stale
        self.bearing = bearing
        super.init()
    }
}

private final class AuroraPolyline: MKPolyline {
    var lineId: String = ""
    var colorHex: Int64 = 0x007AFF
    var baseWidth: CGFloat = 6.2
    var lineWidth: CGFloat = 6.2
    var lineAlpha: CGFloat = 1.0
    var isDashed: Bool = false
    var isDotted: Bool = false
    var isAlternative: Bool = false
    var routeIndex: Int32 = -1
    var revision: Int64 = 0
    /// E1 geometry-only identity (separate from paint revision): equal values mean the
    /// exact same vertices, so a severity-only change repaints in place without detaching.
    var geometryRevision: Int64 = 0
    /// F3 corridor band offset baked into the coordinates by the shared contract
    /// (MapKit strokes have no native line-offset); kept for identity/diagnostics.
    var offsetPt: Double = 0
    var trimStart: CGFloat = 0
    var trimEnd: CGFloat = 1

    private func unitLocation(_ vertex: Double) -> CGFloat {
        guard vertex.isFinite, vertex > 0 else { return 0 }
        guard vertex < Double(pointCount - 1) else { return 1 }
        let index = Int(vertex)
        let a = location(atPointIndex: index)
        let b = location(atPointIndex: index + 1)
        return a + (b - a) * CGFloat(vertex - Double(index))
    }

    func trim(to item: MapPolylineItem, renderer: MKPolylineRenderer? = nil) {
        let start = unitLocation(item.startVertex)
        let end: CGFloat = item.endVertex < 0 ? 1 : unitLocation(item.endVertex)
        guard start != trimStart || end != trimEnd else { return }
        trimStart = start
        trimEnd = end
        renderer?.strokeStart = start
        renderer?.strokeEnd = end
    }
}

/**
 * Draw role mirrored one-to-one from `MapOverlayPlanner` in `:core`. Ranks are the complete owned
 * draw order: base network lines, alternatives, driven part, the one active route, traffic spans,
 * maneuver highlight, measurement. Foreign overlays are never reordered.
 */
private enum AuroraLineRole: Int {
    case baseCasing = -10
    case base = 0
    case alternative = 10
    case drivenCasing = 19
    case driven = 20
    case activeRouteCasing = 29
    case activeRoute = 30
    case trafficCasing = 39
    case traffic = 40
    case maneuverCasing = 49
    case maneuver = 50
    case measure = 60
}

private func auroraLineRole(_ id: String) -> AuroraLineRole {
    if id.hasPrefix("casing:route-main-") { return .activeRouteCasing }
    if id == "casing:route-done" { return .drivenCasing }
    if id == "casing:preview-highlight" { return .maneuverCasing }
    if id.hasPrefix("casing:traffic-") { return .trafficCasing }
    if id.hasPrefix("casing:") { return .baseCasing }
    if id.hasPrefix("route-main-") { return .activeRoute }
    if id == "preview-highlight" { return .maneuver }
    if id.hasPrefix("traffic-") { return .traffic }
    if id == "route-done" { return .driven }
    if id.hasPrefix("alt-") || id == "faster-offer" { return .alternative }
    if id == "measure-line" { return .measure }
    return .base
}

/**
 * Swift mirror of `MapOverlayPlanner.normalize`:
 * 1. blank id, invalid coordinate or fewer than two points is not drawable;
 * 2. duplicate ids keep the highest revision, then the later snapshot entry;
 * 3. only one active route survives (highest revision, then later entry);
 * 4. lines sort by role rank, stable inside a role.
 *
 * The shared Kotlin snapshot already applies the same rules; this native pass is a second guard so a
 * late or malformed snapshot can never reach an index-based overlay operation.
 */
private func polylineTrustKey(_ item: MapPolylineItem) -> String {
    "\(item.id)|\(item.revision)|\(polylineStyleKey(item))|\(item.coords.count)"
}

private func normalizedOverlayItems(
    _ items: [MapPolylineItem],
    trustedCoordinateKeys: Set<String> = []
) -> [MapPolylineItem] {
    var chosen: [String: (index: Int, item: MapPolylineItem)] = [:]
    for (index, item) in items.enumerated() {
        // Kotlin's isNotBlank(): whitespace-only ids are not stable identities.
        guard !item.id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              item.coords.count >= 2 else { continue }
        // An unchanged overlay already had these exact vertices accepted by MapKit. Only a new or
        // replaced item pays the O(vertices) CLLocationCoordinate2DIsValid scan.
        if !trustedCoordinateKeys.contains(polylineTrustKey(item)) {
            let valid = item.coords.allSatisfy {
                let coord = CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lng)
                return CLLocationCoordinate2DIsValid(coord)
            }
            guard valid else { continue }
        }
        if let previous = chosen[item.id] {
            if item.revision > previous.item.revision ||
                (item.revision == previous.item.revision && index >= previous.index) {
                chosen[item.id] = (index, item)
            }
        } else {
            chosen[item.id] = (index, item)
        }
    }

    let active = chosen.values.filter { auroraLineRole($0.item.id) == .activeRoute }
    var keptActive: (index: Int, item: MapPolylineItem)? = nil
    if active.count > 1 {
        keptActive = active.sorted {
            if $0.item.revision != $1.item.revision { return $0.item.revision > $1.item.revision }
            return $0.index > $1.index
        }.first
    }

    return chosen.values
        .filter { entry in
            guard let keptActive = keptActive else { return true }
            return auroraLineRole(entry.item.id) != .activeRoute || entry.index == keptActive.index
        }
        .sorted { lhs, rhs in
            let l = auroraLineRole(lhs.item.id).rawValue
            let r = auroraLineRole(rhs.item.id).rawValue
            if l != r { return l < r }
            return lhs.index < rhs.index
        }
        .map { $0.item }
}

private func polylineStyleKey(_ item: MapPolylineItem) -> String {
    "\(item.revision)|\(item.colorHex)|\(item.width)|\(item.dashed)|\(item.dotted)|\(item.isAlternative)|\(item.alpha)|\(item.routeIndex)|\(item.offsetPt)"
}

/** Ordered identity of the whole desired owned-polyline set, cheap to compare every snapshot. */
private func polylineSignature(_ items: [MapPolylineItem]) -> String {
    items.map {
        "\($0.id)\u{1F}\($0.revision)\u{1F}\($0.coords.count)\u{1F}\(polylineStyleKey($0))|\($0.startVertex)|\($0.endVertex)"
    }.joined(separator: "\u{1E}")
}

private final class AppleMapHostController: NSObject, AppleMapController, MKMapViewDelegate, UIGestureRecognizerDelegate {
    let mapView: MKMapView
    private let callbacks: any AppleMapCallbacks

    private var lastDark: Bool?
    private var lastSatellite: Bool?
    private var lastSatelliteLabels: Bool?
    private var lastRealisticTerrain: Bool?
    private var lastMutedBasemap: Bool?
    private var lastTraffic: Bool?
    private var lastApplePoi: Bool?
    private var lastHideAppleTransit: Bool?
    private var lastNavigating: Bool?
    private var lastSnapshot: MapRenderSnapshot?
    /** MapKit may drop overlays/annotations after a preferredConfiguration change; re-assert once. */
    private var overlayReassert: DispatchWorkItem?
    /** One controlled owned-overlay rebuild for a real configuration change, never for a GPS tick. */
    private var needsOverlayRebuild = false
    /** Fast path for unchanged dense MHD snapshots: skip re-scanning the whole .aboveLabels level. */
    private var lastVerifiedOverlayOrderKey: String?
    private var overlayOrderDirty = true
    /**
     * Set when a basemap/theme/satellite/navigation configuration change could make MapKit drop
     * static overlays. Checked by updatePolylines' fast path and cleared ONLY by the scheduled
     * reassert pass (never by updatePolylines' own overlayOrderDirty reset).
     */
    private var forceReassertOverlays = false
    /** A destroyed host must ignore every queued snapshot/camera mutation. */
    private var isDestroyed = false
    /** Native glyphs are pure functions of kind/colour/label/appearance, never per-frame images. */
    private var transitImageCache: [String: UIImage] = [:]
    /** Monotonic snapshot ticket: a late value cannot overwrite a newer configuration or route. */
    private var appliedSnapshotGeneration: Int64 = -1
    private var lastOverlayDebug = ""
    private var lastSignalDebug = ""
    /** Last zoom at which native route widths were recomputed; small jitter never redraws. */
    private var lastRouteWidthZoom: Double = -1
    /** J Block C2: transit network widths recompute only on coarse zoom steps (see updateRouteWidthsIfNeeded). */
    private var lastTransitWidthZoom: Double = -1
    /** The one in-flight native map-item lookup; a newer POI tap cancels the older answer. */
    private var mapItemRequest: MKMapItemRequest?
    private var mapItemRequestToken = 0
    /**
     * Empirical MapKit projection scale by pitch bucket. MapKit does not expose its real vertical
     * FOV; the 30° model was 1.5× too shallow on the iPhone 14 frame that put the puck behind the
     * collapsed panel. Calibration is per device/renderer and reused from the next camera set.
     */
    private var cameraShiftScaleByPitch: [Int: Double] = [:]
    private var userAnnotation: AuroraAnnotation?
    private var navPuckAnnotation: AuroraAnnotation?
    /** H3: cached marker identity (style + dark + satellite) so a setting change refreshes both pucks. */
    private var currentMarkerKey = ""
    /** Cached icon identities so GPS/glide ticks move markers without re-rendering images. */
    private var navPuckMarkerKey = ""
    private var userDotRenderKey = ""
    /** Overlays by stable id; only changed revisions are replaced, so a GPS tick never wipes the route. */
    private var renderedPolylines: [String: AuroraPolyline] = [:]
    /** Geometry revision + paint signature. A style-only change must rebuild the overlay too. */
    private var renderedPolylineStyle: [String: String] = [:]
    /** Ordered id/revision/style identity of the last applied polyline snapshot. */
    private var lastAppliedPolylineSignature: String?
    private var renderedPinAnnotations: [String: AuroraAnnotation] = [:]
    private var renderedPinSignatures: [String: String] = [:]
    /** Typed signals have their own annotations: Places, cameras or search never rebuild this set. */
    private var renderedSignalAnnotations: [String: AuroraAnnotation] = [:]
    private var renderedSignalSignatures: [String: String] = [:]
    /** Sequential measurement: the next tap on the map or a pin is B, not a place selection. */
    private var measureMode = false
    /** Debounced "camera settled" callback: follow ticks are individual camera sets, not idles. */
    private var idleWork: DispatchWorkItem?
    /** The release of a long press is still a tap in MapKit's recognizer graph; drop that one. */
    private var tapBlockedUntil: CFTimeInterval = 0
    private var lastLongPressAt: CFTimeInterval = 0
    private var lastLongPressCoordinate: CLLocationCoordinate2D?
    /**
     * One resolved MKMarker glyph per semantic key. Reusing the UIImage keeps a GPS tick, a pin
     * move or a category switch from constructing system images on every snapshot update.
     */
    private var markerGlyphCache: [String: UIImage] = [:]

    var view: UIView { mapView }

    init(callbacks: any AppleMapCallbacks) {
        self.callbacks = callbacks
        self.mapView = MKMapView(frame: .zero)
        super.init()

        mapView.delegate = self
        mapView.showsUserLocation = false
        mapView.showsCompass = false
        mapView.showsScale = false
        mapView.isRotateEnabled = true
        mapView.isPitchEnabled = true
        mapView.isZoomEnabled = true
        mapView.isScrollEnabled = true
        mapView.pointOfInterestFilter = .includingAll
        if #available(iOS 16.0, *) {
            mapView.selectableMapFeatures = [.pointsOfInterest]
        }

        let tap = UITapGestureRecognizer(target: self, action: #selector(handleMapTap(_:)))
        tap.cancelsTouchesInView = false
        tap.delegate = self
        mapView.addGestureRecognizer(tap)

        let longPress = UILongPressGestureRecognizer(target: self, action: #selector(handleLongPress(_:)))
        longPress.minimumPressDuration = 0.55
        longPress.delegate = self
        mapView.addGestureRecognizer(longPress)
        // A normal tap fires when the finger lifts; if a long press recognized, the tap must fail
        // instead of closing the pin the long press just dropped.
        tap.require(toFail: longPress)

        // Two fingers held still on two places: measure the straight-line distance. A pinch, rotate,
        // pitch or pan starts moving the touches, so this press fails and the map gesture keeps them.
        let measure = UILongPressGestureRecognizer(target: self, action: #selector(handleMeasurePress(_:)))
        measure.numberOfTouchesRequired = 2
        measure.minimumPressDuration = 0.42
        measure.allowableMovement = 14
        measure.cancelsTouchesInView = false
        measure.delegate = self
        mapView.addGestureRecognizer(measure)

        // J2: returning from the background must repaint the CURRENT traffic state
        // immediately (MapKit may have dropped/rebased renderers while suspended).
        NotificationCenter.default.addObserver(
            self, selector: #selector(handleWillEnterForeground),
            name: UIApplication.willEnterForegroundNotification, object: nil)

        applyMapConfiguration(dark: true, satellite: false, traffic: true, applePoi: true,
                              hideAppleTransit: false, navigating: false)
    }

    @objc private func handleWillEnterForeground() {
        guard !isDestroyed else { return }
        forceReassertOverlays = true
        scheduleOverlayReassert()
    }

    func destroy() {
        onMain { [weak self] in self?.destroyOnMain() }
    }

    private func destroyOnMain() {
        guard !isDestroyed else { return }
        isDestroyed = true
        idleWork?.cancel()
        idleWork = nil
        overlayReassert?.cancel()
        overlayReassert = nil
        NotificationCenter.default.removeObserver(self)
        cancelMapItemRequest()
        mapView.delegate = nil
        // Remove only the objects this host owns; never wipe a foreign overlay or annotation.
        removeOwnedOverlays()
        removeOwnedAnnotations()
        renderedPolylines.removeAll()
        renderedPolylineStyle.removeAll()
        renderedPinAnnotations.removeAll()
        renderedPinSignatures.removeAll()
        renderedSignalAnnotations.removeAll()
        renderedSignalSignatures.removeAll()
        userAnnotation = nil
        navPuckAnnotation = nil
        lastSnapshot = nil
    }

    private func onMain(_ block: @escaping () -> Void) {
        if Thread.isMainThread { block() } else { DispatchQueue.main.async(execute: block) }
    }

    /** A newer POI tap or an empty-map tap makes the previous native place lookup irrelevant. */
    private func cancelMapItemRequest() {
        mapItemRequestToken &+= 1
        mapItemRequest?.cancel()
        mapItemRequest = nil
    }

    @available(iOS 16.0, *)
    private func resolveMapFeature(_ feature: MKMapFeatureAnnotation) {
        mapView.deselectAnnotation(feature, animated: false)
        cancelMapItemRequest()
        let token = mapItemRequestToken
        let request = MKMapItemRequest(mapFeatureAnnotation: feature)
        mapItemRequest = request
        request.getMapItem { [weak self] item, error in
            DispatchQueue.main.async {
                guard let self else { return }
                // A fast second tap has a newer token: its answer is the only one allowed through.
                guard token == self.mapItemRequestToken else { return }
                self.mapItemRequest = nil
                guard error == nil, let item else { return }
                let coord = item.placemark.coordinate
                guard CLLocationCoordinate2DIsValid(coord) else { return }
                let placemark = item.placemark
                var addressParts: [String] = []
                if let sub = placemark.subThoroughfare, let road = placemark.thoroughfare {
                    addressParts.append("\(sub) \(road)")
                } else if let road = placemark.thoroughfare {
                    addressParts.append(road)
                }
                if let locality = placemark.locality { addressParts.append(locality) }
                if let postal = placemark.postalCode { addressParts.append(postal) }
                let address = addressParts.isEmpty ? placemark.title : addressParts.joined(separator: ", ")
                let category = item.pointOfInterestCategory?.rawValue
                    .replacingOccurrences(of: "MKPOICategory", with: "")
                let name = item.name ?? "Apple Maps place"
                let stableId = "apple:\(String(format: "%.5f", coord.latitude)),\(String(format: "%.5f", coord.longitude)):\(name)"
                self.callbacks.onApplePlaceSelected(
                    id: stableId,
                    name: name,
                    lat: coord.latitude,
                    lng: coord.longitude,
                    category: category,
                    address: address,
                    phone: item.phoneNumber,
                    website: item.url?.absoluteString
                )
            }
        }
    }

    // MARK: - Rendering Snapshot

    func render(snapshot: MapRenderSnapshot) {
        onMain { [weak self] in
            self?.applySnapshotOnMain(snapshot)
        }
    }

    private func applySnapshotOnMain(_ snapshot: MapRenderSnapshot) {
        guard !isDestroyed else { return }
        // All host mutations below run on the main queue. The ticket closes the remaining hole: a
        // snapshot prepared before a config/style or navigation change may arrive after a newer one.
        if snapshot.generation > 0 {
            guard snapshot.generation >= appliedSnapshotGeneration else { return }
            appliedSnapshotGeneration = snapshot.generation
        }
        lastSnapshot = snapshot
        let markerKey = "\(snapshot.locationMarkerStyle):\(snapshot.dark):\(snapshot.satellite)"
        let markerChanged = markerKey != currentMarkerKey
        currentMarkerKey = markerKey
        applyMapConfiguration(
            dark: snapshot.dark,
            satellite: snapshot.satellite,
            traffic: snapshot.showTraffic,
            applePoi: snapshot.showApplePoi,
            hideAppleTransit: snapshot.hideAppleTransitPoi,
            navigating: snapshot.navigating,
            satelliteLabels: snapshot.satelliteLabels,
            realisticTerrain: snapshot.realisticTerrain,
            mutedBasemap: snapshot.mutedBasemap
        )
        updateUserLocation(snapshot)
        if markerChanged { refreshNavPuckMarker(snapshot) }
        updatePolylines(snapshot.polylines)
        updateMapAnnotations(snapshot)
        debugOverlays(snapshot)
    }

    private func applyMapConfiguration(
        dark: Bool, satellite: Bool, traffic: Bool, applePoi: Bool,
        hideAppleTransit: Bool, navigating: Bool,
        satelliteLabels: Bool = true, realisticTerrain: Bool = true, mutedBasemap: Bool = false
    ) {
        if lastDark == dark && lastSatellite == satellite && lastTraffic == traffic &&
            lastApplePoi == applePoi && lastHideAppleTransit == hideAppleTransit &&
            lastSatelliteLabels == satelliteLabels && lastRealisticTerrain == realisticTerrain &&
            lastMutedBasemap == mutedBasemap && lastNavigating == navigating { return }
        let styleChanged = lastDark != dark || lastSatellite != satellite ||
            lastSatelliteLabels != satelliteLabels || lastRealisticTerrain != realisticTerrain ||
            lastMutedBasemap != mutedBasemap || lastNavigating != navigating
        lastSatelliteLabels = satelliteLabels
        lastRealisticTerrain = realisticTerrain
        lastMutedBasemap = mutedBasemap
        lastDark = dark
        lastSatellite = satellite
        lastTraffic = traffic
        lastApplePoi = applePoi
        lastHideAppleTransit = hideAppleTransit
        lastNavigating = navigating

        // A configuration change can drop the overlay renderers (and, on some iOS versions, the
        // annotations too). Mark one controlled rebuild for the next updatePolylines; never poke
        // numeric indexes into MapKit's per-level ordered sets, and never touch foreign overlays.
        needsOverlayRebuild = true
        if styleChanged { forceReassertOverlays = true }

        mapView.overrideUserInterfaceStyle = dark ? .dark : .light
        if #available(iOS 16.0, *) {
            mapView.selectableMapFeatures = applePoi ? [.pointsOfInterest] : []
        }
        // Aurora owns the verified transit-stop layer. Exclude only MapKit's public-transport
        // category so unrelated Apple POIs, standard/hybrid configs and Google mode stay intact.
        let filter: MKPointOfInterestFilter
        if !applePoi {
            filter = .excludingAll
        } else if hideAppleTransit {
            filter = MKPointOfInterestFilter(excluding: [.publicTransport])
        } else {
            filter = .includingAll
        }
        // Navigation stays flat: a realistic city with 3D buildings can hide a street-level route
        // and the puck behind extruded geometry. Browse keeps terrain.
        let flat = navigating || !realisticTerrain
        if satellite && !satelliteLabels {
            mapView.preferredConfiguration = MKImageryMapConfiguration(elevationStyle: flat ? .flat : .realistic)
        } else if satellite {
            let cfg = MKHybridMapConfiguration(elevationStyle: flat ? .flat : .realistic)
            cfg.showsTraffic = traffic
            cfg.pointOfInterestFilter = filter
            mapView.preferredConfiguration = cfg
        } else {
            let cfg = MKStandardMapConfiguration(elevationStyle: flat ? .flat : .realistic, emphasisStyle: mutedBasemap ? .muted : .default)
            cfg.showsTraffic = traffic
            cfg.pointOfInterestFilter = filter
            mapView.preferredConfiguration = cfg
        }
        scheduleOverlayReassert()
    }

    private func scheduleOverlayReassert() {
        overlayReassert?.cancel()
        let work = DispatchWorkItem { [weak self] in
            guard let self, !self.isDestroyed, let snapshot = self.lastSnapshot else { return }
            // Only this scheduled pass checks/consumes the style-switch force flag; a normal
            // snapshot/updatePolylines cannot clear it before static overlays are re-attached.
            let forceReassert = self.forceReassertOverlays
            self.forceReassertOverlays = false
            self.updateUserLocation(snapshot)
            self.updatePolylines(snapshot.polylines, forceReassert: forceReassert)
            self.updateMapAnnotations(snapshot)
            if let puck = self.navPuckAnnotation,
               !self.mapView.annotations.contains(where: { ($0 as AnyObject) === puck }) {
                self.mapView.addAnnotation(puck)
            }
        }
        overlayReassert = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.25, execute: work)
    }

    /** Counts and overlay existence only: no coordinates in the debug log. */
    private func debugOverlays(_ snapshot: MapRenderSnapshot) {
        #if DEBUG
        let active = snapshot.polylines.first { $0.id.hasPrefix("route-main-") }
        var transitKindCounts: [String: Int] = [:]
        for p in snapshot.pins where p.kind.hasPrefix("transit-") || p.kind == "transit-stop-dot" {
            transitKindCounts[p.kind, default: 0] += 1
        }
        let transitSignature = transitKindCounts.keys.sorted().map { "\($0)=\(transitKindCounts[$0]!)" }.joined(separator: ",")
        let transitLines = snapshot.polylines.filter { !$0.id.hasPrefix("route-") && !$0.id.hasPrefix("alt-") &&
            !$0.id.hasPrefix("traffic-") && !$0.id.hasPrefix("preview-") && $0.id != "measure-line" }.count
        let signature = "\(snapshot.polylines.count)/\(active?.coords.count ?? 0)/\(snapshot.navigating)/\(transitSignature)/\(transitLines)"
        if signature != lastOverlayDebug {
            lastOverlayDebug = signature
            NSLog("KiteApple lines=\(snapshot.polylines.count) active=\(active != nil) " +
                  "points=\(active?.coords.count ?? 0) overlays=\(mapView.overlays.count) transitLines=\(transitLines) " +
                  "transitKinds=\(transitSignature) " +
                  "annotations=\(mapView.annotations.count) pitch=\(Int(mapView.camera.pitch)) " +
                  "distance=\(Int(mapView.camera.centerCoordinateDistance))")
        }
        var kindCounts: [String: Int] = [:]
        for s in snapshot.signals { kindCounts[s.kind, default: 0] += 1 }
        let kinds = kindCounts.keys.sorted().map { "\($0)=\(kindCounts[$0]!)" }.joined(separator: ",")
        let signalSignature = "\(snapshot.signals.count)/\(renderedSignalAnnotations.count)/\(snapshot.signalsRevision)/\(kinds)"
        if signalSignature != lastSignalDebug {
            lastSignalDebug = signalSignature
            NSLog("KiteAppleSignals signals=\(snapshot.signals.count) " +
                  "rendered=\(renderedSignalAnnotations.count) revision=\(snapshot.signalsRevision) " +
                  "kinds=\(kinds) source=osm distance=\(Int(mapView.camera.centerCoordinateDistance))")
        }
        #endif
    }

    private func updateUserLocation(_ snapshot: MapRenderSnapshot) {
        if !snapshot.hasUserLocation {
            if let existing = userAnnotation {
                if isAnnotationAttached(existing) { mapView.removeAnnotation(existing) }
                userAnnotation = nil
            }
            userDotRenderKey = ""
            return
        }
        let coord = CLLocationCoordinate2D(latitude: snapshot.userLat, longitude: snapshot.userLng)
        let kind = snapshot.userStale ? "user-stale" : "user"
        let coneHeading = snapshot.hasUserCone ? snapshot.userConeHeading : -1.0
        let coneOpacity = snapshot.hasUserCone ? snapshot.userConeOpacity : 0.0
        let hasCone = !snapshot.userStale && coneHeading >= 0.0 && coneOpacity > 0.0
        let quantizedCone = Int((coneOpacity * 20.0).rounded())
        let renderKey = "\(currentMarkerKey):\(snapshot.userStale):\(hasCone):\(quantizedCone)"
        if let existing = userAnnotation {
            existing.coordinate = coord
            existing.kind = kind
            existing.bearing = coneHeading
            existing.coneOpacity = coneOpacity
            if let v = mapView.view(for: existing) {
                if v.image == nil || userDotRenderKey != renderKey {
                    v.image = makeUserDotImage(style: snapshot.locationMarkerStyle,
                                               dark: snapshot.dark, satellite: snapshot.satellite,
                                               heading: -1.0, stale: snapshot.userStale,
                                               coneHeading: coneHeading,
                                               coneOpacity: hasCone ? Double(quantizedCone) / 20.0 : 0.0)
                    userDotRenderKey = renderKey
                }
                v.centerOffset = .zero
                v.transform = coneHeading >= 0.0
                    ? CGAffineTransform(rotationAngle: CGFloat((coneHeading - mapView.camera.heading) * .pi / 180.0))
                    : .identity
            }
            if !mapView.annotations.contains(where: { ($0 as AnyObject) === existing }) {
                mapView.addAnnotation(existing)
            }
        } else {
            let ann = AuroraAnnotation(
                pinId: "__user__",
                coordinate: coord,
                title: nil,
                subtitle: nil,
                kind: kind,
                colorHex: 0x0055FF,
                isSelectedPin: false,
                bearing: coneHeading
            )
            ann.coneOpacity = coneOpacity
            userAnnotation = ann
            userDotRenderKey = renderKey
            mapView.addAnnotation(ann)
        }
    }

    private func updatePolylines(_ items: [MapPolylineItem], forceReassert: Bool = false) {
        guard !isDestroyed else { return }
        // A real theme/basemap/navigation configuration change: replace only our owned objects
        // once, in the correct level. Ordinary GPS ticks never take this path.
        if needsOverlayRebuild {
            needsOverlayRebuild = false
            removeOwnedOverlays()
        }
        let signature = polylineSignature(items)
        // Dense MHD snapshots repeat exactly; this is the zero-scan/zero-MapKit fast path.
        // A scheduled style-switch reassert passes forceReassert=true so it bypasses this even
        // when an earlier updatePolylines reset overlayOrderDirty, re-attaching dropped routes.
        if !forceReassert && !overlayOrderDirty && lastAppliedPolylineSignature == signature { return }
        let trusted = Set(items.compactMap { item -> String? in
            guard let existing = renderedPolylines[item.id],
                  existing.pointCount == item.coords.count,
                  renderedPolylineStyle[item.id] == polylineStyleKey(item) else { return nil }
            return polylineTrustKey(item)
        })
        let normalized = normalizedOverlayItems(items, trustedCoordinateKeys: trusted)
        var present = Set<String>()
        present.reserveCapacity(normalized.count)
        // The last desired overlay already placed in .aboveLabels. A new/replaced object can be
        // inserted directly above it; otherwise it has no valid anchor yet and goes on top.
        var previousDesired: AuroraPolyline?
        var overlayMembershipChanged = false
        // J Block C1: ONE membership snapshot for the whole pass. The previous per-item
        // isOverlayAttached() copied mapView.overlays(in:) for every polyline (O(N^2) on
        // dense bus networks — the reported Bus-lines jank). Updated incrementally below
        // as overlays attach/detach; MapKit is never re-queried inside the loop.
        var attachedIDs = Set(mapView.overlays(in: .aboveLabels).map { ObjectIdentifier($0 as AnyObject) })
        func isAttached(_ overlay: MKOverlay) -> Bool {
            attachedIDs.contains(ObjectIdentifier(overlay as AnyObject))
        }

        for item in normalized {
            present.insert(item.id)
            let count = item.coords.count
            let existing = renderedPolylines[item.id]
            let styleKey = polylineStyleKey(item)
            let sameStyle = renderedPolylineStyle[item.id] == styleKey
            let stillOnMap = existing.map { isAttached($0) } ?? false
            if count >= 2, let existing, sameStyle, existing.pointCount == count, stillOnMap {
                // Keep the Metal vector and both casings attached while progress moves.
                existing.trim(to: item, renderer: mapView.renderer(for: existing) as? MKPolylineRenderer)
                previousDesired = existing
                continue
            }
            // E1/J2 paint-only change on identical geometry (e.g. traffic severity moved).
            // iOS 16+ VectorKit/Metal does NOT reliably invalidate a cached renderer's
            // stroke color in place (and a nil renderer never sees the new color at all):
            // traffic paint therefore exchanges the overlay atomically — fresh polyline
            // inserted above the old one, old detached in the same main-thread
            // transaction (zero blank frame, brand-new renderer, position preserved so
            // traffic stays strictly above route-main). Other paint-only changes repaint
            // in place with explicit path invalidation.
            if count >= 2, let existing, stillOnMap, existing.pointCount == count,
               item.geometryRevision != 0, existing.geometryRevision == item.geometryRevision,
               existing.offsetPt == item.offsetPt,
               existing.isDashed == item.dashed, existing.isDotted == item.dotted {
                let renderer = mapView.renderer(for: existing) as? MKPolylineRenderer
                let newAlpha = CGFloat(max(0.0, min(1.0, item.alpha)))
                let paintChanged = existing.colorHex != item.colorHex || existing.lineAlpha != newAlpha
                let isTrafficPaint = item.id.hasPrefix("traffic-") || item.id.hasPrefix("casing:traffic-")
                existing.colorHex = item.colorHex
                existing.lineAlpha = newAlpha
                existing.revision = item.revision
                existing.baseWidth = CGFloat(item.width)
                existing.trim(to: item, renderer: renderer)
                applyRouteWidths(existing, zoom: routeZoom(), renderer: renderer)
                if isTrafficPaint || renderer == nil || paintChanged {
                    var coords = [CLLocationCoordinate2D]()
                    coords.reserveCapacity(count)
                    for pt in item.coords {
                        coords.append(CLLocationCoordinate2D(latitude: pt.lat, longitude: pt.lng))
                    }
                    let poly = AuroraPolyline(coordinates: &coords, count: coords.count)
                    poly.lineId = item.id
                    poly.trim(to: item)
                    poly.colorHex = item.colorHex
                    poly.baseWidth = CGFloat(item.width)
                    applyRouteWidths(poly, zoom: routeZoom())
                    poly.lineAlpha = newAlpha
                    poly.isDashed = item.dashed
                    poly.isDotted = item.dotted
                    poly.isAlternative = item.isAlternative
                    poly.routeIndex = item.routeIndex
                    poly.revision = item.revision
                    poly.geometryRevision = item.geometryRevision
                    poly.offsetPt = item.offsetPt
                    renderedPolylines[item.id] = poly
                    renderedPolylineStyle[item.id] = styleKey
                    mapView.insertOverlay(poly, above: existing)
                    attachedIDs.insert(ObjectIdentifier(poly as AnyObject))
                    mapView.removeOverlay(existing)
                    attachedIDs.remove(ObjectIdentifier(existing as AnyObject))
                    overlayMembershipChanged = true
                    previousDesired = poly
                } else {
                    renderer?.strokeColor = uiColor(existing.colorHex).withAlphaComponent(existing.lineAlpha)
                    renderer?.lineWidth = existing.lineWidth
                    renderer?.invalidatePath()
                    renderer?.setNeedsDisplay()
                    renderedPolylineStyle[item.id] = styleKey
                    previousDesired = existing
                }
                continue
            }

            overlayMembershipChanged = true
            let old = renderedPolylines[item.id]
            guard count >= 2 else {
                if let old, isAttached(old) {
                    mapView.removeOverlay(old)
                    attachedIDs.remove(ObjectIdentifier(old as AnyObject))
                }
                renderedPolylines.removeValue(forKey: item.id)
                renderedPolylineStyle.removeValue(forKey: item.id)
                // The role is not drawable, so the next role no longer has an immediate anchor.
                previousDesired = nil
                continue
            }

            var coords = [CLLocationCoordinate2D]()
            coords.reserveCapacity(count)
            for pt in item.coords {
                coords.append(CLLocationCoordinate2D(latitude: pt.lat, longitude: pt.lng))
            }
            let poly = AuroraPolyline(coordinates: &coords, count: coords.count)
            poly.lineId = item.id
            poly.trim(to: item)
            poly.colorHex = item.colorHex
            poly.baseWidth = CGFloat(item.width)
            applyRouteWidths(poly, zoom: routeZoom())
            poly.lineAlpha = CGFloat(max(0.0, min(1.0, item.alpha)))
            poly.isDashed = item.dashed
            poly.isDotted = item.dotted
            poly.isAlternative = item.isAlternative
            poly.routeIndex = item.routeIndex
            poly.revision = item.revision
            poly.geometryRevision = item.geometryRevision
            poly.offsetPt = item.offsetPt
            // Attach the replacement first, then detach the old object. A changed traveled/active
            // slice must never leave an unattached frame for MapKit to render; the old and new
            // strokes overlap inside this same main-thread transaction. The old object stays in
            // its position as the fallback anchor when no desired predecessor is available.
            let oldAttached = old.map { isAttached($0) } ?? false
            renderedPolylines[item.id] = poly
            renderedPolylineStyle[item.id] = styleKey
            if let anchor = previousDesired, isAttached(anchor) {
                mapView.insertOverlay(poly, above: anchor)
            } else if let old, oldAttached {
                mapView.insertOverlay(poly, above: old)
            } else {
                mapView.addOverlay(poly, level: .aboveLabels)
            }
            attachedIDs.insert(ObjectIdentifier(poly as AnyObject))
            if let old, oldAttached {
                mapView.removeOverlay(old)
                attachedIDs.remove(ObjectIdentifier(old as AnyObject))
            }
            previousDesired = poly
        }

        let staleIDs = renderedPolylines.keys.filter { !present.contains($0) }
        if !staleIDs.isEmpty {
            overlayMembershipChanged = true
            // J Block C1: one batch removal instead of per-overlay MapKit round-trips.
            let stalePolys = staleIDs.compactMap { renderedPolylines[$0] }.filter { isAttached($0) }
            if !stalePolys.isEmpty { mapView.removeOverlays(stalePolys) }
            for poly in stalePolys { attachedIDs.remove(ObjectIdentifier(poly as AnyObject)) }
            for id in staleIDs {
                renderedPolylines.removeValue(forKey: id)
                renderedPolylineStyle.removeValue(forKey: id)
            }
        }
        if overlayMembershipChanged { overlayOrderDirty = true }
        lastAppliedPolylineSignature = signature
        let orderKey = normalized.map { $0.id }.joined(separator: "|")
        // Stage C: replacements above insert directly above their desired predecessor, so
        // when the id order is the last verified one the level order is already correct.
        // Skipping the detach/reinsert pass on progress-only ticks removes the one path
        // that could present a missing stroke between removeOverlay and insertOverlay.
        if !forceReassert && orderKey == lastVerifiedOverlayOrderKey {
            overlayOrderDirty = false
            return
        }
        enforceOverlayOrder(normalized.compactMap { renderedPolylines[$0.id] })
        lastVerifiedOverlayOrderKey = orderKey
        overlayOrderDirty = false
    }

    /** Owned polylines all live in `.aboveLabels`; membership must be checked in that level. */
    private func isOverlayAttached(_ overlay: MKOverlay) -> Bool {
        mapView.overlays(in: .aboveLabels).contains { ($0 as AnyObject) === overlay }
    }

    /** The same MapLibre-equivalent zoom the camera math uses, for the shared width curve. */
    private func routeZoom() -> Double {
        let center = mapView.camera.centerCoordinate
        return zoomForDistance(mapView.camera.centerCoordinateDistance, lat: center.latitude)
    }

    private func applyRouteWidths(_ poly: AuroraPolyline, zoom: Double, renderer: MKOverlayRenderer? = nil) {
        let base = Double(poly.baseWidth)
        poly.lineWidth = CGFloat(RouteLineScale.shared.width(base: base, zoom: zoom))
        if let r = renderer as? MKPolylineRenderer {
            r.lineWidth = poly.lineWidth
            r.setNeedsDisplay()
        }
    }

    /** Route-scale overlays whose widths track small zoom steps (J Block C2). */
    private func isRouteOverlay(_ poly: AuroraPolyline) -> Bool {
        let id = poly.lineId
        return id.hasPrefix("route-") || id.hasPrefix("alt-") || id.hasPrefix("traffic-")
            || id.hasPrefix("casing:route-") || id.hasPrefix("casing:traffic-")
            || id == "preview-highlight"
    }

    /**
     * Zoom changes update widths only beyond meaningful steps; geometry is never rebuilt
     * for them. J Block C2: route overlays track pinch zoom at >= 0.08, but the dense
     * transit network (hundreds of bus renderers) only at >= 0.30 (or forced at gesture
     * end), so a 60 fps pinch never invalidates every bus line on every frame.
     */
    private func updateRouteWidthsIfNeeded(force: Bool = false) {
        guard !isDestroyed, !renderedPolylines.isEmpty else { return }
        let zoom = routeZoom()
        let routeDue = force || lastRouteWidthZoom < 0 || abs(zoom - lastRouteWidthZoom) >= 0.08
        let transitDue = force || lastTransitWidthZoom < 0 || abs(zoom - lastTransitWidthZoom) >= 0.30
        guard routeDue || transitDue else { return }
        if routeDue { lastRouteWidthZoom = zoom }
        if transitDue { lastTransitWidthZoom = zoom }
        for poly in renderedPolylines.values {
            if isRouteOverlay(poly) {
                if routeDue { applyRouteWidths(poly, zoom: zoom, renderer: mapView.renderer(for: poly)) }
            } else if transitDue {
                applyRouteWidths(poly, zoom: zoom, renderer: mapView.renderer(for: poly))
            }
        }
    }

    private func isAnnotationAttached(_ annotation: MKAnnotation) -> Bool {
        mapView.annotations.contains { ($0 as AnyObject) === annotation }
    }

    /** Remove only the overlays this controller added; a foreign overlay keeps its place. */
    private func removeOwnedOverlays() {
        // J Block C1: one level snapshot + one batch removal (was per-overlay queries).
        let attachedIDs = Set(mapView.overlays(in: .aboveLabels).map { ObjectIdentifier($0 as AnyObject) })
        let owned = renderedPolylines.values.filter { attachedIDs.contains(ObjectIdentifier($0 as AnyObject)) }
        if !owned.isEmpty { mapView.removeOverlays(owned) }
        renderedPolylines.removeAll()
        renderedPolylineStyle.removeAll()
        lastAppliedPolylineSignature = nil
        lastVerifiedOverlayOrderKey = nil
        overlayOrderDirty = true
    }

    /** Remove only annotations created by this host; MapKit-owned annotations stay untouched. */
    private func removeOwnedAnnotations() {
        var owned: [MKAnnotation] = []
        for ann in renderedPinAnnotations.values { owned.append(ann) }
        for ann in renderedSignalAnnotations.values { owned.append(ann) }
        if let user = userAnnotation { owned.append(user) }
        if let puck = navPuckAnnotation { owned.append(puck) }
        let attached = attachedAnnotationIDs()
        mapView.removeAnnotations(owned.filter { attached.contains(ObjectIdentifier($0 as AnyObject)) })
    }

    /**
     * Keep the owned overlays in [desired] order using public object-based MapKit APIs.
     *
     * The crash came from `exchangeOverlay(at:withOverlayAt:)`: those numbers were taken from the
     * flattened `mapView.overlays` array while MapKit resolves them inside the per-level ordered
     * set. A configuration swap/reattach could leave that internal set empty, producing
     * NSRangeException even though `target < mapView.overlays.count` passed.
     *
     * `insertOverlay(_:above:)` is an insertion API, not a move: it must not be called for an
     * overlay already attached to the level. The only object moved here is our own `upper`; it is
     * detached first, `lower` is re-verified in `.aboveLabels`, and then `upper` is inserted above
     * it (or appended to the level if the anchor disappeared). Foreign overlays are never touched.
     */
    private func enforceOverlayOrder(_ desired: [AuroraPolyline]) {
        guard !isDestroyed, desired.count > 1 else { return }
        // J review (Block C1 correction): ONE level snapshot + order/index map per pass.
        // Correct order means upperIndex > lowerIndex (later in the level array draws on
        // top); upperIndex <= lowerIndex means `upper` sits UNDER `lower` (e.g. traffic
        // under route-main) and must move. The local order array mirrors MapKit exactly:
        // removing upper shifts the intervening range (including lower) by -1, inserting
        // above the new lower position shifts it back — indices are recomputed over the
        // affected range only, so the map stays exact for the next pair. In the common
        // already-ordered case this is one O(N) snapshot with zero MapKit mutations.
        let levelOverlays = mapView.overlays(in: .aboveLabels)
        var order = levelOverlays.map { ObjectIdentifier($0 as AnyObject) }
        var indexByID: [ObjectIdentifier: Int] = [:]
        indexByID.reserveCapacity(order.count)
        for (idx, id) in order.enumerated() {
            indexByID[id] = idx
        }
        for index in 1..<desired.count {
            let lower = desired[index - 1]
            let upper = desired[index]
            let lowerID = ObjectIdentifier(lower as AnyObject)
            let upperID = ObjectIdentifier(upper as AnyObject)
            guard renderedPolylines[lower.lineId] === lower,
                  renderedPolylines[upper.lineId] === upper,
                  let lowerIndex = indexByID[lowerID],
                  let upperIndex = indexByID[upperID],
                  upperIndex <= lowerIndex else { continue }
            // Detach only the owned object that is moving. The public insertion API rejects an
            // overlay that is still attached, so this ordering is deliberate.
            mapView.removeOverlay(upper)
            order.remove(at: upperIndex)
            let newLower = upperIndex < lowerIndex ? lowerIndex - 1 : lowerIndex
            mapView.insertOverlay(upper, above: lower)
            let insertPos = newLower + 1
            order.insert(upperID, at: insertPos)
            for k in upperIndex...insertPos {
                indexByID[order[k]] = k
            }
        }
    }

    private func attachedAnnotationIDs() -> Set<ObjectIdentifier> {
        Set(mapView.annotations.map { ObjectIdentifier($0 as AnyObject) })
    }

    // One membership index per render. Pin and signal dictionaries have disjoint owners.
    private func updateMapAnnotations(_ snapshot: MapRenderSnapshot) {
        let attached = attachedAnnotationIDs()
        updatePins(snapshot.pins, attached: attached)
        updateSignals(snapshot.signals, attached: attached)
    }

    private func updatePins(_ items: [MapPinItem], attached: Set<ObjectIdentifier>) {
        var present = Set<String>()
        present.reserveCapacity(items.count)
        for item in items {
            present.insert(item.id)
            let sig = "\(item.lat),\(item.lng)|\(item.title)|\(item.subtitle)|\(item.kind)|\(item.selected)|\(item.colorHex)|\(item.stale)"
            if let existing = renderedPinAnnotations[item.id] {
                let stillOnMap = attached.contains(ObjectIdentifier(existing))
                if renderedPinSignatures[item.id] == sig && stillOnMap { continue }
                // Stable id: move/restyle in place, which keeps a selected detail and its tap target.
                existing.coordinate = CLLocationCoordinate2D(latitude: item.lat, longitude: item.lng)
                existing.title = item.title.isEmpty ? nil : item.title
                existing.subtitle = item.subtitle.isEmpty ? nil : item.subtitle
                existing.kind = item.kind
                existing.colorHex = item.colorHex
                existing.isSelectedPin = item.selected
                existing.stale = item.stale
                if let v = mapView.view(for: existing) { configureMarker(v, ann: existing) }
                renderedPinSignatures[item.id] = sig
                if !stillOnMap { mapView.addAnnotation(existing) }
                continue
            }
            let ann = AuroraAnnotation(
                pinId: item.id,
                coordinate: CLLocationCoordinate2D(latitude: item.lat, longitude: item.lng),
                title: item.title.isEmpty ? nil : item.title,
                subtitle: item.subtitle.isEmpty ? nil : item.subtitle,
                kind: item.kind,
                colorHex: item.colorHex,
                isSelectedPin: item.selected,
                stale: item.stale
            )
            renderedPinAnnotations[item.id] = ann
            renderedPinSignatures[item.id] = sig
            mapView.addAnnotation(ann)
        }
        let stale = renderedPinAnnotations.keys.filter { !present.contains($0) }
        for id in stale {
            if let ann = renderedPinAnnotations[id], attached.contains(ObjectIdentifier(ann)) { mapView.removeAnnotation(ann) }
            renderedPinAnnotations.removeValue(forKey: id)
            renderedPinSignatures.removeValue(forKey: id)
        }
    }

    /** Stable-id diff for the typed signal annotations: unrelated pins never enter this dictionary. */
    private func updateSignals(_ items: [MapSignalItem], attached: Set<ObjectIdentifier>) {
        var present = Set<String>()
        present.reserveCapacity(items.count)
        for item in items {
            present.insert(item.id)
            let sig = "\(item.lat),\(item.lng)|\(item.kind)|\(item.title)|\(item.subtitle)|\(item.colorHex)|\(item.revision)"
            let coord = CLLocationCoordinate2D(latitude: item.lat, longitude: item.lng)
            if let existing = renderedSignalAnnotations[item.id] {
                let stillOnMap = attached.contains(ObjectIdentifier(existing))
                if renderedSignalSignatures[item.id] == sig && stillOnMap { continue }
                existing.coordinate = coord
                existing.title = item.title.isEmpty ? nil : item.title
                existing.subtitle = item.subtitle.isEmpty ? nil : item.subtitle
                existing.kind = item.kind
                existing.colorHex = item.colorHex
                if let v = mapView.view(for: existing) { configureSignalView(v, ann: existing) }
                renderedSignalSignatures[item.id] = sig
                if !stillOnMap { mapView.addAnnotation(existing) }
                continue
            }
            let ann = AuroraAnnotation(
                pinId: item.id,
                coordinate: coord,
                title: item.title.isEmpty ? nil : item.title,
                subtitle: item.subtitle.isEmpty ? nil : item.subtitle,
                kind: item.kind,
                colorHex: item.colorHex,
                isSelectedPin: false
            )
            renderedSignalAnnotations[item.id] = ann
            renderedSignalSignatures[item.id] = sig
            mapView.addAnnotation(ann)
        }
        let stale = renderedSignalAnnotations.keys.filter { !present.contains($0) }
        for id in stale {
            if let ann = renderedSignalAnnotations[id], attached.contains(ObjectIdentifier(ann)) { mapView.removeAnnotation(ann) }
            renderedSignalAnnotations.removeValue(forKey: id)
            renderedSignalSignatures.removeValue(forKey: id)
        }
    }

    private func configureSignalView(_ view: MKAnnotationView, ann: AuroraAnnotation) {
        view.canShowCallout = true
        view.image = makeSignalImage(kind: ann.kind)
        switch ann.kind {
        case "signal-level-crossing":
            view.centerOffset = CGPoint(x: 0, y: -15)
        case "signal-railway-crossing":
            view.centerOffset = CGPoint(x: 0, y: -15)
        case "signal-railway":
            view.centerOffset = CGPoint(x: 0, y: -15)
        default:
            view.centerOffset = CGPoint(x: 0, y: -18)
        }
        // The puck and selected navigation targets use .required/.max; a signal never covers them.
        view.displayPriority = .defaultHigh
        view.zPriority = .defaultUnselected
    }

    /** Marker appearance from its stable annotation, used both on create and on a style-only update. */
    private func configureMarker(_ view: MKAnnotationView, ann: AuroraAnnotation) {
        if ann.kind == "route-time" {
            let text = ann.title ?? ""
            view.image = cachedTransitImage("route-time|\(text)|\(ann.colorHex)") {
                let font = UIFont.monospacedDigitSystemFont(ofSize: 14, weight: .bold)
                let attributes: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: UIColor.white]
                let size = (text as NSString).size(withAttributes: attributes)
                let rect = CGRect(x: 0, y: 0, width: ceil(size.width) + 22, height: 34)
                return UIGraphicsImageRenderer(size: rect.size).image { _ in
                    let pill = UIBezierPath(roundedRect: rect.insetBy(dx: 1.5, dy: 1.5), cornerRadius: 15)
                    UIColor(red: 0.045, green: 0.09, blue: 0.19, alpha: 0.98).setFill()
                    pill.fill()
                    uiColor(ann.colorHex).setStroke()
                    pill.lineWidth = 3
                    pill.stroke()
                    (text as NSString).draw(at: CGPoint(x: 11, y: (34 - size.height) / 2), withAttributes: attributes)
                }
            }
            view.centerOffset = CGPoint(x: 0, y: -21)
            view.displayPriority = .required
            view.collisionMode = .rectangle
            view.accessibilityLabel = text
            view.accessibilityTraits = .button
            return
        }
        if ann.kind == "fuel-price" {
            // Stage I CP2 photo-6 bubble: white anchored card, fuelpump glyph, bold price,
            // optional routed-detour second line, pointer down to the station dot on the route.
            let title = ann.title ?? ""
            let subtitle = ann.subtitle ?? ""
            let selected = ann.isSelectedPin
            let contentHeight: CGFloat = subtitle.isEmpty ? 30 : 46
            let bubbleHeight: CGFloat = contentHeight + 10
            view.image = cachedTransitImage("fuel-price|\(title)|\(subtitle)|\(selected)|\(ann.colorHex)") {
                let titleFont = UIFont.systemFont(ofSize: 15, weight: .bold)
                let subFont = UIFont.systemFont(ofSize: 11, weight: .semibold)
                let titleAttrs: [NSAttributedString.Key: Any] = [
                    .font: titleFont,
                    .foregroundColor: UIColor(red: 0.07, green: 0.09, blue: 0.14, alpha: 1),
                ]
                let subAttrs: [NSAttributedString.Key: Any] = [
                    .font: subFont,
                    .foregroundColor: UIColor(red: 0.35, green: 0.40, blue: 0.48, alpha: 1),
                ]
                let titleSize = (title as NSString).size(withAttributes: titleAttrs)
                let subSize: CGSize = subtitle.isEmpty ? .zero : (subtitle as NSString).size(withAttributes: subAttrs)
                let width: CGFloat = ceil(max(titleSize.width, subSize.width)) + 52
                let rect = CGRect(x: 0, y: 0, width: width, height: bubbleHeight)
                return UIGraphicsImageRenderer(size: rect.size).image { context in
                    let cg = context.cgContext
                    cg.setShadow(offset: CGSize(width: 0, height: 2), blur: 5,
                                 color: UIColor.black.withAlphaComponent(0.28).cgColor)
                    let bubble = CGRect(x: 2, y: 2, width: width - 4, height: contentHeight)
                    let path = UIBezierPath(roundedRect: bubble, cornerRadius: 10)
                    let centerX = width / 2
                    path.move(to: CGPoint(x: centerX - 7, y: bubble.maxY - 1))
                    path.addLine(to: CGPoint(x: centerX + 7, y: bubble.maxY - 1))
                    path.addLine(to: CGPoint(x: centerX, y: bubble.maxY + 7))
                    path.close()
                    UIColor.white.setFill()
                    path.fill()
                    cg.setShadow(offset: .zero, blur: 0, color: nil)
                    if selected {
                        UIColor(red: 0, green: 0.333, blue: 1, alpha: 1).setStroke()
                        path.lineWidth = 2.5
                        path.stroke()
                    }
                    if let symbol = UIImage(systemName: "fuelpump.fill") {
                        let config = UIImage.SymbolConfiguration(pointSize: 17, weight: .semibold)
                        let glyph = symbol.withConfiguration(config).withTintColor(
                            UIColor(red: 0.13, green: 0.16, blue: 0.22, alpha: 1),
                            renderingMode: .alwaysOriginal)
                        let glyphRect = CGRect(x: 10, y: (contentHeight - 20) / 2 + 2, width: 20, height: 20)
                        glyph.draw(in: glyphRect)
                    }
                    let textX: CGFloat = 38
                    if subtitle.isEmpty {
                        (title as NSString).draw(
                            at: CGPoint(x: textX, y: (contentHeight - titleSize.height) / 2 + 2),
                            withAttributes: titleAttrs)
                    } else {
                        (title as NSString).draw(at: CGPoint(x: textX, y: 6), withAttributes: titleAttrs)
                        (subtitle as NSString).draw(
                            at: CGPoint(x: textX, y: 6 + titleSize.height + 1),
                            withAttributes: subAttrs)
                    }
                }
            }
            view.centerOffset = CGPoint(x: 0, y: -(bubbleHeight / 2) + 6)
            view.displayPriority = selected ? .required : .defaultHigh
            view.zPriority = selected ? .max : .defaultUnselected
            view.collisionMode = .rectangle
            view.accessibilityLabel = subtitle.isEmpty ? title : title + ", " + subtitle
            view.accessibilityTraits = .button
            return
        }
        if ann.kind == "transit-direction" {
            view.image = makeDirectionChevronImage(colorHex: ann.colorHex)
            let bearing = Double(ann.subtitle ?? "0") ?? 0
            view.transform = CGAffineTransform(rotationAngle: CGFloat((bearing - mapView.camera.heading) * .pi / 180.0))
            view.centerOffset = .zero
            view.displayPriority = .defaultHigh
            view.zPriority = .defaultUnselected
            return
        }
        if ann.kind == "transit-boarding-ring" {
            view.image = makeBoardingRingImage(colorHex: ann.colorHex)
            view.accessibilityLabel = accessibilityTransitLabel(ann)
            view.centerOffset = .zero
            view.displayPriority = .required
            view.zPriority = .max
            return
        }
        if ann.kind == "transit-stop-dot" {
            view.image = makeTransitStopDotImage(colorHex: ann.colorHex)
            view.accessibilityLabel = accessibilityTransitLabel(ann)
            view.centerOffset = .zero
            view.displayPriority = .defaultHigh
            view.zPriority = .defaultUnselected
            return
        }
        if isTransitStopGlyphKind(ann.kind) {
            view.image = makeTransitStopImage(kind: ann.kind, colorHex: ann.colorHex, selected: ann.isSelectedPin)
            view.accessibilityLabel = accessibilityTransitLabel(ann)
            view.displayPriority = ann.isSelectedPin ? .required : .defaultHigh
            view.zPriority = ann.isSelectedPin ? .max : .defaultUnselected
            return
        }
        if isTransitVehicleKind(ann.kind) {
            view.image = makeTransitVehicleImage(
                kind: ann.kind, colorHex: ann.colorHex, stale: ann.stale, selected: ann.isSelectedPin,
            )
            view.accessibilityLabel = accessibilityTransitLabel(ann)
            view.displayPriority = .defaultHigh
            view.zPriority = .defaultUnselected
            return
        }
        guard let mv = view as? MKMarkerAnnotationView else { return }
        mv.markerTintColor = uiColor(ann.colorHex)
        mv.glyphTintColor = .white
        mv.canShowCallout = false
        mv.displayPriority = ann.isSelectedPin ? .required : .defaultHigh
        mv.zPriority = ann.isSelectedPin ? .max : .defaultUnselected
        mv.titleVisibility = ann.isSelectedPin ? .visible : .adaptive
        mv.glyphImage = markerGlyph(for: ann.kind)
    }

    func setMeasureMode(active: Bool) {
        onMain { [weak self] in
            guard let self, !self.isDestroyed else { return }
            self.measureMode = active
        }
    }

    private func refreshNavPuckMarker(_ snapshot: MapRenderSnapshot) {
        guard let puck = navPuckAnnotation, let v = mapView.view(for: puck) else { return }
        v.image = makeNavArrowImage(style: snapshot.locationMarkerStyle,
                                    dark: snapshot.dark, satellite: snapshot.satellite)
        v.centerOffset = .zero
        navPuckMarkerKey = currentMarkerKey
    }

    func setNavPuck(lat: Double, lng: Double, bearing: Double, visible: Bool) {
        onMain { [weak self] in
            guard let self, !self.isDestroyed else { return }
            if !visible {
                if let existing = self.navPuckAnnotation {
                    if self.isAnnotationAttached(existing) { self.mapView.removeAnnotation(existing) }
                    self.navPuckAnnotation = nil
                }
                self.navPuckMarkerKey = ""
                return
            }
            let coord = CLLocationCoordinate2D(latitude: lat, longitude: lng)
            if let existing = self.navPuckAnnotation {
                existing.coordinate = coord
                existing.bearing = bearing
                if let v = self.mapView.view(for: existing) {
                    // Only rebuild the bitmap when the cached icon identity actually changed;
                    // every other 60 Hz tick is a pure move/rotate.
                    if v.image == nil || self.navPuckMarkerKey != self.currentMarkerKey {
                        v.image = makeNavArrowImage(style: self.lastSnapshot?.locationMarkerStyle ?? "classic",
                                                    dark: self.lastSnapshot?.dark ?? false,
                                                    satellite: self.lastSnapshot?.satellite ?? false)
                        self.navPuckMarkerKey = self.currentMarkerKey
                    }
                    v.centerOffset = .zero
                    v.transform = CGAffineTransform(rotationAngle: CGFloat((bearing - self.mapView.camera.heading) * .pi / 180.0))
                } else if !self.isAnnotationAttached(existing) {
                    // A style swap can detach the marker. Only scan for it when no view exists.
                    self.navPuckMarkerKey = ""
                    self.mapView.addAnnotation(existing)
                }
            } else {
                let ann = AuroraAnnotation(
                    pinId: "__puck__",
                    coordinate: coord,
                    title: nil,
                    subtitle: nil,
                    kind: "puck",
                    colorHex: 0x0055FF,
                    isSelectedPin: false,
                    bearing: bearing
                )
                self.navPuckAnnotation = ann
                self.navPuckMarkerKey = ""
                self.mapView.addAnnotation(ann)
            }
        }
    }

    // MARK: - Camera Control

    private func viewSize() -> (width: Double, height: Double) {
        let w = Double(mapView.bounds.width)
        let h = Double(mapView.bounds.height)
        return (w > 1.0 ? w : 390.0, h > 1.0 ? h : 844.0)
    }

    private func distanceForZoom(_ zoom: Double, lat: Double) -> CLLocationDistance {
        let size = viewSize()
        // One source of truth with the JVM regression test: MapKit's 30° vertical aperture and the
        // real aspect ratio, not a flat MapLibre pixel guess. The old 1.45 factor made Apple maps
        // roughly 2.8x closer than the requested metre width.
        return AppleCameraMath.shared.distanceForZoom(
            zoom: zoom, lat: lat, widthPt: size.width, heightPt: size.height
        )
    }

    private func zoomForDistance(_ distance: CLLocationDistance, lat: Double) -> Double {
        let size = viewSize()
        return AppleCameraMath.shared.zoomForDistance(
            distance: distance, lat: lat, widthPt: size.width, heightPt: size.height
        )
    }

    private func adjustedCenter(
        lat: Double, lng: Double, zoom: Double, bearing: Double,
        tilt: Double = 0.0, topPad: Double, bottomPad: Double, shiftScale: Double = 1.0
    ) -> CLLocationCoordinate2D {
        let size = viewSize()
        // Padding moves the geographic point to the middle of the free viewport. The exact
        // perspective solve lives in core, shared with the deterministic follow-camera test.
        let target = AppleCameraMath.shared.adjustedCenter(
            lat: lat, lng: lng, zoom: zoom, bearing: bearing, pitch: tilt,
            topPad: topPad, bottomPad: bottomPad, widthPt: size.width, heightPt: size.height,
            shiftScale: shiftScale
        )
        return CLLocationCoordinate2D(latitude: target.lat, longitude: target.lng)
    }

    private func shiftScaleBucket(_ tilt: Double) -> Int {
        Int(AppleCameraMath.shared.shiftScaleBucket(pitch: tilt))
    }

    /** The hard-clamped follow anchor that J1 wants on screen, in view points. */
    private func desiredFollowY(topPad: Double, bottomPad: Double) -> Double {
        let size = viewSize()
        return AppleCameraMath.shared.followAnchorY(
            heightPt: size.height,
            topPad: max(0.0, topPad),
            bottomPad: min(max(0.0, bottomPad), size.height)
        )
    }

    /**
     * Build one camera using the cached empirical projection scale. The effective top padding is
     * derived from the hard-clamped anchor, so even a host whose real FOV differs from the 30°
     * model still puts the user above the panel.
     */
    private func makeCamera(
        lat: Double, lng: Double, zoom: Double, bearing: Double, tilt: Double,
        topPad: Double, bottomPad: Double, shiftScale: Double
    ) -> MKMapCamera {
        let size = viewSize()
        let safeTop = max(0.0, topPad)
        let safeBottom = min(max(0.0, bottomPad), size.height)
        let desired = AppleCameraMath.shared.followAnchorY(
            heightPt: size.height, topPad: safeTop, bottomPad: safeBottom
        )
        let effectiveTop = max(0.0, 2.0 * desired - (size.height - safeBottom))
        let target = adjustedCenter(
            lat: lat, lng: lng, zoom: zoom, bearing: bearing, tilt: tilt,
            topPad: effectiveTop, bottomPad: safeBottom, shiftScale: shiftScale
        )
        return MKMapCamera(
            lookingAtCenter: target,
            fromDistance: distanceForZoom(zoom, lat: target.latitude),
            pitch: CGFloat(min(max(tilt, 0.0), 65.0)),
            heading: bearing
        )
    }

    private func projectedUserY(lat: Double, lng: Double) -> Double {
        let p = mapView.convert(
            CLLocationCoordinate2D(latitude: lat, longitude: lng),
            toPointTo: mapView
        )
        return Double(p.y)
    }

    func moveCamera(lat: Double, lng: Double, zoom: Double, bearing: Double, tilt: Double, topPad: Double, bottomPad: Double) {
        onMain { [weak self] in
            guard let self, !self.isDestroyed else { return }
            let size = self.viewSize()
            guard size.height > 1 else { return }
            let safeTop = max(0.0, topPad)
            let safeBottom = min(max(0.0, bottomPad), size.height)
            let desired = self.desiredFollowY(topPad: safeTop, bottomPad: safeBottom)
            let bucket = self.shiftScaleBucket(tilt)
            var scale = self.cameraShiftScaleByPitch[bucket] ?? 1.0
            var cam = self.makeCamera(
                lat: lat, lng: lng, zoom: zoom, bearing: bearing, tilt: tilt,
                topPad: safeTop, bottomPad: safeBottom, shiftScale: scale
            )
            self.mapView.setCamera(cam, animated: false)

            // A real MapKit FOV mismatch is invisible to the 30° model. Measure the one public
            // projection MapKit exposes and correct the scale before this main-thread call yields.
            if abs(safeTop - safeBottom) > 1.0 {
                for _ in 0..<2 {
                    let actual = self.projectedUserY(lat: lat, lng: lng)
                    // Also read the projected camera centre: both public projections must be
                    // coherent before the next correction; a transient layout is never learned.
                    let centerPoint = self.mapView.convert(cam.centerCoordinate, toPointTo: self.mapView)
                    if !centerPoint.y.isFinite { break }
                    if abs(actual - desired) <= 1.5 { break }
                    let next = AppleCameraMath.shared.calibratedShiftScale(
                        currentScale: scale,
                        targetDeltaPt: desired - size.height * 0.5,
                        actualDeltaPt: actual - size.height * 0.5
                    )
                    if abs(next - scale) < 0.000001 { break }
                    scale = next
                    cam = self.makeCamera(
                        lat: lat, lng: lng, zoom: zoom, bearing: bearing, tilt: tilt,
                        topPad: safeTop, bottomPad: safeBottom, shiftScale: scale
                    )
                    self.mapView.setCamera(cam, animated: false)
                }
                self.cameraShiftScaleByPitch[bucket] = scale
            }
        }
    }

    func animateCamera(lat: Double, lng: Double, zoom: Double, bearing: Double, tilt: Double, topPad: Double, bottomPad: Double, durationMs: Int32) {
        onMain { [weak self] in
            guard let self, !self.isDestroyed else { return }
            let scale = self.cameraShiftScaleByPitch[self.shiftScaleBucket(tilt)] ?? 1.0
            let cam = self.makeCamera(
                lat: lat, lng: lng, zoom: zoom, bearing: bearing, tilt: tilt,
                topPad: topPad, bottomPad: bottomPad, shiftScale: scale
            )
            // MapKit's own camera animation is interruptible by a pan/pinch; a UIView animation is not.
            self.mapView.setCamera(cam, animated: true)
        }
    }

    func cameraForBounds(north: Double, east: Double, south: Double, west: Double, leftPad: Double, topPad: Double, rightPad: Double, bottomPad: Double) -> AppleCameraState? {
        let spanLngRaw = abs(east - west)
        let width = mapView.bounds.width
        let height = mapView.bounds.height
        // The public MapKit fit knows the real map projection and applies asymmetric padding.
        // Use it for ordinary bounds; keep the short-arc fallback for the antimeridian and for a
        // view that has not been laid out yet.
        if spanLngRaw <= 180.0 && width > 1 && height > 1 {
            let nw = MKMapPoint(CLLocationCoordinate2D(latitude: north, longitude: west))
            let se = MKMapPoint(CLLocationCoordinate2D(latitude: south, longitude: east))
            let minX = min(nw.x, se.x)
            let maxX = max(nw.x, se.x)
            let minY = min(nw.y, se.y)
            let maxY = max(nw.y, se.y)
            let rect = MKMapRect(
                x: minX,
                y: minY,
                width: max(maxX - minX, 1.0),
                height: max(maxY - minY, 1.0)
            )
            let fitted = mapView.mapRectThatFits(
                rect,
                edgePadding: UIEdgeInsets(
                    top: CGFloat(max(topPad, 0.0)),
                    left: CGFloat(max(leftPad, 0.0)),
                    bottom: CGFloat(max(bottomPad, 0.0)),
                    right: CGFloat(max(rightPad, 0.0))
                )
            )
            if fitted.size.width.isFinite && fitted.size.height.isFinite && fitted.size.width > 0 && fitted.size.height > 0 {
                let center = MKCoordinateRegion(fitted).center
                let size = viewSize()
                let metersWide = max(fitted.size.width * MKMetersPerMapPointAtLatitude(center.latitude), 1.0)
                // Same definition as getCameraPosition(): meters across the real view width.
                let z = AppleCameraMath.shared.zoomForWidth(
                    metersAcross: metersWide, lat: center.latitude, widthPt: size.width
                )
                return AppleCameraState(
                    lat: center.latitude,
                    lng: center.longitude,
                    zoom: z,
                    bearing: 0.0,
                    tilt: 0.0
                )
            }
        }

        let midLat = (north + south) * 0.5
        let spanLat = max(abs(north - south), 0.002)
        var spanLng = spanLngRaw
        var midLng = (east + west) * 0.5
        // A route crossing the antimeridian has min/max longitudes near ±180. Fit the short arc,
        // not 358° of the world; keep the centre on the same side as the route.
        if spanLng > 180.0 {
            spanLng = max(360.0 - spanLng, 0.002)
            midLng += 180.0
            while midLng > 180.0 { midLng -= 360.0 }
            while midLng < -180.0 { midLng += 360.0 }
        } else {
            spanLng = max(spanLng, 0.002)
        }

        let w = max(Double(mapView.bounds.width) - leftPad - rightPad, 120.0)
        let h = max(Double(mapView.bounds.height) - topPad - bottomPad, 160.0)
        let cosLat = max(cos(midLat * .pi / 180.0), 0.15)
        let metersX = spanLng * 111_320.0 * cosLat
        let metersY = spanLat * 111_320.0
        let zX = log2(40_075_016.686 * cosLat * w / (512.0 * max(metersX, 100.0)))
        let zY = log2(40_075_016.686 * cosLat * h / (512.0 * max(metersY, 100.0)))
        let zoom = min(min(zX, zY) - 0.35, 17.5)
        let shifted = adjustedCenter(lat: midLat, lng: midLng, zoom: zoom, bearing: 0.0, topPad: topPad, bottomPad: bottomPad)
        return AppleCameraState(lat: shifted.latitude, lng: shifted.longitude, zoom: max(zoom, 2.0), bearing: 0.0, tilt: 0.0)
    }

    func fitBounds(north: Double, east: Double, south: Double, west: Double, leftPad: Double, topPad: Double, rightPad: Double, bottomPad: Double, animated: Bool) {
        onMain { [weak self] in
            guard let self, !self.isDestroyed, self.mapView.bounds.width > 1, self.mapView.bounds.height > 1 else { return }
            let nw = MKMapPoint(CLLocationCoordinate2D(latitude: north, longitude: west))
            let se = MKMapPoint(CLLocationCoordinate2D(latitude: south, longitude: east))
            var rect = MKMapRect(
                x: min(nw.x, se.x),
                y: min(nw.y, se.y),
                width: max(abs(se.x - nw.x), 1.0),
                height: max(abs(se.y - nw.y), 1.0)
            )
            // A very short/vertical maneuver must not make MapKit jump to a few houses. Expand the
            // native rect around its centre; long routes and roundabout entry–exit are unchanged.
            let midLat = (north + south) * 0.5
            let metersPerPoint = MKMetersPerMapPointAtLatitude(midLat)
            let minWidthMeters = 120.0
            let minHeightMeters = 180.0
            let widthMeters = rect.size.width * metersPerPoint
            let heightMeters = rect.size.height * metersPerPoint
            if widthMeters < minWidthMeters {
                let extra = (minWidthMeters / max(metersPerPoint, 1e-9) - rect.size.width) * 0.5
                rect = MKMapRect(x: rect.origin.x - extra, y: rect.origin.y, width: rect.size.width + extra * 2, height: rect.size.height)
            }
            if heightMeters < minHeightMeters {
                let extra = (minHeightMeters / max(metersPerPoint, 1e-9) - rect.size.height) * 0.5
                rect = MKMapRect(x: rect.origin.x, y: rect.origin.y - extra, width: rect.size.width, height: rect.size.height + extra * 2)
            }
            // The preview fit is a flat, readable frame. A pitched camera would make MapKit fit the
            // rect through a trapezoid and the entry/exit would not be at the measured insets.
            let cam = self.mapView.camera
            if cam.pitch > 0.01 || abs(cam.heading) > 0.01 {
                let flat = MKMapCamera(
                    lookingAtCenter: cam.centerCoordinate,
                    fromDistance: cam.centerCoordinateDistance,
                    pitch: 0,
                    heading: 0
                )
                self.mapView.setCamera(flat, animated: false)
            }
            // Native application: MapKit owns the map projection; the edge insets are counted once.
            self.mapView.setVisibleMapRect(
                rect,
                edgePadding: UIEdgeInsets(
                    top: CGFloat(max(topPad, 0.0)),
                    left: CGFloat(max(leftPad, 0.0)),
                    bottom: CGFloat(max(bottomPad, 0.0)),
                    right: CGFloat(max(rightPad, 0.0))
                ),
                animated: animated
            )
        }
    }

    func isReady() -> Bool {
        // The native view must be in a window and have a real size; a created-but-hidden
        // MKMapView with 0x0 bounds must not consume a pending recenter intent.
        mapView.window != nil && mapView.bounds.width > 1 && mapView.bounds.height > 1
    }

    func getCameraPosition() -> AppleCameraState {
        let cam = mapView.camera
        let c = cam.centerCoordinate
        // Report MapLibre's "meters across the view" zoom from MapKit's real camera distance. Using
        // the visible region was pitch-dependent: a tilted view reports a big bounding span, which
        // shifted radar thresholds and made the zoom feed back inconsistently.
        let z = zoomForDistance(cam.centerCoordinateDistance, lat: c.latitude)
        return AppleCameraState(lat: c.latitude, lng: c.longitude, zoom: z, bearing: cam.heading, tilt: Double(cam.pitch))
    }

    func getVisibleBounds() -> AppleBoundsState? {
        guard mapView.bounds.width > 1, mapView.bounds.height > 1 else { return nil }
        let r = mapView.region
        let halfLat = r.span.latitudeDelta * 0.5
        let halfLng = r.span.longitudeDelta * 0.5
        return AppleBoundsState(
            north: min(r.center.latitude + halfLat, 85.0),
            east: r.center.longitude + halfLng,
            south: max(r.center.latitude - halfLat, -85.0),
            west: r.center.longitude - halfLng
        )
    }

    func toScreenPoint(lat: Double, lng: Double) -> AppleScreenPoint? {
        guard mapView.bounds.width > 1 else { return nil }
        let pt = mapView.convert(CLLocationCoordinate2D(latitude: lat, longitude: lng), toPointTo: mapView)
        return AppleScreenPoint(x: Double(pt.x), y: Double(pt.y))
    }

    func fromScreenPoint(x: Double, y: Double) -> LatLng? {
        guard mapView.bounds.width > 1 else { return nil }
        let c = mapView.convert(CGPoint(x: x, y: y), toCoordinateFrom: mapView)
        return LatLng(lat: c.latitude, lng: c.longitude)
    }

    // MARK: - Gestures

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith otherGestureRecognizer: UIGestureRecognizer) -> Bool {
        true
    }

    @objc private func handleMapTap(_ gr: UITapGestureRecognizer) {
        guard gr.state == .ended else { return }
        // The finger-up that ends a long press is not a map tap; the pin it dropped must stay open.
        guard CACurrentMediaTime() >= tapBlockedUntil else { return }
        let pt = gr.location(in: mapView)
        let coord = mapView.convert(pt, toCoordinateFrom: mapView)

        // Check if tap hit an annotation view directly (handled by didSelect).
        if let hit = mapView.hitTest(pt, with: nil) {
            var cursor: UIView? = hit
            while let v = cursor, v !== mapView {
                if v is MKAnnotationView { return }
                cursor = v.superview
            }
        }

        // Check alternative/active route hit test (within ~26 pt of polyline).
        if !renderedPolylines.isEmpty {
            let mapPt = MKMapPoint(coord)
            let metersPerPt = MKMetersPerMapPointAtLatitude(coord.latitude) * (mapView.visibleMapRect.size.width / max(Double(mapView.bounds.width), 1.0))
            let thresholdMeters = max(metersPerPt * 26.0, 35.0)

            var bestAlt: (AuroraPolyline, Double)?
            var bestMain: (AuroraPolyline, Double)?
            for poly in renderedPolylines.values {
                guard poly.routeIndex >= 0 else { continue }
                let d = distanceMeters(from: mapPt, to: poly)
                if d <= thresholdMeters {
                    if poly.isAlternative {
                        if bestAlt == nil || d < bestAlt!.1 { bestAlt = (poly, d) }
                    } else {
                        if bestMain == nil || d < bestMain!.1 { bestMain = (poly, d) }
                    }
                }
            }
            // C3 shared hit policy (`RouteHitTesting`): on a shared corridor the selected route
            // wins even when an alternative's stroke is drawn above it. A diverged alternative
            // wins only when it is clearly nearer than the selected route.
            if let main = bestMain,
               RouteHitTesting.shared.prefersSelected(
                   selectedMeters: main.1,
                   alternativeMeters: bestAlt?.1 ?? Double.infinity,
                   biasMeters: 8.0
               ) {
                callbacks.onRouteTapped(routeIndex: main.0.routeIndex, isAlternative: false, lat: coord.latitude, lng: coord.longitude)
                return
            }
            if let alt = bestAlt {
                callbacks.onRouteTapped(routeIndex: alt.0.routeIndex, isAlternative: true, lat: coord.latitude, lng: coord.longitude)
                return
            }
        }

        callbacks.onMapTapped(lat: coord.latitude, lng: coord.longitude)
    }

    @objc private func handleLongPress(_ gr: UILongPressGestureRecognizer) {
        guard gr.state == .began, gr.numberOfTouches == 1 else { return }
        // A created-but-hidden MKMapView or a zero-size handoff must not consume the one gesture.
        guard mapView.window != nil, mapView.bounds.width > 1, mapView.bounds.height > 1 else { return }
        let pt = gr.location(in: mapView)
        guard mapView.bounds.contains(pt) else { return }
        // A long press on a real pin/POI is not a free-map pin drop; taps there keep selecting it.
        if let hit = mapView.hitTest(pt, with: nil) {
            var cursor: UIView? = hit
            while let v = cursor, v !== mapView {
                if v is MKAnnotationView { return }
                cursor = v.superview
            }
        }
        let coord = mapView.convert(pt, toCoordinateFrom: mapView)
        guard CLLocationCoordinate2DIsValid(coord) else { return }
        let now = CACurrentMediaTime()
        // Some recognizer graphs deliver the same began callback twice (Compose/MapKit handoff).
        if let last = lastLongPressCoordinate, now - lastLongPressAt < 0.6 {
            let here = CLLocation(latitude: coord.latitude, longitude: coord.longitude)
            let previous = CLLocation(latitude: last.latitude, longitude: last.longitude)
            if here.distance(from: previous) < 3.0 { return }
        }
        lastLongPressAt = now
        lastLongPressCoordinate = coord
        tapBlockedUntil = now + 0.9
        callbacks.onMapLongPressed(lat: coord.latitude, lng: coord.longitude)
    }

    @objc private func handleMeasurePress(_ gr: UILongPressGestureRecognizer) {
        guard gr.state == .began, gr.numberOfTouches >= 2 else { return }
        // Only the two real map touches count: overlays and controls are separate views and do not
        // reach this recognizer. Both points are projected with the live map projection.
        let a = mapView.convert(gr.location(ofTouch: 0, in: mapView), toCoordinateFrom: mapView)
        let b = mapView.convert(gr.location(ofTouch: 1, in: mapView), toCoordinateFrom: mapView)
        guard CLLocationCoordinate2DIsValid(a), CLLocationCoordinate2DIsValid(b) else { return }
        callbacks.onMeasurePoints(aLat: a.latitude, aLng: a.longitude, bLat: b.latitude, bLng: b.longitude)
    }

    private func distanceMeters(from pt: MKMapPoint, to polyline: MKPolyline) -> Double {
        let count = polyline.pointCount
        guard count >= 2 else { return .greatestFiniteMagnitude }
        let pts = polyline.points()
        var best = Double.greatestFiniteMagnitude
        for i in 0..<(count - 1) {
            let a = pts[i]
            let b = pts[i + 1]
            let dx = b.x - a.x
            let dy = b.y - a.y
            let lenSq = dx * dx + dy * dy
            let t = lenSq > 0 ? max(0.0, min(1.0, ((pt.x - a.x) * dx + (pt.y - a.y) * dy) / lenSq)) : 0.0
            let proj = MKMapPoint(x: a.x + t * dx, y: a.y + t * dy)
            let d = pt.distance(to: proj)
            if d < best { best = d }
        }
        return best
    }

    // MARK: - MKMapViewDelegate

    func mapView(_ mapView: MKMapView, regionWillChangeAnimated animated: Bool) {
        idleWork?.cancel()
        if isUserCameraGestureActive() {
            // An explicit touch always wins over a follow tick or an in-flight programmatic move.
            callbacks.onGestureStarted()
        }
    }

    func mapViewDidChangeVisibleRegion(_ mapView: MKMapView) {
        updateRouteWidthsIfNeeded()
        // The arrow image does not rotate with the map by itself: keep it pointing along the road
        // as the camera heading changes between GPS fixes.
        if let puck = navPuckAnnotation, let v = mapView.view(for: puck) {
            v.transform = CGAffineTransform(rotationAngle: CGFloat((puck.bearing - mapView.camera.heading) * .pi / 180.0))
        }
        if let user = userAnnotation, user.bearing >= 0.0, let v = mapView.view(for: user) {
            v.transform = CGAffineTransform(rotationAngle: CGFloat((user.bearing - mapView.camera.heading) * .pi / 180.0))
        }
        // F2 chevrons stay road-aligned as the map rotates between snapshot updates.
        for ann in renderedPinAnnotations.values where ann.kind == "transit-direction" {
            guard let v = mapView.view(for: ann) else { continue }
            let bearing = Double(ann.subtitle ?? "0") ?? 0
            v.transform = CGAffineTransform(rotationAngle: CGFloat((bearing - mapView.camera.heading) * .pi / 180.0))
        }
        callbacks.onCameraChanged(camera: getCameraPosition())
    }

    func mapView(_ mapView: MKMapView, regionDidChangeAnimated animated: Bool) {
        // Per-frame follow updates each end a region change; only a real pause is an idle viewport.
        idleWork?.cancel()
        let work = DispatchWorkItem { [weak self] in
            guard let self else { return }
            self.callbacks.onCameraIdle(camera: self.getCameraPosition())
        }
        idleWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.30, execute: work)
    }

    /** MKMapView keeps its pan/pinch/rotate recognizers on nested scroll/container views, not only on itself. */
    private func allGestureRecognizers(in view: UIView) -> [UIGestureRecognizer] {
        var out = view.gestureRecognizers ?? []
        for sub in view.subviews {
            out.append(contentsOf: allGestureRecognizers(in: sub))
        }
        return out
    }

    private func isUserCameraGestureActive() -> Bool {
        for gr in allGestureRecognizers(in: mapView) {
            if gr.state == .began || gr.state == .changed { return true }
        }
        return false
    }

    func mapView(_ mapView: MKMapView, rendererFor overlay: any MKOverlay) -> MKOverlayRenderer {
        guard let poly = overlay as? AuroraPolyline else {
            return MKOverlayRenderer(overlay: overlay)
        }
        // Pure native MapKit vector renderer: no custom raster `draw` pass, so 3D-pitched tile
        // LODs and bends share one uniform stroke width. Casing is its own paired overlay below.
        let renderer = MKPolylineRenderer(polyline: poly)
        renderer.strokeStart = poly.trimStart
        renderer.strokeEnd = poly.trimEnd
        renderer.strokeColor = uiColor(poly.colorHex).withAlphaComponent(poly.lineAlpha)
        renderer.lineWidth = poly.lineWidth
        renderer.lineCap = .round
        renderer.lineJoin = .round
        if poly.isDotted {
            // A nearly zero dash with a round cap is a true dot; the gap leaves city zoom legible.
            renderer.lineDashPattern = [0.1, 5.0]
        } else if poly.isDashed {
            renderer.lineDashPattern = [2, 8]
        }
        return renderer
    }

    func mapView(_ mapView: MKMapView, viewFor annotation: any MKAnnotation) -> MKAnnotationView? {
        guard let ann = annotation as? AuroraAnnotation else { return nil }

        if ann.kind == "user" || ann.kind == "user-stale" {
            let id = "aurora.user"
            let v = mapView.dequeueReusableAnnotationView(withIdentifier: id) ?? MKAnnotationView(annotation: ann, reuseIdentifier: id)
            v.annotation = ann
            v.canShowCallout = false
            v.isUserInteractionEnabled = false
            v.image = makeUserDotImage(style: lastSnapshot?.locationMarkerStyle ?? "classic",
                                       dark: lastSnapshot?.dark ?? false,
                                       satellite: lastSnapshot?.satellite ?? false,
                                       heading: -1.0, stale: ann.kind == "user-stale",
                                       coneHeading: ann.bearing, coneOpacity: ann.coneOpacity)
            let hasCone = ann.kind != "user-stale" && ann.bearing >= 0.0 && ann.coneOpacity > 0.0
            userDotRenderKey = "\(currentMarkerKey):\(ann.kind == "user-stale"):\(hasCone):\(Int((ann.coneOpacity * 20.0).rounded()))"
            v.centerOffset = .zero
            v.transform = ann.bearing >= 0.0
                ? CGAffineTransform(rotationAngle: CGFloat((ann.bearing - mapView.camera.heading) * .pi / 180.0))
                : .identity
            v.displayPriority = .required
            v.zPriority = .max
            return v
        }

        if ann.kind == "puck" {
            let id = "aurora.puck"
            let v = mapView.dequeueReusableAnnotationView(withIdentifier: id) ?? MKAnnotationView(annotation: ann, reuseIdentifier: id)
            v.annotation = ann
            v.canShowCallout = false
            v.image = makeNavArrowImage(style: lastSnapshot?.locationMarkerStyle ?? "classic",
                                        dark: lastSnapshot?.dark ?? false,
                                        satellite: lastSnapshot?.satellite ?? false)
            navPuckMarkerKey = currentMarkerKey
            v.centerOffset = .zero
            v.transform = CGAffineTransform(rotationAngle: CGFloat((ann.bearing - mapView.camera.heading) * .pi / 180.0))
            v.displayPriority = .required
            v.zPriority = .max
            return v
        }

        if ann.kind == "route-time" {
            let id = "aurora.route-time"
            let view = mapView.dequeueReusableAnnotationView(withIdentifier: id) ?? MKAnnotationView(annotation: ann, reuseIdentifier: id)
            view.annotation = ann
            view.canShowCallout = false
            configureMarker(view, ann: ann)
            return view
        }

        if ann.kind == "fuel-price" {
            let id = "aurora.fuel-price"
            let view = mapView.dequeueReusableAnnotationView(withIdentifier: id) ?? MKAnnotationView(annotation: ann, reuseIdentifier: id)
            view.annotation = ann
            view.canShowCallout = false
            configureMarker(view, ann: ann)
            return view
        }

        if ann.kind == "origin" {
            let id = "aurora.origin"
            let v = mapView.dequeueReusableAnnotationView(withIdentifier: id) ?? MKAnnotationView(annotation: ann, reuseIdentifier: id)
            v.annotation = ann
            v.canShowCallout = false
            v.image = makeOriginDotImage()
            v.displayPriority = .required
            return v
        }

        if ann.kind == "signal" || ann.kind.hasPrefix("signal-") {
            let id = "aurora.signal"
            let v = mapView.dequeueReusableAnnotationView(withIdentifier: id) ?? MKAnnotationView(annotation: ann, reuseIdentifier: id)
            v.annotation = ann
            configureSignalView(v, ann: ann)
            return v
        }

        if ann.kind == "saved-dot" {
            let id = "aurora.saved-dot"
            let v = mapView.dequeueReusableAnnotationView(withIdentifier: id) ?? MKAnnotationView(annotation: ann, reuseIdentifier: id)
            v.annotation = ann
            v.canShowCallout = false
            v.image = makeSavedDotImage(uiColor(ann.colorHex))
            v.displayPriority = .defaultHigh
            v.zPriority = .defaultUnselected
            return v
        }

        if ann.kind == "transit-line-label" || ann.kind == "transit-stop-label" {
            let id = "aurora.transit-label"
            let v = mapView.dequeueReusableAnnotationView(withIdentifier: id) ?? MKAnnotationView(annotation: ann, reuseIdentifier: id)
            v.annotation = ann
            // A line label's callout names its modes (shared corridors stay transparent);
            // a stop label remains a plain label above its glyph.
            v.canShowCallout = ann.kind == "transit-line-label"
            v.image = makeTransitLineLabelImage(text: String((ann.title ?? "").prefix(24)))
            v.displayPriority = .defaultLow
            v.zPriority = .defaultUnselected
            return v
        }

        if ann.kind == "transit-direction" {
            // F2: small chevron along the onward path; subtitle carries the bearing (degrees).
            let id = "aurora.transit-direction"
            let v = mapView.dequeueReusableAnnotationView(withIdentifier: id) ?? MKAnnotationView(annotation: ann, reuseIdentifier: id)
            v.annotation = ann
            v.canShowCallout = false
            v.image = makeDirectionChevronImage(colorHex: ann.colorHex)
            let bearing = Double(ann.subtitle ?? "0") ?? 0
            v.transform = CGAffineTransform(rotationAngle: CGFloat((bearing - mapView.camera.heading) * .pi / 180.0))
            v.centerOffset = .zero
            v.displayPriority = .defaultHigh
            v.zPriority = .defaultUnselected
            return v
        }

        if ann.kind == "transit-boarding-ring" {
            let id = "aurora.transit-boarding-ring"
            let v = mapView.dequeueReusableAnnotationView(withIdentifier: id) ?? MKAnnotationView(annotation: ann, reuseIdentifier: id)
            v.annotation = ann
            v.canShowCallout = false
            v.image = makeBoardingRingImage(colorHex: ann.colorHex)
            v.accessibilityLabel = accessibilityTransitLabel(ann)
            v.centerOffset = .zero
            v.displayPriority = .required
            v.zPriority = .max
            return v
        }

        if ann.kind == "transit-stop-dot" {
            let id = "aurora.transit-stop-dot"
            let v = mapView.dequeueReusableAnnotationView(withIdentifier: id) ?? MKAnnotationView(annotation: ann, reuseIdentifier: id)
            v.annotation = ann
            v.canShowCallout = false
            v.image = makeTransitStopDotImage(colorHex: ann.colorHex)
            v.accessibilityLabel = accessibilityTransitLabel(ann)
            v.centerOffset = .zero
            v.displayPriority = .defaultHigh
            v.zPriority = .defaultUnselected
            return v
        }

        if isTransitStopGlyphKind(ann.kind) {
            let id = "aurora.transit-stop"
            let v = mapView.dequeueReusableAnnotationView(withIdentifier: id) ?? MKAnnotationView(annotation: ann, reuseIdentifier: id)
            v.annotation = ann
            v.canShowCallout = false
            v.image = makeTransitStopImage(kind: ann.kind, colorHex: ann.colorHex, selected: ann.isSelectedPin)
            v.accessibilityLabel = accessibilityTransitLabel(ann)
            v.centerOffset = CGPoint(x: 0, y: -10)
            v.displayPriority = ann.isSelectedPin ? .required : .defaultHigh
            v.zPriority = ann.isSelectedPin ? .max : .defaultUnselected
            return v
        }

        if isTransitVehicleKind(ann.kind) {
            let id = "aurora.transit-vehicle"
            let v = mapView.dequeueReusableAnnotationView(withIdentifier: id) ?? MKAnnotationView(annotation: ann, reuseIdentifier: id)
            v.annotation = ann
            v.canShowCallout = false
            v.image = makeTransitVehicleImage(kind: ann.kind, colorHex: ann.colorHex, stale: ann.stale, selected: ann.isSelectedPin)
            v.accessibilityLabel = accessibilityTransitLabel(ann)
            v.centerOffset = CGPoint(x: 0, y: -8)
            v.displayPriority = .defaultHigh
            v.zPriority = .defaultUnselected
            return v
        }

        let reuseId = "aurora.marker"
        let mv = (mapView.dequeueReusableAnnotationView(withIdentifier: reuseId) as? MKMarkerAnnotationView)
            ?? MKMarkerAnnotationView(annotation: ann, reuseIdentifier: reuseId)
        mv.annotation = ann
        configureMarker(mv, ann: ann)
        return mv
    }

    func mapView(_ mapView: MKMapView, didSelect view: MKAnnotationView) {
        if #available(iOS 16.0, *), let feature = view.annotation as? MKMapFeatureAnnotation {
            resolveMapFeature(feature)
            return
        }
        guard let ann = view.annotation as? AuroraAnnotation else { return }
        cancelMapItemRequest()
        if measureMode, ann.pinId != "__user__", ann.pinId != "__puck__" {
            // Measuring: the pin is the second point, not a new selection.
            mapView.deselectAnnotation(ann, animated: false)
            callbacks.onMapTapped(lat: ann.coordinate.latitude, lng: ann.coordinate.longitude)
            return
        }
        if ann.kind == "signal" || ann.kind.hasPrefix("signal-") {
            // Keep the native callout selected: its title and source stay readable without a log.
            return
        }
        if ann.kind == "transit-stop-label" {
            mapView.deselectAnnotation(ann, animated: false)
            return
        }
        if ann.kind == "transit-line-label" {
            // Keep the callout: title is the line name, subtitle its real modes.
            return
        }
        mapView.deselectAnnotation(ann, animated: false)
        if ann.pinId == "__user__" || ann.pinId == "__puck__" || ann.pinId == "origin" { return }
        callbacks.onPinTapped(pinId: ann.pinId)
    }

    /** The iOS 16 selectable-feature path also delivers the annotation itself. */
    func mapView(_ mapView: MKMapView, didSelect annotation: MKAnnotation) {
        if #available(iOS 16.0, *), let feature = annotation as? MKMapFeatureAnnotation {
            resolveMapFeature(feature)
        }
    }

    /**
     * Symbol candidates in preference order. A newer SF Symbol that this iOS version does not
     * know falls through to an older, universally available one, never a blank marker.
     */
    private func symbolNames(for kind: String) -> [String] {
        // Stage D's ordered stops: a real digit inside the circle, with the stop's name in the
        // annotation title. The suffix is bounded by the eight-waypoint itinerary limit.
        if kind.hasPrefix("stop-"), let number = Int(kind.dropFirst(5)), (1...8).contains(number) {
            return ["\(number).circle.fill", "mappin"]
        }
        switch kind {
        case "selected": return ["star.fill"]
        case "home": return ["house.fill"]
        case "work": return ["briefcase.fill"]
        case "parking": return ["p.circle.fill"]
        case "saved": return ["bookmark.fill"]
        case "stop": return ["flag.fill"]
        case "waze": return ["exclamationmark.triangle.fill"]
        case "camera-speed": return ["speedometer"]
        case "camera-plate": return ["camera.fill"]
        case "measure-a": return ["a.circle.fill"]
        case "measure-b": return ["b.circle.fill"]
        case "preview": return ["location.north.circle.fill"]
        case "transit-stop": return ["tram.fill"]
        case "transit-vehicle": return ["bus.fill"]
        case "transit-vehicle-tram": return ["tram.fill"]
        case "transit-vehicle-rail", "transit-vehicle-train", "transit-vehicle-regional_rail": return ["train.side.front.car", "tram.fill"]
        case "transit-vehicle-metro", "transit-vehicle-subway": return ["tram.fill.tunnel", "tram.fill"]
        // Shared Aurora POI keys, one glyph per semantic category.
        case "poi-coffee": return ["cup.and.saucer.fill", "mappin"]
        case "poi-food": return ["fork.knife", "mappin"]
        case "poi-gas": return ["fuelpump.fill", "fuelpump", "mappin"]
        case "poi-groceries": return ["cart.fill", "mappin"]
        case "poi-parking": return ["parkingsign", "p.circle.fill", "mappin"]
        case "poi-hotel": return ["bed.double.fill", "mappin"]
        case "poi-park": return ["leaf.fill", "tree.fill", "mappin"]
        case "poi-health": return ["cross.case.fill", "heart.text.square.fill", "mappin"]
        case "poi-pharmacy": return ["pills.fill", "cross.case.fill", "mappin"]
        case "poi-transit": return ["tram.fill", "mappin"]
        case "poi-money": return ["banknote.fill", "creditcard.fill", "mappin"]
        default: return ["mappin"]
        }
    }

    private func markerGlyph(for kind: String) -> UIImage? {
        if let cached = markerGlyphCache[kind] { return cached }
        for name in symbolNames(for: kind) {
            if let image = UIImage(systemName: name) {
                markerGlyphCache[kind] = image
                return image
            }
        }
        return nil
    }

    private func uiColor(_ hex: Int64) -> UIColor {
        let r = CGFloat((hex >> 16) & 0xFF) / 255.0
        let g = CGFloat((hex >> 8) & 0xFF) / 255.0
        let b = CGFloat(hex & 0xFF) / 255.0
        return UIColor(red: r, green: g, blue: b, alpha: 1.0)
    }

    private func makeSavedDotImage(_ color: UIColor) -> UIImage {
        let size = CGSize(width: 18, height: 18)
        return UIGraphicsImageRenderer(size: size).image { ctx in
            let cg = ctx.cgContext
            UIColor.white.setFill()
            cg.fillEllipse(in: CGRect(x: 0.5, y: 0.5, width: 17, height: 17))
            color.setFill()
            cg.fillEllipse(in: CGRect(x: 3.5, y: 3.5, width: 11, height: 11))
        }
    }

    private func markerColors(style: String, dark: Bool, satellite: Bool) -> (fill: UIColor, rim: UIColor, glyph: UIColor) {
        let light = !(dark || satellite)
        let rim = light
            ? UIColor(red: 0.043, green: 0.082, blue: 0.149, alpha: 1.0)
            : UIColor.white
        let glyph = light
            ? UIColor.white
            : UIColor(red: 0.043, green: 0.082, blue: 0.149, alpha: 1.0)
        let fill: UIColor
        switch style {
        case "arrow_3d":
            fill = light ? UIColor(red: 0.357, green: 0.129, blue: 0.714, alpha: 1.0)
                         : UIColor(red: 0.769, green: 0.710, blue: 0.992, alpha: 1.0)
        case "car":
            fill = light ? UIColor(red: 0.573, green: 0.251, blue: 0.055, alpha: 1.0)
                         : UIColor(red: 1.0, green: 0.820, blue: 0.502, alpha: 1.0)
        case "walking_compass":
            fill = light ? UIColor(red: 0.024, green: 0.373, blue: 0.275, alpha: 1.0)
                         : UIColor(red: 0.525, green: 0.937, blue: 0.675, alpha: 1.0)
        default:
            fill = light ? UIColor(red: 0.043, green: 0.239, blue: 0.569, alpha: 1.0)
                         : UIColor(red: 0.541, green: 0.706, blue: 0.973, alpha: 1.0)
        }
        return (fill, rim, glyph)
    }

    private func makeUserDotImage(
        style: String = "classic",
        dark: Bool = false,
        satellite: Bool = false,
        heading: Double,
        stale: Bool = false,
        coneHeading: Double = -1.0,
        coneOpacity: Double = 0.0
    ) -> UIImage {
        let hasCone = !stale && coneHeading >= 0.0 && coneOpacity > 0.0
        let side: CGFloat = hasCone ? 120 : 34
        let mid = side / 2
        let size = CGSize(width: side, height: side)
        let colors = markerColors(style: style, dark: dark, satellite: satellite)
        return UIGraphicsImageRenderer(size: size).image { ctx in
            let cg = ctx.cgContext
            if hasCone {
                let cone = UIBezierPath()
                cone.move(to: CGPoint(x: mid, y: mid))
                cone.addLine(to: CGPoint(x: mid + 20, y: 18))
                cone.addQuadCurve(to: CGPoint(x: mid - 20, y: 18), controlPoint: CGPoint(x: mid, y: 8))
                cone.close()
                UIColor(red: 0.0, green: 0.62, blue: 0.96, alpha: 0.16 * CGFloat(coneOpacity)).setFill()
                cone.fill()
            }
            if stale {
                UIColor(red: 0.39, green: 0.45, blue: 0.55, alpha: 0.18).setFill()
                cg.fillEllipse(in: CGRect(x: mid - 15, y: mid - 15, width: 30, height: 30))
                UIColor(white: 1.0, alpha: 0.82).setFill()
                cg.fillEllipse(in: CGRect(x: mid - 9, y: mid - 9, width: 18, height: 18))
                UIColor(red: 0.39, green: 0.45, blue: 0.55, alpha: 0.72).setFill()
                cg.fillEllipse(in: CGRect(x: mid - 6, y: mid - 6, width: 12, height: 12))
                return
            }
            switch style {
            case "arrow_3d":
                let path = UIBezierPath()
                path.move(to: CGPoint(x: mid, y: mid - 14))
                path.addLine(to: CGPoint(x: mid + 11, y: mid + 13))
                path.addLine(to: CGPoint(x: mid, y: mid + 7))
                path.addLine(to: CGPoint(x: mid - 11, y: mid + 13))
                path.close()
                colors.rim.setStroke()
                path.lineWidth = 4
                path.lineJoinStyle = .round
                path.stroke()
                colors.fill.setFill()
                path.fill()
            case "car":
                colors.rim.setFill()
                cg.fillEllipse(in: CGRect(x: mid - 14, y: mid - 14, width: 28, height: 28))
                colors.fill.setFill()
                cg.fillEllipse(in: CGRect(x: mid - 11, y: mid - 11, width: 22, height: 22))
                let body = UIBezierPath(roundedRect: CGRect(x: mid - 6, y: mid - 8, width: 12, height: 16), cornerRadius: 4)
                colors.glyph.setFill()
                body.fill()
                colors.fill.setFill()
                cg.fill(CGRect(x: mid - 4.5, y: mid - 5, width: 9, height: 4))
            case "walking_compass":
                colors.rim.setFill()
                cg.fillEllipse(in: CGRect(x: mid - 14, y: mid - 14, width: 28, height: 28))
                colors.fill.setFill()
                cg.fillEllipse(in: CGRect(x: mid - 11, y: mid - 11, width: 22, height: 22))
                colors.glyph.setStroke()
                cg.setLineWidth(1.4)
                cg.strokeEllipse(in: CGRect(x: mid - 8, y: mid - 8, width: 16, height: 16))
                drawWalkingGlyph(cg: cg, center: CGPoint(x: mid, y: mid), scale: 1.0, color: colors.glyph)
            default:
                UIColor(red: 0.0, green: 0.38, blue: 1.0, alpha: 0.20).setFill()
                cg.fillEllipse(in: CGRect(x: mid - 15, y: mid - 15, width: 30, height: 30))
                colors.rim.setFill()
                cg.fillEllipse(in: CGRect(x: mid - 9, y: mid - 9, width: 18, height: 18))
                colors.fill.setFill()
                cg.fillEllipse(in: CGRect(x: mid - 6, y: mid - 6, width: 12, height: 12))
            }
        }
    }

    /** Standard walking figure used by the compass marker. */
    private func drawWalkingGlyph(cg: CGContext, center: CGPoint, scale: CGFloat, color: UIColor = .white) {
        color.setFill()
        color.setStroke()
        cg.setLineWidth(1.8 * scale)
        cg.setLineCap(.round)
        cg.fillEllipse(in: CGRect(x: center.x - 2.0 * scale, y: center.y - 7.0 * scale,
                                  width: 4.0 * scale, height: 4.0 * scale))
        cg.move(to: CGPoint(x: center.x, y: center.y - 3.0 * scale))
        cg.addLine(to: CGPoint(x: center.x - 2.0 * scale, y: center.y + 3.0 * scale))
        cg.addLine(to: CGPoint(x: center.x - 5.0 * scale, y: center.y + 7.0 * scale))
        cg.move(to: CGPoint(x: center.x - 2.0 * scale, y: center.y + 3.0 * scale))
        cg.addLine(to: CGPoint(x: center.x + 4.0 * scale, y: center.y + 7.0 * scale))
        cg.move(to: CGPoint(x: center.x, y: center.y - 1.0 * scale))
        cg.addLine(to: CGPoint(x: center.x + 5.0 * scale, y: center.y + 1.0 * scale))
        cg.strokePath()
    }

    private func makeOriginDotImage() -> UIImage {
        let size = CGSize(width: 22, height: 22)
        return UIGraphicsImageRenderer(size: size).image { ctx in
            let cg = ctx.cgContext
            UIColor.white.setFill()
            cg.fillEllipse(in: CGRect(x: 1, y: 1, width: 20, height: 20))
            UIColor(red: 0.0, green: 0.33, blue: 1.0, alpha: 1.0).setStroke()
            cg.setLineWidth(4)
            cg.strokeEllipse(in: CGRect(x: 4, y: 4, width: 14, height: 14))
        }
    }

    /** A readable traffic-light symbol (three recognisable lamps), never a live signal state. */
    private func makeTrafficSignalImage() -> UIImage {
        let size = CGSize(width: 26, height: 38)
        return UIGraphicsImageRenderer(size: size).image { ctx in
            let cg = ctx.cgContext
            let body = UIBezierPath(roundedRect: CGRect(x: 3, y: 2, width: 20, height: 34), cornerRadius: 6)
            UIColor(red: 0.05, green: 0.07, blue: 0.12, alpha: 1.0).setFill()
            body.fill()
            UIColor.white.withAlphaComponent(0.9).setStroke()
            body.lineWidth = 1.5
            body.stroke()
            let lamps: [(CGFloat, UIColor)] = [
                (10, UIColor(red: 0.95, green: 0.26, blue: 0.26, alpha: 1.0)),
                (19, UIColor(red: 0.98, green: 0.70, blue: 0.16, alpha: 1.0)),
                (28, UIColor(red: 0.15, green: 0.80, blue: 0.42, alpha: 1.0)),
            ]
            for (y, color) in lamps {
                color.setFill()
                cg.fillEllipse(in: CGRect(x: 9, y: y, width: 8, height: 8))
            }
        }
    }

    private func makeSignalImage(kind: String) -> UIImage {
        switch kind {
        case "signal-stop": return makeStopSignImage()
        case "signal-pedestrian": return makePedestrianCrossingImage()
        case "signal-level-crossing": return makeLevelCrossingImage()
        case "signal-railway-crossing": return makeRailwayCrossingImage()
        case "signal-railway": return makeRailwaySignalImage()
        default: return makeTrafficSignalImage()
        }
    }

    /** A mapped STOP sign: red octagon and white STOP text, not a live signal state. */
    private func makeStopSignImage() -> UIImage {
        let size = CGSize(width: 30, height: 30)
        return UIGraphicsImageRenderer(size: size).image { _ in
            let path = UIBezierPath()
            let cx: CGFloat = 15, cy: CGFloat = 15, r: CGFloat = 13
            for i in 0..<8 {
                let angle = CGFloat.pi / 8 + CGFloat(i) * CGFloat.pi / 4
                let p = CGPoint(x: cx + r * cos(angle), y: cy + r * sin(angle))
                if i == 0 { path.move(to: p) } else { path.addLine(to: p) }
            }
            path.close()
            UIColor(red: 0.73, green: 0.11, blue: 0.11, alpha: 1.0).setFill()
            path.fill()
            UIColor.white.setStroke()
            path.lineWidth = 1.8
            path.stroke()
            let text = "STOP" as NSString
            let attributes: [NSAttributedString.Key: Any] = [
                .font: UIFont.systemFont(ofSize: 7.6, weight: .heavy),
                .foregroundColor: UIColor.white,
            ]
            let textSize = text.size(withAttributes: attributes)
            text.draw(at: CGPoint(x: (30 - textSize.width) / 2, y: (30 - textSize.height) / 2), withAttributes: attributes)
        }
    }

    /** A mapped pedestrian crossing, distinct from a railway crossing and a traffic light. */
    private func makePedestrianCrossingImage() -> UIImage {
        let size = CGSize(width: 26, height: 26)
        return UIGraphicsImageRenderer(size: size).image { _ in
            let bg = UIBezierPath(roundedRect: CGRect(x: 1, y: 1, width: 24, height: 24), cornerRadius: 7)
            UIColor.white.setFill()
            bg.fill()
            UIColor(red: 0.06, green: 0.46, blue: 0.43, alpha: 1.0).setStroke()
            bg.lineWidth = 2
            bg.stroke()
            let config = UIImage.SymbolConfiguration(pointSize: 13, weight: .bold)
            if let glyph = UIImage(systemName: "figure.walk", withConfiguration: config)?
                .withTintColor(UIColor(red: 0.06, green: 0.46, blue: 0.43, alpha: 1.0), renderingMode: .alwaysOriginal) {
                glyph.draw(in: CGRect(x: 6.5, y: 6.5, width: 13, height: 13))
            }
        }
    }

    /** The red-and-white saltire of a road level crossing; no claimed barrier or light state. */
    private func makeLevelCrossingImage() -> UIImage {
        let size = CGSize(width: 30, height: 30)
        return UIGraphicsImageRenderer(size: size).image { _ in
            let outer = UIBezierPath(roundedRect: CGRect(x: 0.5, y: 0.5, width: 29, height: 29), cornerRadius: 8)
            UIColor.white.setFill()
            outer.fill()
            let inner = UIBezierPath(roundedRect: CGRect(x: 2.5, y: 2.5, width: 25, height: 25), cornerRadius: 6)
            UIColor(red: 0.73, green: 0.11, blue: 0.11, alpha: 1.0).setFill()
            inner.fill()
            let cross = UIBezierPath()
            cross.move(to: CGPoint(x: 8, y: 8))
            cross.addLine(to: CGPoint(x: 22, y: 22))
            cross.move(to: CGPoint(x: 22, y: 8))
            cross.addLine(to: CGPoint(x: 8, y: 22))
            cross.lineWidth = 4
            cross.lineCapStyle = .round
            UIColor.white.setStroke()
            cross.stroke()
        }
    }

    /**
     * A mapped pedestrian rail crossing shares the same red-and-white crossing saltire as a level
     * crossing. It is never drawn as a walking figure, and the two kinds stay separate annotations.
     */
    private func makeRailwayCrossingImage() -> UIImage {
        makeLevelCrossingImage()
    }

    /** A railway mast with two neutral lamps; it never pretends to show the current aspect. */
    private func makeRailwaySignalImage() -> UIImage {
        let size = CGSize(width: 22, height: 30)
        return UIGraphicsImageRenderer(size: size).image { ctx in
            let cg = ctx.cgContext
            UIColor(red: 0.20, green: 0.25, blue: 0.33, alpha: 1.0).setFill()
            cg.fill(CGRect(x: 9, y: 13, width: 4, height: 17))
            let head = UIBezierPath(roundedRect: CGRect(x: 2, y: 1, width: 18, height: 19), cornerRadius: 5)
            UIColor.white.setFill()
            head.fill()
            let inner = UIBezierPath(roundedRect: CGRect(x: 3.5, y: 2.5, width: 15, height: 16), cornerRadius: 4)
            UIColor(red: 0.12, green: 0.16, blue: 0.24, alpha: 1.0).setFill()
            inner.fill()
            UIColor(red: 0.89, green: 0.91, blue: 0.94, alpha: 1.0).setFill()
            cg.fillEllipse(in: CGRect(x: 8, y: 5, width: 6, height: 6))
            cg.fillEllipse(in: CGRect(x: 8, y: 12, width: 6, height: 6))
        }
    }

    /** A small pill with a line name; never a marker, so it reads as a label on the network. */
    private func makeTransitLineLabelImage(text: String) -> UIImage? {
        if text.isEmpty { return nil }
        return cachedTransitImage("label|\(text)") {
            let font = UIFont.systemFont(ofSize: 10, weight: .semibold)
            let attrs: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: UIColor.white]
            let textSize = (text as NSString).size(withAttributes: attrs)
            let rect = CGRect(x: 0, y: 0, width: max(24, textSize.width + 12), height: textSize.height + 6)
            let renderer = UIGraphicsImageRenderer(size: rect.size)
            return renderer.image { _ in
                let path = UIBezierPath(roundedRect: rect, cornerRadius: 5)
                UIColor(white: 0.03, alpha: 0.72).setFill()
                path.fill()
                (text as NSString).draw(at: CGPoint(x: 6, y: 3), withAttributes: attrs)
            }
        }
    }

    /** Every transit glyph kind; the label kind is separate and must never match a stop marker. */
    private func isTransitStopGlyphKind(_ kind: String) -> Bool {
        switch kind {
        case "transit-stop", "transit-stop-tram", "transit-stop-bus", "transit-stop-trolleybus",
             "transit-stop-metro", "transit-stop-train", "transit-stop-coach", "transit-stop-ferry",
             "transit-stop-mixed", "transit-stop-other":
            return true
        default:
            return false
        }
    }

    /** The provider's parent station mode, with a compact hub for a genuine multi-mode stop. */
    private func transitGlyphSymbol(for kind: String) -> String {
        switch kind {
        case "transit-stop-tram": return "tram.fill"
        case "transit-stop-bus": return "bus.fill"
        case "transit-stop-trolleybus": return "cablecar.fill"
        case "transit-stop-coach": return "bus.doubledecker.fill"
        case "transit-stop-metro": return "tram.fill.tunnel"
        case "transit-stop-train": return "train.side.front.car"
        case "transit-stop-ferry": return "sailboat.fill"
        case "transit-stop-mixed": return "arrow.triangle.swap"
        default: return "mappin"
        }
    }

    private func isTransitVehicleKind(_ kind: String) -> Bool {
        kind.hasPrefix("transit-vehicle-")
    }

    private func transitVehicleGlyphSymbol(for kind: String) -> String {
        transitGlyphSymbol(for: kind.replacingOccurrences(of: "transit-vehicle-", with: "transit-stop-"))
    }

    private func accessibilityTransitLabel(_ ann: AuroraAnnotation) -> String {
        [ann.title, ann.subtitle].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: ", ")
    }

    private func cachedTransitImage(_ key: String, build: () -> UIImage) -> UIImage {
        if let cached = transitImageCache[key] { return cached }
        if transitImageCache.count >= 256 { transitImageCache.removeAll(keepingCapacity: true) }
        let image = build()
        transitImageCache[key] = image
        return image
    }

    /** City-overview station dot: the serving line's colour disc with a white ring. Cached. */
    private func makeTransitStopDotImage(colorHex: Int64) -> UIImage {
        cachedTransitImage("dot|\(colorHex)") {
            let size = CGSize(width: 16, height: 16)
            return UIGraphicsImageRenderer(size: size).image { ctx in
                let cg = ctx.cgContext
                UIColor.white.setFill()
                cg.fillEllipse(in: CGRect(x: 1, y: 1, width: 14, height: 14))
                uiColor(colorHex).setFill()
                cg.fillEllipse(in: CGRect(x: 3.5, y: 3.5, width: 9, height: 9))
            }
        }
    }

    /** A mode glyph; the selected one is a filled marker, not a hidden state. */
    private func makeTransitStopImage(kind: String, colorHex: Int64, selected: Bool) -> UIImage {
        cachedTransitImage("stop|\(kind)|\(colorHex)|\(selected ? 1 : 0)") {
            buildTransitStopImage(kind: kind, colorHex: colorHex, selected: selected)
        }
    }

    private func buildTransitStopImage(kind: String, colorHex: Int64, selected: Bool) -> UIImage {
        let size = CGSize(width: 24, height: 24)
        return UIGraphicsImageRenderer(size: size).image { ctx in
            let cg = ctx.cgContext
            let color = uiColor(colorHex)
            UIColor.white.setFill()
            cg.fillEllipse(in: CGRect(x: 1.5, y: 1.5, width: 21, height: 21))
            if selected {
                color.setFill()
                cg.fillEllipse(in: CGRect(x: 3.5, y: 3.5, width: 17, height: 17))
            } else {
                color.setStroke()
                cg.setLineWidth(2.5)
                cg.strokeEllipse(in: CGRect(x: 4, y: 4, width: 16, height: 16))
            }
            let config = UIImage.SymbolConfiguration(pointSize: 10, weight: .bold)
            let symbol = UIImage(systemName: transitGlyphSymbol(for: kind), withConfiguration: config)
                ?? UIImage(systemName: "bus.fill", withConfiguration: config)
            if let glyph = symbol?
                .withTintColor(selected ? .white : color, renderingMode: .alwaysOriginal) {
                glyph.draw(in: CGRect(x: 7, y: 7, width: 10, height: 10))
            } else {
                (selected ? UIColor.white : color).setFill()
                cg.fillEllipse(in: CGRect(x: 10, y: 10, width: 4, height: 4))
            }
        }
    }

    /** Native live-vehicle badge: provider colour disc, white verified mode glyph, grey when stale. */
    private func makeTransitVehicleImage(kind: String, colorHex: Int64, stale: Bool, selected: Bool = false) -> UIImage {
        cachedTransitImage("vehicle|\(kind)|\(colorHex)|\(stale ? 1 : 0)|\(selected ? 1 : 0)") {
            // G: fresh/stale/selected differ by SHAPE too — stale is a hollow ring (no solid
            // fill, no glyph), selected adds a thick outer ring; fresh keeps the solid glyph.
            let size = CGSize(width: 32, height: 32)
            return UIGraphicsImageRenderer(size: size).image { ctx in
                let cg = ctx.cgContext
                let color = stale ? UIColor(red: 0.58, green: 0.64, blue: 0.72, alpha: 1.0) : uiColor(colorHex)
                if selected {
                    UIColor.white.setStroke()
                    let ring = UIBezierPath(ovalIn: CGRect(x: 1, y: 1, width: 30, height: 30))
                    ring.lineWidth = 3.5
                    ring.stroke()
                } else {
                    UIColor.white.setFill()
                    cg.fillEllipse(in: CGRect(x: 2, y: 2, width: 28, height: 28))
                }
                if stale {
                    color.setStroke()
                    let hollow = UIBezierPath(ovalIn: CGRect(x: 6, y: 6, width: 20, height: 20))
                    hollow.lineWidth = 3
                    hollow.stroke()
                } else {
                    color.setFill()
                    cg.fillEllipse(in: CGRect(x: 4, y: 4, width: 24, height: 24))
                    let config = UIImage.SymbolConfiguration(pointSize: 12, weight: .bold)
                    let symbolName = transitVehicleGlyphSymbol(for: kind)
                    let glyph = UIImage(systemName: symbolName, withConfiguration: config)
                        ?? UIImage(systemName: "bus.fill", withConfiguration: config)
                    if let glyph {
                        glyph.withTintColor(.white, renderingMode: .alwaysOriginal)
                            .draw(in: CGRect(x: 10, y: 10, width: 12, height: 12))
                    }
                }
            }
        }
    }

    /** F2 prominent boarding ring matching MapLibre: white halo, accent ring, solid centre. */
    private func makeBoardingRingImage(colorHex: Int64) -> UIImage {
        cachedTransitImage("boarding-ring|\(colorHex)") {
            let size = CGSize(width: 36, height: 36)
            return UIGraphicsImageRenderer(size: size).image { _ in
                let color = uiColor(colorHex)
                UIColor.white.setFill()
                UIBezierPath(ovalIn: CGRect(x: 1, y: 1, width: 34, height: 34)).fill()
                color.setStroke()
                let ring = UIBezierPath(ovalIn: CGRect(x: 4, y: 4, width: 28, height: 28))
                ring.lineWidth = 5
                ring.stroke()
                color.setFill()
                UIBezierPath(ovalIn: CGRect(x: 12, y: 12, width: 12, height: 12)).fill()
            }
        }
    }

    /** F2 direction chevron drawn pointing up; the annotation view rotates it to its bearing. */
    private func makeDirectionChevronImage(colorHex: Int64) -> UIImage {
        let size = CGSize(width: 22, height: 22)
        return UIGraphicsImageRenderer(size: size).image { ctx in
            let path = UIBezierPath()
            path.move(to: CGPoint(x: 5, y: 15))
            path.addLine(to: CGPoint(x: 11, y: 7))
            path.addLine(to: CGPoint(x: 17, y: 15))
            path.lineCapStyle = .round
            path.lineJoinStyle = .round
            UIColor.white.setStroke()
            path.lineWidth = 5
            path.stroke()
            uiColor(colorHex).setStroke()
            path.lineWidth = 3
            path.stroke()
            _ = ctx
        }
    }

    private func makeNavArrowImage(style: String = "classic", dark: Bool = false, satellite: Bool = false) -> UIImage {
        let size = CGSize(width: 44, height: 44)
        let colors = markerColors(style: style, dark: dark, satellite: satellite)
        return UIGraphicsImageRenderer(size: size).image { ctx in
            let cg = ctx.cgContext
            switch style {
            case "car":
                colors.rim.setFill()
                cg.fillEllipse(in: CGRect(x: 4, y: 4, width: 36, height: 36))
                colors.fill.setFill()
                cg.fillEllipse(in: CGRect(x: 8, y: 8, width: 28, height: 28))
                let body = UIBezierPath(roundedRect: CGRect(x: 15, y: 11, width: 14, height: 22), cornerRadius: 5)
                colors.glyph.setFill()
                body.fill()
                colors.fill.setFill()
                cg.fill(CGRect(x: 17, y: 15, width: 10, height: 5))
                cg.fill(CGRect(x: 17, y: 25, width: 10, height: 4))
            case "walking_compass":
                colors.rim.setFill()
                cg.fillEllipse(in: CGRect(x: 3, y: 3, width: 38, height: 38))
                colors.fill.setFill()
                cg.fillEllipse(in: CGRect(x: 7, y: 7, width: 30, height: 30))
                colors.glyph.setStroke()
                cg.setLineWidth(1.8)
                cg.strokeEllipse(in: CGRect(x: 10, y: 10, width: 24, height: 24))
                drawWalkingGlyph(cg: cg, center: CGPoint(x: 22, y: 22), scale: 1.35, color: colors.glyph)
            default:
                let path = UIBezierPath()
                path.move(to: CGPoint(x: 22, y: 4))
                path.addLine(to: CGPoint(x: 36, y: 36))
                path.addLine(to: CGPoint(x: 22, y: 29))
                path.addLine(to: CGPoint(x: 8, y: 36))
                path.close()
                colors.rim.setStroke()
                path.lineWidth = 4
                path.lineJoinStyle = .round
                path.stroke()
                colors.fill.setFill()
                path.fill()
                if style == "arrow_3d" {
                    colors.glyph.withAlphaComponent(0.28).setFill()
                    let shade = UIBezierPath()
                    shade.move(to: CGPoint(x: 22, y: 4))
                    shade.addLine(to: CGPoint(x: 36, y: 36))
                    shade.addLine(to: CGPoint(x: 22, y: 29))
                    shade.close()
                    shade.fill()
                }
            }
        }
    }
}
