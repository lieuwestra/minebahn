package dev.villageroads.plan;

import dev.villageroads.plan.VillageGraph.Link;
import dev.villageroads.plan.VillageGraph.Node;

import java.util.List;

/** The land owned by one link: every point closer to its line than to any rival's line (decision D15). */
final class Land {
    private final Link link;
    private final List<Link> rivals;

    Land(Link link, List<Link> rivals) {
        this.link = link;
        this.rivals = rivals;
    }

    boolean owns(double x, double z) {
        double own = VillageGraph.distanceSquared(link, x, z);
        for (Link rival : rivals) {
            double other = VillageGraph.distanceSquared(rival, x, z);
            if (other < own || (other == own && !winsTie(rival, x, z))) {
                return false;
            }
        }
        return true;
    }

    /** Behind a shared village both lines are equally far away; the link that points more towards the spot owns it. */
    private boolean winsTie(Link rival, double x, double z) {
        Node shared = rival.touches(link.a()) ? link.a() : rival.touches(link.b()) ? link.b() : null;
        if (shared == null) {
            return VillageGraph.BY_LENGTH.compare(link, rival) < 0;
        }
        double mine = facing(link, shared, x, z), theirs = facing(rival, shared, x, z);
        return mine > theirs || (mine == theirs && VillageGraph.BY_LENGTH.compare(link, rival) < 0);
    }

    private static double facing(Link l, Node from, double x, double z) {
        Node to = l.other(from);
        return ((double) (to.x() - from.x()) * (x - from.x()) + (double) (to.z() - from.z()) * (z - from.z())) / l.length();
    }
}
