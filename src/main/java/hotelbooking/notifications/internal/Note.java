package hotelbooking.notifications.internal;

import hotelbooking.notifications.Confirmation;
import java.time.LocalDate;
import tools.jackson.databind.json.JsonMapper;

// P12c Step 2: one note from the outbox - "somebody must be told about R101" - as the relay
// publishes it and the email service is handed it. id is the outbox row's id, the same in every copy
// of the note, so it is what decides whether a note was handled before.
public record Note(long id, String event, String reservationId, String payload) {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    // What the email needs, kept in the outbox row as JSON so the note can be sent without reading the
    // reservations table - the email service may run long after, or far from, the booking.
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
