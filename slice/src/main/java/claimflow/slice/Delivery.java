package claimflow.slice;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Outside messages (e-mail, SMS, WhatsApp). A message only points the person back to the app: it names the claim and says
 * there is news, and never carries medical details, amounts or reasons. The provider is a plug: this build ships a recording
 * stand-in, because no mail, SMS or WhatsApp account is available here.
 */
final class Delivery {

    private Delivery() {
    }

    enum Channel { EMAIL, SMS, WHATSAPP }

    enum Status { QUEUED, SENT, FAILED }

    static final class Outgoing {
        final UUID id = UUID.randomUUID();
        final String toEmail;
        final Channel channel;
        final String address;
        final String subject;
        final String body;
        final String claimNumber;
        final Instant createdAt;
        Status status = Status.QUEUED;
        int attempts;
        String lastError;
        Instant nextAttemptAt;
        Instant sentAt;

        Outgoing(String toEmail, Channel channel, String address, String subject, String body, String claimNumber, Instant createdAt) {
            this.toEmail = toEmail;
            this.channel = channel;
            this.address = address;
            this.subject = subject;
            this.body = body;
            this.claimNumber = claimNumber;
            this.createdAt = createdAt;
            this.nextAttemptAt = createdAt;
        }
    }

    /** A provider. Throwing means "try again later". */
    interface Provider {
        void send(Outgoing message) throws Exception;
    }

    /** Stand-in that records what a real provider would have sent. */
    static final class Recording implements Provider {
        private final List<Outgoing> sent = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void send(Outgoing message) {
            sent.add(message);
        }

        List<Outgoing> sent() {
            return sent;
        }
    }

    static String maskPhone(String phone) {
        if (phone == null || phone.length() < 6) {
            return "";
        }
        return phone.substring(0, 3) + "*".repeat(phone.length() - 7) + phone.substring(phone.length() - 4);
    }

    static final java.util.regex.Pattern INDIA_MOBILE = java.util.regex.Pattern.compile("^\\+91[6-9][0-9]{9}$");
}
