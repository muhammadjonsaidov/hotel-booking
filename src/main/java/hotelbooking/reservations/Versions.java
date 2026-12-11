package hotelbooking.reservations;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * P12c Step 5: version vectors - one change counter per machine (the app is A, an offline
 * front-desk tablet B). Comparing counters tells a stale edit from a genuine clash.
 */
public final class Versions {
    /** This app's machine name. Instances sharing one database share one copy of each booking, hence one counter. */
    public static final String MACHINE = "A";

    public enum Comparison {
        SAME,   /* the edit saw exactly what is stored */
        OLDER,  /* the edit missed a change that is stored: refuse it */
        NEWER,  /* the edit saw everything stored, and more */
        CLASH   /* each side has a change the other never saw: keep both */
    }

    private Versions() {
    }

    /** Counter by counter; a machine missing from one side counts as 0 there. */
    public static Comparison compare(Map<String, Integer> basedOn, Map<String, Integer> stored) {
        record Counters(int mine, int theirs) {}
        List<Counters> pairs = machines(basedOn, stored).stream()
            .map(machine -> new Counters(basedOn.getOrDefault(machine, 0), stored.getOrDefault(machine, 0)))
            .toList();
        if (pairs.stream().allMatch(pair -> pair.mine() == pair.theirs())) return Comparison.SAME;
        if (pairs.stream().allMatch(pair -> pair.mine() <= pair.theirs())) return Comparison.OLDER;
        if (pairs.stream().allMatch(pair -> pair.mine() >= pair.theirs())) return Comparison.NEWER;
        return Comparison.CLASH;
    }

    /** Version after this machine accepts an edit: per-machine maximum of both sides, then its own counter + 1. */
    public static Map<String, Integer> advance(Map<String, Integer> basedOn, Map<String, Integer> stored) {
        Map<String, Integer> merged = new TreeMap<>();
        for (String machine : machines(basedOn, stored)) {
            merged.put(machine, Math.max(basedOn.getOrDefault(machine, 0), stored.getOrDefault(machine, 0)));
        }
        merged.merge(MACHINE, 1, Integer::sum);
        return merged;
    }

    /** Every machine either version has a counter for. */
    private static Set<String> machines(Map<String, Integer> basedOn, Map<String, Integer> stored) {
        Set<String> machines = new TreeSet<>(basedOn.keySet());
        machines.addAll(stored.keySet());
        return machines;
    }
}
