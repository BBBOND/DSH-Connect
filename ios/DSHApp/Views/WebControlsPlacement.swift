import Foundation

enum WebControlsPlacement {
    static let storageKey = "workspace.controls.verticalFraction"
    static let defaultFraction = 0.2

    static func clampedFraction(_ value: Double) -> Double {
        value.isFinite ? min(1, max(0, value)) : defaultFraction
    }

    private static func bounds(height: CGFloat) -> (lower: CGFloat, travel: CGFloat) {
        let room = max(0, height - 104)
        let lower = min(12, room)
        let upper = max(lower, room - 12)
        return (lower, upper - lower)
    }

    static func offset(fraction: Double, height: CGFloat) -> CGFloat {
        let range = bounds(height: height)
        return range.lower + range.travel * clampedFraction(fraction)
    }

    static func movedFraction(from fraction: Double, translation: CGFloat, height: CGFloat) -> Double {
        let range = bounds(height: height)
        guard range.travel > 0, translation.isFinite else { return clampedFraction(fraction) }
        return clampedFraction(clampedFraction(fraction) + translation / range.travel)
    }
}
