package com.gpudb;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gpudb.protocol.*;
import com.gpudb.util.json.JsonUtils;
import com.gpudb.util.ssl.X509TrustManagerBypass;
import com.gpudb.util.url.UrlUtils;
import org.apache.avro.Schema;
import org.apache.avro.generic.IndexedRecord;
import org.apache.avro.io.BinaryDecoder;
import org.apache.avro.io.DecoderFactory;
import org.apache.commons.lang3.NotImplementedException;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.ssl.ClientTlsStrategyBuilder;
import org.apache.hc.client5.http.ssl.HostnameVerificationPolicy;
import org.apache.hc.client5.http.ssl.HttpsSupport;
import org.apache.hc.client5.http.ssl.NoopHostnameVerifier;
import org.apache.hc.client5.http.ssl.TlsSocketStrategy;
import org.apache.hc.client5.http.ssl.TrustAllStrategy;
import org.apache.hc.core5.http.*;
import org.apache.hc.core5.http.io.SocketConfig;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.apache.hc.core5.http.io.entity.HttpEntityWrapper;
import org.apache.hc.core5.http.message.StatusLine;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.pool.PoolConcurrencyPolicy;
import org.apache.hc.core5.pool.PoolReusePolicy;
import org.apache.hc.core5.ssl.SSLContextBuilder;
import org.apache.hc.core5.ssl.SSLContexts;
import org.apache.hc.core5.ssl.TrustStrategy;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.xerial.snappy.Snappy;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;
import java.util.stream.Stream;



/**
 * Base class for the GPUdb API that provides general functionality not specific
 * to any particular GPUdb request. This class is never instantiated directly;
 * its functionality is accessed via instances of the {@link GPUdb} class.
  *
 * Usage patterns:
 * 1. Unsecured setup
 * <pre>
 *         String url = "http://your_server_ip_or_FQDN:9191";
 *
 *         GPUdb.Options options = new GPUdb.Options();
 *         options.setUsername("user");
 *         options.setPassword("password");
 *
 *         GPUdb gpudb = new GPUdb( url, options );
 *
 * </pre>
 *
 * 2. Secured setup
 *
 * If {@code options.setBypassSslCertCheck( true )} is set, then all forms
 * of certificate checking whether self-signed or one issued by a known CA will be
 * bypassed and an unsecured connection will be set up.
 *
 * A) This setup will enforce checking the truststore and the
 *    connection will fail if a mismatch is found
 * <pre>
 *         String url = "https://your_server_ip_or_FQDN:8082/gpudb-0";
 *
 *         GPUdb.Options options = new GPUdb.Options();
 *         options.setUsername("user");
 *         options.setPassword("password");
 *         options.setTrustStoreFilePath("/path/to/truststore.jks");
 *         options.setTrustStorePassword("password_for_truststore");
 *
 *         GPUdb gpudb = new GPUdb( url, options );
 * </pre>
 *
 * B) This setup will not enforce checking the truststore and the
 *    connection will succeed since the truststore will not be verified.
 *
 *    if {@code options.setBypassSslCertCheck(true)} is there, then all other
 *    checks will be left out and the connection will succeed unless
 *    there are other errors like wrong credentials, non-responsive
 *    server etc.
 *
 *    If a truststore (only for self-signed certificates) has to be used,
 *    one can set {@code options.setTrustStoreFilePath("/path/to/truststore.jks")}
 *    and {@code options.setTrustStorePassword("password_for_truststore")}, but in
 *    this case {@code options.setBypassSslCertCheck( true )} cannot be used.
 * <pre>
 *         String url = "https://your_server_ip_or_FQDN:8082/gpudb-0";
 *
 *         GPUdb.Options options = new GPUdb.Options();
 *         options.setUsername("user");
 *         options.setPassword("password");
 *         options.setBypassSslCertCheck( true );
 *
 *         GPUdb gpudb = new GPUdb( url, options );
 * </pre>
 *
 * C) This setup will enforce checking any security related configurations
 * and will proceed to set up a secured connection only if the server has SSL set
 * up and a certificate from a well-known CA is available. In this case, the Java
 * runtime makes sure that the server certificate is validated without the user
 * having to specify anything.
 *
 * <pre>
 *         String url = "https://your_server_ip_or_FQDN:8082/gpudb-0";
 *
 *         GPUdb.Options options = new GPUdb.Options();
 *         options.setUsername("user");
 *         options.setPassword("password");
 *
 *         GPUdb gpudb = new GPUdb( url, options );
 * </pre>
 *
 * @see GPUdbBase.Options
 * @see GPUdbBase.Options#setBypassSslCertCheck(boolean)
*/

public abstract class GPUdbBase implements AutoCloseable {

    // The amount of time for checking if a given IP/hostname is good (5 seconds)
    private static final int DEFAULT_SERVER_CONNECTION_TIMEOUT = 5000;

    // A shorter connect timeout for the fast-connect HTTP client (2 seconds)
    private static final int FAST_CONNECTION_TIMEOUT = 2000;

    // The amount of time of inactivity after which the connection would be
    // validated: 100ms
    private static final int DEFAULT_CONNECTION_INACTIVITY_VALIDATION_TIMEOUT = 100;

    // The amount of time of inactivity after which the idle connections would be
    // evicted: 100s
    private static final int DEFAULT_EVICT_IDLE_CONNECTIONS_AFTER = 100;

    // The default port for host manager URLs
    private static final int DEFAULT_HOST_MANAGER_PORT = 9300;

    // The timeout interval (in milliseconds) used when trying to establish a
    // connection to the database at GPUdb initialization time.  The default
    // is 0 (no retry).
    private static final long DEFAULT_INITIAL_CONNECTION_ATTEMPT_TIMEOUT_MS = 0;

    // The maximum number of connections across all or an individual host
    // used in setting up the {@link PoolingHttpClientConnectionManager} instance
    // in the {@link #init} method.
    private static final int DEFAULT_MAX_TOTAL_CONNECTIONS    = 40;
    private static final int DEFAULT_MAX_CONNECTIONS_PER_HOST = 10;

    // The default number of times a request is re-sent to the same server; a
    // bulk-insert batch has its inserter's own budget instead
    private static final int HTTP_REQUEST_MAX_RETRY_ATTEMPTS = 3;

    // This is used to control the timeout value for obtaining
    // a connection from the HTTP connection pool. Right now it is
    // set to 3 minutes which is the default as per the Apache
    // HttpClient RequestConfig.Builder javadocs.
    private static final int DEFAULT_CONNECTION_REQUEST_TIMEOUT = 5; // Minutes

    // JSON parser
    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();

    // Some string constants to be used internally
    private static final String DATABASE_SERVER_VERSION_KEY = "version.gpudb_core_version";

    private static final long DEFAULT_FAILBACK_POLLING_INTERVAL = 5;

    // Safeguard against Snappy not being able to compress data of sufficient size
    private static final int MAX_SNAPPY_COMPRESSION_SIZE = 1840700241;

    private static final String HA_STATUS_KEY = "ha_status";
    private static final String HA_STATUS_DRAINED_KEY = "drained";
    private static final String HA_STATUS_DRAINED_VALUE_DRAINING = "draining";

    /**
     * A set of configurable options for the GPUdb API. May be passed into the
     * {@link GPUdb#GPUdb(String, GPUdbBase.Options) GPUdb constructor} to
     * override the default options.
     */
    public static final class Options {
        private String  primaryUrl = "";
        private String  username;
        private String  password;
        private String  oauthToken;
        private Pattern hostnameRegex        = null;
        private boolean useSnappy            = true;
        private boolean bypassSslCertCheck   = false;

        private String trustStoreFilePath;

        private String trustStorePassword;

        private boolean disableFailover      = false;
        private boolean disableAutoDiscovery = false;
        private HAFailoverOrder haFailoverOrder = HAFailoverOrder.SEQUENTIAL;
        private ExecutorService executor;
        private Map<String, String> httpHeaders = new HashMap<>();
        private String clientName;
        private String clientVersion;
        private String sessionId;
        private int   timeout;
        private boolean tcpKeepAlive = true;
        // 0 = the client's default (5 seconds, 5 seconds, 3 probes) while all
        // three are 0, or the OS default once any of them is set
        private int   tcpKeepIdle = 0;
        private int   tcpKeepInterval = 0;
        private int   tcpKeepCount = 0;
        private int   connectionInactivityValidationTimeout = DEFAULT_CONNECTION_INACTIVITY_VALIDATION_TIMEOUT;
        private int   serverConnectionTimeout = DEFAULT_SERVER_CONNECTION_TIMEOUT;
        private int   threadCount = 1;
        private int   hmPort      = DEFAULT_HOST_MANAGER_PORT;
        private long  initialConnectionAttemptTimeout = DEFAULT_INITIAL_CONNECTION_ATTEMPT_TIMEOUT_MS;
        private int   maxTotalConnections   = DEFAULT_MAX_TOTAL_CONNECTIONS;
        private int   maxConnectionsPerHost = DEFAULT_MAX_CONNECTIONS_PER_HOST;
        private int   maxRetries            = HTTP_REQUEST_MAX_RETRY_ATTEMPTS;
        private FailbackOptions failbackOptions = FailbackOptions.defaultOptions();

        /**
         * No-argument constructor needed for the copy constructor.
         */
        public Options() {}

        /**
         * Copy constructor.
         * Note: Member executor will get a shallow copy.
         */
        public Options( Options other ) {
            super();

            this.primaryUrl           = other.primaryUrl;
            this.username             = other.username;
            this.password             = other.password;
            this.oauthToken           = other.oauthToken;
            this.hostnameRegex        = other.hostnameRegex;
            this.useSnappy            = other.useSnappy;
            this.bypassSslCertCheck   = other.bypassSslCertCheck;
            this.disableFailover      = other.disableFailover;
            this.disableAutoDiscovery = other.disableAutoDiscovery;
            this.haFailoverOrder      = other.haFailoverOrder;
            this.httpHeaders          = new HashMap<>( other.httpHeaders );
            this.clientName           = other.clientName;
            this.clientVersion        = other.clientVersion;
            this.sessionId            = other.sessionId;
            this.timeout              = other.timeout;
            this.tcpKeepAlive                = other.tcpKeepAlive;
            this.tcpKeepIdle                 = other.tcpKeepIdle;
            this.tcpKeepInterval             = other.tcpKeepInterval;
            this.tcpKeepCount                = other.tcpKeepCount;
            this.serverConnectionTimeout     = other.serverConnectionTimeout;
            this.threadCount                 = other.threadCount;
            this.hmPort                      = other.hmPort;
            this.maxTotalConnections         = other.maxTotalConnections;
            this.maxConnectionsPerHost       = other.maxConnectionsPerHost;
            this.maxRetries                  = other.maxRetries;
            this.initialConnectionAttemptTimeout = other.initialConnectionAttemptTimeout;
            this.connectionInactivityValidationTimeout = other.connectionInactivityValidationTimeout;
            this.trustStoreFilePath = other.trustStoreFilePath;
            this.trustStorePassword = other.trustStorePassword;
            this.failbackOptions = other.failbackOptions;

            // Shallow copy; not cloneable and no copy constructor available
            this.executor             = other.executor;
        }


        /**
         * Returns the set of options as a JSON-style string
         * 
         * @return options as a String
         */
        public String toString() {

            return
                    String.join(
                            String.join(
                                    ", ",
                                    List.of(
                                            toStringKeyValue("username",                              this.username,                              false),
                                            toStringKeyValue("password",                              this.password,                              true),
                                            toStringKeyValue("oauthToken",                            this.oauthToken,                            true),
                                            toStringKeyValue("trustStoreFilePath",                    this.trustStoreFilePath,                    false),
                                            toStringKeyValue("trustStorePassword",                    this.trustStorePassword,                    true),
                                            toStringKeyValue("bypassSslCertCheck",                    this.bypassSslCertCheck,                    false),
                                            toStringKeyValue("primaryUrl",                            this.primaryUrl,                            false),
                                            toStringKeyValue("hostnameRegex",                         this.hostnameRegex,                         false),
                                            toStringKeyValue("disableFailover",                       this.disableFailover,                       false),
                                            toStringKeyValue("disableAutoDiscovery",                  this.disableAutoDiscovery,                  false),
                                            toStringKeyValue("haFailoverOrder",                       this.haFailoverOrder,                       false),
                                            toStringKeyValue("httpHeaders",                           this.httpHeaders,                           false),
                                            toStringKeyValue("clientName",                            this.clientName,                            false),
                                            toStringKeyValue("clientVersion",                         this.clientVersion,                         false),
                                            toStringKeyValue("sessionId",                             this.sessionId,                             false),
                                            toStringKeyValue("hmPort",                                this.hmPort,                                false),
                                            toStringKeyValue("timeout",                               this.timeout,                               false),
                                            toStringKeyValue("tcpKeepAlive",                          this.tcpKeepAlive,                          false),
                                            toStringKeyValue("tcpKeepIdle",                           this.tcpKeepIdle,                           false),
                                            toStringKeyValue("tcpKeepInterval",                       this.tcpKeepInterval,                       false),
                                            toStringKeyValue("tcpKeepCount",                          this.tcpKeepCount,                          false),
                                            toStringKeyValue("serverConnectionTimeout",               this.serverConnectionTimeout,               false),
                                            toStringKeyValue("initialConnectionAttemptTimeout",       this.initialConnectionAttemptTimeout,       false),
                                            toStringKeyValue("connectionInactivityValidationTimeout", this.connectionInactivityValidationTimeout, false),
                                            toStringKeyValue("threadCount",                           this.threadCount,                           false),
                                            toStringKeyValue("maxTotalConnections",                   this.maxTotalConnections,                   false),
                                            toStringKeyValue("maxConnectionsPerHost",                 this.maxConnectionsPerHost,                 false),
                                            toStringKeyValue("maxRetries",                            this.maxRetries,                            false),
                                            toStringKeyValue("useSnappy",                             this.useSnappy,                             false),
                                            toStringKeyValue("failbackOptions",                       this.failbackOptions,                       false)
                                    )
                            ),
                            "{",
                            "}"
                    );
        }


        /**
         * Returns an option's key/value pair in a format appropriate for use in
         * {@link #toString()}
         * 
         * @param key  name of the option being converted to string
         * @param value  value of the option being converted to string
         * @param doMask  whether or not to mask the given string value
         * 
         * @return key/value pair as a String
         */
        private static String toStringKeyValue(String key, Object value, boolean doMask) {

            String stringValue = null;

            if (value instanceof String) {
                stringValue = (String)value;
                stringValue = stringValue.isEmpty() ? "\"\"" : doMask ? "<********>" : "\"" + stringValue + "\"";
            }
            else if (value instanceof Pattern) {
                stringValue = "\"" + value.toString() + "\"";
            }
            else if (value != null) {
                stringValue = value.toString();
            }
            
            return String.join(": ", key, stringValue);
        }


        /**
         * Gets the URL of the primary cluster of the HA environment.
         *
         * @return  the primary URL
         *
         * @see #setPrimaryUrl(String)
         */
        public String getPrimaryUrl() {
            return this.primaryUrl;
        }


        /**
         * Gets the username to be used for authentication to GPUdb.
         *
         * @return  the username
         *
         * @see #setUsername(String)
         */
        public String getUsername() {
            return this.username;
        }


        /**
         * Gets the password to be used for authentication to GPUdb.
         *
         * @return  the password
         *
         * @see #setPassword(String)
         */
        public String getPassword() {
            return this.password;
        }


        /**
         * Gets the OAuth access token to be used for authentication to GPUdb.
         *
         * @return  the OAuth access token
         *
         * @see #setOauthToken(String)
         */
        public String getOauthToken() {
            return this.oauthToken;
        }


        /**
         * Gets the regex pattern to be used to filter URLs of the servers.  If
         * null, then the first URL encountered per rank will be used.
         *
         * @return  the IP or hostname regex to match URLs against
         *
         * @see #setHostnameRegex(Pattern)
         */
        public Pattern getHostnameRegex() {
            return this.hostnameRegex;
        }


        /**
         * Gets the value of the flag indicating whether to use Snappy
         * compression for certain GPUdb requests that potentially submit large
         * amounts of data.
         *
         * @return  the value of the Snappy compression flag
         *
         * @see #setUseSnappy(boolean)
         */
        public boolean getUseSnappy() {
            return this.useSnappy;
        }


        /**
         * Gets the value of the flag indicating whether to verify the SSL
         * certificate for HTTPS connections.
         *
         * @return  the value of the SSL certificate verification bypass flag
         *
         * @see #setBypassSslCertCheck(boolean)
         */
        public boolean getBypassSslCertCheck() {
            return this.bypassSslCertCheck;
        }


        /**
         * Gets the value of the SSL trustStore file path
         * @return - a String - SSL trustStore file path
         */
        public String getTrustStoreFilePath() {
            return this.trustStoreFilePath;
        }


        /**
         * Gets the SSL trustStore file password
         * @return - a String - trustStore file password
         */
        public String getTrustStorePassword() {
            return this.trustStorePassword;
        }


        /**
         * Gets the value of the flag indicating whether to disable failover
         * upon failures.
         *
         * @return  the value of the failover disabling flag
         *
         * @see #setDisableFailover(boolean)
         */
        public boolean getDisableFailover() {
            return this.disableFailover;
        }


        /**
         * Gets the value of the flag indicating whether to disable automatic
         * discovery of backup clusters or worker rank URLs.  If set to true,
         * then the GPUdb object will not connect to the database at initialization
         * time, and will only work with the URLs given.  Default is false.
         *
         * @return  the value of the automatic discovery disabling flag
         *
         * @see #setDisableAutoDiscovery(boolean)
         */
        public boolean getDisableAutoDiscovery() {
            return this.disableAutoDiscovery;
        }


        /**
         * Gets the current high availability failover order.  Default
         * is RANDOM.
         *
         * @return the inter-cluster failover order
         *
         * @see #setHAFailoverOrder(GPUdbBase.HAFailoverOrder)
         */
        public HAFailoverOrder getHAFailoverOrder() {
            return this.haFailoverOrder;
        }


        /**
         * Gets the number of threads that will be used during data encoding and
         * decoding operations.
         *
         * @return  the number of threads
         *
         * @see #setThreadCount(int)
         * @see #setExecutor(ExecutorService)
         */
        public int getThreadCount() {
            return this.threadCount;
        }


        /**
         * Gets the {@link ExecutorService executor service} used for managing
         * threads during data encoding and decoding operations. If
         * {@code null}, threads will be created on demand; not used if
         * {@link #setThreadCount(int) thread count} equals 1.
         *
         * @return  the executor service
         *
         * @see #setExecutor(ExecutorService)
         * @see #setThreadCount(int)
         */
        public ExecutorService getExecutor() {
            return this.executor;
        }


        /**
         * Gets the map of additional HTTP headers to send to GPUdb with each
         * request. If empty, no additional headers will be sent.
         *
         * @return  the map
         *
         * @see #addHttpHeader(String, String)
         * @see #setHttpHeaders(Map)
         */
        public Map<String, String> getHttpHeaders() {
            return this.httpHeaders;
        }


        /**
         * Gets the host manager port number. Some endpoints are supported only
         * at the host manager, rather than the head node of the database.
         *
         * @return  the host manager port
         *
         * @see #setHostManagerPort(int)
         */
        public int getHostManagerPort() {
            return this.hmPort;
        }


        /**
         * Gets the period of inactivity (in milliseconds) after
         * which connection validity would be checked before reusing it.
         * This is for fine-tuning server connection parameters.  Using the
         * default of 100ms should suffice for most users.
         *
         * @return  the connection inactivity period (in milliseconds)
         *
         * @see #setConnectionInactivityValidationTimeout(int)
         */
        public int getConnectionInactivityValidationTimeout() {
            return this.connectionInactivityValidationTimeout;
        }


        /**
         * Gets the timeout value, in milliseconds, after which a lack of
         * response from the GPUdb server will result in requests being aborted.
         * A timeout of zero is interpreted as an infinite timeout. Note that
         * this applies independently to various stages of communication, so
         * overall a request may run for longer than this without being aborted.
         *
         * @return  the timeout value
         *
         * @see #setTimeout(int)
         * @see #getServerConnectionTimeout()
         */
        public int getTimeout() {
            return this.timeout;
        }


        /**
         * Gets the value of the flag indicating whether TCP keep-alive is
         * enabled on sockets. When enabled, the operating system will send
         * periodic keep-alive probes on idle connections, which can help prevent
         * firewalls and NAT devices from silently dropping the connection
         * during long-running queries.
         *
         * <p>The default is {@code true}. Disabling TCP keep-alive may cause
         * clients to hang indefinitely if an intermediary (firewall, NAT,
         * load balancer) silently drops an idle connection during a
         * long-running query.</p>
         *
         * <p><b>Note:</b> TCP keep-alive alone may not be sufficient.  By
         * default, the first probe is sent after 5 seconds idle; see
         * {@link #setTcpKeepIdle(int)}.  For robust protection, also set a
         * non-infinite timeout using {@link #setTimeout(int)}.</p>
         *
         * @return  {@code true} if TCP keep-alive is enabled, {@code false} otherwise
         *
         * @see #setTcpKeepAlive(boolean)
         * @see #setTimeout(int)
         */
        public boolean getTcpKeepAlive() {
            return this.tcpKeepAlive;
        }


        /**
         * Gets the TCP keep-alive idle time in seconds. This is the time a
         * connection must be idle before the first keep-alive probe is sent.
         *
         * <p>A value of 0 (the default) leaves the client's keep-alive settings
         * in place while none of {@code tcpKeepIdle}, {@code tcpKeepInterval}
         * and {@code tcpKeepCount} is set:  the first probe after 5 seconds
         * idle, then a probe every 5 seconds, with the connection closed after
         * 3 go unanswered.  Once any of the three is set, one left at 0 takes
         * the operating system's default instead, which for this setting is
         * typically 7200 seconds (2 hours) on Linux.</p>
         *
         * <p><b>Note:</b> This option requires Java 11+ and a platform that
         * supports {@code TCP_KEEPIDLE}, {@code TCP_KEEPINTERVAL} and
         * {@code TCP_KEEPCOUNT}.  Where any is unsupported, none is applied,
         * and the operating system's defaults are used throughout, in place of
         * the client's 5-second ones as well.</p>
         *
         * @return  the TCP keep-alive idle time in seconds, or 0 for the default
         *          described above
         *
         * @see #setTcpKeepIdle(int)
         * @see #getTcpKeepAlive()
         */
        public int getTcpKeepIdle() {
            return this.tcpKeepIdle;
        }


        /**
         * Gets the TCP keep-alive probe interval in seconds. This is the time
         * between successive keep-alive probes when no acknowledgment is received.
         *
         * <p>A value of 0 (the default) leaves the client's keep-alive settings
         * in place while none of {@code tcpKeepIdle}, {@code tcpKeepInterval}
         * and {@code tcpKeepCount} is set:  the first probe after 5 seconds
         * idle, then a probe every 5 seconds, with the connection closed after
         * 3 go unanswered.  Once any of the three is set, one left at 0 takes
         * the operating system's default instead, which for this setting is
         * typically 75 seconds on Linux.</p>
         *
         * <p><b>Note:</b> This option requires Java 11+ and a platform that
         * supports {@code TCP_KEEPIDLE}, {@code TCP_KEEPINTERVAL} and
         * {@code TCP_KEEPCOUNT}.  Where any is unsupported, none is applied,
         * and the operating system's defaults are used throughout, in place of
         * the client's 5-second ones as well.</p>
         *
         * @return  the TCP keep-alive interval in seconds, or 0 for the default
         *          described above
         *
         * @see #setTcpKeepInterval(int)
         * @see #getTcpKeepAlive()
         */
        public int getTcpKeepInterval() {
            return this.tcpKeepInterval;
        }


        /**
         * Gets the TCP keep-alive probe count. This is the number of unacknowledged
         * probes to send before considering the connection dead.
         *
         * <p>A value of 0 (the default) leaves the client's keep-alive settings
         * in place while none of {@code tcpKeepIdle}, {@code tcpKeepInterval}
         * and {@code tcpKeepCount} is set:  the first probe after 5 seconds
         * idle, then a probe every 5 seconds, with the connection closed after
         * 3 go unanswered.  Once any of the three is set, one left at 0 takes
         * the operating system's default instead, which for this setting is
         * typically 9 probes on Linux.</p>
         *
         * <p><b>Note:</b> This option requires Java 11+ and a platform that
         * supports {@code TCP_KEEPIDLE}, {@code TCP_KEEPINTERVAL} and
         * {@code TCP_KEEPCOUNT}.  Where any is unsupported, none is applied,
         * and the operating system's defaults are used throughout, in place of
         * the client's 5-second ones as well.</p>
         *
         * @return  the TCP keep-alive probe count, or 0 for the default
         *          described above
         *
         * @see #setTcpKeepCount(int)
         * @see #getTcpKeepAlive()
         */
        public int getTcpKeepCount() {
            return this.tcpKeepCount;
        }


        /**
         * Gets the server connection timeout value, in milliseconds, after
         * which an inability to establish a connection with the GPUdb server
         * will result in requests being aborted.  This serves to limit both the
         * time waiting to initially connect to the server and the time waiting
         * for a response from the server when performing a status check.  A
         * timeout of zero is interpreted as an infinite timeout. Note that this
         * is different from the request timeout for requests other than a
         * system status check.
         *
         * @return  the connection timeout value
         *
         * @see #getTimeout()
         * @see #setServerConnectionTimeout(int)
         */
        public int getServerConnectionTimeout() {
            return this.serverConnectionTimeout;
        }


        /**
         * Gets the maximum number of connections, across all hosts, allowed at
         * any given time.
         *
         * @return  the maxTotalConnections value
         *
         * @see #setMaxTotalConnections(int)
         */
        public int getMaxTotalConnections() {
            return this.maxTotalConnections;
        }


        /**
         * Gets the maximum number of connections, per host, allowed at
         * any given time.
         *
         * @return  the maxConnectionsPerHost value
         *
         * @see #setMaxConnectionsPerHost(int)
         */
        public int getMaxConnectionsPerHost() {
            return this.maxConnectionsPerHost;
        }


        /**
         * Gets the maximum number of times a request is re-sent to the same
         * server before the client fails over to another cluster.  The
         * default value is 3.
         *
         * @return  the maxRetries value
         *
         * @see #setMaxRetries(int)
         */
        public int getMaxRetries() {
            return this.maxRetries;
        }


        /**
         * @deprecated
         * Has no effect.  The re-sends to one cluster before failing over are
         * the request's retry budget, {@link #getMaxRetries()}; no second
         * count is kept, and this always returns 0.
         *
         * @return  0
         *
         * @see #setClusterReconnectCount(int)
         */
        @Deprecated(since = "7.1.9", forRemoval = true)
        public static int getClusterReconnectCount() {
            return 0;
        }


        /**
         * Gets the timeout used when trying to establish a connection to the
         * database at GPUdb initialization.  The value is given in milliseconds
         * and the default is 0.  0 indicates no retry will be done; instead,
         * the user given URLs will be stored without farther discovery.
         *
         * If multiple URLs are given by the user, then API will try all of them
         * once before retrying or giving up.  When this timeout is set
         * to a non-zero value, and the first attempt failed, then
         * the API will wait (sleep) for a certain amount of time and
         * try again.  Upon consecutive failures, the sleep amount
         * will be doubled.  So, before the first retry (i.e. the second
         * attempt), the API will sleep for one minute.  Before the second
         * retry, the API will sleep for two minutes, the next sleep interval
         * would be four minutes, and onward.
         *
         * @return  the initial connection attempt timeout, in milliseconds;
         *          0 means the connection is not re-attempted
         *
         * @see #setInitialConnectionAttemptTimeout(long)
         */
        public long getInitialConnectionAttemptTimeout() {
            return this.initialConnectionAttemptTimeout;
        }


        /**
         * @deprecated
         * Gets the timeout used when trying to recover from an intra-cluster
         * failover event.  The value is given in milliseconds.  Returns 0.
         *
         * @return  the intraClusterFailoverTimeout value
         *
         * @see #setIntraClusterFailoverTimeout( long )
         */
        @Deprecated(since = "7.1.9", forRemoval = true)
        public static long getIntraClusterFailoverTimeout() {
            return 0;
        }


        public FailbackOptions getFailbackOptions() {
            return this.failbackOptions;
        }


        /**
         * Sets the URL of the primary cluster to use amongst the HA clusters.
         * This cluster will always be used first.  It can be part of the URLs
         * used to create the GPUdb object, or be a different one.  In either
         * case, this URL will always be chosen first to work against.  Also,
         * the {@link GPUdb} constructors will ensure that no duplicate of this
         * URL exists in the full set of URLs to use.  If this is not set, then
         * all available clusters will be treated with equal probability (unless
         * only a single URL is given for the Kinetica server, in which case it
         * will also be treated as the primary cluster).
         *
         * Can be given in the form of 'http[s]://X.X.X.X:PORT[/httpd-path]' or
         * just the IP address or the hostname.
         *
         * @param value  the URL of the primary cluster
         * @return       the current {@link Options} instance
         *
         * @see #getPrimaryUrl()
         */
        public Options setPrimaryUrl(String value) {
            this.primaryUrl = value;
            return this;
        }


        /**
         * Sets the username to be used for authentication to GPUdb. This
         * username will be sent with every GPUdb request made via the API along
         * with the {@link #setPassword(String) password} and may be used for
         * authorization decisions by the server if it is so configured. If
         * both the username and password are {@code null} (the default) or
         * empty strings, no authentication will be performed.
         *
         * @param value  the username
         * @return       the current {@link Options} instance
         *
         * @see #getUsername()
         * @see #setPassword(String)
         */
        public Options setUsername(String value) {
            this.username = value;
            return this;
        }


        /**
         * Sets the password to be used for authentication to GPUdb. This
         * password will be sent with every GPUdb request made via the API along
         * with the {@link #setUsername(String) username} and may be used for
         * authorization decisions by the server if it is so configured. If
         * both the username and password are {@code null} (the default) or
         * empty strings, no authentication will be performed.
         *
         * @param value  the password
         * @return       the current {@link Options} instance
         *
         * @see #getPassword()
         * @see #setUsername(String)
         */
        public Options setPassword(String value) {
            this.password = value;
            return this;
        }


        /**
         * Sets the OAuth2 access token to be used for authentication to GPUdb.
         * This token will be sent with every GPUdb request made via the API and
         * may be used for authorization decisions by the server if it is so
         * configured.  If set, OAuth2 authentication will be attempted; if not,
         * basic username/password authentication will be attempted.
         *
         * @param value  the OAuth access token to be used for authentication
         * @return       the current {@link Options} instance
         *
         * @see #getOauthToken()
         */
        public Options setOauthToken(String value) {
            this.oauthToken = value;
            return this;
        }


        /**
         * Sets the IP address or hostname regex against which the server's
         * rank URLs would be matched when obtaining them.  If null, then
         * the first URL for any given rank would be used (if multiple are
         * available in the system properties).
         *
         * Note that the regex MUST NOT have the protocol or the port; it
         * should be a regular expression ONLY for the hostname/IP address.
         * 
         * Note also that the regex must match all servers in all clusters of
         * the ring, as there is only one in use per connection.
         *
         * @param value  the IP or hostname regex to match URLs against
         * @return       the current {@link Options} instance
         *
         * @see #getHostnameRegex()
         */
        public Options setHostnameRegex(String value) throws GPUdbException {
            try {
                this.hostnameRegex = Pattern.compile( value );
                return this;
            } catch (PatternSyntaxException ex ) {
                String errorMsg = ( "Error in parsing the pattern for "
                    + "hostname regex; given: '"
                    + value + "'; got error: "
                    + ex.getMessage() );
                throw new GPUdbException( errorMsg );
            }
        }


        /**
         * Sets the IP address or hostname regex against which the server's
         * rank URLs would be matched when obtaining them.  If null, then
         * the first URL for any given rank would be used (if multiple are
         * available in the system properties).
         *
         * Note that the regex MUST have an **optional** [http://] or
         * [https://] part to it since the regex would be applied in
         * various scenarios (where the protocol is sometimes present
         * and sometimes not).
         *
         * Note also that the regex must match all servers in all clusters of
         * the ring, as there is only one in use per connection.
         *
         * @param value  the IP or hostname regex to match URLs against
         * @return       the current {@link Options} instance
         *
         * @see #getHostnameRegex()
         */
        public Options setHostnameRegex(Pattern value) {
            this.hostnameRegex = value;
            return this;
        }


        /**
         * Sets the flag indicating whether to use Snappy compression for
         * certain GPUdb requests that potentially submit large amounts of data.
         * If {@code true}, such requests will be automatically compressed
         * before being sent to the server; the default is {@code true}.
         *
         * @param value  the new value for the Snappy compression flag
         * @return       the current {@link Options} instance
         *
         * @see #getUseSnappy()
         */
        public Options setUseSnappy(boolean value) {
            this.useSnappy = value;
            return this;
        }


        /**
         * Sets the flag indicating whether to verify the SSL certificate for
         * HTTPS connections.  If {@code true}, then the SSL certificate sent
         * by the server during HTTPS connection handshake will not be verified;
         * the public key sent by the server will be blindly trusted and used
         * to encrypt the packets.  The default is {@code false}.
         *
         * @param value  the value of the SSL certificate verification bypass
         *               flag
         * @return       the current {@link Options} instance
         *
         * @see #getBypassSslCertCheck()
         */
        public Options setBypassSslCertCheck(boolean value) {
            this.bypassSslCertCheck = value;
            return this;
        }


        /**
         * Sets the SSL trustStore file path. This is useful if the user wants
         * to pass in a self-signed certificate. If this is passed in then
         * the corresponding password for the file must also be set.
         *
         * <pre>
         *   GPUdbBase.Options m_gpudbOptions = new GPUdbBase.Options();
         *   m_gpudbOptions = m_gpudbOptions.setTrustStoreFilePath(m_trustStoreFileName);
         *   m_gpudbOptions = m_gpudbOptions.setTrustStorePassword(m_trustStorePassword);
         * </pre>
         *
         * @param trustStoreFilePath - String indicating the full file path
         * @return - the current {@link Options} instance
         *
         * @see #setTrustStorePassword(String)
         */
        public Options setTrustStoreFilePath(String trustStoreFilePath) {
            this.trustStoreFilePath = trustStoreFilePath;
            return this;
        }


        /**
         * Sets the SSL trustStore file password. This is useful if the user wants
         * to pass in a self-signed certificate.
         *
         * <pre>
         *   GPUdbBase.Options m_gpudbOptions = new GPUdbBase.Options();
         *   m_gpudbOptions = m_gpudbOptions.setTrustStoreFilePath(m_trustStoreFileName);
         *   m_gpudbOptions = m_gpudbOptions.setTrustStorePassword(m_trustStorePassword);
         * </pre>
         *
         * @param trustStorePassword - String indicating the full file path
         * @return - the current {@link Options} instance
         *
         * @see #setTrustStoreFilePath(String) (String)
         */
        public Options setTrustStorePassword(String trustStorePassword) {
            this.trustStorePassword = trustStorePassword;
            return this;
        }


        /**
         * Sets the value of the flag indicating whether to disable failover
         * upon failures.
         * If {@code true}, then no failover would be attempted upon triggering
         * events regardless of the availability of a high availability cluster.
         *
         * The default is {@code false}.
         *
         * @param value  the value of the failover disabling flag
         * @return       the current {@link Options} instance
         *
         * @see #getDisableFailover()
         */
        public Options setDisableFailover(boolean value) {
            this.disableFailover = value;
            return this;
        }


        /**
         * Sets the value of the flag indicating whether to disable automatic
         * discovery of backup clusters or worker rank URLs.  If set to true,
         * then the GPUdb object will not connect to the database at
         * initialization time, and will only work with the URLs given.
         *
         * @param value  the value of the automatic discovery disabling flag
         * @return       the current {@link Options} instance
         *
         * @see #getDisableAutoDiscovery()
         */
        public Options setDisableAutoDiscovery(boolean value) {
            this.disableAutoDiscovery = value;
            return this;
        }


        /**
         * Sets the value of the enum controlling the inter-cluster (high
         * availability) failover priority.
         *
         * @param value  the value of the high availability failover priority
         * @return       the current {@link Options} instance
         *
         * @see #getHAFailoverOrder()
         */
        public Options setHAFailoverOrder(HAFailoverOrder value) {
            this.haFailoverOrder = value;
            return this;
        }


        /**
         * Sets the number of threads that will be used during data encoding and
         * decoding operations. If set to one (the default), all encoding and
         * decoding will be performed in the calling thread.
         *
         * If an {@link #setExecutor(ExecutorService) executor service} is
         * provided, it will be used for thread management, and up to this many
         * operations will be submitted to it at a time for execution. (Note
         * that if the provided executor service supports fewer than this many
         * threads, fewer operations will actually be executed simultaneously.)
         * If no executor service is provided, any required threads will be
         * created on demand.
         *
         * @param value  the number of threads
         * @return       the current {@link Options} instance
         *
         * @throws IllegalArgumentException if {@code value} is less than one
         *
         * @see #getThreadCount()
         * @see #setExecutor(ExecutorService)
         */
        public Options setThreadCount(int value) {
            if (value <= 0) {
                throw new IllegalArgumentException("Thread count must be greater than zero.");
            }

            this.threadCount = value;
            return this;
        }


        /**
         * Sets the {@link ExecutorService executor service} used for managing
         * threads during data encoding and decoding operations. If
         * {@code null}, threads will be created on demand; not used if
         * {@link #setThreadCount(int) thread count} equals 1.
         *
         * If the provided executor service supports fewer threads than the
         * {@link #setThreadCount(int) thread count}, fewer operations will
         * actually be executed simultaneously.
         *
         * @param value  the executor service
         * @return       the current {@link Options} instance
         *
         * @see #getExecutor()
         * @see #setThreadCount(int)
         */
        public Options setExecutor(ExecutorService value) {
            this.executor = value;
            return this;
        }


        /**
         * Replaces the contents of the map of additional HTTP headers to send
         * to GPUdb with each request with the contents of the specified map.
         * If empty, no additional headers will be sent.
         *
         * @param value  the map
         * @return       the current {@link Options} instance
         *
         * @see #addHttpHeader(String, String)
         * @see #getHttpHeaders()
         */
        public Options setHttpHeaders(Map<String, String> value) {
            this.httpHeaders.clear();
            this.httpHeaders.putAll(value);
            return this;
        }


        /**
         * Adds an HTTP header to the map of additional HTTP headers to send to
         * GPUdb with each request. If the header is already in the map, its
         * value is replaced with the specified value.
         *
         * @param header  the HTTP header
         * @param value   the value of the HTTP header
         * @return        the current {@link Options} instance
         *
         * @see #getHttpHeaders()
         * @see #setHttpHeaders(Map)
         */
        public Options addHttpHeader(String header, String value) {
            this.httpHeaders.put(header, value);
            return this;
        }


        /**
         * Gets the client program name, or {@code null} if none has been set.
         *
         * @return the client name, or {@code null}
         *
         * @see #setClientInfo(String, String)
         */
        public String getClientName() {
            return this.clientName;
        }


        /**
         * Gets the client program version, or {@code null} if none has been set.
         *
         * @return the client version, or {@code null}
         *
         * @see #setClientInfo(String, String)
         */
        public String getClientVersion() {
            return this.clientVersion;
        }


        /**
         * Sets a client program name and version, which will be prepended to
         * the {@code X-Kinetica-Client} header sent with each request, by
         * which the client program and this API identify themselves to the
         * server.
         *
         * Pass {@code null} for {@code clientName} to clear any previously-set
         * client info.
         *
         * @param clientName     the client program name; pass {@code null} to clear
         * @param clientVersion  the client program version, or {@code null} if
         *                       the client does not have a version
         * @return               the current {@link Options} instance
         *
         * @see #getClientName()
         * @see #getClientVersion()
         */
        public Options setClientInfo(String clientName, String clientVersion) {
            if (clientName == null) {
                this.clientName    = null;
                this.clientVersion = null;
            } else {
                this.clientName    = clientName;
                this.clientVersion = clientVersion;
            }
            return this;
        }


        /**
         * Gets the session id for SQL {@code #name} temp tables, or
         * {@code null} if none has been set.
         *
         * @return the session id, or {@code null}
         *
         * @see #setSessionId(String)
         */
        public String getSessionId() {
            return this.sessionId;
        }


        /**
         * Sets the session id for SQL {@code #name} temp tables, so that
         * several {@link GPUdb} objects can share one session's temp tables.
         * The caller must drop that session, by calling
         * {@link GPUdb#dropSession} on a {@link GPUdb} object given the same
         * session id; {@link GPUdb#close()} does not.  If {@code null} or empty (the
         * default), each {@link GPUdb} object has its own session, which its
         * {@link GPUdb#close()} drops.  A session id may contain only letters,
         * digits and {@code -}, as a UUID does; the server refuses any other.
         *
         * @param value  the session id, or {@code null}
         * @return       the current {@link Options} instance
         *
         * @see #getSessionId()
         */
        public Options setSessionId(String value) {
            this.sessionId = value;
            return this;
        }


        /**
         * Sets the host manager port number. Some endpoints are supported only
         * at the host manager, rather than the head node of the database.
         *
         * @param value  the host manager port number
         * @return       the current {@link Options} instance
         *
         * @see #getHostManagerPort()
         */
        public Options setHostManagerPort(int value) {
            if (value < 0) {
                throw new IllegalArgumentException("Host manager port number must be greater than zero; "
                    + "given " + value);
            }
            if (value > 65536) {
                throw new IllegalArgumentException("Host manager port number must be less than 65536; "
                    + "given " + value);
            }

            this.hmPort = value;
            return this;
        }


        /**
         * Sets the timeout value, in milliseconds, after which a lack of
         * response from the GPUdb server will result in requests being aborted.
         * A timeout of zero is interpreted as an infinite timeout. Note that
         * this applies independently to various stages of communication, so
         * overall a request may run for longer than this without being aborted.
         *
         * @param value  the timeout value
         * @return       the current {@link Options} instance
         *
         * @see #getTimeout()
         */
        public Options setTimeout(int value) {
            if (value < 0) {
                throw new IllegalArgumentException("Timeout must be greater than or equal to zero.");
            }

            this.timeout = value;
            return this;
        }


        /**
         * Sets whether TCP keep-alive is enabled on sockets. When enabled, the
         * operating system will send periodic keep-alive probes on idle
         * connections, which can help prevent firewalls and NAT devices from
         * silently dropping the connection during long-running queries.
         *
         * <p>The default is {@code true}. Disabling TCP keep-alive may cause
         * clients to hang indefinitely if an intermediary (firewall, NAT,
         * load balancer) silently drops an idle connection during a
         * long-running query.</p>
         *
         * <p><b>Important:</b> TCP keep-alive alone may not be sufficient to
         * prevent hangs.  It protects an idle connection only if the first
         * probe is sent before an intermediary's idle timeout expires.  By
         * default the client sends it after 5 seconds idle, then probes every
         * 5 seconds, closing the connection after 3 go unanswered; see
         * {@link #setTcpKeepIdle(int)}, {@link #setTcpKeepInterval(int)} and
         * {@link #setTcpKeepCount(int)} to change them.</p>
         *
         * <p>For robust protection against connection drops during long-running
         * queries, you should also set a non-infinite socket timeout using
         * {@link #setTimeout(int)}. This ensures the client will eventually
         * receive a {@code SocketTimeoutException} rather than hanging forever,
         * allowing the application to detect the issue and retry.</p>
         *
         * <p>The operating system's defaults, used for any of those three left at
         * 0 once another is set, and for all three on a platform that does not
         * support them, are on Linux:</p>
         * <ul>
         *   <li>{@code tcp_keepalive_time} - seconds before first probe (default: 7200)</li>
         *   <li>{@code tcp_keepalive_intvl} - seconds between probes (default: 75)</li>
         *   <li>{@code tcp_keepalive_probes} - number of probes before giving up (default: 9)</li>
         * </ul>
         *
         * @param value  {@code true} to enable TCP keep-alive, {@code false} to disable
         * @return       the current {@link Options} instance
         *
         * @see #getTcpKeepAlive()
         * @see #setTimeout(int)
         */
        public Options setTcpKeepAlive(boolean value) {
            this.tcpKeepAlive = value;
            return this;
        }


        /**
         * Sets the TCP keep-alive idle time in seconds. This is the time a
         * connection must be idle before the first keep-alive probe is sent.
         *
         * <p>A value of 0 (the default) leaves the client's keep-alive settings
         * in place while none of {@code tcpKeepIdle}, {@code tcpKeepInterval}
         * and {@code tcpKeepCount} is set:  the first probe after 5 seconds
         * idle, then a probe every 5 seconds, with the connection closed after
         * 3 go unanswered.  Once any of the three is set, one left at 0 takes
         * the operating system's default instead, which for this setting is
         * typically 7200 seconds (2 hours) on Linux.</p>
         *
         * <p>A longer idle time sends fewer probes on idle connections; it must
         * stay shorter than the idle timeout of any firewall or NAT device
         * between the client and the server, or a connection waiting on a
         * long-running query may be dropped before the first probe.</p>
         *
         * <p><b>Note:</b> This option requires Java 11+ and a platform that
         * supports {@code TCP_KEEPIDLE}, {@code TCP_KEEPINTERVAL} and
         * {@code TCP_KEEPCOUNT}.  Where any is unsupported, none is applied,
         * and the operating system's defaults are used throughout, in place of
         * the client's 5-second ones as well.  {@code TCP_KEEPIDLE} is the
         * equivalent of Linux's {@code tcp_keepalive_time}.</p>
         *
         * <p><b>Important:</b> TCP keep-alive must be enabled via
         * {@link #setTcpKeepAlive(boolean)} for this setting to have any effect.
         * If {@code tcpKeepAlive} is {@code false} and this option is set to a
         * non-zero value, a warning will be logged and the setting will be ignored.</p>
         *
         * @param seconds  the idle time in seconds before first probe, or 0 for
         *                 the default described above
         * @return         the current {@link Options} instance
         * @throws IllegalArgumentException if seconds is negative
         *
         * @see #getTcpKeepIdle()
         * @see #setTcpKeepAlive(boolean)
         * @see #setTcpKeepInterval(int)
         * @see #setTcpKeepCount(int)
         */
        public Options setTcpKeepIdle(int seconds) {
            if (seconds < 0) {
                throw new IllegalArgumentException("TCP keep-alive idle time must be >= 0");
            }
            this.tcpKeepIdle = seconds;
            return this;
        }


        /**
         * Sets the TCP keep-alive probe interval in seconds. This is the time
         * between successive keep-alive probes when no acknowledgment is received.
         *
         * <p>A value of 0 (the default) leaves the client's keep-alive settings
         * in place while none of {@code tcpKeepIdle}, {@code tcpKeepInterval}
         * and {@code tcpKeepCount} is set:  the first probe after 5 seconds
         * idle, then a probe every 5 seconds, with the connection closed after
         * 3 go unanswered.  Once any of the three is set, one left at 0 takes
         * the operating system's default instead, which for this setting is
         * typically 75 seconds on Linux.</p>
         *
         * <p>A shorter interval detects a dead connection more quickly once
         * probing has started.</p>
         *
         * <p><b>Note:</b> This option requires Java 11+ and a platform that
         * supports {@code TCP_KEEPIDLE}, {@code TCP_KEEPINTERVAL} and
         * {@code TCP_KEEPCOUNT}.  Where any is unsupported, none is applied,
         * and the operating system's defaults are used throughout, in place of
         * the client's 5-second ones as well.  {@code TCP_KEEPINTERVAL} is the
         * equivalent of Linux's {@code tcp_keepalive_intvl}.</p>
         *
         * <p><b>Important:</b> TCP keep-alive must be enabled via
         * {@link #setTcpKeepAlive(boolean)} for this setting to have any effect.
         * If {@code tcpKeepAlive} is {@code false} and this option is set to a
         * non-zero value, a warning will be logged and the setting will be ignored.</p>
         *
         * @param seconds  the interval in seconds between probes, or 0 for the
         *                 default described above
         * @return         the current {@link Options} instance
         * @throws IllegalArgumentException if seconds is negative
         *
         * @see #getTcpKeepInterval()
         * @see #setTcpKeepAlive(boolean)
         * @see #setTcpKeepIdle(int)
         * @see #setTcpKeepCount(int)
         */
        public Options setTcpKeepInterval(int seconds) {
            if (seconds < 0) {
                throw new IllegalArgumentException("TCP keep-alive interval must be >= 0");
            }
            this.tcpKeepInterval = seconds;
            return this;
        }


        /**
         * Sets the TCP keep-alive probe count. This is the number of unacknowledged
         * probes to send before considering the connection dead.
         *
         * <p>A value of 0 (the default) leaves the client's keep-alive settings
         * in place while none of {@code tcpKeepIdle}, {@code tcpKeepInterval}
         * and {@code tcpKeepCount} is set:  the first probe after 5 seconds
         * idle, then a probe every 5 seconds, with the connection closed after
         * 3 go unanswered.  Once any of the three is set, one left at 0 takes
         * the operating system's default instead, which for this setting is
         * typically 9 probes on Linux.</p>
         *
         * <p>A lower count fails faster when a connection is truly dead.</p>
         *
         * <p><b>Note:</b> This option requires Java 11+ and a platform that
         * supports {@code TCP_KEEPIDLE}, {@code TCP_KEEPINTERVAL} and
         * {@code TCP_KEEPCOUNT}.  Where any is unsupported, none is applied,
         * and the operating system's defaults are used throughout, in place of
         * the client's 5-second ones as well.  {@code TCP_KEEPCOUNT} is the
         * equivalent of Linux's {@code tcp_keepalive_probes}.</p>
         *
         * <p><b>Important:</b> TCP keep-alive must be enabled via
         * {@link #setTcpKeepAlive(boolean)} for this setting to have any effect.
         * If {@code tcpKeepAlive} is {@code false} and this option is set to a
         * non-zero value, a warning will be logged and the setting will be ignored.</p>
         *
         * @param count  the number of probes before giving up, or 0 for the
         *               default described above
         * @return       the current {@link Options} instance
         * @throws IllegalArgumentException if count is negative
         *
         * @see #getTcpKeepCount()
         * @see #setTcpKeepAlive(boolean)
         * @see #setTcpKeepIdle(int)
         * @see #setTcpKeepInterval(int)
         */
        public Options setTcpKeepCount(int count) {
            if (count < 0) {
                throw new IllegalArgumentException("TCP keep-alive count must be >= 0");
            }
            this.tcpKeepCount = count;
            return this;
        }


        /**
         * Gets the server connection timeout value, in milliseconds, after
         * which an inability to establish a connection with the GPUdb server
         * will result in requests being aborted.  This serves to limit both the
         * time waiting to initially connect to the server and the time waiting
         * for a response from the server when performing a status check.  A
         * timeout of zero is interpreted as an infinite timeout. Note that this
         * is different from the request timeout for requests other than a
         * system status check.
         *
         * Sets the server connection timeout value, in milliseconds, after
         * which an inability to establish a connection with the GPUdb server
         * will result in requests being aborted.  This serves to limit both the
         * time waiting to initially connect to the server and the time waiting
         * for a response from the server when performing a status check.  A
         * timeout of zero is interpreted as an infinite timeout. Note that this
         * is different from the request timeout for requests other than a
         * system status check.
         *
         * The default is 5000, which is equivalent to 5 seconds.
         *
         * @param value  the server connection timeout value
         * @return       the current {@link Options} instance
         *
         * @see #getServerConnectionTimeout()
         */
        public Options setServerConnectionTimeout(int value) {
            if (value < 0) {
                throw new IllegalArgumentException("Server connection timeout "
                    + "must be greater than or equal to zero.");
            }

            this.serverConnectionTimeout = value;
            return this;
        }


        /**
         * Sets the period of inactivity (in milliseconds) after
         * which connection validity would be checked before reusing it.
         * This is for fine-tuning server connection parameters.  Using the
         * default of 200ms should suffice for most users.
         *
         * The default is 100 (in milliseconds).
         *
         * *Note*: Non-positive value passed to this method disables connection
         *         validation.  So, use with great caution!
         *
         * @param value  the connection inactivity timeout (in milliseconds)
         * @return       the current {@link Options} instance
         *
         * @see #getServerConnectionTimeout()
         */
        public Options setConnectionInactivityValidationTimeout(int value) {
            this.connectionInactivityValidationTimeout = value;
            return this;
        }


        /**
         * Sets the maximum number of connections, across all hosts, allowed at
         * any given time.  Must be 1 at a minimum.  The default value is 40.
         *
         * @param value  the maxTotalConnections value
         * @return       the current {@link Options} instance
         *
         * @see #getMaxTotalConnections()
         */
        public Options setMaxTotalConnections(int value) {
            if (value < 1) {
                throw new IllegalArgumentException("maxTotalConnections must be greater than zero.");
            }

            this.maxTotalConnections = value;
            return this;
        }


        /**
         * Sets the maximum number of connections, per host, allowed at
         * any given time.  Must be 1 at a minimum.  The default value is 10.
         *
         * @param value  the maxConnectionsPerHost value
         * @return       the current {@link Options} instance
         *
         * @see #getMaxConnectionsPerHost()
         */
        public Options setMaxConnectionsPerHost(int value) {
            if (value < 1) {
                throw new IllegalArgumentException("maxConnectionsPerHost must be greater than zero.");
            }

            this.maxConnectionsPerHost = value;
            return this;
        }


        /**
         * Sets the maximum number of times a request is re-sent to the same
         * server after a failure that a second attempt may get past, such as
         * a refused connection or a busy server, before the client fails over
         * to another cluster.  A {@link BulkInserter} batch is re-sent as
         * many times as its inserter's own
         * {@link BulkInserter#setMaxRetries(int) maxRetries} instead.  Must be
         * 0 at a minimum.  The default value is 3.
         *
         * @param value  the maxRetries value
         * @return       the current {@link Options} instance
         *
         * @see #getMaxRetries()
         */
        public Options setMaxRetries(int value) {
            if (value < 0) {
                throw new IllegalArgumentException("maxRetries must be greater than or equal to zero.");
            }

            this.maxRetries = value;
            return this;
        }


        /**
         * @deprecated
         * Has no effect.  The re-sends to one cluster before failing over are
         * the request's retry budget, {@link #setMaxRetries(int)}; no second
         * count is kept, and the value given here is ignored.
         *
         * @param value  ignored
         * @return       the current {@link Options} instance
         */
        @Deprecated(since = "7.1.9", forRemoval = true)
        public Options setClusterReconnectCount(int value) {
            return this;
        }


        /**
         * Sets the timeout used when trying to establish a connection to the
         * database at GPUdb initialization.  The value is given in
         * milliseconds.  0 indicates no retry will be done; instead, the user
         * given URLs will be stored without farther discovery.
         *
         * If multiple URLs are given by the user, then the API will try all of
         * them once before retrying or giving up.  When this timeout is set
         * to a non-zero value, and the first attempt failed, then
         * the API will wait (sleep) for a certain amount of time and
         * try again.  Upon consecutive failures, the sleep amount
         * will be doubled.  So, before the first retry (i.e. the second
         * attempt), the API will sleep for one minute.  Before the second
         * retry, the API will sleep for two minutes, the next sleep interval
         * would be four minutes, and onward.
         *
         * The default is 0, meaning the connection will NOT be re-attempted
         * upon failure.
         *
         * @param value  the initial connection attempt timeout, in
         *               milliseconds; 0 to not re-attempt the connection
         * @return       the current {@link Options} instance
         *
         * @see #getInitialConnectionAttemptTimeout()
         */
        public Options setInitialConnectionAttemptTimeout(long value) {
            if (value < 0) {
                throw new IllegalArgumentException( "initialConnectionAttemptTimeout "
                    + "must be greater than or equal "
                    + "to zero; given " + value);
            } else if ( value > 9223372036854L ) {
                throw new IllegalArgumentException("initialConnectionAttemptTimeout "
                    +"must be less than 9223372036854L;"
                    + " given " + value);
            }

            this.initialConnectionAttemptTimeout = value;
            return this;
        }


        /**
         * @deprecated
         * Sets the timeout used when trying to recover from an intra-cluster
         * failover event.  The value is given in milliseconds.
         *
         * @param value  the intraClusterFailoverTimeout value
         * @return       the current {@link Options} instance
         *
         * @see #getIntraClusterFailoverTimeout()
         */
        @Deprecated(since = "7.1.9", forRemoval = true)
        public Options setIntraClusterFailoverTimeout(long value) {
            return this;
        }


        public Options setFailbackOptions(FailbackOptions failbackOptions) {
            this.failbackOptions = failbackOptions;
            return this;
        }

        

    }  // end class Options

    /*
        One of the major shortcomings of the classic blocking I/O model is that the network socket can react to I/O events
        only when blocked in an I/O operation. When a connection is released back to the manager, it can be kept alive however
        it is unable to monitor the status of the socket and react to any I/O events. If the connection gets closed on the
        server side, the client side connection is unable to detect the change in the connection state (and react
        appropriately by closing the socket on its end).

        HttpClient tries to mitigate the problem by testing whether the connection is 'stale', that is no longer valid
        because it was closed on the server side, prior to using the connection for executing an HTTP request. The stale
        connection check is not 100% reliable. The only feasible solution that does not involve a one thread per socket
        model for idle connections is a dedicated monitor thread used to evict connections that are considered expired due
        to a long period of inactivity. The monitor thread can periodically call ClientConnectionManager#closeExpiredConnections()
        method to close all expired connections and evict closed connections from the pool. It can also optionally call
        ClientConnectionManager#closeIdleConnections() method to close all connections that have been idle over a given period of time.
     */


    /**
     * Contains the version of the client API or the GPUdb server.
     * Has helper methods to compare with other versions.
     */
    public static final class GPUdbVersion {
        private final int major;
        private final int minor;
        private final int revision;
        private final int abiVersion;
        private final long build;

        /**
         * Creates a {@link GPUdbBase.GPUdbVersion} with a 4-component version
         * number.  The build number for this version will be 0.
         *
         * @param major Major component of this version
         * @param minor Minor component of this version
         * @param revision Revision component of this version
         * @param abiVersion ABI version component of this version
         */
        public GPUdbVersion( int major, int minor, int revision, int abiVersion ) {
            this(major, minor, revision, abiVersion, 0);
        }


        /**
         * Creates a {@link GPUdbBase.GPUdbVersion} with a 5-component version
         * number.
         *
         * @param major Major component of this version
         * @param minor Minor component of this version
         * @param revision Revision component of this version
         * @param abiVersion ABI version component of this version
         * @param build Build number component of this version
         */
        public GPUdbVersion( int major, int minor, int revision, int abiVersion, long build ) {
            this.major = major;
            this.minor = minor;
            this.revision = revision;
            this.abiVersion = abiVersion;
            this.build = build;
        }


        /**
         * Gets the major (first) component of the version.
         *
         * @return  the 'major' component value
         */
        public int getMajor() {
            return this.major;
        }


        /**
         * Gets the minor (second) component of the version.
         *
         * @return  the 'minor' component value
         */
        public int getMinor() {
            return this.minor;
        }


        /**
         * Gets the revision (third) component of the version.
         *
         * @return  the 'revision' component value
         */
        public int getRevision() {
            return this.revision;
        }


        /**
         * Gets the ABI version (fourth) component of the version.
         *
         * @return  the 'ABI version' component value
         */
        public int getAbiVersion() {
            return this.abiVersion;
        }


        /**
         * Gets the build number (fifth) component of the version.
         *
         * @return  the 'build' component value; 0 if this version wasn't
         *          created with a build number component
         */
        public long getBuild() {
            return this.build;
        }


        /**
         * Get the four-component version.
         *
         * <pre>
         *     major.minor.revision.abiVersion
         * </pre>
         *
         * @return the four-component version number as a String.
         */
        public String getVersion() {
            return
                    this.major +
                    "." +
                    this.minor +
                    "." +
                    this.revision +
                    "." +
                    this.abiVersion;
        }


        /**
         * Get the full five-component version.
         * 
         * For versions created with four components, the build number will be 0.
         *
         * Either:
         *
         * <pre>
         *     major.minor.revision.abiVersion.0
         * </pre>
         *
         * or
         *
         * <pre>
         *     major.minor.revision.abiVersion.buildNumber
         * </pre>
         *
         * @return the five-component version number as a String.
         */
        public String getFullVersion() {
            return
                    this.getVersion() +
                    "." +
                    this.build;
        }


        /**
         * Compare this version to the one represented by the five given version
         * components.
         * 
         * @param otherMajor Major component of the version to compare to
         * @param otherMinor Minor component of the version to compare to
         * @param otherRevision Revision component of the version to compare to
         * @param otherAbiVersion ABI version component of the version to compare to
         * @param otherBuild Build number component of the version to compare to
         * 
         * @return -1 if this version is less than the one with the specified
         *         components, 1 if this version is greater, and 0 if equal.
         */
        public int compareTo( int otherMajor, int otherMinor, int otherRevision, int otherAbiVersion, long otherBuild ) {
            
            if (this.major == otherMajor) {
                if (this.minor == otherMinor) {
                    if (this.revision == otherRevision) {
                        if (this.abiVersion == otherAbiVersion) {
                            if (this.build == otherBuild)
                                return 0;
                            return this.build < otherBuild ? -1 : 1;
                        }
                        return this.abiVersion < otherAbiVersion ? -1 : 1;
                    }
                    return this.revision < otherRevision ? -1 : 1;
                }
                return this.minor < otherMinor ? -1 : 1;
            }
            return this.major < otherMajor ? -1 : 1;
        }


        /**
         * Compare this version to the given version.
         * 
         * @param otherVersion {@link GPUdbVersion} to compare this one to
         * 
         * @return -1 if this version is less than the given one, 1 if this
         *         version is greater, and 0 if they're equal.
         */
        public int compareTo( GPUdbVersion otherVersion ) {
            return this.compareTo(otherVersion.major, otherVersion.minor, otherVersion.revision, otherVersion.abiVersion, otherVersion.build);
        }


        /**
         * Determine whether this version is newer than the given version
         * (not equal to).
         *
         * @param otherVersion {@link GPUdbVersion} to compare this one to
         * 
         * @return true if this version is newer than the given one.
         */
        public boolean isNewerThan( GPUdbVersion otherVersion ) {
            return this.isNewerThan(otherVersion.major, otherVersion.minor, otherVersion.revision, otherVersion.abiVersion, otherVersion.build);
        }


        /**
         * Determine whether this version is newer than the one represented by
         * the four given version components (not equal to).
         *
         * @param otherMajor Major component of the version to compare to
         * @param otherMinor Minor component of the version to compare to
         * @param otherRevision Revision component of the version to compare to
         * @param otherAbiVersion ABI version component of the version to compare to
         * 
         * @return true if this version is newer than the one with the given
         *         components.
         */
        public boolean isNewerThan( int otherMajor, int otherMinor, int otherRevision, int otherAbiVersion ) {
            return this.isNewerThan(otherMajor, otherMinor, otherRevision, otherAbiVersion, 0);
        }


        /**
         * Determine whether this version is newer than the one represented by
         * the five given version components (not equal to).
         *
         * @param otherMajor Major component of the version to compare to
         * @param otherMinor Minor component of the version to compare to
         * @param otherRevision Revision component of the version to compare to
         * @param otherAbiVersion ABI version component of the version to compare to
         * @param otherBuild Build number component of the version to compare to
         * 
         * @return true if this version is newer than the one with the given
         *         components.
         */
        public boolean isNewerThan( int otherMajor, int otherMinor, int otherRevision, int otherAbiVersion, long otherBuild ) {
            return this.compareTo(otherMajor, otherMinor, otherRevision, otherAbiVersion, otherBuild) > 0;
        }


        /**
         * Determine whether this version is older than the given version
         * (not equal to).
         *
         * @param otherVersion {@link GPUdbVersion} to compare this one to
         * 
         * @return true if this version is older than the given one.
         */
        public boolean isOlderThan( GPUdbVersion otherVersion ) {
            return this.isOlderThan(otherVersion.major, otherVersion.minor, otherVersion.revision, otherVersion.abiVersion, otherVersion.build);
        }


        /**
         * Determine whether this version is older than the one represented by
         * the four given version components (not equal to).
         *
         * @param otherMajor Major component of the version to compare to
         * @param otherMinor Minor component of the version to compare to
         * @param otherRevision Revision component of the version to compare to
         * @param otherAbiVersion ABI version component of the version to compare to
         * 
         * @return true if this version is older than the one with the given
         *         components.
         */
        public boolean isOlderThan( int otherMajor, int otherMinor, int otherRevision, int otherAbiVersion ) {
            return this.isOlderThan(otherMajor, otherMinor, otherRevision, otherAbiVersion, 0);
        }


        /**
         * Determine whether this version is older than the one represented by
         * the five given version components (not equal to).
         *
         * @param otherMajor Major component of the version to compare to
         * @param otherMinor Minor component of the version to compare to
         * @param otherRevision Revision component of the version to compare to
         * @param otherAbiVersion ABI version component of the version to compare to
         * @param otherBuild Build number component of the version to compare to
         * 
         * @return true if this version is older than the one with the given
         *         components.
         */
        public boolean isOlderThan( int otherMajor, int otherMinor, int otherRevision, int otherAbiVersion, long otherBuild ) {
            return this.compareTo(otherMajor, otherMinor, otherRevision, otherAbiVersion, otherBuild) < 0;
        }


        /**
         * Determine whether this version is equal to the given version.
         *
         * @param otherVersion {@link GPUdbVersion} to compare this one to
         * 
         * @return true if this version is equal to the given one.
         */
        public boolean isEqualTo( GPUdbVersion otherVersion ) {
            return this.isEqualTo(otherVersion.major, otherVersion.minor, otherVersion.revision, otherVersion.abiVersion, otherVersion.build);
        }


        /**
         * Determine whether this version is equal to the one represented by
         * the four given version components.
         *
         * @param otherMajor Major component of the version to compare to
         * @param otherMinor Minor component of the version to compare to
         * @param otherRevision Revision component of the version to compare to
         * @param otherAbiVersion ABI version component of the version to compare to
         * 
         * @return true if this version is equal to the one with the given
         *         components.
         */
        public boolean isEqualTo( int otherMajor, int otherMinor, int otherRevision, int otherAbiVersion ) {
            return this.isEqualTo(otherMajor, otherMinor, otherRevision, otherAbiVersion, 0);
        }


        /**
         * Determine whether this version is equal to the one represented by
         * the five given version components.
         *
         * @param otherMajor Major component of the version to compare to
         * @param otherMinor Minor component of the version to compare to
         * @param otherRevision Revision component of the version to compare to
         * @param otherAbiVersion ABI version component of the version to compare to
         * @param otherBuild Build number component of the version to compare to
         * 
         * @return true if this version is equal to the one with the given
         *         components.
         */
        public boolean isEqualTo( int otherMajor, int otherMinor, int otherRevision, int otherAbiVersion, long otherBuild ) {
            return this.compareTo(otherMajor, otherMinor, otherRevision, otherAbiVersion, otherBuild) == 0;
        }


        /**
         * Determine whether this version has the same major, minor, revision
         * and ABI version components as the given one.
         *
         * <p>The build number is not compared here, though {@link
         * #compareTo(GPUdbVersion)} and {@link #isEqualTo(GPUdbVersion)}
         * do compare it:  two versions of different builds are equal by this
         * method (and have the same {@link #hashCode() hash code}), but
         * {@code compareTo()} orders one before the other and
         * {@code isEqualTo()} is false for them.  Use {@code isEqualTo()}
         * to tell builds apart.
         *
         * @param obj  the object to compare this version to
         *
         * @return true if {@code obj} is a {@link GPUdbVersion} with the same
         *         four leading components.
         */
        @Override
        public boolean equals(Object obj) {
            if( obj == this ) {
                return true;
            }

            if( (obj == null) || (obj.getClass() != this.getClass()) ) {
                return false;
            }

            GPUdbVersion that = (GPUdbVersion)obj;

            return ( (this.major == that.major)
                && (this.minor == that.minor)
                && (this.revision == that.revision)
                && (this.abiVersion == that.abiVersion) );
        }


        @Override
        public String toString() {

            return getVersion();
        }


        /**
         * Hashes the major, minor, revision and ABI version components; like
         * {@link #equals(Object)}, it leaves the build number out.
         */
        @Override
        public int hashCode() {
            return Objects.hash(this.major, this.minor, this.revision, this.abiVersion);
        }

    }  // end class GPUdbVersion


    public static final class InsertRecordsJsonRequest extends InsertRecordsFromPayloadRequest {

        @Override
        public String getTableName() {
            return super.getTableName();
        }


        @Override
        public InsertRecordsFromPayloadRequest setTableName(String tableName) {
            return super.setTableName(tableName);
        }


        @Override
        public String getDataText() {
            return super.getDataText();
        }


        @Override
        public InsertRecordsFromPayloadRequest setDataText(String dataText) {
            return super.setDataText(dataText);
        }


        @Override
        public ByteBuffer getDataBytes() {
            throw new NotImplementedException("Method not available");
        }


        @Override
        public InsertRecordsFromPayloadRequest setDataBytes(ByteBuffer dataBytes) {
            throw new NotImplementedException("Method not available");
        }


        @Override
        public Map<String, Map<String, String>> getModifyColumns() {
            throw new NotImplementedException("Method not available");
        }


        @Override
        public InsertRecordsFromPayloadRequest setModifyColumns(Map<String, Map<String, String>> modifyColumns) {
            throw new NotImplementedException("Method not available");
        }


        @Override
        public Map<String, String> getCreateTableOptions() {
            return super.getCreateTableOptions();
        }


        @Override
        public InsertRecordsFromPayloadRequest setCreateTableOptions(Map<String, String> createTableOptions) {
            return super.setCreateTableOptions(createTableOptions);
        }


        @Override
        public Map<String, String> getOptions() {
            return super.getOptions();
        }


        @Override
        public InsertRecordsFromPayloadRequest setOptions(Map<String, String> options) {
            return super.setOptions(options);
        }


        @Override
        public Schema getSchema() {
            throw new NotImplementedException("Method not available");
        }


        public InsertRecordsJsonRequest() {
        }
    }


    /**
     * An exception that occurred during the submission of a request to GPUdb.
     */
    public static final class SubmitException extends GPUdbException {
        private static final long serialVersionUID = 1L;

        private final URL url;
        private transient IndexedRecord request;

        private transient String payload;
        private int requestSize;

        SubmitException(URL url, IndexedRecord request, int requestSize, String message) {
            super(message);
            this.url = url;
            this.request = request;
            this.requestSize = requestSize;
        }

        SubmitException(URL url, IndexedRecord request, int requestSize, String message, Throwable cause) {
            super(message, cause);
            this.url = url;
            this.request = request;
            this.requestSize = requestSize;
        }

        SubmitException(URL url, String payload, String message, Throwable cause) {
            super(message, cause);
            this.url = url;
            this.payload = payload;
        }

        SubmitException(URL url, IndexedRecord request, int requestSize, String message, boolean connectionFailure) {
            super(message, connectionFailure);
            this.url = url;
            this.request = request;
            this.requestSize = requestSize;
        }

        SubmitException(URL url, IndexedRecord request, int requestSize, String message, Throwable cause, boolean connectionFailure) {
            super(message, cause, connectionFailure);
            this.url = url;
            this.request = request;
            this.requestSize = requestSize;
        }

        SubmitException(URL url, String payload, String errorMsg) {
            super( errorMsg );
            this.url = url;
            this.payload = payload;
        }

        SubmitException(URL url, String errorMsg) {
            super( errorMsg );
            this.url = url;
        }


        /**
         * Gets the URL that the failed request was submitted to, or
         * {@code null} if multiple failover URLs all failed.
         *
         * @return  the URL
         */
        public URL getURL() {
            return this.url;
        }


        /**
         * Gets the failed request.
         *
         * @return  the request
         */
        public IndexedRecord getRequest() {
            return this.request;
        }


        /**
         * Gets the payload used in {@link #insertRecordsFromJson} requests.
         *
         * @return  the JSON payload
         */
        public String getPayload() {
            return this.payload;
        }


        /**
         * Gets the size in bytes of the encoded failed request, or -1 if the
         * request was not yet encoded at the time of failure.
         *
         * @return  the size of the encoded request
         */
        public int getRequestSize() {
            return this.requestSize;
        }
    }   // end class SubmitException


    /**
     * This class provides options to control JSON ingest using {@link BulkInserter}.
     * By default, for performance reasons {@link JsonOptions#VALIDATE_JSON} is set to
     * false.
     * <p>
     * Compression of JSON payloads is not implemented yet.  The compression
     * setting is accepted, and defaults to {@link JsonOptions#COMPRESSION_ON},
     * but has no effect:  JSON requests are always sent uncompressed.
     */
    public static final class JsonOptions {

        public static final boolean VALIDATE_JSON = false;

        /**
         * The default compression setting.  Compression of JSON payloads is
         * not implemented yet, so this setting has no effect.
         */
        public static final boolean COMPRESSION_ON = true;

        private final boolean validateJson;
        private final boolean compressionOn;

        /**
         * This method returns an instance of {@link JsonOptions} with default values.
         * @return - a new instance of {@link JsonOptions} class
         */
        public static JsonOptions defaultOptions() {
            return new JsonOptions();
        }


        /**
         * Default constructor
         */
        public JsonOptions() {
            this.validateJson = VALIDATE_JSON;
            this.compressionOn = COMPRESSION_ON;
        }


        /**
         * Creates JSON options with the given settings.
         *
         * @param validateJson   whether {@link BulkInserter} validates each JSON
         *                       record before queuing it for insertion
         * @param compressionOn  whether to compress JSON payloads; compression
         *                       of JSON payloads is not implemented yet, so this
         *                       has no effect
         */
        public JsonOptions(boolean validateJson, boolean compressionOn) {
            this.validateJson = validateJson;
            this.compressionOn = compressionOn;
        }


        public boolean isValidateJson() {
            return this.validateJson;
        }


        /**
         * Returns the compression setting.  Compression of JSON payloads is not
         * implemented yet, so this setting has no effect.
         *
         * @return  the compression setting given at construction
         */
        public boolean isCompressionOn() {
            return this.compressionOn;
        }


        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (o == null || getClass() != o.getClass()) return false;
            JsonOptions that = (JsonOptions) o;
            return isValidateJson() == that.isValidateJson() && isCompressionOn() == that.isCompressionOn();
        }


        @Override
        public int hashCode() {
            return Objects.hash(isValidateJson(), isCompressionOn());
        }


        @Override
        public String toString() {
            return "JsonOptions{" +
                    "validateJson=" + this.validateJson +
                    ", compressionOn=" + this.compressionOn +
                    '}';
        }
    }


    public static final class FailbackOptions {

        public static final long POLLING_INTERVAL = DEFAULT_FAILBACK_POLLING_INTERVAL;
        
        public final long pollingInterval;

        public static FailbackOptions defaultOptions() {
            return new FailbackOptions();
        }


        public FailbackOptions() {
            this.pollingInterval = POLLING_INTERVAL;
        }


        public FailbackOptions(long pollingInterval) {
            this.pollingInterval = pollingInterval;
        }


        @Override
        public String toString() {
            return "FailbackOptions [pollingInterval=" + this.pollingInterval + "]";
        }


        public long getPollingInterval() {
            return this.pollingInterval;
        }

        
    }


    /**
     * A special exception indicating the server is shutting down
     */
    public static class GPUdbExitException extends GPUdbException {
        private static final long serialVersionUID = 1L;

        private final RetryRules.Resend resend;

        /**
         * Creates a new {@link GPUdbExitException} with the specified message.
         *
         * @param message  the message
         */
        public GPUdbExitException(String message) {
            super(message);
            this.resend = RetryRules.Resend.NEVER;
        }


        /**
         * Creates a new {@link GPUdbExitException} with the specified message and
         * cause.
         *
         * @param message  the message
         * @param cause    the cause
         */
        public GPUdbExitException(String message, Throwable cause) {
            super(message, cause);
            this.resend = RetryRules.Resend.NEVER;
        }


        /**
         * Creates a new {@link GPUdbExitException} with the specified message and
         * cause, marked with whether it may be re-sent to the same server.
         *
         * @param message  the message
         * @param cause    the cause, or {@code null}
         * @param resend  whether the request may be re-sent to the same server,
         *        as {@link RetryRules} decides
         */
        GPUdbExitException(String message, Throwable cause, RetryRules.Resend resend) {
            super(message, cause);
            this.resend = resend;
        }


        /**
         * Whether the request that failed may be re-sent to the same server,
         * as decided where the failure was raised.
         *
         * @return  whether it may be re-sent
         */
        RetryRules.Resend getResend() {
            return this.resend;
        }
    }


    public static final class GPUdbHAUnavailableException extends GPUdbException {
        private static final long serialVersionUID = 1L;

        /**
         * Creates a new {@link GPUdbHAUnavailableException} with the specified message.
         *
         * @param message  the message
         */
        public GPUdbHAUnavailableException(String message) {
            super(message);
        }


        /**
         * Creates a new {@link GPUdbHAUnavailableException} with the specified message and
         * cause.
         *
         * @param message  the message
         * @param cause    the cause
         */
        public GPUdbHAUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }


    public static final class GPUdbFailoverDisabledException extends GPUdbException {
        private static final long serialVersionUID = 1L;

        /**
         * Creates a new {@link GPUdbFailoverDisabledException} with the specified message.
         *
         * @param message  the message
         */
        public GPUdbFailoverDisabledException(String message) {
            super(message);
        }


        /**
         * Creates a new {@link GPUdbFailoverDisabledException} with the specified message and
         * cause.
         *
         * @param message  the message
         * @param cause    the cause
         */
        public GPUdbFailoverDisabledException(String message, Throwable cause) {
            super(message, cause);
        }
    }


    public static final class GPUdbHostnameRegexFailureException extends GPUdbException {
        private static final long serialVersionUID = 1L;

        /**
         * Creates a new {@link GPUdbHostnameRegexFailureException} with the specified message.
         *
         * @param message  the message
         */
        public GPUdbHostnameRegexFailureException(String message) {
            super(message);
        }


        /**
         * Creates a new {@link GPUdbHostnameRegexFailureException} with the specified message and
         * cause.
         *
         * @param message  the message
         * @param cause    the cause
         */
        public GPUdbHostnameRegexFailureException(String message, Throwable cause) {
            super(message, cause);
        }
    }


    /**
     * Indicates that there is an authorization-related problem occurred.
     */
    public static class GPUdbUnauthorizedAccessException extends GPUdbException {
        private static final long serialVersionUID = 1L;

        /**
         * Creates a new {@link GPUdbUnauthorizedAccessException} with the
         * specified message.
         *
         * @param message  the message
         */
        public GPUdbUnauthorizedAccessException(String message) {
            super(message);
        }


        /**
         * Creates a new {@link GPUdbUnauthorizedAccessException} with the
         * specified message and cause.
         *
         * @param message  the message
         * @param cause    the cause
         */
        public GPUdbUnauthorizedAccessException(String message, Throwable cause) {
            super(message, cause);
        }
    }


    /**
     * A enumeration of high-availability (inter-cluster) failover order.
     */
    public enum HAFailoverOrder {
        // Randomly choose the next cluster to failover to.  This is the
        // default behavior
        RANDOM,
        // Select the clusters in the order listed by the user (or returned
        // by the server when performing auto-discovery)
        SEQUENTIAL;
    }


    /**
     * A enumeration of high-availability synchronicity override modes.
     */
    public enum HASynchronicityMode {
        /* No override; defer to the HA process for synchronizing
         * endpoints (which has different logic for different endpoints)
         */
        DEFAULT( "default" ),
        /* Do not replicate the endpoint calls
         */
        NONE( "REPL_NONE" ),
        /* Executes the query locally, sends an http request directly to each
         * cluster, sequentially, and returns the response
         */
        SYNCHRONOUS( "REPL_SYNC" ),
        /* Sends a http request directly to each cluster, executes the query locally, 
         * and waits for the response from each cluster
         */
        SYNCHRONOUS_PARALLEL( "REPL_SYNC_PARALLEL" ),
        /* Executes the query locally, queues a request to RMQ for each cluster,
         * and returns to the user
         */
        ASYNCHRONOUS( "REPL_ASYNC" ),
        /* Queues a request to RMQ for each cluster, executes the query locally,
         * and returns to the user
         */
        ASYNCHRONOUS_PARALLEL( "REPL_ASYNC_PARALLEL" );

        private String syncMode;

        HASynchronicityMode( String syncMode ) {
            this.syncMode = syncMode;
        }


        public String getMode() {
            return this.syncMode;
        }

        /*
         * Convert the given HA sync mode text into an enumeration constant
         * 
         * @param value the HA sync mode text to look up
         * @return the matching HA sync mode enumeration constant
         */
        public static HASynchronicityMode fromValue(String value) {
            if (value == null)
                return null;

            String upperValue = value.toUpperCase();
            String upperValuePlus = "REPL_" + upperValue;

            for (HASynchronicityMode haMode : HASynchronicityMode.values())
                if (haMode.syncMode.equals(upperValue) || haMode.name().equals(upperValue) || haMode.syncMode.equals(upperValuePlus))
                    return haMode;

            return null;
        }


        public static Vector<String> getValuesAsVector() {
            Vector<String> values = new Vector<>();
            for (HASynchronicityMode mode : HASynchronicityMode.values()) {
                values.add(mode.getMode());
            }
            return values;
        }


        public static String getModeByEnum(HASynchronicityMode mode) {
            return mode != null ? mode.getMode() : null;
        }
    
    }


    /**
     * Pass-through OutputStream that counts the number of bytes written to it
     * (for diagnostic purposes).
     */
    @SuppressWarnings("unused")
    private static final class CountingOutputStream extends OutputStream {
        private final OutputStream outputStream;
        private int byteCount = 0;

        public CountingOutputStream(OutputStream outputStream) {
            this.outputStream = outputStream;
        }


        public int getByteCount() {
            return this.byteCount;
        }


        @Override
        public void close() throws IOException {
            this.outputStream.close();
        }


        @Override
        public void flush() throws IOException {
            this.outputStream.flush();
        }


        @Override
        public void write(byte[] b) throws IOException {
            this.outputStream.write(b);
            this.byteCount += b.length;
        }


        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            this.outputStream.write(b, off, len);
            this.byteCount += len;
        }


        @Override
        public void write(int b) throws IOException {
            this.outputStream.write(b);
            this.byteCount++;
        }
    } // end class CountingOutputStream


    /**
     * Gets the version and build number of the GPUdb Java API.
     *
     * @return  the version number
     */
    public static String getApiVersion() {
        return getApiVersion(true);
    }


    /**
     * Returns the API's release version (MAJOR.MINOR.REVISION.ABI).  The build
     * number can optionally be appended to the version.
     */
    private static String getApiVersion(boolean includeBuildNumber) {
        try (InputStream stream = GPUdbBase.class.getResourceAsStream("/gpudb-api-build.properties")) {

            if (stream != null) {
                Properties properties = new Properties();
                properties.load(stream);

                if (includeBuildNumber)
                    return properties.getProperty("version") + "-" + properties.getProperty("buildNumber");

                return properties.getProperty("version");
            }
        } catch (IOException ex) {
        }

        return "unknown";
    }


    /**
     * Gets the API's release version (MAJOR.MINOR.REVISION.ABI) if it is set
     * appropriate for use in an HTTP header.
     */
    private static String getApiVersionHeader() {
        String version = getApiVersion(false);
        if (version != null && !version.isEmpty() && !version.startsWith("$"))
            return version;

        return "unknown";
    }


    /**
     * Sanitizes a string for use as a product token in the
     * {@code X-Kinetica-Client} header by replacing any character that is not
     * in the RFC 7230 {@code tchar} set with an underscore.
     */
    private static String sanitizeHeaderToken(String value) {
        if (value == null || value.isEmpty()) {
            return "unknown";
        }
        return value.replaceAll("[^A-Za-z0-9!#$%&'*+.^_`|~-]", "_");
    }


    /**
     * Builds the value of the {@code X-Kinetica-Client} header sent with
     * every request, by which the client program and this API identify
     * themselves to the server.  It is written as an HTTP {@code User-Agent}
     * value is; the base format is:
     * <pre>
     *   kinetica-api-java/&lt;api-version&gt; (Java/&lt;java-version&gt;; &lt;os-name&gt;/&lt;os-version&gt;; &lt;os-arch&gt;)
     * </pre>
     * If a client program has registered identifying info via
     * {@link Options#setClientInfo(String, String)}, it is prepended as the
     * leading product token, following the convention used by browsers and
     * other HTTP user agents where the primary agent is listed first and the
     * underlying libraries follow:
     * <pre>
     *   MyApp/1.0 kinetica-api-java/7.2.3.18 (Java/11.0.1; Linux/5.15.0; amd64)
     * </pre>
     */
    protected String buildClientHeader() {
        String apiVersion = sanitizeHeaderToken(getApiVersionHeader());
        String javaVersion = System.getProperty("java.version", "unknown");
        String osName = System.getProperty("os.name", "unknown");
        String osVersion = System.getProperty("os.version", "unknown");
        String osArch = System.getProperty("os.arch", "unknown");

        StringBuilder sb = new StringBuilder();

        if (this.clientName != null && !this.clientName.isEmpty()) {
            sb.append(sanitizeHeaderToken(this.clientName));
            if (this.clientVersion != null && !this.clientVersion.isEmpty()) {
                sb.append('/').append(sanitizeHeaderToken(this.clientVersion));
            }
            sb.append(' ');
        }

        sb.append(USER_AGENT_PROGRAM_NAME).append('/').append(apiVersion)
                .append(" (Java/").append(javaVersion)
                .append("; ").append(osName).append('/').append(osVersion)
                .append("; ").append(osArch).append(')');

        return sb.toString();
    }


    /**
     * Builds the value of the {@code X-Kinetica-Client} header.  Use
     * {@link #buildClientHeader()}; the header that value is sent in is no
     * longer {@code User-Agent}.
     *
     * @deprecated  since 7.2.3.33; use {@link #buildClientHeader()}
     */
    @Deprecated(since = "7.2.3.33", forRemoval = true)
    protected String buildUserAgent() {
        return buildClientHeader();
    }


    /**
     * Returns the {@code X-Kinetica-Client} header value currently sent with
     * each request from this client, by which the client program and this
     * API identify themselves to the server.
     *
     * @return the client header value
     */
    public String getClientHeader() {
        return this.httpHeaders.get(HEADER_CLIENT);
    }


    /**
     * Returns the value by which this client identifies itself to the
     * server.  It is sent in the {@code X-Kinetica-Client} header, not in
     * {@code User-Agent}; use {@link #getClientHeader()}.
     *
     * @return the client header value
     *
     * @deprecated  since 7.2.3.33; use {@link #getClientHeader()}
     */
    @Deprecated(since = "7.2.3.33", forRemoval = true)
    public String getUserAgent() {
        return getClientHeader();
    }


    /**
     * Returns the client program name (the name portion of the leading product
     * token of the {@code X-Kinetica-Client} header), or {@code null} if none
     * has been set.  Set via {@link Options#setClientInfo(String, String)} prior
     * to constructing the client.
     *
     * @return the client name, or {@code null}
     *
     * @see Options#setClientInfo(String, String)
     */
    public String getClientName() {
        return this.clientName;
    }


    /**
     * Returns the client program version (the version portion of the leading
     * product token of the {@code X-Kinetica-Client} header), or {@code null}
     * if none has been set.  Set via
     * {@link Options#setClientInfo(String, String)} prior to constructing
     * the client.
     *
     * @return the client version, or {@code null}
     *
     * @see Options#setClientInfo(String, String)
     */
    public String getClientVersion() {
        return this.clientVersion;
    }


    static URL appendPathToURL(URL url, String path) throws MalformedURLException {
        String newPath = url.getPath();

        if (newPath.endsWith("/")) {
            newPath += path.substring(1);
        } else {
            newPath += path;
        }

        return new URL(url.getProtocol(), url.getHost(), url.getPort(), newPath);
    }

    // Parameter Helpers

    /**
     * A utility method for creating a list of objects inline.
     * Can be used with certain GPUdb requests for specifying lists of strings
     * or other objects.
     *
     * @param <T>     the type of objects in the list
     * @param values  the objects to be added to the list
     * @return        the list
     */
    @SafeVarargs
    public static <T> List<T> list(T... values) {
        return Arrays.asList(values);
    }


    /**
     * A utility method for creating a map of
     * strings to strings} inline. Can be used with certain GPUdb requests for
     * specifying additional named parameters. An even number of string values
     * must be specified; the first in each pair is the key for a map entry,
     * and the second is the value.
     *
     * @param values  an even number of string values
     * @return        the map
     *
     * @throws IllegalArgumentException if an odd number of values is specified
     */
    public static Map<String, String> options(String... values) {
        if (values.length % 2 != 0) {
            throw new IllegalArgumentException("Missing value for last key.");
        }

        LinkedHashMap<String, String> result = new LinkedHashMap<>();

        for (int i = 0; i < values.length; i += 2) {
            result.put(values[i], values[i + 1]);
        }

        return result;
    }

    // Constants

    /**
     * Constant used with certain requests to indicate that the maximum allowed
     * number of results should be returned.
     */
    public static final long END_OF_SET = -9999;
    static final String DB_OFFLINE_ERROR_MESSAGE            = "Kinetica is offline";
    static final String DB_CONNECTION_RESET_ERROR_MESSAGE   = "Connection reset";
    static final String DB_CONNECTION_REFUSED_ERROR_MESSAGE = "Connection refused";
    static final String DB_EXITING_ERROR_MESSAGE            = "Kinetica is exiting";
    static final String DB_SHUTTING_DOWN_ERROR_MESSAGE      = "System shutting down";
    static final String DB_DRAINING_HAQ_ERROR_MESSAGE       = "Unavailable: Draining HA queue";
    static final String DB_SYSTEM_LIMITED_ERROR_MESSAGE     = "system-limited-fatal";
    static final String DB_EOF_FROM_SERVER_ERROR_MESSAGE    = "Unexpected end of file from server";
    static final String DB_QP_DOWN_ERROR_MESSAGE            = "Query planner is not running";
    static final String DB_STARTING_UP_ERROR_MESSAGE        = "Kinetica is starting up";
    static final String DB_RANK_DOWN_ERROR_MESSAGE          = "Kinetica is currently unable to process this message";
    static final String DB_ADMIN_ONLY_ERROR_MESSAGE         = "Kinetica is restricted to admin users only";

    // Endpoints
    private static final String ENDPOINT_SHOW_SYSTEM_STATUS     = "/show/system/status";
    static final String ENDPOINT_SHOW_SYSTEM_PROPERTIES = "/show/system/properties";

    // Constants used in endpoint responses
    private static final String SHOW_SYSTEM_STATUS_RESPONSE_SYSTEM  = "system";
    private static final String SHOW_SYSTEM_STATUS_RESPONSE_STATUS  = "status";
    private static final String SHOW_SYSTEM_STATUS_RESPONSE_RUNNING = "running";


    // Keys of the 'info' map returned with an endpoint response.  Shared with
    // the multi-head classes in this package.
    /**
     * Key of the response 'info' entry that tells the client the server routed
     * the request's data somewhere other than where the client's shard mapping
     * said it should go--i.e. shard re-balancing is under way and the client's
     * mapping is stale.  The value is the string {@code "true"} when set.
     */
    protected static final String RESPONSE_INFO_DATA_REROUTED = "data_rerouted";

    // Internally used headers (make sure to add them to PROTECTED_HEADERS)
    protected static final String HEADER_HA_SYNC_MODE  = "X-Kinetica-Group";
    protected static final String HEADER_AUTHORIZATION = "Authorization";
    protected static final String HEADER_CONTENT_TYPE  = "Content-type";
    protected static final String HEADER_CLIENT        = "X-Kinetica-Client";
    protected static final String HEADER_SESSION       = "X-Kinetica-Session";

    /**
     * The API no longer sets this header; it identifies itself in
     * {@link #HEADER_CLIENT}.  The HTTP client's own {@code User-Agent} is
     * sent, and a caller may set the header as any other.
     *
     * @deprecated  since 7.2.3.33; use {@link #HEADER_CLIENT}
     */
    @Deprecated(since = "7.2.3.33", forRemoval = true)
    protected static final String HEADER_USER_AGENT    = "User-Agent";

    // Headers that are read-only once the connection has been created
    protected static final String[] PROTECTED_HEADERS = new String[]{
        HEADER_HA_SYNC_MODE,
        HEADER_AUTHORIZATION,
        HEADER_CONTENT_TYPE,
        HEADER_CLIENT,
        HEADER_SESSION
    };

    /**
     * Key in a response's {@code info} map that the server sets to
     * {@code "true"} once this connection's session owns objects (SQL
     * {@code #name} temp tables) that {@link #close()} must drop.
     */
    protected static final String RESPONSE_INFO_SESSION_ID_USED = "session_id_used";

    /** Drops the sessions of connections that are collected without being closed. */
    private static final java.lang.ref.Cleaner SESSION_CLEANER = java.lang.ref.Cleaner.create();

    /**
     * The program name by which this API identifies itself in the
     * {@code X-Kinetica-Client} HTTP header sent with every request.
     */
    public static final String USER_AGENT_PROGRAM_NAME = "kinetica-api-java";

    protected static final String SslErrorMessageFormat = "<%s>.  To fix, either:\n" +
            "* Specify a trust store containing the server's certificate or a CA cert in the server's certificate path\n" +
            "* Skip the certificate check using the bypassSslCertCheck option\n" +
            "  Examples:  https://docs.kinetica.com/content/api/concepts/#https-without-certificate-validation";

    // Internal classes
    // ----------------

    /**
     * What one capability probe established about one cluster: its worker rank
     * addresses and whether multi-head is usable there.
     *
     * <p><b>Immutable, and replaced rather than edited.</b>
     *
     * <p><b>Its identity is the change signal.</b>  Multi-head objects decide
     * whether to rebuild by comparing the snapshot they last built from against
     * the current one, by reference.  That works only because a probe publishes
     * a <i>new</i> instance: while these facts were edited in place, a cluster
     * left and returned to was indistinguishable from one never left, so an
     * object that sat out the excursion kept routing to pre-excursion
     * addresses.
     *
     * <p><b>So never share an instance between clusters</b> -- not even an
     * empty one for the not-yet-probed case.  Each {@link ClusterAddressInfo}
     * constructs its own, because a shared instance would make two different
     * clusters compare as no change at all.
     */
    static final class MultiHeadSnapshot {
        private final List<URL> workerRankUrls;
        private final boolean   multiHeadAvailable;
        // Whether a probe established this answer.  A list no probe established
        // is never kept as known good across a read the next probe cannot make.
        private final boolean   probed;

        MultiHeadSnapshot( List<URL> workerRankUrls, boolean multiHeadAvailable ) {
            this( workerRankUrls, multiHeadAvailable, false );
        }

        MultiHeadSnapshot( List<URL> workerRankUrls, boolean multiHeadAvailable, boolean probed ) {
            this.workerRankUrls     = workerRankUrls;
            this.multiHeadAvailable = multiHeadAvailable;
            this.probed             = probed;
        }

        List<URL> getWorkerRankUrls()  { return this.workerRankUrls; }
        boolean   isMultiHeadAvailable() { return this.multiHeadAvailable; }
        boolean   isProbed()             { return this.probed; }
    }


    /**
     * Helper class which contains all possible address related information
     * for a given Kinetica cluster.  Used to keep track of the multiple
     * Kinetica clusters' addresses.
     */
    public static class ClusterAddressInfo {
        // Members
        private URL                activeHeadNodeUrl;
        private Map<String,String> systemProperties;
        // The multi-head addresses and capability verdict, as one value; see
        // MultiHeadSnapshot.  Volatile because it is written by
        // probeCurrentClusterMultiHead() and read by every multi-head object on
        // other threads with no lock in common.
        private volatile MultiHeadSnapshot multiHeadSnapshot;
        // Whether this cluster still owes a capability probe for the current
        // visit to it; see isProbeOwed()
        private volatile boolean   probeOwed = true;
        private Set<String>        hostNames;  // could have IPs, too
        private URL                hostManagerUrl;
        private boolean            isPrimaryCluster = false;
        private String             haStatus;  // The HA drained status (e.g., "drained", "draining", "not_drained")
        // Whether the cluster was recorded without its properties -- they could
        // not be read, or its record could not be built from them -- so the
        // connection does not start on it until a visit's probe completes it
        private volatile boolean   propertiesUnread = false;


        // Constructors
        // ------------

        /**
         * Constructor for an active cluster
         */
        protected ClusterAddressInfo( URL activeHeadNodeUrl,
                                      Map<String,String> systemProperties,
                                      List<URL> workerRankUrls,
                                      Set<String> hostNames,
                                      URL hostManagerUrl) {
            this.activeHeadNodeUrl = activeHeadNodeUrl;
            this.systemProperties  = systemProperties;
            this.multiHeadSnapshot = new MultiHeadSnapshot( workerRankUrls, true );
            this.hostNames         = hostNames;
            this.hostManagerUrl    = hostManagerUrl;

            // Ensure that all the known ranks' hostnames are also accounted for
            updateHostnamesBasedOnRankUrls();
        }


        /**
         * @deprecated
         * Constructor for an active cluster
         */
        @Deprecated(since = "7.1.9", forRemoval = true)
        protected ClusterAddressInfo( URL activeHeadNodeUrl,
                                      List<URL> workerRankUrls,
                                      Set<String> hostNames,
                                      URL hostManagerUrl,
                                      boolean isPrimaryCluster) {
            this.activeHeadNodeUrl = activeHeadNodeUrl;
            this.systemProperties  = new HashMap<>();
            this.multiHeadSnapshot = new MultiHeadSnapshot( workerRankUrls, true );
            this.hostNames         = hostNames;
            this.hostManagerUrl    = hostManagerUrl;
            this.isPrimaryCluster  = isPrimaryCluster;

            // Ensure that all the known ranks' hostnames are also accounted for
            updateHostnamesBasedOnRankUrls();
        }


        /**
         * @deprecated
         * Constructor for intra-cluster failover-enabled systems
         */
        @Deprecated(since = "7.1.9", forRemoval = true)
        protected ClusterAddressInfo( URL activeHeadNodeUrl,
                        List<URL> workerRankUrls,
                        Set<String> hostNames,
                        URL hostManagerUrl,
                        boolean isPrimaryCluster,
                        boolean isIntraClusterFailoverEnabled ) {
            this(activeHeadNodeUrl, workerRankUrls, hostNames, hostManagerUrl, isPrimaryCluster);
        }

        /// As close to a default constructor as we can get...
        protected ClusterAddressInfo( URL activeHeadNodeUrl ) throws GPUdbException {
            this(activeHeadNodeUrl, DEFAULT_HOST_MANAGER_PORT);
        }


        // Allow a host manager port along with the active URL
        protected ClusterAddressInfo( URL activeHeadNodeUrl,
                                      int hostManagerPort ) throws GPUdbException {
            this.activeHeadNodeUrl = activeHeadNodeUrl;

            // Set default values for the rest of the members
            this.systemProperties  = new HashMap<>();
            // No addresses, and therefore no claim to multi-head.  This
            // constructor is the bare one -- used for a cluster that was down at
            // discovery, whose properties lookup failed, or that was built with
            // auto-discovery off -- so nothing is known about its workers.  The
            // first probe sets the real answer; until then this is the honest one.
            // Not degraded until a probe says so:  absent is not evidence
            this.multiHeadSnapshot = new MultiHeadSnapshot( new ArrayList<>(), true );
            this.hostNames         = new HashSet<>();

            // Create a host manager URL with the given port for host managers
            try {
                if ( !activeHeadNodeUrl.getPath().isEmpty() ) {
                    // Behind httpd the host manager is proxied on the head
                    // node's OWN port, beside it in the path -- the host manager
                    // port is not involved.
                    //
                    // Httpd is inferred from the path alone here, where the
                    // discovery path also consults conf.enable_httpd_proxy.
                    this.hostManagerUrl = new URL(
                            activeHeadNodeUrl.getProtocol(),
                            activeHeadNodeUrl.getHost(),
                            activeHeadNodeUrl.getPort(),
                            AddressResolution.hostManagerPathFor( activeHeadNodeUrl )
                    );
                } else {
                    // The host manager URL shouldn't use any path and
                    // use the host manager port
                    this.hostManagerUrl = new URL(
                            activeHeadNodeUrl.getProtocol(),
                            activeHeadNodeUrl.getHost(),
                            hostManagerPort,
                            ""
                    );
                }
            } catch ( MalformedURLException ex ) {
                throw new GPUdbException( "Error creating the host manager URL: " + ex.getMessage(), ex );
            }

            GPUdbLogger.debug_with_info( "Created host manager URL: " + this.hostManagerUrl );

            // Ensure that all the known ranks' hostnames are also accounted for
            updateHostnamesBasedOnRankUrls();
        }


        // Getters
        // -------
        public URL getActiveHeadNodeUrl() {
            return this.activeHeadNodeUrl;
        }


        public Map<String,String> getSystemProperties() {
            return this.systemProperties;
        }


        /**
         * Gets the URLs of the cluster's worker ranks, indexed such that entry
         * {@code i} is rank {@code i + 1}; the head rank is not included.
         *
         * <p>A rank that has been removed from the cluster keeps its slot in
         * this list, as {@code null}.  That slot is load-bearing: the worker
         * indices produced by the server's shard routing table are rank
         * numbers, so dropping it would shift every rank above the removed one
         * and silently misroute sharded records.  Code that walks this list
         * must skip {@code null} entries rather than dereference them.
         *
         * <p>Empty for a cluster the connection has not yet used:  the list is
         * established by the check the connection makes when it arrives at
         * the cluster, never at discovery, and is established afresh at each
         * arrival, since the topology may have changed since the last.
         *
         * @return  the worker rank URLs, with a {@code null} at the slot of
         *          every removed rank
         */
        public List<URL> getWorkerRankUrls() {
            return this.multiHeadSnapshot.getWorkerRankUrls();
        }


        /**
         * Gets the multi-head addresses and capability verdict as one value,
         * for change detection by reference.
         */
        MultiHeadSnapshot getMultiHeadSnapshot() {
            return this.multiHeadSnapshot;
        }


        /** Sets the multi-head addresses and capability verdict as one value,
         * for change detection by reference.
         */
        void setMultiHeadSnapshot( MultiHeadSnapshot value ) {
            this.multiHeadSnapshot = value;
        }


        public Set<String> getHostNames() {
            return this.hostNames;
        }


        public URL getHostManagerUrl() {
            return this.hostManagerUrl;
        }


        @Deprecated(since = "7.2.2", forRemoval = true)
        public boolean getIsPrimaryCluster() {
            return this.isPrimaryCluster;
        }


        /**
         * Whether multi-head operations are available on <i>this</i> cluster
         * from <i>this</i> client.
         *
         * <p>Distinct from the {@code disableAutoDiscovery} option, which
         * records what the user asked for and applies to the whole HA ring.
         * This records what was actually observed for one cluster: a cluster
         * whose worker addresses this client cannot reach is usable through
         * its head node, and that loss of capability belongs to the cluster,
         * not to the connection.
         *
         * @return  whether multi-head is available on this cluster
         */
        public boolean isMultiHeadAvailable() {
            return this.multiHeadSnapshot.isMultiHeadAvailable();
        }


        public ClusterAddressInfo setMultiHeadAvailable( boolean value ) {
            // See setWorkerRankUrls(List) on why the probe uses neither setter.
            this.multiHeadSnapshot = new MultiHeadSnapshot( this.multiHeadSnapshot.getWorkerRankUrls(), value );
            return this;
        }


        /**
         * Whether this cluster still owes a capability probe for the client's
         * current visit to it.
         *
         * <p>Set when the connection arrives on the cluster and cleared by the
         * probe that runs for that arrival.
         *
         * <p>It exists because the probe runs <i>outside</i>
         * {@code urlLock} -- it must, or it would invert the lock order and
         * deadlock -- so a thread that piggybacked on someone else's switch can
         * return and ask for addresses before that switch's probe has published
         * any.  Without this marker such a thread reads whatever the last visit
         * to this cluster left behind, and, because the probe mutates this
         * object rather than replacing it, nothing downstream ever notices.
         */
        boolean isProbeOwed() {
            return this.probeOwed;
        }

        void setProbeOwed( boolean value ) {
            this.probeOwed = value;
        }

        /**
         * Whether the cluster was recorded without its properties:  it
         * answered the status check, but its properties could not be read or
         * its record could not be built from them.  Such a cluster stays in
         * the ring, the connection does not start on it, and its properties
         * are read again when a fail-over lands on it.
         *
         * @return  whether the record was made without the cluster's properties
         */
        public boolean isPropertiesUnread() {
            return this.propertiesUnread;
        }

        ClusterAddressInfo setPropertiesUnread( boolean value ) {
            this.propertiesUnread = value;
            return this;
        }


        /**
         * @deprecated
         * Get whether intra-cluster failover is enabled
         */
        @Deprecated(since = "7.1.9", forRemoval = true)
        public static boolean getIsIntraClusterFailoverEnabled() {
            return false;
        }


        /**
         * Another getter for the primary cluster boolean flag for convenience.
         */
        public boolean isPrimaryCluster() {
            return this.isPrimaryCluster;
        }


        /**
         * Get the HA status (drained value) for this cluster.
         * @return The HA status string (e.g., "drained", "draining", "not_drained"), or null if not set
         */
        public String getHaStatus() {
            return this.haStatus;
        }


        /**
         * @deprecated
         * Get whether intra-cluster failover is enabled
         */
        @Deprecated(since = "7.1.9", forRemoval = true)
        public static boolean isIntraClusterFailoverEnabled() {
            return false;
        }

        // Setters
        // -------

        /**
         * Set the active head node URL.  Return this object to be able to
         * chain operations.
         */
        public ClusterAddressInfo setActiveHeadNodeUrl( URL value ) {
            this.activeHeadNodeUrl = value;
            return this;
        }


        /**
         * Set the system properties.  Return this object to be able to
         * chain operations.
         */
        public ClusterAddressInfo setSystemProperties( Map<String,String> value ) {
            this.systemProperties = value;
            return this;
        }


        /**
         * Set the worker rank URLs.  Return this object to be able to
         * chain operations.
         */
        public ClusterAddressInfo setWorkerRankUrls( List<URL> value ) {
            // Carries the current verdict onto a new snapshot.  Setting one
            // half at a time is why the probe does not use these setters: it
            // builds the pair and publishes it once.
            this.multiHeadSnapshot = new MultiHeadSnapshot( value, this.multiHeadSnapshot.isMultiHeadAvailable() );
            return this;
        }


        /**
         * Set the list of host names for all available machines (whether active
         * or passive).  Return this object to be able to chain operations.
         */
        public ClusterAddressInfo setHostNames( Set<String> value ) {
            this.hostNames = value;
            return this;
        }


        /**
         * Set the host manager URL.  Return this object to be able to
         * chain operations.
         */
        public ClusterAddressInfo setHostManagerUrl( URL value ) {
            this.hostManagerUrl = value;
            return this;
        }


        /**
         * Set whether this cluster is the primary one.  Return this object to
         * be able to chain operations.
         */
        public ClusterAddressInfo setIsPrimaryCluster( boolean value ) {
            this.isPrimaryCluster = value;
            return this;
        }


        /**
         * Set the HA status (drained value) for this cluster.
         * Return this object to be able to chain operations.
         * @param value The HA status string (e.g., "drained", "draining", "not_drained")
         */
        public ClusterAddressInfo setHaStatus( String value ) {
            this.haStatus = value;
            return this;
        }


        /**
         * @deprecated
         * Set whether this cluster has intra-cluster failover enabled.
         * Return this object to be able to chain operations.
         */
        @Deprecated(since = "7.1.9", forRemoval = true)
        public ClusterAddressInfo setIsIntraClusterFailoverEnabled( boolean value ) {
            return this;
        }


        // Private Helper Methods
        // ----------------------
        /**
         * Add the hostnames of the head and worker ranks URLs to the
         * list of hostnames if they are not already part of it.
         */
        private void updateHostnamesBasedOnRankUrls() {
            GPUdbLogger.debug_with_info( "Updating hostname list: " + this.hostNames );

            // Put the head rank's hostname in the saved hostnames (only if
            // it doesn't exist there already)
            if ( !doesClusterContainNode( this.activeHeadNodeUrl.getHost() ) ) {
                String headRankHostname = this.activeHeadNodeUrl.getHost();
                GPUdbLogger.debug_with_info( "Adding head rank's hostname to hostname list: " + headRankHostname );
                this.hostNames.add( headRankHostname );
            }

            // Put each worker rank's hostname in the saved hostnames (only if
            // it doesn't exist there already)
            for (URL workerRank : getWorkerRankUrls()) {
                // Skip the empty slot kept for a rank removed from the cluster
                if (workerRank == null) {
                    continue;
                }

                // Check if this worker rank's host is already accounted for
                if (!doesClusterContainNode(workerRank.getHost())) {
                    String workerRankHostname = workerRank.getHost();
                    GPUdbLogger.debug_with_info("Adding worker rank's hostname to hostname list: " + workerRankHostname);
                    // Add the worker rank's hostname to the list
                    this.hostNames.add(workerRankHostname);
                }
            }
        }


        // Convenience Methods
        // --------------------
        /**
         * Checks if the given hostname (or IP address) is part of this
         * cluster.
         *
         * @return true if this cluster contains a machine with the given
         *          hostname or IP address, false otherwise.
         */
        public boolean doesClusterContainNode( String hostName ) {
            GPUdbLogger.debug_with_info(String.format("Check for hostname %s in hostname list", hostName));
            for (String hostname_ : this.hostNames) {
                // We need to check for a string subset match since the
                // hostnames contain the protocol as well as the actual hostname
                // or IP address
                // try {
                    // URL tempUrl = new URL(hostname_);
                    if (hostname_.equals(hostName)) {
                        GPUdbLogger.debug_with_info(String.format("Found matching hostname %s in hostname list %s", hostName, this.hostNames));
                        return true;
                    }
                // } 
                // catch (MalformedURLException e) {
                //     GPUdbLogger.warn(String.format("Hostname %s is not a well formed URL", hostname_));
                // }
            }
            GPUdbLogger.debug_with_info( String.format("Hostname %s not found in hostname list %s", hostName, this.hostNames));
            return false; // found no match
        }

        // Overridden methods
        // ------------------
        @Override
        public boolean equals(Object obj) {
            if( obj == this ) {
                return true;
            }

            if( (obj == null) || (obj.getClass() != this.getClass()) ) {
                return false;
            }

            ClusterAddressInfo that = (ClusterAddressInfo)obj;

            return (
                    this.activeHeadNodeUrl.equals( that.activeHeadNodeUrl )
                    // The order of the worker ranks matter
                    && getWorkerRankUrls().equals( that.getWorkerRankUrls() )
                    // The order of the hostnames do NOT matter
                    && this.hostNames.equals( that.hostNames )
                    && (this.isPrimaryCluster == that.isPrimaryCluster)
            );
        }


        @Override
        public int hashCode() {
            int hashCode = 1;
            hashCode = (31 * hashCode) + this.activeHeadNodeUrl.hashCode();
            hashCode = (31 * hashCode) + getWorkerRankUrls().hashCode();
            hashCode = (31 * hashCode) + this.hostNames.hashCode();
            hashCode = (31 * hashCode) + this.hostManagerUrl.hashCode();
            // Java uses 1231 for true and 1237 for false for boolean hashcodes
            // https://docs.oracle.com/javase/7/docs/api/java/lang/Boolean.html#hashCode()
            hashCode = (31 * hashCode) + ( this.isPrimaryCluster ? 1231 : 1237 );
            return hashCode;
        }


        @Override
        public String toString() {

            return "{ activeHeadNodeUrl: " +
                    this.activeHeadNodeUrl.toString() +
                    ", workerRankUrls: " +
                    Arrays.toString(getWorkerRankUrls().toArray()) +
                    ", hostNames: " +
                    Arrays.toString(this.hostNames.toArray()) +
                    ", hostManagerUrl: " +
                    this.hostManagerUrl +
                    ", isPrimaryCluster: " + this.isPrimaryCluster +
                    " }";
        }
    }   // end class ClusterAddressInfo


    // Fields

    private List<ClusterAddressInfo> hostAddresses;
    private Options       options;
    private String        primaryUrlHostname = "";
    private final Object  urlLock;

    /**
     * Serializes {@link #probeCurrentClusterMultiHead()}.
     *
     * <p>Deliberately <b>not</b> {@code urlLock} and not the connection itself.
     * The probe does network I/O -- a system-properties query plus a health
     * check per rank -- and {@code selectNextCluster()} synchronizes on
     * {@code this}, so probing under either of those monitors would block
     * failover for the duration of that I/O.
     *
     * <p><b>What it serializes now.</b>  Multi-head objects no longer probe --
     * they ask, and the connection decides.  Two probers remain and can still
     * collide:
     *
     * <ul>
     *   <li>the thread that performed a switch, probing the cluster it landed
     *       on, against a thread that piggybacked on that switch and is waiting
     *       out the same arrival's probe in {@code awaitArrivalProbe()}; and</li>
     *   <li>two objects that each observed a shard version change, which is the
     *       one observation that legitimately makes each of them re-acquire.</li>
     * </ul>
     *
     * <p>In the first case the lock does deduplicate -- whichever thread arrives
     * second finds the arrival's marker already cleared and does no work.  In the
     * second it only serializes: both probes are warranted, and each runs.
     */
    private final Object  probeLock = new Object();
    private List<Integer> haUrlIndices;
    private int           currentClusterIndexPointer;
    // Volatile: incremented under urlLock, but read by getNumClusterSwitches()
    // with no lock at all -- every fail-over caller captures its baseline that
    // way before entering switchURL().  A stale baseline makes the piggyback
    // arithmetic wrong in both directions: too large and the caller is told the
    // ring is exhausted, too small and it believes it is the first to switch.
    private volatile int  numClusterSwitches;
    private String        username;
    private String        password;
    private String        oauthToken;
    private String        authorization;
    private Pattern       hostnameRegex;
    private boolean       useSnappy;
    private boolean       didSnappyCompressionSizeWarning;
    private boolean       bypassSslCertCheck;

    private String trustStoreFilePath;

    private String trustStorePassword;

    private boolean       disableFailover;
    private boolean       disableAutoDiscovery;
    /**
     * Whether discovery did not complete when the connection was made and is
     * owed:  the clusters were recorded as given, and the next probe of a
     * cluster acquires what discovery would have.  Not a demotion.
     */
    private volatile boolean discoveryOwed;
    private int           threadCount;
    private int           timeout;
    private int           maxRetries;
    private int           hostManagerPort;
    private long          initialConnectionAttemptTimeoutNS;
    private GPUdbVersion  serverVersion;
    private FailbackPollerService failbackPollerService;
    private ExecutorService     executor;
    private Map<String, String> httpHeaders;
    private String              clientName;
    private String              clientVersion;
    private HASynchronicityMode haSyncMode;
    private HAFailoverOrder     haFailoverOrder;
    private CloseableHttpClient httpClient;
    private CloseableHttpClient httpClientFastConnect;
    // The TLS settings both HTTP clients use, kept for the one request made
    // outside them, the liveness ping
    private SSLContext      sslContext;
    private HostnameVerifier hostnameVerifier;
    private ConcurrentHashMap<Class<?>, TypeObjectMap<?>> knownTypeObjectMaps;
    private ConcurrentHashMap<String, Object> knownTypes;

    // Session temp tables: every request carries this object's session id, so
    // the SQL #name temp tables it creates are its own.  A minted session is
    // dropped when this object is closed; a caller-supplied one is the caller's to drop.
    private String sessionId;
    private boolean ownsSession;
    private SessionCleanup sessionCleanup;
    private java.lang.ref.Cleaner.Cleanable sessionCleanable;
    private volatile boolean closed = false;


    // Constructors
    // ------------

    protected GPUdbBase(String url, Options options) throws GPUdbException {
        this.urlLock = new Object();

        // Initialize the logger before anything else.  This MUST be done
        // before any logging happens!
        GPUdbLogger.initializeLogger();

        if ( url == null ) {
            String errorMsg = ( "Must provide a non-null and non-empty string for the URL; given null" );
            GPUdbLogger.error( errorMsg );
            throw new GPUdbException( errorMsg );
        }

        List<URL> urls;
        try {
            // Not using an unmodifiable list because we'll have to update it
            // with the HA ring head node addresses
            urls = new ArrayList<>();

            // Split the string on commas, if any
            String[] url_strings = url.split(",");
            for (String url_string : url_strings) {
                urls.add(new URL(url_string));
            }
        } catch (MalformedURLException ex) {
            GPUdbLogger.error( ex.getMessage() );
            throw new GPUdbException(ex.getMessage(), ex);
        }

        init( urls, options );
    }


    protected GPUdbBase(URL url, Options options) throws GPUdbException {
        this.urlLock = new Object();

        // Initialize the logger before anything else.  This MUST be done
        // before any logging happens!
        GPUdbLogger.initializeLogger();

        if ( url == null ) {
            String errorMsg = "Must provide at least one URL; gave none!";
            GPUdbLogger.error( errorMsg );
            throw new GPUdbException( errorMsg );
        }

        // Not using an unmodifiable list because we'll have to update it
        // with the HA ring head node addresses
        init( list( url ), options );
    }


    protected GPUdbBase(List<URL> urls, Options options) throws GPUdbException {
        this.urlLock = new Object();

        // Initialize the logger before anything else.  This MUST be done
        // before any logging happens!
        GPUdbLogger.initializeLogger();

        if ( urls.isEmpty() ) {
            String errorMsg = "Must provide at least one URL; gave none!";
            GPUdbLogger.error( errorMsg );
            throw new GPUdbException( errorMsg );
        }

        init( urls, options );
    }


    /**
     * Construct the GPUdbBase object based on the given URLs and options. This is a helper method called from the
     * constructor of the {@link GPUdbBase} class.
     *
     * @param urls - List of URLs passes by the user.
     * @param optionList - An instance of the {@link GPUdbBase.Options} class.
     * @throws GPUdbException - thrown in a number of cases like:
     *                          1. Error raised by the method in processing the URLs
     *                          2. Error raised in case of any SSL related handling like mismatched certificate etc.
     */
    private void init(List<URL> urls, Options optionList) throws GPUdbException {
        String callerSessionId = optionList.getSessionId();
        this.ownsSession    = (callerSessionId == null) || callerSessionId.isEmpty();
        this.sessionId      = this.ownsSession ? UUID.randomUUID().toString() : callerSessionId;
        this.sessionCleanup = new SessionCleanup( this.sessionId );

        // Save the options object
        this.options  = optionList;

        // Save some parameters passed in via the options object
        this.username      = this.options.getUsername();
        this.password      = this.options.getPassword();
        this.oauthToken    = this.options.getOauthToken();
        this.hostnameRegex = this.options.getHostnameRegex();

        // The headers must be set before any call can be made
        this.httpHeaders = new HashMap<>();

        for (Map.Entry<String, String> entry : this.options.getHttpHeaders().entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                this.httpHeaders.put(entry.getKey(), entry.getValue());
            }
        }
        
        getAuthorizationFromHttpHeaders();
        this.authorization = createAuthorizationHeader();
        this.haSyncMode    = createHASyncModeHeader();

        // Remove the protected Http headers if any (which are in the array PROTECTED_HEADERS)
        removeProtectedHttpHeaders();

        // Install the client identification header.  Must happen AFTER
        // removeProtectedHttpHeaders(), since it is a protected header.
        this.clientName    = this.options.getClientName();
        this.clientVersion = this.options.getClientVersion();
        this.httpHeaders.put(HEADER_CLIENT, buildClientHeader());

        // Save various options
        this.useSnappy            = checkSnappy(this.options.getUseSnappy());
        this.disableFailover      = this.options.getDisableFailover();
        this.disableAutoDiscovery = this.options.getDisableAutoDiscovery();
        this.threadCount          = this.options.getThreadCount();
        this.executor             = this.options.getExecutor();
        this.timeout              = this.options.getTimeout();
        this.maxRetries           = this.options.getMaxRetries();
        this.hostManagerPort      = this.options.getHostManagerPort();
        this.haFailoverOrder      = this.options.getHAFailoverOrder();
        this.initialConnectionAttemptTimeoutNS = this.options.getInitialConnectionAttemptTimeout();

        GPUdbLogger.debug_with_info( "URLs: " + urls.toString());
        GPUdbLogger.debug_with_info( "Options: " + this.options.toString());

        // Convert the initial connection attempt timeout from milliseconds
        // to nanoseconds
        this.initialConnectionAttemptTimeoutNS = this.initialConnectionAttemptTimeoutNS * 1000000L;

        this.trustStoreFilePath = this.options.getTrustStoreFilePath() == null ? System.getProperty("javax.net.ssl.trustStore") : this.options.getTrustStoreFilePath();
        this.trustStorePassword = this.options.getTrustStorePassword() == null ? System.getProperty("javax.net.ssl.trustStorePassword") : this.options.getTrustStorePassword();

        // Handle SSL certificate verification bypass for HTTPS connections
        this.bypassSslCertCheck = this.options.getBypassSslCertCheck();

        if ( this.bypassSslCertCheck ) {
            GPUdbLogger.debug_with_info("Bypassing SSL certificate check for HTTPS connections");

            // This bypass works only for HTTPS connections
            try {
                X509TrustManagerBypass.install();
            } catch (GeneralSecurityException ex) {
                // Not doing anything about it since we're trying to bypass
                // to reduce distractions anyway
            }
        } else {
            GPUdbLogger.debug_with_info(String.format("Using %s trust store for HTTPS connections: ", this.trustStoreFilePath));
        }



        // Initialize the caches for table types
        this.knownTypeObjectMaps = new ConcurrentHashMap<>(16, 0.75f, 1);
        this.knownTypes = new ConcurrentHashMap<>(16, 0.75f, 1);

        // Set the default sync mode
        this.haSyncMode = HASynchronicityMode.DEFAULT;

        // Instantiate the list of HA URL indices around for easy URL picking
        this.haUrlIndices = new ArrayList<>();

        // We haven't switched to any cluster yet
        this.numClusterSwitches = 0;


        // Initiate the HttpClient object
        // ------------------------------
        // Get TCP keep-alive options, applied to every socket either client
        // opens through its socket configuration
        final boolean tcpKeepAlive = this.options.getTcpKeepAlive();
        final int tcpKeepIdle = this.options.getTcpKeepIdle();
        final int tcpKeepInterval = this.options.getTcpKeepInterval();
        final int tcpKeepCount = this.options.getTcpKeepCount();
        final boolean hasExtendedTcpOptions = (tcpKeepIdle > 0 || tcpKeepInterval > 0 || tcpKeepCount > 0);

        // Extended TCP keep-alive options only apply when tcpKeepAlive is enabled
        final boolean useTcpKeepaliveOptions = tcpKeepAlive && hasExtendedTcpOptions;

        // Warn if extended options are set but tcpKeepAlive is disabled (they will be ignored)
        if (!tcpKeepAlive && hasExtendedTcpOptions) {
            GPUdbLogger.warn("TCP keep-alive is disabled (tcpKeepAlive=false), but extended TCP keep-alive options are set. " +
                    "These options will be ignored: tcpKeepIdle=" + tcpKeepIdle +
                    ", tcpKeepInterval=" + tcpKeepInterval +
                    ", tcpKeepCount=" + tcpKeepCount +
                    ". To use extended options, set tcpKeepAlive=true.");
        }

        // The TLS settings for HTTPS connections:  the context that decides
        // which server certificates are trusted, and the check of the server's
        // host name.  By default, the certificates the JVM trusts and the
        // standard host name check.
        SSLContext sslContext = SSLContexts.createDefault();
        HostnameVerifier hostnameVerifier = HttpsSupport.getDefaultHostnameVerifier();
        boolean isDefaultTls = true;

        if ( this.bypassSslCertCheck ) {
            // Allow self-signed certificates, and disable hostname verification
            try {
                sslContext = SSLContextBuilder
                    .create()
                    .loadTrustMaterial( new TrustAllStrategy() )
                    .build();
                hostnameVerifier = NoopHostnameVerifier.INSTANCE;
                isDefaultTls = false;
            } catch (NoSuchAlgorithmException | KeyStoreException | KeyManagementException ex) {
            }
        }

        // If 'trustStoreFilePath' and 'trustStorePassword' are both set, use
        // that trust store unless 'bypassSslCertCheck' is set to 'true'.
        if( (this.trustStoreFilePath != null && !this.trustStoreFilePath.isEmpty())
            && (this.trustStorePassword != null && !this.trustStorePassword.isEmpty()) && !this.bypassSslCertCheck) {

            TrustStrategy acceptingTrustStrategy = (chain, authType) -> {
                KeyStore trustStore;
                try {
                    trustStore = KeyStore.getInstance(KeyStore.getDefaultType());
                } catch (KeyStoreException e) {
                    String errorMessage = String.format(SslErrorMessageFormat, e.getMessage());
                    GPUdbLogger.error( errorMessage );
                    return false;
                }
                try (FileInputStream truststoreInputStream = new FileInputStream(this.trustStoreFilePath)) {
                    try {
                        trustStore.load(truststoreInputStream, this.trustStorePassword.toCharArray());
                    } catch (IOException | NoSuchAlgorithmException | CertificateException e) {
                        String errorMessage = String.format(SslErrorMessageFormat, e.getMessage());
                        GPUdbLogger.error( errorMessage );
                        return false;
                    }
                } catch (IOException e) {
                    GPUdbLogger.error( e.getMessage() );
                    return false;
                }

                Certificate certificate;
                // Enumerate the certificates in the truststore
                try {
                    ArrayList<String> trustStoreAliasList = Collections.list(trustStore.aliases());
                    int trustStoreAliasListSize = trustStoreAliasList.size();
                    if( trustStoreAliasListSize <= 0 ) {
                        GPUdbLogger.error(String.format("User supplied truststore %s contains no certificates", this.trustStoreFilePath));
                        return false;
                    }
                    for (int i = 0; i < trustStoreAliasListSize; i++) {
                        String alias = trustStoreAliasList.get(i);
                        try {
                            certificate = trustStore.getCertificate(alias);
                            if (chain[0].equals(certificate))
                                return true;
                        } catch (KeyStoreException e) {
                            GPUdbLogger.error(e.getMessage());
                            if( i == trustStoreAliasListSize - 1)
                                return false;
                        }
                    }
                } catch (KeyStoreException e) {
                    String errorMessage = String.format(SslErrorMessageFormat, e.getMessage());
                    GPUdbLogger.error( errorMessage );
                    return false;
                }

                return false;
            };

            try {
                sslContext = SSLContexts.custom()
                    .loadTrustMaterial(
                        new File(this.trustStoreFilePath),
                        this.trustStorePassword.toCharArray(),
                        acceptingTrustStrategy
                    ).build();

                hostnameVerifier = (hostName, session) -> true;
                isDefaultTls = false;
            } catch (Exception e) {
                GPUdbLogger.error(String.format("Exception : %s", e.getMessage()));
                throw new GPUdbException(e.getMessage());
            }

        }

        // With extended TCP keep-alive options and no TLS settings of the
        // caller's, the context is the JVM's default one, which also presents
        // the client certificate the javax.net.ssl.keyStore properties name;
        // otherwise the default context presents none
        if (useTcpKeepaliveOptions && isDefaultTls) {
            try {
                sslContext = SSLContext.getDefault();
            } catch (NoSuchAlgorithmException e) {
                GPUdbLogger.warn("Could not load the JVM's default SSL context: " + e.getMessage());
            }
        }

        this.sslContext = sslContext;
        this.hostnameVerifier = hostnameVerifier;

        // The server's host name is checked by the verifier above alone, not
        // also by the JVM's endpoint identification, so that a verifier that
        // accepts every host name does
        final TlsSocketStrategy tlsSocketStrategy = ClientTlsStrategyBuilder.create()
            .setSslContext( sslContext )
            .setHostnameVerifier( hostnameVerifier )
            .setHostVerificationPolicy( HostnameVerificationPolicy.CLIENT )
            .buildClassic();

        // The socket settings both clients' connections share.  SO timeout
        // here controls read timeouts within cloud cluster environments, and
        // must be set explicitly.  TCP keep-alive prevents firewalls/NATs from
        // silently dropping idle connections during long-running queries; its
        // extended options are applied where the platform supports them.
        final SocketConfig.Builder socketConfig = SocketConfig.custom()
            .setSoTimeout(Timeout.ofMilliseconds(this.options.getTimeout()))
            .setSoKeepAlive(tcpKeepAlive);
        if (useTcpKeepaliveOptions) {
            socketConfig
                .setTcpKeepIdle(tcpKeepIdle)
                .setTcpKeepInterval(tcpKeepInterval)
                .setTcpKeepCount(tcpKeepCount);
        }

        // Create a connection pool manager
        @SuppressWarnings("resource")
        final PoolingHttpClientConnectionManager connectionManager = PoolingHttpClientConnectionManagerBuilder.create()
            .setTlsSocketStrategy( tlsSocketStrategy )
            .setPoolConcurrencyPolicy( PoolConcurrencyPolicy.LAX )
            .setConnPoolPolicy( PoolReusePolicy.LIFO )
            .setDefaultSocketConfig( socketConfig.build() )
            .build();

        connectionManager.setMaxTotal( this.options.getMaxTotalConnections() );
        connectionManager.setDefaultMaxPerRoute( this.options.getMaxConnectionsPerHost() );

        GPUdbLogger.debug("Setting SO timeout to <" + this.options.getTimeout() + "> ms");
        GPUdbLogger.debug("Setting TCP keep-alive to <" + this.options.getTcpKeepAlive() + ">");
        if (useTcpKeepaliveOptions) {
            GPUdbLogger.debug("Setting TCP keep-alive idle to <" + tcpKeepIdle + "> seconds (0 = OS default)");
            GPUdbLogger.debug("Setting TCP keep-alive interval to <" + tcpKeepInterval + "> seconds (0 = OS default)");
            GPUdbLogger.debug("Setting TCP keep-alive count to <" + tcpKeepCount + "> (0 = OS default)");
        }

        // Socket timeout here controls read timeouts within non-cloud cluster
        //   environments, and must be set explicitly
        final int connectionTtlMinutes = 1;
        connectionManager.setDefaultConnectionConfig(ConnectionConfig.custom()
            .setConnectTimeout(Timeout.ofMilliseconds(this.options.getServerConnectionTimeout()))
            .setSocketTimeout(Timeout.ofMilliseconds(this.options.getTimeout()))
            .setValidateAfterInactivity( TimeValue.ofMilliseconds( this.options.getConnectionInactivityValidationTimeout() ))
            .setTimeToLive(TimeValue.ofMinutes(connectionTtlMinutes))
            .build());
        
        GPUdbLogger.debug("Setting connect timeout to <" + this.options.getServerConnectionTimeout() + "> ms");
        GPUdbLogger.debug("Setting socket timeout to <" + this.options.getTimeout() + "> ms");
        GPUdbLogger.debug("Setting inactivity validation timeout to <" + this.options.getConnectionInactivityValidationTimeout() + "> ms");
        GPUdbLogger.debug("Setting time-to-live to <" + (connectionTtlMinutes * 60000) + "> ms");

        // Response timeout here generally trumps both the socket timeouts above
        //   environments, and must be set explicitly
        RequestConfig requestConfig = RequestConfig.custom()
            .setConnectionRequestTimeout( Timeout.ofMinutes( DEFAULT_CONNECTION_REQUEST_TIMEOUT ) )
            .setResponseTimeout(Timeout.ofMilliseconds(this.options.getTimeout()))
            .build();
        
        GPUdbLogger.debug("Setting connection request timeout to <" + (DEFAULT_CONNECTION_REQUEST_TIMEOUT * 60000) + "> ms");
        GPUdbLogger.debug("Setting response timeout to <" + this.options.getTimeout() + "> ms");

        // Build the http client.
        this.httpClient = HttpClients.custom()
            .setConnectionManager( connectionManager )
            .setDefaultRequestConfig( requestConfig )
            .evictExpiredConnections()
            .evictIdleConnections(TimeValue.ofSeconds(DEFAULT_EVICT_IDLE_CONNECTIONS_AFTER))
            // Re-sends are made by the request layer, which can read what
            // the server said; see sendWithRetries
            .disableAutomaticRetries()
            .build();

        // Build the second http client with fast connect timeout and no retries
        @SuppressWarnings("resource")
        final PoolingHttpClientConnectionManager connectionManagerFastConnect = PoolingHttpClientConnectionManagerBuilder.create()
            .setTlsSocketStrategy( tlsSocketStrategy )
            .setPoolConcurrencyPolicy( PoolConcurrencyPolicy.LAX )
            .setConnPoolPolicy( PoolReusePolicy.LIFO )
            .setDefaultSocketConfig( socketConfig.build() )
            .build();

        connectionManagerFastConnect.setMaxTotal( this.options.getMaxTotalConnections() );
        connectionManagerFastConnect.setDefaultMaxPerRoute( this.options.getMaxConnectionsPerHost() );

        connectionManagerFastConnect.setDefaultConnectionConfig(ConnectionConfig.custom()
            .setConnectTimeout(Timeout.ofMilliseconds(FAST_CONNECTION_TIMEOUT))
            .setSocketTimeout(Timeout.ofMilliseconds(this.options.getTimeout()))
            .setValidateAfterInactivity( TimeValue.ofMilliseconds( this.options.getConnectionInactivityValidationTimeout() ))
            .setTimeToLive(TimeValue.ofMinutes(connectionTtlMinutes))
            .build());

        RequestConfig requestConfigFastConnect = RequestConfig.custom()
                .setConnectionRequestTimeout( Timeout.ofMinutes( DEFAULT_CONNECTION_REQUEST_TIMEOUT ) )
                .setResponseTimeout(Timeout.ofMilliseconds(FAST_CONNECTION_TIMEOUT))
                .build();
            
        this.httpClientFastConnect = HttpClients.custom()
            .setConnectionManager( connectionManagerFastConnect )
            .setDefaultRequestConfig( requestConfigFastConnect )
            .evictExpiredConnections()
            .evictIdleConnections(TimeValue.ofSeconds(DEFAULT_EVICT_IDLE_CONNECTIONS_AFTER))
            .disableAutomaticRetries()
            .build();


        // Parse the user given URL(s) and store information on all clusters
        // running Kinetica--automatically discovers the HA ring head nodes,
        // takes care of the primary URL, and randomizes the backup clusters
        processUrls( urls );

        // Verify connectivity and retrieve server version
        try {
            // For a full HA-aware connection, ensure the initially-selected
            // cluster is usable (reachable, running, and NOT draining its HA
            // queue).  If it is not, fail over to a usable one using the very
            // same mechanism and acceptance test (isClusterUsable) that runtime
            // failover uses -- so "find the first available server" is unified
            // across the initial connect and failover paths.
            //
            // A direct connection (failover or auto-discovery disabled -- e.g.
            // status probes and the failback poller) connects to the given URL
            // as-is, so it can still read a draining cluster's status.
            // The exemption is the caller's option, not the connection's own
            // demotion:  a connection that turned auto-discovery off for itself
            // still makes the check.
            if ( !this.disableFailover && !this.options.getDisableAutoDiscovery() )
                chooseClusterAtConnect();

            // Retrieve system properties from the selected cluster and record
            // the server version.
            Map<String, String> sysProps = getSystemProperties( getURL() );
            this.serverVersion = parseServerVersion( sysProps );
        } catch ( GPUdbException ex ) {
            this.httpClient.close(CloseMode.GRACEFUL);
            connectionManager.close();
            this.httpClientFastConnect.close(CloseMode.GRACEFUL);
            connectionManagerFastConnect.close();
            String msg = String.format("Connectivity check for <%s> failed: %s", this.getURL(), ex.getMessage());
            throw new GPUdbException( msg, ex );
        }

        // Drop the session even if this object is never closed
        this.sessionCleanup.setSslOptions( this.bypassSslCertCheck, this.trustStoreFilePath, this.trustStorePassword );
        this.sessionCleanable = SESSION_CLEANER.register( this, this.sessionCleanup );
    }   // end init


    /**
     *  Clean up resources--namely, the HTTPClient object(s).
     */
    protected void finalize() throws Throwable {
        // Release the resources-- the HTTP client

        this.httpClient.close(CloseMode.GRACEFUL);
        this.httpClientFastConnect.close(CloseMode.GRACEFUL);
        if (this.failbackPollerService != null)
            this.failbackPollerService.stop();
    }


    /**
     * Closes this connection: drops the SQL {@code #name} temp tables it
     * created, if any, and releases its HTTP clients.  The object cannot be
     * used afterwards.  Closing an already-closed connection does nothing.
     * A session id given by {@link Options#setSessionId} is not dropped: the
     * caller drops it with {@link GPUdb#dropSession}.
     * <p>
     * A connection that is never closed still has its temp tables dropped
     * when it is garbage collected, on a best-effort basis; failing that, the
     * server reclaims them on its own.  Closing it is what makes the drop
     * prompt.
     */
    @Override
    public void close() {
        if (this.closed)
            return;
        this.closed = true;

        // Drop through the full client, with fail-over, rather than leaving it
        // to the best-effort collection-time path
        if (this.sessionCleanup.isArmed()) {
            try {
                submitRequest( "/drop/session",
                               new DropSessionRequest( new HashMap<String, String>() ),
                               new DropSessionResponse(), false );
            } catch (GPUdbException ex) {
                GPUdbLogger.warn( "Unable to drop session <" + this.sessionId + ">: " + ex.getMessage() );
            }
        }
        this.sessionCleanup.disarm();
        if (this.sessionCleanable != null)
            this.sessionCleanable.clean();

        if (this.failbackPollerService != null)
            this.failbackPollerService.stop();
        this.httpClient.close(CloseMode.GRACEFUL);
        this.httpClientFastConnect.close(CloseMode.GRACEFUL);
    }


    /**
     * Notes whether a response reports this connection's session as used, in
     * which case {@link #close()} (or collection) must drop it.  Once set, it
     * stays set: a spurious drop costs one round trip, a missed one strands
     * tables until the server reclaims them.
     */
    private void noteSessionUsed( IndexedRecord response ) {
        if (!this.ownsSession || this.sessionCleanup.isArmed())
            return;

        Schema.Field infoField = response.getSchema().getField( "info" );
        if (infoField == null)
            return;

        Object info = response.get( infoField.pos() );
        if (!(info instanceof Map))
            return;

        Object used = ((Map<?, ?>) info).get( RESPONSE_INFO_SESSION_ID_USED );
        if (used == null || !"true".equals( used.toString() ))
            return;

        try {
            Map<String, String> headers = new HashMap<>( this.httpHeaders );
            if ( this.haSyncMode != HASynchronicityMode.DEFAULT )
                headers.put( HEADER_HA_SYNC_MODE, this.haSyncMode.getMode() );
            if (this.authorization != null)
                headers.put( HEADER_AUTHORIZATION, this.authorization );
            headers.put( HEADER_SESSION, this.sessionId );
            headers.put( HEADER_CONTENT_TYPE, "application/octet-stream" );

            byte[] body = Avro.encode(
                    new DropSessionRequest( new HashMap<String, String>() ) ).array();

            this.sessionCleanup.arm( appendPathToURL( getURL(), "/drop/session" ), headers, body );
        } catch (Exception ex) {
            GPUdbLogger.warn( "Unable to prepare the drop of session <" + this.sessionId + ">: " + ex.getMessage() );
        }
    }


    /**
     * The collection-time drop of a {@link GPUdbBase}'s session, run by a
     * {@link java.lang.ref.Cleaner}.  It must not reference the connection it
     * cleans up (or the connection would never become collectable), so it is a
     * static class holding a snapshot of what the request needs, taken when the
     * server first reports the session used, and sends it with its own minimal
     * HTTP client: one best-effort POST with a short timeout and no fail-over.
     * {@link GPUdbBase#close()} disarms it after dropping the session itself.
     */
    private static final class SessionCleanup implements Runnable {
        private static final java.time.Duration TIMEOUT = java.time.Duration.ofSeconds( 10 );

        private final String sessionId;
        private volatile boolean bypassSslCertCheck;
        private volatile String  trustStoreFilePath;
        private volatile String  trustStorePassword;

        private volatile URL                 dropUrl;
        private volatile Map<String, String> dropHeaders;
        private volatile byte[]              dropBody;

        SessionCleanup( String sessionId ) {
            this.sessionId = sessionId;
        }

        void setSslOptions( boolean bypassSslCertCheck, String trustStoreFilePath, String trustStorePassword ) {
            this.bypassSslCertCheck = bypassSslCertCheck;
            this.trustStoreFilePath = trustStoreFilePath;
            this.trustStorePassword = trustStorePassword;
        }

        boolean isArmed() {
            return this.dropUrl != null;
        }

        void arm( URL url, Map<String, String> headers, byte[] body ) {
            this.dropHeaders = headers;
            this.dropBody    = body;
            this.dropUrl     = url;
        }

        void disarm() {
            this.dropUrl = null;
        }

        @Override
        public void run() {
            URL url = this.dropUrl;
            if (url == null)
                return;
            this.dropUrl = null;

            try {
                java.net.http.HttpClient.Builder clientBuilder = java.net.http.HttpClient.newBuilder()
                        .connectTimeout( TIMEOUT );
                SSLContext sslContext = createSslContext();
                if (sslContext != null)
                    clientBuilder.sslContext( sslContext );

                java.net.http.HttpRequest.Builder requestBuilder = java.net.http.HttpRequest.newBuilder( url.toURI() )
                        .timeout( TIMEOUT )
                        .POST( java.net.http.HttpRequest.BodyPublishers.ofByteArray( this.dropBody ) );
                for (Map.Entry<String, String> header : this.dropHeaders.entrySet()) {
                    // The client sets these itself and rejects them as user headers
                    if (!header.getKey().equalsIgnoreCase( "Host" ) &&
                        !header.getKey().equalsIgnoreCase( "Connection" ) &&
                        !header.getKey().equalsIgnoreCase( "Content-Length" ))
                        requestBuilder.header( header.getKey(), header.getValue() );
                }

                clientBuilder.build().send( requestBuilder.build(),
                                            java.net.http.HttpResponse.BodyHandlers.discarding() );
            } catch (Exception ex) {
                // Best effort: the server reclaims the session on its own
                GPUdbLogger.debug( "Unable to drop session <" + this.sessionId + "> at collection: " + ex.getMessage() );
            }
        }

        /** The same trust the connection used; null for the JVM default. */
        private SSLContext createSslContext() throws Exception {
            if (this.bypassSslCertCheck) {
                SSLContext context = SSLContext.getInstance( "TLS" );
                context.init( null, new javax.net.ssl.TrustManager[] { new X509TrustManagerBypass() }, null );
                return context;
            }

            if (this.trustStoreFilePath != null && !this.trustStoreFilePath.isEmpty()) {
                KeyStore trustStore = KeyStore.getInstance( KeyStore.getDefaultType() );
                char[] password = this.trustStorePassword == null ? null : this.trustStorePassword.toCharArray();
                try (InputStream in = new FileInputStream( this.trustStoreFilePath )) {
                    trustStore.load( in, password );
                }
                javax.net.ssl.TrustManagerFactory factory = javax.net.ssl.TrustManagerFactory.getInstance(
                        javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm() );
                factory.init( trustStore );
                SSLContext context = SSLContext.getInstance( "TLS" );
                context.init( null, factory.getTrustManagers(), null );
                return context;
            }

            return null;
        }
    }


    protected void removeProtectedHttpHeaders() {
        for( String key: PROTECTED_HEADERS ) {
            this.httpHeaders.remove(key);
        }
    }


    /**
     *  Choose and return the authentication mode based on the presence of
     *  options in this connection's options map.
     *  
     *  Authentication scheme:
     *  
     *  1. Choose OAuth2 authentication if oauthToken option is set
     *  2. Choose basic authentication if username/password options is set
     *  3. Choose no authentication
     */
    protected String createAuthorizationHeader() {

        if( this.oauthToken != null && !this.oauthToken.isEmpty()) {
            return "Bearer " + this.oauthToken;
        }

        if(
            ((this.username != null) && !this.username.isEmpty()) ||
            ((this.password != null) && !this.password.isEmpty())
        ) {
            return "Basic " +
                    Base64.getEncoder().encodeToString
                    (
                            (
                                    (this.username != null ? this.username : "") +
                                    ":" +
                                    (this.password != null ? this.password : "")
                            ).getBytes(StandardCharsets.UTF_8)
                    ).replace("\n", "");
        }

        return null;
    }


    protected void getAuthorizationFromHttpHeaders() {
        String headerAuth = this.httpHeaders.get(HEADER_AUTHORIZATION);
        if (headerAuth != null) {
            if (headerAuth.startsWith("Bearer")) {
                String[] splits = headerAuth.split(" ");
                this.authorization = splits.length > 2 && !splits[1].isEmpty() ? splits[1] : "";
            }

            if (headerAuth.startsWith("Basic")) {
                String[] splits = headerAuth.split(" ");
                if( splits.length == 2 && !splits[1].isEmpty()) {
                    String decodedCredentials = new String(Base64.getMimeDecoder().decode(splits[1]), StandardCharsets.UTF_8);
                    String[] userPassword = decodedCredentials.split(":");
                    this.username = userPassword[0];
                    this.password = userPassword[1];
                }
            }
        }
    }


    protected HASynchronicityMode createHASyncModeHeader() {
        String headerHASyncMode = this.httpHeaders.get(HEADER_HA_SYNC_MODE);
        if( headerHASyncMode != null ) {
            return HASynchronicityMode.valueOf(headerHASyncMode);
        }
        return HASynchronicityMode.DEFAULT;
    }

    // Properties
    // ----------

    /**
     * Gets the {@link Options} that this instance was created with.  Note that
     * the returned object reflects the configuration in effect for this client;
     * the options cannot be changed after construction, so a new {@link GPUdb}
     * instance must be created to use different options.
     *
     * @return  the options used to create this instance
     */
    public Options getOptions() {
        return this.options;
    }


    /**
     * Gets the list of URLs of the active head ranks of all the clusters for
     * the GPUdb server. At any given time, one URL will be active and used for
     * all GPUdb calls (call {@link #getURL getURL} to determine which one), but
     * in the event of failure, the other URLs will be tried in a randomized
     * order, and if a working one is found it will become the new active URL.
     *
     * @return  the list of URLs
     */
    public List<URL> getURLs() {
        List<URL> activeHeadNodeURLs = new ArrayList<>();
        for (ClusterAddressInfo hostAddress : this.hostAddresses)
            activeHeadNodeURLs.add(hostAddress.getActiveHeadNodeUrl());
        return activeHeadNodeURLs;
    }


    /**
     * Gets the list of URLs of the active head ranks of all the clusters for
     * the GPUdb server. At any given time, one URL will be active and used for
     * all GPUdb calls (call {@link #getURL getURL} to determine which one), but
     * in the event of failure, the other URLs will be tried in order, and if a
     * working one is found it will become the new active URL.
     *
     * @return  the list of URLs
     */
    public List<URL> getFailoverURLs() {
        List<URL> failoverUrls = new ArrayList<>();
        for (int urlIndex : this.haUrlIndices)
            failoverUrls.add(this.hostAddresses.get(urlIndex).getActiveHeadNodeUrl());
        return failoverUrls;
    }


    /**
     * Gets the host manager URL of every cluster in the HA ring, one per
     * cluster, derived from that cluster's head node address.
     *
     * @return  the list of URLs, in ring order
     */
    public List<URL> getHmURLs() {
        List<URL> hmURLs = new ArrayList<>();
        for (ClusterAddressInfo hostAddress : this.hostAddresses)
            hmURLs.add(hostAddress.getHostManagerUrl());
        return hmURLs;
    }


    /**
     * Gets the active cluster's information object.
     *
     * @return  {@link GPUdbBase.ClusterAddressInfo} for the active cluster.
     */
    public ClusterAddressInfo getClusterInfo() {
        if ( getHARingSize() == 1 )
            return this.hostAddresses.get( 0 );

        synchronized (this.urlLock) {
            int currClusterIndex = getCurrentClusterIndex();
            return this.hostAddresses.get( currClusterIndex );
        }
    }


    /**
     * Gets the active cluster's system properties mapping.
     * 
     * If this cluster was created without a system properties map, load it now.
     *
     * @return  {@link Map} of system property settings
     */
    public Map<String,String> getSystemProperties() {
        return this.getClusterInfo().getSystemProperties();
    }


    /**
     * Gets the active URL of the GPUdb server.
     *
     * @return  the URL
     */
    public URL getURL() {
        return this.getClusterInfo().getActiveHeadNodeUrl();
    }


    /**
     * Gets the active URL of the GPUdb host manager -- the one on the current
     * cluster's head node.
     *
     * <p>Assembled from that head node's own URL rather than discovered, and
     * never health-checked: the host manager is assumed to be running there.
     *
     * @return  the URL
     */
    public URL getHmURL() {
        return this.getClusterInfo().getHostManagerUrl();
    }


    /**
     * Gets the URL of the head node of the primary cluster of the HA
     * environment, if any cluster is identified as the primary cluster.
     *
     * @return  the primary URL hostname or IP address if there is
     *          a primary cluster, null otherwise.
     */
    public URL getPrimaryUrl() {
        if ( !this.primaryUrlHostname.isEmpty() ) {
            return this.hostAddresses.get( 0 ).getActiveHeadNodeUrl();
        }
        return null;
    }


    /**
     * Gets the hostname of the primary cluster of the HA environment, if any
     * cluster is identified as the primary cluster.
     *
     * @return  the primary URL hostname or IP address if there is
     *          a primary cluster, empty string otherwise.
     */
    public String getPrimaryHostname() {
        return this.primaryUrlHostname;
    }


    /**
     * Given the system properties, extract and return the server version.  If
     * no server version was not able to parsed, throw an exception.
     *
     * @param systemProperties Properties {@link Map} containing the server version
     *
     * @return {@link GPUdbBase.GPUdbVersion} representing the server's version
     */
    private static GPUdbVersion parseServerVersion( Map<String, String> systemProperties )
        throws GPUdbException {
        // Get the server version in a string format
        String serverVersionStr = systemProperties.get( DATABASE_SERVER_VERSION_KEY );
        GPUdbVersion serverVersion = null;

        if ( serverVersionStr == null ) {
            throw new GPUdbException( "System properties does not have any entry for the '" + DATABASE_SERVER_VERSION_KEY + "' key" );
        }

        // Now parse the version string
        try {
            // Split on period (.); note that the expected format is
            // A.B.C.D.datewithtimestamp.  We will extract all components; the
            // build (datewithtimestamp) is optional, and taken as 0 if absent.
            int[] components = new int[4];
            long componentBuild = 0;

            // Need to escape the period since we're passing a regex
            String[] componentStrings = serverVersionStr.split( "\\.", 5 );

            // Check that we get at least four components
            if ( componentStrings.length < 4 ) {
                throw new GPUdbException( "Server version string in /show/system/properties response malformed (expected at least four components): " + serverVersionStr );
            }
            // Parse each primary component
            for ( int i = 0; i < 4; ++i  )
                components[ i ] = Integer.parseInt( componentStrings[ i ] );
            if ( componentStrings.length > 4 )
                componentBuild = Long.parseLong(componentStrings[4]);

            serverVersion = new GPUdbVersion( components[0], components[1], components[2], components[3], componentBuild );
        } catch (Exception ex) {
            throw new GPUdbException( "Could not parse server version; error: " + ex.getMessage(), ex );
        }
        
        return serverVersion;
    }  // end parseServerVersion


    /**
     * Gets the version of the database server that this client is connected
     * to.  If the server version was not successfully saved, then returns null.
     *
     * @return  the server version {@link GPUdbBase.GPUdbVersion}, or null.
     */
    public GPUdbVersion getServerVersion() {
        return this.serverVersion;
    }


    /**
     * Gets the current high availability synchronicity override mode.
     *
     * @return the ha synchronicity override mode
     *
     * @see GPUdbBase#setHASyncMode(HASynchronicityMode)
     */
    public HASynchronicityMode getHASyncMode() {
        return this.haSyncMode;
    }


    /**
     * Gets the username used for authentication to GPUdb. Will be an empty
     * string if none was provided to the {@link GPUdb#GPUdb(String,
     * GPUdbBase.Options) GPUdb constructor} via {@link Options}.
     *
     * @return  the username
     *
     * @see Options#setUsername(String)
     */
    public String getUsername() {
        return this.username;
    }


    /**
     * Gets the password used for authentication to GPUdb. Will be an empty
     * string if none was provided to the {@link GPUdb#GPUdb(String,
     * GPUdbBase.Options) GPUdb constructor} via {@link Options}.
     *
     * @return  the password
     *
     * @see Options#setPassword(String)
     */
    public String getPassword() {
        return this.password;
    }


    /**
     * Gets the value of the flag indicating whether Snappy compression will be
     * used for certain GPUdb requests that potentially submit large amounts of
     * data. Will be {@code true} if not overridden using the {@link
     * GPUdb#GPUdb(String, GPUdbBase.Options) GPUdb constructor} via {@link
     * Options}.
     *
     * @return  the value of the Snappy compression flag
     *
     * @see Options#setUseSnappy(boolean)
     */
    public boolean getUseSnappy() {
        return this.useSnappy;
    }


    /**
     * Determines whether the given number of bytes can be compressed with
     * Snappy.
     * 
     * The assumption is that the caller is intending to Snappy compress data of
     * this size, so if the size exceeds the limit, a warning will be logged
     * that data larger than the configured max size for Snappy will be sent to
     * the server uncompressed.
     *
     * @return  whether or not the given number of bytes is below the Snappy
     *          limit for compression
     *
     * @see Options#setUseSnappy(boolean)
     */
    private boolean isSnappyCompressible(int requestSize) {
        if (requestSize <= MAX_SNAPPY_COMPRESSION_SIZE)
            return true;

        // WARN on the first occurrence of hitting the limit, DEBUG thereafter
        if (!this.didSnappyCompressionSizeWarning) {
            this.didSnappyCompressionSizeWarning = true;
            GPUdbLogger.warn("Snappy compression enabled, but data size <" + requestSize + "> exceeds compressible limit <" + MAX_SNAPPY_COMPRESSION_SIZE + ">.  This and any future data above the limit will be sent uncompressed.");
        }
        else
            GPUdbLogger.debug("Snappy compression enabled, but data size <" + requestSize + "> exceeds compressible limit <" + MAX_SNAPPY_COMPRESSION_SIZE + ">.  This data will be sent uncompressed.");

        return false;
    }


    /**
     * Checks whether Snappy is available on the host system, if requested.
     * 
     * @param requestUseSnappy  whether the user (or default config) has
     *            requested Snappy compression be enabled
     * @return    whether Snappy compression should be enabled, based on
     *            request and system availability
     */
    private static boolean checkSnappy(boolean requestUseSnappy) {
        final String errorClass;
        final String errorDesc;

        if (requestUseSnappy) {
            try {
                Snappy.getNativeLibraryVersion();
                return true;
            }

            // The call above is the first use of the Snappy class, so it runs
            // that class's initializer, which loads the native library; with no
            // library for the running platform, that initializer throws
            // SnappyError and fails to load the Snappy class.  A failed
            // initializer marks the class erroneous, so every later use throws
            // NoClassDefFoundError instead.
            catch (UnsatisfiedLinkError e) {
                errorClass = e.getClass().getSimpleName();
                errorDesc = "This usually happens when the system temp directory is not writable.  " +
                        "To allow Snappy to use the current system temp directory, allow write permissions to it.  " +
                        "To use a different directory, use the JVM option: \"-Dorg.xerial.snappy.tempdir=<other/temp/path>\".  ";
            }
            catch (NoClassDefFoundError e) {
                errorClass = e.getClass().getSimpleName();
                errorDesc = "This happens when the Snappy class is not present at all, usually because the API has been repackaged without the Snappy library.  " +
                        "It also happens on every GPUdb instantiation after one that could not load a native Snappy library, " +
                        "in which case that earlier instantiation reported a more specific error.  ";
            }
            catch (Throwable t) {
                // SnappyError is identified by name rather than caught by type, as
                // a consumer who shades snappy-java out of their artifact will not
                // have a reference to the SnappyError type either.
                errorClass = t.getClass().getSimpleName();
                errorDesc = "org.xerial.snappy.SnappyError".equals(t.getClass().getName())
                        ? "This usually happens when no native Snappy library has been bundled in the Kinetica Java API for this platform.  "
                        : t.getMessage();
            }

            GPUdbLogger.warn(
                    "Disabling Snappy compression, as it is unavailable on this system; error: <" + errorClass + ">.  " + errorDesc +
                    "To disable Snappy in Java and remove this warning message, use options.setUseSnappy(false) in the GPUdb constructor.  " +
                    "To disable Snappy in JDBC and remove this warning message, use DisableSnappy=1 in the connection string.  " +
                    "To disable Snappy in KiSQL and remove this warning message, use \"--disableSnappy true\" on the command line.  "
            );
        }

        return false;
    }


    /**
     * Result object containing system running status and HA status information.
     * Used to return both values from a single ShowSystemStatus call.
     */
    private static class SystemStatusResult {
        final boolean isRunning;
        final String haStatus;

        SystemStatusResult(boolean isRunning, String haStatus) {
            this.isRunning = isRunning;
            this.haStatus = haStatus;
        }
    }


    /**
     * Gets the system running status and HA status for a given URL in a single call.
     * This method fetches the ShowSystemStatus response and extracts both the running
     * state and the HA drained status, returning them together to avoid duplicate
     * server calls.
     *
     * @param url  The URL to check for
     * @param quickCheck  Whether to perform a shorter connectivity check or not
     * @return SystemStatusResult containing isRunning (true if the system
     *         process is running, regardless of HA drain state) and haStatus
     *         (the drained value from ha_status, or null if not available)
     * @throws GPUdbException - Throws only {@link GPUdbUnauthorizedAccessException},
     *                          logs other exceptions as warnings and returns not running
     */
    private SystemStatusResult getSystemRunningStatus( URL url, boolean quickCheck ) throws GPUdbException {
        boolean systemRunning = false;
        String haStatus = null;
        try {
            ShowSystemStatusResponse response = getSystemStatusResponse( url, quickCheck );

            // Get the 'system' entry and parse it
            String systemStatusStr = response.getStatusMap().get( SHOW_SYSTEM_STATUS_RESPONSE_SYSTEM );
            if ( systemStatusStr == null ) {
                GPUdbLogger.warn(String.format("No system status entry for URL %s", url));
                return new SystemStatusResult(false, null);
            }

            JsonNode systemStatusInfo = GPUdbBase.JSON_MAPPER.readTree( systemStatusStr );
            JsonNode systemStatus = systemStatusInfo.get( SHOW_SYSTEM_STATUS_RESPONSE_STATUS );

            // Get the 'ha_status' entry and parse it
            String haStatusStr = response.getStatusMap().get( HA_STATUS_KEY );
            JsonNode haStatusInfo = null;
            if ( haStatusStr != null ) {
                haStatusInfo = GPUdbBase.JSON_MAPPER.readTree( haStatusStr );
            }

            // Check if system is running
            boolean isRunning = ( systemStatus != null )
                && SHOW_SYSTEM_STATUS_RESPONSE_RUNNING.equals( systemStatus.textValue() );

            // Extract HA status (drained value)
            if ( haStatusInfo != null ) {
                JsonNode drainedNode = haStatusInfo.get( HA_STATUS_DRAINED_KEY );
                if ( drainedNode != null ) {
                    haStatus = drainedNode.textValue();
                }
            }

            // A system with a draining HA queue is still running; the drain
            // state is reported separately via haStatus (callers that need to
            // route around a draining cluster consult that, not isRunning).
            systemRunning = isRunning;
            if ( isRunning ) {
                GPUdbLogger.debug_with_info(String.format("System running at URL %s (haStatus=%s)", url, haStatus));
            } else {
                GPUdbLogger.warn(String.format("System not confirmed running at URL %s (running=%s, haStatus=%s)",
                    url, isRunning, haStatus));
            }
        } catch ( Exception ex ) {
            if( ex instanceof GPUdbUnauthorizedAccessException ) {
                throw (GPUdbUnauthorizedAccessException) ex;
            }

            // Any error means we don't know whether the system is running
            GPUdbLogger.warn(String.format(
                    "Exception checking running status of URL %s -- %s",
                    url.toString(), ex
            ));
        }
        return new SystemStatusResult(systemRunning, haStatus);
    }


    /**
     * Gets whether auto-discovery is enabled or not on the current connection.
     *
     * @return  true if auto-discovery is enabled; false otherwise
     */
    public boolean isAutoDiscoveryEnabled() {
        return !this.disableAutoDiscovery;
    }


    /**
     * Whether multi-head operations can be used against the cluster currently
     * being talked to.
     *
     * <p>Two independent things have to hold: the user must not have disabled
     * auto-discovery (a connection-wide choice), and the current cluster must
     * actually have given us usable worker addresses (an observation about
     * that one cluster).
     *
     * @return  whether multi-head is available right now
     */
    public boolean isMultiHeadAvailable() {
        if ( this.disableAutoDiscovery )
            return false;

        ClusterAddressInfo current = getClusterInfo();
        return (current == null) || current.isMultiHeadAvailable();
    }


    /**
     * Re-reads the current cluster's worker rank addresses from that cluster's
     * own system properties and records whether multi-head operations are
     * usable there.
     *
     * <p>This is a <i>capability probe</i>, not a health check: a cluster whose
     * head node is up is usable whatever its workers are doing, and the answer
     * here only decides multi-head versus head-node-only.  Callers in the
     * failover path must not treat {@code false} as a reason to reject the
     * cluster -- doing so kills a failover to a cluster that would have
     * accepted the work through its head node.
     *
     * <p>The refresh matters because the cluster list is populated once during
     * connection setup and never refreshed per failover; without it the probe
     * would validate a construction-time snapshot of a topology that may have
     * moved since.
     *
     * <p><b>Why it re-contacts the ranks rather than only re-reading their
     * addresses.</b>  Refreshing the addresses without reaching them would adopt
     * addresses this client has never reached while leaving multi-head engaged
     * -- unreachable-and-assumed-good rather than unreachable-and-known, which
     * is worse than degrading.  Where the addresses cannot be acquired or
     * reached, head-node-only is the only answer that can be guaranteed correct.
     *
     * <p>Until 7.2.3.25 this was covered incidentally: {@code WorkerList(GPUdb)}
     * issued its own {@code showSystemProperties} call on every construction, so
     * every rebuild re-queried.  That constructor now reads the connection's
     * cache, which only this probe refreshes -- which is why the probe has to
     * exist rather than being an optimization.
     *
     * <p>Resolves addresses with the <i>connection's</i> hostname regex, never a
     * caller's.  What this writes -- the cluster's worker addresses and whether
     * multi-head is available there -- is connection-scoped state that every
     * multi-head object reads, so letting one object's filter decide it would
     * let that object's address selection determine a fact about the cluster for
     * all of them.
     *
     * @return  whether multi-head operations are available on the current
     *          cluster
     */
    boolean probeCurrentClusterMultiHead() {
        // One probe per connection at a time.  Two writes are published here --
        // the cluster's rank addresses and whether multi-head is usable there --
        // and they are not a pair that can be interleaved: a reader that sees
        // fresh addresses with the previous verdict, or the reverse, routes on a
        // mixture of two probes.  The callers cannot provide this themselves;
        // reconstructWorkerQueues() and reconstructWorkerURLs() are each
        // synchronized on their own object, which are different monitors.
        synchronized ( this.probeLock ) {
        ClusterAddressInfo cluster = getClusterInfo();
        if ( cluster == null )
            return false;

        // Auto-discovery off is the caller's choice that multi-head is not
        // used anywhere on the ring; it answers before any probe, and the
        // record says so
        if ( this.disableAutoDiscovery ) {
            cluster.setMultiHeadSnapshot( new MultiHeadSnapshot( new ArrayList<>(), false, true ) );
            cluster.setProbeOwed( false );
            return false;
        }

        final URL headNodeUrl = cluster.getActiveHeadNodeUrl();
        boolean wasAvailable = cluster.isMultiHeadAvailable();
        List<URL> workerUrls;
        // Whether the probe below decided reachability for itself.  A refresh
        // that failed leaves the previous addresses in place, and those must
        // still be probed rather than inherited as good.
        boolean probeDecided = false;
        boolean available    = false;
        // Whether the server has multi-head on at all, for the reason given
        // when it is found unavailable:  off at the server, enabled but no
        // rank address advertised, or addresses advertised and unreachable
        boolean serverMultiHeadEnabled = true;
        // What the probe found wanting -- the rank and the addresses tried --
        // so that the warning can be acted on
        final List<String> failures = new ArrayList<>();

        try {
            Map<String, String> properties = getSystemProperties( headNodeUrl );
            // A visit completes what discovery left undone:  the record's
            // properties and hosts are the ones just read
            completeOwedDiscovery( cluster, properties );
            serverMultiHeadEnabled = ShowSystemPropertiesResponse.PropertyMap.TRUE.equalsIgnoreCase(
                    properties.get( AddressResolution.SYSTEM_PROPERTIES_RESPONSE_ENABLE_MH ) );

            final boolean serverIsLocal = AddressResolution.isLocalAddress( headNodeUrl.getHost() );

            // Resolution draws on four properties, ordered so that addresses an
            // operator configured are tried before ones the server discovered
            // for itself, and probed so that a rank is only written off once
            // every address advertised for it has failed.
            final List<List<URL>> candidates = AddressResolution.extractRankCandidateUrls( properties );
            final List<List<URL>> retained   = AddressResolution.retainMatchingRankCandidateUrls( candidates, this.hostnameRegex );
            final int[] rankHost = AddressResolution.extractRankHostMapping( properties, retained.size() );
            final List<URL> selected = new ArrayList<>();

            // The head rank's server-known address first.  Every rank's
            // address comes from the same space as the head rank's, so one
            // silence there settles them all at the cost of one probe; a
            // cluster reached through a proxy or an alias stays head-node-only
            // until that address answers, and recovers at the probe that finds
            // it answering.
            final URL headAnswered = resolveReachableHeadNodeUrl( properties, headNodeUrl, serverIsLocal );
            if ( headAnswered == null ) {
                final List<URL> headCandidates = (retained.isEmpty() || (retained.get( 0 ) == null))
                                                 ? new ArrayList<>() : retained.get( 0 );
                failures.add( "the head rank answered on none of its advertised addresses " + headCandidates
                              + "; the connection continues through <" + headNodeUrl + ">" );
                available = false;
            } else {
                // A rank the hostname regex left without an address, and one
                // advertising nothing usable, are named before the ranks that
                // have addresses are probed
                for ( int rank = 1; rank < retained.size(); ++rank ) {
                    final List<URL> all  = candidates.get( rank );
                    final List<URL> kept = retained.get( rank );
                    if ( (kept == null) || !kept.isEmpty() )
                        continue;
                    if ( (all != null) && !all.isEmpty() )
                        failures.add( AddressResolution.rankLabel( rank ) + ": the hostname regex <"
                                      + this.hostnameRegex.pattern() + "> matches none of " + all );
                    else
                        failures.add( AddressResolution.rankLabel( rank ) + " advertises no usable address" );
                }
                available = probeRankCandidateUrls( retained, rankHost, headNodeUrl, selected,
                                                    serverIsLocal ? AddressResolution.clusterIdentitySignature( properties ) : null,
                                                    failures );
            }

            workerUrls   = selected;
            probeDecided = true;
            // The probe acquired what discovery would have
            this.discoveryOwed = false;
        } catch ( Exception ex ) {
            GPUdbLogger.debug_with_info( "Could not refresh worker addresses for cluster <"
                                         + headNodeUrl + ">: " + ex.getMessage() );
            // A list a probe established is kept across a failed read; one no
            // probe established was never known good
            final MultiHeadSnapshot held = cluster.getMultiHeadSnapshot();
            workerUrls = held.isProbed() ? held.getWorkerRankUrls() : new ArrayList<>();
            if ( !held.isProbed() )
                failures.add( "its properties could not be read: " + ex.getMessage() );
        }

        if ( (workerUrls == null) || workerUrls.isEmpty() ) {
            available = false;
        } else if ( !probeDecided ) {
            // Fell back to the addresses already held, which carry no candidates
            // to search: probe them as they are.
            available = true;
            for ( int rank = 0; rank < workerUrls.size(); ++rank ) {
                final URL workerRank = workerUrls.get( rank );
                if ( workerRank == null )
                    continue;   // empty slot kept for a rank removed from the cluster

                if ( !isRankRunning( workerRank ) ) {
                    failures.add( AddressResolution.rankLabel( rank + 1 ) + " did not answer at <" + workerRank + ">" );
                    available = false;
                    break;
                }
            }
        }

        // The single publication: one volatile write of a new immutable
        // instance carries the addresses and the verdict together, and its
        // identity is what tells every multi-head object that this cluster's
        // answer has been replaced.
        cluster.setMultiHeadSnapshot( new MultiHeadSnapshot( workerUrls, available, true ) );

        // This arrival's probe is done.  Cleared after the publication above, so
        // a thread that sees the marker clear sees the snapshot that goes with
        // it.
        cluster.setProbeOwed( false );

        // Announce only the transition.  A cluster already known to be degraded
        // is reported by switchURL() when the switch happens; warning again here
        // would double up on every failover onto it.
        if ( wasAvailable && !available ) {
            String reason;
            if ( !failures.isEmpty() )
                reason = String.join( "; ", failures );
            else if ( serverMultiHeadEnabled )
                reason = "it advertises no worker rank addresses although multi-head is enabled at the server"
                         + " (" + AddressResolution.SYSTEM_PROPERTIES_RESPONSE_SERVER_URLS + " is not set)";
            else
                reason = "multi-head is off at the server";
            GPUdbLogger.warn( String.format(
                    "Multi-head operations are not available on cluster <%s>: %s."
                    + "  Operations will use the head node only.",
                    headNodeUrl, reason ) );
        }

        return available;
        }   // end synchronized ( probeLock )
    }   // end probeCurrentClusterMultiHead


    /**
     * Completes a cluster's record from the properties a visit has just read:
     * a record made at discovery without them, or with ones since superseded,
     * now carries these, and every host they advertise.
     */
    private static void completeOwedDiscovery( ClusterAddressInfo cluster, Map<String, String> properties ) {
        cluster.setSystemProperties( properties );
        final Set<String> hosts = new HashSet<>( cluster.getHostNames() );
        try {
            hosts.addAll( AddressResolution.getHostNamesFromSystemProperties( properties, null ) );
        } catch ( GPUdbException ex ) {
            GPUdbLogger.debug_with_info( "Could not read the cluster's host names: " + ex.getMessage() );
        }
        hosts.addAll( AddressResolution.advertisedHosts( properties ) );
        cluster.setHostNames( hosts );
        cluster.setPropertiesUnread( false );
    }  // end completeOwedDiscovery


    /**
     * Starts the fail-back poller where the connection has left a primary it
     * can return to, and the poller is not already running.
     */
    private void startFailbackPollerIfDue() {
        if ( checkFailbackConditions() ) {
            if ( this.failbackPollerService == null ) {
                FailbackOptions failbackOptions = this.options.getFailbackOptions();
                this.failbackPollerService = new FailbackPollerService(this, failbackOptions != null ? failbackOptions : FailbackOptions.defaultOptions());
            }
            if ( !this.failbackPollerService.isRunning() ) {
                this.failbackPollerService.start();
            }
        }
    }  // end startFailbackPollerIfDue


    /**
     * Settles which cluster the connection starts on:  in fail-over order, the
     * first usable cluster -- reachable, running and not draining -- whose
     * properties were read; failing that, the first usable one recorded
     * without them, which the probe it owes completes.  Where the choice is
     * not the cluster first in line, the move counts as a cluster switch and
     * the fail-back poller is started as after any switch.
     *
     * @throws GPUdbHAUnavailableException  if no cluster is usable
     */
    private void chooseClusterAtConnect() throws GPUdbHAUnavailableException {
        synchronized ( this.urlLock ) {
            final int ringSize = getHARingSize();
            int readAndUsable = -1;
            int usable        = -1;
            for ( int i = 0; (i < ringSize) && (readAndUsable == -1); ++i ) {
                final ClusterAddressInfo cluster = this.hostAddresses.get( this.haUrlIndices.get( i ) );
                if ( !isClusterUsable( cluster.getActiveHeadNodeUrl(), false ) )
                    continue;
                if ( !cluster.isPropertiesUnread() )
                    readAndUsable = i;
                else if ( usable == -1 )
                    usable = i;
            }
            final int chosen = (readAndUsable != -1) ? readAndUsable : usable;
            if ( chosen == -1 )
                throw new GPUdbHAUnavailableException( "No cluster is usable at connect (down, draining, or unreachable);"
                                                       + " the clusters tried: " + getURLs() );
            if ( chosen == getCurrClusterIndexPointer() )
                return;

            GPUdbLogger.debug_with_info( String.format(
                    "Initially selected cluster <%s> is not usable at connect, or its properties were not read;"
                    + " starting on cluster #%d instead", getURL(), chosen + 1 ) );
            setCurrClusterIndexPointer( chosen );
            incrementNumClusterSwitches();
            markArrivalOwesProbe();
            GPUdbLogger.warn( "Starting on fail-over URL: " + getURL() );
            startFailbackPollerIfDue();
        }
    }  // end chooseClusterAtConnect


    /**
     * Gets the number of threads used during data encoding and decoding
     * operations. Will be one if not overridden using the {@link
     * GPUdb#GPUdb(String, GPUdbBase.Options) GPUdb constructor} via {@link
     * Options}.
     *
     * @return  the number of threads
     *
     * @see Options#setThreadCount(int)
     */
    public int getThreadCount() {
        return this.threadCount;
    }


    /**
     * Gets the {@link ExecutorService executor service} used for managing
     * threads during data encoding and decoding operations. Will be
     * {@code null} if none was provided to the
     * {@link GPUdb#GPUdb(String, GPUdbBase.Options) GPUdb constructor} via
     * {@link Options}.
     *
     * @return  the executor service
     *
     * @see Options#setExecutor(ExecutorService)
     */
    public ExecutorService getExecutor() {
        return this.executor;
    }


    /**
     * Gets the map of additional HTTP headers that will be sent to GPUdb with
     * each request. Will be empty if none were provided to the {@link
     * GPUdb#GPUdb(String, GPUdbBase.Options) GPUdb constructor} via {@link
     * Options}.
     *
     * @return  the map
     *
     * @see Options#addHttpHeader(String, String)
     * @see Options#setHttpHeaders(Map)
     */
    public Map<String, String> getHttpHeaders() {
        return this.httpHeaders;
    }


    /**
     * Gets the timeout value, in milliseconds, after which a lack of
     * response from the GPUdb server will result in requests being aborted.
     * A timeout of zero is interpreted as an infinite timeout. Note that
     * this applies independently to various stages of communication, so
     * overall a request may run for longer than this without being aborted.
     *
     * @return  the timeout value
     *
     * @see Options#setTimeout(int)
     */
    public int getTimeout() {
        return this.timeout;
    }


    /**
     * Gets the maximum number of times a request is re-sent to the same
     * server before the client fails over to another cluster.
     *
     * @return  the maxRetries value
     *
     * @see Options#setMaxRetries(int)
     */
    public int getMaxRetries() {
        return this.maxRetries;
    }


    /**
     * One attempt at sending a request and reading its response.
     *
     * @param <R>  the type of the response
     */
    @FunctionalInterface
    private interface RequestAttempt<R> {
        R send() throws GPUdbException;
    }


    /**
     * A request the client sends itself, to read what it needs to do its own
     * work; see {@link #ownRead(ClientRead)}.
     *
     * @param <R>  the type of the response
     */
    @FunctionalInterface
    interface ClientRead<R> {
        R read() throws GPUdbException;
    }


    /**
     * How deeply the current thread is nested in {@link #ownRead} calls.
     */
    private static final ThreadLocal<int[]> OWN_READ_DEPTH = ThreadLocal.withInitial(() -> new int[1]);


    /**
     * Sends a read the client makes itself -- to describe a table, a type, the
     * shard mapping or the server, or to check the cluster -- so that it is
     * re-sent to the same server after a failure that leaves the first copy's
     * outcome unknown.  A read changes nothing, so a second copy cannot apply
     * anything twice.
     * <p>
     * Every request the calling thread sends during {@code read} is treated
     * so, which is why the scope wraps the client's own request and nothing a
     * caller supplied.  A probe is still sent once:  probes go through a
     * client that makes no re-sends.
     *
     * @param <R>  the type of the response
     * @param read  the request
     * @return  its response
     *
     * @throws GPUdbException  the request's failure
     */
    static <R> R ownRead(ClientRead<R> read) throws GPUdbException {
        int[] depth = OWN_READ_DEPTH.get();
        ++depth[0];
        try {
            return read.read();
        } finally {
            --depth[0];
        }
    }


    /**
     * @return  whether the current thread is sending a read the client makes
     *          itself; see {@link #ownRead(ClientRead)}
     */
    private static boolean isOwnRead() {
        return OWN_READ_DEPTH.get()[0] > 0;
    }


    /**
     * Sends a request, re-sending it to the same server while it fails in a
     * way {@link RetryRules} allows a re-send for, up to its budget of
     * retries.  Every re-send of the request is made here, and
     * counted against the one budget.  A failure that leaves the first copy's
     * outcome unknown is re-sent only for a request that is repeatable, one
     * the client sends itself as a read, or one to an endpoint that is
     * repeatable whoever sends it.  A request during HA process initialization
     * is re-sent after a wait that grows with each re-send, so that the budget
     * outlasts the seconds the rank takes to rebuild its HA client; the wait
     * is the only difference, and each such re-send is counted like any
     * other.
     *
     * @param <R>  the type of the response
     * @param url  the URL the request is sent to, for logging
     * @param retries  the request's budget, whether it is repeatable, and the
     *        record of what its re-sends left behind
     * @param attempt  one attempt at sending the request
     * @return  the response
     *
     * @throws GPUdbException  the last attempt's failure, or the first one
     *         that is not re-sent, or the failure a wait was interrupted in
     */
    private <R> R sendWithRetries( URL url, RequestRetries retries, RequestAttempt<R> attempt ) throws GPUdbException {
        final int budget = retries.budget( this.maxRetries );
        final boolean repeatable = retries.isRepeatable() || isOwnRead() || RetryRules.isRepeatableEndpoint( url );
        int waits = 0;

        for (int retry = 0; ; ++retry) {
            try {
                return attempt.send();
            } catch (GPUdbExitException ex) {
                RetryRules.Resend resend = ex.getResend();
                boolean mayResend =
                        (resend == RetryRules.Resend.ALWAYS) ||
                        (resend == RetryRules.Resend.AFTER_WAIT) ||
                        (resend == RetryRules.Resend.IF_REPEATABLE && repeatable);

                if (retry >= budget || !mayResend)
                    throw ex;

                if (resend == RetryRules.Resend.IF_REPEATABLE)
                    retries.noteResentAfterUncertainFailure( ex.getMessage() );

                if (resend == RetryRules.Resend.AFTER_WAIT) {
                    long wait = RetryRules.resendWaitMillis( waits++ );
                    GPUdbLogger.debug_with_info( String.format( "Waiting %d ms before retry #%d of request to %s; rank not ready: %s", wait, retry + 1, url, ex.getMessage() ) );
                    try {
                        Thread.sleep( wait );
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw ex;
                    }
                }

                GPUdbLogger.debug_with_info( String.format( "Retry #%d of request to %s after: %s", retry + 1, url, ex.getMessage() ) );
            }
        }
    }


    /**
     * A request body that records whether it was written in full, which
     * decides whether a request lost before any response arrived can have
     * been applied.  It counts as written once every byte has been
     * handed to the connection; a failure after that may leave the server
     * holding the whole request.
     */
    private static final class TrackedRequestBody extends HttpEntityWrapper {
        private volatile boolean writtenInFull;

        TrackedRequestBody( byte[] body, ContentType contentType ) {
            super( new ByteArrayEntity( body, contentType ) );
        }

        @Override
        public void writeTo( OutputStream outStream ) throws IOException {
            super.writeTo( outStream );
            outStream.flush();
            this.writtenInFull = true;
        }

        boolean isWrittenInFull() {
            return this.writtenInFull;
        }
    }


    /**
     * The exception for a reply that failed, as {@link RetryRules#ofReply}
     * decides what the client does with it.
     *
     * @param url  the URL the request was sent to
     * @param httpStatus  the reply's HTTP status code
     * @param reasonPhrase  the reply's reason phrase
     * @param message  the reply's message, or {@code null} where it has none
     * @param description  the text to report the failure with
     * @return  a {@link GPUdbExitException}, marked with whether it may be
     *          re-sent, for a reply the client fails over from; otherwise the
     *          exception that reports it to the caller
     */
    private static GPUdbException replyFailure( URL url, int httpStatus, String reasonPhrase, String message, String description ) {
        RetryRules.Reply reply = RetryRules.ofReply( httpStatus, reasonPhrase, message );

        GPUdbLogger.debug_with_info(
                "Reply from " + url + "; response_code: " + httpStatus
                + "; reason: " + reasonPhrase + "; message: " + message + "; action: " + reply
        );

        switch (reply) {
            case RESEND:
                return new GPUdbExitException( description, null, RetryRules.Resend.ALWAYS );
            case RANK_NOT_READY:
                return new GPUdbExitException( description, null, RetryRules.Resend.AFTER_WAIT );
            case FAIL_OVER:
                return new GPUdbExitException( description, null, RetryRules.Resend.NEVER );
            case RANK_FAILURE:
                return new GPUdbExitException( description, null, RetryRules.Resend.IF_REPEATABLE );
            default:
                if ((httpStatus == HttpURLConnection.HTTP_UNAUTHORIZED) ||
                    (httpStatus == HttpURLConnection.HTTP_FORBIDDEN))
                    return new GPUdbUnauthorizedAccessException(
                            String.format( "Server response status: %d : %s", httpStatus, reasonPhrase ) );
                return new GPUdbException( description );
        }
    }


    /**
     * The exception for a failure to send a request, met before any response
     * arrived.
     *
     * @param url  the URL the request was sent to
     * @param failure  what sending the request failed with
     * @param requestTime  when the attempt began, in milliseconds
     * @param writtenInFull  whether the request was written in full
     * @return  the {@link GPUdbExitException} to fail over with, marked with
     *          whether the request may be re-sent
     */
    private static GPUdbExitException sendFailure( URL url, Exception failure, long requestTime, boolean writtenInFull ) {
        long elapsed = System.currentTimeMillis() - requestTime;
        GPUdbLogger.error( failure, "Throwing exit exception after " + elapsed + "ms due to ");

        String errorMessage = String.format( "Error submitting endpoint <%s> request after <%d>ms due to: %s",
                url.toString(), elapsed, ExceptionUtils.getRootCauseMessage( failure ) );
        return new GPUdbExitException( errorMessage, failure, RetryRules.ofSendFailure( failure, writtenInFull ) );
    }


    /**
     * The exception for a failure to read a response, after its status line
     * arrived:  a {@link GPUdbExitException} for a connection lost while it
     * was read, or {@code null} for any other failure.
     *
     * @param url  the URL the request was sent to
     * @param failure  what reading the response failed with
     * @return  the exception to fail over with, or {@code null}
     */
    private static GPUdbExitException readFailure( URL url, Exception failure ) {
        RetryRules.Resend resend = RetryRules.ofReadFailure( failure );
        if (resend == null)
            return null;

        return new GPUdbExitException(
                String.format( "Connection to <%s> lost while reading the response: %s",
                        url.toString(), ExceptionUtils.getRootCauseMessage( failure ) ),
                failure, resend );
    }


    /**
     * Reads the start of a text reply's body, for its message; a gateway's
     * error page or a short server message is well within the limit.
     */
    private static String textReplyMessage( HttpEntity entity ) throws IOException, ParseException {
        if (entity == null)
            return null;
        return EntityUtils.toString( entity, TEXT_REPLY_MESSAGE_LIMIT );
    }

    private static final int TEXT_REPLY_MESSAGE_LIMIT = 4096;


    /**
     * Gets a copy of the list of ClusterAddressInfo objects that contain
     * information about the Kinetica ring of clusters that this GPUdb
     * object is connected to.
     *
     * @return  the size of the HA cluster
     */
    public List<ClusterAddressInfo> getHARingInfo() {
        return new ArrayList<>(this.hostAddresses);
    }


    /**
     * Gets the size of the high availability ring (i.e. how many clusters
     * are in it).
     *
     * @return  the size of the HA cluster
     */
    public int getHARingSize() {
        return this.hostAddresses.size();
    }


    public boolean getBypassSslCertCheck() {
        return this.bypassSslCertCheck;
    }


    /**
     * Adds an HTTP header to the map of additional HTTP headers to send to
     * GPUdb with each request. If the header is already in the map, its
     * value is replaced with the specified value.  The user is not allowed
     * to modify the following headers:
     * <ul>
     *    <li> Authorization
     *    <li> ha_sync_mode
     *    <li> Content-type
     * </ul>
     *
     * @param header  the HTTP header (cannot be null)
     * @param value   the value of the HTTP header (cannot be null)
     *
     * @see #getHttpHeaders()
     * @see #removeHttpHeader(String)
     */
    public void addHttpHeader(String header, String value) throws GPUdbException {
        // Check for nulls (not allowed)
        if ( (header == null) || (value == null) ) {
            String errorMsg = "'null' not allowed for either header or value!";
            GPUdbLogger.error( errorMsg );
            throw new GPUdbException( errorMsg );
        }

        // Ensure that the given header is not a protected header
        for (String protectedHeader : PROTECTED_HEADERS) {
            if (header.equals(protectedHeader)) {
                String errorMsg = ("Not allowed to change protected header: " + header);
                GPUdbLogger.error(errorMsg);
                throw new GPUdbException(errorMsg);
            }
        }

        this.httpHeaders.put(header, value);
    }


    /**
     * Removes the given HTTP header from the map of additional HTTP headers to
     * send to GPUdb with each request. The user is not allowed
     * to remove the following headers:
     * <ul>
     *    <li> Authorization
     *    <li> ha_sync_mode
     *    <li> Content-type
     * </ul>
     *
     * @param header  the HTTP header (cannot be null)
     *
     * @see #getHttpHeaders()
     * @see #addHttpHeader(String, String)
     */
    public void removeHttpHeader(String header) throws GPUdbException {
        // Check for nulls (not allowed)
        if ( header == null) {
            String errorMsg = "Need a non-null value for the header; null given!";
            GPUdbLogger.error( errorMsg );
            throw new GPUdbException( errorMsg );
        }

        // Ensure that the given header is not a protected header
        for (String protectedHeader : PROTECTED_HEADERS) {
            if (header.equals(protectedHeader)) {
                String errorMsg = ("Not allowed to remove protected header: " + header);
                GPUdbLogger.error(errorMsg);
                throw new GPUdbException(errorMsg);
            }
        }

        this.httpHeaders.remove( header );
        return;
    }


    /**
     * Sets the current high availability synchronicity override mode.
     * Until it is changed, all subsequent endpoint calls made to the
     * server will maintain the given synchronicity across all clusters
     * in the high availability ring.  When set to {@link
     * HASynchronicityMode#DEFAULT}, normal operation will resume (where
     * the high availability process determines which endpoints will be
     * synchronous and which ones will be asynchronous).
     *
     * @param syncMode  the ha synchronicity override mode
     */
    public void setHASyncMode( HASynchronicityMode syncMode) {
        this.haSyncMode = syncMode;
    }


    /**
     * @deprecated  As of version 7.1.0.0, this method will no longer be
     * functional.  This method will be a no-op, not changing host manager
     * port.  The method will be removed in version 7.2.0.0.
     *
     * @param value  the host manager port number
     * @return       the current {@link GPUdbBase} instance
     */
    @Deprecated(since = "7.1.0", forRemoval = true)
    public GPUdbBase setHostManagerPort(int value) throws IllegalArgumentException {
        return this;
    }

    // Helper Functions
    // ----------------

    /**
     * Gets the number of times the client has switched to a different
     * cluster amongst the high availability ring.
     */
    protected int getNumClusterSwitches() {
        return this.numClusterSwitches;
    }


    /**
     * Gets the number of times the client has switched to a different
     * cluster amongst the high availability ring.
     */
    protected void incrementNumClusterSwitches() {
        synchronized ( this.urlLock ) {
            ++this.numClusterSwitches;
        }
    }


    /**
     * Return the pointer to the current URL index in a thread-safe manner.
     */
    private int getCurrClusterIndexPointer() {
        synchronized ( this.urlLock ) {
            return this.currentClusterIndexPointer;
        }
    }


    /**
     * Set the pointer to the current URL index in a thread-safe manner.
     */
    void setCurrClusterIndexPointer(int newIndex) {
        synchronized ( this.urlLock ) {
            this.currentClusterIndexPointer = newIndex;
        }
    }


    /**
     * Return the index of the current cluster in use in a thread-safe manner.
     */
    private int getCurrentClusterIndex() {
        return this.haUrlIndices.get( getCurrClusterIndexPointer() );
    }


    public List<ClusterAddressInfo> getHostAddresses() {
        return this.hostAddresses;
    }


    /**
     * Select the next cluster based on the HA failover priority set by the user.
     */
    protected synchronized void selectNextCluster() {

        int currClusterIndexPointer = getCurrClusterIndexPointer();

        GPUdbLogger.debug_with_info(String.format(
                "Cluster switch #%s from cluster #%s (%s) to the next one in %s",
                getNumClusterSwitches() + 1, currClusterIndexPointer + 1, getURL(), getFailoverURLs()
        ));

        // Increment the index by one (wrapping around at the list end)
        this.setCurrClusterIndexPointer( (currClusterIndexPointer + 1) % getHARingSize() );

        // Keep a running count of how many times we had to switch clusters
        this.incrementNumClusterSwitches();

        GPUdbLogger.debug_with_info(String.format(
                "Cluster switch #%s to cluster #%s (%s)",
                getNumClusterSwitches(), getCurrClusterIndexPointer() + 1, getURL()
        ));

        // Announce a switch that lands on a cluster which cannot give this
        // client multi-head.  This is the failover counterpart of the notice
        // at the end of processClusterInformationForAllUrls(), which covers the
        // cluster first connected to: capability is per cluster, so a failover
        // can silently reduce a connection that was running multi-head to
        // head-node-only.
        // Skipped while the cluster still owes a probe: "not available" is then
        // only "not yet established", and this message names a cause -- worker
        // addresses unreachable -- that nothing has tested.  selectNextCluster()
        // also runs for every step of a ring walk, so without this guard a walk
        // would warn about clusters it merely passed through.
        if ( !this.hostAddresses.isEmpty() ) {
            ClusterAddressInfo newCluster = getClusterInfo();
            if ( (newCluster != null) && !newCluster.isProbeOwed()
                    && !newCluster.isMultiHeadAvailable() ) {
                GPUdbLogger.warn( String.format(
                        "Failed over to a cluster with no multi-head available <%s>:"
                        + " its worker addresses are not reachable from this client."
                        + "  Operations will use the head node only.",
                        newCluster.getActiveHeadNodeUrl() ) );
            }
        }
    }


    /**
     * The fail-overs one caller operation may make:  one trip round the ring,
     * from where the operation began.  A request sent through the connection,
     * an insert or a flush, a lookup or one page of one each start a trip and
     * hand it to every fail-over made on their behalf, so that the operation
     * tries each cluster at most once -- counting the fail-overs other
     * operations made meanwhile, since the ring was walked either way -- and
     * then reports, with the causes met on the clusters tried, the first
     * first.  A trip started afresh at each round would count nothing:  an
     * operation whose every round began a new trip failed over without end.
     */
    static final class RingTrip {
        /** The cluster the operation began on; a walk that returns here is spent. */
        final URL origin;
        /** The connection's switch count when the operation began. */
        final int start;
        /** The causes met on the clusters tried, in the order met. */
        private final List<String> causes = new ArrayList<>();

        RingTrip( URL origin, int start ) {
            this.origin = origin;
            this.start = start;
        }

        /** Records a cause met on a cluster, after those met before it. */
        void met( String cause ) {
            this.causes.add( cause );
        }

        /** The causes met so far, the first first, for a report. */
        String causesMet() {
            return String.join( "; then ", this.causes );
        }
    }

    /**
     * Starts a ring trip for an operation beginning now, on the current
     * cluster; see {@link RingTrip}.
     */
    RingTrip startRingTrip() {
        return new RingTrip( getURL(), getNumClusterSwitches() );
    }


    /**
     * Switches the URL of the HA ring cluster, as a fail-over made on the
     * caller's own behalf, with the URL the caller was using as both where
     * it failed and where its trip began; see
     * {@link #switchURL(URL, RingTrip)}.
     *
     * @param oldURL
     *            the head rank URL in use at the time of the failover that
     *            initiated this switch
     * @param oldNumClusterSwitches
     *            the total number of cluster switches that have occurred
     *            up to the moment before this thread's switch was initiated;
     *            this will be used to determine whether another thread is
     *            already trying to fail over to the next cluster and that
     *            this thread should stand down
     *
     * @return    the next cluster head rank {@link URL} to try
     */
    protected URL switchURL(URL oldURL, int oldNumClusterSwitches) throws GPUdbFailoverDisabledException, GPUdbHAUnavailableException {
        return switchURL( oldURL, new RingTrip( oldURL, oldNumClusterSwitches ) );
    }


    /**
     * Switches the URL of the HA ring cluster for an operation whose request
     * failed on {@code failedURL}, within the operation's {@link RingTrip}.
     * Refuses once the trip is spent -- the fail-overs since it began, this
     * operation's and others', reach one fewer than the ring has clusters,
     * so every cluster has been tried -- or once the walk returns to the
     * cluster the trip began on; on either, the ring walk is reset and the
     * refusal thrown.
     *
     * <p>On circling back the pointer is reset to index 0 -- the primary -- so a
     * walk which gave up does not leave it parked where it stopped: the next
     * fail-over starts from the primary rather than resuming from the far side
     * of a ring that just failed.  The ring <i>order</i> is not disturbed; it is
     * established once at construction and does not change thereafter.
     *
     * @param failedURL  the head rank URL the operation's request just failed
     *                   on; a connection found elsewhere was moved by another
     *                   thread, and is adopted once found usable
     * @param trip       the operation's trip:  where it began and the switch
     *                   count then, against which the fail-overs since are
     *                   counted
     *
     * @return    the next cluster head rank {@link URL} to try
     */
    URL switchURL(URL failedURL, RingTrip trip) throws GPUdbFailoverDisabledException, GPUdbHAUnavailableException {
        GPUdbLogger.debug_with_info(String.format(
                "Attempting to switch URLs, from: %s; failing URL: %s; the operation began on %s",
                getURL().toString(), failedURL.toString(), trip.origin.toString()));

        if ( this.disableFailover ) {
            GPUdbLogger.debug_with_info( "Failover is disabled; throwing exception" );
            throw new GPUdbFailoverDisabledException( "Failover is disabled!" );
        }

        URL switchedTo;

        synchronized (this.urlLock) {
            // If there is only one URL, then we can't switch URLs
            if ( getHARingSize() == 1 ) {
                GPUdbLogger.debug_with_info( "Only one cluster in ring--no fail-over cluster available");
                throw new GPUdbHAUnavailableException("Only one cluster in ring; HA failover unavailable");
            }

            // How many times the connection has switched clusters since the
            // operation's trip began, on its behalf or any other thread's.
            // If the situation is:
            //
            // count = 0                 -> the calling thread is the first to
            //                              get here; switch to the next cluster
            // 0 < count < ring size - 1 -> another thread is either in the
            //                              process of switching clusters or has
            //                              switched to a working one; use the
            //                              new current one
            // count >= ring size - 1    -> every cluster has been tried on the
            //                              operation's behalf; throw, rather
            //                              than make a fail-over to a cluster
            //                              the trip has tried
            int countClusterSwitchesSinceInvocation = (getNumClusterSwitches() - trip.start);

            // Check if the trip has tried every cluster in the HA ring
            boolean haveSwitchedClustersAcrossTheRing = countClusterSwitchesSinceInvocation >= (getHARingSize() - 1);
            GPUdbLogger.debug_with_info(String.format(
                    "Cluster fail-over attempts across all threads vs. total clusters in ring:  %s vs. %s",
                    countClusterSwitchesSinceInvocation,
                    getHARingSize()
            ));
            if ( haveSwitchedClustersAcrossTheRing ) {
                setCurrClusterIndexPointer( 0 );
                markArrivalOwesProbe();
                throw new GPUdbHAUnavailableException("Every cluster in the ring has been tried; URLs attempted: " + getURLs().toString());
            }

            // Check if another thread beat us to switching the URL
            if ( !getURL().equals( failedURL ) && (countClusterSwitchesSinceInvocation > 0) ) {
                // Another thread must have already switched the URL; adopt the
                // new current one -- but only once it is known to be usable.
                //
                // This method's postcondition is that it returns a cluster it
                // has found usable, and the piggyback exit is the one that could
                // break it.  Three reasons it is checked here, none of them
                // hypothetical:
                //
                // 1. The circle-back path moves the index without vetting
                //    anything.  It resets the pointer to 0 and throws, so the
                //    connection is left pointing at a cluster in a ring just
                //    found entirely unusable.  A caller whose baseline was
                //    captured partway through that walk sees a delta below the
                //    ring size, skips the exhaustion throw above, and arrives
                //    here.
                //
                // 2. The switching thread's own check can be arbitrarily old.
                //    This branch is reached by any caller whose baseline
                //    predates the switch, including a multi-head object idle for
                //    minutes.  Adopting on a vet performed minutes ago is
                //    adopting on stale evidence.
                //
                // 3. The callers no longer re-check.  Both multi-head classes
                //    used to wrap this call in a ring-sized loop that re-tested
                //    the returned URL and called back in on failure; that loop
                //    was removed because this method guarantees the result.
                //    Removing this check would retract the guarantee and make
                //    that removal a regression.
                //
                // Fail-back is covered by other means: the poller confirms the
                // primary is running, not draining, and answers a query before
                // moving the index.
                if ( isClusterUsable( getURL(), true ) ) {
                    GPUdbLogger.debug_with_info( "Already failed over to URL: " + getURL().toString() );
                    return getURL();
                }

                GPUdbLogger.debug_with_info(
                        "Already failed over to URL: " + getURL().toString()
                        + ", but it is not usable; continuing to switch" );
                // Fall through and keep looking, exactly as a caller's retry did
            }

            // This thread is the first one here--select the next cluster to use
            // during this HA failover
            do {
                this.selectNextCluster();

                // If we've circled back, shuffle the indices again so that future
                // requests go to a different randomly selected cluster, but also
                // let the caller know that we've circled back
                if ( getURL().equals( trip.origin ) ) {
                    GPUdbLogger.debug_with_info(String.format(
                            "Current URL is the one the operation began on: %s; randomizing URLs and throwing exception",
                            trip.origin
                    ));
                    // Reset the ring walk to its starting position -- index 0,
                    // the primary -- so that a walk which gave up does not leave
                    // the pointer parked where it stopped, and the next fail-over
                    // starts from the primary rather than resuming from the far
                    // side of a ring that just failed.
                    setCurrClusterIndexPointer( 0 );

                    markArrivalOwesProbe();

                    // Let the user know that we've circled back
                    throw new GPUdbHAUnavailableException("Circled back to original URL; no clusters available for fail-over among these: " + getURLs().toString());
                }
            }
            while(!isClusterUsable(getURL(), true));

            // Haven't circled back to the old URL; so keep the new one
            GPUdbLogger.warn("Switched to fail-over URL: " +  getURL());

            // Invoke the fail-back poller here
            startFailbackPollerIfDue();

            // Mark the arrival before releasing the lock.  The probe below runs
            // outside it, so a thread piggybacking on this switch can return and
            // ask for addresses first; the marker is what makes it wait for this
            // arrival's probe instead of reading the last visit's addresses.
            markArrivalOwesProbe();
            switchedTo = getURL();
        }

        // Establish multi-head on the cluster just switched to.
        //
        // Here rather than in the callers, for three reasons.  It runs once per
        // switch instead of once per multi-head object; it runs for *every*
        // switch, including one driven by an ordinary request that uses no
        // multi-head at all, so a BulkInserter or RecordRetriever created later
        // finds addresses that have already been verified; and a thread that
        // piggybacked on someone else's switch returned above without probing,
        // because the switch it adopted was probed by whoever performed it.
        //
        // OUTSIDE the urlLock block, deliberately.  The probe takes probeLock and
        // then urlLock (through getClusterInfo, when the ring holds more than one
        // cluster).  Probing while holding urlLock would invert that order
        // against every other prober and deadlock, and would hold urlLock --
        // which guards the cluster index and getURL -- across a properties query
        // plus one health check per rank.
        probeCurrentClusterMultiHead();

        return switchedTo;
    }  // end switchURL


    /**
     * The current cluster's multi-head snapshot, or {@code null} where there is
     * no current cluster.
     *
     * <p>Multi-head objects hold the one they last built from and compare by
     * reference.  A new instance means the cluster's answer has been replaced --
     * by a different cluster, or by a fresh probe of the same one -- and is the
     * only rebuild signal they need.
     */
    MultiHeadSnapshot getCurrentMultiHeadSnapshot() {
        ClusterAddressInfo cluster = getClusterInfo();
        return (cluster == null) ? null : cluster.getMultiHeadSnapshot();
    }


    /**
     * Records that the cluster now current has been newly arrived on and so
     * owes a capability probe.  Called from inside {@code urlLock} by every
     * path that moves the connection to a different cluster.
     */
    private void markArrivalOwesProbe() {
        ClusterAddressInfo cluster = getClusterInfo();
        if ( cluster != null )
            cluster.setProbeOwed( true );
    }


    /**
     * Answers with the current cluster's multi-head snapshot: its rank addresses
     * and whether multi-head is usable there, as one value.
     *
     * <p>This is the only way a multi-head object obtains rank addresses, and it
     * is deliberately a <i>question</i> rather than a command: the caller says
     * what it observed and the connection decides what that costs.  The caller
     * cannot ask for a probe and cannot skip one.
     *
     * <p><b>Probe once per target cluster.</b>  Arriving at a cluster probes it,
     * in {@link #switchURL} or {@link #failBackToPrimaryCluster}.  Every object
     * that then asks receives that same result rather than repeating the work:
     * one fail-over with an inserter and a retriever attached used to cost three
     * probes, because each object probed again as it rebuilt.
     *
     * @param topologyMayHaveMoved  {@code true} where the caller saw something
     *                              that can move rank addresses without moving
     *                              the connection -- in practice a change of
     *                              shard version, which a rebalance produces.
     *                              The connection re-acquires before answering.
     *                              {@code false} otherwise, which is answered
     *                              from what the connection already holds unless
     *                              this arrival's own probe is still outstanding
     *
     * @return  the current cluster's snapshot, or {@code null} where there is no
     *          current cluster
     */
    MultiHeadSnapshot acquireMultiHeadSnapshot( boolean topologyMayHaveMoved ) {
        if ( topologyMayHaveMoved )
            probeCurrentClusterMultiHead();
        else
            awaitArrivalProbe();

        return getCurrentMultiHeadSnapshot();
    }


    /**
     * Ensures this arrival's capability probe has happened before the caller
     * reads addresses, without performing a second one.
     *
     * <p>The common case costs a volatile read: the switching thread has
     * already probed and cleared the marker.  Otherwise the caller contends on
     * {@code probeLock} and re-checks, so it either waits out the switching
     * thread's probe or, if it got there first, performs the probe that arrival
     * owed.  Either way the cluster is probed once per arrival.
     */
    private void awaitArrivalProbe() {
        ClusterAddressInfo cluster = getClusterInfo();
        if ( (cluster == null) || !cluster.isProbeOwed() )
            return;

        synchronized ( this.probeLock ) {
            cluster = getClusterInfo();
            if ( (cluster != null) && cluster.isProbeOwed() )
                probeCurrentClusterMultiHead();
        }
    }


    /**
     * Returns the connection to the primary cluster after a successful
     * fail-back poll, and re-establishes multi-head there.
     *
     * <p>This is the third way the connection's cluster can change, alongside
     * {@link #switchURL}
     *
     * <p>It does <b>not</b> touch {@code numClusterSwitches}.  That counter is
     * not a record of cluster changes; it is the baseline for {@code switchURL}'s
     * per-caller arithmetic -- how many clusters a thread has burned through
     * during <i>its</i> fail-over -- and incrementing it here would consume one
     * of every in-flight caller's attempts, so a cluster coming back could make
     * another thread conclude the ring was exhausted.  Multi-head objects detect
     * this change by the identity of the {@link MultiHeadSnapshot} they last
     * built from, which the probe below replaces for a fail-back exactly as it
     * does for a fail-over.
     *
     * <p>The pointer move is taken under {@code urlLock} so it cannot interleave
     * with a fail-over's own index arithmetic; the probe is issued after that
     * lock is released, for the ordering reason given in {@link #switchURL}.
     */
    void failBackToPrimaryCluster() {
        synchronized ( this.urlLock ) {
            // Index 0 is the primary: initializeHAFailoverURLs() keeps the primary's index
            // first precisely so that circling back lands on it again.
            setCurrClusterIndexPointer( 0 );

            // An arrival, exactly as a fail-over is; see switchURL()
            markArrivalOwesProbe();
        }

        GPUdbLogger.info( "Failed back to the primary cluster; re-establishing multi-head" );
        probeCurrentClusterMultiHead();
    }


    private boolean checkFailbackConditions() {
        return getPrimaryUrl() != null && !getPrimaryUrl().toExternalForm().isEmpty() && getHARingSize() > 1;
    }


    /**
     * Create and initialize an HTTP connection object with the request headers
     *  (including authorization header), connection type, time out etc.
     *
     * @param url  the URL to which the connection needs to be made
     * @return     the initialized HttpPost connection object
     */
    protected HttpPost initializeHttpPostRequest( URL url ) throws Exception {
        return initializeHttpPostRequest( url, this.timeout );
    }


    /**
     * Create and initialize an HTTP connection object with the request headers
     *  (including authorization header), connection type, time out etc.
     *
     * @param url  the URL to which the connection needs to be made
     * @param responseTimeout a positive integer representing the number of
     *                milliseconds to use for response timeout
     * @return     the initialized HttpPost connection object
     */
    protected HttpPost initializeHttpPostRequest( URL url, int responseTimeout ) throws Exception {
        // Verify that a sensible timeout is given
        if ( responseTimeout < 0 ) {
            throw new GPUdbException( "Positive timeout value required, given " + responseTimeout );
        }

        HttpPost connection = new HttpPost( url.toURI() );

        // Set the timeout explicitly if it is different from the default value
        if ( responseTimeout != this.timeout ) {
            RequestConfig requestConfigWithCustomTimeout = RequestConfig.custom()
                .setConnectionRequestTimeout(Timeout.ofMinutes( DEFAULT_CONNECTION_REQUEST_TIMEOUT ))
                .setResponseTimeout(Timeout.ofMilliseconds(responseTimeout))
                .build();
            connection.setConfig( requestConfigWithCustomTimeout );
            GPUdbLogger.debug("Setting response timeout to <" + responseTimeout + "> ms");
        }

        // Set the user defined headers
        for (Map.Entry<String, String> entry : this.httpHeaders.entrySet()) {
            connection.addHeader( entry.getKey(), entry.getValue() );
        }

        // Scope this connection's SQL #name temp tables to it
        connection.addHeader( HEADER_SESSION, this.sessionId );

        // Set the sync mode header (only if not using the default)
        if ( this.haSyncMode != HASynchronicityMode.DEFAULT ) {
            connection.addHeader( HEADER_HA_SYNC_MODE, this.haSyncMode.getMode() );
        }

        // Set the authorization header
        if (this.authorization != null) {
            connection.addHeader( HEADER_AUTHORIZATION, this.authorization );
        }

        return connection;
    }   // end initializeHttpPostRequest


    /**
     * Create and initialize an HTTP connection object with the request headers
     *  (including authorization header), connection type, time out etc.
     *
     * @param url  the URL to which the connection needs to be made
     * @return     the initialized HTTP connection object
     */
    protected HttpURLConnection initializeHttpConnection( URL url ) throws Exception {
        return initializeHttpConnection( url, this.timeout );
    }


    /**
     * Create and initialize an HTTP connection object with the request headers
     *  (including authorization header), connection type, time out etc.
     *
     * @param url  the URL to which the connection needs to be made
     * @param connectionTimeout a positive integer representing the number of
     *                milliseconds to use for connection and read timeouts
     * @return     the initialized HTTP connection object
     */
    protected HttpURLConnection initializeHttpConnection( URL url, int connectionTimeout )
        throws Exception {

        HttpURLConnection connection = (HttpURLConnection)url.openConnection();

        // Over HTTPS, trust what the connection's HTTP clients trust, rather
        // than the JVM's defaults:  a trust store or bypass given in the
        // options applies here too
        if ( connection instanceof HttpsURLConnection && this.sslContext != null ) {
            ((HttpsURLConnection) connection).setSSLSocketFactory( this.sslContext.getSocketFactory() );
            ((HttpsURLConnection) connection).setHostnameVerifier( this.hostnameVerifier );
        }

        // Set the timeout
        if ( connectionTimeout < 0 ) {
            throw new GPUdbException( "Positive timeout value required, given " + connectionTimeout );
        }
        connection.setConnectTimeout( connectionTimeout );
        connection.setReadTimeout( connectionTimeout );

        // Only log when overriding
        if (connectionTimeout != this.timeout)
            GPUdbLogger.debug("Setting HTTP connect & read timeouts to <" + connectionTimeout + "> ms");

        // Set the request type
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);

        // Set the user defined headers
        for (Map.Entry<String, String> entry : this.httpHeaders.entrySet()) {
            connection.setRequestProperty(entry.getKey(), entry.getValue());
        }

        // Scope this connection's SQL #name temp tables to it
        connection.setRequestProperty( HEADER_SESSION, this.sessionId );

        // Set the sync mode header (only if not using the default)
        if ( this.haSyncMode != HASynchronicityMode.DEFAULT ) {
            connection.setRequestProperty( HEADER_HA_SYNC_MODE, this.haSyncMode.getMode() );
        }

        // Set the authorization header
        if (this.authorization != null) {
            connection.setRequestProperty (HEADER_AUTHORIZATION, this.authorization);
        }

        return connection;
    }


    /**
     * Given a hostname or IP address, check if the known clusters
     * have/use/contain it.
     *
     * @return the index of the cluster that contains this node; -1
     * if not found in the system.
     */
    private int getIndexOfClusterContainingNode( String hostName ) {
        if ( this.hostAddresses.isEmpty() ) {
            return -1;
        }

        // Check each cluster for the hostname/IP
        for (int i = 0; i < this.hostAddresses.size(); ++i) {
            if ( this.hostAddresses.get( i ).doesClusterContainNode( hostName ) ) {
                GPUdbLogger.debug_with_info( "Host match found in cluster #" + i);
                return i;
            }
        }

        // Did not find any cluster that uses/has the given hostname/IP address
        GPUdbLogger.debug_with_info( "Did not find any cluster with hostname <" + hostName + ">");
        return -1;
    }


    /**
     * Given a URL, return the system status information.
     * 
     * This method will raise an exception if the status check fails and not try
     * to fail over.
     * 
     * This check is used during the initial connection sequence to determine
     * if an individual node is in a running state.
     * 
     * @param url  The URL on which /show/system/status will be called
     * @param quickCheck  Whether to perform a shorter connectivity check or not
     */
    private ShowSystemStatusResponse getSystemStatusResponse( URL url, boolean quickCheck )
        throws GPUdbException, GPUdbExitException {

        URL endpointUrl = null;

        GPUdbLogger.debug_with_info( "Getting system status for URL: " + url);

        try {
            endpointUrl = appendPathToURL( url, ENDPOINT_SHOW_SYSTEM_STATUS );
        } catch (MalformedURLException ex) {
            throw new GPUdbException( "Error forming show system status endpoint URL with URL base: " + url + " -- " + ex.getMessage(), ex );
        }

        // Call /show/system/status at the given URL
        ShowSystemStatusRequest request = new ShowSystemStatusRequest();
        ShowSystemStatusResponse response = new ShowSystemStatusResponse();
        // A quick check is a probe, sent once; a full one is made while
        // connecting, and is re-sent like the client's other reads
        final URL statusUrl = endpointUrl;
        final ShowSystemStatusResponse statusResponse = response;
        response =
                quickCheck ?
                submitRequestRawFast(endpointUrl, request, response, false) :
                ownRead( () -> submitRequest(statusUrl, request, statusResponse, false) );

        return response;
    }   // end getSystemStatusResponse


    /**
     * Given a URL, return the system properties information
     * 
     * This method operates in one of two ways, depending on the given URL:
     * 
     * * If the URL is null, the active head node URL will be queried for system
     *   properties, and if unable to be contacted, failover will commence.
     *   This mode is used after the initial connection sequence to determine if
     *   the user's primary cluster is active and to fail over if not.
     * * If the URL is non-null, it will be queried for system properties, and
     *   if unable to be contacted, an exception will be thrown.
     *   This mode is used during the initial connection sequence to determine
     *   if an individual node can respond to a system property query and to
     *   build a cluster information object with the response if so.
     * 
     * @param url  The URL on which /show/system/properties will be called; if
     *             null, the active head node URL will be used
     */
    private Map<String, String> getSystemProperties( URL url ) throws GPUdbException {

        URL targetUrl = (url == null) ? getURL() : url;
        ShowSystemPropertiesResponse response = null;

        try {
            if( url == null ){
                // Get system properties for the current URL
                // This will trigger failover and also failback if the properties cannot be retrieved
                GPUdbLogger.debug_with_info( "Getting system properties for active head node URL: " + targetUrl);
                response = ownRead( () -> submitRequest(
                    ENDPOINT_SHOW_SYSTEM_PROPERTIES,
                    new ShowSystemPropertiesRequest(),
                    new ShowSystemPropertiesResponse(),
                    false
                ) );
            } else {
                // Get system properties for the given URL, in initialization & fail-over scenarios
                // This will not trigger fail-over and fail-back if the properties cannot be retrieved
                GPUdbLogger.debug_with_info( "Getting system properties for target URL: " + targetUrl);
                final URL propertiesUrl = appendPathToURL( targetUrl, ENDPOINT_SHOW_SYSTEM_PROPERTIES );
                response = ownRead( () -> submitRequest(
                        propertiesUrl,
                        new ShowSystemPropertiesRequest(),
                        new ShowSystemPropertiesResponse(),
                        false
                    ) );
            }
        } catch (MalformedURLException ex) {
            throw new GPUdbException( "Error forming URL: " + targetUrl + " -- " + ex.getMessage(), ex );
        }

        // Get the property map from the response and return it
        if ( response == null )
            throw new GPUdbException( "Could not get system properties for URL: " + targetUrl);

        GPUdbLogger.debug_with_info( "Got system properties for URL: " + targetUrl);
        Map<String, String> systemProperties = response.getPropertyMap();

        // Return the property map
        return systemProperties;
    }   // end getSystemProperties


    /**
     * Given a URL, return whether the server is running at that address.
     *
     * This method will log an exception if the running check fails and not try
     * to fail over, unless the problem checking the running status was with
     * authorization, which will result in an exception.
     * 
     * This check is used during the initial connection sequence to determine
     * if an individual node is in a running state.
     * 
     * @param url - The URL to check for
     *
     * @throws GPUdbException - Throws only {@link GPUdbUnauthorizedAccessException},
     *                          logs other exceptions as warnings
     */
    boolean isSystemRunning( URL url ) throws GPUdbException {
        return isSystemRunning( url, true );
    }


    /**
     * Given a URL, return whether the server is running at that address.
     *
     * This method will log an exception if the running check fails and not try
     * to fail over, unless the problem checking the running status was with
     * authorization, which will result in an exception.
     * 
     * This check is used during the initial connection sequence to determine
     * if an individual node is in a running state.
     * 
     * @param url  The URL to check for
     * @param quickCheck  Whether to perform a shorter connectivity check or not
     *
     * @throws GPUdbException - Throws only {@link GPUdbUnauthorizedAccessException},
     *                          logs other exceptions as warnings
     */
    boolean isSystemRunning( URL url, boolean quickCheck ) throws GPUdbException {
        // Delegate to getSystemRunningStatus and return only the isRunning component
        SystemStatusResult result = getSystemRunningStatus( url, quickCheck );
        return result.isRunning;
    }


    /**
     * Determines whether the cluster at the given URL is usable as the <i>active
     * serving</i> cluster: it must be reachable, running, AND not draining its
     * HA queue.  This is the single acceptance test shared by the initial
     * connection sequence ({@link #init}) and the failover chain
     * ({@link #switchURL}), so that "find the first available server" means the
     * same thing in both places.
     *
     * <p>Note this is deliberately stricter than {@link #isSystemRunning}: a
     * draining cluster <i>is</i> running (its process is up and answers status
     * endpoints) but is not yet ready to serve, so it is not <i>usable</i> and
     * must be skipped when selecting a cluster to route to.
     *
     * <p>Never throws -- any error (including a status-check failure) is treated
     * as "not usable" so callers can use it directly in a loop condition.
     *
     * @param url  the cluster head node URL to check
     * @param quickCheck  whether to use the shorter connectivity check (used by
     *                    the failover loop to keep failover fast)
     * @return true if the cluster is running and not draining
     */
    boolean isClusterUsable( URL url, boolean quickCheck ) {
        try {
            SystemStatusResult result = getSystemRunningStatus( url, quickCheck );
            return result.isRunning
                    && !HA_STATUS_DRAINED_VALUE_DRAINING.equals( result.haStatus );
        } catch ( GPUdbException ex ) {
            GPUdbLogger.warn( String.format(
                    "Cluster at %s deemed not usable: %s", url, ex.getMessage() ) );
            return false;
        }
    }


    /**
     * This method inserts a JSON payload (either a single JSON record or an array) into a Kinetica table
     * @param insertRecordsJsonRequest - an instance of {@link InsertRecordsJsonRequest} class
     * @param jsonOptions - JSON-specific {@link JsonOptions options}; none
     *        currently affect this method, as compression of JSON payloads is
     *        not implemented yet
     * @return - the JSON response as a Map of String to Object.
     * @throws GPUdbException - in case of an error raised by the underlying endpoint
     */
    public Map<String, Object> insertRecordsFromJson(InsertRecordsJsonRequest insertRecordsJsonRequest, JsonOptions jsonOptions) throws GPUdbException {
        if( insertRecordsJsonRequest == null ) {
            throw new GPUdbException("Request object is null");
        }
        return insertRecordsFromJson( insertRecordsJsonRequest.getTableName(),
                insertRecordsJsonRequest.getDataText(),
                jsonOptions,
                insertRecordsJsonRequest.getCreateTableOptions(),
                insertRecordsJsonRequest.getOptions());
    }


    /**
     * This method inserts a JSON payload (either a single JSON record or an array) into a Kinetica table
     * with all default options
     * @param jsonRecords - A single JSON record or an array of records as JSON
     * @param tableName - the table to insert the records into
     *
     * @return - the JSON response as a Map of String to Object.
     * @throws GPUdbException - in case of an error raised by the underlying endpoint
     */
    public Map<String, Object> insertRecordsFromJson(String jsonRecords,
                                                     String tableName) throws GPUdbException {
        return insertRecordsFromJson(jsonRecords, tableName, null, null, null);
    }


    /**
     * This method inserts a JSON payload (either a single JSON record or an array) into a Kinetica table
     * @param jsonRecords - A single JSON record or an array of records as JSON
     * @param tableName - the table to insert the records into
     * @param jsonOptions - JSON-specific {@link JsonOptions options}; none
     *        currently affect this method, as compression of JSON payloads is
     *        not implemented yet
     * @param createTableOptions - an instance of the class
     *        {@link com.gpudb.protocol.InsertRecordsFromPayloadRequest.CreateTableOptions InsertRecordsJsonRequest.CreateTableOptions}
     * @param insertRecordsOptions - an instance of the class
     *        {@link com.gpudb.protocol.InsertRecordsFromPayloadRequest.Options InsertRecordsJsonRequest.Options}
     *
     * @return - the JSON response as a Map of String to Object.
     * @throws GPUdbException - in case of an error raised by the underlying endpoint
     */
    public Map<String, Object> insertRecordsFromJson(String jsonRecords,
                                                     String tableName,
                                                     JsonOptions jsonOptions,
                                                     Map<String, String> createTableOptions,
                                                     Map<String, String> insertRecordsOptions) throws GPUdbException {

        JsonOptions jOpts = jsonOptions == null ? JsonOptions.defaultOptions() : jsonOptions;
        Map<String, String> ctOpts = createTableOptions == null ? new LinkedHashMap<>() : createTableOptions;
        Map<String, String> irOpts = insertRecordsOptions == null ? new LinkedHashMap<>() : new LinkedHashMap<>(insertRecordsOptions);

        if( jsonRecords == null || jsonRecords.isEmpty() ) {
            throw new GPUdbException( "No records to insert" );
        }

        if( tableName == null || tableName.isEmpty() ) {
            throw new GPUdbException( "Table name not given, cannot insert" );
        }

        //Overwrite the value in the map with the `tableName` parameter value
        irOpts.put( "table_name", tableName );

        Map<String, String> combinedOptions = Stream.of(ctOpts, irOpts)
                .flatMap(map -> map.entrySet().stream())
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        Map.Entry::getValue,
                        (value1, value2) -> value1));

        String endpoint = UrlUtils.constructEndpointUrl( "/insert/records/json", combinedOptions );

        return Collections.unmodifiableMap(submitRequest(endpoint, jsonRecords, jOpts.isCompressionOn()));
    }


    /**
     * This method is used by the {@link BulkInserter} to insert a JSON payload
     * (either a single JSON record or an array) into a Kinetica table.
     * 
     * @param url  The head or worker rank URL to use for insert
     * @param jsonRecords  A single JSON record or an array of records as JSON
     * @param tableName  the table to insert the records into
     * @param jsonOptions  JSON-specific {@link JsonOptions options}; e.g.,
     *        whether to validate the JSON before inserting
     * @param insertRecordsOptions  general
     *        {@link com.gpudb.protocol.InsertRecordsFromPayloadRequest.Options options}
     *        for inserting data
     * @param retries  how the request may be re-sent, and the record of what
     *        its re-sends left behind
     *
     * @return - the JSON response as a Map of String to Object.
     * @throws GPUdbException - in case of an error raised by the underlying endpoint
     */
    Map<String, Object> insertRecordsFromJson(
            URL url,
            String jsonRecords,
            String tableName,
            JsonOptions jsonOptions,
            Map<String, String> insertRecordsOptions,
            RequestRetries retries
    ) throws GPUdbException {

        JsonOptions jOpts = jsonOptions == null ? JsonOptions.defaultOptions() : jsonOptions;
        Map<String, String> irOpts = insertRecordsOptions == null ? new LinkedHashMap<>() : new LinkedHashMap<>(insertRecordsOptions);

        if ( jsonRecords == null || jsonRecords.isEmpty() )
            throw new GPUdbException( "No records to insert" );

        if ( tableName == null || tableName.isEmpty() )
            throw new GPUdbException( "Table name not given, cannot insert" );

        //Overwrite the value in the map with the `tableName` parameter value
        irOpts.put( "table_name", tableName );

        String endpoint = UrlUtils.constructEndpointUrl( "/json", irOpts );
        URL endpointUrl = null;
        try {
            endpointUrl = appendPathToURL(url, endpoint);
        } catch (MalformedURLException ex) {
            // There's an error in creating the URL
            throw new GPUdbRuntimeException(ex.getMessage(), ex);
        }

        return Collections.unmodifiableMap(submitRequestRaw(endpointUrl, jsonRecords, jOpts.isCompressionOn(), this.timeout, retries));
    }


    /**
     * This class models the response returned by the method {@link #getRecordsJson}
     * The default constructor is used to create instance whenever there is an error
     * encountered by the method {@link #getRecordsJson}.
     * The all argument constructor is used to return the values in case of a successful
     * execution of the method {@link #getRecordsJson}.
     */
    public static final class GetRecordsJsonResponse {
        private int totalRecords;
        private boolean hasMoreRecords;
        private String jsonRecords;

        public GetRecordsJsonResponse() {
        }


        /**
         * All argument constructor
         * 
         * @param totalRecords - Total number of records returned
         * @param hasMoreRecords - Whether there are more records available or not
         * @param jsonRecords - Records as a JSON array string
         */
        public GetRecordsJsonResponse(int totalRecords, boolean hasMoreRecords, String jsonRecords) {
            this.totalRecords = totalRecords;
            this.hasMoreRecords = hasMoreRecords;
            this.jsonRecords = jsonRecords;
        }


        public int getTotalRecords() {
            return this.totalRecords;
        }


        public boolean hasMoreRecords() {
            return this.hasMoreRecords;
        }


        public String getJsonRecords() {
            return this.jsonRecords;
        }


        @Override
        public String toString() {
            return "GetRecordsJsonResponse [totalRecords=" + this.totalRecords + ", hasMoreRecords=" + this.hasMoreRecords
                    + ", jsonRecords=" + this.jsonRecords + "]";
        }
    }


    /**
     * This method is used to retrieve records from a Kinetica table in the form of
     * a JSON array (stringified). The only mandatory parameter is the 'tableName'.
     * The rest are all optional with suitable defaults wherever applicable.
     * 
     * @param tableName - Name of the table
     * @param columnNames - the columns names to retrieve; a value of null will
     *        return all columns
     * @param offset - the offset to start from
     * @param limit - the maximum number of records
     * 
     * @return - an instance of {@link GetRecordsJsonResponse} class
     * 
     * @throws GPUdbException
     */
    public GetRecordsJsonResponse getRecordsJson(
            final String tableName,
            final List<String> columnNames,
            final long offset,
            final long limit
    ) throws GPUdbException {
        return getRecordsJson(tableName, columnNames, offset, limit, null, null, null);
    }


    /**
     * This method is used to retrieve records from a Kinetica table in the form of
     * a JSON array (stringified). The only mandatory parameter is the 'tableName'.
     * The rest are all optional with suitable defaults wherever applicable.
     * 
     * @param tableName - Name of the table
     * @param columnNames - the columns names to retrieve; a value of null will
     *        return all columns
     * @param offset - the offset to start from
     * @param limit - the maximum number of records
     * @param orderByColumns - the list of columns to order by
     * 
     * @return - an instance of {@link GetRecordsJsonResponse} class
     * 
     * @throws GPUdbException
     */
    public GetRecordsJsonResponse getRecordsJson(
            final String tableName,
            final List<String> columnNames,
            final long offset,
            final long limit,
            final List<String> orderByColumns
    ) throws GPUdbException {
        return getRecordsJson(tableName, columnNames, offset, limit, null, orderByColumns, null);
    }


    /**
     * This method is used to retrieve records from a Kinetica table in the form of
     * a JSON array (stringified). The only mandatory parameter is the 'tableName'.
     * The rest are all optional with suitable defaults wherever applicable.
     * 
     * @param tableName - Name of the table
     * @param columnNames - the columns names to retrieve; a value of null will
     *        return all columns
     * @param offset - the offset to start from
     * @param limit - the maximum number of records
     * @param expression - the filter expression
     * 
     * @return - an instance of {@link GetRecordsJsonResponse} class
     * 
     * @throws GPUdbException
     */
    public GetRecordsJsonResponse getRecordsJson(
            final String tableName,
            final List<String> columnNames,
            final long offset,
            final long limit,
            final String expression
    ) throws GPUdbException {
        return getRecordsJson(tableName, columnNames, offset, limit, expression, null, null);
    }


    /**
     * This method is used to retrieve records from a Kinetica table in the form of
     * a JSON array (stringified). The only mandatory parameter is the 'tableName'.
     * The rest are all optional with suitable defaults wherever applicable.
     * 
     * @param tableName - Name of the table
     * @param columnNames - the columns names to retrieve; a value of null will
     *        return all columns
     * @param offset - the offset to start from
     * @param limit - the maximum number of records
     * @param expression - the filter expression
     * @param orderByColumns - the list of columns to order by
     * 
     * @return - an instance of {@link GetRecordsJsonResponse} class
     * 
     * @throws GPUdbException
     */
    public GetRecordsJsonResponse getRecordsJson(
            final String tableName,
            final List<String> columnNames,
            final long offset,
            final long limit,
            final String expression,
            final List<String> orderByColumns
    ) throws GPUdbException {
        return getRecordsJson(tableName, columnNames, offset, limit, expression, orderByColumns, null);
    }


    /**
     * This method is used to retrieve records from a Kinetica table in the form of
     * a JSON array (stringified). The only mandatory parameter is the 'tableName'.
     * The rest are all optional with suitable defaults wherever applicable.
     * 
     * @param tableName - Name of the table
     * @param columnNames - the columns names to retrieve; a value of null will
     *        return all columns
     * @param offset - the offset to start from
     * @param limit - the maximum number of records
     * @param expression - the filter expression
     * @param havingClause - the having clause
     * 
     * @return - an instance of {@link GetRecordsJsonResponse} class
     * 
     * @throws GPUdbException
     */
    public GetRecordsJsonResponse getRecordsJson(
            final String tableName,
            final List<String> columnNames,
            final long offset,
            final long limit,
            final String expression,
            final String havingClause
    ) throws GPUdbException {
        return getRecordsJson(tableName, columnNames, offset, limit, expression, null, havingClause);
    }


    /**
     * This method is used to retrieve records from a Kinetica table in the form of
     * a JSON array (stringified). The only mandatory parameter is the 'tableName'.
     * The rest are all optional with suitable defaults wherever applicable.
     * 
     * @param tableName - Name of the table
     * @param columnNames - the columns names to retrieve
     * @param offset - the offset to start from
     * @param limit - the maximum number of records
     * @param expression - the filter expression
     * @param orderByColumns - the list of columns to order by
     * @param havingClause - the having clause
     * 
     * @return - an instance of {@link GetRecordsJsonResponse} class
     * 
     * @throws GPUdbException
     */
    @SuppressWarnings("unchecked")
    public GetRecordsJsonResponse getRecordsJson(
            final String tableName,
            final List<String> columnNames,
            final long offset,
            final long limit,
            final String expression,
            final List<String> orderByColumns,
            final String havingClause
    ) throws GPUdbException {

        if ( tableName == null || tableName.length() == 0) {
            throw new GPUdbException( "Table name not given, cannot retrieve records" );
        }

        Map<String, String> grjOpts = new LinkedHashMap<>();

        grjOpts.put( "table_name", tableName );

        if( columnNames != null && columnNames.size() > 0) {
            grjOpts.put("column_names", columnNames.stream().collect(Collectors.joining(",")));
        }

        grjOpts.put("offset", String.valueOf(offset < 0 ? 0 : offset));
        grjOpts.put("limit", String.valueOf(limit < 0 ? GPUdbBase.END_OF_SET : limit));

        if (expression != null && expression.length() > 0 ) {
            grjOpts.put("expression", expression);
        }

        if (orderByColumns != null && orderByColumns.size() > 0 ) {
            grjOpts.put("order_by", orderByColumns.stream().collect(Collectors.joining(",")));
        }

        if ( havingClause != null && havingClause.length() > 0 ) {
            grjOpts.put("having", havingClause);
        }

        String endpoint = UrlUtils.constructEndpointUrl( "/get/records/json", grjOpts );

        String json = submitRequest(endpoint, false);
        TypeReference<HashMap<String,Object>> typeRef
                = new TypeReference<>() {};
        Map<String, Object> response = new HashMap<>();
        try {
            response = JSON_MAPPER.readValue(json.getBytes(StandardCharsets.UTF_8), typeRef);
        } catch (IOException e) {
            throw new GPUdbException("Error reading JSON response", e);
        }


        if (response == null || response.size() == 0 )
            throw new GPUdbException("Empty response from server getting JSON records");

        if( !"OK".equals(response.get("status")))
            throw new GPUdbException("Error getting JSON records: " + response.get("message"));

        int totalRecords = (Integer) ((Map<String,Object>)response.get("data")).get("total_number_of_records");
        boolean hasMoreRecords = (Boolean) ((Map<String,Object>)response.get("data")).get("has_more_records");

        List<Object> recordList = (List<Object>) ((LinkedHashMap<String,Object>)response.get("data")).get("records");
        String jsonRecords = JsonUtils.toJsonString(recordList);

        return new GetRecordsJsonResponse(totalRecords, hasMoreRecords, jsonRecords);
    }


    /**
     * This method is used to send a SQL query to Kinetica and read the records in the returned
     * GPUdbSqlIterator object.  See {@link #query(String, Object, Map)} to execute a SQL statement without reading
     * the resulting data.
     * 
     * @param sql - The SQL query to execute
     * 
     * @return - an instance of {@link GPUdbSqlIterator} class
     * 
     * @throws GPUdbException
     */
    public <T extends Record> GPUdbSqlIterator<T> query(String sql) throws GPUdbException
    {
        return query(sql, null, null);
    }


    /**
     * This method is used to send a SQL query to Kinetica and read the records in the returned
     * GPUdbSqlIterator object.  See {@link #query(String, Object, Map)} to execute a SQL statement without reading
     * the resulting data.
     * 
     * @param sql        - The SQL query to execute
     * @param parameters - Query parameters for the SQL query.  Can be null, a string, or an array or list of strings.
     * 
     * @return - an instance of {@link GPUdbSqlIterator} class
     * 
     * @throws GPUdbException
     */
    public <T extends Record> GPUdbSqlIterator<T> query(String sql, Object parameters) throws GPUdbException
    {
        return query(sql, parameters, null);
    }


    /**
     * This method is used to send a SQL query to Kinetica and read the records in the returned
     * GPUdbSqlIterator object.  See {@link #execute(String)} to execute a SQL statement without reading
     * the resulting data.
     * 
     * @param sql        - The SQL query to execute
     * @param parameters - Query parameters for the SQL query.  Can be null, a string, or an array or list of strings.
     * @param sqlOptions - Optional parameters for the executeSql call.  Can be null.
     * 
     * @return - an instance of {@link GPUdbSqlIterator} class
     * 
     * @throws GPUdbException
     */
    public <T extends Record> GPUdbSqlIterator<T> query(String sql, Object parameters, Map<String, String> sqlOptions) throws GPUdbException
    {
        Map<String, String> sqlOpts = sqlOptions == null ? new HashMap<>() : new HashMap<>(sqlOptions);

        if (!(this instanceof GPUdb))
            throw new GPUdbException("Only supported on GPUdb objects");

        if (parameters instanceof String)
            sqlOpts.put(com.gpudb.protocol.ExecuteSqlRequest.Options.QUERY_PARAMETERS,
                (String)parameters);
        else if (parameters != null)
            sqlOpts.put(com.gpudb.protocol.ExecuteSqlRequest.Options.QUERY_PARAMETERS,
                JsonUtils.toJsonString(parameters));

        return new GPUdbSqlIterator<>((GPUdb)this, sql, sqlOpts);
    }


    /**
     * This method is used to execute a SQL statement (e.g., DML, DDL).  It returns the number of
     * rows affected by the statement.
     * See {@link #query(String, Object, Map)}} to execute a SQL query to read the resulting data records.
     * 
     * @param sql - The SQL query to execute
     * 
     * @return - number of rows affected by the execution of statement
     * 
     * @throws GPUdbException
     */
    public long execute(String sql) throws GPUdbException
    {
        return execute(sql, "", null);
    }


    /**
     * This method is used to execute a SQL statement (e.g., DML, DDL).  It returns the number of
     * rows affected by the statement.
     * See {@link #query(String, Object, Map)} to execute a SQL query to read the resulting data records.
     * 
     * @param sql        - The SQL query to execute
     * @param parameters - Query parameters for the SQL query.  Can be null, a string, or an array or list of strings.
     * 
     * @return - number of rows affected by the execution of statement
     * 
     * @throws GPUdbException
     */
    public long execute(String sql, Object parameters) throws GPUdbException
    {
        return execute(sql, parameters, null);
    }


    /**
     * This method is used to execute a SQL statement (e.g., DML, DDL).  It returns the number of
     * rows affected by the statement.
     * See {@link #query(String, Object, Map)} to execute a SQL query to read the resulting data records.
     * 
     * @param sql        - The SQL query to execute
     * @param parameters - Query parameters for the SQL query.  Can be null, a string, or an array or list of strings.
     * @param sqlOptions - Optional parameters for the executeSql call.  Can be null.
     * 
     * @return - number of rows affected by the execution of statement
     * 
     * @throws GPUdbException
     */
    public long execute(String sql, Object parameters, Map<String, String> sqlOptions) throws GPUdbException
    {
        Map<String, String> sqlOpts = sqlOptions == null ? new HashMap<>() : new HashMap<>(sqlOptions);

        if (!(this instanceof GPUdb))
            throw new GPUdbException("Only supported on GPUdb objects");

        if (parameters instanceof String)
            sqlOpts.put(com.gpudb.protocol.ExecuteSqlRequest.Options.QUERY_PARAMETERS,
                (String)parameters);
        else if (parameters != null)
            sqlOpts.put(com.gpudb.protocol.ExecuteSqlRequest.Options.QUERY_PARAMETERS,
                JsonUtils.toJsonString(parameters));

        ExecuteSqlResponse response = ((GPUdb)this).executeSql(sql, 0, 1, "", null, sqlOpts);
        return response.getCountAffected();
    }


    /**
     * Probe each rank's candidate URLs and record the one that answered.
     *
     * <p>Ordered by <b>host</b> rather than by rank, so that the cost of
     * discovering which host name/IP this client can reach is paid once for the
     * host instead of once for every rank on it.  The first candidate URL that
     * answers for any rank on a host will have its name/IP noted as that host's
     * <b>preferred address</b>, and the host's remaining ranks try their
     * candidate URL on that same address first.
     *
     * <p>Three rules govern what may be concluded, and the asymmetry between
     * them is the whole design:
     *
     * <ul>
     *   <li>A <b>success</b> settles the preferred address for the host, as
     *       every rank binds on every one of its host's interfaces.  It settles
     *       nothing about the other ranks: each has its own port, separately
     *       firewallable, and its own process, separately down.  So every rank
     *       is still probed.</li>
     *   <li>A <b>failure</b> settles nothing at all.  A wrong URL, a blocked
     *       port and a dead process are indistinguishable in the response, so a
     *       failure is never generalized to the address, the host, or the
     *       rank.</li>
     *   <li>The preference is therefore an <b>ordering, not a restriction</b>:
     *       a rank whose preferred address URL fails continues through its own
     *       remaining candidates.</li>
     * </ul>
     *
     * <p>The head node's own address seeds the preference for its host at no
     * cost: this method is only reached by way of a successful properties query
     * against it, so it is a known-good address for whatever host it is on.
     *
     * @param candidateUrls   per-rank candidates, null for a removed rank
     * @param rankHost        rank slot to host index, -1 where not grouped
     * @param headNodeUrl     the address this cluster was just queried through
     * @param selectedOut     receives the worker slots, so that entry {@code i}
     *                        is rank {@code i + 1}; a removed rank is null, and
     *                        an unreachable rank keeps its first candidate so
     *                        the published addresses stay meaningful
     * @param referenceSignature  the identity signature of the cluster being
     *                            probed, or null to accept any address that
     *                            answers; passed through to each rank's search
     *
     * @return whether every live rank answered on some candidate
     */
    private boolean probeRankCandidateUrls( List<List<URL>> candidateUrls, int[] rankHost, URL headNodeUrl,
                                            List<URL> selectedOut, String referenceSignature, List<String> failuresOut ) {

        // Keyed by the full address text, never by URL equality: URL.equals
        // resolves host names, which would make this a series of blocking DNS
        // lookups under the probe lock.
        final Map<String, Boolean> answeredByAddress = new HashMap<>();
        final Map<Integer, String> preferredHostByHost = new HashMap<>();
        final Map<String, Boolean> differentClusterByAddress = new HashMap<>();

        // An address naming more than one host cannot stand for any of them
        final Set<String> nonIdentifying = AddressResolution.getNonIdentifyingHosts( candidateUrls, rankHost );

        // The seed is kept only where it names one of that host's candidates:
        // one that matches none -- a proxy or an alias the caller connected by
        // -- would keep the first answering candidate from being adopted
        if ( (rankHost.length > 0) && (rankHost[0] >= 0) && (headNodeUrl != null)
             && !nonIdentifying.contains( headNodeUrl.getHost() )
             && hostHasCandidate( candidateUrls, rankHost, rankHost[0], headNodeUrl.getHost() ) )
            preferredHostByHost.put( rankHost[0], headNodeUrl.getHost() );

        boolean allReachable = true;

        // Slot 0 is the head rank and is not a worker; it is not probed, and the
        // list handed out starts at rank 1.  See the placeholder convention on
        // getWorkerRankUrls().
        for ( int rank = 1; rank < candidateUrls.size(); ++rank ) {

            final List<URL> candidates = candidateUrls.get( rank );

            if ( candidates == null ) {
                selectedOut.add( null );   // slot kept for a removed rank
                continue;
            }
            if ( candidates.isEmpty() ) {
                // Nothing usable advertised for a live rank:  multi-head is
                // unavailable for the cluster, which is reached through its head node
                GPUdbLogger.debug_with_info( AddressResolution.rankLabel( rank ) + " advertises no usable address" );
                selectedOut.add( null );
                allReachable = false;
                continue;
            }


            final int host = (rank < rankHost.length) ? rankHost[ rank ] : -1;
            final String preferredHost = (host >= 0) ? preferredHostByHost.get( host ) : null;

            final URL answered = getRunningRankUrl(
                    AddressResolution.orderUrlsByPreferredHostFirst( candidates, preferredHost ),
                    answeredByAddress,
                    AddressResolution.rankLabel( rank ),
                    referenceSignature,
                    differentClusterByAddress );

            if ( answered == null ) {
                // Every candidate for this rank failed.  Keep the first so the
                // published addresses still describe what would be used, and
                // report the addresses tried -- a rank can advertise a single
                // malformed address for reasons far removed from the symptom,
                // and naming only the rank cannot be acted on.
                failuresOut.add( AddressResolution.rankLabel( rank ) + " answered on none of " + candidates );
                GPUdbLogger.debug_with_info( AddressResolution.rankLabel( rank ) + " answered on none of " + candidates );
                selectedOut.add( candidates.get( 0 ) );
                allReachable = false;
                continue;
            }

            selectedOut.add( answered );

            // A success settles the address for the host, not the ranks -- and
            // only where the address identifies that host in the first place.
            if ( host >= 0 ) {
                if ( nonIdentifying.contains( answered.getHost() ) )
                    GPUdbLogger.debug_with_info(
                            AddressResolution.rankLabel( rank ) + " answered at <" + answered + ">, which names"
                            + " more than one host; using it for this rank only" );
                else
                    preferredHostByHost.putIfAbsent( host, answered.getHost() );
            }
        }

        return allReachable;
    }  // end probeRankCandidateUrls


    /** Whether any candidate of a rank on the given host names the given host. */
    private static boolean hostHasCandidate( List<List<URL>> candidateUrls, int[] rankHost, int host, String hostName ) {
        for ( int rank = 0; rank < candidateUrls.size() && rank < rankHost.length; ++rank ) {
            if ( rankHost[ rank ] != host || candidateUrls.get( rank ) == null )
                continue;
            for ( URL candidate : candidateUrls.get( rank ) )
                if ( hostName.equals( candidate.getHost() ) )
                    return true;
        }
        return false;
    }  // end hostHasCandidate



    /**
     * Whether a candidate address demonstrably belongs to a different cluster.
     *
     * <p>Rejects on evidence only: a differing signature proves the addresses
     * are different clusters, while a matching one proves nothing and is
     * treated as no objection.  Where the properties cannot be read at all the
     * candidate is accepted, because an unreachable address will fail its own
     * probe and a reachable one that will not answer this is not evidence of
     * anything.
     *
     * <p>Keyed by the full address rather than by host: two clusters on one
     * machine differ by port, and that is the configuration this exists for.
     *
     * @param candidate   an address that has already answered a liveness probe;
     *                    its properties are fetched here, so this costs a round
     *                    trip the first time a given address is judged
     * @param reference   the identity signature of the cluster this connection
     *                    was opened against, from
     *                    {@link AddressResolution#clusterIdentitySignature}; an
     *                    empty or null signature means there is nothing to
     *                    compare against and nothing is rejected
     * @param seen        verdicts already reached, keyed by full address text
     *                    rather than by host, since two clusters on one machine
     *                    differ only by port; both read and written here
     *
     * @return  whether {@code candidate} reported a signature that differs from
     *          {@code reference} -- false where they match, where the signature
     *          could not be read, and where there is no reference to compare to
     */
    private boolean isDifferentCluster( URL candidate, String reference, Map<String, Boolean> seen ) {

        if ( (reference == null) || reference.isEmpty() )
            return false;   // nothing to compare against

        final String address = candidate.toString();
        final Boolean decided = seen.get( address );

        if ( decided != null )
            return decided;

        boolean different = false;

        try {
            final String signature = AddressResolution.clusterIdentitySignature(
                    getSystemProperties( candidate ) );

            different = !signature.isEmpty() && !signature.equals( reference );

            if ( different )
                GPUdbLogger.debug_with_info( "Address <" + candidate + "> answers, but reports a"
                                             + " different cluster than the one reached; skipping it" );
        } catch ( Exception ex ) {
            GPUdbLogger.debug_with_info( "Could not read properties at <" + candidate
                                         + "> to compare clusters: " + ex.getMessage() );
        }

        seen.put( address, different );
        return different;
    }  // end isDifferentCluster

    /**
     * The first of a rank's candidate URLs that answers, or null if none does.
     *
     * <p>The single implementation of "search this rank's addresses", shared by
     * the head-rank check at connect and the per-rank search during a capability
     * probe.  <b>Keep it single.</b>  A second copy is free to disagree about
     * what a failure means -- whether an authorization error ends the search or
     * counts as one unreachable address -- and the two callers would then
     * classify the same cluster differently.
     *
     * <p>Candidates are tried in the order given; applying a host's preferred
     * address is the caller's business, since only the probe has one.
     *
     * @param candidates         the addresses to try, in order
     * @param answeredByAddress  memo shared across ranks, keyed by full address
     *                           text; null where there is nothing to share.
     *                           Never keyed by {@link URL} equality, which
     *                           resolves host names and would make this a series
     *                           of blocking DNS lookups under the probe lock
     * @param what               what is being searched for, for logging
     * @param referenceSignature the identity signature of the cluster this
     *                           connection was opened against, or null to accept
     *                           any address that answers.  Supplied only where
     *                           the locality filter cannot help -- a server on
     *                           this machine, where every advertised address
     *                           looks legitimate and only the cluster's own
     *                           report distinguishes a second instance on
     *                           another port
     * @param differentClusterByAddress  verdicts already reached, keyed by full
     *                           address text; read and written here, and unused
     *                           where {@code referenceSignature} is null
     *
     * @return the candidate that answered AND, where a reference was given, did
     *         not report a different cluster; null if none did
     */
    private URL getRunningRankUrl( List<URL> candidates,
                                         Map<String, Boolean> answeredByAddress,
                                         String what,
                                         String referenceSignature,
                                         Map<String, Boolean> differentClusterByAddress ) {

        for ( URL candidate : candidates ) {
            final String address = candidate.toString();

            Boolean answered = (answeredByAddress == null) ? null : answeredByAddress.get( address );

            if ( answered == null ) {
                answered = isRankRunning( candidate );

                if ( answeredByAddress != null )
                    answeredByAddress.put( address, answered );
            }

            if ( answered ) {
                // Answering is not belonging.  Where the candidate reports a
                // different cluster, treat it as not having answered -- this is
                // the only check that reaches two clusters on one machine,
                // where neither address is remote and the locality filter
                // therefore abstains.
                if ( (referenceSignature != null)
                     && isDifferentCluster( candidate, referenceSignature, differentClusterByAddress ) )
                    continue;

                return candidate;
            }

            GPUdbLogger.debug_with_info( what + " did not answer at <" + candidate + ">" );
        }

        return null;
    }  // end getRunningRankUrl


    /**
     * Whether a rank is running at the given URL; any error means not running.
     *
     * <p>This absorbs an authorization failure along with everything else, which
     * is safe rather than merely convenient: every path reaching here has
     * already queried the cluster's properties through the same credentials, and
     * a connection attempt with bad ones is refused outright before any address
     * is searched.  Where credentials are revoked mid-session the caller's own
     * requests fail loudly at the same time, so nothing is hidden by treating
     * the probe's copy of that failure as unreachable.
     */
    private boolean isRankRunning( URL rankUrl ) {
        try {
            return isSystemRunning( rankUrl );
        } catch ( GPUdbException ex ) {
            // Could not determine it; treat as unreachable, which is the safe
            // direction: it costs multi-head, not the failover.
            GPUdbLogger.debug_with_info( "Rank address <" + rankUrl
                                         + "> could not be probed: " + ex.getMessage() );
            return false;
        }
    }


    /**
     * The host manager address for the host a connection is addressed by.
     *
     * <p>Prefers what the deployment publishes.  The two derived forms are not
     * interchangeable: under httpd every host proxies the host-manager path to
     * the HEAD node's host manager, while the direct port reaches whichever
     * host was addressed -- and a subset of host-manager endpoints are
     * head-only and answer 503 elsewhere.  Deriving therefore picks a host
     * manager rather than an address form, which is not a choice this code is
     * in a position to make.
     *
     * <p>The published {@code conf.host<i>_host_manager_public_url} is not
     * read:  it is configured independently of the head node's address and can
     * name a different host, while the address assembled here reaches the host
     * manager beside the head node the connection already reaches.
     *
     * <p>The derivation rewrites the path where httpd is enabled AND the address
     * carries one -- a caller connected straight to the database port has no
     * path to rewrite, and substituting one would drop any prefix a hosted
     * deployment sits behind.  Otherwise the host manager port is used with no
     * path at all.
     *
     * @param headNodeUrl       the address the connection is made through, whose
     *                          host's host manager is wanted
     * @param isHttpdEnabled    whether the server reports an httpd proxy, which
     *                          governs the derivation only
     * @param systemProperties  the cluster's properties, consulted for the
     *                          published URL and, failing that, for the port
     *
     * @return  the published address for that host where one exists, otherwise
     *          one derived from {@code headNodeUrl}
     *
     * @throws GPUdbException  if the resulting address is malformed
     */
    private URL buildHostManagerUrl( URL headNodeUrl, boolean isHttpdEnabled )
        throws GPUdbException {

        try {
            URL hostManagerUrl;

            // Detecting httpd takes two signals: the server saying it exists,
            // and this caller's own URL carrying a path -- a user on a cluster
            // with httpd enabled may still be connected straight to the
            // database port, and then there is no path to rewrite.
            if ( isHttpdEnabled && !headNodeUrl.getPath().isEmpty() ) {
                hostManagerUrl = new URL(
                        headNodeUrl.getProtocol(),
                        headNodeUrl.getHost(),
                        // the port stays the head rank's; only the path differs
                        headNodeUrl.getPort(),
                        AddressResolution.hostManagerPathFor( headNodeUrl )
                );
            } else {
                // The server's reported port where the caller has not chosen
                // one.  The default is configurable and upgraded deployments
                // are found on other ports, so the literal is not safe to
                // assume -- but an explicit setting is the caller's to keep.
                int port = this.hostManagerPort;

                hostManagerUrl = new URL(
                        headNodeUrl.getProtocol(),
                        headNodeUrl.getHost(),
                        port,
                        ""
                );
            }

            GPUdbLogger.debug_with_info( "Created host manager URL: " + hostManagerUrl );
            return hostManagerUrl;
        } catch ( MalformedURLException ex ) {
            throw new GPUdbException( "Error creating the host manager URL: " + ex.getMessage(), ex );
        }
    }  // end buildHostManagerUrl


    /**
     * The address the cluster's head rank answers on, searched across every
     * address advertised for it rather than only the one selection preferred.
     *
     * <p>This check gates the whole cluster -- failing it costs multi-head on
     * every rank -- so it is the last place a single unreachable address should
     * be taken as final.  The addresses are tried in the order selection
     * established, so the first probe is the one that would have been made
     * anyway and nothing changes for a cluster whose advertised head address
     * works.
     *
     * @param systemProperties  the cluster's properties, re-read for the head
     *                          rank's alternates
     * @param selected          the address selection chose, tried first
     *
     * @return the address that answered, or null if none of them did
          * @param serverIsLocal  whether the address this connection was opened
     *                       through resolves to the machine the client runs on;
     *                       where it does, candidates are compared against the
     *                       cluster's own identity, since no address can be
     *                       ruled out by locality
     */
    private URL resolveReachableHeadNodeUrl( Map<String, String> systemProperties, URL selected,
                                             boolean serverIsLocal ) {

        List<URL> candidates = null;

        try {
            List<List<URL>> retained = AddressResolution.retainMatchingRankCandidateUrls( AddressResolution.extractRankCandidateUrls( systemProperties ), this.hostnameRegex );

            // Same credibility filter as the rank addresses: a candidate that
            // cannot name this server must not be probed, because a probe there
            // answers whenever anything local is listening.
            for ( int rank = 0; rank < retained.size(); ++rank ) {
                retained.set( rank, AddressResolution.retainCredibleUrls(
                        retained.get( rank ), serverIsLocal, "head rank candidate" ) );
            }

            if ( !retained.isEmpty() ) {
                // An address naming several hosts must not be what a cluster
                // comes to be addressed by, so try the ones that name a single
                // host first.  This needs the whole cluster's candidates, not
                // just the head rank's: an address is only ambiguous relative to
                // the other hosts it also appears under.
                final int[] rankHost = AddressResolution.extractRankHostMapping( systemProperties, retained.size() );

                candidates = AddressResolution.orderUrlsByUniqueHostsFirst( retained.get( 0 ), AddressResolution.getNonIdentifyingHosts( retained, rankHost ) );
            }
        } catch ( GPUdbException ex ) {
            // Selection already produced `selected` from these same properties,
            // so a failure re-deriving them means only that there are no
            // alternates to fall through -- not a new reason to refuse.
            GPUdbLogger.debug_with_info( "Could not re-derive head rank candidates: " + ex.getMessage() );
        }

        if ( (candidates == null) || candidates.isEmpty() )
            candidates = Collections.singletonList( selected );

        // The identity comparison is spent only where the locality filter
        // abstains.  Where the server is elsewhere, an address naming this
        // machine has already been removed; where it is here, every address
        // looks legitimate and only the cluster's own report distinguishes a
        // second instance on another port.
        final String reference = serverIsLocal
                ? AddressResolution.clusterIdentitySignature( systemProperties ) : null;

        return getRunningRankUrl( candidates, null, "Head rank", reference, new HashMap<>() );
    }  // end resolveReachableHeadNodeUrl


    /**
     * Builds a cluster's record from the properties read through the address
     * it was reached at.
     *
     * <p>The record carries that address as the cluster's head node URL -- the
     * one address with an authority behind it:  the caller gave it, or the ring
     * named it, and the cluster's own properties arrived through it -- every
     * host the cluster advertises, so that a ring naming it by any of them
     * finds this record, and the host manager URL assembled from the address.
     * It carries no rank list:  rank addresses are established only by the
     * probe an arrival owes, because none has been vetted here and the
     * topology may have changed by the time the cluster is visited.
     *
     * @param url               the address the cluster was reached at
     * @param systemProperties  the cluster's properties, as reported through
     *                          {@code url}
     *
     * @return a ClusterAddressInfo object
     *
     * @throws GPUdbException   if the host manager URL cannot be built, or the
     *                          cluster's hosts cannot be read from its properties
     */
    private ClusterAddressInfo createClusterAddressInfo( URL url, Map<String, String> systemProperties )
        throws GPUdbException {

        GPUdbLogger.debug_with_info( "Establishing a cluster record associated with URL: " + url );

        boolean isHttpdEnabled = AddressResolution.getIsHttpdEnabled(systemProperties);

        // Every host the cluster advertises -- the ones a probe may later pass
        // over included -- plus the one it was reached at, so that a ring
        // naming the cluster by any of them finds this record
        Set<String> clusterHostnames = AddressResolution.getHostNamesFromSystemProperties( systemProperties, null );
        clusterHostnames.addAll( AddressResolution.advertisedHosts( systemProperties ) );
        clusterHostnames.add( url.getHost() );

        // Create the host manager URL
        URL hostManagerUrl = buildHostManagerUrl( url, isHttpdEnabled );

        // Create an object to store all the information about this cluster
        ClusterAddressInfo clusterInfo = new ClusterAddressInfo(
                url,
                systemProperties,
                new ArrayList<>(),
                clusterHostnames,
                hostManagerUrl
        );

        // Check if this cluster is the primary cluster
        if ( !this.primaryUrlHostname.isEmpty()
            && clusterInfo.doesClusterContainNode( this.primaryUrlHostname ) ) {
            // Yes, it is; mark this cluster as the primary cluster
            clusterInfo.setIsPrimaryCluster( true );
            GPUdbLogger.debug_with_info( "Marked this cluster as primary" );
        }

        return clusterInfo;
    }  // end createClusterAddressInfo


    /**
     * Parse the given list of URLs which may have, in any order, URLs
     * for head node (rank-0) or worker ranks of any number of clusters.
     * Sort it all out and save information in a list of objects each
     * of which stores all pertinent information on a given cluster.
     *
     * If the first attempt fails, do this for a set period of initial
     * connection attempt timeout, as many times as is possible.
     *
     * ***This method should be called from the constructor initialization
     *    method only!***
     */
    private synchronized void processUrls( List<URL> urls ) throws GPUdbException {

        // The wait before the first retry, doubled after each; every wait is
        // capped at the time left before the connection attempt time-out
        long reattemptWaitMs = 60_000;

        // We need to keep an eye on the clock (do NOT use
        // System.currentTimeMillis() as that often gets adjusted by the
        // operating system)
        final long startTime = System.nanoTime();

        while ( true ) {
            try {
                // Parse the URLs (a single attempt)
                GPUdbLogger.debug_with_info( "Attempting to parse the user-given URLs: " + urls.toString() );
                this.processClusterInformationForAllUrls( urls );
                GPUdbLogger.debug_with_info( "Processed the cluster URLs successfully: " + this.hostAddresses.toString() );
                return; // one successful attempt is all we need
            } catch ( GPUdbException ex ) {
                if ( ex instanceof GPUdbUnauthorizedAccessException ) {
                    GPUdbLogger.error("Got Unauthorized while communicating to server, cannot proceed ..");
                    throw ex;
                }

                // The pass that records the URLs as given has nothing left to
                // fall back to
                if ( this.discoveryOwed )
                    throw ex;

                GPUdbLogger.debug_with_info( "Attempt at parsing URLs failed: " + ex.getMessage() );

                final long remainingMs = (this.initialConnectionAttemptTimeoutNS - (System.nanoTime() - startTime)) / 1_000_000L;
                if ( (this.initialConnectionAttemptTimeoutNS == 0) || (remainingMs <= 0) ) {
                    // Not knowing is not evidence:  the clusters are recorded
                    // as given, discovery is owed, and the next probe of a
                    // cluster acquires what it would have
                    GPUdbLogger.warn( "Discovery did not complete and is not retried now ("
                                      + ((this.initialConnectionAttemptTimeoutNS == 0)
                                         ? "the initial connection attempt timeout is 0"
                                         : "the initial connection attempt timeout has elapsed")
                                      + "); connecting to the given URLs as given, and retrying discovery"
                                      + " at the next probe: " + ex.getMessage() );
                    this.discoveryOwed = true;
                    continue;
                }

                // Wait the lesser of the interval and the time left, then try
                // again with twice the interval
                final long sleepMs = Math.min( reattemptWaitMs, remainingMs );
                GPUdbLogger.warn( String.format(
                        "Attempt at parsing user given URLs %s failed; waiting %s before retrying: %s",
                        Arrays.toString( urls.toArray() ), describeWait( sleepMs ), ex.getMessage() ) );
                try {
                    Thread.sleep( sleepMs );
                } catch ( InterruptedException ex2 ) {
                    Thread.currentThread().interrupt();
                    GPUdbLogger.debug_with_info( "Sleep interrupted (" + ex2.getMessage() + "); throwing exception" );
                    throw new GPUdbException( "Initial parsing of user given URLs interrupted: " + ex2.getMessage(), ex2 );
                }
                reattemptWaitMs = 2 * reattemptWaitMs;
            }
        }
    }   // end processUrls


    /** A wait, in the unit that reads naturally for its length. */
    private static String describeWait( long ms ) {
        if ( (ms >= 60_000) && (ms % 60_000 == 0) )
            return (ms / 60_000) + " minute(s)";
        if ( ms >= 1_000 )
            return String.format( "%.1f second(s)", ms / 1000.0 );
        return ms + " ms";
    }


    /**
     * Records a cluster that answered the status check but whose properties
     * could not be read, or whose record could not be built from them, by the
     * address it was reached at and the state the status check returned.  The
     * connection does not start on such a cluster; the probe an arrival owes
     * reads its properties again.
     */
    private void recordClusterWithoutProperties( URL url, String haStatus, boolean isUserGivenUrl,
                                                 List<Integer> clusterIndicesOfUserGivenURLs, String reason )
        throws GPUdbException {
        ClusterAddressInfo clusterInfo = new ClusterAddressInfo( url, this.hostManagerPort );
        clusterInfo.setHaStatus( haStatus );
        clusterInfo.setPropertiesUnread( true );
        if ( !this.primaryUrlHostname.isEmpty() && clusterInfo.doesClusterContainNode( this.primaryUrlHostname ) )
            clusterInfo.setIsPrimaryCluster( true );
        if ( isUserGivenUrl )
            clusterIndicesOfUserGivenURLs.add( this.hostAddresses.size() );
        this.hostAddresses.add( clusterInfo );
        GPUdbLogger.warn( "Recorded the cluster at " + (isUserGivenUrl ? "user-given" : "server-known") + " URL " + url
                          + " without its properties; the connection will not start on it, and its properties"
                          + " are read again when a fail-over lands on it: " + reason );
    }  // end recordClusterWithoutProperties


    /**
     * Appends the HA ring head nodes from the given system properties map to
     * the given queue.
     *
     * @param systemProperties  the cluster's properties, as read
     * @param urlQueue          the discovery queue, which the head nodes not
     *                          yet known are appended to
     *
     * @throws GPUdbException  if the ring's head nodes cannot be read from the
     *         properties, a hostname regex that matches none of a member's
     *         addresses included
     */
    private void queueHARingHeadNodes( Map<String, String> systemProperties, Deque<URL> urlQueue,
                                       Map<String, List<URL>> peerAlternates )
        throws GPUdbException {

        List<List<URL>> peers = AddressResolution.getHARingHeadNodeCandidates( systemProperties, this.hostnameRegex );
        GPUdbLogger.debug_with_info( "Got HA ring head node URLs: " + peers );
        // An address the ring advertises under several peers names none of
        // them, so it cannot say a peer is known
        final Set<String> shared = AddressResolution.hostsSharedByRingPeers( peers );
        for ( List<URL> peer : peers ) {
            // A peer is known by any of its own addresses, as a cluster's
            // record carries every address advertised for its head rank
            boolean known = false;
            for ( URL haUrl : peer )
                known |= !shared.contains( haUrl.getHost() )
                         && (getIndexOfClusterContainingNode( haUrl.getHost() ) != -1);
            if ( known ) {
                GPUdbLogger.debug_with_info(String.format("HA ring head node URLs %s found in known clusters; skipping", peer));
                continue;
            }
            // Not encountered yet:  queue its first address, and keep the rest
            // to fall back through should that one not answer
            URL first = peer.get( 0 );
            if ( !urlQueue.contains( first ) ) {
                urlQueue.add( first );
                peerAlternates.put( first.toString(), peer.subList( 1, peer.size() ) );
                GPUdbLogger.debug_with_info(String.format("HA ring head node URL %s not found in known clusters; adding to queue to process (alternates: %s)",
                                                          first, peer.subList( 1, peer.size() )));
            }
        }

        GPUdbLogger.debug_with_info(String.format(
                "URLs queue after processing this HA ring's head node URLs (size %d): %s",
                urlQueue.size(), Arrays.toString(urlQueue.toArray())
        ));
    }  // end queueHARingHeadNodes


    /**
     * Queues the next of a ring peer's advertised addresses after the one
     * tried did not answer, so that the peer is recorded as down only once
     * none of them did.
     *
     * @return  whether another address was queued
     */
    private static boolean queueNextAlternate( URL tried, Deque<URL> urlQueue, Map<String, List<URL>> peerAlternates ) {
        List<URL> rest = peerAlternates.remove( tried.toString() );
        if ( (rest == null) || rest.isEmpty() )
            return false;
        URL next = rest.get( 0 );
        peerAlternates.put( next.toString(), rest.subList( 1, rest.size() ) );
        urlQueue.add( next );
        GPUdbLogger.debug_with_info( "Ring peer did not answer at " + tried + "; trying it at " + next );
        return true;
    }  // end queueNextAlternate


    /**
     * Parse the given list of URLs which may have, in any order, URLs
     * for head node (rank-0) or worker ranks of any number of clusters.
     * Sort it all out and save information in a list of objects each
     * of which stores all pertinent information on a given cluster.
     *
     * ***This method should be called from the constructor initialization
     *    method only (via processUrls, not directly)!***
     */
    private synchronized void processClusterInformationForAllUrls( List<URL> urls )
        throws GPUdbException {

        this.hostAddresses = new ArrayList<>();

        // Convert the list of URLs to a set (to remove duplicates) and then
        // into a queue (so that we can add HA ring addresses as we get them
        // from servers and add them to the end of the queue while iterating
        // over it--other forms of collections don't allow for it)
        ArrayDeque<URL> urlQueue = new ArrayDeque<>( urls.stream().distinct().collect(Collectors.toList()) );

        // If a fully qualified URL is given for the primary URL, process
        // that, too.  The hostname regex never applies to a caller-given URL,
        // the primary included
        String primaryUrlStr = this.options.getPrimaryUrl();

        // Save the hostname of the primary URL (which could be an empty string)
        this.primaryUrlHostname = primaryUrlStr;
        if ( !primaryUrlStr.isEmpty() ) {

            try {
                // If it's a full URL, add it to the queue for processing
                URL primaryUrl = new URL( primaryUrlStr );

                // Add this URL to the list of URLs to process if it's not
                // already in it
                if ( !urlQueue.contains( primaryUrl ) ) {
                    GPUdbLogger.debug_with_info( "Primary URL not in user-given URLs; adding it");
                    urlQueue.add( primaryUrl );
                }

                // Save just the hostname of the primary cluster's URL for
                // future use
                this.primaryUrlHostname = primaryUrl.getHost();
            } catch (MalformedURLException ex) {
                // No-op if it's not a fully qualified URL (e.g. the user
                // may have only given a hostname)
            }
        }

        GPUdbLogger.debug_with_info(String.format("Consolidated list of %d URLs to process: %s", urlQueue.size(), Arrays.toString( urlQueue.toArray() )));

        // We will store API-discovered URLs even if we cannot communicate with
        // any server at that address (it might be temporarily down)
        // The remaining advertised addresses of each ring peer queued, by the
        // address queued, to fall back through should it not answer
        Map<String, List<URL>> peerAlternates = new HashMap<>();
        int numUserGivenURLs    = urlQueue.size();
        int numProcessedURLs    = 0;
        boolean isUserGivenUrl  = true;

        // We need to keep track of whether all the user given URLs all belong
        // to the same cluster (for the purpose of primary choosing)
        List<Integer> clusterIndicesOfUserGivenURLs = new ArrayList<>();

        // Parse each user given URL (until the queue is empty)
        while ( !urlQueue.isEmpty() ) {
            URL url = urlQueue.remove();
            String urlStr = url.toString();

            // Figure out if this URL is user-given or discovered by the API
            if (numProcessedURLs >= numUserGivenURLs)
                isUserGivenUrl = false;

            ++numProcessedURLs;

            GPUdbLogger.debug_with_info(String.format(
                    "Processing %s URL: %s; remaining %d URL(s): %s",
                    isUserGivenUrl ? "user-given" : "server-known", urlStr, urlQueue.size(), Arrays.toString(urlQueue.toArray())
            ));

            // Skip processing this URL if the hostname/IP address is used in
            // any of the known (already registered) clusters
            int indexOfHostnameInRing = getIndexOfClusterContainingNode( url.getHost() );
            if ( indexOfHostnameInRing != -1 ) {

                // Save that this user given URL belongs to an existing cluster
                if ( isUserGivenUrl ) {
                    GPUdbLogger.debug_with_info(String.format(
                            "Skipping URL %s (already found); adding index %d to user-given processed cluster list",
                            urlStr, indexOfHostnameInRing
                    ));
                    clusterIndicesOfUserGivenURLs.add( indexOfHostnameInRing );
                } else {
                    GPUdbLogger.debug_with_info(String.format("Skipping URL %s (already found)", urlStr));
                } // end if

                continue;
            }

            // Skip auto-discovery of cluster information if the user says so
            if ( this.disableAutoDiscovery || this.discoveryOwed ) {

                if ( isUserGivenUrl ) {
                    GPUdbLogger.debug_with_info(String.format(
                            "Skipping connect verification of user-given URL %s (auto-discovery disabled); adding index %d to user-given processed cluster list",
                            urlStr, this.hostAddresses.size()
                    ));

                    // Mark this user-given URL as a valid cluster
                    clusterIndicesOfUserGivenURLs.add( this.hostAddresses.size() );
                } else {
                    GPUdbLogger.debug_with_info(String.format("Skipping connect verification of server-known URL %s (auto-discovery disabled)", urlStr));
                } // end if

                // Create a cluster info object with just the given URL and the
                // host manager port in the option
                ClusterAddressInfo clusterInfo = new ClusterAddressInfo(url, this.hostManagerPort);
                this.hostAddresses.add( clusterInfo );
                GPUdbLogger.debug_with_info( "Added cluster: " + clusterInfo.toString() );
                continue; // skip to the next URL
            }

            // Check system status and get HA status in a single call
            // Skip processing this URL if Kinetica is not running at this address
            // but create the 'ClusterAddressInfo' instance for it. It is not known
            // at this point in time whether it could come up later or not.
            SystemStatusResult statusResult = getSystemRunningStatus( url, false );
            if ( !statusResult.isRunning ) {
                // A ring peer with another advertised address is tried there
                // before being recorded as down
                if ( !isUserGivenUrl && queueNextAlternate( url, urlQueue, peerAlternates ) )
                    continue;

                // Whether this URL has been discovered by the API or given by
                // the user, add it to the cluster list anyway
                ClusterAddressInfo clusterInfo = new ClusterAddressInfo(url, this.hostManagerPort);
                // Store the HA status even for non-running clusters (if available)
                clusterInfo.setHaStatus( statusResult.haStatus );
                this.hostAddresses.add( clusterInfo );

                GPUdbLogger.debug_with_info( String.format("Added non-running cluster with %s URL: %s (haStatus=%s)", isUserGivenUrl ? "user-given" : "server-known", urlStr, statusResult.haStatus) );

                continue;
            }

            // Store the HA status from the status check for use after cluster info creation
            String haStatusFromStatusCheck = statusResult.haStatus;

            // Get system properties of the cluster.  A cluster that answered
            // the status check but whose properties could not be read stays in
            // the ring, recorded by the address it was reached at with the
            // state the status check returned:  the connection does not start
            // on it, and the probe an arrival owes reads its properties again
            Map<String, String> systemProperties = null;
            try {
                systemProperties = getSystemProperties( url );
            } catch ( GPUdbException ex ) {
                // A ring peer with another advertised address is tried
                // there before being recorded without its properties
                if ( !isUserGivenUrl && queueNextAlternate( url, urlQueue, peerAlternates ) )
                    continue;
                recordClusterWithoutProperties( url, haStatusFromStatusCheck, isUserGivenUrl, clusterIndicesOfUserGivenURLs,
                                                "its system properties could not be read: " + ex.getMessage() );
                continue;
            }

            // Build this cluster's record and queue its ring peers.  A record
            // that cannot be built costs this URL its properties, not its
            // place in the ring:  it is recorded as one whose properties were
            // not read, and the probe an arrival owes reads them again
            ClusterAddressInfo clusterInfo;
            try {
                clusterInfo = createClusterAddressInfo( url, systemProperties );
            } catch ( GPUdbException ex ) {
                recordClusterWithoutProperties( url, haStatusFromStatusCheck, isUserGivenUrl, clusterIndicesOfUserGivenURLs,
                                                "its cluster record could not be built: " + ex.getMessage() );
                continue;
            }

            // Store the HA status from the earlier status check
            clusterInfo.setHaStatus( haStatusFromStatusCheck );

            if ( isUserGivenUrl )
                clusterIndicesOfUserGivenURLs.add( this.hostAddresses.size() );

            this.hostAddresses.add( clusterInfo );

            GPUdbLogger.debug_with_info(String.format("Added URL %s -> cluster %s", urlStr, clusterInfo.toString()));

            // Queue the ring's other head nodes.  A ring that cannot be read
            // costs the peers, not this cluster
            try {
                queueHARingHeadNodes( systemProperties, urlQueue, peerAlternates );
            } catch ( GPUdbException ex ) {
                GPUdbLogger.warn( "Could not read the HA ring head nodes advertised by " + urlStr + ": " + ex.getMessage() );
            }
        }   // end while

        // Check that we have got at least one working URL
        if ( getHARingSize() == 0 ) {
            GPUdbLogger.error( "No clusters found at user given URLs " + urls.toString() + "!");
            throw new GPUdbException( "Could not connect to any working Kinetica server, given URLs: " + urls.toString() );
        }

        // Set the primary cluster & head node
        if ( getHARingSize() == 1 ) {

            // Mark the single cluster as the primary cluster
            this.hostAddresses.get( 0 ).setIsPrimaryCluster( true );

            // Update the primary cluster head node hostname
            final String oldPrimaryUrl = this.options.getPrimaryUrl();
            final URL newPrimaryUrl = this.hostAddresses.get(0).getActiveHeadNodeUrl();
            this.primaryUrlHostname = newPrimaryUrl.getHost();

            // Also save it in the options for the future
            this.options.setPrimaryUrl( newPrimaryUrl.toString() );
            GPUdbLogger.debug_with_info(String.format(
                    "Updated primary URL %s -> %s for single-cluster connection",
                    oldPrimaryUrl, newPrimaryUrl
            ));
        } else {
            // If the user has not given any primary host AND all the user
            // given URLs belong to a single cluster, set that as the primary
            if ( this.primaryUrlHostname.isEmpty() ) {

                boolean allUrlsInSameCluster = (new HashSet<>(clusterIndicesOfUserGivenURLs).size() == 1 );

                if ( allUrlsInSameCluster ) {
                    int primaryIndex = clusterIndicesOfUserGivenURLs.get( 0 );

                    // Save the hostname of the newly identified primary cluster
                    final String oldPrimaryUrl = this.options.getPrimaryUrl();
                    final URL newPrimaryUrl = this.hostAddresses.get(primaryIndex).getActiveHeadNodeUrl();
                    this.primaryUrlHostname = newPrimaryUrl.getHost();

                    // Also save it in the options
                    this.options.setPrimaryUrl( newPrimaryUrl.toString() );
                    GPUdbLogger.debug_with_info(String.format(
                            "Updated primary host name %s -> %s for multi-cluster connection",
                            oldPrimaryUrl, newPrimaryUrl
                    ));
                } else {
                    GPUdbLogger.debug_with_info( "Could not update primary host name for multi-cluster connection, as user-given URLs belong to different clusters" );
                } // end innermost if
            }   // end if
        }   // end if

        // Flag the primary cluster as such and ensure it's the first element in
        // this.hostAddresses
        // ----------------------------------------------------------------------
        if (this.primaryUrlHostname != null && !this.primaryUrlHostname.isEmpty()) {

            // Check if the primary host exists in the list of user given hosts
            int primaryIndex = getIndexOfClusterContainingNode( this.primaryUrlHostname );
    
            GPUdbLogger.debug_with_info( "Checking if the primary cluster is in the ring; index: " + primaryIndex );
            if ( primaryIndex != -1 ) {
                GPUdbLogger.debug_with_info( "Setting that cluster as primary");
                // There is a match; mark the respective cluster as the primary cluster
                this.hostAddresses.get( primaryIndex ).setIsPrimaryCluster( true );
    
                if ( primaryIndex > 0 ) {
                    GPUdbLogger.debug_with_info( "Moving primary cluster to the front of the list" );
                    // Note: Do not combine the nested if with the top level if; will change
                    //       logic and may end up getting duplicates of the primary URL
    
                    // Move the primary URL to the front of the list
                    this.hostAddresses.add(0, this.hostAddresses.remove(primaryIndex));
                }
            }
            else {
                // Note that if no primary URL is specified by the user, then primaryIndex
                // above would be -1; but we need not handle that case since it would be
                // a no-op
                GPUdbLogger.debug_with_info(String.format("Designated primary cluster with host %s not found in cluster list.", this.primaryUrlHostname ));
            }
        }

        // Randomize the URL indices taking care that the primary cluster is
        // always at the front
        initializeHAFailoverURLs();
    }   // end processClusterInformationForAllUrls


    /**
     * Construct the list of high availability URL indices for fail-over.
     * 
     * If using a random fail-over scheme, shuffle the URLs, not including the
     * URL for the primary cluster (in the first slot), if given.
     */
    private void initializeHAFailoverURLs() {
        synchronized (this.haUrlIndices) {
            // Re-create the list of HA URL indices (automatically in an
            // monotonically increasing order)
            this.haUrlIndices.clear();
            for ( int i = 0; i < getHARingSize(); ++i ) {
                this.haUrlIndices.add( i );
            }

            // If the user chose to failover in a random fashion, we need to
            // shuffle the list (while ensure the primary always gets chosen
            // first)
            if ( this.haFailoverOrder == HAFailoverOrder.RANDOM ) {
                if ( this.primaryUrlHostname.isEmpty() ) {
                    GPUdbLogger.debug_with_info( "Randomizing all clusters for HA failover--no primary host given");
                    // We don't have any primary URL; so treat all URLs similarly
                    // Randomly order the HA clusters and pick one to start working with
                    Collections.shuffle( this.haUrlIndices );
                } else {
                    GPUdbLogger.debug_with_info( "Randomizing all cluster for HA failover except for primary host " + this.primaryUrlHostname );
                    // Shuffle from the 2nd element onward, only if there are more than
                    // two elements, of course
                    if ( this.haUrlIndices.size() > 2 ) {
                        Collections.shuffle( this.haUrlIndices.subList( 1, this.haUrlIndices.size() ) );
                    }
                }
            }
        }

        // This will keep track of which cluster to pick next (an index of
        // randomly shuffled indices)
        setCurrClusterIndexPointer( 0 );
    }   // end initializeHAFailoverURLs



    // Type Management
    // ---------------

    /**
     * Adds a type descriptor for a GPUdb type (excluding types of join tables),
     * identified by a type ID, to the known type list. If that type is
     * subsequently encountered in results from a GPUdb request for which an
     * explicit type descriptor is not provided, the specified type descriptor
     * will be used for decoding.
     *
     * @param typeId          the type ID of the type in GPUdb (must not be the
     *                        type of a join table)
     * @param typeDescriptor  the type descriptor to be used for decoding the
     *                        type
     *
     * @throws IllegalArgumentException if {@code typeDescriptor} is not a
     * {@link Schema}, {@link Type}, {@link TypeObjectMap}, or {@link Class}
     * that implements {@link IndexedRecord}
     */
    @SuppressWarnings("rawtypes")
    public void addKnownType(String typeId, Object typeDescriptor) {
        if (typeDescriptor == null)
            this.knownTypes.remove(typeId);
        else
            if (
                typeDescriptor instanceof Schema ||
                typeDescriptor instanceof Type ||
                typeDescriptor instanceof TypeObjectMap ||
                typeDescriptor instanceof Class && IndexedRecord.class.isAssignableFrom((Class)typeDescriptor)
            )
                this.knownTypes.put(typeId, typeDescriptor);
            else
                throw new IllegalArgumentException("Type descriptor must be a Schema, Type, TypeObjectMap, or Class implementing IndexedRecord.");
    }


    /**
     * Adds a type object map for the specified class as a type descriptor for
     * a GPUdb type, identified by a type ID, to the known type list, and also
     * adds the type object map to the known type object map list. If either the
     * type or the specified class is subsequently encountered in a GPUdb
     * request for which an explicit type object map is not provided, or in its
     * results, the specified type object map will be used for decoding and
     * encoding.
     *
     * @param <T>            the class
     * @param typeId         the type ID of the type in GPUdb
     * @param objectClass    the class
     * @param typeObjectMap  the type object map to be used for encoding and
     *                       decoding
     */
    public <T> void addKnownType(String typeId, Class<T> objectClass, TypeObjectMap<T> typeObjectMap) {
        addKnownType(typeId, typeObjectMap);
        addKnownTypeObjectMap(objectClass, typeObjectMap);
    }


    /**
     * Adds a type descriptor for the GPUdb type stored in the specified table
     * to the known type list. If that type is subsequently encountered in
     * results from a GPUdb request for which an explicit type descriptor is not
     * provided, the specified type descriptor will be used for decoding. Note
     * that this method makes a request to GPUdb to obtain table information.
     *
     * @param tableName       the name of the table in GPUdb
     * @param typeDescriptor  the type descriptor to be used for decoding the
     *                        type
     *
     * @throws IllegalArgumentException if {@code typeDescriptor} is not a
     * {@link Schema}, {@link Type}, {@link TypeObjectMap}, or {@link Class}
     * that implements {@link IndexedRecord}
     *
     * @throws GPUdbException if the table does not exist or is not homogeneous,
     * or if an error occurs during the request for table information
     */
    @SuppressWarnings("rawtypes")
    public void addKnownTypeFromTable(String tableName, Object typeDescriptor) throws GPUdbException {
        if (
                typeDescriptor == null ||
                typeDescriptor instanceof Schema ||
                typeDescriptor instanceof Type ||
                typeDescriptor instanceof TypeObjectMap ||
                typeDescriptor instanceof Class && IndexedRecord.class.isAssignableFrom((Class)typeDescriptor)
        ) {
            ShowTableResponse response = ownRead( () -> submitRequest("/show/table", new ShowTableRequest(tableName, null), new ShowTableResponse(), false) );

            if (response.getTypeIds().isEmpty()) {
                throw new GPUdbException("Table " + tableName + " does not exist.");
            }

            List<String> typeIds = response.getTypeIds();
            String typeId = typeIds.get(0);

            for (int i = 1; i < typeIds.size(); i++) {
                if (!typeIds.get(i).equals(typeId)) {
                    throw new GPUdbException("Table " + tableName + " is not homogeneous.");
                }
            }

            if (typeDescriptor == null) {
                this.knownTypes.remove(typeId);
            } else {
                this.knownTypes.put(typeId, typeDescriptor);
            }
        } else {
            throw new IllegalArgumentException("Type descriptor must be a Schema, Type, TypeObjectMap, or Class implementing IndexedRecord.");
        }
    }


    /**
     * Adds a type object map for the specified class as a type descriptor for
     * the GPUdb type stored in the specified table to the known type list, and
     * also adds the type object map to the known type object map list. If
     * either the type or the specified class is subsequently encountered in
     * a GPUdb request for which an explicit type object map is not provided, or
     * in its results, the specified type object map will be used for decoding
     * and encoding. Note that this method makes a request to GPUdb to obtain
     * table information.
     *
     * @param <T>            the class
     * @param tableName      the name of the table in GPUdb
     * @param objectClass    the class
     * @param typeObjectMap  the type object map to be used for encoding and
     *                       decoding
     *
     * @throws GPUdbException if the table does not exist or is not homogeneous,
     * or if an error occurs during the request for information
     */
    public <T> void addKnownTypeFromTable(String tableName, Class<T> objectClass, TypeObjectMap<T> typeObjectMap) throws GPUdbException {
        addKnownTypeFromTable(tableName, typeObjectMap);
        addKnownTypeObjectMap(objectClass, typeObjectMap);
    }


    /**
     * Adds a type object map for the specified class to the known type object
     * map list. If that class is subsequently encountered in a GPUdb request
     * for which an explicit type object map is not provided, the specified type
     * object map will be used for encoding.
     *
     * @param <T>            the class
     * @param objectClass    the class
     * @param typeObjectMap  the type object map to be used for encoding
     */
    public <T> void addKnownTypeObjectMap(Class<T> objectClass, TypeObjectMap<T> typeObjectMap) {
        if (typeObjectMap == null) {
            this.knownTypeObjectMaps.remove(objectClass);
        } else {
            this.knownTypeObjectMaps.put(objectClass, typeObjectMap);
        }
    }


    // Helper functions
    // ----------------

    protected <T> List<T> decode(Object typeDescriptor, List<ByteBuffer> data) throws GPUdbException {
        return Avro.decode(typeDescriptor, data, this.threadCount, this.executor);
    }


    protected <T> List<T> decode(String typeId, List<ByteBuffer> data) throws GPUdbException {
        return Avro.decode(getTypeDescriptor(typeId), data, this.threadCount, this.executor);
    }


    protected <T> List<T> decode(List<String> typeIds, List<ByteBuffer> data) throws GPUdbException {
        List<T> result = new ArrayList<>(data.size());

        if (!data.isEmpty()) {
            String lastTypeId = typeIds.get(0);
            int start = 0;

            for (int i = 1; i < data.size(); i++) {
                String typeId = typeIds.get(i);

                if (!typeId.equals(lastTypeId)) {
                    result.addAll(Avro.<T>decode(getTypeDescriptor(lastTypeId), data, start, i - start, this.threadCount, this.executor));
                    lastTypeId = typeId;
                    start = i;
                }
            }

            result.addAll(Avro.<T>decode(getTypeDescriptor(lastTypeId), data, start, data.size() - start, this.threadCount, this.executor));
        }

        return result;
    }


    protected <T> List<List<T>> decodeMultiple(Object typeDescriptor, List<List<ByteBuffer>> data) throws GPUdbException {
        List<List<T>> result = new ArrayList<>(data.size());

        for (List<ByteBuffer> datum : data) {
            result.add(Avro.<T>decode(typeDescriptor, datum, this.threadCount, this.executor));
        }

        return result;
    }


    protected <T> List<List<T>> decodeMultiple(List<String> typeIds, List<List<ByteBuffer>> data) throws GPUdbException {
        List<List<T>> result = new ArrayList<>(data.size());

        for (int i = 0; i < data.size(); i++) {
            result.add(Avro.<T>decode(getTypeDescriptor(typeIds.get(i)), data.get(i), this.threadCount, this.executor));
        }

        return result;
    }


    @SuppressWarnings("unchecked")
    protected <T> List<ByteBuffer> encode(List<T> data) throws GPUdbException {
        if (data == null || data.isEmpty()) {
            return new ArrayList<>();
        }

        T object = data.get(0);

        if (object instanceof IndexedRecord) {
            return Avro.encode((List<? extends IndexedRecord>)data, this.threadCount, this.executor).getLeft();
        }
        return Avro.encode((TypeObjectMap<T>)getTypeObjectMap(object.getClass()), data, this.threadCount, this.executor).getLeft();
    }


    protected <T> List<ByteBuffer> encode(TypeObjectMap<T> typeObjectMap, List<T> data) throws GPUdbException {
        return Avro.encode(typeObjectMap, data == null ? new ArrayList<>() : data, this.threadCount, this.executor).getLeft();
    }


    protected Object getTypeDescriptor(String typeId) throws GPUdbException {
        Object typeDescriptor = this.knownTypes.get(typeId);

        if (typeDescriptor != null) {
            return typeDescriptor;
        }

        ShowTypesResponse response = ownRead( () -> submitRequest("/show/types", new ShowTypesRequest(typeId, null, null), new ShowTypesResponse(), false) );

        if (response.getTypeSchemas().isEmpty()) {
            throw new GPUdbException("Unable to obtain type information for type " + typeId + ".");
        }

        typeDescriptor = new Type(response.getLabels().get(0), response.getTypeSchemas().get(0), response.getProperties().get(0));
        this.knownTypes.putIfAbsent(typeId, typeDescriptor);
        return typeDescriptor;
    }


    @SuppressWarnings("unchecked")
    protected <T> TypeObjectMap<T> getTypeObjectMap(Class<T> objectClass) throws GPUdbException {
        TypeObjectMap<T> typeObjectMap = (TypeObjectMap<T>)this.knownTypeObjectMaps.get(objectClass);

        if (typeObjectMap == null) {
            throw new GPUdbException("No known type object map for class " + objectClass.getName() + ".");
        }

        return typeObjectMap;
    }


    protected void setTypeDescriptorIfMissing(String typeId, String label, String typeSchema, Map<String, List<String>> properties) {
        // If the table is a collection, it does not have a proper type so
        // ignore it

        if (typeId.equals("<collection>")) {
            return;
        }

        // Check first to avoid creating a Type object unnecessarily

        if (!this.knownTypes.containsKey(typeId)) {
            this.knownTypes.putIfAbsent(typeId, new Type(label, typeSchema, properties));
        }
    }



    // Requests


    /**
     * Submits an arbitrary request to GPUdb and saves the response into a
     * pre-created response object. The request and response objects must
     * implement the Avro {@link IndexedRecord} interface.
     *
     * NOTE:  This method's primary use is in support of requests other than
     * {@link #getRecordsJson} and its other variants and
     * {@link #insertRecordsFromJson} and its other variants.
     * 
     * IMPORTANT:  This method will attempt to fail over to an available
     * cluster if the current one goes down.
     *
     * @param <T>       the type of the response object
     * @param endpoint  the GPUdb endpoint to send the request to
     * @param request   the request object
     * @param response  the response object
     *
     * @return  the response object (same as {@code response} parameter)
     *
     * @throws SubmitException if an error occurs while submitting the request
     */
    public <T extends IndexedRecord> T submitRequest( String endpoint, IndexedRecord request, T response )
            throws SubmitException, GPUdbException {
        return submitRequest(endpoint, request, response, false);
    }


    /**
     * Submits an arbitrary request to GPUdb and saves the response into a
     * pre-created response object, optionally compressing the request before
     * sending. The request and response objects must implement the Avro
     * {@link IndexedRecord} interface. The request will only be compressed if
     * {@code enableCompression} is {@code true} and the
     * {@link GPUdb#GPUdb(String, GPUdbBase.Options) GPUdb constructor} was
     * called with the {@link Options#setUseSnappy(boolean) Snappy compression
     * flag} set to {@code true}.
     *
     * NOTE:  This method's primary use is in support of requests other than
     * {@link #getRecordsJson} and its other variants and
     * {@link #insertRecordsFromJson} and its other variants.
     *
     * IMPORTANT:  This method will attempt to fail over to an available
     * cluster if the current one goes down.
     *
     * @param <T>                the type of the response object
     * @param endpoint           the GPUdb endpoint to send the request to
     * @param request            the request object
     * @param response           the response object
     * @param enableCompression  whether to compress the request
     *
     * @return  the response object (same as {@code response} parameter)
     *
     * @throws SubmitException if an error occurs while submitting the request
     */
    public <T extends IndexedRecord> T submitRequest( String endpoint, IndexedRecord request, T response, boolean enableCompression )
            throws SubmitException, GPUdbException {
        // Send the request to the database server head node
        URL url = getURL();
        // The request's ring trip:  where it began and the switch count then,
        // so that the fail-overs made on its behalf, and those other threads
        // make meanwhile, are counted from the request's start rather than
        // from each attempt
        final RingTrip trip = startRingTrip();
        while (true) {

            try {
                return submitRequest(appendPathToURL(url, endpoint), request, response, enableCompression);
            } catch (MalformedURLException ex) {
                // There's an error in creating the URL
                throw new GPUdbRuntimeException(ex.getMessage(), ex);
            } catch (GPUdbExitException ex) {
                GPUdbLogger.warn(
                        "Got EXIT exception when trying endpoint " + endpoint
                        + " at " + url.toString()
                        + ": " + ex.getMessage() + "; switch URL..."
                );
                // Handle our special exit exception
                try {
                    trip.met( url + ": " + ((ex.getCause() == null) ? ex.toString() : ex.getCause().toString()) );
                    url = switchURL( url, trip );
                    GPUdbLogger.debug_with_info( "Switched to " + url.toString() );
                } catch (GPUdbHAUnavailableException ha_ex) {
                    // We've now tried all the HA clusters and circled back
                    // Get the original cause to propagate to the user
                    throw new GPUdbException( trip.causesMet() + "; " + ha_ex.getMessage(), true );
                } catch (GPUdbFailoverDisabledException ha_ex) {
                    // Failover is disabled; return the original cause
                    throw new GPUdbException( trip.causesMet() + "; " + ha_ex.getMessage(), true );
                }
            } catch (SubmitException ex) {
                GPUdbLogger.warn(
                        "Got submit exception when trying endpoint " + endpoint
                        + " at " + url.toString()
                        + ": " + ex.getMessage() + "; switch URL..."
                );
                // Some error occurred during the HTTP request
                try {
                    trip.met( url + ": " + ((ex.getCause() == null) ? ex.toString() : ex.getCause().toString()) );
                    url = switchURL( url, trip );
                    GPUdbLogger.debug_with_info( "Switched to " + url.toString() );
                } catch (GPUdbHAUnavailableException ha_ex) {
                    // We've now tried all the HA clusters and circled back
                    // Get the original cause to propagate to the user
                    throw new SubmitException(
                            null,
                            ex.getRequest(),
                            ex.getRequestSize(),
                            trip.causesMet() + "; " + ha_ex.getMessage(),
                            ex.getCause(),
                            true
                    );
                } catch (GPUdbFailoverDisabledException ha_ex) {
                    // Failover is disabled; return the original cause
                    throw new SubmitException(
                            null,
                            ex.getRequest(),
                            ex.getRequestSize(),
                            trip.causesMet() + "; " + ha_ex.getMessage(),
                            ex.getCause(),
                            true
                    );
                }
            } catch (GPUdbException ex) {
                // Any other GPUdbException is a valid failure
                GPUdbLogger.debug_with_info( "Got GPUdbException, so propagating: " + ex.getMessage() );
                throw ex;
            } catch (Exception ex) {
                GPUdbLogger.warn(
                        "Got Java exception when trying endpoint " + endpoint
                        + " at " + url.toString()
                        + ": " + ex.getMessage() + "; switch URL..."
                );
                // And other random exceptions probably are also connection errors
                try {
                    trip.met( url + ": " + ((ex.getCause() == null) ? ex.toString() : ex.getCause().toString()) );
                    url = switchURL( url, trip );
                    GPUdbLogger.debug_with_info( "Switched to " + url.toString() );
                } catch (GPUdbHAUnavailableException ha_ex) {
                    // We've now tried all the HA clusters and circled back
                    // Get the original cause to propagate to the user
                    throw new GPUdbException( trip.causesMet() + "; " + ha_ex.getMessage(), true );
                } catch (GPUdbFailoverDisabledException ha_ex) {
                    // Failover is disabled; return the original cause
                    throw new GPUdbException( trip.causesMet() + "; " + ha_ex.getMessage(), true );
                }
            }
        } // end while
    } // end submitRequest


    /**
     * Submits a JSON payload to GPUdb via the specified URL and returns the
     * response as a map of key/value pairs.  Compression of JSON payloads is
     * not implemented yet, so the request is always sent uncompressed,
     * regardless of {@code enableCompression} and the
     * {@link Options#setUseSnappy(boolean) Snappy compression flag}.
     *
     * NOTE:  This method's primary use is in support of
     * {@link #insertRecordsFromJson} and its other variants.
     *
     * IMPORTANT:  This method will attempt to fail over to an available
     * cluster if the current one goes down.
     *
     * @param endpoint           the GPUdb endpoint to send the request to
     * @param payload            the payload as a JSON String
     * @param enableCompression  whether to compress the request; not
     *                           implemented yet for JSON payloads, so this has
     *                           no effect
     *
     * @return  The response as a JSON map of values.  If the top-level
     *          {@code status} key is {@code OK}, insert statistics will be
     *          available under the {@code data} key; if the {@code status} is
     *          {@code ERROR}, the error message will be available under the
     *          {@code message} key.
     *
     * @throws SubmitException if an error occurs while submitting the request
     */
    public Map<String, Object> submitRequest( String endpoint, String payload, boolean enableCompression )
            throws SubmitException, GPUdbException {
        // Send the request to the database server head node
        URL url = getURL();
        // The request's ring trip:  where it began and the switch count then,
        // so that the fail-overs made on its behalf, and those other threads
        // make meanwhile, are counted from the request's start rather than
        // from each attempt
        final RingTrip trip = startRingTrip();
        while (true) {

            try {
                return submitRequest(appendPathToURL(url, endpoint), payload, enableCompression);
            } catch (MalformedURLException ex) {
                // There's an error in creating the URL
                throw new GPUdbRuntimeException(ex.getMessage(), ex);
            } catch (GPUdbExitException ex) {
                GPUdbLogger.warn(
                        "Got EXIT exception when trying endpoint " + endpoint
                                + " at " + url.toString()
                                + ": " + ex.getMessage() + "; switch URL..."
                );
                // Handle our special exit exception
                try {
                    trip.met( url + ": " + ((ex.getCause() == null) ? ex.toString() : ex.getCause().toString()) );
                    url = switchURL( url, trip );
                    GPUdbLogger.debug_with_info( "Switched to " + url.toString() );
                } catch (GPUdbHAUnavailableException ha_ex) {
                    // We've now tried all the HA clusters and circled back
                    // Get the original cause to propagate to the user
                    throw new GPUdbException( trip.causesMet() + "; " + ha_ex.getMessage(), true );
                } catch (GPUdbFailoverDisabledException ha_ex) {
                    // Failover is disabled; return the original cause
                    throw new GPUdbException( trip.causesMet() + "; " + ha_ex.getMessage(), true );
                }
            } catch (SubmitException ex) {
                GPUdbLogger.warn(
                        "Got submit exception when trying endpoint " + endpoint
                                + " at " + url.toString()
                                + ": " + ex.getMessage() + "; switch URL..."
                );
                // Some error occurred during the HTTP request
                try {
                    trip.met( url + ": " + ((ex.getCause() == null) ? ex.toString() : ex.getCause().toString()) );
                    url = switchURL( url, trip );
                    GPUdbLogger.debug_with_info( "Switched to " + url.toString() );
                } catch (GPUdbHAUnavailableException ha_ex) {
                    // We've now tried all the HA clusters and circled back
                    // Get the original cause to propagate to the user
                    throw new SubmitException(
                            null,
                            ex.getRequest(),
                            ex.getRequestSize(),
                            trip.causesMet() + "; " + ha_ex.getMessage(),
                            ex.getCause(),
                            true
                    );
                } catch (GPUdbFailoverDisabledException ha_ex) {
                    // Failover is disabled; return the original cause
                    throw new SubmitException(
                            null,
                            ex.getRequest(),
                            ex.getRequestSize(),
                            trip.causesMet() + "; " + ha_ex.getMessage(),
                            ex.getCause(),
                            true
                    );
                }
            } catch (GPUdbException ex) {
                // Any other GPUdbException is a valid failure
                GPUdbLogger.debug_with_info( "Got GPUdbException, so propagating: " + ex.getMessage() );
                throw ex;
            } catch (Exception ex) {
                GPUdbLogger.warn(
                        "Got Java exception when trying endpoint " + endpoint
                                + " at " + url.toString()
                                + ": " + ex.getMessage() + "; switch URL..."
                );
                // And other random exceptions probably are also connection errors
                try {
                    trip.met( url + ": " + ((ex.getCause() == null) ? ex.toString() : ex.getCause().toString()) );
                    url = switchURL( url, trip );
                    GPUdbLogger.debug_with_info( "Switched to " + url.toString() );
                } catch (GPUdbHAUnavailableException ha_ex) {
                    // We've now tried all the HA clusters and circled back
                    // Get the original cause to propagate to the user
                    throw new GPUdbException( trip.causesMet() + "; " + ha_ex.getMessage(), true );
                } catch (GPUdbFailoverDisabledException ha_ex) {
                    // Failover is disabled; return the original cause
                    throw new GPUdbException( trip.causesMet() + "; " + ha_ex.getMessage(), true );
                }
            }
        } // end while
    } // end submitRequest


    /**
     * Submits an arbitrary request to GPUdb and saves the response into a
     * pre-created response object, optionally compressing the request before
     * sending. The request and response objects must implement the Avro
     * {@link IndexedRecord} interface. The request will only be compressed if
     * {@code enableCompression} is {@code true} and the
     * {@link GPUdb#GPUdb(String, GPUdbBase.Options) GPUdb constructor} was
     * called with the {@link Options#setUseSnappy(boolean) Snappy compression
     * flag} set to {@code true}.
     * 
     * NOTE:  This method's primary use is in support of
     * {@link #getRecordsJson} and its other variants.
     *
     * IMPORTANT:  This method will attempt to fail over to an available
     * cluster if the current one goes down.
     *
     * @param endpoint           the GPUdb endpoint to send the request to
     * @param enableCompression  whether to compress the request
     *
     * @return  The response as a JSON map of values.  If the top-level
     *          {@code status} key is {@code OK}, the response will be available
     *          under the {@code data} key, including the response records under
     *          the {@code records} key and whether more matching records exist
     *          to be retrieved under the {@code has_more_records} key; if the
     *          {@code status} is {@code ERROR}, the error message will be
     *          available under the {@code message} key.
     *
     * @throws SubmitException if an error occurs while submitting the request
     */
    public String submitRequest( String endpoint, boolean enableCompression ) throws SubmitException, GPUdbException {
        // Send the request to the database server head node
        URL url = getURL();
        // The request's ring trip:  where it began and the switch count then,
        // so that the fail-overs made on its behalf, and those other threads
        // make meanwhile, are counted from the request's start rather than
        // from each attempt
        final RingTrip trip = startRingTrip();
        while (true) {

            try {
                return submitRequest(appendPathToURL(url, endpoint), enableCompression);
            } catch (MalformedURLException ex) {
                // There's an error in creating the URL
                throw new GPUdbRuntimeException(ex.getMessage(), ex);
            } catch (GPUdbExitException ex) {
                GPUdbLogger.warn(
                        "Got EXIT exception when trying endpoint " + endpoint
                                + " at " + url.toString()
                                + ": " + ex.getMessage() + "; switch URL..."
                );
                // Handle our special exit exception
                try {
                    trip.met( url + ": " + ((ex.getCause() == null) ? ex.toString() : ex.getCause().toString()) );
                    url = switchURL( url, trip );
                    GPUdbLogger.debug_with_info( "Switched to " + url.toString() );
                } catch (GPUdbHAUnavailableException ha_ex) {
                    // We've now tried all the HA clusters and circled back
                    // Get the original cause to propagate to the user
                    throw new GPUdbException( trip.causesMet() + "; " + ha_ex.getMessage(), true );
                } catch (GPUdbFailoverDisabledException ha_ex) {
                    // Failover is disabled; return the original cause
                    throw new GPUdbException( trip.causesMet() + "; " + ha_ex.getMessage(), true );
                }
            } catch (SubmitException ex) {
                GPUdbLogger.warn(
                        "Got submit exception when trying endpoint " + endpoint
                                + " at " + url.toString()
                                + ": " + ex.getMessage() + "; switch URL..."
                );
                // Some error occurred during the HTTP request
                try {
                    trip.met( url + ": " + ((ex.getCause() == null) ? ex.toString() : ex.getCause().toString()) );
                    url = switchURL( url, trip );
                    GPUdbLogger.debug_with_info( "Switched to " + url.toString() );
                } catch (GPUdbHAUnavailableException ha_ex) {
                    // We've now tried all the HA clusters and circled back
                    // Get the original cause to propagate to the user
                    throw new SubmitException(
                            null,
                            ex.getRequest(),
                            ex.getRequestSize(),
                            trip.causesMet() + "; " + ha_ex.getMessage(),
                            ex.getCause(),
                            true
                    );
                } catch (GPUdbFailoverDisabledException ha_ex) {
                    // Failover is disabled; return the original cause
                    throw new SubmitException(
                            null,
                            ex.getRequest(),
                            ex.getRequestSize(),
                            trip.causesMet() + "; " + ha_ex.getMessage(),
                            ex.getCause(),
                            true
                    );
                }
            } catch (GPUdbException ex) {
                // Any other GPUdbException is a valid failure
                GPUdbLogger.debug_with_info( "Got GPUdbException, so propagating: " + ex.getMessage() );
                throw ex;
            } catch (Exception ex) {
                GPUdbLogger.warn(
                        "Got Java exception when trying endpoint " + endpoint
                                + " at " + url.toString()
                                + ": " + ex.getMessage() + "; switch URL..."
                );
                // And other random exceptions probably are also connection errors
                try {
                    trip.met( url + ": " + ((ex.getCause() == null) ? ex.toString() : ex.getCause().toString()) );
                    url = switchURL( url, trip );
                    GPUdbLogger.debug_with_info( "Switched to " + url.toString() );
                } catch (GPUdbHAUnavailableException ha_ex) {
                    // We've now tried all the HA clusters and circled back
                    // Get the original cause to propagate to the user
                    throw new GPUdbException( trip.causesMet() + "; " + ha_ex.getMessage(), true );
                } catch (GPUdbFailoverDisabledException ha_ex) {
                    // Failover is disabled; return the original cause
                    throw new GPUdbException( trip.causesMet() + "; " + ha_ex.getMessage(), true );
                }
            }
        } // end while
    } // end submitRequest


    /**
     * Submits an arbitrary request to GPUdb via the specified URL and saves the
     * response into a pre-created response object, optionally compressing the
     * request before sending. The request and response objects must implement
     * the Avro {@link IndexedRecord} interface. The request will only be
     * compressed if {@code enableCompression} is {@code true} and the
     * {@link GPUdb#GPUdb(String, GPUdbBase.Options) GPUdb constructor} was
     * called with the {@link Options#setUseSnappy(boolean) Snappy compression
     * flag} set to {@code true}.
     *
     * NOTE:  This method's primary use is in support of
     * {@link #getRecordsJson} and its other variants.
     *
     * IMPORTANT:  This method will *not* attempt to fail over to an available
     * cluster if the current one goes down.
     *
     * @param url                the URL to send the request to
     * @param enableCompression  whether to compress the request
     * 
     * @return  The response as a JSON map of values.  If the top-level
     *          {@code status} key is {@code OK}, the response will be available
     *          under the {@code data} key, including the response records under
     *          the {@code records} key and whether more matching records exist
     *          to be retrieved under the {@code has_more_records} key; if the
     *          {@code status} is {@code ERROR}, the error message will be
     *          available under the {@code message} key.
     *
     * @throws SubmitException if an error occurs while submitting the request
     */
    public String submitRequest( URL url, boolean enableCompression)
            throws SubmitException, GPUdbExitException, GPUdbException {

        return submitRequestRaw( url, enableCompression );
    }


    /**
     * Submits a JSON payload to GPUdb via the specified URL and returns the
     * response as a map of key/value pairs.  Compression of JSON payloads is
     * not implemented yet, so the request is always sent uncompressed,
     * regardless of {@code enableCompression} and the
     * {@link Options#setUseSnappy(boolean) Snappy compression flag}.
     *
     * NOTE:  This method's primary use is in support of
     * {@link #insertRecordsFromJson} and its other variants.
     *
     * IMPORTANT:  This method will *not* attempt to fail over to an available
     * cluster if the current one goes down.
     *
     * @param url                the URL to send the request to
     * @param payload            the payload as a JSON String
     * @param enableCompression  whether to compress the request; not
     *                           implemented yet for JSON payloads, so this has
     *                           no effect
     * 
     * @return  The response as a JSON map of values.  If the top-level
     *          {@code status} key is {@code OK}, insert statistics will be
     *          available under the {@code data} key; if the {@code status} is
     *          {@code ERROR}, the error message will be available under the
     *          {@code message} key.
     *
     * @throws SubmitException if an error occurs while submitting the request
     */
    public Map<String, Object> submitRequest( URL url, String payload, boolean enableCompression)
            throws SubmitException, GPUdbExitException, GPUdbException {

        return submitRequestRaw( url, payload, enableCompression );
    }


    /**
     * Submits an arbitrary request to the GPUdb host manager and saves the
     * response into a pre-created response object. The request and response
     * objects must implement the Avro {@link IndexedRecord} interface.
     *
     * @param <T>       the type of the response object
     * @param endpoint  the GPUdb endpoint to send the request to
     * @param request   the request object
     * @param response  the response object
     *
     * @return  the response object (same as {@code response} parameter)
     *
     * @throws SubmitException if an error occurs while submitting the request
     */
    public <T extends IndexedRecord> T submitRequestToHM( String endpoint,
                                                          IndexedRecord request,
                                                          T response ) throws SubmitException, GPUdbException {
        return submitRequestToHM(endpoint, request, response, false );
    }


    /**
     * Submits an arbitrary request to the GPUdb host manager and saves the
     * response into a pre-created response object, optionally compressing
     * the request before sending. The request and response objects must
     * implement the Avro {@link IndexedRecord} interface. The request
     * will only be compressed if {@code enableCompression} is {@code true} and
     * the {@link GPUdb#GPUdb(String, GPUdbBase.Options) GPUdb constructor} was
     * called with the {@link Options#setUseSnappy(boolean) Snappy compression
     * flag} set to {@code true}.
     *
     * @param <T>                the type of the response object
     * @param endpoint           the GPUdb endpoint to send the request to
     * @param request            the request object
     * @param response           the response object
     * @param enableCompression  whether to compress the request
     *
     * @return  the response object (same as {@code response} parameter)
     *
     * @throws SubmitException if an error occurs while submitting the request
     */
    public <T extends IndexedRecord> T submitRequestToHM( String endpoint,
                                                          IndexedRecord request,
                                                          T response,
                                                          boolean enableCompression ) throws SubmitException, GPUdbException {
        // No fail-over, and no retry loop of its own.
        //
        // The host manager runs on the head node, is not health-checked, and is
        // reached at an address derived from the head node's URL.  A host
        // manager request that fails is therefore a hard failure of this
        // cluster's host manager, and there is nowhere else it could correctly
        // be sent: these endpoints name hosts and ranks *within* the cluster
        // they are addressed to, and resolve those names against whichever
        // cluster receives them.
        //
        // This method used to walk the HA ring on failure and replay the
        // request against the next cluster's host manager.  That could apply a
        // management operation -- /admin/remove/host among them -- to a cluster
        // the caller never named, and report success.  The rules now say plainly
        // that a host manager failure goes back to the caller.
        //
        // Re-sends to the same host manager still apply, as for any request;
        // they are made by the request layer, and are not this method's concern.
        try {
            return submitRequest( appendPathToURL( getHmURL(), endpoint ),
                                  request, response, enableCompression );
        } catch (MalformedURLException ex) {
            throw new GPUdbRuntimeException( ex.getMessage(), ex );
        }
    }   // end submitRequestToHM


    /**
     * Submits an arbitrary request to GPUdb via the specified URL and saves the
     * response into a pre-created response object, optionally compressing the
     * request before sending. The request and response objects must implement
     * the Avro {@link IndexedRecord} interface. The request will only be
     * compressed if {@code enableCompression} is {@code true} and the
     * {@link GPUdb#GPUdb(String, GPUdbBase.Options) GPUdb constructor} was
     * called with the {@link Options#setUseSnappy(boolean) Snappy compression
     * flag} set to {@code true}.
     *
     * NOTE:  This method's primary use is in support of requests other than
     * {@link #getRecordsJson} and its other variants and
     * {@link #insertRecordsFromJson} and its other variants.
     *
     * IMPORTANT:  This method will *not* attempt to fail over to an available
     * cluster if the current one goes down.
     *
     * @param <T>                the type of the response object
     * @param url                the URL to send the request to
     * @param request            the request object
     * @param response           the response object
     * @param enableCompression  whether to compress the request
     * 
     * @return  the response object (same as {@code response} parameter)
     *
     * @throws SubmitException if an error occurs while submitting the request
     */
    public <T extends IndexedRecord> T submitRequest( URL url,
                                                      IndexedRecord request,
                                                      T response,
                                                      boolean enableCompression)
        throws SubmitException, GPUdbExitException, GPUdbException {

        return submitRequestRaw( url, request, response, enableCompression );
    }


    /**
     * Submits an arbitrary request to GPUdb via the specified URL and saves the
     * response into a pre-created response object, optionally compressing the
     * request before sending. The request and response objects must implement
     * the Avro {@link IndexedRecord} interface. The request will only be
     * compressed if {@code enableCompression} is {@code true} and the
     * {@link GPUdb#GPUdb(String, GPUdbBase.Options) GPUdb constructor} was
     * called with the {@link Options#setUseSnappy(boolean) Snappy compression
     * flag} set to {@code true}.  Optionally, the timeout period can be set
     * in milliseconds.
     *
     * NOTE:  This method's primary use is in support of requests other than
     * {@link #getRecordsJson} and its other variants and
     * {@link #insertRecordsFromJson} and its other variants.
     *
     * IMPORTANT:  This method will *not* attempt to fail over to an available
     * cluster if the current one goes down.
     *
     * @param <T>                the type of the response object
     * @param url                the URL to send the request to
     * @param request            the request object
     * @param response           the response object
     * @param enableCompression  whether to compress the request
     * @param responseTimeout    a positive integer representing the number of
     *                           milliseconds to use for response timeout
     * 
     * @return  the response object (same as {@code response} parameter)
     *
     * @throws SubmitException if an error occurs while submitting the request
     */
    public <T extends IndexedRecord> T submitRequest( URL url,
                                                      IndexedRecord request,
                                                      T response,
                                                      boolean enableCompression,
                                                      int responseTimeout)
        throws SubmitException, GPUdbExitException, GPUdbException {

        return submitRequestRaw( url, request, response, enableCompression, responseTimeout );
    }


    /**
     * Submits an arbitrary request to GPUdb via the specified URL and saves the
     * response into a pre-created response object, optionally compressing the
     * request before sending. The request and response objects must implement
     * the Avro {@link IndexedRecord} interface. The request will only be
     * compressed if {@code enableCompression} is {@code true} and the
     * {@link GPUdb#GPUdb(String, GPUdbBase.Options) GPUdb constructor} was
     * called with the {@link Options#setUseSnappy(boolean) Snappy compression
     * flag} set to {@code true}.
     *
     * NOTE:  This method's primary use is in support of requests other than
     * {@link #getRecordsJson} and its other variants and
     * {@link #insertRecordsFromJson} and its other variants.
     *
     * IMPORTANT:  This method will *not* attempt to fail over to an available
     * cluster if the current one goes down.
     *
     * @param <T>                the type of the response object
     * @param url                the URL to send the request to
     * @param request            the request object
     * @param response           the response object
     * @param enableCompression  whether to compress the request
     * 
     * @return  the response object (same as {@code response} parameter)
     *
     * @throws SubmitException if an error occurs while submitting the request
     */
    public <T extends IndexedRecord> T submitRequestRaw( URL url,
                                                         IndexedRecord request,
                                                         T response,
                                                         boolean enableCompression )
        throws SubmitException, GPUdbExitException, GPUdbException {
        // Use the set timeout for the GPUdb object for the http connection
        return submitRequestRaw( url, request, response, enableCompression, this.timeout );
    }


    /**
     * Submits a JSON payload to GPUdb via the specified URL and returns the
     * response as a map of key/value pairs.  Compression of JSON payloads is
     * not implemented yet, so the request is always sent uncompressed,
     * regardless of {@code enableCompression} and the
     * {@link Options#setUseSnappy(boolean) Snappy compression flag}.
     *
     * NOTE:  This method's primary use is in support of
     * {@link #insertRecordsFromJson} and its other variants.
     *
     * IMPORTANT:  This method will *not* attempt to fail over to an available
     * cluster if the current one goes down.
     *
     * @param url                the URL to send the request to
     * @param payload            the payload as a JSON String
     * @param enableCompression  whether to compress the request; not
     *                           implemented yet for JSON payloads, so this has
     *                           no effect
     * 
     * @return  The response as a JSON map of values.  If the top-level
     *          {@code status} key is {@code OK}, insert statistics will be
     *          available under the {@code data} key; if the {@code status} is
     *          {@code ERROR}, the error message will be available under the
     *          {@code message} key.
     *
     * @throws SubmitException if an error occurs while submitting the request
     */
    public Map<String, Object> submitRequestRaw( URL url, String payload, boolean enableCompression )
            throws SubmitException, GPUdbExitException, GPUdbException {
        // Use the set timeout for the GPUdb object for the http connection
        return submitRequestRaw( url, payload, enableCompression, this.timeout );
    }


    /**
     * Submits an arbitrary request to GPUdb via the specified URL and saves the
     * response into a pre-created response object, optionally compressing the
     * request before sending. The request and response objects must implement
     * the Avro {@link IndexedRecord} interface. The request will only be
     * compressed if {@code enableCompression} is {@code true} and the
     * {@link GPUdb#GPUdb(String, GPUdbBase.Options) GPUdb constructor} was
     * called with the {@link Options#setUseSnappy(boolean) Snappy compression
     * flag} set to {@code true}.
     *
     * NOTE:  This method's primary use is in support of
     * {@link #getRecordsJson} and its other variants.
     *
     * IMPORTANT:  This method will *not* attempt to fail over to an available
     * cluster if the current one goes down.
     *
     * @param url                the URL to send the request to
     * @param enableCompression  whether to compress the request
     * 
     * @return  The response as a JSON map of values.  If the top-level
     *          {@code status} key is {@code OK}, the response will be available
     *          under the {@code data} key, including the response records under
     *          the {@code records} key and whether more matching records exist
     *          to be retrieved under the {@code has_more_records} key; if the
     *          {@code status} is {@code ERROR}, the error message will be
     *          available under the {@code message} key.
     *
     * @throws SubmitException if an error occurs while submitting the request
     */
    public String submitRequestRaw( URL url, boolean enableCompression )
            throws SubmitException, GPUdbExitException, GPUdbException {
        // Use the set timeout for the GPUdb object for the http connection
        return submitRequestRaw( url, enableCompression, this.timeout );
    }


    /**
     * Submits an arbitrary request to GPUdb via the specified URL and saves the
     * response into a pre-created response object, optionally compressing the
     * request before sending. The request and response objects must implement
     * the Avro {@link IndexedRecord} interface. The request will only be
     * compressed if {@code enableCompression} is {@code true} and the
     * {@link GPUdb#GPUdb(String, GPUdbBase.Options) GPUdb constructor} was
     * called with the {@link Options#setUseSnappy(boolean) Snappy compression
     * flag} set to {@code true}.
     *
     * NOTE:  This method's primary use is in support of requests other than
     * {@link #getRecordsJson} and its other variants and
     * {@link #insertRecordsFromJson} and its other variants.
     *
     * IMPORTANT:  This method will *not* attempt to fail over to an available
     * cluster if the current one goes down.
     *
     * @param <T>                the type of the response object
     * @param url                the URL to send the request to
     * @param request            the request object
     * @param response           the response object
     * @param enableCompression  whether to compress the request
     * @param responseTimeout    a positive integer representing the number of
     *                           milliseconds to use for response timeout
     * 
     * @return  the response object (same as {@code response} parameter)
     *
     * @throws SubmitException if an error occurs while submitting the request
     */
    public <T extends IndexedRecord> T submitRequestRaw( URL url,
                                                         IndexedRecord request,
                                                         T response,
                                                         boolean enableCompression,
                                                         int responseTimeout)
        throws SubmitException, GPUdbExitException, GPUdbException {
        return submitRequestRaw( url, request, response, enableCompression, responseTimeout, RequestRetries.connectionDefault() );
    }


    /**
     * Submits an Avro request as {@link #submitRequestRaw(URL, IndexedRecord,
     * IndexedRecord, boolean, int)} does, re-sending it as the given retries
     * allow in place of the connection's defaults.  {@link BulkInserter} sends
     * its batches this way, with the inserter's own budget, and marked
     * repeatable for a table with a primary key.
     *
     * @param <T>  the type of the response object
     * @param url  the URL to send the request to
     * @param request  the request object
     * @param response  the response object
     * @param enableCompression  whether to compress the request
     * @param responseTimeout  the number of milliseconds to wait for a response
     * @param retries  how the request may be re-sent, and the record of what
     *        its re-sends left behind
     * @return  the response object, filled in
     *
     * @throws SubmitException if an error occurs while submitting the request
     */
    <T extends IndexedRecord> T submitRequestRaw( URL url,
                                                  IndexedRecord request,
                                                  T response,
                                                  boolean enableCompression,
                                                  int responseTimeout,
                                                  RequestRetries retries)
        throws SubmitException, GPUdbExitException, GPUdbException {
        return sendWithRetries( url, retries,
                () -> submitRequestRawOnce( url, request, response, enableCompression, responseTimeout ) );
    }


    /**
     * Sends an Avro request once, without re-sending it on failure.
     *
     * @param <T>  the type of the response object
     * @param url  the URL to send the request to
     * @param request  the request object
     * @param response  the response object
     * @param enableCompression  whether to compress the request
     * @param responseTimeout  the number of milliseconds to wait for a response
     * @return  the response object, filled in
     *
     * @throws SubmitException if an error occurs while submitting the request
     */
    private <T extends IndexedRecord> T submitRequestRawOnce( URL url,
                                                              IndexedRecord request,
                                                              T response,
                                                              boolean enableCompression,
                                                              int responseTimeout)
        throws SubmitException, GPUdbExitException, GPUdbException {

        int requestSize = -1;
        HttpPost              postRequest    = null;
        byte[]                encodedRequest = null;
        ContentType           contentType    = null;
        HttpEntity            responseEntity = null;
        HttpHost              host           = null;
        ClassicHttpResponse   postResponse   = null;
        long                  requestTime    = 0;

        try {
            // Log at the trace level
            GPUdbLogger.trace_with_info( "Sending request to " + url.toString() );

            // Use the given timeout, instead of the member variable one
            postRequest = initializeHttpPostRequest( url, responseTimeout );
            host = new HttpHost( url.getProtocol(), url.getHost(), url.getPort() );

            encodedRequest = Avro.encode(request).array();
            requestSize = encodedRequest.length;
            if (enableCompression && this.useSnappy && isSnappyCompressible(requestSize)) {
                // Use snappy to compress the original request body
                encodedRequest = Snappy.compress(encodedRequest);
                requestSize = encodedRequest.length;
                postRequest.addHeader( HEADER_CONTENT_TYPE, "application/x-snappy" );
                contentType = ContentType.create("application/x-snappy");
            } else {
                postRequest.addHeader( HEADER_CONTENT_TYPE, "application/octet-stream" );
                contentType = ContentType.APPLICATION_OCTET_STREAM;
            }

            // Create the entity for the request and execute the request
            TrackedRequestBody requestPacket = new TrackedRequestBody(encodedRequest, contentType);
            try {
                if (GPUdbLogger.isTraceEnabled())
                    GPUdbLogger.trace("Executing <" + request.toString() + ">");

                // Save the request into the http post object as a payload
                postRequest.setEntity( requestPacket );

                requestTime = System.currentTimeMillis();

                postResponse = this.httpClient.executeOpen( host, postRequest, null );
            } catch ( javax.net.ssl.SSLException ex) {
                // Report certificate problems; retry everything else
                if (RetryRules.isHandshakeCutOff( ex ))
                    throw sendFailure( url, ex, requestTime, false );
                throw sslFailure( url, ex );
            } catch (Exception ex) {
                // Trigger an HA failover at the caller level
                throw sendFailure( url, ex, requestTime, requestPacket.isWrittenInFull() );
            } finally {
                requestPacket.close();
            }

            // Get the status code and the messages of the response
            StatusLine statusLine = new StatusLine(postResponse);
            int statusCode = statusLine.getStatusCode();
            String responseMessage = statusLine.getReasonPhrase();

            // Get the entity and the content of the response
            responseEntity = postResponse.getEntity();

            if (GPUdbLogger.isTraceEnabled())
                GPUdbLogger.trace_with_info(String.format(
                        "<Status|Message|Type>: <%d|%s|%s>",
                        statusCode, responseMessage, (responseEntity == null) ? null : responseEntity.getContentType()
                ));

            try {
                // Ensure that we're not getting any HTML snippet (may be
                // returned by the HTTPD server); its text is the reply's
                // message
                if (
                        (responseEntity != null) &&
                        (responseEntity.getContentType() != null) &&
                        (!responseEntity.getContentType().isEmpty()) &&
                        responseEntity.getContentType().startsWith( "text" )
                ) {
                    String text = textReplyMessage( responseEntity );
                    throw replyFailure( url, statusCode, responseMessage, text, textReplyDescription( statusCode, responseMessage ) );
                }

                try (InputStream inputStream = (responseEntity == null) ? null : responseEntity.getContent()) {
                    // Manually decode the RawGpudbResponse wrapper directly from
                    // the stream to avoid allocation of intermediate buffers

                    if (inputStream == null) {
                        throw replyFailure( url, statusCode, responseMessage, null,
                                "Server returned HTTP " + statusCode + " (" + responseMessage + ") with no response body" );
                    }

                    BinaryDecoder decoder = DecoderFactory.get().binaryDecoder(inputStream, null);
                    String status = decoder.readString();
                    String message = decoder.readString();

                    if (status.equals("ERROR")) {
                        // The server's message decides before the status
                        // does; see RetryRules
                        boolean unavailable =
                                (statusCode == HttpURLConnection.HTTP_BAD_GATEWAY || statusCode == HttpURLConnection.HTTP_UNAVAILABLE) &&
                                RetryRules.ofReply( statusCode, responseMessage, message ) == RetryRules.Reply.RESEND;
                        throw replyFailure( url, statusCode, responseMessage, message,
                                unavailable ? "Cluster may be stopped or suspended: " + message : message );
                    }

                    // Skip over data_type field
                    decoder.skipString();

                    // Decode data field
                    decoder.readInt();
                    T decoded = new Avro.DatumReader<T>(response.getSchema()).read(response, decoder);
                    noteSessionUsed( decoded );
                    return decoded;
                }
            } catch (IOException | ParseException ex) {
                // The response was lost while it was being read, or could not
                // be read
                GPUdbExitException lost = readFailure( url, ex );
                if (lost != null)
                    throw lost;
                throw new SubmitException(url, request, requestSize, ex.getMessage(), ex);
            }
        } catch (GPUdbException ex) {
            // A failover, a re-send, a report to the caller, or a submission
            // error, as decided above
            throw ex;
        } catch (Exception ex) {
            GPUdbLogger.debug_with_info( "Caught " + ex.getClass() + ": " + ex.getMessage() );
            // Some sort of submission error
            throw new SubmitException(url, request, requestSize, ex.getMessage(), ex);
        } catch (UnsatisfiedLinkError ex) {
            GPUdbLogger.debug_with_info( "Caught Exception: " + ex.getMessage() );
            // Snappy /tmp directory issue
            throw new SubmitException(url, request, requestSize, "Snappy unable to write to directory; possible permissions issue on /tmp", ex);
        } finally {
            // Release all resources held by the responseEntity
            if ( responseEntity != null ) {
                EntityUtils.consumeQuietly( responseEntity );
            }

            if ( responseEntity != null)
                try {
                    responseEntity.close();
                } catch (IOException ex) {
                    GPUdbLogger.error( ex.getMessage() );
                }

            // Close the stream
            if ( postResponse != null ) {
                try {
                    postResponse.close();
                } catch (IOException ex) {
                    GPUdbLogger.error( ex.getMessage() );
                }
            }
        }
    }   // end submitRequestRaw


    /**
     * @return  whether an HTTP status reports success
     */
    private static boolean isSuccessStatus( int statusCode ) {
        return statusCode >= 200 && statusCode < 300;
    }


    /**
     * The text to report a reply with a text body with, such as a gateway's
     * error page:  its reason phrase for a server error, or a note that the
     * reply could not be read otherwise.
     */
    private static String textReplyDescription( int statusCode, String reasonPhrase ) {
        if (statusCode >= HttpURLConnection.HTTP_INTERNAL_ERROR)
            return reasonPhrase;
        return "Cannot parse response from server: '" + reasonPhrase + "'; status code: " + statusCode;
    }


    /**
     * The exception reporting a TLS failure to the caller, which neither a
     * re-send nor another cluster can get past.
     *
     * @param url  the URL the request was sent to
     * @param ex  the TLS failure
     * @return  the exception to report it with
     */
    private static GPUdbException sslFailure( URL url, javax.net.ssl.SSLException ex ) {
        String errorMsg = null;
        String reason = (ex.getMessage() == null) ? "" : ex.getMessage().toLowerCase();
        if( reason.contains("subject alternative names")) {
            errorMsg = String.format(SslErrorMessageFormat, "Server SSL certificate not found in specified trust store.");
        } else if( reason.contains("unable to find valid certification path")) {
            errorMsg = String.format(SslErrorMessageFormat, "No trust store was specified, but server requires SSL certificate validation.");
        } else {
            errorMsg = String.format(SslErrorMessageFormat, "Error: " + ex.getMessage());
        }
        errorMsg = String.format("Encountered SSL error when trying to connect to server at %s.  %s", url.toString(), errorMsg);
        GPUdbLogger.error( errorMsg );
        return new GPUdbException( errorMsg );
    }


    /**
     * Submits an arbitrary request to GPUdb via the specified URL and saves the
     * response into a pre-created response object, optionally compressing the
     * request before sending. The request and response objects must implement
     * the Avro {@link IndexedRecord} interface. The request will only be
     * compressed if {@code enableCompression} is {@code true} and the
     * {@link GPUdb#GPUdb(String, GPUdbBase.Options) GPUdb constructor} was
     * called with the {@link Options#setUseSnappy(boolean) Snappy compression
     * flag} set to {@code true}.
     *
     * NOTE:  This method's primary use is in support of requests other than
     * {@link #getRecordsJson} and its other variants and
     * {@link #insertRecordsFromJson} and its other variants.
     *
     * IMPORTANT:  This method will *not* attempt to fail over to an available
     * cluster if the current one goes down.
     *
     * IMPORTANT:  This method serves <i>reachability probes only</i> -- its sole
     * caller is {@link #getSystemStatusResponse}, reached when {@code quickCheck}
     * is set.  Because a failed request here is an expected outcome rather than a
     * fault, the connection failure below is logged at debug rather than error.
     * A caller that treats a failure as a genuine error must not use this method
     * without revisiting that, or real errors will be logged at debug.
     *
     * @param <T>                the type of the response object
     * @param url                the URL to send the request to
     * @param request            the request object
     * @param response           the response object
     * @param enableCompression  whether to compress the request
     * @param responseTimeout    a positive integer representing the number of
     *                           milliseconds to use for response timeout
     * 
     * @return  the response object (same as {@code response} parameter)
     *
     * @throws SubmitException if an error occurs while submitting the request
     */
    private <T extends IndexedRecord> T submitRequestRawFast(
            URL url,
            IndexedRecord request,
            T response,
            boolean enableCompression
    ) throws SubmitException, GPUdbExitException, GPUdbException {

        int requestSize = -1;
        HttpPost              postRequest    = null;
        byte[]                encodedRequest = null;
        ContentType           contentType    = null;
        HttpEntity            responseEntity = null;
        HttpHost              host           = null;
        ClassicHttpResponse   postResponse   = null;
        long                  requestTime    = 0;

        try {
            // Log at the trace level
            GPUdbLogger.trace_with_info( "Sending request to " + url.toString() );

            // Using the member timeout will bypass the creation of a custom
            //   RequestConfig for this request
            postRequest = initializeHttpPostRequest( url, this.timeout );
            host = new HttpHost( url.getProtocol(), url.getHost(), url.getPort() );

            encodedRequest = Avro.encode(request).array();
            requestSize = encodedRequest.length;
            if (enableCompression && this.useSnappy && isSnappyCompressible(requestSize)) {
                // Use snappy to compress the original request body
                encodedRequest = Snappy.compress(encodedRequest);
                requestSize = encodedRequest.length;
                postRequest.addHeader( HEADER_CONTENT_TYPE, "application/x-snappy" );
                contentType = ContentType.create("application/x-snappy");
            } else {
                postRequest.addHeader( HEADER_CONTENT_TYPE, "application/octet-stream" );
                contentType = ContentType.APPLICATION_OCTET_STREAM;
            }

            // Create the entity for the request and execute the request
            try (HttpEntity requestPacket = new ByteArrayEntity(encodedRequest, contentType)) {
                if (GPUdbLogger.isTraceEnabled())
                    GPUdbLogger.trace("Executing <" + request.toString() + ">");

                // Save the request into the http post object as a payload
                postRequest.setEntity( requestPacket );

                requestTime = System.currentTimeMillis();

                postResponse = this.httpClientFastConnect.executeOpen( host, postRequest, null );
            } catch ( javax.net.ssl.SSLException ex) {
                // Report certificate problems; retry everything else
                if (!RetryRules.isHandshakeCutOff( ex ))
                    throw sslFailure( url, ex );
                requestTime = System.currentTimeMillis() - requestTime;
                throw new GPUdbExitException(String.format("Error submitting endpoint <%s> request after <%d>ms due to: %s",
                                                           url.toString(), requestTime, ExceptionUtils.getRootCauseMessage(ex)));
            } catch (Exception ex) {
                // Trigger an HA failover at the caller level
                requestTime = System.currentTimeMillis() - requestTime;
                // Logged at debug:  this is a reachability probe, so a failure
                // here is a *result* -- the probe reports the URL unreachable,
                // while the root cause is kept in the message; the exit
                // exception below carries it to callers that do treat it as a
                // failure.
                GPUdbLogger.debug_with_info( "Throwing exit exception after " + requestTime
                                             + "ms due to: "
                                             + ExceptionUtils.getRootCauseMessage( ex ) );

                String errorMessage = "Error submitting endpoint <%s> request after <%d>ms due to: %s";
                throw new GPUdbExitException(String.format(errorMessage, url.toString(), requestTime, ExceptionUtils.getRootCauseMessage(ex)));
            }

            // Get the status code and the messages of the response
            StatusLine statusLine = new StatusLine(postResponse);
            int statusCode = statusLine.getStatusCode();
            String responseMessage = statusLine.getReasonPhrase();

            // Get the entity and the content of the response
            responseEntity = postResponse.getEntity();

            if (GPUdbLogger.isTraceEnabled())
                GPUdbLogger.trace_with_info(String.format(
                        "<Status|Message|Type>: <%d|%s|%s>",
                        statusCode, responseMessage, responseEntity.getContentType()
                ));

            // Handle unauthorized connection specially--better error messaging
            if ((statusCode == HttpURLConnection.HTTP_UNAUTHORIZED) ||
                (statusCode == HttpURLConnection.HTTP_FORBIDDEN)) {
                // Got status 401 -- unauthorized, 403 -- forbidden
                GPUdbLogger.debug_with_info( "Got status code: " + statusCode );
                String errorMsg = (String.format("Server response status: %d : %s", statusCode, responseMessage));
                throw new GPUdbUnauthorizedAccessException(errorMsg);
            }

            // Ensure that we're not getting any HTML snippet (may be
            // returned by the HTTPD server)
            if (
                    (responseEntity.getContentType() != null) &&
                    (!responseEntity.getContentType().isEmpty()) &&
                    responseEntity.getContentType().startsWith( "text" )
            ) {
                String errorMsg;
                if (
                        statusCode == HttpURLConnection.HTTP_INTERNAL_ERROR ||
                        statusCode == HttpURLConnection.HTTP_BAD_GATEWAY ||
                        statusCode == HttpURLConnection.HTTP_UNAVAILABLE ||
                        statusCode == HttpURLConnection.HTTP_GATEWAY_TIMEOUT
                ) {
                    // Some status codes should trigger an exit exception which will
                    // in turn trigger a failover on the client side
                    GPUdbLogger.debug_with_info(
                            "Throwing EXIT exception from " + url.toString()
                            + "; response_code: " + statusCode
                            + "; content type " + responseEntity.getContentType()
                            + "; response message: " + responseMessage
                    );
                    throw new GPUdbExitException(responseMessage);
                }

                // All other issues are simply propagated to the user
                errorMsg = ("Cannot parse response from server: '" + responseMessage + "'; status code: " + statusCode );
                throw new SubmitException( url, request, requestSize, errorMsg );
            }

            try (InputStream inputStream = responseEntity.getContent()) {
                // Manually decode the RawGpudbResponse wrapper directly from
                // the stream to avoid allocation of intermediate buffers

                if (inputStream == null) {
                    // Trigger an HA failover at the caller level
                    throw new GPUdbExitException("Server returned HTTP " + statusCode + " (" + responseMessage + "); returning EXIT exception");
                }

                BinaryDecoder decoder = DecoderFactory.get().binaryDecoder(inputStream, null);
                String status = decoder.readString();
                String message = decoder.readString();

                // Parse response based on error code
                if (statusCode == HttpURLConnection.HTTP_BAD_REQUEST) {
                    if (message != null)
                        if (message.contains( DB_SHUTTING_DOWN_ERROR_MESSAGE ))
                            throw new GPUdbExitException("Kinetica shutting down");
                        else if (message.contains( DB_DRAINING_HAQ_ERROR_MESSAGE ))
                            throw new GPUdbExitException("Draining HA message queue");
                }

                if (status.equals("ERROR")) {
                    // Check if Kinetica is shutting down
                    if (
                            statusCode == HttpURLConnection.HTTP_INTERNAL_ERROR ||
                            statusCode == HttpURLConnection.HTTP_GATEWAY_TIMEOUT ||
                            message != null &&
                            (
                                message.contains( DB_EXITING_ERROR_MESSAGE ) ||
                                message.contains( DB_CONNECTION_REFUSED_ERROR_MESSAGE ) ||
                                message.contains( DB_CONNECTION_RESET_ERROR_MESSAGE ) ||
                                message.contains( DB_SYSTEM_LIMITED_ERROR_MESSAGE ) ||
                                message.contains( DB_OFFLINE_ERROR_MESSAGE ) ||
                                message.contains( DB_QP_DOWN_ERROR_MESSAGE )
                            )
                    ) {
                        GPUdbLogger.debug_with_info(
                                "Throwing EXIT exception from " + url.toString() + "; response_code: " + statusCode + "; message: " + message
                        );
                        throw new GPUdbExitException(message);
                    } else if(
                            statusCode == HttpURLConnection.HTTP_BAD_GATEWAY ||
                            statusCode == HttpURLConnection.HTTP_UNAVAILABLE
                    ) {
                        GPUdbLogger.debug_with_info(
                                "Throwing EXIT exception from " + url.toString() + "; response_code: " + statusCode + "; message: " + message
                        );
                        throw new GPUdbExitException("Cluster may be stopped or suspended: " + message);
                    }
                    // A legitimate error
                    GPUdbLogger.debug_with_info(
                            "Throwing GPUdb exception from " + url.toString() + "; response_code: " + statusCode + "; message: " + message
                    );
                    throw new GPUdbException( message );
                }

                // Skip over data_type field
                decoder.skipString();

                // Decode data field
                decoder.readInt();
                return new Avro.DatumReader<T>(response.getSchema()).read(response, decoder);
            }
        } catch (GPUdbExitException ex) {
            // An HA failover should be triggered
            throw ex;
        } catch (SubmitException ex) {
            GPUdbLogger.debug_with_info( "Got SubmitException: " + ex.getMessage() );
            // Some sort of submission error
            throw ex;
        } catch (GPUdbException ex) {
            if ( ex.getMessage().contains( DB_EOF_FROM_SERVER_ERROR_MESSAGE ) ) {
                // The server did not send a response; we need to trigger an HA
                // failover scenario
                throw new GPUdbExitException(ex.getMessage());
            }
            // Some legitimate error
            throw ex;
        } catch (java.net.SocketException ex) {
            // Any network issue should trigger an HA failover
            throw new GPUdbExitException(ex.getMessage());
        } catch (Exception ex) {
            GPUdbLogger.debug_with_info( "Caught " + ex.getClass() + ": " + ex.getMessage() );
            // Some sort of submission error
            throw new SubmitException(url, request, requestSize, ex.getMessage(), ex);
        } catch (UnsatisfiedLinkError ex) {
            GPUdbLogger.debug_with_info( "Caught Exception: " + ex.getMessage() );
            // Snappy /tmp directory issue
            throw new SubmitException(url, request, requestSize, "Snappy unable to write to directory; possible permissions issue on /tmp", ex);
        } finally {
            // Release all resources held by the responseEntity
            if ( responseEntity != null ) {
                EntityUtils.consumeQuietly( responseEntity );
            }

            if ( responseEntity != null)
                try {
                    responseEntity.close();
                } catch (IOException ex) {
                    GPUdbLogger.error( ex.getMessage() );
                }

            // Close the stream
            if ( postResponse != null ) {
                try {
                    postResponse.close();
                } catch (IOException ex) {
                    GPUdbLogger.error( ex.getMessage() );
                }
            }
        }
    }   // end submitRequestRaw


    /**
     * Submits a JSON payload to GPUdb via the specified URL and returns the
     * response as a map of key/value pairs.  Compression of JSON payloads is
     * not implemented yet, so the request is always sent uncompressed,
     * regardless of {@code enableCompression} and the
     * {@link Options#setUseSnappy(boolean) Snappy compression flag}.
     *
     * NOTE:  This method's primary use is in support of
     * {@link #insertRecordsFromJson} and its other variants.
     *
     * IMPORTANT:  This method will *not* attempt to fail over to an available
     * cluster if the current one goes down.
     *
     * @param url                the URL to send the request to
     * @param payload            the payload as a JSON String
     * @param enableCompression  whether to compress the request; not
     *                           implemented yet for JSON payloads, so this has
     *                           no effect
     * @param responseTimeout    a positive integer representing the number of
     *                           milliseconds to use for response timeout
     * 
     * @return  The response as a JSON map of values.  If the top-level
     *          {@code status} key is {@code OK}, insert statistics will be
     *          available under the {@code data} key; if the {@code status} is
     *          {@code ERROR}, the error message will be available under the
     *          {@code message} key.
     *
     * @throws SubmitException if an error occurs while submitting the request
     */
    public Map<String, Object> submitRequestRaw( URL url,
                                                String payload,
                                                boolean enableCompression,
                                                int responseTimeout)
            throws SubmitException, GPUdbExitException, GPUdbException {
        return submitRequestRaw( url, payload, enableCompression, responseTimeout, RequestRetries.connectionDefault() );
    }


    /**
     * Submits a JSON payload as {@link #submitRequestRaw(URL, String, boolean,
     * int)} does, re-sending it as the given retries allow in place of the
     * connection's defaults.  {@link BulkInserter} sends its JSON batches this
     * way.
     *
     * @param url                the URL to send the request to
     * @param payload            the payload as a JSON String
     * @param enableCompression  whether to compress the request; not
     *                           implemented yet for JSON payloads, so this has
     *                           no effect
     * @param responseTimeout    the number of milliseconds to wait for a response
     * @param retries  how the request may be re-sent, and the record of what
     *        its re-sends left behind
     * @return  the response as a JSON map of values
     *
     * @throws SubmitException if an error occurs while submitting the request
     */
    Map<String, Object> submitRequestRaw( URL url,
                                          String payload,
                                          boolean enableCompression,
                                          int responseTimeout,
                                          RequestRetries retries)
            throws SubmitException, GPUdbExitException, GPUdbException {
        return sendWithRetries( url, retries,
                () -> submitJsonRequestRawOnce( url, payload, responseTimeout ) );
    }


    /**
     * Sends a JSON payload once, without re-sending it on failure.
     *
     * @param url              the URL to send the request to
     * @param payload          the payload as a JSON String
     * @param responseTimeout  the number of milliseconds to wait for a response
     * @return  the response as a JSON map of values
     *
     * @throws SubmitException if an error occurs while submitting the request
     */
    private Map<String, Object> submitJsonRequestRawOnce( URL url,
                                                          String payload,
                                                          int responseTimeout)
            throws SubmitException, GPUdbExitException, GPUdbException {

        HttpPost              postRequest    = null;
        HttpEntity            responseEntity = null;
        HttpHost              host           = null;
        ClassicHttpResponse postResponse     = null;
        long                  requestTime    = 0;

        try {
            // Log at the trace level
            GPUdbLogger.trace_with_info( "Sending request to " + url.toString() );

            // Use the given timeout, instead of the member variable one
            postRequest = initializeHttpPostRequest( url, responseTimeout );
            host = new HttpHost( url.getProtocol(), url.getHost(), url.getPort() );

            // Execute the request
            TrackedRequestBody entity = new TrackedRequestBody( payload.getBytes( StandardCharsets.UTF_8 ), ContentType.APPLICATION_JSON );
            try {
                // Save the payload into the http post object as a JSON payload
                postRequest.setEntity( entity );

                requestTime = System.currentTimeMillis();
                
                postResponse = this.httpClient.executeOpen( host, postRequest, null );
            } catch ( javax.net.ssl.SSLException ex) {
                // Report certificate problems; retry everything else
                if (RetryRules.isHandshakeCutOff( ex ))
                    throw sendFailure( url, ex, requestTime, false );
                throw sslFailure( url, ex );
            } catch (Exception ex) {
                // Trigger an HA failover at the caller level
                throw sendFailure( url, ex, requestTime, entity.isWrittenInFull() );
            } finally {
                entity.close();
            }

            // Get the status code and the messages of the response
            StatusLine statusLine = new StatusLine(postResponse);
            int statusCode = statusLine.getStatusCode();
            String responseMessage = statusLine.getReasonPhrase();

            // Get the entity and the content of the response
            responseEntity = postResponse.getEntity();

            String json = readReplyBody( url, responseEntity, payload );

            // Ensure that we're not getting any HTML snippet (may be
            // returned by the HTTPD server); its text is the reply's message
            if (isTextReply( responseEntity ))
                throw replyFailure( url, statusCode, responseMessage, truncateReplyMessage( json ), textReplyDescription( statusCode, responseMessage ) );

            if (json == null || json.isEmpty())
                throw replyFailure( url, statusCode, responseMessage, null,
                        "Server returned HTTP " + statusCode + " (" + responseMessage + ") with no response body" );

            TypeReference<HashMap<String,Object>> typeRef
                    = new TypeReference<>() {};
            Map<String, Object> response;
            try {
                response = JSON_MAPPER.readValue(json.getBytes(StandardCharsets.UTF_8), typeRef);
            } catch (IOException ex) {
                throw new SubmitException( url, payload, ex.getMessage(), ex );
            }

            if (GPUdbLogger.isTraceEnabled())
                GPUdbLogger.trace_with_info(String.format(
                        "<Status|Message|Type|Response>: <%d|%s|%s|%s>",
                        statusCode, responseMessage, responseEntity.getContentType(), response
                ));

            if (!isSuccessStatus( statusCode )) {
                Object message = response.get( "message" );
                throwUnlessReported( url, statusCode, responseMessage, (message == null) ? null : message.toString() );
            }

            return response;

        } catch (GPUdbException ex) {
            // A failover, a re-send, a report to the caller, or a submission
            // error, as decided above
            throw ex;
        } catch (Exception ex) {
            GPUdbLogger.debug_with_info( "Caught Exception: " + ex.getMessage() );
            // Some sort of submission error
            throw new SubmitException(url, payload, ex.getMessage(), ex);
        } finally {
            // Release all resources held by the responseEntity
            if ( responseEntity != null ) {
                EntityUtils.consumeQuietly( responseEntity );
            }

            // Close the stream
            if ( postResponse != null ) {
                try {
                    postResponse.close();
                } catch (IOException ex) {
                    GPUdbLogger.error( ex.getMessage() );
                }
            }
        }
    }   // end submitRequestRaw


    /**
     * @return  whether a reply's body is text, such as a gateway's error page
     */
    private static boolean isTextReply( HttpEntity entity ) {
        return entity != null &&
               entity.getContentType() != null &&
               entity.getContentType().length() > 0 &&
               entity.getContentType().startsWith( "text" );
    }


    /**
     * Reads a JSON reply's body, failing over where the connection is lost
     * while it is read.
     *
     * @param url  the URL the request was sent to
     * @param entity  the reply's body, or {@code null}
     * @param payload  the request's payload, for reporting, or {@code null}
     * @return  the body, or {@code null} where the reply has none
     */
    private static String readReplyBody( URL url, HttpEntity entity, String payload ) throws GPUdbException {
        if (entity == null)
            return null;

        try {
            return EntityUtils.toString( entity, StandardCharsets.UTF_8 );
        } catch (IOException | ParseException ex) {
            GPUdbExitException lost = readFailure( url, ex );
            if (lost != null)
                throw lost;
            throw new SubmitException( url, payload, ex.getMessage(), ex );
        }
    }


    /**
     * @return  the start of a text reply's body, as its message
     */
    private static String truncateReplyMessage( String body ) {
        return (body == null || body.length() <= TEXT_REPLY_MESSAGE_LIMIT) ? body : body.substring( 0, TEXT_REPLY_MESSAGE_LIMIT );
    }


    /**
     * Throws the failure for a JSON reply with an error status, unless the
     * reply is one reported to the caller in its own body:  a JSON
     * reply rejecting the request is returned, as it always has been, with its
     * {@code status} and {@code message} for the caller to read.
     *
     * @param url  the URL the request was sent to
     * @param statusCode  the reply's HTTP status code
     * @param reasonPhrase  the reply's reason phrase
     * @param message  the reply's message, or {@code null}
     */
    private static void throwUnlessReported( URL url, int statusCode, String reasonPhrase, String message ) throws GPUdbException {
        GPUdbException failure = replyFailure( url, statusCode, reasonPhrase, message,
                (message == null || message.isEmpty()) ? reasonPhrase : message );

        if (failure instanceof GPUdbExitException ||
            failure instanceof GPUdbUnauthorizedAccessException ||
            statusCode >= HttpURLConnection.HTTP_INTERNAL_ERROR)
            throw failure;
    }


    /**
     * Submits a request to GPUdb via the specified URL and returns the
     * response as a JSON string, optionally compressing the request
     * before sending. The request will only be compressed if
     * {@code enableCompression} is {@code true} and the
     * {@link GPUdb#GPUdb(String, GPUdbBase.Options) GPUdb constructor} was
     * called with the {@link Options#setUseSnappy(boolean) Snappy compression
     * flag} set to {@code true}.
     * 
     * NOTE:  This method's primary use is in support of
     * {@link #getRecordsJson} and its other variants.
     *
     * IMPORTANT:  This method will *not* attempt to fail over to an available
     * cluster if the current one goes down.
     *
     * @param url                the URL to send the request to
     * @param enableCompression  whether to compress the request
     * @param responseTimeout    a positive integer representing the number of
     *                           milliseconds to use for connection timeout
     * 
     * @return  The response as a JSON map of values.  If the top-level
     *          {@code status} key is {@code OK}, the response will be available
     *          under the {@code data} key, including the response records under
     *          the {@code records} key and whether more matching records exist
     *          to be retrieved under the {@code has_more_records} key; if the
     *          {@code status} is {@code ERROR}, the error message will be
     *          available under the {@code message} key.
     *
     * @throws SubmitException if an error occurs while submitting the request
     */
    public String submitRequestRaw( URL url,
                                    boolean enableCompression,
                                    int responseTimeout)
            throws SubmitException, GPUdbExitException, GPUdbException {
        return sendWithRetries( url, RequestRetries.connectionDefault(),
                () -> submitRequestRawOnce( url, enableCompression, responseTimeout ) );
    }


    /**
     * Sends a request with no payload once, without re-sending it on failure.
     *
     * @param url                the URL to send the request to
     * @param enableCompression  whether to compress the request
     * @param responseTimeout    the number of milliseconds to wait for a response
     * @return  the response
     *
     * @throws SubmitException if an error occurs while submitting the request
     */
    private String submitRequestRawOnce( URL url,
                                         boolean enableCompression,
                                         int responseTimeout)
            throws SubmitException, GPUdbExitException, GPUdbException {

        HttpPost              postRequest    = null;
        HttpEntity            responseEntity = null;
        HttpHost              host           = null;
        ClassicHttpResponse postResponse     = null;
        long                  requestTime    = 0;

        try {
            GPUdbLogger.trace_with_info( "Sending request to " + url.toString() );

            // Use the given timeout, instead of the member variable one
            postRequest = initializeHttpPostRequest( url, responseTimeout );
            host = new HttpHost( url.getProtocol(), url.getHost(), url.getPort() );

            // Execute the request
            try {
                requestTime = System.currentTimeMillis();

                postResponse = this.httpClient.executeOpen( host, postRequest, null );
            } catch ( javax.net.ssl.SSLException ex) {
                // Report certificate problems; retry everything else
                if (RetryRules.isHandshakeCutOff( ex ))
                    throw sendFailure( url, ex, requestTime, false );
                throw sslFailure( url, ex );
            } catch (Exception ex) {
                // Trigger an HA failover at the caller level; a request with
                // no body is written in full once its connection is made
                throw sendFailure( url, ex, requestTime, true );
            }

            // Get the status code and the messages of the response
            StatusLine statusLine = new StatusLine(postResponse);
            int statusCode = statusLine.getStatusCode();
            String responseMessage = statusLine.getReasonPhrase();

            // Get the entity and the content of the response
            responseEntity = postResponse.getEntity();

            String json = readReplyBody( url, responseEntity, null );

            if (GPUdbLogger.isTraceEnabled())
                GPUdbLogger.trace_with_info(String.format(
                        "<Status|Message|Entity>: <%d|%s|%s>",
                        statusCode, responseMessage, responseEntity
                ));

            // Ensure that we're not getting any HTML snippet (may be
            // returned by the HTTPD server); its text is the reply's message
            if (isTextReply( responseEntity ))
                throw replyFailure( url, statusCode, responseMessage, truncateReplyMessage( json ), textReplyDescription( statusCode, responseMessage ) );

            if (!isSuccessStatus( statusCode ))
                throwUnlessReported( url, statusCode, responseMessage, jsonReplyMessage( json ) );

            return json;
        } catch (GPUdbException ex) {
            // A failover, a re-send, a report to the caller, or a submission
            // error, as decided above
            throw ex;
        } catch (Exception ex) {
            GPUdbLogger.debug_with_info( "Caught Exception: " + ex.getMessage() );
            // Some sort of submission error
            throw new SubmitException(url, null, ex.getMessage(), ex);
        } finally {
            // Release all resources held by the responseEntity
            if ( responseEntity != null ) {
                EntityUtils.consumeQuietly( responseEntity );
            }

            // Close the stream
            if ( postResponse != null ) {
                try {
                    postResponse.close();
                } catch (IOException ex) {
                    GPUdbLogger.error( ex.getMessage() );
                }
            }
        }
    }   // end submitRequestRaw


    /**
     * @return  the {@code message} of a JSON reply, or {@code null} where it
     *          has none or is not JSON
     */
    private static String jsonReplyMessage( String json ) {
        if (json == null || json.isEmpty())
            return null;
        try {
            JsonNode message = JSON_MAPPER.readTree( json ).get( "message" );
            return (message == null || message.isNull()) ? null : message.asText();
        } catch (IOException ex) {
            return null;
        }
    }
    // Utilities

    /**
     * Verifies that GPUdb is running on the server.
     *
     * IMPORTANT:  This method will attempt to fail over to an available cluster
     * if the current one goes down.
     *
     * @throws GPUdbException if an error occurs and/or GPUdb is not running on
     * the server
     *
     * @deprecated Do not use; this method will be removed soon.  It fails over
     * to another cluster on any connection error, outside the rules every other
     * request follows.  Use {@link #ping(URL)} with {@link #getURL()} to check
     * the current cluster instead.
     */
    @Deprecated(since = "7.2.3", forRemoval = true)
    public void ping() throws GPUdbException {
        URL url = getURL();
        final RingTrip trip = startRingTrip();
        while (true) {
            HttpURLConnection connection = null;

            try {
                GPUdbLogger.debug_with_info( "Pinging URL: " + url.toString() );
                connection = initializeHttpConnection( url );

                // Ping is a get, unlike all endpoints which are post
                connection.setRequestMethod("GET");

                byte[] buffer = new byte[1024];
                int index = 0;

                try (@SuppressWarnings("resource") InputStream inputStream = connection.getResponseCode() < 400 ? connection.getInputStream() : connection.getErrorStream()) {
                    if (inputStream == null) {
                        throw new IOException("Server returned HTTP " + connection.getResponseCode() + " (" + connection.getResponseMessage() + ").");
                    }

                    int count;

                    while ((count = inputStream.read(buffer, index, buffer.length - index)) > -1) {
                        index += count;

                        if (index == buffer.length) {
                            buffer = Arrays.copyOf(buffer, buffer.length * 2);
                        }
                    }
                }

                String response = new String(Arrays.copyOf(buffer, index));

                if (!response.equals("Kinetica is running!")) {
                    throw new GPUdbException("Server returned invalid response: " + response);
                }

                return;
            } catch (GPUdbException ex) {
                throw ex;
            } catch (Exception ex) {
                try {
                    trip.met( url + ": " + ((ex.getCause() == null) ? ex.toString() : ex.getCause().toString()) );
                    url = switchURL( url, trip );
                } catch (GPUdbHAUnavailableException ha_ex) {
                    // We've now tried all the HA clusters and circled back
                    throw new GPUdbException(ex.getMessage(), ex, true);
                }
            } finally {
                if (connection != null) {
                    try {
                        connection.disconnect();
                    } catch (Exception ex) {
                    }
                }
            }
        }
    }   // end ping at the current url


    /**
     * Pings the given URL and returns the response.  If no response,
     * returns an empty string.  Use the timeout of this GPUdb class.
     *
     * @return the ping response, or an empty string if it fails.
     */
    public String ping(URL url) {
        return ping( url, this.timeout );
    }


    /**
     * Pings the given URL and returns the response.  If no response,
     * returns an empty string.
     *
     * @param url  the URL to which the connection needs to be made
     * @param connectionTimeout a positive integer representing the number of
     *                milliseconds to use for connection and read timeouts
     *
     * @return the ping response, or an empty string if it fails.
     */
    public String ping(URL url, int connectionTimeout) {
        GPUdbLogger.debug_with_info( "Pinging URL: " + url.toString() );

        HttpURLConnection connection = null;

        try {
            connection = initializeHttpConnection( url, connectionTimeout );

            // Ping is a get, unlike all endpoints which are post
            connection.setRequestMethod("GET");

            byte[] buffer = new byte[1024];
            int index = 0;

            try (@SuppressWarnings("resource") InputStream inputStream = connection.getResponseCode() < 400 ? connection.getInputStream() : connection.getErrorStream()) {
                if (inputStream == null) {
                    throw new IOException("Server returned HTTP " + connection.getResponseCode() + " (" + connection.getResponseMessage() + ").");
                }

                int count;

                while ((count = inputStream.read(buffer, index, buffer.length - index)) > -1) {
                    index += count;

                    if (index == buffer.length) {
                        buffer = Arrays.copyOf(buffer, buffer.length * 2);
                    }
                }
            }

            String response = new String(Arrays.copyOf(buffer, index));

            return response;
        } catch (Exception ex) {
            return "";
        } finally {
            if (connection != null) {
                try {
                    connection.disconnect();
                } catch (Exception ex) {
                }
            }
        }
    }   // ping URL


    /**
     * Verifies that GPUdb is running at the given URL (does not do any HA failover).
     * Uses a 5-second timeout, not the timeout of this connection, so that we
     * don't wait for a long time if the server at the given URL is not
     * accessible.
     *
     * @return true if Kinetica is running, false otherwise.
     */
    public boolean isKineticaRunning(URL url) {

        // Use a short timeout (5 seconds), not this connection's timeout
        String pingResponse = ping( url, DEFAULT_SERVER_CONNECTION_TIMEOUT );
        GPUdbLogger.debug_with_info( "HTTP server @ " + url.toString() + " responded with: '" + pingResponse + "'" );
        if ( pingResponse.equals("Kinetica is running!") ) {
            // Kinetica IS running!
            return true;
        }

        // Did not get the expected response
        return false;
    }   // end isKineticaRunning

}
