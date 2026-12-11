package com.omnia.backend.mapper;

import com.omnia.backend.dto.response.ReviewResponse;
import com.omnia.backend.dto.response.ReviewImageResponse;
import com.omnia.backend.entity.Review;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

public class ReviewMapper {

    public static ReviewResponse toResponse(Review review) {

        return ReviewResponse.builder()
                .id(review.getId())
                .userId(review.getUser().getId())
                .username(review.getUser().getUsername())
                .productId(review.getProduct().getId())
                .productName(review.getProduct().getName())
                .rating(review.getRating())
                .comment(review.getComment())
                .createdAt(review.getCreatedAt())
                .hidden(review.isHidden())
                .adminReply(review.getAdminReply())
                // The admin who replied stays in the database; buyers only see "Omnia".
                .repliedBy(review.getRepliedBy() == null ? null : "Omnia")
                .repliedAt(review.getRepliedAt())
                .productImageUrl(ProductMapper.primaryImageUrl(review.getProduct()))
                .verifiedPurchase(review.isVerifiedPurchase())
                .images(images(review))
                .build();
    }

    private static List<ReviewImageResponse> images(Review review) {
        if (review.getImages() == null) {
            return new ArrayList<>();
        }

        return review.getImages()
                .stream()
                .filter(image -> image.getUploadedFile() != null)
                .map(image -> ReviewImageResponse.builder()
                        .id(image.getId())
                        .url("/api/files/" + image.getUploadedFile().getId())
                        .build())
                .collect(Collectors.toCollection(ArrayList::new));
    }

    private ReviewMapper() {
    }
}