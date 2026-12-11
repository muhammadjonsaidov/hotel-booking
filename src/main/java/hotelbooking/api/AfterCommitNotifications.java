package hotelbooking.api;

import java.util.ArrayList;
import java.util.List;

import hotelbooking.notifications.Confirmation;
import hotelbooking.notifications.NotificationSender;

// Fix after P12b Step 3: a confirmation is only sent for a booking that was really committed.
//
// BookingService asks for the email inside the request, before the unit of work has committed - and
// since P12b a booking can still be undone after that point: the two-phase commit aborts (503) when a
// database cannot promise. So the web app gives each request this sender. It only holds the
// confirmations; the unit of work releases them to the real sender once the commit went through, and
// simply drops them when the request was rolled back.
public class AfterCommitNotifications implements NotificationSender {
    private final NotificationSender sender;
    private final List<Confirmation> held = new ArrayList<>();

    public AfterCommitNotifications(NotificationSender sender) {
        this.sender = sender;
    }

    // Holds the confirmation until the booking is committed. Never fails, so BookingService never
    // reports a failed notification for it; the real sender's own failures happen in release.
    @Override
    public void sendConfirmation(Confirmation confirmation) {
        held.add(confirmation);
    }

    // The booking is committed: hand every held confirmation to the real sender. A failure there is
    // the email's, not the booking's - the booking stays, and the guest is owed an email.
    public void release() {
        for (Confirmation confirmation : held) {
            try {
                sender.sendConfirmation(confirmation);
            } catch (RuntimeException failure) {
                System.out.println("The confirmation for " + confirmation.reservationId()
                    + " could not be handed over (" + failure.getMessage() + "); the booking stands.");
            }
        }
        held.clear();
    }

    // How many confirmations are waiting for the commit.
    public int held() {
        return held.size();
    }
}
