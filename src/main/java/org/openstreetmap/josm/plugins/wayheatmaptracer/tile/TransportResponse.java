package org.openstreetmap.josm.plugins.wayheatmaptracer.tile;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;

/** Bounded credential-free response returned by the transport boundary. */
public final class TransportResponse {
    private final TileFetchStatus status;
    private final int httpStatus;
    private final String contentType;
    private final byte[] body;
    private final Instant retryNotBefore;
    private final Duration elapsed;
    private final String reasonCode;
    private final boolean confirmedSpatialAbsence;

    /**
     * Creates one transport response with defensive body ownership.
     *
     * @param status transport status
     * @param httpStatus HTTP response status, or -1
     * @param contentType response content type
     * @param body bounded response body for successful imagery only
     * @param retryNotBefore optional server eligibility deadline
     * @param elapsed transport elapsed time
     * @param reasonCode controlled reason code
     */
    public TransportResponse(TileFetchStatus status, int httpStatus, String contentType, byte[] body,
        Instant retryNotBefore, Duration elapsed, String reasonCode) {
        this(status, httpStatus, contentType, body, retryNotBefore, elapsed, reasonCode, false);
    }

    private TransportResponse(TileFetchStatus status, int httpStatus, String contentType, byte[] body,
        Instant retryNotBefore, Duration elapsed, String reasonCode, boolean confirmedSpatialAbsence) {
        this.status = status;
        this.httpStatus = httpStatus;
        this.contentType = contentType == null ? "" : contentType;
        this.body = body == null ? new byte[0] : Arrays.copyOf(body, body.length);
        this.retryNotBefore = retryNotBefore;
        this.elapsed = elapsed == null ? Duration.ZERO : elapsed;
        this.reasonCode = reasonCode == null ? "" : reasonCode;
        this.confirmedSpatialAbsence = confirmedSpatialAbsence;
    }

    /**
     * Returns an absence explicitly identified by the source as spatial.
     * An HTTP 404 alone is insufficient to use this outcome.
     * @param httpStatus confirmed spatial HTTP status (404)
     * @param contentType source response content type
     * @param elapsed time spent on the response
     * @return typed display-eligible absence, with no encoded image
     */
    public static TransportResponse confirmedSpatialNoTile(int httpStatus, String contentType, Duration elapsed) {
        if (httpStatus != 404) throw new IllegalArgumentException("Spatial no-tile requires HTTP 404");
        return new TransportResponse(TileFetchStatus.NO_TILE, httpStatus, contentType, null,
            null, elapsed, "http-no-tile", true);
    }

    /** Returns whether the source explicitly confirms spatial absence. */
    public boolean confirmedSpatialAbsence() { return confirmedSpatialAbsence; }

    /** Returns the status.
     * @return transport status */
    public TileFetchStatus status() { return status; }
    /** Returns the HTTP status.
     * @return HTTP response status, or -1 */
    public int httpStatus() { return httpStatus; }
    /** Returns the content type.
     * @return response content type */
    public String contentType() { return contentType; }
    /** Returns the body.
     * @return defensive copy of the bounded body */
    public byte[] body() { return Arrays.copyOf(body, body.length); }
    /** Returns retry eligibility.
     * @return next eligibility time, or null */
    public Instant retryNotBefore() { return retryNotBefore; }
    /** Returns elapsed time.
     * @return transport elapsed time */
    public Duration elapsed() { return elapsed; }
    /** Returns the reason.
     * @return controlled reason code */
    public String reasonCode() { return reasonCode; }
}
