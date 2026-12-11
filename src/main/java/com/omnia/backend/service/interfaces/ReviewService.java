package com.omnia.backend.service.interfaces;

import com.omnia.backend.dto.request.ReviewRequest;
import com.omnia.backend.dto.response.ReviewResponse;

import java.util.List;

public interface ReviewService {

    /** Whether the signed-in user may review a product: only with a DELIVERED order of it, once. */
    record ReviewEligibility(boolean canReview, boolean verifiedBuyer, boolean alreadyReviewed) {
    }

    ReviewEligibility getEligibility(Long productId);


    ReviewResponse createReview(
            Long productId,
            ReviewRequest request
    );

    List<ReviewResponse> getProductReviews(
            Long productId
    );

    List<ReviewResponse> getMyReviews();

    ReviewResponse updateReview(
            Long reviewId,
            ReviewRequest request
    );

    void deleteReview(Long reviewId);

    /** Photos per review. */
    int MAX_REVIEW_IMAGES = 3;

    /** The author adds a photo to their review; at most {@link #MAX_REVIEW_IMAGES}. */
    ReviewResponse addReviewImage(
            Long reviewId,
            org.springframework.web.multipart.MultipartFile file
    );

    /** The author or a super administrator removes a photo; its stored file is deleted. */
    ReviewResponse deleteReviewImage(
            Long reviewId,
            Long imageId
    );

    List<ReviewResponse> getAllReviewsForAdmin();

    void deleteReviewForAdmin(Long reviewId);
    ReviewResponse setReviewVisibility(Long reviewId, boolean hidden);
    ReviewResponse replyToReview(Long reviewId, String reply);
    ReviewResponse removeReviewReply(Long reviewId);
}