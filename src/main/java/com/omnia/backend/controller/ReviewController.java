package com.omnia.backend.controller;

import com.omnia.backend.dto.request.ReviewRequest;
import com.omnia.backend.dto.response.ReviewResponse;
import com.omnia.backend.service.interfaces.ReviewService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/reviews")
public class ReviewController {

    private final ReviewService reviewService;

    public ReviewController(
            ReviewService reviewService
    ) {
        this.reviewService = reviewService;
    }

    @PostMapping("/{productId}")
    public ResponseEntity<ReviewResponse> createReview(
            @PathVariable Long productId,
            @Valid @RequestBody ReviewRequest request
    ) {
        return ResponseEntity
                .status(HttpStatus.CREATED)
                .body(
                        reviewService.createReview(
                                productId,
                                request
                        )
                );
    }

    @GetMapping("/product/{productId}")
    public ResponseEntity<List<ReviewResponse>>
    getProductReviews(
            @PathVariable Long productId
    ) {
        return ResponseEntity.ok(
                reviewService.getProductReviews(
                        productId
                )
        );
    }

    @GetMapping("/product/{productId}/eligibility")
    public ResponseEntity<ReviewService.ReviewEligibility> eligibility(@PathVariable Long productId) {
        return ResponseEntity.ok(reviewService.getEligibility(productId));
    }

    @GetMapping("/my")
    public ResponseEntity<List<ReviewResponse>>
    getMyReviews() {
        return ResponseEntity.ok(
                reviewService.getMyReviews()
        );
    }

    @PutMapping("/{reviewId}")
    public ResponseEntity<ReviewResponse> updateReview(
            @PathVariable Long reviewId,
            @Valid @RequestBody ReviewRequest request
    ) {
        return ResponseEntity.ok(
                reviewService.updateReview(
                        reviewId,
                        request
                )
        );
    }

    @DeleteMapping("/{reviewId}")
    public ResponseEntity<Void> deleteReview(
            @PathVariable Long reviewId
    ) {
        reviewService.deleteReview(reviewId);
        return ResponseEntity.noContent().build();
    }

    /** The author adds a photo (multipart part "file") to their review; at most 3. */
    @PostMapping(
            value = "/{reviewId}/images",
            consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE
    )
    public ResponseEntity<ReviewResponse> addReviewImage(
            @PathVariable Long reviewId,
            @RequestPart("file") org.springframework.web.multipart.MultipartFile file
    ) {
        return ResponseEntity.ok(
                reviewService.addReviewImage(reviewId, file)
        );
    }

    /** The author or a super administrator removes a photo of the review. */
    @DeleteMapping("/{reviewId}/images/{imageId}")
    public ResponseEntity<ReviewResponse> deleteReviewImage(
            @PathVariable Long reviewId,
            @PathVariable Long imageId
    ) {
        return ResponseEntity.ok(
                reviewService.deleteReviewImage(reviewId, imageId)
        );
    }

    @GetMapping("/admin")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<List<ReviewResponse>>
    getAllReviewsForAdmin() {
        return ResponseEntity.ok(
                reviewService.getAllReviewsForAdmin()
        );
    }

    @PatchMapping("/admin/{reviewId}/visibility")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<ReviewResponse> setVisibility(
            @PathVariable Long reviewId,
            @Valid @RequestBody com.omnia.backend.dto.request.ReviewVisibilityRequest request) {
        return ResponseEntity.ok(reviewService.setReviewVisibility(reviewId, request.getHidden()));
    }

    @PutMapping("/admin/{reviewId}/reply")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<ReviewResponse> reply(
            @PathVariable Long reviewId,
            @Valid @RequestBody com.omnia.backend.dto.request.ReviewReplyRequest request) {
        return ResponseEntity.ok(reviewService.replyToReview(reviewId, request.getReply()));
    }

    @DeleteMapping("/admin/{reviewId}/reply")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<ReviewResponse> removeReply(@PathVariable Long reviewId) {
        return ResponseEntity.ok(reviewService.removeReviewReply(reviewId));
    }

    @DeleteMapping("/admin/{reviewId}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<Void> deleteReviewForAdmin(
            @PathVariable Long reviewId
    ) {
        reviewService.deleteReviewForAdmin(
                reviewId
        );

        return ResponseEntity.noContent().build();
    }
}