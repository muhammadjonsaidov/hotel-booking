package hotelbooking.api;

import hotelbooking.api.BookingSaga.SagaLog;
import hotelbooking.api.BookingSaga.SagaRun;
import hotelbooking.api.BookingSaga.State;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// P12c: saga_runs in a map, for the demo, the race and the tests. move checks and writes under one lock -
// this map's version of "UPDATE ... WHERE state = ?".
public class InMemorySagaLog implements SagaLog {
    private final Map<String, SagaRun> runs = new ConcurrentHashMap<>();

    @Override
    public synchronized void start(SagaRun run) {
        if (runs.putIfAbsent(run.reservationId(), run) != null) {
            throw new IllegalStateException("There is already a run for " + run.reservationId() + ".");
        }
    }

    @Override
    public synchronized boolean move(SagaRun run, State fromState) {
        SagaRun current = runs.get(run.reservationId());
        if (current == null || current.state() != fromState) return false;
        runs.put(run.reservationId(), run);
        return true;
    }

    @Override
    public SagaRun find(String reservationId) {
        return runs.get(reservationId);
    }

    @Override
    public List<SagaRun> unfinished() {
        return runs.values().stream().filter(run -> run.state().unfinished())
            .sorted(Comparator.comparing(SagaRun::reservationId)).toList();
    }
}
