package com.omnia.backend.service.impl;

import com.omnia.backend.enums.OrderStatus;
import com.omnia.backend.event.InquiryCreatedEvent;
import com.omnia.backend.event.SellerApplicationDecidedEvent;
import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** The branded HTML mails: multipart/alternative, the old text untouched, everything escaped. */
@ExtendWith(MockitoExtension.class)
class EmailServiceImplHtmlTest {

    private static final String BUTTON_STYLE = "padding:13px 28px;";

    @Mock
    private JavaMailSender mailSender;

    private EmailServiceImpl emailService;

    @BeforeEach
    void setUp() {
        emailService = new EmailServiceImpl(mailSender);
        ReflectionTestUtils.setField(emailService, "senderEmail", "omnia@example.com");
        ReflectionTestUtils.setField(emailService, "backendBaseUrl", "http://localhost:8080");
        ReflectionTestUtils.setField(emailService, "resetPasswordUrl", "http://localhost:3000/reset-password");
        ReflectionTestUtils.setField(emailService, "htmlEnabled", true);
    }

    /** One sent mail, taken apart. */
    private record Sent(MimeMessage message, String contentType, int parts,
                        String textType, String text, String htmlType, String html) {
    }

    /** Sends with HTML on and returns the captured mail. */
    private Sent sendHtml(Consumer<EmailServiceImpl> call) throws Exception {
        ReflectionTestUtils.setField(emailService, "htmlEnabled", true);
        clearInvocations(mailSender);
        when(mailSender.createMimeMessage()).thenReturn(new MimeMessage((Session) null));

        call.accept(emailService);

        ArgumentCaptor<MimeMessage> captor = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mailSender).send(captor.capture());
        verify(mailSender, never()).send(any(SimpleMailMessage.class));

        MimeMessage message = captor.getValue();
        message.saveChanges();
        MimeMultipart multipart = (MimeMultipart) message.getContent();
        return new Sent(
                message,
                message.getContentType(),
                multipart.getCount(),
                multipart.getBodyPart(0).getContentType(),
                (String) multipart.getBodyPart(0).getContent(),
                multipart.getBodyPart(1).getContentType(),
                (String) multipart.getBodyPart(1).getContent());
    }

    /** Sends the same mail with the switch off: today's plain-text mail. */
    private SimpleMailMessage sendPlain(Consumer<EmailServiceImpl> call) {
        ReflectionTestUtils.setField(emailService, "htmlEnabled", false);
        clearInvocations(mailSender);

        call.accept(emailService);

        ArgumentCaptor<SimpleMailMessage> captor = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(captor.capture());
        verify(mailSender, never()).createMimeMessage();
        verify(mailSender, never()).send(any(MimeMessage.class));
        return captor.getValue();
    }

    /** Both parts, same envelope and same text as the plain mail, shared layout around it. */
    private Sent assertHtmlTwinOfPlain(Consumer<EmailServiceImpl> call) throws Exception {
        SimpleMailMessage plain = sendPlain(call);
        Sent sent = sendHtml(call);

        assertTrue(sent.contentType().toLowerCase().startsWith("multipart/alternative"), sent.contentType());
        assertEquals(2, sent.parts());
        assertTrue(sent.textType().toLowerCase().startsWith("text/plain"), sent.textType());
        assertTrue(sent.htmlType().toLowerCase().startsWith("text/html"), sent.htmlType());
        assertTrue(sent.textType().toLowerCase().contains("utf-8"));
        assertTrue(sent.htmlType().toLowerCase().contains("utf-8"));

        assertEquals(plain.getText(), sent.text());
        assertEquals(plain.getSubject(), sent.message().getSubject());
        assertEquals(plain.getFrom(), ((InternetAddress) sent.message().getFrom()[0]).getAddress());
        assertEquals(1, sent.message().getAllRecipients().length);
        assertEquals(plain.getTo()[0],
                ((InternetAddress) sent.message().getRecipients(Message.RecipientType.TO)[0]).getAddress());

        assertLayout(sent.html());
        return sent;
    }

    private static final String LOGO = "https://gjithcka.store/icons/icon-192.png";

    private static void assertLayout(String html) {
        assertTrue(html.startsWith("<!DOCTYPE html>"));
        assertTrue(html.contains("<html lang=\"sq\""));
        assertTrue(html.contains(">Omnia</td>"), "header");
        assertTrue(html.contains(">Omnia · gjithcka.store</td>"), "footer");
        assertTrue(html.contains("max-width:600px"));
        assertTrue(html.contains("display:none"), "hidden preheader");
        assertTrue(html.contains(EmailHtmlRenderer.PRIMARY));

        String lower = html.toLowerCase();
        assertFalse(lower.contains("<script"));
        // The only picture a mail may carry is the logo in the header.
        assertTrue(count(lower, "<img") <= 1);
        assertFalse(lower.contains("<style"));
        assertFalse(lower.contains("<link"));
        assertFalse(lower.contains("url("));
        assertFalse(lower.contains("href=\"javascript"));
        assertFalse(lower.contains("@import"));
        assertFalse(lower.contains("@font-face"));
    }

    private static String preheaderOf(String html) {
        int start = html.indexOf("<div style=\"display:none");
        int open = html.indexOf('>', start) + 1;
        return html.substring(open, html.indexOf("</div>", open));
    }

    private static int count(String haystack, String needle) {
        int n = 0;
        for (int i = haystack.indexOf(needle); i >= 0; i = haystack.indexOf(needle, i + 1)) {
            n++;
        }
        return n;
    }

    @Test
    void verification_hasBothPartsTheOldTextAndTheButton() throws Exception {
        Sent sent = assertHtmlTwinOfPlain(s -> s.sendEmailVerification(
                "user@example.com", "Shkelqim Basha", "verification-token"));

        assertEquals("Verifiko email-in tënd në Omnia", sent.message().getSubject());
        assertEquals(
                "Përshëndetje Shkelqim Basha,\n\n"
                        + "Faleminderit që u regjistrove në Omnia.\n\n"
                        + "Për të konfirmuar adresën tënde të email-it, hap linkun më poshtë:\n\n"
                        + "http://localhost:8080/api/auth/verify-email?token=verification-token"
                        + "\n\nLinku skadon pas 24 orësh.\n\n"
                        + "Nëse nuk e krijove ti këtë llogari, mund ta shpërfillësh këtë email.\n\n"
                        + "Ekipi Omnia",
                sent.text());

        String link = "http://localhost:8080/api/auth/verify-email?token=verification-token";
        String html = sent.html();
        assertTrue(html.contains("<a href=\"" + link + "\" target=\"_blank\" rel=\"noopener noreferrer\""
                + " style=\"display:inline-block;" + BUTTON_STYLE));
        assertTrue(html.contains(">Verifiko email-in</a>"));
        assertEquals(1, count(html, BUTTON_STYLE), "one button");
        // The plain URL is repeated under the button.
        assertTrue(html.contains(">" + link + "</a></p>"));
        assertTrue(html.contains("<p style=\"margin:0 0 16px 0;\">Përshëndetje Shkelqim Basha,</p>"));
        assertTrue(html.contains("<p style=\"margin:0 0 16px 0;\">Linku skadon pas 24 orësh.</p>"));
        assertTrue(html.contains("<title>Verifiko email-in tënd në Omnia</title>"));
        assertEquals("Faleminderit që u regjistrove në Omnia.", preheaderOf(html));
        assertFalse(html.contains("<img"), "no logo configured in this test");
    }

    @Test
    void logo_defaultPropertyValueIsTheSiteIcon() throws Exception {
        org.springframework.beans.factory.annotation.Value value = EmailServiceImpl.class
                .getDeclaredField("logoUrl")
                .getAnnotation(org.springframework.beans.factory.annotation.Value.class);

        assertEquals("${omnia.mail.logo-url:" + LOGO + "}", value.value());
    }

    @Test
    void logo_sitsBeforeTheNameInTheHeader() throws Exception {
        ReflectionTestUtils.setField(emailService, "logoUrl", LOGO);

        Sent sent = assertHtmlTwinOfPlain(s -> s.sendEmailVerification("user@example.com", "Ana", "tok"));

        String html = sent.html();
        String img = "<img src=\"" + LOGO + "\" width=\"40\" height=\"40\" alt=\"\" border=\"0\""
                + " style=\"display:block;width:40px;height:40px;border:0;outline:none;"
                + "background-color:#ffffff;border-radius:8px;\">";
        assertEquals(1, count(html, "<img"));
        assertTrue(html.contains(img));
        assertTrue(html.contains("padding:0 12px 0 0;\">" + img + "</td>"), "12px gap after the logo");
        assertTrue(html.indexOf(img) < html.indexOf(">Omnia</td>"), "logo first, then the name");
        assertTrue(html.indexOf(img) > html.indexOf("bgcolor=\"" + EmailHtmlRenderer.PRIMARY + "\""), "in the band");
    }

    @Test
    void logo_emptyPropertyMeansTextOnly() throws Exception {
        for (String empty : new String[]{"", "   "}) {
            ReflectionTestUtils.setField(emailService, "logoUrl", empty);

            Sent sent = assertHtmlTwinOfPlain(s -> s.sendEmailVerification("user@example.com", "Ana", "tok"));

            assertFalse(sent.html().contains("<img"));
            assertTrue(sent.html().contains(">Omnia</td>"));
        }
    }

    @Test
    void logo_onlyHttpUrlsAndEscaped() {
        for (String bad : new String[]{"javascript:alert(1)", "data:image/png;base64,AAAA", "cid:logo",
                "//gjithcka.store/x.png", "https://a.b/x.png\" onerror=\"alert(1)"}) {
            assertFalse(EmailHtmlRenderer.render("S", "Tekst.", null, null, bad).contains("<img"), bad);
        }

        String html = EmailHtmlRenderer.render("S", "Tekst.", null, null, "https://a.b/x.png?a=1&b=\"><script>");
        assertTrue(html.contains("<img src=\"https://a.b/x.png?a=1&amp;b=&quot;&gt;&lt;script&gt;\" width=\"40\""));
        assertFalse(html.contains("<script"));
    }

    @Test
    void verification_escapesTheName() throws Exception {
        Sent sent = assertHtmlTwinOfPlain(s -> s.sendEmailVerification(
                "user@example.com", "<script>alert(1)</script> \"Ana\" & 'B'", "tok"));

        assertTrue(sent.text().contains("Përshëndetje <script>alert(1)</script> \"Ana\" & 'B',"));
        assertTrue(sent.html().contains(
                "Përshëndetje &lt;script&gt;alert(1)&lt;/script&gt; &quot;Ana&quot; &amp; &#39;B&#39;,"));
        assertFalse(sent.html().contains("<script"));
        assertFalse(sent.html().contains("\"Ana\""));
    }

    @Test
    void verification_escapesTheLinkInsideTheHref() throws Exception {
        Sent sent = assertHtmlTwinOfPlain(s -> s.sendEmailVerification(
                "user@example.com", "Ana", "a&b=\"><script>"));

        String escaped = "http://localhost:8080/api/auth/verify-email?token=a&amp;b=&quot;&gt;&lt;script&gt;";
        assertTrue(sent.html().contains("<a href=\"" + escaped + "\""));
        assertFalse(sent.html().contains("<script"));
        assertFalse(sent.html().contains("token=a&b"));
    }

    @Test
    void passwordReset_buttonGoesToTheResetLinkAndTheWebLinkStaysALink() throws Exception {
        ReflectionTestUtils.setField(emailService, "webResetPasswordUrl",
                "https://gjithcka.store/fjalekalimi/rivendos");

        Sent sent = assertHtmlTwinOfPlain(s -> s.sendPasswordResetEmail(
                "user@example.com", "Ana", "xyz789"));

        String html = sent.html();
        assertEquals("Rivendos fjalëkalimin në Omnia", sent.message().getSubject());
        assertTrue(html.contains("<a href=\"http://localhost:3000/reset-password?token=xyz789\" target=\"_blank\""
                + " rel=\"noopener noreferrer\" style=\"display:inline-block;" + BUTTON_STYLE));
        assertTrue(html.contains(">Rivendos fjalëkalimin</a>"));
        assertEquals(1, count(html, BUTTON_STYLE));
        assertTrue(html.contains("Nëse je në kompjuter, rivendose në faqen e Omnia:<br>\n"
                + "<a href=\"https://gjithcka.store/fjalekalimi/rivendos?token=xyz789\""));
        assertTrue(html.contains("Kodi për rivendosje manuale:<br>\nxyz789</p>"));
        assertEquals("Kemi marrë një kërkesë për të rivendosur fjalëkalimin tënd në Omnia.", preheaderOf(html));
    }

    @Test
    void passwordReset_appOnlySchemeIsNeverALink_theWebPageGetsTheButton() throws Exception {
        ReflectionTestUtils.setField(emailService, "resetPasswordUrl", "omnia://reset-password");
        ReflectionTestUtils.setField(emailService, "webResetPasswordUrl",
                "https://gjithcka.store/fjalekalimi/rivendos");

        Sent sent = assertHtmlTwinOfPlain(s -> s.sendPasswordResetEmail(
                "user@example.com", "Ana", "xyz789"));

        String html = sent.html();
        assertTrue(sent.text().contains("omnia://reset-password?token=xyz789"));
        assertTrue(html.contains("omnia://reset-password?token=xyz789"));
        assertFalse(html.contains("href=\"omnia:"));
        assertTrue(html.contains("<a href=\"https://gjithcka.store/fjalekalimi/rivendos?token=xyz789\""
                + " target=\"_blank\" rel=\"noopener noreferrer\" style=\"display:inline-block;" + BUTTON_STYLE));
    }

    @Test
    void passwordReset_appOnlySchemeWithoutWebPage_hasNoButtonAndNoLink() throws Exception {
        ReflectionTestUtils.setField(emailService, "resetPasswordUrl", "omnia://reset-password");

        Sent sent = assertHtmlTwinOfPlain(s -> s.sendPasswordResetEmail(
                "user@example.com", "Ana", "xyz789"));

        assertFalse(sent.html().contains("<a "));
        assertTrue(sent.html().contains("omnia://reset-password?token=xyz789"));
    }

    @Test
    void orderStatus_keepsLinesAndEscapesTheName() throws Exception {
        Sent sent = assertHtmlTwinOfPlain(s -> s.sendOrderStatusEmail(
                "buyer@example.com", "Ana <b>\"K\"</b>", 25L, OrderStatus.PENDING, new BigDecimal("39.4")));

        String html = sent.html();
        assertEquals("Porosia juaj Omnia u krijua", sent.message().getSubject());
        assertTrue(html.contains("Përshëndetje Ana &lt;b&gt;&quot;K&quot;&lt;/b&gt;,"));
        assertFalse(html.contains("<b>"));
        assertTrue(html.contains("<p style=\"margin:0 0 16px 0;\">Porosia: #25<br>\n"
                + "Statusi: Në pritje<br>\nTotali: 39.40 €</p>"));
        assertFalse(html.contains("<a "), "no link, so no button");
        assertEquals("Porosia juaj u krijua me sukses dhe është në pritje të konfirmimit.", preheaderOf(html));
    }

    @Test
    void orderStatus_everyStatusGoesOutAsHtml() throws Exception {
        for (OrderStatus status : OrderStatus.values()) {
            assertHtmlTwinOfPlain(s -> s.sendOrderStatusEmail(
                    "buyer@example.com", "Ana", 7L, status, new BigDecimal("10")));
        }
    }

    @Test
    void inquiry_escapesWhatTheBuyerTypedAndLinksOnlyHttpUrls() throws Exception {
        InquiryCreatedEvent inquiry = new InquiryCreatedEvent(
                7L, List.of("zyra@example.com"), "Prona \"A&B\" <Shpk>", "Apartament <script>alert(1)</script>",
                42L, "VISIT", "Ana \"X\" <i>", "+355691112233",
                "Shiko https://example.com/a?b=1&c=2. Ose javascript:alert(1) <img src=x onerror=alert(1)>",
                LocalDate.of(2026, 12, 5), LocalDateTime.of(2026, 12, 5, 10, 30));

        Sent sent = assertHtmlTwinOfPlain(s -> s.sendInquiryEmail("zyra@example.com", inquiry));

        String html = sent.html();
        assertEquals("Kërkesë e re për vizitë: Apartament <script>alert(1)</script>", sent.message().getSubject());
        assertTrue(html.contains(
                "<title>Kërkesë e re për vizitë: Apartament &lt;script&gt;alert(1)&lt;/script&gt;</title>"));
        assertTrue(html.contains("Përshëndetje Prona &quot;A&amp;B&quot; &lt;Shpk&gt;,"));
        assertTrue(html.contains("Njoftimi: Apartament &lt;script&gt;alert(1)&lt;/script&gt; (#42)<br>"));
        assertTrue(html.contains("Emri: Ana &quot;X&quot; &lt;i&gt;<br>"));
        assertTrue(html.contains("Orari i zgjedhur: 05.12.2026 10:30<br>"));
        // The bare URL is a link, without the full stop that ends the sentence.
        assertTrue(html.contains("Mesazhi: Shiko <a href=\"https://example.com/a?b=1&amp;c=2\" target=\"_blank\""));
        assertTrue(html.contains(">https://example.com/a?b=1&amp;c=2</a>. Ose javascript:alert(1) "
                + "&lt;img src=x onerror=alert(1)&gt;"));
        assertEquals(1, count(html, "<a "));
        assertFalse(html.contains("<img"));
        assertFalse(html.contains("<i>"));
        assertFalse(html.contains("href=\"javascript"));
        assertEquals("Një blerës kërkon të vizitojë pronën tuaj në Omnia.", preheaderOf(html));
    }

    @Test
    void sellerApplication_approvedAndRejectedEscapeTheShopAndTheReason() throws Exception {
        Sent approved = assertHtmlTwinOfPlain(s -> s.sendSellerApplicationDecisionEmail(
                new SellerApplicationDecidedEvent(1L, "ana@example.com", "Ana", "Dyqani \"<script>\"", true, null)));
        assertEquals("Aplikimi u pranua — dyqani yt është gati", approved.message().getSubject());
        assertTrue(approved.html().contains("Dyqani «Dyqani &quot;&lt;script&gt;&quot;» është gati"));
        assertFalse(approved.html().contains("<script"));

        Sent rejected = assertHtmlTwinOfPlain(s -> s.sendSellerApplicationDecisionEmail(
                new SellerApplicationDecidedEvent(1L, "ana@example.com", "Ana", "Dyqani <b>",
                        false, "Mungon \"NIPT\" <script>x</script>")));
        assertEquals("Aplikimi u refuzua", rejected.message().getSubject());
        assertTrue(rejected.html().contains("Aplikimi yt për dyqanin «Dyqani &lt;b&gt;» nuk u pranua."));
        assertTrue(rejected.html().contains("Arsyeja: Mungon &quot;NIPT&quot; &lt;script&gt;x&lt;/script&gt;"));
        assertFalse(rejected.html().contains("<script"));
    }

    @Test
    void newDeviceLogin_escapesTheDevice() throws Exception {
        Sent sent = assertHtmlTwinOfPlain(s -> s.sendNewDeviceLoginEmail(
                "ana@example.com", "Ana", "Chrome <script>\"x\"</script>", "13.12.2026 10:00"));

        assertEquals("Hyrje nga një pajisje e re", sent.message().getSubject());
        assertTrue(sent.html().contains("Pajisja: Chrome &lt;script&gt;&quot;x&quot;&lt;/script&gt;<br>\n"
                + "Koha: 13.12.2026 10:00 (ora e Tiranës)</p>"));
        assertFalse(sent.html().contains("<script"));
    }

    @Test
    void switchOff_sendsThePlainTextMailOnly() {
        SimpleMailMessage message = sendPlain(s -> s.sendEmailVerification(
                "user@example.com", "Ana", "tok"));

        assertEquals("omnia@example.com", message.getFrom());
        assertArrayEquals(new String[]{"user@example.com"}, message.getTo());
        assertEquals("Verifiko email-in tënd në Omnia", message.getSubject());
        assertTrue(message.getText().startsWith("Përshëndetje Ana,\n\n"));
        assertFalse(message.getText().contains("<"));
    }

    @Test
    void htmlMail_propagatesMailSenderException() {
        when(mailSender.createMimeMessage()).thenReturn(new MimeMessage((Session) null));
        doThrow(new RuntimeException("SMTP failure")).when(mailSender).send(any(MimeMessage.class));

        RuntimeException exception = assertThrows(RuntimeException.class,
                () -> emailService.sendEmailVerification("user@example.com", "User", "token"));

        assertEquals("SMTP failure", exception.getMessage());
    }

    @Test
    void renderer_refusesNonHttpMainUrlsAndBrokenOnes() {
        assertTrue(EmailHtmlRenderer.isSafeUrl("https://gjithcka.store/x"));
        assertTrue(EmailHtmlRenderer.isSafeUrl("HTTP://gjithcka.store"));
        assertFalse(EmailHtmlRenderer.isSafeUrl("javascript:alert(1)"));
        assertFalse(EmailHtmlRenderer.isSafeUrl("data:text/html,x"));
        assertFalse(EmailHtmlRenderer.isSafeUrl("omnia://reset"));
        assertFalse(EmailHtmlRenderer.isSafeUrl("https://a.b/ c"));
        assertFalse(EmailHtmlRenderer.isSafeUrl("//gjithcka.store"));
        assertFalse(EmailHtmlRenderer.isSafeUrl(null));

        String html = EmailHtmlRenderer.render("S", "Tekst.\n\njavascript:alert(1)", "javascript:alert(1)", "Hap", null);
        assertFalse(html.contains("<a "));
        assertFalse(html.contains("href"));
    }

    @Test
    void renderer_putsTheButtonAtTheEndWhenTheTextDoesNotShowTheUrl() {
        String html = EmailHtmlRenderer.render("S", "Një.\r\nDy.\n\n\nTre.", "https://gjithcka.store/p?a=1&b=2", "Hap <b>", null);

        assertTrue(html.contains("<p style=\"margin:0 0 16px 0;\">Një.<br>\nDy.</p>\n"
                + "<p style=\"margin:0 0 16px 0;\">Tre.</p>\n<table"));
        assertTrue(html.contains("<a href=\"https://gjithcka.store/p?a=1&amp;b=2\""));
        assertTrue(html.contains(">Hap &lt;b&gt;</a>"));
        assertEquals("Një.", preheaderOf(html));
    }
}
