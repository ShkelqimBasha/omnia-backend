package com.omnia.backend.controller;

import com.omnia.backend.dto.request.ForgotPasswordRequest;
import com.omnia.backend.dto.request.LoginRequest;
import com.omnia.backend.dto.request.RefreshTokenRequest;
import com.omnia.backend.dto.request.RegisterRequest;
import com.omnia.backend.dto.request.ResendVerificationRequest;
import com.omnia.backend.dto.request.ResetPasswordRequest;
import com.omnia.backend.dto.response.AuthResponse;
import com.omnia.backend.dto.response.UserResponse;
import com.omnia.backend.service.interfaces.AuthService;
import com.omnia.backend.service.interfaces.EmailVerificationService;
import com.omnia.backend.service.interfaces.PasswordResetService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.util.HtmlUtils;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final EmailVerificationService emailVerificationService;
    private final PasswordResetService passwordResetService;
    private final String webResetPasswordUrl;
    private final String webLoginUrl;
    private com.omnia.backend.security.throttle.MailCooldown mailCooldown;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMailCooldown(com.omnia.backend.security.throttle.MailCooldown mailCooldown) {
        this.mailCooldown = mailCooldown;
    }

    /** False once this address had 3 such e-mails in 30 minutes; the reply stays the same. */
    private boolean mayEmail(String kind, String email) {
        return mailCooldown == null || mailCooldown.allow(kind, email);
    }

    public AuthController(
            AuthService authService,
            EmailVerificationService emailVerificationService,
            PasswordResetService passwordResetService,
            @Value("${app.web.reset-password-url:}") String webResetPasswordUrl,
            @Value("${app.web.login-url:}") String webLoginUrl
    ) {
        this.authService = authService;
        this.emailVerificationService = emailVerificationService;
        this.passwordResetService = passwordResetService;
        this.webResetPasswordUrl = trimToNull(webResetPasswordUrl);
        this.webLoginUrl = trimToNull(webLoginUrl);
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private String webLoginButton() {
        if (webLoginUrl == null) {
            return "";
        }

        return "<a class=\"btn\" href=\""
                + HtmlUtils.htmlEscape(webLoginUrl)
                + "\">Hyr në web</a>\n";
    }

    @PostMapping("/register")
    public ResponseEntity<AuthResponse> register(
            @Valid @RequestBody RegisterRequest request
    ) {
        return ResponseEntity.ok(
                authService.register(request)
        );
    }

    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(
            @Valid @RequestBody LoginRequest request
    ) {
        return ResponseEntity.ok(
                authService.login(request)
        );
    }

    @PostMapping("/refresh")
    public ResponseEntity<AuthResponse> refreshToken(
            @Valid @RequestBody RefreshTokenRequest request
    ) {
        return ResponseEntity.ok(
                authService.refreshToken(request)
        );
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(
            @Valid @RequestBody RefreshTokenRequest request
    ) {
        authService.logout(request);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/verify-email")
    public ResponseEntity<?> verifyEmail(
            @RequestParam String token,
            @RequestHeader org.springframework.http.HttpHeaders headers
    ) {
        boolean browser = headers.getAccept().stream().anyMatch(type ->
                type.getQualityValue() > 0
                && "text".equals(type.getType()) && "html".equals(type.getSubtype()));
        emailVerificationService.verifyEmail(token);
        if (!browser) {
            return ResponseEntity.noContent().build();
        }
        return ResponseEntity.ok()
                .contentType(org.springframework.http.MediaType.parseMediaType("text/html;charset=UTF-8"))
                .header("Cache-Control", "no-store")
                .header("Referrer-Policy", "no-referrer")
                .body("""
                        <!doctype html>
                        <html lang="sq">
                        <head>
                          <meta charset="utf-8">
                          <meta name="viewport" content="width=device-width, initial-scale=1">
                          <title>Email-i u verifikua | Omnia</title>
                          <style>
                            :root{--bg:#f4f6f8;--card:#fff;--text:#111827;--muted:#4b5563;--line:#e5e7eb;--brand:#0f8b7f;--on:#fff}
                            @media (prefers-color-scheme:dark){:root{--bg:#0f1115;--card:#171a20;--text:#f3f4f6;--muted:#a8afbb;--line:#2b3038;--brand:#2dd4bf;--on:#06231f}}
                            *{box-sizing:border-box}
                            body{margin:0;min-height:100vh;display:grid;place-items:center;padding:1.25rem;background:var(--bg);color:var(--text);font:1rem/1.5 system-ui,-apple-system,"Segoe UI",Roboto,sans-serif}
                            main{width:100%%;max-width:26rem;padding:2rem 1.5rem;border:1px solid var(--line);border-radius:1.5rem;background:var(--card);text-align:center;box-shadow:0 12px 32px rgba(0,0,0,.08)}
                            .brand{margin:0 0 1.5rem;font-weight:700;letter-spacing:.02em;color:var(--brand)}
                            .ok{width:4rem;height:4rem;margin:0 auto 1rem;display:grid;place-items:center;border-radius:50%%;background:var(--brand);color:var(--on)}
                            h1{margin:0 0 .5rem;font-size:1.5rem;line-height:1.25}
                            p{margin:0;color:var(--muted)}
                            .actions{display:grid;gap:.75rem;margin:1.5rem 0 1.25rem}
                            .btn{display:block;padding:.85rem 1.2rem;border:1px solid var(--brand);border-radius:.75rem;background:var(--brand);color:var(--on);font-weight:600;text-decoration:none}
                            .btn+.btn{background:transparent;color:var(--brand)}
                            .btn:focus-visible{outline:3px solid var(--brand);outline-offset:3px}
                            .hint{font-size:.875rem}
                          </style>
                        </head>
                        <body><main>
                          <p class="brand">Omnia</p>
                          <div class="ok" aria-hidden="true"><svg width="30" height="30" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" stroke-linecap="round" stroke-linejoin="round"><path d="M5 12.5l4.5 4.5L19 7.5"/></svg></div>
                          <h1>Email-i u verifikua</h1>
                          <p>Tani mund të hysh në llogarinë tënde.</p>
                          <div class="actions">
                          %s<a class="btn" href="omnia://email-verified">Hap aplikacionin Omnia</a>
                          </div>
                          <p class="hint">Nëse aplikacioni nuk hapet, hape Omnia nga telefoni dhe zgjidh Hyr.</p>
                        </main></body>
                        </html>
                        """.formatted(webLoginButton()));
    }

    @PostMapping("/resend-verification")
    public ResponseEntity<Void> resendVerification(
            @Valid @RequestBody ResendVerificationRequest request
    ) {
        if (mayEmail("verify", request.getEmail())) {
            emailVerificationService.resendVerificationEmail(
                    request.getEmail()
            );
        }

        return ResponseEntity.noContent().build();
    }

    @PostMapping("/forgot-password")
    public ResponseEntity<Void> forgotPassword(
            @Valid @RequestBody ForgotPasswordRequest request
    ) {
        if (mayEmail("reset", request.getEmail())) {
            passwordResetService.requestPasswordReset(request);
        }
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/reset-password")
    public ResponseEntity<Void> resetPassword(
            @Valid @RequestBody ResetPasswordRequest request
    ) {
        passwordResetService.resetPassword(request);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/reset-password-link")
    public ResponseEntity<Void> openResetPassword(
            @RequestParam String token,
            @RequestParam(required = false) String client
    ) {
        // ?client=web sends browsers to the web reset page when one is configured;
        // without it (Android) the app deep link is used exactly as before.
        if ("web".equalsIgnoreCase(client) && webResetPasswordUrl != null) {
            URI webLink = UriComponentsBuilder
                    .fromUriString(webResetPasswordUrl)
                    .queryParam("token", token)
                    .encode()
                    .build()
                    .toUri();

            return ResponseEntity
                    .status(HttpStatus.FOUND)
                    .header("Cache-Control", "no-store")
                    .header("Referrer-Policy", "no-referrer")
                    .location(webLink)
                    .build();
        }

        URI appLink = UriComponentsBuilder
                .newInstance()
                .scheme("omnia")
                .host("reset-password")
                .queryParam("token", token)
                .build()
                .encode()
                .toUri();

        return ResponseEntity
                .status(HttpStatus.FOUND)
                .header("Cache-Control", "no-store")
                .header("Referrer-Policy", "no-referrer")
                .location(appLink)
                .build();
    }

    @GetMapping("/me")
    public ResponseEntity<UserResponse> currentUser() {
        return ResponseEntity.ok(
                authService.getCurrentUser()
        );
    }
}
