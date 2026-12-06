package org.openstreetmap.josm.plugins.wayheatmaptracer.tile;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.BitSet;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;

import javax.imageio.ImageIO;

import org.openstreetmap.josm.plugins.wayheatmaptracer.service.RenderedHeatmapSampler;

/** Pure bounded PNG decoder and v0.20.0-compatible content classifier. */
public final class TileDecoderClassifier {
    /** Native source tile dimension preserved from v0.20.0. */
    public static final int TILE_SIZE = 512;
    private static final int MIN_NATIVE_HEAT_EXTENT = 4;
    private static final byte[] PNG_MAGIC = {(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a};

    /** Creates the stateless v0.20-compatible classifier. */
    public TileDecoderClassifier() {
        // Stateless.
    }

    /**
     * Decodes and classifies one successful HTTP response body.
     *
     * @param address tile address supplying palette semantics
     * @param contentType sanitized response content type
     * @param body bounded encoded response
     * @return deterministic decoded/classified tile
     */
    public DecodedTile decodeAndClassify(ManagedTileAddress address, String contentType, byte[] body) {
        if (body == null || body.length == 0) {
            return failure(TileFetchStatus.DECODE_ERROR, "empty-body", "The tile response was empty.");
        }
        String type = contentType == null ? "" : contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        boolean pngMagic = hasPngMagic(body);
        if ((type.startsWith("text/") || type.equals("application/json") || type.equals("application/xml"))
            || (!type.isEmpty() && !type.equals("image/png") && !type.equals("application/octet-stream"))) {
            return failure(TileFetchStatus.CONTENT_TYPE_ERROR, "content-type", "The tile response was not PNG imagery.");
        }
        if (!pngMagic) {
            return failure(TileFetchStatus.CONTENT_TYPE_ERROR, "png-magic", "The tile response was not PNG imagery.");
        }
        if (body.length < 24 || body[12] != 'I' || body[13] != 'H' || body[14] != 'D' || body[15] != 'R') {
            return failure(TileFetchStatus.DECODE_ERROR, "png-header", "The tile PNG header was invalid.");
        }
        long encodedWidth = unsignedInt(body, 16);
        long encodedHeight = unsignedInt(body, 20);
        if (encodedWidth != TILE_SIZE || encodedHeight != TILE_SIZE) {
            TileQuality quality = new TileQuality("bad-dimensions", (int) Math.min(Integer.MAX_VALUE, encodedWidth),
                (int) Math.min(Integer.MAX_VALUE, encodedHeight), 0.0, 0.0, 0, sha256(body));
            return new DecodedTile(TileFetchStatus.BAD_DIMENSIONS, null, quality,
                "bad-dimensions", "The tile dimensions were not 512x512.");
        }
        BufferedImage image;
        try {
            image = ImageIO.read(new ByteArrayInputStream(body));
        } catch (IOException ex) {
            return failure(TileFetchStatus.DECODE_ERROR, "decode", "The tile image could not be decoded.");
        }
        if (image == null) {
            return failure(TileFetchStatus.DECODE_ERROR, "decode", "The tile image could not be decoded.");
        }
        if (image.getWidth() != TILE_SIZE || image.getHeight() != TILE_SIZE) {
            TileQuality quality = new TileQuality("bad-dimensions", image.getWidth(), image.getHeight(),
                0.0, 0.0, 0, sha256(body));
            return new DecodedTile(TileFetchStatus.BAD_DIMENSIONS, image, quality,
                "bad-dimensions", "The tile dimensions were not 512x512.");
        }
        int nonTransparent = 0;
        int heatPixels = 0;
        Set<Integer> sampledColors = new HashSet<>();
        for (int y = 0; y < image.getHeight(); y += 8) {
            for (int x = 0; x < image.getWidth(); x += 8) {
                int argb = image.getRGB(x, y);
                if (((argb >>> 24) & 0xff) > 16) {
                    nonTransparent++;
                }
                if (hasVisibleHeat(argb, address.color())) {
                    heatPixels++;
                }
                sampledColors.add(argb);
            }
        }
        int samples = Math.max(1, (image.getWidth() / 8) * (image.getHeight() / 8));
        double opaqueRatio = nonTransparent / (double) samples;
        double heatCoverage = heatPixels / (double) samples;
        boolean possiblePlaceholder = opaqueRatio > 0.92 && heatCoverage < 0.003 && sampledColors.size() <= 24;
        boolean placeholder = false;
        if (heatPixels == 0 || possiblePlaceholder) {
            // The sampled grid can miss a narrow ridge. On opaque low-colour tiles, require a connected
            // native feature long enough to distinguish it from a compact hot marker.
            NativeHeat heat = inspectNativeHeat(image, address.color(), possiblePlaceholder);
            heatPixels = heat.count();
            heatCoverage = heatPixels / (double) (image.getWidth() * image.getHeight());
            placeholder = possiblePlaceholder && !heat.hasCoherentFeature();
        }
        String label = placeholder ? "placeholder-suspected" : heatPixels == 0 ? "empty-valid" : "valid";
        TileQuality quality = new TileQuality(label, image.getWidth(), image.getHeight(), opaqueRatio,
            heatCoverage, sampledColors.size(), sha256(body));
        if (placeholder) {
            return new DecodedTile(TileFetchStatus.PLACEHOLDER_SUSPECTED, image, quality,
                "placeholder", "The tile looked like an authentication or error placeholder.");
        }
        return new DecodedTile(TileFetchStatus.SUCCESS_NETWORK, image, quality, "", "");
    }

    private record NativeHeat(int count, boolean hasCoherentFeature) { }

    private static NativeHeat inspectNativeHeat(BufferedImage image, String color, boolean checkCoherence) {
        int width = image.getWidth();
        int height = image.getHeight();
        int count = 0;
        int[] row = new int[width];
        BitSet heat = checkCoherence ? new BitSet(width * height) : null;
        for (int y = 0; y < height; y++) {
            image.getRGB(0, y, width, 1, row, 0, width);
            for (int x = 0; x < width; x++) {
                if (hasVisibleHeat(row[x], color)) {
                    count++;
                    if (heat != null) heat.set(y * width + x);
                }
            }
        }
        return new NativeHeat(count, heat != null && count >= MIN_NATIVE_HEAT_EXTENT
            && hasCoherentFeature(heat, width, height, count));
    }

    /** Looks for one eight-connected component with extent on a native image axis. */
    private static boolean hasCoherentFeature(BitSet remaining, int width, int height, int heatCount) {
        int[] component = new int[heatCount];
        for (int seed = remaining.nextSetBit(0); seed >= 0; seed = remaining.nextSetBit(seed + 1)) {
            int minX = seed % width;
            int maxX = minX;
            int minY = seed / width;
            int maxY = minY;
            int size = 1;
            component[0] = seed;
            remaining.clear(seed);
            for (int index = 0; index < size; index++) {
                int cell = component[index];
                int x = cell % width;
                int y = cell / width;
                minX = Math.min(minX, x);
                maxX = Math.max(maxX, x);
                minY = Math.min(minY, y);
                maxY = Math.max(maxY, y);
                if (maxX - minX + 1 >= MIN_NATIVE_HEAT_EXTENT || maxY - minY + 1 >= MIN_NATIVE_HEAT_EXTENT) {
                    return true;
                }
                for (int adjacentY = Math.max(0, y - 1); adjacentY <= Math.min(height - 1, y + 1); adjacentY++) {
                    for (int adjacentX = Math.max(0, x - 1); adjacentX <= Math.min(width - 1, x + 1); adjacentX++) {
                        int adjacent = adjacentY * width + adjacentX;
                        if (remaining.get(adjacent)) {
                            remaining.clear(adjacent);
                            component[size++] = adjacent;
                        }
                    }
                }
            }
        }
        return false;
    }

    private static boolean hasVisibleHeat(int argb, String color) {
        int red = (argb >>> 16) & 0xff;
        int green = (argb >>> 8) & 0xff;
        int blue = argb & 0xff;
        return (argb >>> 24) > 16 && RenderedHeatmapSampler.colorIntensity(red, green, blue, color) > 0.16;
    }

    private DecodedTile failure(TileFetchStatus status, String code, String message) {
        return new DecodedTile(status, null, TileQuality.unavailable(code), code, message);
    }

    private boolean hasPngMagic(byte[] body) {
        if (body.length < PNG_MAGIC.length) {
            return false;
        }
        for (int i = 0; i < PNG_MAGIC.length; i++) {
            if (body[i] != PNG_MAGIC[i]) {
                return false;
            }
        }
        return true;
    }

    private long unsignedInt(byte[] bytes, int offset) {
        return ((long) bytes[offset] & 0xffL) << 24
            | ((long) bytes[offset + 1] & 0xffL) << 16
            | ((long) bytes[offset + 2] & 0xffL) << 8
            | ((long) bytes[offset + 3] & 0xffL);
    }

    private String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable");
        }
    }
}
