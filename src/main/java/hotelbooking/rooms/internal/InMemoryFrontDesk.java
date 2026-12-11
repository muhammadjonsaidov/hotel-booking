package hotelbooking.rooms.internal;

import hotelbooking.rooms.FrontDesk;
import hotelbooking.rooms.Room;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** P12c: in-memory front desk for the demo, the race and the tests; rooms are in service until taken out. */
public class InMemoryFrontDesk implements FrontDesk {
    private final Set<String> outOfService = ConcurrentHashMap.newKeySet();

    @Override
    public boolean inService(Room room) {
        return !outOfService.contains(room.number());
    }

    public void takeOutOfService(String roomNumber) {
        outOfService.add(roomNumber);
    }
}
