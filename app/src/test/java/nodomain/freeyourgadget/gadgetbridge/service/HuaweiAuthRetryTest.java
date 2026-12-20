/*  Copyright (C) 2015-2026 Andreas Böhler, Andreas Shimokawa, Arjan
    Schrijver, Avamander, Carsten Pfeiffer, Daniel Dakhno, Daniele Gobbetti,
    Daniel Hauck, Davis Mosenkovs, Dikay900, Dmitriy Bogdanov, Frank Slezak,
    Gabriele Monaco, Gordon Williams, ivanovlev, João Paulo Barraca, José
    Rebelo, Julien Pivotto, Kasha, keeshii, Martin, Martin Braun, Matthieu
    Baerts, mvn23, NekoBox, Nephiel, Petr Vaněk, Sebastian Kranz, Sergey
    Trofimov, Steffen Liebergeld, Taavi Eomäe, TylerWilliamson, Uwe Hermann,
    Yoran Vulker, Thomas Kuehne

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
package nodomain.freeyourgadget.gadgetbridge.service;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class HuaweiAuthRetryTest {
    @Test
    public void normalConnectionRetriesOnceThenStops() {
        final HuaweiAuthRetry retry = new HuaweiAuthRetry();
        retry.begin(false);
        assertEquals(HuaweiAuthRetry.Decision.RETRY, retry.onFailure());
        assertEquals(HuaweiAuthRetry.Decision.IGNORE, retry.onFailure());
        assertTrue(retry.startRetry());
        assertFalse(retry.startRetry());
        assertEquals(HuaweiAuthRetry.Decision.STOP, retry.onFailure());
        assertEquals(HuaweiAuthRetry.Decision.IGNORE, retry.onFailure());
    }

    @Test
    public void firstPairingKeepsItsExistingWorkflow() {
        final HuaweiAuthRetry retry = new HuaweiAuthRetry();
        retry.begin(true);
        assertEquals(HuaweiAuthRetry.Decision.IGNORE, retry.onFailure());
        assertFalse(retry.startRetry());
    }

    @Test
    public void newConnectionGetsItsOwnBudgetAndCancelsOldPendingRetry() {
        final HuaweiAuthRetry retry = new HuaweiAuthRetry();
        retry.begin(false);
        assertEquals(HuaweiAuthRetry.Decision.RETRY, retry.onFailure());
        retry.begin(false);
        assertFalse(retry.startRetry());
        assertEquals(HuaweiAuthRetry.Decision.RETRY, retry.onFailure());
    }
}
