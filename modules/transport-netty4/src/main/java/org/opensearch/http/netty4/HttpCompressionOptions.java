/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */

/*
 * Modifications Copyright OpenSearch Contributors. See
 * GitHub history for details.
 */

package org.opensearch.http.netty4;

import java.util.ArrayList;
import java.util.List;

import io.netty.handler.codec.compression.Brotli;
import io.netty.handler.codec.compression.CompressionOptions;
import io.netty.handler.codec.compression.StandardCompressionOptions;

final class HttpCompressionOptions {

    private HttpCompressionOptions() {}

    static CompressionOptions[] forLevel(int compressionLevel) {
        // Zstd encoding requires direct buffers, while the default Netty allocator in OpenSearch uses heap buffers.
        List<CompressionOptions> options = new ArrayList<>(4);
        options.add(StandardCompressionOptions.gzip(compressionLevel, 15, 8));
        options.add(StandardCompressionOptions.deflate(compressionLevel, 15, 8));
        options.add(StandardCompressionOptions.snappy());
        if (Brotli.isAvailable()) {
            options.add(StandardCompressionOptions.brotli());
        }
        return options.toArray(new CompressionOptions[0]);
    }
}
