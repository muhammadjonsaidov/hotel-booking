package hotelbooking.rooms;

import java.util.List;

/** Rooms' public contract: the rooms the hotel sells (database-backed since P07). */
public interface RoomCatalog {
    public List<Room> all();
}
