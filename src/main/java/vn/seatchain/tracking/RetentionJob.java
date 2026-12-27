package vn.seatchain.tracking;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class RetentionJob {
    private final TrackingStore store;
    private final int days;

    public RetentionJob(TrackingStore store, @Value("${tracking.retention-days}") int days) {
        this.store = store;
        this.days = Math.max(1, Math.min(90, days));
    }

    @Scheduled(fixedDelayString = "${tracking.cleanup-ms:3600000}", initialDelayString = "${tracking.cleanup-initial-ms:10000}")
    public void prune() {
        store.prune(days);
    }
}
