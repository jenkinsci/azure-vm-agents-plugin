package com.microsoft.azure.vmagent;

import com.microsoft.azure.vmagent.util.Constants;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.kohsuke.stapler.DataBoundConstructor;

public class ProvisionStrategy {
    private static final long INIT_INTERVAL = 10 * 1000; // 10 seconds

    private static final long MAX_INTERVAL = 10 * 60 * 1000; // 10 minutes

    /** How long a template is skipped after Azure said it has no capacity for it, see {@link #noCapacity()}. */
    static final long NO_CAPACITY_BACKOFF = TimeUnit.MINUTES.toMillis(10);

    private long interval;

    private long noCapacityUntil;

    private LongSupplier clock = System::currentTimeMillis;

    private long lastFailureTime;

    private String configurationStatus;

    @DataBoundConstructor // needed by jcasc
    public ProvisionStrategy() {
        this.interval = INIT_INTERVAL;
        this.configurationStatus = Constants.UNVERIFIED;
        this.lastFailureTime = 0;
    }

    public boolean isVerifiedPass() {
        return configurationStatus.equals(Constants.VERIFIED_PASS);
    }

    public boolean isVerifiedFailed() {
        return configurationStatus.equals(Constants.VERIFIED_FAILED);
    }

    // Whatever verify failed or deploy failed, extend retry interval
    public synchronized void failure() {
        configurationStatus = Constants.VERIFIED_FAILED;
        interval = Math.min(interval * 2, MAX_INTERVAL);
        lastFailureTime = clock.getAsLong();
    }

    /**
     * Azure has no capacity for the template, so it is skipped for a fixed while and the next template with the
     * label is used, without counting as a failure of the template.
     *
     * @return until when the template is skipped, in milliseconds since the epoch
     */
    public synchronized long noCapacity() {
        noCapacityUntil = clock.getAsLong() + NO_CAPACITY_BACKOFF;
        return noCapacityUntil;
    }

    /** @return whether the template is skipped because Azure had no capacity for it, see {@link #noCapacity()} */
    public synchronized boolean isNoCapacity() {
        return clock.getAsLong() < noCapacityUntil;
    }

    // If deploy succeed, clean retry interval
    public synchronized void success() {
        configurationStatus = Constants.VERIFIED_PASS;
        interval = INIT_INTERVAL;
        lastFailureTime = 0;
        noCapacityUntil = 0;
    }

    // If only verify succeed, don't reset retry interval
    // So, if verify passed but deploy failed, we can also accumulate retry interval.
    public synchronized void verifiedPass() {
        configurationStatus = Constants.VERIFIED_PASS;
    }

    // If enabled, it means the template can go to the provision logic
    // If lastFailureTime == 0, it always return true.
    public synchronized boolean isEnabled() {
        return lastFailureTime + interval <= clock.getAsLong() && !isNoCapacity();
    }

    /** For tests, to move time on. */
    synchronized void setClock(LongSupplier clock) {
        this.clock = clock;
    }

}
