package com.ecofood.app.file.dto;

/**
 * Returned by POST /api/v1/files. fileId is what the caller stores back
 * onto a logoUrl/imageUrl-style field instead of a raw URL; url is the
 * resolved public blob URL, handed back once so the frontend can preview
 * the upload immediately without a second round trip.
 */
public record FileUploadResponse(String fileId, String url) {
}
