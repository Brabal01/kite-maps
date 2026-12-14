import Foundation
import KiteShared
import MapKit

/**
 * Public MapKit `MKDirections` bridge for the explicit Apple Maps route provider.
 *
 * One `MKRoute` supplies its own polyline, steps, distance and expected travel time. Nothing from
 * Valhalla/OSRM/Google is mixed in, and an unsupported profile returns a concrete error instead of
 * silently borrowing another provider.
 */
final class AppleDirectionsHost: NSObject, AppleDirectionsBridge {
    func supportsAvoidOptions() -> Bool {
        if #available(iOS 16.0, *) { return true }
        return false
    }

    func route(
        fromLat: Double,
        fromLng: Double,
        toLat: Double,
        toLng: Double,
        mode: String,
        alternatives: Bool,
        avoidHighways: Bool,
        avoidTolls: Bool,
        departureEpochMillis: Int64,
        arrivalEpochMillis: Int64,
        completion: @escaping (AppleDirectionsResponse) -> Void
    ) {
        let from = CLLocationCoordinate2D(latitude: fromLat, longitude: fromLng)
        let to = CLLocationCoordinate2D(latitude: toLat, longitude: toLng)
        guard CLLocationCoordinate2DIsValid(from), CLLocationCoordinate2DIsValid(to) else {
            completion(AppleDirectionsResponse(routes: [], error: "Apple Maps needs two valid coordinates."))
            return
        }

        let request = MKDirections.Request()
        request.source = MKMapItem(placemark: MKPlacemark(coordinate: from))
        request.destination = MKMapItem(placemark: MKPlacemark(coordinate: to))
        request.requestsAlternateRoutes = alternatives
        // C7: epoch millis from the shared schedule; -1 means "not set on this leg". At most
        // one date is set per request (departure for the first leg, arrival for the last).
        if departureEpochMillis > 0 {
            request.departureDate = Date(timeIntervalSince1970: Double(departureEpochMillis) / 1000.0)
        } else if arrivalEpochMillis > 0 {
            request.arrivalDate = Date(timeIntervalSince1970: Double(arrivalEpochMillis) / 1000.0)
        }
        if #available(iOS 16.0, *) {
            if avoidHighways { request.highwayPreference = .avoid }
            if avoidTolls { request.tollPreference = .avoid }
        } else if avoidHighways || avoidTolls {
            completion(AppleDirectionsResponse(
                routes: [],
                error: "Avoid-highways and avoid-tolls need iOS 16 or later. Choose Automatic, Valhalla or OSRM."
            ))
            return
        }

        switch mode {
        case "walk":
            request.transportType = .walking
        case "bike":
            if #available(iOS 26.0, *) {
                request.transportType = .cycling
            } else {
                completion(AppleDirectionsResponse(
                    routes: [],
                    error: "Cycling directions need iOS 26 or later. Choose Automatic, Valhalla or OSRM."
                ))
                return
            }
        case "drive":
            request.transportType = .automobile
        case "transit":
            request.transportType = .transit
        default:
            completion(AppleDirectionsResponse(routes: [], error: "Apple Maps doesn't support this travel mode."))
            return
        }

        let directions = MKDirections(request: request)
        directions.calculate { response, error in
            // MKDirections may complete off the main queue. The Kotlin continuation is resumed on
            // main so every AppModel/Compose mutation keeps its single thread.
            DispatchQueue.main.async {
                guard let response else {
                    completion(AppleDirectionsResponse(
                        routes: [],
                        error: error?.localizedDescription ?? "Apple Maps returned no route."
                    ))
                    return
                }
                let routes = response.routes.compactMap(Self.convert)
                completion(AppleDirectionsResponse(
                    routes: routes,
                    error: routes.isEmpty ? (error?.localizedDescription ?? "Apple Maps returned no usable route.") : nil
                ))
            }
        }
    }

    private static func convert(_ route: MKRoute) -> AppleDirectionsRoute? {
        let coords = coordinates(route.polyline)
        guard coords.count >= 2 else { return nil }

        // MKRoute.Step has its own polyline. Passing it through lets the shared model place each
        // maneuver from real Apple geometry instead of accumulating provider step distances.
        let steps = route.steps.map {
            AppleDirectionsStep(
                instruction: $0.instructions,
                distanceMeters: $0.distance,
                polyline: coordinates($0.polyline)
            )
        }
        return AppleDirectionsRoute(
            name: route.name,
            distanceMeters: route.distance,
            seconds: route.expectedTravelTime,
            polyline: coords,
            steps: steps
        )
    }

    private static func coordinates(_ line: MKPolyline) -> [LatLng] {
        let pointCount = line.pointCount
        guard pointCount >= 1 else { return [] }
        let points = line.points()
        var coords: [LatLng] = []
        coords.reserveCapacity(pointCount)
        for i in 0..<pointCount {
            let coordinate = points[i].coordinate
            guard CLLocationCoordinate2DIsValid(coordinate) else { continue }
            coords.append(LatLng(lat: coordinate.latitude, lng: coordinate.longitude))
        }
        return coords
    }
}
