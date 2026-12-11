package hotelbooking.rooms.internal;

import hotelbooking.rooms.FrontDesk;
import hotelbooking.rooms.Room;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

// P12c: the front desk in a set, for the demo, the race and the tests. Every room is in service until
// the desk takes it out.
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
