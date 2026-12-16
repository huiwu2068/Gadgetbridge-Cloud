/*  Copyright (C) 2026 Thomas Kuehne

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
package nodomain.freeyourgadget.gadgetbridge.service.devices.banglejs;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import nodomain.freeyourgadget.gadgetbridge.model.ActivityKind;

public class BangleJSActivityTrackTest {
    @Test
    public void infersWorkoutKindFromMetersPerSecond() {
        assertEquals(ActivityKind.WALKING, BangleJSActivityTrack.inferActivityKind(0.5));
        assertEquals(ActivityKind.WALKING, BangleJSActivityTrack.inferActivityKind(3.0 / 3.6 - 0.001));
        assertEquals(ActivityKind.RUNNING, BangleJSActivityTrack.inferActivityKind(3.0 / 3.6));
        assertEquals(ActivityKind.RUNNING, BangleJSActivityTrack.inferActivityKind(1.0));
        assertEquals(ActivityKind.RUNNING, BangleJSActivityTrack.inferActivityKind(10.0 / 3.6 - 0.001));
        assertEquals(ActivityKind.ACTIVITY, BangleJSActivityTrack.inferActivityKind(10.0 / 3.6));
        assertEquals(ActivityKind.ACTIVITY, BangleJSActivityTrack.inferActivityKind(-1.0));
    }
}