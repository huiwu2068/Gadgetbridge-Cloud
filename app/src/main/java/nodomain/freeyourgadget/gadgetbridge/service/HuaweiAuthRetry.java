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

/** Per-device retry budget for the current normal connection, only used on the service thread. */
final class HuaweiAuthRetry {
    enum Decision { RETRY, STOP, IGNORE }
    private enum State { DISABLED, READY, PENDING, RETRIED, STOPPED }
    private State state = State.DISABLED;

    void begin(final boolean firstConnection) {
        state = firstConnection ? State.DISABLED : State.READY;
    }

    Decision onFailure() {
        return switch (state) {
            case READY -> {
                state = State.PENDING;
                yield Decision.RETRY;
            }
            case RETRIED -> {
                state = State.STOPPED;
                yield Decision.STOP;
            }
            default -> Decision.IGNORE;
        };
    }

    boolean startRetry() {
        if (state != State.PENDING) {
            return false;
        }
        state = State.RETRIED;
        return true;
    }
}
