package com.omnia.backend.controller;

import com.omnia.backend.dto.request.PageViewRequest;
import com.omnia.backend.dto.response.VisitStatisticsResponse;
import com.omnia.backend.service.impl.VisitService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Visits of the public web pages: the web records them, the platform admin reads the totals. */
@RestController
public class VisitController {

    private final VisitService visits;

    public VisitController(VisitService visits) {
        this.visits = visits;
    }

    /** Public and always 204: a visit that cannot be counted is dropped, never an error for the page. */
    @PostMapping("/api/visits")
    public ResponseEntity<Void> record(@RequestBody(required = false) PageViewRequest request) {
        visits.record(request);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/admin/visits")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<VisitStatisticsResponse> statistics(@RequestParam(defaultValue = "30") int days) {
        return ResponseEntity.ok(visits.statistics(days));
    }
}
