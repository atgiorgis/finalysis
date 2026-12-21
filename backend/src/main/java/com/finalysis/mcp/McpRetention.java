package com.finalysis.mcp;

import com.finalysis.vault.VaultLocking;
import com.finalysis.vault.VaultUnlocked;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The call log's retention (docs/plans/phase-10.md §23.3, decision 5): the same as chat history's,
 * {@code finalysis.chat.retention-days} (default 90), read as a property so this package depends on no feature. A call
 * older than that is deleted each time the database opens and every night while it is open. One count-only log line.
 */
@Component
public class McpRetention {

    private static final Logger log = LoggerFactory.getLogger(McpRetention.class);

    private final McpCallLog calls;
    private final int retentionDays;
    private final Clock clock;
    private volatile boolean open;

    public McpRetention(McpCallLog calls, @Value("${finalysis.chat.retention-days:90}") int retentionDays,
                        Clock clock) {
        this.calls = calls;
        this.retentionDays = retentionDays;
        this.clock = clock;
    }

    @EventListener(VaultUnlocked.class)
    public void atStartup() {
        open = true;
        purge();
    }

    @EventListener(VaultLocking.class)
    public void onLocking() {
        open = false;
    }

    /** Skipped while the vault is locked: the next unlock purges. */
    @Scheduled(cron = "0 35 3 * * *")
    public void nightly() {
        if (open) {
            purge();
        }
    }

    /** Deletes the calls older than the retention; returns how many went. */
    public int purge() {
        int purged = calls.purgeBefore(OffsetDateTime.now(clock).minusDays(retentionDays)
                .truncatedTo(ChronoUnit.MICROS));
        log.info("mcp retention days={} calls={}", retentionDays, purged);
        return purged;
    }
}
