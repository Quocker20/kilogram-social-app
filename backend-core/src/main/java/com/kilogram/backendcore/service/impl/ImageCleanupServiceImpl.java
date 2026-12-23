package com.kilogram.backendcore.service.impl;

import com.kilogram.backendcore.service.ImageCleanupService;
import com.kilogram.backendcore.service.ImageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.Collection;

/** Runs Cloudinary deletions on {@code imageCleanupExecutor}; each id is attempted independently. */
@Service
@RequiredArgsConstructor
@Slf4j
public class ImageCleanupServiceImpl implements ImageCleanupService {

    private final ImageService imageService;

    @Override
    @Async("imageCleanupExecutor")
    public void deleteAsync(Collection<String> publicIds) {
        if (publicIds == null || publicIds.isEmpty()) return;
        for (String publicId : publicIds) {
            if (publicId == null || publicId.isBlank()) continue;
            try {
                imageService.deleteImage(publicId);
            } catch (Exception e) {
                log.warn("Failed to delete Cloudinary asset {}: {}", publicId, e.toString());
            }
        }
    }
}
