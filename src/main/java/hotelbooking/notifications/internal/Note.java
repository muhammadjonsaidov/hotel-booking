package hotelbooking.notifications.internal;

import hotelbooking.notifications.Confirmation;
import java.time.LocalDate;
import tools.jackson.databind.json.JsonMapper;

/**
 * P12c Step 2: an outbox note as published by the relay and delivered to the email service.
 * id is the outbox row id, identical in every copy, and is the deduplication key.
 */
public record Note(long id, String event, String reservationId, String payload) {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Email fields stored as JSON in the outbox row, so sending never reads the reservations table. */
    public record Payload(String reservationId, String guestEmail, String room, String checkIn, String checkOut) {
        public String toJson() {
            return JSON.writeValueAsString(this);
        }
    }

    public Confirmation confirmation() {
        Payload fields = JSON.readValue(payload, Payload.class);
        return new Confirmation(fields.reservationId(), fields.guestEmail(), fields.room(),
            LocalDate.parse(fields.checkIn()), LocalDate.parse(fields.checkOut()));
    }
}
