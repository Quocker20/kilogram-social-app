package com.kilogram.backendcore.service;

import java.util.Collection;

/**
 * Best-effort, asynchronous removal of Cloudinary assets. Used after a DB commit (delete old images)
 * and as compensation when a request fails after uploading new images.
 */
public interface ImageCleanupService {

    /** Deletes the given assets in the background; never throws to the caller. */
    void deleteAsync(Collection<String> publicIds);
}
