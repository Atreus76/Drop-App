package app.drop.order;

import app.drop.messages.Location;

import java.util.Random;

/** Real maps are not part of this project, so this makes up where an address is. */
final class AddressBook {

    /** The same address always gives the same point, 0.5 to 2 km from the restaurant. */
    static Location locate(String address, Location near) {
        var random = new Random(address.hashCode());
        var angle = random.nextDouble() * 2 * Math.PI;
        var km = 0.5 + 1.5 * random.nextDouble();
        return new Location(near.lat() + km / 111.2 * Math.cos(angle),
                near.lng() + km / (111.2 * Math.cos(Math.toRadians(near.lat()))) * Math.sin(angle));
    }

    private AddressBook() {
    }
}
