    package com.omnia.backend.dto.response;

    import lombok.*;

    import java.time.LocalDateTime;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public class ReviewResponse {

        private Long id;

        private Long userId;

        private String username;

        private Long productId;

        private String productName;

        private Integer rating;

        private String comment;

        private LocalDateTime createdAt;
        private boolean hidden;
        private String adminReply;
        private String repliedBy;
        private LocalDateTime repliedAt;
        private String productImageUrl;
        private boolean verifiedPurchase;

        /* Photos of the review in order; empty when there are none. */
        @Builder.Default
        private java.util.List<ReviewImageResponse> images = new java.util.ArrayList<>();
    }