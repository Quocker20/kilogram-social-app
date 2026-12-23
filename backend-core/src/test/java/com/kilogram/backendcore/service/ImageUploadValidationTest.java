package com.kilogram.backendcore.service;

import com.cloudinary.Cloudinary;
import com.kilogram.backendcore.service.impl.CloudinaryImageServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class ImageUploadValidationTest {

    private final Cloudinary cloudinary = mock(Cloudinary.class);
    private final CloudinaryImageServiceImpl service = new CloudinaryImageServiceImpl(cloudinary);

    @Test
    void nonImageContentIsRejectedBeforeReachingCloudinary() {
        var fake = new MockMultipartFile("images", "a.png", "image/png", "not an image".getBytes());

        assertThatThrownBy(() -> service.uploadImage(fake))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("image");
        verifyNoInteractions(cloudinary);
    }

    @Test
    void recognisesCommonImageSignatures() {
        assertThat(CloudinaryImageServiceImpl.isImage(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0})).isTrue();
        assertThat(CloudinaryImageServiceImpl.isImage(new byte[]{(byte) 0x89, 'P', 'N', 'G'})).isTrue();
        assertThat(CloudinaryImageServiceImpl.isImage("GIF89a".getBytes())).isTrue();
        assertThat(CloudinaryImageServiceImpl.isImage("RIFF0000WEBPVP8 ".getBytes())).isTrue();
        assertThat(CloudinaryImageServiceImpl.isImage("<svg onload=alert(1)>".getBytes())).isFalse();
    }
}
