package com.omnia.backend.service.impl;

import com.omnia.backend.service.interfaces.EmailService;
import org.springframework.beans.factory.annotation.Value;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriComponentsBuilder;
import com.omnia.backend.enums.OrderStatus;

import java.math.BigDecimal;
import java.math.RoundingMode;

@Service
public class EmailServiceImpl implements EmailService {

    private final JavaMailSender mailSender;

    @Value("${spring.mail.username}")
    private String senderEmail;

    @Value("${app.backend.base-url}")
    private String backendBaseUrl;

    @Value("${app.frontend.reset-password-url}")
    private String resetPasswordUrl;

    /** Optional web page for resetting the password; empty = app link only. */
    @Value("${app.web.reset-password-url:}")
    private String webResetPasswordUrl;

    /**
     * Branded HTML mails (multipart/alternative: the plain text plus the HTML from
     * {@link EmailHtmlRenderer}). Set {@code omnia.mail.html-enabled=false} to go back to
     * plain-text mails only.
     */
    @Value("${omnia.mail.html-enabled:true}")
    private boolean htmlEnabled;

    /** Logo picture shown beside the name in the header of HTML mails; empty = name only. */
    @Value("${omnia.mail.logo-url:https://gjithcka.store/icons/icon-192.png}")
    private String logoUrl;

    public EmailServiceImpl(JavaMailSender mailSender) {
        this.mailSender = mailSender;
    }

    /** The web reset page with the token, or null when no web page is configured. */
    private String webResetLink(
            String token
    ) {
        if (webResetPasswordUrl == null
                || webResetPasswordUrl.isBlank()) {
            return null;
        }

        return UriComponentsBuilder
                .fromUriString(webResetPasswordUrl.trim())
                .queryParam("token", token)
                .encode()
                .build()
                .toUriString();
    }

    private String webResetSection(
            String token
    ) {
        String webLink = webResetLink(token);

        if (webLink == null) {
            return "";
        }

        return "\n\nNëse je në kompjuter, rivendose në faqen e Omnia:\n"
                + webLink;
    }

    @Override
    public void sendEmailVerification(
            String recipientEmail,
            String recipientName,
            String token
    ) {

        String verificationLink =
                backendBaseUrl
                        + "/api/auth/verify-email?token="
                        + token;

        String subject = "Verifiko email-in tënd në Omnia";

        String body =
                "Përshëndetje " + recipientName + ",\n\n"
                        + "Faleminderit që u regjistrove në Omnia.\n\n"
                        + "Për të konfirmuar adresën tënde të email-it, hap linkun më poshtë:\n\n"
                        + verificationLink
                        + "\n\nLinku skadon pas 24 orësh.\n\n"
                        + "Nëse nuk e krijove ti këtë llogari, mund ta shpërfillësh këtë email.\n\n"
                        + "Ekipi Omnia";

        sendEmail(
                recipientEmail,
                subject,
                body,
                verificationLink,
                "Verifiko email-in"
        );
    }

    @Override
    public void sendPasswordResetEmail(
            String recipientEmail,
            String recipientName,
            String token
    ) {

        String passwordResetLink =
                resetPasswordUrl
                        + "?token="
                        + token;

        String subject = "Rivendos fjalëkalimin në Omnia";

        String body =
                "Përshëndetje " + recipientName + ",\n\n"
                        + "Kemi marrë një kërkesë për të rivendosur fjalëkalimin tënd në Omnia.\n\n"
                        + "Për të zgjedhur një fjalëkalim të ri, hap linkun më poshtë:\n\n"
                        + passwordResetLink
                        + webResetSection(token)
                        + "\n\nKodi për rivendosje manuale:\n"
                        + token
                        + "\n\nLinku skadon pas 30 minutash dhe mund të përdoret vetëm një herë.\n\n"
                        + "Nëse nuk e kërkove ti ndryshimin e fjalëkalimit, shpërfille këtë email.\n\n"
                        + "Ekipi Omnia";

        // The button takes the app link; when that is not a web address (an app-only scheme)
        // it takes the web page instead, if one is configured.
        String mainLink =
                EmailHtmlRenderer.isSafeUrl(passwordResetLink)
                        ? passwordResetLink
                        : webResetLink(token);

        sendEmail(
                recipientEmail,
                subject,
                body,
                mainLink,
                "Rivendos fjalëkalimin"
        );
    }
    @Override
    public void sendOrderStatusEmail(
            String recipientEmail,
            String recipientName,
            Long orderId,
            OrderStatus status,
            BigDecimal totalAmount
    ) {
        String subject;
        String statusMessage;

        switch (status) {
            case PENDING -> {
                subject =
                        "Porosia juaj Omnia u krijua";

                statusMessage =
                        "Porosia juaj u krijua me sukses "
                                + "dhe është në pritje të konfirmimit.";
            }

            case CONFIRMED -> {
                subject =
                        "Porosia juaj Omnia u konfirmua";

                statusMessage =
                        "Porosia juaj është konfirmuar.";
            }

            case PROCESSING -> {
                subject =
                        "Porosia juaj Omnia është në përpunim";

                statusMessage =
                        "Porosia juaj po përgatitet.";
            }

            case SHIPPED -> {
                subject =
                        "Porosia juaj Omnia është dërguar";

                statusMessage =
                        "Porosia juaj është nisur për dërgesë.";
            }

            case DELIVERED -> {
                subject =
                        "Porosia juaj Omnia u dorëzua";

                statusMessage =
                        "Porosia juaj është dorëzuar me sukses.";
            }

            case CANCELLED -> {
                subject =
                        "Porosia juaj Omnia u anulua";

                statusMessage =
                        "Porosia juaj është anuluar.";
            }

            default -> {
                subject =
                        "Statusi i porosisë suaj Omnia ndryshoi";

                statusMessage =
                        "Statusi i porosisë suaj është përditësuar.";
            }
        }

        String displayName =
                recipientName == null
                        || recipientName.trim().isEmpty()
                        ? "klient"
                        : recipientName.trim();

        String formattedTotal =
                totalAmount == null
                        ? "-"
                        : totalAmount
                        .setScale(
                                2,
                                RoundingMode.HALF_UP
                        )
                        .toPlainString()
                        + " €";

        String body =
                "Përshëndetje "
                        + displayName
                        + ",\n\n"
                        + statusMessage
                        + "\n\n"
                        + "Porosia: #"
                        + orderId
                        + "\n"
                        + "Statusi: "
                        + getOrderStatusLabel(status)
                        + "\n"
                        + "Totali: "
                        + formattedTotal
                        + "\n\n"
                        + "Faleminderit që zgjodhët Omnia.\n\n"
                        + "Ekipi Omnia";

        sendSimpleEmail(
                recipientEmail,
                subject,
                body
        );
    }
    private String getOrderStatusLabel(
            OrderStatus status
    ) {
        if (status == null) {
            return "-";
        }

        return switch (status) {
            case PENDING -> "Në pritje";
            case CONFIRMED -> "Konfirmuar";
            case PROCESSING -> "Në përpunim";
            case SHIPPED -> "Dërguar";
            case DELIVERED -> "E dorëzuar";
            case CANCELLED -> "E anuluar";
        };
    }

    @Override
    public void sendInquiryEmail(
            String recipientEmail,
            com.omnia.backend.event.InquiryCreatedEvent inquiry
    ) {
        boolean visit = "VISIT".equals(inquiry.type());
        String product = inquiry.productName() == null ? "" : inquiry.productName().strip();
        String subject = inquiryTitle(visit, product);

        StringBuilder body = new StringBuilder()
                .append("Përshëndetje")
                .append(inquiry.companyName() == null || inquiry.companyName().isBlank()
                        ? "" : " " + inquiry.companyName().strip())
                .append(",\n\n")
                .append(visit
                        ? "Një blerës kërkon të vizitojë pronën tuaj në Omnia.\n\n"
                        : "Një blerës kërkon t'ju kontaktojë për njoftimin tuaj në Omnia.\n\n")
                .append("Njoftimi: ").append(product)
                .append(" (#").append(inquiry.productId()).append(")\n")
                .append("Emri: ").append(inquiry.contactName()).append("\n")
                .append("Telefoni: ").append(inquiry.contactPhone()).append("\n");
        if (inquiry.visitAt() != null) {
            body.append("Orari i zgjedhur: ")
                    .append(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")
                            .format(inquiry.visitAt()))
                    .append("\n");
        } else if (inquiry.preferredDate() != null) {
            body.append("Data e dëshiruar: ")
                    .append(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy")
                            .format(inquiry.preferredDate()))
                    .append("\n");
        }
        if (inquiry.message() != null && !inquiry.message().isBlank()) {
            body.append("Mesazhi: ").append(inquiry.message().strip()).append("\n");
        }
        body.append("\nKërkesën e gjeni te paneli i kompanisë → Kërkesat e blerësve, ")
                .append("ku mund t'i ndryshoni edhe statusin.\n\n")
                .append("Ekipi Omnia");

        sendSimpleEmail(recipientEmail, subject, body.toString());
    }

    /** "Kërkesë e re për vizitë: <titulli>" / "Kërkesë e re për kontakt: <titulli>". */
    static String inquiryTitle(boolean visit, String productName) {
        String title = (visit ? "Kërkesë e re për vizitë: " : "Kërkesë e re për kontakt: ")
                + (productName == null ? "" : productName.strip());
        return title.length() > 150 ? title.substring(0, 149) + "…" : title;
    }

    @Override
    public void sendSellerApplicationDecisionEmail(
            com.omnia.backend.event.SellerApplicationDecidedEvent decision
    ) {
        String store = decision.storeName() == null ? "" : decision.storeName().strip();
        String name = decision.recipientName() == null || decision.recipientName().isBlank()
                ? "" : " " + decision.recipientName().strip();
        StringBuilder body = new StringBuilder("Përshëndetje").append(name).append(",\n\n");
        String subject;
        if (decision.approved()) {
            subject = "Aplikimi u pranua — dyqani yt është gati";
            body.append("Aplikimi yt për të shitur në Omnia u pranua. Dyqani «")
                    .append(store)
                    .append("» është gati: hyr në llogari dhe shto njoftimet e para te paneli i dyqanit.\n\n");
        } else {
            subject = "Aplikimi u refuzua";
            body.append("Aplikimi yt për dyqanin «").append(store).append("» nuk u pranua.\n\n")
                    .append("Arsyeja: ").append(decision.reason() == null ? "" : decision.reason().strip())
                    .append("\n\nMund ta rregullosh dhe të aplikosh përsëri nga faqja «Bëhu shitës».\n\n");
        }
        body.append("Ekipi Omnia");
        sendSimpleEmail(decision.recipientEmail(), subject, body.toString());
    }

    @Override
    public void sendNewDeviceLoginEmail(String recipientEmail, String firstName, String device, String when) {
        String name = firstName == null || firstName.isBlank() ? "" : " " + firstName.strip();
        String body = "Përshëndetje" + name + ",\n\n"
                + "Në llogarinë tënde Omnia u hy nga një pajisje e re.\n\n"
                + "Pajisja: " + device + "\n"
                + "Koha: " + when + " (ora e Tiranës)\n\n"
                + "Nëse ishe ti, nuk ke pse të bësh asgjë.\n"
                + "Nëse nuk ishe ti, ndrysho menjëherë fjalëkalimin dhe aktivizo verifikimin me dy hapa "
                + "te Llogaria → Siguria.\n\n"
                + "Ekipi Omnia";
        sendSimpleEmail(recipientEmail, "Hyrje nga një pajisje e re", body);
    }

    private void sendSimpleEmail(
            String recipientEmail,
            String subject,
            String body
    ) {
        sendEmail(recipientEmail, subject, body, null, null);
    }

    /**
     * The single place every mail leaves from. With HTML on, the mail is multipart/alternative:
     * the plain text unchanged, plus the same text in the shared Omnia layout; {@code mainUrl}
     * (optional) becomes the button.
     */
    private void sendEmail(
            String recipientEmail,
            String subject,
            String body,
            String mainUrl,
            String buttonLabel
    ) {
        if (!htmlEnabled) {
            sendPlainTextEmail(recipientEmail, subject, body);
            return;
        }

        MimeMessage message = mailSender.createMimeMessage();
        try {
            MimeMessageHelper helper = new MimeMessageHelper(
                    message,
                    MimeMessageHelper.MULTIPART_MODE_NO,
                    "UTF-8"
            );
            helper.setFrom(senderEmail);
            helper.setTo(recipientEmail);
            helper.setSubject(subject);

            MimeBodyPart textPart = new MimeBodyPart();
            textPart.setText(body, "UTF-8", "plain");

            MimeBodyPart htmlPart = new MimeBodyPart();
            htmlPart.setText(
                    EmailHtmlRenderer.render(subject, body, mainUrl, buttonLabel, logoUrl),
                    "UTF-8",
                    "html"
            );

            // Least rich first: mail clients show the last part they can display.
            MimeMultipart alternative = new MimeMultipart("alternative");
            alternative.addBodyPart(textPart);
            alternative.addBodyPart(htmlPart);
            message.setContent(alternative);
        } catch (MessagingException e) {
            throw new MailPreparationException("Could not build the e-mail", e);
        }

        mailSender.send(message);
    }

    private void sendPlainTextEmail(
            String recipientEmail,
            String subject,
            String body
    ) {

        SimpleMailMessage message = new SimpleMailMessage();

        message.setFrom(senderEmail);
        message.setTo(recipientEmail);
        message.setSubject(subject);
        message.setText(body);

        mailSender.send(message);
    }
}