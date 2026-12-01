package at.tgm.floodmonitor.repository;

import at.tgm.floodmonitor.model.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;

@Repository
public class MonitorRepository {
    private final Map<String, Station> stations = new TreeMap<>();
    private final Map<String, NavigableMap<java.time.Instant, Measurement>> measurements = new HashMap<>();
    private final List<Consumer<Measurement>> measurementListeners = new CopyOnWriteArrayList<>();
    private final int maxHistory;

    public MonitorRepository(@Value("${measurements.max-history:10000}") int maxHistory) {
        if (maxHistory < 1) throw new IllegalArgumentException("max-history must be positive");
        this.maxHistory = maxHistory;
    }

    public synchronized List<Station> stations() { return List.copyOf(stations.values()); }

    public synchronized Optional<Station> station(String id) { return Optional.ofNullable(stations.get(id)); }

    public synchronized void save(Station station) { stations.put(station.id(), station); }

    public synchronized void delete(String id) { stations.remove(id); measurements.remove(id); }

    public void add(Measurement measurement) {
        boolean stored;
        synchronized (this) {
            if (!stations.containsKey(measurement.stationId())) {
                stored = false;
            } else {
                var history = measurements.computeIfAbsent(measurement.stationId(), key -> new TreeMap<>());
                history.put(measurement.timestamp(), measurement);
                while (history.size() > maxHistory) history.pollFirstEntry();
                stored = true;
            }
        }
        if (stored) {
            for (Consumer<Measurement> listener : measurementListeners) {
                listener.accept(measurement);
            }
        }
    }

    public void addMeasurementListener(Consumer<Measurement> listener) {
        Objects.requireNonNull(listener, "listener must not be null");
        measurementListeners.add(listener);
    }

    public void removeMeasurementListener(Consumer<Measurement> listener) {
        measurementListeners.remove(listener);
    }

    public synchronized List<Measurement> history(String id) {
        var history = measurements.get(id);
        return history == null ? List.of() : List.copyOf(history.descendingMap().values());
    }

    public synchronized Optional<Measurement> latest(String id) {
        var history = measurements.get(id);
        return history == null || history.isEmpty() ? Optional.empty() : Optional.of(history.lastEntry().getValue());
    }
}
