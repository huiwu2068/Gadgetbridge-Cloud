/*  Copyright (C) 2026 Gadgetbridge contributors

    This file is part of Gadgetbridge.

    Gadgetbridge is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    Gadgetbridge is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU Affero General Public License for more details.

    You should have received a copy of the GNU Affero General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>. */
package nodomain.freeyourgadget.gadgetbridge.util.healthconnect

import androidx.health.connect.client.records.ExerciseRoute
import java.time.Instant
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** Reduces an exercise route using meter-based Ramer–Douglas–Peucker simplification. */
internal object ExerciseRouteSimplifier {
    private const val EARTH_RADIUS_METERS = 6_371_008.8
    private const val MIN_VECTOR_LENGTH = 1e-15
    private const val ARC_ANGLE_EPSILON = 1e-10
    private const val TOLERANCE_SEARCH_STEPS = 48

    private data class Vector3(val x: Double, val y: Double, val z: Double) {
        operator fun minus(other: Vector3) = Vector3(x - other.x, y - other.y, z - other.z)

        operator fun times(scale: Double) = Vector3(x * scale, y * scale, z * scale)

        fun dot(other: Vector3) = x * other.x + y * other.y + z * other.z

        fun cross(other: Vector3) = Vector3(
            y * other.z - z * other.y,
            z * other.x - x * other.z,
            x * other.y - y * other.x
        )

        fun length() = sqrt(dot(this))

        fun normalizedOrNull(): Vector3? {
            val length = length()
            return if (length <= MIN_VECTOR_LENGTH || !length.isFinite()) null else this * (1.0 / length)
        }
    }


    /** Returns retained original locations, including all their non-geometric fields. */
    internal fun simplify(
        locations: List<ExerciseRoute.Location>,
        maximumPointCount: Int
    ): List<ExerciseRoute.Location> {
        if (locations.size < 2) return locations
        require(maximumPointCount >= 2) { "Route point budget must allow both endpoints" }
        if (locations.size <= maximumPointCount || locations.size == 2) return locations

        val lastIndex = locations.lastIndex
        val maximumDeviation = (1 until lastIndex).maxOf { index ->
            distanceToSegment(locations[index], locations.first(), locations.last())
        }
        var lowTolerance = 0.0
        var highTolerance = maximumDeviation
        var best = simplifyAtTolerance(locations, highTolerance)
        val zeroTolerance = simplifyAtTolerance(locations, 0.0)
        if (zeroTolerance.size <= maximumPointCount) return zeroTolerance

        repeat(TOLERANCE_SEARCH_STEPS) {
            val middleTolerance = lowTolerance + (highTolerance - lowTolerance) / 2.0
            if (middleTolerance == lowTolerance || middleTolerance == highTolerance) return best

            val candidate = simplifyAtTolerance(locations, middleTolerance)
            if (candidate.size <= maximumPointCount) {
                highTolerance = middleTolerance
                best = candidate
            } else {
                lowTolerance = middleTolerance
            }
        }
        return best
    }

    /** Distance to the shortest great-circle segment, combined with altitude deviation if available. */
    internal fun pointToSegmentDistanceMeters(
        point: ExerciseRoute.Location,
        start: ExerciseRoute.Location,
        end: ExerciseRoute.Location
    ): Double = distanceToSegment(point, start, end)

    private fun simplifyAtTolerance(
        locations: List<ExerciseRoute.Location>,
        toleranceMeters: Double
    ): List<ExerciseRoute.Location> {
        val retained = BooleanArray(locations.size)
        retained[0] = true
        retained[locations.lastIndex] = true
        val pendingSegments = ArrayDeque<Pair<Int, Int>>()
        pendingSegments.addLast(0 to locations.lastIndex)

        while (pendingSegments.isNotEmpty()) {
            val (startIndex, endIndex) = pendingSegments.removeLast()
            var farthestIndex = -1
            var farthestDistance = toleranceMeters
            for (index in startIndex + 1 until endIndex) {
                val distance = distanceToSegment(
                    locations[index],
                    locations[startIndex],
                    locations[endIndex]
                )
                if (distance > farthestDistance) {
                    farthestDistance = distance
                    farthestIndex = index
                }
            }
            if (farthestIndex >= 0) {
                retained[farthestIndex] = true
                pendingSegments.addLast(startIndex to farthestIndex)
                pendingSegments.addLast(farthestIndex to endIndex)
            }
        }

        return locations.filterIndexed { index, _ -> retained[index] }
    }

    private fun distanceToSegment(
        point: ExerciseRoute.Location,
        start: ExerciseRoute.Location,
        end: ExerciseRoute.Location
    ): Double {
        val pointVector = toVector(point)
        val startVector = toVector(start)
        val endVector = toVector(end)
        val startToEnd = angleBetween(startVector, endVector)
        val startAltitude = start.altitude?.inMeters?.takeIf { it.isFinite() }
        val endAltitude = end.altitude?.inMeters?.takeIf { it.isFinite() }
        val pointAltitude = point.altitude?.inMeters?.takeIf { it.isFinite() }

        fun combinedDistance(horizontalDistance: Double, fraction: Double): Double {
            if (startAltitude == null || endAltitude == null || pointAltitude == null) {
                return horizontalDistance
            }
            val interpolatedAltitude = startAltitude * (1.0 - fraction) + endAltitude * fraction
            val verticalDeviation = pointAltitude - interpolatedAltitude
            return hypot(horizontalDistance, verticalDeviation)
        }

        val normal = startVector.cross(endVector).normalizedOrNull()
            ?: return if (startToEnd <= MIN_VECTOR_LENGTH) {
                combinedDistance(
                    angleBetween(pointVector, startVector) * EARTH_RADIUS_METERS,
                    timeFraction(point, start, end)
                )
            } else {
                endpointDistance(pointVector, startVector, endVector, ::combinedDistance)
            }
        val projected = pointVector - normal * pointVector.dot(normal)
        val projectedVector = projected.normalizedOrNull()
            ?: return endpointDistance(pointVector, startVector, endVector, ::combinedDistance)

        val fromStart = angleBetween(startVector, projectedVector)
        val toEnd = angleBetween(projectedVector, endVector)
        if (fromStart + toEnd <= startToEnd + ARC_ANGLE_EPSILON) {
            val fraction = if (startToEnd <= MIN_VECTOR_LENGTH) 0.0 else (fromStart / startToEnd).coerceIn(0.0, 1.0)
            val horizontalDistance = angleBetween(pointVector, projectedVector) * EARTH_RADIUS_METERS
            return combinedDistance(horizontalDistance, fraction)
        }

        return endpointDistance(pointVector, startVector, endVector, ::combinedDistance)
    }

    private fun endpointDistance(
        point: Vector3,
        start: Vector3,
        end: Vector3,
        combine: (Double, Double) -> Double
    ): Double {
        val distanceToStart = angleBetween(point, start)
        val distanceToEnd = angleBetween(point, end)
        val useStart = distanceToStart <= distanceToEnd
        return combine(
            (if (useStart) distanceToStart else distanceToEnd) * EARTH_RADIUS_METERS,
            if (useStart) 0.0 else 1.0
        )
    }

    private fun timeFraction(
        point: ExerciseRoute.Location,
        start: ExerciseRoute.Location,
        end: ExerciseRoute.Location
    ): Double {
        val segmentDuration = secondsBetween(start.time, end.time)
        if (segmentDuration == 0.0) return 0.0
        return (secondsBetween(start.time, point.time) / segmentDuration).coerceIn(0.0, 1.0)
    }

    private fun secondsBetween(start: Instant, end: Instant): Double =
        (end.epochSecond - start.epochSecond).toDouble() + (end.nano - start.nano) / 1_000_000_000.0

    private fun toVector(location: ExerciseRoute.Location): Vector3 {
        val latitude = location.latitude.takeIf { it.isFinite() }?.coerceIn(-90.0, 90.0) ?: 0.0
        val longitude = normalizeLongitude(location.longitude)
        val latitudeRadians = Math.toRadians(latitude)
        val longitudeRadians = Math.toRadians(longitude)
        val horizontalScale = cos(latitudeRadians)
        return Vector3(
            horizontalScale * cos(longitudeRadians),
            horizontalScale * sin(longitudeRadians),
            sin(latitudeRadians)
        )
    }

    private fun normalizeLongitude(longitude: Double): Double {
        if (!longitude.isFinite()) return 0.0
        return ((longitude % 360.0) + 540.0) % 360.0 - 180.0
    }

    private fun angleBetween(first: Vector3, second: Vector3): Double {
        val dot = first.dot(second).coerceIn(-1.0, 1.0)
        val crossLength = first.cross(second).length()
        return atan2(crossLength, dot)
    }
}