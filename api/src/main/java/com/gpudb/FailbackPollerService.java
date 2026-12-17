package com.gpudb;

import java.lang.ref.WeakReference;
import java.net.URL;
import java.util.HashMap;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.ObjectMapper;

import com.gpudb.GPUdbBase.FailbackOptions;

/**
 * Polls the primary cluster after a fail-over and moves the connection back
 * once the primary is running, not draining, and answering queries.
 *
 * <p>One poll is made per polling interval, whatever the previous poll's
 * outcome: an error ends the poll, never the wait.  The poller stops when the
 * fail-back has happened, when the client is closed, or when the client has
 * been dropped without being closed.
 *
 * <p>The poller never keeps the client alive.  It holds the client through
 * {@link #db()}, a weak reference, and strongly only for the duration of one
 * poll; a poll that finds the client gone stops the poller.  A strong
 * reference from the polling thread would make the client reachable for as
 * long as the poller ran, and the poller would run until the client went
 * away.
 */
class FailbackPollerService {

    private static final String HA_STATUS_KEY = "ha_status";
    private static final String HA_STATUS_DRAINED_KEY = "drained";
    private static final String HA_STATUS_DRAINED_VALUE_DRAINING = "draining";

    static final int DEFAULT_TERMINATION_TIMEOUT = 5;  // Value in secs

    private final WeakReference<GPUdbBase> dbRef;
    private final URL primaryURL;
    private final long pollingIntervalMs;
    private volatile boolean isRunning = false;
    private volatile Thread pollerThread;
    private final Object lock = new Object(); // To synchronize start/stop/restart operations

    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();

    public FailbackPollerService(GPUdbBase gpUdbBase, FailbackOptions options) {
        this(gpUdbBase, options.getPollingInterval(), TimeUnit.SECONDS);
    }

    public FailbackPollerService(GPUdbBase gpudb, long pollingInterval, TimeUnit timeUnit) {
        this.dbRef = new WeakReference<>(gpudb);
        this.primaryURL = gpudb.getPrimaryUrl();
        this.pollingIntervalMs = timeUnit.toMillis(pollingInterval);
    }

    /**
     * The client this poller serves, or {@code null} once the application has
     * dropped it.  The caller holds the result for one poll at most.
     */
    GPUdbBase db() {
        return this.dbRef.get();
    }

    // Start the poller thread
    public void start() {
        synchronized (this.lock) {
            if (this.isRunning) {
                GPUdbLogger.warn("Poller is already running.");
                return;
            }

            GPUdbLogger.debug_with_info("Starting the poller...");
            this.isRunning = true;

            // Create a daemon thread for polling.  The lambda captures this
            // poller, never the client.
            this.pollerThread = new Thread(this::run);

            // Set as daemon thread so it doesn't prevent JVM shutdown
            this.pollerThread.setDaemon(true);
            this.pollerThread.setName("FailbackPoller-Thread");
            this.pollerThread.start();
        }
    }

    private void run() {
        while (this.isRunning) {
            boolean failedBack = false;
            // Held strongly for this poll only, and let go before the wait:
            // the slot is cleared explicitly, since a reference left in it
            // would keep the client reachable for as long as the thread lived
            GPUdbBase db = null;
            try {
                db = db();
                if (db == null) {
                    GPUdbLogger.debug_with_info("The client was dropped; stopping the poller");
                    break;
                }
                GPUdbLogger.debug_with_info("Polling...");
                if (poll(db)) {
                    db.failBackToPrimaryCluster();
                    failedBack = true;
                }
            } catch (Exception e) {
                handleException(e);
            } finally {
                db = null;
            }

            if (failedBack) {
                GPUdbLogger.debug_with_info("Poll successful. Stopping the poller...");
                break;
            }

            // One poll per interval, whatever the poll's outcome
            try {
                Thread.sleep(this.pollingIntervalMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        // Stopped from the inside:  mark it so, without waiting on this thread
        synchronized (this.lock) {
            if (this.pollerThread == Thread.currentThread()) {
                this.isRunning = false;
                this.pollerThread = null;
            }
        }
    }

    // Method to do the actual polling
    private boolean poll(GPUdbBase gpudb) {
        boolean kineticaRunning = gpudb.isKineticaRunning(this.primaryURL); // Tests the availability of the primary URL
        GPUdb db = null;

        // If preliminary running test checks out, acquire a database connection
        if (kineticaRunning) {
            // The poller's connection carries what the client's does:  its
            // credentials and OAuth token, its TLS settings, and its custom
            // HTTP headers -- a deployment that needs a header on every
            // request would otherwise never fail back
            GPUdb.Options mainOptions = gpudb.getOptions();
            GPUdb.Options options = new GPUdb.Options();
            options.setDisableAutoDiscovery(true);
            options.setDisableFailover(true);
            options.setUsername(gpudb.getUsername());
            options.setPassword(gpudb.getPassword());
            options.setOauthToken(mainOptions.getOauthToken());
            options.setBypassSslCertCheck(gpudb.getBypassSslCertCheck());
            options.setTrustStoreFilePath(mainOptions.getTrustStoreFilePath());
            options.setTrustStorePassword(mainOptions.getTrustStorePassword());
            options.setHttpHeaders(mainOptions.getHttpHeaders());

            try {
                db = new GPUdb(this.primaryURL, options);
            } catch (Exception e) {
                GPUdbLogger.debug_with_info(String.format("Could not connect to Kinetica: %s", e.getMessage()));
                kineticaRunning = false;
            }
        } else {
            GPUdbLogger.debug_with_info(String.format("Kinetica is not running at URL: [%s]", this.primaryURL.toString()));
        }

        // The checks of the primary after the first are re-sent like any
        // request, as the client's own reads:  the client stays with its
        // primary for as long as it can, so the poller gives the primary the
        // same chance to come back
        final GPUdb primary = db;

        // If database connection is successful, check draining status
        if (kineticaRunning && db != null) {
            String statusJsonString = null;
            try {
                statusJsonString = GPUdbBase.ownRead( () -> primary.showSystemStatus(new HashMap<>()) ).getStatusMap().get(HA_STATUS_KEY);

                if (HA_STATUS_DRAINED_VALUE_DRAINING.equals(JSON_MAPPER.readTree( statusJsonString ).get(HA_STATUS_DRAINED_KEY).textValue())) {
                    GPUdbLogger.debug_with_info(String.format("Kinetica running on primary cluster at [%s], but HA queues are still draining", this.primaryURL.toString()));
                    kineticaRunning = false;
                }
            } catch ( Exception e ) {
                GPUdbLogger.warn(String.format("Could not parse system status block [%s] for URL: [%s]", statusJsonString, this.primaryURL.toString()));
                kineticaRunning = false;
            }
        }

        // If draining status check is successful, issue query
        if (kineticaRunning && db != null) {
            try {
                kineticaRunning = GPUdbBase.ownRead( () -> answersQuery( primary ) );
            } catch ( GPUdbException e ) {
                GPUdbLogger.warn(String.format("Kinetica running on primary cluster at [%s], but query check failed: [%s]", this.primaryURL.toString(), e.getMessage()));
                kineticaRunning = false;
            }
        }

        if (kineticaRunning)
            GPUdbLogger.info(String.format("Failback to primary cluster at [%s] succeeded", this.primaryURL));

        return kineticaRunning;
    }

    /**
     * Whether the primary cluster answers a query with the result expected.
     *
     * @param primary  a connection to the primary cluster alone
     * @return  whether it answered as expected; a failure to answer is
     *          logged, and returns {@code false}
     */
    private boolean answersQuery( GPUdb primary ) {
        long timeCheck = System.currentTimeMillis();
        try (GPUdbSqlIterator<Record> si = primary.query("SELECT " + timeCheck)) {
            if (si.size() != 1) {
                GPUdbLogger.debug_with_info(String.format("Kinetica running on primary cluster at [%s], but query check failed to return expected result count--expected 1, got %d", this.primaryURL.toString(), si.size()));
                return false;
            } else if (si.iterator().next().getLong(0) != timeCheck) {
                GPUdbLogger.debug_with_info(String.format("Kinetica running on primary cluster at [%s], but query check failed to return expected result--expected %d, got %d", this.primaryURL.toString(), timeCheck, si.iterator().next().getLong(0)));
                return false;
            }
            return true;
        } catch ( Exception e ) {
            GPUdbLogger.warn(String.format("Kinetica running on primary cluster at [%s], but query check failed: [%s]", this.primaryURL.toString(), e.getMessage()));
            return false;
        }
    }

    // Handle specific exceptions that require warnings
    private static void handleException(Exception e) {
        GPUdbLogger.debug_with_info(String.format("Warning: Exception during polling: %s", e.getMessage()));
    }

    // Stop the poller thread
    public void stop() {
        synchronized (this.lock) {
            if (!this.isRunning) {
                GPUdbLogger.debug_with_info("Poller is already stopped.");
                return;
            }

            GPUdbLogger.debug_with_info("Stopping the poller...");
            this.isRunning = false;

            // Interrupt the thread to wake it up if it's sleeping
            Thread thread = this.pollerThread;
            if (thread != null) {
                thread.interrupt();

                // Give the thread some time to terminate naturally -- unless
                // this is that thread stopping itself, which cannot wait on
                // its own end
                if (thread != Thread.currentThread()) {
                    try {
                        thread.join(TimeUnit.SECONDS.toMillis(DEFAULT_TERMINATION_TIMEOUT));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                this.pollerThread = null;
            }
        }
    }

    public boolean isRunning() {
        boolean running;
        synchronized (this.lock) {
            running = this.isRunning;
        }
        return running;
    }

    // Restart the poller thread after it has been stopped
    public void restart() {
        GPUdbLogger.debug_with_info("Restarting the poller...");
        stop(); // Stop the existing poller if it's running
        start(); // Start the poller again
    }
}
