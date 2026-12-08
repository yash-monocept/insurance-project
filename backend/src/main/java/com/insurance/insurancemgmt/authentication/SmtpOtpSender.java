package com.insurance.insurancemgmt.authentication;

import com.insurance.insurancemgmt.common.exception.BusinessException;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;

/**
 * Sends OTP codes as transactional email through an SMTP relay. The default
 * configuration points at AWS SES, but any SMTP provider works unchanged.
 */
public class SmtpOtpSender implements OtpSender {

    private static final Logger log = LoggerFactory.getLogger(SmtpOtpSender.class);
    private static final String SUBJECT = "Your verification code";

    private final JavaMailSender mailSender;
    private final String from;

    public SmtpOtpSender(JavaMailSender mailSender, String from) {
        this.mailSender = mailSender;
        this.from = from;
    }

    @Override
    public void send(OtpService.Purpose purpose, String email, String mobileNumber,
                     String code, int expiryMinutes) {
        try {
            MimeMessage message = mailSender.createMimeMessage();
            // true = multipart, so the message carries both plain text and HTML.
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(from);
            helper.setTo(email);
            helper.setSubject(SUBJECT);
            helper.setText(textBody(code, expiryMinutes), htmlBody(code, expiryMinutes));

            mailSender.send(message);
            log.info("OTP email sent purpose={} to={}", purpose, mask(email));
        } catch (MessagingException | MailException ex) {
            // Never log the code, even when delivery fails.
            log.error("OTP email failed purpose={} to={}", purpose, mask(email), ex);
            throw new BusinessException(
                    "We could not send the verification email. Please try again.",
                    "OTP_DELIVERY_FAILED", 503);
        }
    }

    private static String textBody(String code, int expiryMinutes) {
        return "Your verification code is " + code + ".\n\n"
                + "It expires in " + expiryMinutes + " minutes.\n"
                + "If you did not request this, you can ignore this email.";
    }

    private static String htmlBody(String code, int expiryMinutes) {
        return "<p>Your verification code is</p>"
                + "<p style=\"font-size:28px;font-weight:700;letter-spacing:6px\">" + code + "</p>"
                + "<p>It expires in " + expiryMinutes + " minutes.</p>"
                + "<p style=\"color:#666\">If you did not request this, you can ignore this email.</p>";
    }

    private static String mask(String email) {
        int at = email.indexOf('@');
        return at <= 1 ? "***" : email.charAt(0) + "***" + email.substring(at);
    }
}
