package hotelbooking.rooms;

/**
 * P12c: reports which rooms are out of service. Queried live on every call, since a room can go out of
 * service while it is being booked.
 */
public interface FrontDesk {
    boolean inService(Room room);
}
