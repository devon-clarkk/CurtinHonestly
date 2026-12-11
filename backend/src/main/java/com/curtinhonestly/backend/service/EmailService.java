package com.curtinhonestly.backend.service;

import jakarta.mail.internet.MimeMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Sends transactional email over SMTP. Provider-agnostic: point {@code spring.mail.*}
 * at Resend / Brevo / SES SMTP. When SMTP is not configured (no {@code spring.mail.host}
 * or no {@link JavaMailSender} bean), it logs the message instead of throwing, so
 * flows like registration never break locally or on an unconfigured environment.
 *
 * <p>Neither send method ever throws. Callers run inside transactions that must not
 * roll back because a mail relay hiccuped; the user can always re-request a link.
 */
@Service
@Slf4j
public class EmailService {

    /** Window for the per-recipient cap. */
    static final Duration RECIPIENT_WINDOW = Duration.ofHours(1);

    /**
     * Above this many distinct recipients in the window, new recipients are not
     * tracked (and so not capped). Bounds memory under an address-rotation flood;
     * the per-IP limits in RateLimitFilter still apply to the endpoints that send.
     */
    static final int MAX_TRACKED_RECIPIENTS = 50_000;

    private final ObjectProvider<JavaMailSender> mailSenderProvider;
    private final String from;
    private final boolean configured;
    private final int maxPerRecipientPerHour;
    private final Clock clock;

    // Recipient (lower-cased) -> send times inside RECIPIENT_WINDOW. In memory and per
    // replica, like RateLimiter: a cheap brake, not an exact quota.
    private final ConcurrentHashMap<String, Deque<Instant>> recentSends = new ConcurrentHashMap<>();

    /** Default cap; for tests and callers outside Spring. */
    public EmailService(ObjectProvider<JavaMailSender> mailSenderProvider, String from, String mailHost) {
        this(mailSenderProvider, from, mailHost, DEFAULT_MAX_PER_RECIPIENT_PER_HOUR, Clock.systemUTC());
    }

    @Autowired
    public EmailService(ObjectProvider<JavaMailSender> mailSenderProvider,
                        @Value("${app.mail.from:no-reply@curtinhonestly.com}") String from,
                        @Value("${spring.mail.host:}") String mailHost,
                        @Value("${app.mail.max-per-recipient-per-hour:" + DEFAULT_MAX_PER_RECIPIENT_PER_HOUR + "}")
                        int maxPerRecipientPerHour) {
        this(mailSenderProvider, from, mailHost, maxPerRecipientPerHour, Clock.systemUTC());
    }

    EmailService(ObjectProvider<JavaMailSender> mailSenderProvider, String from, String mailHost,
                 int maxPerRecipientPerHour, Clock clock) {
        this.mailSenderProvider = mailSenderProvider;
        this.from = from;
        this.configured = mailHost != null && !mailHost.isBlank();
        this.maxPerRecipientPerHour = maxPerRecipientPerHour;
        this.clock = clock;
    }

    /**
     * Default per-recipient cap. Every user-facing flow sends at most a handful of
     * mails an hour to one address (verification, reset, "someone tried to sign up
     * with your address"), and each of those endpoints is already limited per IP.
     * This stops the same inbox being flooded from many IPs, and stops a flood of
     * cheap actions (signups, unit requests) burning the SMTP provider's daily quota
     * through admin alerts. Set to 0 or less to disable.
     */
    static final int DEFAULT_MAX_PER_RECIPIENT_PER_HOUR = 20;

    /** True when {@code spring.mail.host} is set, so a send can actually leave the box. */
    public boolean isConfigured() {
        return configured;
    }

    /** Plain-text only. Use {@link #send(String, String, String, String)} when the mail carries a link. */
    public void send(String to, String subject, String body) {
        JavaMailSender sender = configuredSender(to, subject, body);
        if (sender == null) {
            return;
        }

        try {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setFrom(from);
            message.setTo(to);
            message.setSubject(subject);
            message.setText(body);
            sender.send(message);
            log.info("Sent email to={}, subject='{}'", to, subject);
        } catch (Exception e) {
            log.error("Failed to send email to={}, subject='{}': {}", to, subject, e.getMessage());
        }
    }

    /**
     * Send a {@code multipart/alternative} message: an HTML part (so a link can be a
     * real {@code <a href>} rather than a bare URL a mail client has to guess the
     * boundaries of) plus a plain-text part for clients that prefer or require it.
     * The text part is also what gets logged when SMTP is not configured.
     */
    public void send(String to, String subject, String textBody, String htmlBody) {
        JavaMailSender sender = configuredSender(to, subject, textBody);
        if (sender == null) {
            return;
        }

        try {
            MimeMessage message = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, StandardCharsets.UTF_8.name());
            helper.setFrom(from);
            helper.setTo(to);
            helper.setSubject(subject);
            helper.setText(textBody, htmlBody);
            sender.send(message);
            log.info("Sent email to={}, subject='{}'", to, subject);
        } catch (Exception e) {
            log.error("Failed to send email to={}, subject='{}': {}", to, subject, e.getMessage());
        }
    }

    /**
     * The sender to use, or {@code null} after logging the would-be message when SMTP
     * is not configured. Logging the body is what makes local development workable:
     * the emailed link is only ever visible in the log.
     */
    private JavaMailSender configuredSender(String to, String subject, String textBody) {
        if (!allowRecipient(to)) {
            log.warn("Per-recipient email cap reached ({} per hour); dropping message, subject='{}'",
                    maxPerRecipientPerHour, subject);
            return null;
        }
        JavaMailSender sender = configured ? mailSenderProvider.getIfAvailable() : null;
        if (sender == null) {
            log.warn("Email not configured (spring.mail.host unset), skipping real send. "
                    + "Would send to={}, subject='{}'.\n{}", to, subject, textBody);
        }
        return sender;
    }

    /**
     * Records a send to {@code to} and returns false when that address has already had
     * {@link #maxPerRecipientPerHour} mails in the last hour. Never throws.
     */
    boolean allowRecipient(String to) {
        if (maxPerRecipientPerHour <= 0 || to == null) {
            return true;
        }
        try {
            Instant now = clock.instant();
            Instant windowStart = now.minus(RECIPIENT_WINDOW);
            String key = to.trim().toLowerCase(Locale.ROOT);

            if (!recentSends.containsKey(key) && recentSends.size() >= MAX_TRACKED_RECIPIENTS) {
                sweep(windowStart);
                if (recentSends.size() >= MAX_TRACKED_RECIPIENTS) {
                    return true;
                }
            }

            Deque<Instant> sends = recentSends.computeIfAbsent(key, k -> new ArrayDeque<>());
            synchronized (sends) {
                while (!sends.isEmpty() && sends.peekFirst().isBefore(windowStart)) {
                    sends.pollFirst();
                }
                if (sends.size() >= maxPerRecipientPerHour) {
                    return false;
                }
                sends.addLast(now);
                return true;
            }
        } catch (RuntimeException e) {
            // The cap is a brake, not a gate: a bug here must never stop mail.
            log.error("Per-recipient email cap check failed; sending anyway: {}", e.getMessage());
            return true;
        }
    }

    private void sweep(Instant windowStart) {
        recentSends.forEach((key, sends) -> {
            synchronized (sends) {
                Instant newest = sends.peekLast();
                if (newest == null || newest.isBefore(windowStart)) {
                    recentSends.remove(key, sends);
                }
            }
        });
    }
}
