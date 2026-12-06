package org.openstreetmap.josm.plugins.wayheatmaptracer.tile;

/**
 * One validated, generation-bound original PNG from the managed positive disk cache.
 * The value owns its bytes and carries no decoded, mutable image.
 */
public final class PreparedTile {
    private final ManagedTileAddress address;
    private final ManagedTileGeneration generation;
    private final String contentSha256;
    private final byte[] pngBytes;

    PreparedTile(ManagedTileAddress address, ManagedTileGeneration generation, String contentSha256, byte[] pngBytes) {
        this.address = address;
        this.generation = generation;
        this.contentSha256 = contentSha256;
        this.pngBytes = pngBytes.clone();
    }

    /** Returns the addressed source tile. */
    public ManagedTileAddress address() { return address; }

    /** Returns the settings generation that owns these bytes. */
    public ManagedTileGeneration generation() { return generation; }

    /** Returns the SHA-256 of the original PNG bytes. */
    public String contentSha256() { return contentSha256; }

    /** Returns a detached copy of the original PNG. */
    public byte[] pngBytes() { return pngBytes.clone(); }
}
