package prism.api.event;

import prism.api.hypixel.Location;

/** You moved to another Hypixel server (a lobby, pregame or game). Posted on the client thread. */
public final class LocationEvent {
    private final Location location;

    public LocationEvent(Location location) { this.location = location; }

    public Location location() { return location; }
}
