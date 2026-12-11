package com.omnia.backend.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** A photo on a review. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ReviewImageResponse {

    /* Id of the review photo, used by DELETE /api/reviews/{reviewId}/images/{imageId}. */
    private Long id;

    /* Where the photo is served from: /api/files/{fileId}. */
    private String url;
}
