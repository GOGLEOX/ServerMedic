package com.gogleox.servermedic.remediation;

import java.util.Set;

/**
 * What was seen of one entity at one moment.
 *
 * @param category       which kind of thing it is, {@link Category#ENTITIES} if it is none of the others
 * @param item           the item's ID, or null if it isn't a dropped item
 * @param mark           changes when the entity becomes something else, such as a pile that grew
 * @param age            in ticks it was active, or -1 if that isn't known
 * @param playerDistance to the nearest player in blocks, infinite if there is none
 * @param seen           reasons to keep it that were found on the entity itself
 */
record Facts(Category category, String type, String item, String mark, double x, double y, double z, int age,
             double playerDistance, Set<Protection> seen) {
    static final int UNKNOWN_AGE = -1;
}
