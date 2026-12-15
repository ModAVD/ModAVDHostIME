/*
 * Copyright 2026 qiyinxi
 * SPDX-License-Identifier: AGPL-3.0-or-later
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at your
 * option) any later version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 * FOR A PARTICULAR PURPOSE. See the GNU Affero General Public License for more
 * details. You should have received a copy of it along with this program; if
 * not, see <https://www.gnu.org/licenses/>.
 */

package org.modavd.ime;

import java.io.Closeable;
import java.io.DataInput;
import java.io.IOException;

/** One connection, with a single reader and a single writer. Closing it must unblock reads. */
interface Transport extends Closeable {
    DataInput input();
    void write(byte[] bytes) throws IOException;

    default void greet() throws IOException {
        write(HostProtocol.hello());
    }
}
