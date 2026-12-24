// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui

import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Up to [limit] bytes from the start of the stream.
 *
 * ⛔ FOR A FILE THE USER PICKED, WHICH CAN BE ANY SIZE. A caller with a size rule passes its ceiling
 * plus one: that byte is what tells a too-large file from one at the limit, and the rest of a file
 * picked by mistake is never pulled into memory. An `OutOfMemoryError` is not an `IOException`, so a
 * reader that takes the whole file first ends the app before the rule can refuse it.
 */
internal fun InputStream.readAtMost(limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(READ_BUFFER_BYTES)
    while (out.size() < limit) {
        val count = read(buffer, 0, minOf(buffer.size, limit - out.size()))
        if (count < 0) break
        out.write(buffer, 0, count)
    }
    return out.toByteArray()
}

private const val READ_BUFFER_BYTES = 64 * 1024
