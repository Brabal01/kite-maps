import Foundation
import KiteShared
import MapKit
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
    let kind: String
    let colorHex: Int64
    let isSelectedPin: Bool
    var bearing: Double = 0.0

    init(
        pinId: String,
        coordinate: CLLocationCoordinate2D,
        title: String?,
        subtitle: String?,
        kind: String,
        colorHex: Int64,
        isSelectedPin: Bool,
        bearing: Double = 0.0
    ) {
        self.pinId = pinId
        self.coordinate = coordinate
        self.title = title
        self.subtitle = subtitle
        self.kind = kind
        self.colorHex = colorHex
        self.isSelectedPin = isSelectedPin
        self.bearing = bearing
        super.init()
    }
}

private final class AuroraPolyline: MKPolyline {
    var lineId: String = ""
    var colorHex: Int64 = 0x0055FF
    var lineWidth: CGFloat = 7.5
    var isDashed: Bool = false
    var isAlternative: Bool = false
    var routeIndex: Int32 = -1
}

private final class AppleMapHostController: NSObject, AppleMapController, MKMapViewDelegate, UIGestureRecognizerDelegate {
    let mapView: MKMapView
    private let callbacks: any AppleMapCallbacks

    private var lastDark: Bool?
    private var lastSatellite: Bool?
    private var lastTraffic: Bool?
    private var lastPolylineSignature: String = ""
    private var lastPinSignature: String = ""

    private var userAnnotation: AuroraAnnotation?
    private var navPuckAnnotation: AuroraAnnotation?
    private var renderedPolylines: [AuroraPolyline] = []
    private var renderedPinAnnotations: [AuroraAnnotation] = []
    private var isProgrammaticCameraMove = false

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

        let tap = UITapGestureRecognizer(target: self, action: #selector(handleMapTap(_:)))
        tap.cancelsTouchesInView = false
        tap.delegate = self
        mapView.addGestureRecognizer(tap)

        let longPress = UILongPressGestureRecognizer(target: self, action: #selector(handleLongPress(_:)))
        longPress.minimumPressDuration = 0.55
        longPress.delegate = self
        mapView.addGestureRecognizer(longPress)

        applyMapConfiguration(dark: true, satellite: false, traffic: true)
    }

    func destroy() {
        mapView.delegate = nil
        mapView.removeOverlays(mapView.overlays)
        mapView.removeAnnotations(mapView.annotations)
    }

    private func onMain(_ block: @escaping () -> Void) {
        if Thread.isMainThread { block() } else { DispatchQueue.main.async(execute: block) }
    }

    // MARK: - Rendering Snapshot

    func render(snapshot: MapRenderSnapshot) {
        onMain { [weak self] in
            self?.applySnapshotOnMain(snapshot)
        }
    }

    private func applySnapshotOnMain(_ snapshot: MapRenderSnapshot) {
        applyMapConfiguration(dark: snapshot.dark, satellite: snapshot.satellite, traffic: snapshot.showTraffic)
        updateUserLocation(snapshot)
        updatePolylines(snapshot.polylines)
        updatePins(snapshot.pins)
    }

    private func applyMapConfiguration(dark: Bool, satellite: Bool, traffic: Bool) {
        if lastDark == dark && lastSatellite == satellite && lastTraffic == traffic { return }
        lastDark = dark
        lastSatellite = satellite
        lastTraffic = traffic

        mapView.overrideUserInterfaceStyle = dark ? .dark : .light
        if satellite {
            let cfg = MKHybridMapConfiguration(elevationStyle: .realistic)
            cfg.showsTraffic = traffic
            cfg.pointOfInterestFilter = .includingAll
            mapView.preferredConfiguration = cfg
        } else {
            let cfg = MKStandardMapConfiguration(elevationStyle: .realistic, emphasisStyle: .default)
            cfg.showsTraffic = traffic
            cfg.pointOfInterestFilter = .includingAll
            mapView.preferredConfiguration = cfg
        }
    }

    private func updateUserLocation(_ snapshot: MapRenderSnapshot) {
        if !snapshot.hasUserLocation {
            if let existing = userAnnotation {
                mapView.removeAnnotation(existing)
                userAnnotation = nil
            }
            return
        }
        let coord = CLLocationCoordinate2D(latitude: snapshot.userLat, longitude: snapshot.userLng)
        if let existing = userAnnotation {
            existing.coordinate = coord
            existing.bearing = snapshot.hasUserHeading ? snapshot.userHeading : -1.0
            if let v = mapView.view(for: existing) {
                v.image = makeUserDotImage(heading: existing.bearing)
            }
        } else {
            let ann = AuroraAnnotation(
                pinId: "__user__",
                coordinate: coord,
                title: nil,
                subtitle: nil,
                kind: "user",
                colorHex: 0x0055FF,
                isSelectedPin: false,
                bearing: snapshot.hasUserHeading ? snapshot.userHeading : -1.0
            )
            userAnnotation = ann
            mapView.addAnnotation(ann)
        }
    }

    private func updatePolylines(_ items: [MapPolylineItem]) {
        let sig = items.map { "\($0.id):\($0.coords.count):\($0.colorHex):\($0.width):\($0.dashed)" }.joined(separator: "|")
        if sig == lastPolylineSignature { return }
        lastPolylineSignature = sig

        if !renderedPolylines.isEmpty {
            mapView.removeOverlays(renderedPolylines)
            renderedPolylines.removeAll()
        }

        var next: [AuroraPolyline] = []
        for item in items {
            let count = item.coords.count
            guard count >= 2 else { continue }
            var coords = [CLLocationCoordinate2D]()
            coords.reserveCapacity(count)
            for pt in item.coords {
                coords.append(CLLocationCoordinate2D(latitude: pt.lat, longitude: pt.lng))
            }
            let poly = AuroraPolyline(coordinates: &coords, count: coords.count)
            poly.lineId = item.id
            poly.colorHex = item.colorHex
            poly.lineWidth = CGFloat(item.width)
            poly.isDashed = item.dashed
            poly.isAlternative = item.isAlternative
            poly.routeIndex = item.routeIndex
            next.append(poly)
        }
        renderedPolylines = next
        if !next.isEmpty {
            mapView.addOverlays(next, level: .aboveRoads)
        }
    }

    private func updatePins(_ items: [MapPinItem]) {
        let sig = items.map { "\($0.id):\($0.lat),\($0.lng):\($0.title):\($0.selected):\($0.colorHex)" }.joined(separator: "|")
        if sig == lastPinSignature { return }
        lastPinSignature = sig

        if !renderedPinAnnotations.isEmpty {
            mapView.removeAnnotations(renderedPinAnnotations)
            renderedPinAnnotations.removeAll()
        }

        var next: [AuroraAnnotation] = []
        next.reserveCapacity(items.count)
        for item in items {
            let ann = AuroraAnnotation(
                pinId: item.id,
                coordinate: CLLocationCoordinate2D(latitude: item.lat, longitude: item.lng),
                title: item.title.isEmpty ? nil : item.title,
                subtitle: item.subtitle.isEmpty ? nil : item.subtitle,
                kind: item.kind,
                colorHex: item.colorHex,
                isSelectedPin: item.selected
            )
            next.append(ann)
        }
        renderedPinAnnotations = next
        if !next.isEmpty {
            mapView.addAnnotations(next)
        }
    }

    func setNavPuck(lat: Double, lng: Double, bearing: Double, visible: Bool) {
        onMain { [weak self] in
            guard let self else { return }
            if !visible {
                if let existing = self.navPuckAnnotation {
                    self.mapView.removeAnnotation(existing)
                    self.navPuckAnnotation = nil
                }
                return
            }
            let coord = CLLocationCoordinate2D(latitude: lat, longitude: lng)
            if let existing = self.navPuckAnnotation {
                existing.coordinate = coord
                existing.bearing = bearing
                if let v = self.mapView.view(for: existing) {
                    v.transform = CGAffineTransform(rotationAngle: CGFloat((bearing - self.mapView.camera.heading) * .pi / 180.0))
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
                self.mapView.addAnnotation(ann)
            }
        }
    }

    // MARK: - Camera Control

    private func distanceForZoom(_ zoom: Double, lat: Double) -> CLLocationDistance {
        let widthPt = max(Double(mapView.bounds.width), 375.0)
        let cosLat = max(cos(lat * .pi / 180.0), 0.15)
        let metersAcross = 40_075_016.686 * cosLat * widthPt / (512.0 * pow(2.0, min(max(zoom, 1.0), 20.0)))
        return max(metersAcross * 1.45, 60.0)
    }

    private func zoomForDistance(_ distance: CLLocationDistance, lat: Double) -> Double {
        let widthPt = max(Double(mapView.bounds.width), 375.0)
        let cosLat = max(cos(lat * .pi / 180.0), 0.15)
        let metersAcross = max(distance / 1.45, 20.0)
        let z = log2(40_075_016.686 * cosLat * widthPt / (512.0 * metersAcross))
        return min(max(z, 1.0), 20.0)
    }

    private func adjustedCenter(lat: Double, lng: Double, zoom: Double, bearing: Double, topPad: Double, bottomPad: Double) -> CLLocationCoordinate2D {
        let netShiftPt = (topPad - bottomPad) * 0.5
        if abs(netShiftPt) < 1.0 {
            return CLLocationCoordinate2D(latitude: lat, longitude: lng)
        }
        // Shift camera target along the current heading so the user's anchor sits lower/higher on screen.
        let metersPerPt = (40_075_016.686 * max(cos(lat * .pi / 180.0), 0.15)) / (512.0 * pow(2.0, min(max(zoom, 1.0), 20.0)))
        let shiftMeters = netShiftPt * metersPerPt
        let rad = bearing * .pi / 180.0
        let dLat = (shiftMeters * cos(rad)) / 111_320.0
        let dLng = (shiftMeters * sin(rad)) / (111_320.0 * max(cos(lat * .pi / 180.0), 0.15))
        return CLLocationCoordinate2D(
            latitude: min(max(lat + dLat, -85.0), 85.0),
            longitude: lng + dLng
        )
    }

    private func makeCamera(lat: Double, lng: Double, zoom: Double, bearing: Double, tilt: Double, topPad: Double, bottomPad: Double) -> MKMapCamera {
        let target = adjustedCenter(lat: lat, lng: lng, zoom: zoom, bearing: bearing, topPad: topPad, bottomPad: bottomPad)
        let cam = MKMapCamera(
            lookingAtCenter: target,
            fromDistance: distanceForZoom(zoom, lat: target.latitude),
            pitch: CGFloat(min(max(tilt, 0.0), 65.0)),
            heading: bearing
        )
        return cam
    }

    func moveCamera(lat: Double, lng: Double, zoom: Double, bearing: Double, tilt: Double, topPad: Double, bottomPad: Double) {
        onMain { [weak self] in
            guard let self else { return }
            self.isProgrammaticCameraMove = true
            let cam = self.makeCamera(lat: lat, lng: lng, zoom: zoom, bearing: bearing, tilt: tilt, topPad: topPad, bottomPad: bottomPad)
            self.mapView.setCamera(cam, animated: false)
            self.isProgrammaticCameraMove = false
        }
    }

    func animateCamera(lat: Double, lng: Double, zoom: Double, bearing: Double, tilt: Double, topPad: Double, bottomPad: Double, durationMs: Int32) {
        onMain { [weak self] in
            guard let self else { return }
            self.isProgrammaticCameraMove = true
            let cam = self.makeCamera(lat: lat, lng: lng, zoom: zoom, bearing: bearing, tilt: tilt, topPad: topPad, bottomPad: bottomPad)
            let secs = max(0.12, min(Double(durationMs) / 1000.0, 1.5))
            UIView.animate(withDuration: secs, delay: 0, options: [.curveEaseInOut, .allowUserInteraction]) {
                self.mapView.camera = cam
            } completion: { _ in
                self.isProgrammaticCameraMove = false
            }
        }
    }

    func cameraForBounds(north: Double, east: Double, south: Double, west: Double, leftPad: Double, topPad: Double, rightPad: Double, bottomPad: Double) -> AppleCameraState? {
        let midLat = (north + south) * 0.5
        let midLng = (east + west) * 0.5
        let spanLat = max(abs(north - south), 0.002)
        let spanLng = max(abs(east - west), 0.002)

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

    func getCameraPosition() -> AppleCameraState {
        let cam = mapView.camera
        let c = cam.centerCoordinate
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
            for poly in renderedPolylines {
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
            if let alt = bestAlt {
                callbacks.onRouteTapped(routeIndex: alt.0.routeIndex, isAlternative: true, lat: coord.latitude, lng: coord.longitude)
                return
            }
            if let main = bestMain {
                callbacks.onRouteTapped(routeIndex: main.0.routeIndex, isAlternative: false, lat: coord.latitude, lng: coord.longitude)
                return
            }
        }

        callbacks.onMapTapped(lat: coord.latitude, lng: coord.longitude)
    }

    @objc private func handleLongPress(_ gr: UILongPressGestureRecognizer) {
        guard gr.state == .began else { return }
        let pt = gr.location(in: mapView)
        let coord = mapView.convert(pt, toCoordinateFrom: mapView)
        callbacks.onMapLongPressed(lat: coord.latitude, lng: coord.longitude)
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
        if !isProgrammaticCameraMove && isUserGestureActive() {
            callbacks.onGestureStarted()
        }
    }

    func mapViewDidChangeVisibleRegion(_ mapView: MKMapView) {
        callbacks.onCameraChanged(camera: getCameraPosition())
    }

    func mapView(_ mapView: MKMapView, regionDidChangeAnimated animated: Bool) {
        callbacks.onCameraIdle(camera: getCameraPosition())
    }

    private func isUserGestureActive() -> Bool {
        for sub in mapView.subviews {
            for gr in sub.gestureRecognizers ?? [] {
                if gr.state == .began || gr.state == .changed { return true }
            }
        }
        return false
    }

    func mapView(_ mapView: MKMapView, rendererFor overlay: any MKOverlay) -> MKOverlayRenderer {
        guard let poly = overlay as? AuroraPolyline else {
            return MKOverlayRenderer(overlay: overlay)
        }
        let renderer = MKPolylineRenderer(polyline: poly)
        renderer.strokeColor = uiColor(poly.colorHex).withAlphaComponent(poly.isAlternative ? 0.72 : 0.96)
        renderer.lineWidth = poly.lineWidth
        renderer.lineCap = .round
        renderer.lineJoin = .round
        if poly.isDashed {
            renderer.lineDashPattern = [2, 8]
        }
        return renderer
    }

    func mapView(_ mapView: MKMapView, viewFor annotation: any MKAnnotation) -> MKAnnotationView? {
        guard let ann = annotation as? AuroraAnnotation else { return nil }

        if ann.kind == "user" {
            let id = "aurora.user"
            let v = mapView.dequeueReusableAnnotationView(withIdentifier: id) ?? MKAnnotationView(annotation: ann, reuseIdentifier: id)
            v.annotation = ann
            v.canShowCallout = false
            v.image = makeUserDotImage(heading: ann.bearing)
            v.displayPriority = .required
            v.zPriority = .max
            return v
        }

        if ann.kind == "puck" {
            let id = "aurora.puck"
            let v = mapView.dequeueReusableAnnotationView(withIdentifier: id) ?? MKAnnotationView(annotation: ann, reuseIdentifier: id)
            v.annotation = ann
            v.canShowCallout = false
            v.image = makeNavArrowImage()
            v.transform = CGAffineTransform(rotationAngle: CGFloat((ann.bearing - mapView.camera.heading) * .pi / 180.0))
            v.displayPriority = .required
            v.zPriority = .max
            return v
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

        let reuseId = "aurora.marker"
        let mv = (mapView.dequeueReusableAnnotationView(withIdentifier: reuseId) as? MKMarkerAnnotationView)
            ?? MKMarkerAnnotationView(annotation: ann, reuseIdentifier: reuseId)
        mv.annotation = ann
        mv.markerTintColor = uiColor(ann.colorHex)
        mv.glyphTintColor = .white
        mv.canShowCallout = false
        mv.displayPriority = ann.isSelectedPin ? .required : .defaultHigh
        mv.zPriority = ann.isSelectedPin ? .max : .defaultUnselected
        mv.titleVisibility = ann.isSelectedPin ? .visible : .adaptive
        mv.glyphImage = UIImage(systemName: symbolName(for: ann.kind))
        return mv
    }

    func mapView(_ mapView: MKMapView, didSelect view: MKAnnotationView) {
        guard let ann = view.annotation as? AuroraAnnotation else { return }
        mapView.deselectAnnotation(ann, animated: false)
        if ann.pinId == "__user__" || ann.pinId == "__puck__" || ann.pinId == "origin" { return }
        callbacks.onPinTapped(pinId: ann.pinId)
    }

    private func symbolName(for kind: String) -> String {
        switch kind {
        case "selected": return "star.fill"
        case "home": return "house.fill"
        case "work": return "briefcase.fill"
        case "parking": return "p.circle.fill"
        case "saved": return "bookmark.fill"
        case "stop": return "flag.fill"
        case "waze": return "exclamationmark.triangle.fill"
        default: return "mappin"
        }
    }

    private func uiColor(_ hex: Int64) -> UIColor {
        let r = CGFloat((hex >> 16) & 0xFF) / 255.0
        let g = CGFloat((hex >> 8) & 0xFF) / 255.0
        let b = CGFloat(hex & 0xFF) / 255.0
        return UIColor(red: r, green: g, blue: b, alpha: 1.0)
    }

    private func makeUserDotImage(heading: Double) -> UIImage {
        let size = CGSize(width: 34, height: 34)
        return UIGraphicsImageRenderer(size: size).image { ctx in
            let cg = ctx.cgContext
            // Soft outer halo
            UIColor(red: 0.0, green: 0.38, blue: 1.0, alpha: 0.20).setFill()
            cg.fillEllipse(in: CGRect(x: 2, y: 2, width: 30, height: 30))
            // Crisp white rim
            UIColor.white.setFill()
            cg.fillEllipse(in: CGRect(x: 8, y: 8, width: 18, height: 18))
            // Aurora blue core
            UIColor(red: 0.0, green: 0.33, blue: 1.0, alpha: 1.0).setFill()
            cg.fillEllipse(in: CGRect(x: 11, y: 11, width: 12, height: 12))
        }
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

    private func makeNavArrowImage() -> UIImage {
        let size = CGSize(width: 44, height: 44)
        return UIGraphicsImageRenderer(size: size).image { ctx in
            let path = UIBezierPath()
            path.move(to: CGPoint(x: 22, y: 4))
            path.addLine(to: CGPoint(x: 36, y: 36))
            path.addLine(to: CGPoint(x: 22, y: 29))
            path.addLine(to: CGPoint(x: 8, y: 36))
            path.close()
            UIColor.white.setStroke()
            path.lineWidth = 4
            path.lineJoinStyle = .round
            path.stroke()
            UIColor(red: 0.0, green: 0.42, blue: 1.0, alpha: 1.0).setFill()
            path.fill()
        }
    }
}
