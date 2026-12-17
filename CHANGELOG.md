# GPUdb Java API Changelog

## Version 7.2

### Version 7.2.3.35 - 2026-12-17

#### Changed
-   The host manager URL is now derived from the head node's URL; the server's
    `conf.host<i>_host_manager_public_url` and `conf.hm_http_port` parameters
    are no longer used.
-   A cluster's multi-head capability is now re-assessed when that cluster is
    re-assessed (fail-over, fail-back, rank addition/removal, etc.), in the case
    that multi-head was disabled initially due to auto-discovery failure.
-   The hostname regex now applies to server-advertised addresses only.  If none
    match, the cluster will be head-node-only through the user-given URL.
-   A cluster's worker rank addresses are now (re)established each time the
    client connects or fails over to that cluster, not at discovery.
-   A running cluster whose properties cannot be read at connect -- or whose
    record cannot be built from them -- is now kept in the ring at the
    user-given URL; the connection starts on a live cluster whose properties
    were read.
-   Auto-discovered HA cluster head nodes are now connected to using the URLs
    from the HA ring nodes system property of user-given clusters, instead of
    using the URLs that those clusters advertise for themselves.
-   A `BulkInserter` or `RecordRetriever` in degraded mode now returns to its
    worker ranks if a later check finds them live, on that cluster or on one
    failed over to.
-   The initial connection attempt time-out parameter marks the time of the
    final discovery retry; no back-off wait period will exceed it and retry.
-   A worker list supplied to a `BulkInserter` or `RecordRetriever` is now kept
    until the connection moves to another cluster.
-   The warning for a worker rank that answers on none of its addresses now
    lists them.

#### Deprecated
-   `Options.setClusterReconnectCount()` and `getClusterReconnectCount()`; no
    effect since 7.1.9.

#### Fixed
-   A `BulkInserter` whose inserts fail with 500s or time-outs when failing
    over no longer fails over without end.
-   A `RecordRetriever` whose lookups fail with 500s or time-outs when failing
    over no longer fails over without end.
-   A failed request's last fail-over will no longer land on a cluster it had
    already tried.
-   A `BulkInserter` sending through the head node -- on a replicated table,
    or with multi-head disabled -- no longer keeps sending to the cluster the
    connection failed over or back from.
-   A connection whose discovery failed at connect will no longer stay on a
    cluster in draining status when auto-discovery and fail-over are both
    enabled.
-   Multi-head is now disabled if a usable address for any worker rank can't be
    determined instead of failing the connection to the cluster entirely.
-   Multi-head can no longer be turned on for a cluster whose advertised head
    address was unreachable, but whose worker ranks were later found to be live.
-   TLS host-name verification failure when a server's advertised head address
    was used instead of the user-given one.
-   Auto-discovery failure with an initial connection attempt time-out set
    returning the wrong error.
-   The fail-back poller re-polling immediately when a poll errored out.
-   The fail-back poller did not set the user-specified HTTP headers that may be
    required in a proxy or gateway setup and thus fail to fail back.
-   The fail-back poller keeping the main client alive if the main client was
    terminated without calling `close()`.
-   An HA ring peer advertised at several addresses was tried at one only,
    the first the hostname regex accepted, and recorded as down if that one
    did not answer.  Every accepted address is now tried, and an address
    that several peers advertise -- a container bridge gateway that is the
    same on every machine, say -- is tried last, since it cannot name one
    of them.  A peer advertised at no usable address at all, which previously
    failed discovery of the whole ring, is skipped with a warning.
-   A client connected through a proxy or an alias probed the worker ranks
    on the head node's host in advertised order on every refresh:  the alias
    was taken as that host's preferred address although no rank was
    advertised under it, and no address that answered could replace it.  The
    first rank address that answers is now preferred, as on every other host.
-   Allowed the user-given primary URL to match the user-given head node URL,
    not just the server-advertised one, for determining fail-back cluster.
-   An HA ring naming a cluster by its second public address, or by a head
    rank address the hostname regex or a probe had passed over, recorded the
    cluster a second time, as down.  A cluster's record now carries every
    address advertised for its head rank, so the ring finds the record
    already made; an address the ring advertises under several peers does not
    count, since it names none of them.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.3.34 - 2026-12-04

#### Fixed
-   Links, in comments, to new documentation site


### Version 7.2.3.33 - 2026-12-01

#### Security
-   Upgraded SLF4J from 2.0.13 to 2.0.17.
-   Upgraded Logback from 1.3.16 to 1.5.38, as 1.3.x is EOL; API unaffected, but
    for clients that run Logback's socket server, place Janino on the classpath,
    or let their Logback configuration file be written by others, fixes:
    -   CVE-2026-1225
    -   CVE-2026-9828
    -   CVE-2026-10532
    -   CVE-2026-13006

#### Changed
-   Switched client version header key from `User-Agent` to `X-Kinetica-Client`.

#### Deprecated
-   `getUserAgent()`, `buildUserAgent()` and `HEADER_USER_AGENT`, which name a
    header the API no longer sets; use `getClientHeader()`,
    `buildClientHeader()` and `HEADER_CLIENT`.  The deprecated methods return
    the `X-Kinetica-Client` value until they are removed.

#### Fixed
-   Distributed key lookups given a sort option or given no key or expression
    now go to the head node instead of erroring out.
-   Distributed key lookups on a replicated table are now pinned to a
    randomly-chosen rank after the first read.


### Version 7.2.3.32 - 2026-11-18

#### Changed
-   The specific cause for multi-head operations not being available on a
    cluster is now logged.

#### Fixed
-   Only the cluster whose head rank is unreachable at its advertised addresses
    operates in degraded mode; HA discovery still continues on.
-   `WorkerList(GPUdb)`, and a `BulkInserter` or `RecordRetriever` built
    without a worker list, could take the rank addresses a cluster advertises
    before the connection had checked that they answer.  The list named ranks
    the client could not reach, and the object started on them and rebuilt on
    its first flush or retrieval.  The connection's check now runs first, so
    the first such construction after an arrival carries its cost, one request
    per rank.
-   Honored disabling of auto-discovery even after fail-over/fail-back.
-   `GPUdbFileHandler.upload()` and `ingest()` read a local name holding a
    `[` or `{` as a pattern even when a file of that name existed, so
    `q[1].csv` selected `q1.csv` and was refused as matching nothing where
    there was no such file.  A file or directory of the literal name is now
    taken first, and a name is read as a pattern only when nothing exists
    under it.
-   On Windows, `GPUdbFileHandler.upload()` and `ingest()` refused every
    absolute local path written with backslashes -- a file, a pattern or a
    directory -- as matching no local file, because the backslash was read
    as the glob escape it is on other platforms.  Relative paths, and paths
    written with forward slashes, were unaffected.


### Version 7.2.3.31 - 2026-11-16

#### Security
-   Upgraded Snappy from 1.1.10.8 to 1.1.10.9; API unaffected, but for clients
    that use decompression through the embedded Snappy library, fixes:
    -   CVE-2026-93451
    -   CVE-2026-108106
    -   CVE-2026-116590


### Version 7.2.3.30 - 2026-11-15

#### Added
-   `RecordRetriever.lookup()` returns the records a lookup matches as an
    `Iterable`, read from the server a page at a time, with `size()` for the
    count.  On a replicated table every page comes from one worker rank,
    drawn at random for that lookup, so each lookup is consistent and lookups
    with the same expression are spread over the ranks; `getByKey()` with an
    offset keeps one rank per retriever for an expression instead, since one
    call cannot know whether the next is its next page.  A lookup is read
    once, and fails rather than continue from another rank if the cluster or
    shard mapping changes during it.

#### Changed
-   `GPUdbFileHandler.upload()` and `ingest()` now throw a `GPUdbException`
    when a file pattern matches no local file, instead of uploading nothing;
    and when a given file, pattern, or directory cannot be read while the
    files are being resolved, instead of logging it and uploading the files
    resolved so far.  Every such problem in the request is named in the one
    exception, and nothing is uploaded.
-   `GPUdbFileHandler.upload()` and `ingest()` now throw a `GPUdbException`,
    before uploading anything, when two of their files would be uploaded to the
    same path (two files of the same name given from different directories),
    instead of uploading one over the other, or ingesting one of them twice.
    The same file given twice is uploaded once.
-   A `TypeObjectMap` now throws a `GPUdbRuntimeException` for a number out of
    the range of the type it is converted to (between a field and a column of
    different numeric types), instead of silently wrapping it.
-   `GPUdbFileHandler.Options.setFullFileDispatcherThreadpoolSize()` accepts
    any positive number; it was capped at the number of processors.
-   Added `ErrorHandlingMode.SKIP`, `FileType.AVRO`, `FileType.GDB` and
    `PartitionType.SERIES`.
-   Added `getDefault()` to `ErrorHandlingMode`, `FileType` and
    `TypeInferenceMode`, returning the server's defaults; deprecated
    `ErrorHandlingMode.defaultMode()` and the misnamed
    `defaultPartitionType()` of `FileType` and `TypeInferenceMode`.
-   `BulkInserter.setJsonOptions(null)` on an inserter created for JSON now
    throws an `IllegalArgumentException`, instead of making every later
    `insert()` throw a `NullPointerException`.
-   Deprecated `GPUdbBase.ping()`, the overload with no arguments; do not use
    it, as it will be removed soon.  Use `ping(URL)` with `getURL()` instead.

#### Fixed
-   A server that closed or reset the connection during the TLS handshake was
    reported as a certificate error, with advice to add a trust store, and the
    request was neither re-sent nor failed over.  It is now treated as a
    connection that could not be made, and re-sent/failed over.
-   `IngestOptions.setColumnsToLoad()` and `setColumnsToSkip()` sent the column
    names as a JSON array, which the server rejected; they are now sent as a
    comma-separated list.  `columns_to_load` is positional, so both setters
    gain a `List` overload that keeps the order given.
-   `TableCreationOptions.setForeignKeys()` joined the foreign keys with
    commas; they are now separated by semicolons, as the server expects.
-   `TableCreationOptions.setPartitionType()` now sends the partition type in
    uppercase, as the server documents it.
-   `GPUdbFileHandler.upload()` and `ingest()`, with the `recursive` upload
    option (the default), also uploaded files of the same name found in the
    subdirectories beside a file given by name.  A file given by name is now
    uploaded alone; `recursive` applies to patterns and to directories.
-   `GPUdbFileHandler.kifsDirectoryExists()`, `kifsDirectoriesExist()` and
    `kifsFileExists()` were false for the home directory given as `~`, so
    `upload()` to `~` failed with "Remote directory does not exist".
-   `GPUdbFileHandler.deleteFilesInDir()` threw for a directory that does not
    exist, even with `noErrorIfNotExists` on (its default).  A missing
    directory is now passed over; a connection failure, or any other error,
    is still thrown.
-   A failed `GPUdbFileHandler.upload()` of files small enough to be sent in
    one request did not say which files had failed.  The error, and the
    result given to the upload listener, now name the files of the request
    that failed.
-   `GPUdbFileHandler.download()`, with `overwriteExisting` off, downloaded a
    file that already exists locally before discarding it; it is no longer
    downloaded.
-   `GPUdbFileHandler.ingest()` of a directory, or of a pattern with the
    `recursive` upload option (the default), uploaded a file found in a
    subdirectory under that subdirectory but ingested and deleted it by its
    name alone.  Such a file was not ingested, or the file of the same name
    above it was ingested in its place, and its uploaded copy was left in
    KiFS.  Each file is now ingested from, and deleted at, the path it was
    uploaded to.
-   A `RecordRetriever` took the pages of a lookup on a replicated table from
    different worker ranks when another lookup, or another thread, ran between
    them.  The rank is now chosen by the lookup's expression, so one
    retriever's lookups with the same expression stay on one rank; different
    retrievers spread the same expression over the ranks.
-   `RecordRetriever.getByKey()` and `getColumnsByKey()`, given an offset,
    dropped it when they tried a lookup again after a failover or a shard-map
    update, and returned the first page instead of the one asked for.
-   `BulkInserter.setJsonOptions()` changed the options of the inserter but
    not of the queues it had already built, which kept sending with the
    options given at construction.  Each batch is now sent with the options
    in force when it is cut.
-   The `BulkInserter` constructors reported every failure to look up the
    table as "Table ... does not exist!", a lost connection included.  A
    connection failure is now thrown as it is, and a rejection keeps the
    server's message and the original exception as its cause.
-   A server version with four components, without a build number, failed to
    parse.
-   The documentation of `GPUdbBase.Options.setUseSnappy()` (on by default),
    `GPUdbVersion.equals()` (ignores the build number),
    `GPUdbBase.isKineticaRunning()` (a 5-second timeout) and
    `TypeObjectMap.fromClass()` (columns are not ordered by name) now matches
    what the code does.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.3.29 - 2026-11-08

#### Changed
-   Improved ingest performance by reducing lock acquisitions from 2 to 1 when
    inserting a record into a batch, and using a multi-threaded background
    service for inserting record batches only when it would benefit.

#### Fixed
-   A connection given a trust store (`GPUdbBase.Options.setTrustStoreFilePath()`)
    or an OAuth token now fails back to its primary cluster.
-   A `BulkInserter` under concurrent inserts could hang during a fail-over:
    a thread sending a batch that failed over and a thread flushing a full
    batch each waited for a lock the other held.  Neither waits for the other
    now.
-   A `BulkInserter` rebuilding its queues for another cluster, or for a
    changed shard mapping, could silently drop a record another thread queued
    at that moment.  Such a record is now queued again against the new
    mapping.
-   A `BulkInserter` that stops accepting records after a per-record error
    (`return_individual_errors`) cleared its queues while other threads were
    still inserting into them, which could corrupt a queue.
-   A closed `BulkInserter` now throws `IllegalStateException` when reused.
-   A `BulkInserter` now retries requests, with a back-off delay, when the
    server's HA queues are initializing after startup, instead of repeatedly
    failing over and failing back for several seconds.
-   `GPUdbBase.Options.setTcpKeepIdle()`, `setTcpKeepInterval()` and
    `setTcpKeepCount()` had no effect:  with TCP keep-alive on, a connection
    was probed after 5 seconds idle, every 5 seconds, whatever they were set
    to.  They now apply, to HTTP and HTTPS connections alike.  Once any of
    them is set, one left at 0 takes the operating system's default; with none
    set, the 5-second probing remains the default, as their documentation now
    says.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.3.28 - 2026-10-29

#### Added
-   `GPUdbBase.Options.setSessionId()`, so several `GPUdb` objects can share
    one session's `#name` temp tables.
-   `GPUdb` now has `close()` and implements `AutoCloseable`.
-   Each `GPUdb` is its own session for SQL `#name` temp tables: two `GPUdb`
    objects for the same user no longer share one `#name`.  Closing a `GPUdb`
    drops the temp tables it created; one that is never closed has them dropped
    when it is garbage collected, on a best-effort basis.

#### Changed
-   A connection is addressed by the URL it was given, rather than by an address
    the cluster advertises for its head rank.  `getURL()` reports the address you
    passed in.
-   Multi-head operations are disabled, with a warning naming the address, where
    a cluster advertises a loopback address or one belonging to the client's own
    interfaces.
-   The host manager is addressed using the server-provided URL, where the
    cluster publishes one, rather than by an address derived from the
    connection.
-   A request is re-sent to the same server only where a second copy cannot
    be applied twice; otherwise it fails over, or fails with a single cluster:
    -   A request that timed out, or lost its connection, after it was sent in
        full is no longer re-sent, since the server may have applied it.  Under
        heavy load this surfaces timeouts that re-sends used to absorb; raise
        `Options.setTimeout()`, or re-send a request that is safe to repeat
        yourself.  The API's own reads of table, type, shard and server
        metadata, and listings of KiFS files and directories, are still
        re-sent.
    -   A reply saying the server is shutting down, exiting, offline, starting
        up, restricted to admin users, draining its HA queue, migrating, or has
        a rank down fails over at once instead of being re-sent.
    -   A reply saying a rank failed while handling the request fails over
        instead of being reported.
    -   A gateway's error page with a status below 500, and a request sent to a
        host manager other than the head's, are reported at once.
    -   A 504 is now re-sent, as a 502 or 503 is.
    -   `Options.setMaxRetries()` now defaults to 3, down from 5.
-   A `BulkInserter` batch is re-sent to the same cluster up to the inserter's
    own `setMaxRetries()` times, now defaulting to 7, so it is sent at most 8
    times rather than 24; the connection's `setMaxRetries()` no longer adds to
    it.  If the table has a primary key, it will be marked safe for re-sends; if
    multiple sends land, the final response will reflect the insert/update
    status at that time.
-   `insertRecordsFromJson()` fails over, rather than returning an `ERROR`
    reply, when the reply says the server is draining its HA queue or is in
    another of the states above.
-   The shaded JAR no longer carries the unused Apache Commons Compress, Codec,
    or IO.  A project that was picking any of them up through `gpudb-api` rather
    than declaring it must now declare it.
-   The shaded JAR no longer carries Snappy's compiled library for less
    frequently used platforms.  On any other platform the client warns and sends
    requests uncompressed.
-   `GPUdbFileHandler.ingest()` returns an `IngestResult` holding the target
    table and the counts of records inserted, skipped and updated, and a failure
    it throws now carries the underlying error as its cause.
-   Upgraded Jackson libraries to 2.22.4.

#### Fixed
-   A misconfigured cluster advertising connection URLs that coincided with
    addresses local to the client would result in the client sending all
    requests to its local interfaces instead of the remote cluster.  Could
    manifest if a client local to one cluster in a ring connected to another
    cluster in the same ring, where both clusters had identical networking
    configurations; e.g., a data source in cluster A contacting cluster B.
-   Constructing a `GPUdb` failed with an uncaught error on a platform Snappy
    has no library for, rather than falling back to uncompressed requests.
-   Non-ASCII usernames and passwords being sent in the JVM's default charset
    instead of UTF-8, which could fail authentication where that default is not
    UTF-8; e.g., Java 11 or 17 on Windows.
-   A JSON `BulkInserter` silently dropped a batch it could not send.  It is now
    handled as a `GenericRecord` batch is, and reported in an `InsertException`.
-   `GPUdbFileHandler.ingest()` no longer leaves a copy of every file it ingests
    or fails to ingest in the user's KiFS home directory.
-   `TableCreationOptions.setReplicated()` being ignored by
    `GPUdbFileHandler.ingest()`.
-   `Type.getFullDefinition()` failing for columns whose type is set by a
    property, such as `char16` or `decimal(10,2)`, and producing definitions
    the server rejects for `uuid` columns and for columns with more than one
    other property.

#### Notes
-   Two clusters whose advertised addresses and names are identical remain
    indistinguishable to a client, so a cluster misconfigured to advertise
    another's addresses exactly is still reached.  Give each cluster its own
    `cluster_name` and addresses.
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.3.27 - 2026-09-30

#### Fixed
-   Sharing an options map between two simultaneous uses of `GPUdbSqlIterator`
    would point both at one server-side result table.  Two statements running
    at the same time raced to create it and one would fail; where they did not
    overlap, either could return the other's rows instead of its own, with no
    error.  The two also competed when cleaning the table up afterwards.  There
    is now no contention.  A query whose result is read in a single page and
    non-simultaneous uses of `GPUdbSqlIterator` were unaffected.
-   `GPUdbSqlIterator` dropped each of its server-side tables once per page
    read rather than once, so a long iteration closed with hundreds of
    redundant requests.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.3.26 - 2026-09-28

#### Added
-   `GPUdbFileHandler.Options.setMaxUploadBytesInFlight(long)`, a ceiling on the
    file payloads an upload holds in memory at once.  It defaults to a sixteenth
    of the JVM's maximum heap, capped at 128 MB, so a smaller heap gets a
    smaller budget.

#### Changed
-   Each multi-head rank address is now resolved from every address the cluster
    names for it, which can include: the configured public URL, the configured
    private URL, and the host's own interface addresses; the first that answers
    is the one used, so a cluster that previously fell back to head-node-only
    because the single address tried was unreachable might now use multi-head.
    It may take longer to determine a cluster is unreachable now that all URLs
    are tried.
-   `hostname_regex` now keeps **every** address of a rank whose host it
    matches, not just the first.
-   A `hostname_regex` matching none of the addresses a cluster advertises no
    longer fails the connection where it does match one of the user-given URLs.
    The connection continues through that URL, head-node only, and warns that it
    has.  When the pattern matches none of the user-given or server-advertised
    URLs, the connection will fail.

#### Fixed
-   Uploading several files in one call could fail with `Cannot allocate memory`
    when the files were large in total, even though each was small enough to be
    sent whole and no single one came close to the heap.  Uploads now wait for
    outstanding work before reading more files, holding a bounded amount at any
    moment.  A large multi-file upload may take longer as a result; raise
    `setMaxUploadBytesInFlight` to trade the memory back for throughput.
-   Connecting with a hostname regex defined to a cluster with no reachable
    addresses will no longer be reported as a hostname regex-based error.

#### Notes
-   `RecordRetriever.getByKey(keyValues, expression, offset)` now applies the
    offset you pass.  Earlier servers ignored it and every multi-head lookup
    started at the first record.  Nothing changed in this client -- Kinetica
    7.2.3.21 began honoring the offset a multi-head lookup sends -- but code
    that compensated by requesting from the start and skipping records itself
    will now skip twice.
-   A multi-head lookup whose result exceeds the server's `max_get_records_size`
    now returns a page rather than the whole set, and sets `hasMoreRecords` on
    the response.  Check that flag if you rely on a single lookup returning
    everything.


### Version 7.2.3.25 - 2026-09-20

#### Changed
-   A cluster whose worker addresses cannot be reached from the client no
    longer induces degraded (head-node only) mode on the other clusters in the
    HA ring.
-   Failover now depends only on a cluster's head node being reachable.
-   Host manager requests no longer fail over.  A failed request now returns
    its error instead of being retried against another cluster; reissue it
    against the cluster you intend.  The retry it replaces could apply a
    management operation to a cluster the caller never named.
-   Removed support for server-advertised worker IPs/ports.
-   A `WorkerList` now uses the addresses the connection discovered for the
    cluster it is on.  A list passed to a `BulkInserter` or `RecordRetriever` is
    used as given, but is replaced with the new cluster's addresses after a
    fail-over.
-   `WorkerList(GPUdb)` no longer reports an error when a cluster names no
    worker addresses; the list is empty and the object uses the head node.
-   `isMultiHeadAvailable()` now returns `false` for a cluster the client has
    never reached -- one that was down when the connection was made, or whose
    configuration could not be read.  It previously returned `true` about worker
    addresses that had never been contacted.  Routing is unaffected: such a
    cluster yielded an empty worker list before and still does.  Check any code
    that reads this to distinguish states rather than to ask "can I use
    multi-head here" -- it no longer separates "never discovered" from "the
    server has no worker servers", which both now report `false`.  To tell
    whether a connection lost clusters while connecting, compare
    `getHARingSize()` or `getURLs()` against the ring you expect;
    `isAutoDiscoveryEnabled()` does not report it, since it reflects the option
    you set rather than what discovery achieved.
-   `WorkerList.isQueriedUrlList()` was removed from the public interface and
    converted to an internal method, as it was not needed by end users.
-   The hostname regex parameter usage has been updated:

    - it is now applied to the head rank's address as well as the worker ranks',
      wherever worker addresses are resolved
    - it is now used for distributed key look-ups (`RecordRetriever`)
    - it is now matched against the host part of an address only, never the
      scheme, port or path
    - it is now used as a prefix match, so a pattern of `172\.17\.` selects
      every address in the `172.17.*.*` range

      Note the consequence for an existing pattern: matching is no longer
      implicitly anchored at the end of the address, so `10\.0\.0\.1` now also
      selects `10.0.0.10` and `10.0.0.123`.  A pattern intended to name exactly
      one address should be given a trailing `$`.

#### Deprecated
-   `WorkerList(GPUdb, Pattern)` and `WorkerList(GPUdb, String)`.  The filter is
    ignored, with a warning, because one given here cannot survive a fail-over.
    Use `Options.setHostnameRegex` on the connection instead.  Both otherwise
    behave as `WorkerList(GPUdb)`.
-   `WorkerList(List)`, which is for internal use.  Pass `null` to a
    `BulkInserter` or `RecordRetriever` to use the connection's own worker
    addresses, or an empty `WorkerList` to decline multi-head for that object.
-   `WorkerList.getIpRegex()`, which now always returns `null`.  A worker list
    has no filter of its own; see `Options.getHostnameRegex`.

#### Fixed
-   Multi-head ingestion on a cluster with a rank removed via
    `/admin/remove/ranks` sent records to the wrong rank, and failed outright
    for records routed to the highest rank.
-   Multi-head ingestion lost queued records when the worker list was rebuilt
    and the client fell back to the head node.
-   Multi-head ingestion could send a record to a worker rank when it should
    have gone to the head node, if the record was inserted at the moment the
    inserter switched to head-node-only routing.
-   Multi-head retrieval from a replicated table could send a lookup to a
    removed rank.
-   Multi-head retrieval could not fail over to any cluster that had a removed
    rank.
-   Multi-head retrieval now refreshes its shard mapping when the server
    reports that data was re-routed while shards were being rebalanced.
-   Multi-head retrieval could not fall back to the head node when a cluster
    stopped advertising worker addresses this client can reach, and went on
    using addresses it had been told were gone.
-   Multi-head retrieval could send a lookup to the wrong rank, or fail
    outright, if it happened at the moment the worker list was rebuilt.
-   Multi-head ingestion and retrieval went on routing to worker ranks that a
    shard rebalance had moved out of reach, instead of falling back to the head
    node.  Worker reachability is now re-checked whenever the worker list is
    rebuilt, not only when the connection switches clusters.
-   A single unusable server-advertised address no longer costs the whole
    connection its multi-head operations.
-   A rank address naming no host is no longer used.  Such a rank appeared to
    be down rather than misconfigured, since the address could never connect.
    An address without a port is still accepted, since one behind a proxy may
    rely on the protocol default.
-   `getHostNames()` no longer reports entries that name no host.
-   Host manager requests went to an address that does not exist when the head
    node is reached through a path prefix, such as a proxied
    `https://host:8082/gpudb-0`.  The host manager path is now derived from the
    head node's own path instead of being assumed to sit at the root.
-   A cluster advertising no usable address could refuse the connection,
    blaming a hostname regex that was correct.  Such a cluster now connects
    without multi-head operations.
-   A failure to find a usable address for the head rank named it as `worker: 0`,
    so a correct hostname regex could be rejected by an error naming a worker
    that does not exist.  The head rank is now named as the head rank.
-   Failing over to a cluster that names no usable worker addresses reported an
    error instead of continuing through its head node.
-   An empty worker list, passed to turn multi-head off for one `BulkInserter`
    or `RecordRetriever`, was discarded on the first shard rebalance or
    fail-back, silently turning multi-head back on.  The choice now holds for
    the life of the object, and is the way to decline multi-head while keeping
    fail-over -- which disabling auto-discovery does not.
-   `RecordRetriever` documented passing `null` as the way to disable multi-head
    retrieval, which does the opposite -- the worker list is then taken from the
    connection and multi-head is used.  Pass an empty worker list instead; the
    documentation now says so.
-   Building with Gradle failed on a fresh clone with a missing
    `org.gradle.wrapper.GradleWrapperMain`; the wrapper is now checked in.

#### Notes
-   A connection that cannot use multi-head operations now says so, once, for
    the cluster it is actually using -- when first connecting, and each time a
    failover lands on a cluster whose workers this client cannot reach.
-   Auto-discovery and multi-head operations being disabled for a connection
    after the initial cluster lookup fails is now reported as a warning naming
    the cause.
-   A connection failure while checking whether a worker rank is reachable is no
    longer logged as an error.  That check is how a client discovers it must use
    the head node only, so a failure there is an expected result rather than a
    fault; it is logged at debug, and the outcome is still reported as a warning.
-   Multi-head ingestion and retrieval now report an error naming the table
    when the shard mapping cannot be retrieved from the server.  Retrieval
    previously fell back to the head node without reporting it.
-   Multi-head retrieval now reports the failure that actually caused a lookup
    to fail, with the underlying exception attached.


### Version 7.2.3.24 - 2026-08-20

#### Changed
-   Upgraded httpclient5 library to 5.6.4 to fix CVE-2026-64607.


### Version 7.2.3.23 - 2026-08-19

#### Changed
-   Multi-head retrieval by key now reports an unparseable shard key value,
    such as a malformed UUID, rather than returning no records for it.
-   Replaced the ThreeTen Backport (`org.threeten:threetenbp`) date/time
    library with the built-in `java.time` package, removing the dependency.
-   Upgraded json library to 20260814.
-   Shaded json library.

#### Fixed
-   Shard key calculation for `timestamp` columns holding a value outside the
    supported year range of 1000-2900, which was encoded as though it were in
    range; a BC timestamp no longer yields the same shard key as the AD
    timestamp of the same year.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.3.22 - 2026-07-31

#### Changed
-   Upgraded Jackson libraries to 2.22.1.

#### Fixed
-   Issue with reporting uploaded file names with large multi-part file uploads.


### Version 7.2.3.21 - 2026-07-29

#### Added
-   Gradle build support.

#### Changed
-   More consistent error handling support via `error_handling` option to DML
    methods.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.3.20 - 2026-07-08

#### Added
-   Checking of draining HA queue status on connection; fail over if so.
-   TCP keepalive options.
-   Support for default column values in the `BulkInserter`.

#### Changed
-   Upgraded jackson-databind library to 2.18.8.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.3.19 - 2026-05-18

#### Added
-   Passing of API name & version in HTTP headers.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.3.18 - 2026-05-13

#### Added
-   Initial support for default column values.

#### Changed
-   Optimized bulk ingest for single worker rank installations.

#### Fixed
-   Extra logging in `BulkInserter` for table permission check fails.
-   Broken logo link in readme file.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.3.17 - 2026-04-26

#### Added
-   Option to change the number of automatic retries of failed requests.
-   Clean up of fast connection manager.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.3.16 - 2026.04.09

#### Changed
-   Upgraded Snappy library to 1.1.10.8.


### Version 7.2.3.15 - 2026.03.22

#### Security
-   Upgraded Logback from 1.3.15 to 1.3.16; API unaffected, as the flaw needs
    the Janino library and the Spring Framework on the classpath and the API
    ships neither, but for clients that have both, fixes:
    -   CVE-2025-11226

#### Changed
-   Made error handling within the file handling API more consistent.


### Version 7.2.3.14 - 2026.03.02

#### Changed
-   Upgraded Jackson libraries to 2.18.6.


### Version 7.2.3.13 - 2026.03.01

#### Added
-   Support for array of bytes data type.

#### Changed
-   Upgraded Avro library to 1.12.1.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.3.12 - 2026-02-20

#### Added
-   JSON record `BulkInserter` constructors; these replace the previous scheme
    for JSON bulk ingest, which would require a table/record type parameter to
    the existing `Type` based constructors.

#### Changed
-   Reduced timeout for checking connectivity to server-known URLs that don't
    match user-given ones.
-   Improved ingest performance by pre-determining JSON vs. non-JSON ingest
    mode.
-   Streamlined initial connection sequence when multi-head is disabled on the
    server, as is the case with Developer Edition.
-   Streamlined auto-creation of worker lists by `BulkInserter`.
-   Properly applied hostname regular expression to `BulkInserter` worker ranks
    during fail-over.
-   Default HA fail-over mode is now sequential.
-   Updated examples.

#### Fixed
-   Error reporting in the file handling API.


### Version 7.2.3.11 - 2026-02-05

#### Changed
-   Better maintained ordering of cluster failover sequence when primary URL is
    specified in connection parameters.


### Version 7.2.3.10 - 2026-01-09

#### Changed
-   Improved glob support for uploading files via `GPUdbFileHandler`.


### Version 7.2.3.9 - 2025-12-18

#### Changed
-   Reverted Avro library to 1.11.5.


### Version 7.2.3.8 - 2025-12-18

#### Changed
-   Upgraded Avro library to 1.12.1.
-   Swapped Snappy compression limit formula for constant.


### Version 7.2.3.7 - 2025-12-17

#### Changed
-   Upgraded compilation to Java 11.
-   Reworked `BulkInserter` flush concurrency-handling scheme.
-   Client fail-back will trigger `BulkInserter` fail-back immediately before
    next insert.

#### Fixed
-   Issue with Snappy compression failing with large ingest payloads.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.3.6 - 2025-12-08

#### Changed
-   Prevented fail-over from re-checking current cluster before failing over.
-   Fail-over/fail-back processing to handle query planner down state.
-   Connectivity to all head nodes is verified, regardless of hostname matching.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.3.5 - 2025-12-02

#### Added
-   Automatic multi-head ingest via `BulkInserter`; no pre-creation of rank
    `WorkerList` is necessary.
-   Automatic multi-head lookup via `RecordRetriever`; no pre-creation of rank
    `WorkerList` is necessary.
-   Simplified `BulkInserter` constructors with automatic `WorkerList` creation.
-   Upgraded Avro library to 1.11.5.

#### Changed
-   Improved network overhead of `BulkInserter` construction.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.3.4 - 2025-11-21

#### Changed
-   Improved multi-threaded performance of multi-head ingest via `BulkInserter`.


### Version 7.2.3.3 - 2025-11-19

#### Fixed
-   Fixed tracking of decimal precision/scale when building a shard key.


### Version 7.2.3.2 - 2025-11-18

#### Added
-   Complete support for 12-byte `DECIMAL` data type.

#### Fixed
-   Preservation of HA failover order in user-given URLs.
-   Check of HA queue draining status on fail-back.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.3.1 - 2025-10-07

#### Changed
-   Switched retry handler to retry on higher-level `SocketException` instead of
    lower-level `ConnectException` & `NoRouteToHostException`.


### Version 7.2.3.0 - 2025-09-03

#### Fixed
-   Handling of multi-part KiFS upload that is too big for the target directory.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.2.16 - 2025-11-12

#### Fixed
-   Preservation of HA failover order in user-given URLs.


### Version 7.2.2.15 - 2025-10-07

#### Changed
-   Switched retry handler to retry on higher-level `SocketException` instead of
    lower-level `ConnectException` & `NoRouteToHostException`.


### Version 7.2.2.14 - 2025-09-03

#### Fixed
-   Handling of multi-part KiFS upload that is too big for the target directory.


### Version 7.2.2.13 - 2025-08-24

#### Changed
-   Improved forward-compatibility for new `DECIMAL` type.
-   Upgraded Apache Commons Lang3 library to 3.18.0.


### Version 7.2.2.12 - 2025-08-18

#### Fixed
-   Issue with `GPUdbSqlIterator` iterating over a batch size that is greater
    than the configured `max_get_records_size` on the server.

#### Notes
-   Check `CHANGELOG-FUNCTIONS.md` for endpoint related changes.


### Version 7.2.2.11 - 2025-06-08

#### Added
-   Greater protection for the `GPUdbSqlIterator` against errant iteration
    states being returned by the server.

#### Changed
-   Simplified reset of failover tracking after successful fail-back.
-   Aligned `GPUdbSqlIterator` with `Iterator` interface.

#### Fixed
-   `GPUdbSqlIterator` failing to iterate past the first batch of results.
-   `GPUdbSqlIterator` making a clear all database call when processing queries
    that don't use a paging table.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.2.10 - 2025-05-20

#### Added
-   Helper function for converting HA sync mode strings into enum constants.

#### Changed
-   Simplified design of fail-back poller.

#### Fixed
-   Handling of connection & fail-back when server blocks connections while
    processing HA-queued requests.
-   Fail-back poller not initiating after first fail-over/fail-back.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.2.9 - 2025-04-17

#### Added
-   Handled connection scenario where primary cluster is initially down.

#### Fixed
-   Handling of HA synchronicity mode and other protected headers.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.2.8 - 2025-03-27

#### Added
-   Retrying connections in case of HTTP 502 & 503 responses.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.2.7 - 2025-02-24

#### Added
-   Support for parallel HA modes.
-   More error types supported in retrying connections.

#### Changed
-   Upgraded Logback library to 1.3.15.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.2.6 - 2025-02-04

#### Changed
-   Switched read timeout on system status checks to the configured server
    connection timeout.


### Version 7.2.2.5 - 2025-01-30

#### Added
-   Improved error reporting on connection failures.

#### Changed
-   Switched retry handler to retry on `SocketTimeoutException` instead of
    `ConnectTimeoutException`.


### Version 7.2.2.4 - 2024-12-17

#### Added
-   Support for key lookups returning a subset of a table's columns with fewer
    lookup restrictions via `RecordRetriever.getColumnsByKey()`.
-   Support for key lookups returning records from a specified offset.
-   Report authorization error on HTTP 403 response; for deactivated users.


### Version 7.2.2.3 - 2024-10-29

#### Added
-   Failback to a primary cluster after failing over to a secondary cluster.

#### Changed
-   Upgraded Avro library to 1.11.4.

#### Fixed
-   Error message for bad URLs with auto-discovery disabled.
-   Potential resource leaks upon connection errors.


### Version 7.2.2.2 - 2024-10-24

#### Fixed
-   Issue with lookup up server version when auto-discovery is disabled.


### Version 7.2.2.1 - 2024-10-22

#### Changed
-   Modified server version extractor to handle all 5 version components.
-   Made the full set of system properties for the active cluster available.


### Version 7.2.2.0 - 2024-10-15

#### Changed
-   Modified POM for publishing to Maven Central Repository.
-   Upgraded Jackson core library to 2.17.1.
-   Downgraded Logback library to 1.3.14.
-   Upgraded SLF4j library to 2.0.13.

#### Fixed
-   Issue with dependent JDBC `fullshaded` driver terminating with no linked
    Snappy library.
-   JavaDoc generation warnings.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.1.0 - 2024-09-08

#### Added
-   OAuth2 authentication support.

#### Changed
-   Publishing to Maven Central Repository.

#### Fixed
-   Snappy error for `fullshaded` JDBC JAR.


### Version 7.2.0.5 - 2024-06-07

#### Fixed
-   Out-of-memory error when downloading large files.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.0.4 - 2024-04-04

#### Changed
-   Lowered default server connection timeout to 5 seconds.
-   Made server connection timeout (user-specified or default) govern connection
    timeouts in all cases of initially connecting to a server.
-   Deprecated `isKineticaRunning()` in favor of `isSystemRunning()`.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.0.3 - 2024-03-20

#### Added
-   Support for unsigned long types and null values in arrays.

#### Fixed
-   Concurrency issue with the use of `BulkInserter.insert(List)`.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.0.2 - 2024-03-13

#### Changed
-   Increased connection timeout from ~1 to 20 seconds to account for
    connections over high-traffic and public networks.
-   Upgraded Snappy library from 1.1.10.4 to 1.1.10.5.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.2.0.1 - 2024-02-27

#### Changed
-   Upgraded Apache HTTPClient5 library from 5.3 to 5.3.1.


### Version 7.2.0.0 - 2024-02-11

#### Added
-   Support for Array, JSON and Vector data.
-   `query()` & `execute()` methods for more easily running SQL statements.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.



## Version 7.1

### Version 7.1.10.5 - 2025-04-29

#### Added
-   Failover support for a cluster starting up and draining its HA queue


### Version 7.1.10.4 - 2024-09-08

#### Fixed
-   Snappy error for `fullshaded` JDBC JAR


### Version 7.1.10.3 - 2024-08-05

#### Changed
-   Publishing to Maven Central Repository


### Version 7.1.10.2 - 2024-07-15

#### Changed
-   Several security-related dependency updates


### Version 7.1.10.1 - 2024-06-07

#### Fixed
-   Out-of-memory error when downloading large files


### Version 7.1.10.0 - 2024-05-16

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.1.9.18 - 2024-04-04

#### Changed
-   Lowered default server connection timeout to 5 seconds
-   Made server connection timeout (user-specified or default) govern connection
    timeouts in all cases of initially connecting to a server
-   Deprecated `isKineticaRunning()` in favor of `isSystemRunning()`

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.1.9.17 - 2024-03-20

#### Fixed
-   Concurrency issue with the use of `BulkInserter.insert(List)`


### Version 7.1.9.16 - 2024-03-13

#### Changed
-   Increased connection timeout from ~1 to 20 seconds to account for
    connections over high-traffic and public networks
-   Upgraded Snappy library from 1.1.10.4 to 1.1.10.5

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.1.9.15 - 2024-02-29

#### Changed
-   Upgraded Apache HTTPClient5 library from 5.3 to 5.3.1


### Version 7.1.9.14 - 2023-12-21

#### Changed
-   Aligned read timeouts in cloud & non-cloud environments


### Version 7.1.9.13 - 2023-12-07

#### Changed
-   Upgraded Logback library from 1.2.10 to 1.2.13


### Version 7.1.9.12 - 2023-12-03

#### Added
-   `GPUdbSqlIterator` class for easily looping over the records of a SQL result
    set.

#### Changed
-   Upgraded Avro library from 1.11.1 to 1.11.3
-   Upgraded Snappy library from 1.1.10.1 to 1.1.10.4
-   Upgraded JSON library from 20230227 to 20231013


### Version 7.1.9.11 - 2023-10-24

#### Changed
-   Auto-disabled Snappy compression, if not available on the host system


### Version 7.1.9.10 - 2023-10-17

#### Fixed
-   Deadlock in multi-head ingest


### Version 7.1.9.9 - 2023-10-10

#### Fixed
-   Bug in thread-safety during multi-head ingest HA failover


### Version 7.1.9.8 - 2023-10-05

#### Fixed
-   Bug in multi-head ingest HA failover
-   Bug in head node JSON ingest


### Version 7.1.9.7 - 2023-09-17

#### Fixed
-   Bug in file download API


### Version 7.1.9.6 - 2023-08-11

#### Added
-   `getRecordsJson()` method & overloads for direct egress of data as JSON
    strings
-   `insertRecordsFromJson()` method overloads
-   `BulkInserter` constructor overloads

#### Fixed
-   Error handling for JSON support in `BulkInserter`


### Version 7.1.9.5 - 2023-07-31

#### Fixed
-   Support for large file downloads
-   Upgraded Snappy library from 1.1.8.4 to 1.1.10.1


### Version 7.1.9.4 - 2023-06-08

#### Added
-   Support for ULONG column type
-   Support for UUID column type & primary key


### Version 7.1.9.3 - 2023-04-30

#### Changed
-   Upgraded JSON library from 20220924 to 20230227


### Version 7.1.9.2 - 2023-04-26

#### Fixed
-   Support for routing through the head node all disabled multi-head operations


### Version 7.1.9.1 - 2023-04-23

#### Added
-   Multi-head ingestion support for JSON-formatted data
-   Support for HA failover when user-specified connection URLs don't match the
    server-known URLs; multi-head operations will still be disabled

#### Changed
-   Removed N+1 features & references


### Version 7.1.9.0 - 2023-03-19

#### Added
-   Examples of secure/unsecure connections; improved SSL failure error message

#### Changed
-   Fixed handling of timeout units
-   Fixed application of SSL handshake timeout to read requests
-   Improved error logging format

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.1.8.10 - 2023-02-16

#### Added
-   JSON support in `BulkInserter`

#### Changed
-   Upgraded Apache HTTP client library from 4.5.13 to 5.2.1
-   Fixed OOM errors during large file uploads
-   Improved handling of non-retryable `BulkInserter` errors
-   Improved usability of file handler example

#### Removed
-   Unneeded class references in logging output


### Version 7.1.8.9 - 2023-01-20

#### Added
-   Retry handler for `org.apache.http.conn.ConnectionTimeoutException` errors

#### Changed
-   Fixed cluster hostname matching check


### Version 7.1.8.8 - 2023-01-08

#### Added
-   Support for boolean type
-   `insertRecordsFromJson()` method for direct ingest of data as JSON strings

#### Changed
-   Improved reporting of SSL certificate errors
-   Updated Jackson databind version to 2.14.1


### Version 7.1.8.7 - 2022-11-30

#### Added
-   Improved reporting of permissions errors during `BulkInserter` insert


### Version 7.1.8.6 - 2022-11-21

#### Added
-   Table permissions check on `BulkInserter` instantiation

#### Changed
-   Updated Jackson databind version to 2.14.0
-   Stopped/suspended clusters are reported as such


### Version 7.1.8.5 - 2022-11-02

#### Added
-   `getWarnings()` method on `BulkInserter`

#### Changed
-   `BulkInserter.getErrors()` now only returns errors and not warnings -- use
    `getWarnings()` for warnings


### Version 7.1.8.4 - 2022-10-26

#### Changed
-   Improved performance of `BulkInserter` & `RecordRetriever` key generation


### Version 7.1.8.3 - 2022-10-17

#### Added
-   Retry handler for all requests
-   Logging during timed flush executions

#### Changed
-   Reduced idle connection check interval to 100ms
-   Improved reporting of `BulkInserter` errors


### Version 7.1.8.2 - 2022-10-03

#### Changed
-   Reduced logging during setting of timed flush


### Version 7.1.8.1 - 2022-10-02

#### Changed
-   Simplified dependency inclusion


### Version 7.1.8.0 - 2022-09-27

#### Added
-   Support for boolean type

#### Changed
-   `BulkInserter` will do a default of 3 local retries for any non-data failure
    before attempting to fail over to another cluster
-   Timed flush mechanism can be set or reset after `BulkInserter` construction
-   Fully relocated dependencies to avoid library conflicts

#### Fixed
-   Java bytecode version mismatch when compiling on Java9+ and running on Java8


### Version 7.1.7.7 - 2022-10-06

#### Changed
-   Added logging during timed flush executions


### Version 7.1.7.6 - 2022-10-03

#### Changed
-   Reduced logging during setting of timed flush


### Version 7.1.7.5 - 2022-09-27

#### Changed
-   BulkInserter will do a default of 3 local reries for any non-data failure
    before attempting to fail over to another cluster
-   Timed flush mechanism can be set or reset after BulkInserter construction
-   No failover will be attempted if only one cluster is found


### Version 7.1.7.4 - 2022-09-19

#### Changed
-   Targeted Java 8 runtime


### Version 7.1.7.3 - 2022-09-08

#### Changed
-   Updated Avro version to 1.11.1


### Version 7.1.7.2 - 2022-08-12

#### Added
-   Method to query a `BulkInserter` multi-head status
 
#### Changed
-   Switched ordering of flush & thread shutdown sequence
-   Disabled client intra-cluster failover if failover is disabled on the server


### Version 7.1.7.1 - 2022-07-27

#### Changed
-   Improved error reporting of environment-related issues during inserts


### Version 7.1.7.0 - 2022-07-18

#### Added
-   Capability to pass in self-signed certificates & passwords as options

#### Changed
-   Updated dependencies to more secure versions
-   Fixed unhandled exception when an Avro encoding error occurs
-   Fixed error where a type's column order would not match a table created from
    it
-   Removed client-side primary key check, to improve performance and make
    returned errors more consistently delivered


### Version 7.1.6.1 - 2022-02-22

#### Breaking Changes
-   Logging changed from using Log4j 1.x to SLF4J with a default Logback stdout
    logger
    - The breaking change was due to security issues with both Log4j 1.x and 2.x
      and SLF4J was chosen since it is the successor to Log4j and more flexible
    - See the README.md for directions on using a SLF4J logger and configuring
      an alternative backend to Logback
    - Note that it is possible to continue to use Log4j 1.x through SLF4J,
      though not recommended
-   Removed `GPUdb.Options.getLoggingLevel()` &
    `GPUdb.Options.setLoggingLevel()`; instead, set the `com.gpudb` log level
    with a user-supplied `logback.xml` resource or with the newly added static
    `GPUdbLogger.setLoggingLevel()`, which can be called at any time


### Version 7.1.6.0 - 2022-01-27

#### Added
-   Option for automatically flushing the BulkInserter at a given delay
-   Added support for retrieving errant records from `BulkInserter` ingest
-   Added support for automatically flushing the `BulkInserter` and cleaning up of
    service objects upon `BulkInserter` shutdown
-   Improved SSL cert bypass


### Version 7.1.5.0 - 2021-10-13

#### Added
-   Minor KiFS API usage improvements

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.1.4.0 - 2021-07-29

#### Added
-   Introduced a new API for facilitating uploading and downloading of files
    to and from the KIFS. The class encapsulating the API is `GPUdbFileHandler`.
    A complete example has been given in the `gpudb-api-example` project in the
    class `GPUdbFileHandlerExample`.
-   Introduced the capability to upload Parquet files.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.1.3.0 - 2021-03-05

#### Added

-   Added option in `GPUdbBase` class to pass in custom
    `SSLConnectionSocketFactory` to facilitate passing in
    a user supplied truststore file along with the password

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.1.2.3 - 2021-02-03

#### Added
-   Class `GPUdb.GPUdbVersion` that represents the Kinetica server's
    version (the one the API is connected to).
-   Method `GPUdb.getServerVersion()`.


#### Changed
-   Added support for multi-head key lookup for replicated tables.


### Version 7.1.2.2 - 2021-01-29

#### Security
-   Updated the following dependency package versions to eliminate known
    security risks and other issues:
    -  org.apache.avro     1.8.1  -> 1.10.1
    -  commons-codec:      1.10   -> 1.13
    -  httpclient:         4.5.11 -> 4.5.13
    -  maven-shade-plugin: 2.1    -> 3.2.4

#### Notes
-   Due to the dependency updates, applications using this API may
    start getting a warning log from SLF4J saying:
    ```Failed to load class org.slf4j.impl.StaticLoggerBinder```
    This is an innocuous warning.  Please see the README file for
    more details.


### Version 7.1.2.1 - 2021-01-26

#### Fixed
-   An issue with `BulkInserter` flush when retryCount > 0


### Version 7.1.2.0 - 2021-01-25

#### Performance Enhancements
-   Converted the `BulkInserter` flushing mechanism from single-threaded
    to parallel-threaded.

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.1.1.0 - 2020-10-28

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.1.0.1 - 2020-09-29

#### Added
-   Another `ping()` method that takes in a timeout as a second parameter.

#### Changed
-   `GPUdb` constructor behavior such that if the server at the user given IP
    address responds with public IPs that the client application environment
    cannot acces, the `GPUdb` object will be created with the user given IP
    addresses, completely disregarding the public addresses given by the
    server.  The side-effect of this that the API's failover mechanism
    must be disabled; this is logged as a warning.


### Version 7.1.0.0 - 2020-08-18

#### Added
-   Support for intra-cluster, also known as N+1, failover.
-   Support for logging.
-   `GPUdb.Options` options (solely handled by getters and setters):
    -   clusterReconnectCount -- The number of times the API tries to
                                 reconnect to the same cluster (when a
                                 failover event has been triggered), before
                                 actually failing over to any available backup
                                 cluster.  Does not apply when only a single
                                 cluster is available.  Default is 1.
    -   disableFailover -- Indicates whether to disable failover upon failures
                           (both high availability--or inter-cluster--failover
                           and N+1--or intra-cluster--failover).  Default false.
    -   disableAutoDiscovery -- Indicates whether to disable automatic discovery
                                of backup clusters or worker rank URLs.  If set
                                to true, then the GPUdb object will not connect
                                to the database at initialization time, and will
                                only work with the URLs given.  Default is false.
    -   haFailoverOrder -- The order of choosing backup clusters in the event of
                           high availability failover.  Default is
                           GPUdb.HAFailoverOrder.RANDOM.
    -   hostnameRegex -- A regular expression to apply to all automatically
                         discovered URLs for the Kinetica servers.  No default.
    -   initialConnectionAttemptTimeout -- The timeout used when trying to
                                           establish a connection to the database
                                           at GPUdb initialization.  The value is
                                           given in milliseconds. The default is
                                           0, which prevents any retry and stores
                                           the user given URLs as is.
    -   intraClusterFailoverRetryCount -- The number of times the API tries to
                                          recover during an intra-cluster (N+1)
                                          failover scenario.  This positive
                                          integer determines how many times all
                                          known ranks will be queried before
                                          giving up (in the first of two stages
                                          of recovery process).  The default is 3.
    -   intraClusterFailoverTimeout -- The amount of time the API tries to
                                       recover during an intra-cluster (N+1)
                                       failover scenario.  Given in milliseconds.
                                       Default is 0 (infinite). This time interval
                                       spans both stages of the N+1 failover
                                       recovery process.
    -   loggingLevel -- The logging level to use for the API.  By default,
                        logging is turned off.  If logging properties are set up
                        by the user (via log4j.properties etc.), then that will
                        be honored only if the default logging level is used.
                        Otherwise, the programmatically set level will be used.
-   Added class `GPUdb.ClusterAddressInfo` which contains information about a
    given Kinetica cluster, including rank URLs and hostnames.
-   `GPUdb` methods:
    -   `getHARingInfo()`
    -   `getHARingSize()`
    -   `getPrimaryHostName()`

#### Changed
-   `BulkInserter` default retry count to 1 (from 0).

#### Deprecated
-   `GPUdb.setHostManagerPort(int)` method.  The user must set the host manager
    at `GPUdb` initialization; changing the host manager port will not be
    permitted post-initialization.  The method is now a no-op (until removed
    in 7.2 or a later version).



## Version 7.0

### Version 7.0.20.10 - 2023-12-06

#### Changed
-   Upgraded Avro library from 1.11.1 to 1.11.3
-   Upgraded Snappy library from 1.1.1.3 to 1.1.10.4
-   Upgraded Logback library from 1.2.10 to 1.2.13


### Version 7.0.20.9 - 2022-11-30

#### Added
-   Improved reporting of permissions errors during `BulkInserter` insert


### Version 7.0.20.8 - 2022-09-08

#### Changed
-   Updated Avro version to 1.11.1


### Version 7.0.20.7 - 2022-07-28

#### Changed
-   Improved error reporting of environment-related issues during inserts

#### Fixed
-   Logger initialization issue


### Version 7.0.20.6 - 2022-07-25

#### Fixed
-   Issue with thread over-accumulation when inserting data


### Version 7.0.20.5 - 2022-06-08

#### Security
-   Updated the following dependency package version to eliminate known
    security risks and other issues:
    -  org.apache.avro     1.10.1  -> 1.11.0


### Version 7.0.20.4 - 2021-02-02

#### Added
-   Class `GPUdb.GPUdbVersion` that represents the Kinetica server's
    version (the one the API is connected to).
-   Method `GPUdb.getServerVersion()`.

#### Changed
-   Added support for multi-head key lookup for replicated tables.


### Version 7.0.20.3 - 2021-01-29

#### Security
-   Updated the following dependency package versions to eliminate known
    security risks and other issues:
    -  org.apache.avro     1.8.1  -> 1.10.1
    -  commons-codec:      1.10   -> 1.13
    -  httpclient:         4.5.11 -> 4.5.13
    -  maven-shade-plugin: 2.1    -> 3.2.4

#### Notes
-   Due to the dependency updates, applications using this API may
    start getting a warning log from SLF4J saying:
    ```Failed to load class org.slf4j.impl.StaticLoggerBinder```
    This is an innocuous warning.  Please see the README file for
    more details.


### Version 7.0.20.2 - 2021-01-26

#### Fixed
-   An issue with `BulkInserter` flush when retryCount > 0


### Version 7.0.20.1 - 2020-12-23

#### Performance Enhancements
-   Converted the `BulkInserter` flushing mechanism from single-threaded
    to parallel-threaded.


### Version 7.0.20.0 - 2020-11-25

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.0.19.3 - 2021-02-01

#### Added
-   Class `GPUdb.GPUdbVersion` that represents the Kinetica server's
    version (the one the API is connected to).
-   Method `GPUdb.getServerVersion()`.


#### Changed
-   Added support for multi-head key lookup for replicated tables.


### Version 7.0.19.2 - 2021-01-26

#### Fixed
-   An issue with `BulkInserter` flush when retryCount > 0


### Version 7.0.19.1 - 2020-12-23

#### Performance Enhancements
-   Converted the `BulkInserter` flushing mechanism from single-threaded
    to parallel-threaded.


### Version 7.0.19.0 - 2020-08-24

#### Notes
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.0.18.1 - 2020-07-29

#### Added
-   `GPUdb.Options` member `connectionInactivityValidationTimeout` which controls
    the period of inactivity after which a connection would be checked
    for inactivity or stale-ness before leasing to a client.  The value is given
    in milliseconds.  The default value is 200 ms.  Note that this is for
    fine-tuning the connection manager, and should be used with deep
    understanding of how connections are managed.  The default value would
    likely suffice for most users; we're just letting the user have the control,
    if they want it.

#### Changed
-   The default value of `GPUdb.Options` member `serverConnectionTimeout` to `10000`
    (equivalent to 10 seconds).
-   The default value of `GPUdb.Options` member `maxConnectionsPerHost` to `10`.


### Version 7.0.18.0 - 2020-07-28

#### Note
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.0.17.1 - 2020-07-14

#### Added
-   `GPUdb.Options` member `serverConnectionTimeout` which controls the
    server connection timeout (not the request timeout).  The
    value is given in milliseconds.  The default value is 3 seconds
    (3000).


### Version 7.0.17.0 - 2020-07-01

#### Note
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.0.16.0 - 2020-05-28

#### Note
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.0.15.1 - 2020-05-02

#### Fixed
-   Socket connection timeout--now check IP/hostname availability
    for 1 second (instead of applying the user given timeout--default
    infinite--which resulted in a few minutes of hanging for bad addresses).
-   Set host manager endpoint retry count to 3 (not configurable) so that
    the API does not go into an infinite loop for a bad user given host
    manager port.


### Version 7.0.15.0 - 2020-04-27

#### Note
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.0.14.0 - 2020-03-25

#### Note
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.0.13.0 - 2020-03-10

#### Note
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.0.12.1 - 2020-03-04

#### Added
-   Options for configuring the maximum allowed number of connections:
    -   `GPUdb.Options.maxTotalConnections` (across all hosts; default 40)
    -   `GPUdb.Options.maxConnectionsPerHost` (for any given host; default 40)

#### Fixed
-   Improved connection throughput over SSL.


### Version 7.0.12.0 - 2020-01-17

#### Note
-   Check CHANGELOG-FUNCTIONS.md for endpoint related changes.


### Version 7.0.9.0 - 2019-10-28

#### Added
-   Support for high-availability failover when the database is in the
    offline mode.

#### Changed
-   `GPUdb` constructor behavior--if a single URL is used and no primary URL
    is specified via the options, the given single URL will be treated as
    the primary URL.


### Version 7.0.8.2 - 2019-10-25

#### Fixed
-   Multi-head insertion high-availability failover issue when retryCount > 0


### Version 7.0.8.1 - 2019-10-21

#### Fixed
-   Multi-head I/O high-availability failover thread-safety issues


### Version 7.0.7.2 - 2019-10-03

#### Fixed
-   Multi-head I/O high-availability failover issue when a worker rank dies.


### Version 7.0.7.1 - 2019-09-11

#### Added
-   An option to `GPUdb.Options` for bypassing SSL certificate verification
    for HTTPS connections.  Obtained by and set by `Options.getBypassSslCertCheck()`
    and `Options.setBypassSslCertCheck(boolean)` methods.


### Version 7.0.7.0 - 2019-08-28

#### Added
-   Support for adding and removing custom headers to the `GPUdb` object.  See
    methods:
    -   `GPUdb.addHttpHeader(String, String)`
    -   `GPUdb.removeHttpHeader(String)`
-   Support for new column property `ulong` to multi-head I/O.  ***Compatible
    with Kinetica Server version 7.0.7.0 and later only.***

#### Fixed
-   A stack overflow bug in an edge case of high availability failover for
    multi-head ingestion.

#### Server Version Compatibilty
-   Kinetica 7.0.7.0 and later


### Version 7.0.6.1 - 2019-08-13

#### Changed
-   Added support for high availability failover when the system is limited
    (in addition to connection problems).  ***Compatible with Kinetica Server
    version 7.0.6.2 and later only.***

#### Server Version Compatibilty
-   Kinetica 7.0.6.2 and later


### Version 7.0.6.0 - 2019-08-05

#### Added
-   Support for passing `/get/records` options to `RecordRetriever`; can be set
    via the constructors and also be set by the setter method.
-   Support for overriding the high availability synchronicity mode for
    endpoints; set the mode (enum `HASynchronicityMode`) with the setter
    method `setHASyncMode()`:
    - `DEFAULT`
    - `SYNCHRONOUS`
    - `ASYNCRHONOUS`
-   Enumerations, `Type.Column.ColumnType` and `Type.Column.ColumnBaseType`,
    to indicate a column's type.  Use getters `Type.Column.getColumnType()`
    and `Type.Column.getColumnBaseType()` to obtain the appropriate enumeration.
    This is more efficient than checking for strings in the column's property
    list or checking for Java class equivalency.

#### Changed
-   Error message format when endpoint submission fails altogether (whether
    no connection can be made or if the database returns some error).


### Version 7.0.5.0 - 2019-07-21

#### Added
-   A `putDateTime` method to `GenericRecord` that parses string values
    with a variety of different date, time, and datetime formats
    and converts them to the appropriate Kinetica format for the column's type.
    Of the accepteble formats, the date component can be any of YMD, MDY, or
    DMY pattern with '-', '.', or '/' as the separator.  And, the time component
    (optional for both date and datetime, but required for time) must have hours
    and minutes, but can optionally have seconds, fraction of a second (up to six
    digits) and some form of a timezone identifier.


### Version 7.0.4.0 - 2019-06-26

#### Added
-   Minor documentation and some options for some endpoints

#### Changed
-   Parameters for `/visualize/isoschrone`


### Version 7.0.3.0 - 2019-05-07

#### Added
-   Support for high availability (HA) to multi-head ingestion
    and retrieval

#### Changed
-   Error messages to include the original error message when Kinetica
    is unavailable and other available HA ring clusters have been tried
    (and failed).


### Version 7.0.2.0 - 2019-04-05
-   Added support for selecting a primary host for the `GPUdb` class


### Version 7.0.1.1 - 2019-04-02
-   Added missing types for `Type.fromDynamicSchema()`:
    --  `datetime`
    --  `geometry` (mapped to `wkt`)
-   Added method `hasProperty(String)` to `Type.Column`; provides a convenient
    functionality to check if a given column property applies to the given
    column.


### Version 7.0.1.0 - 2019-03-11
-   Added support for comma-separated URLs for the `GPUdb` constructor that
    takes a string.


### Version 7.0.0.2 - 2019-02-26
-   Added a new column property: `INIT_WITH_NOW`


### Version 7.0.0.1 - 2019-02-08
-   Added support for high availability (HA) failover logic to the
    `GPUdb` class


### Version 7.0.0.0 - 2019-01-31
-   Added support for cluster reconfiguration to the multi-head I/O operations



## Version 6.2

### Version 6.2.4.0 - 2019-09-05

#### Added
-   An option to `GPUdb.Options` for bypassing SSL certificate verification
    for HTTPS connections.  Obtained by and set by `Options.getBypassSslCertCheck()`
    and `Options.setBypassSslCertCheck(boolean)` methods.


### Version 6.2.3.0 - 2019-08-01

#### Added
-   Support for overriding the high availability synchronicity mode for
    endpoints; set the mode (enum `HASynchronicityMode`) with the setter
    method `setHASyncMode()`:
    - `DEFAULT`
    - `SYNCHRONOUS`
    - `ASYNCRHONOUS`
-   Enumerations, `Type.Column.ColumnType` and `Type.Column.ColumnBaseType`,
    to indicate a column's type.  Use getters `Type.Column.getColumnType()`
    and `Type.Column.getColumnBaseType()` to obtain the appropriate enumeration.
    This is more efficient than checking for strings in the column's property
    list or checking for Java class equivalency.


### Version 6.2.2.0 - 2019-07-20

#### Added
-   A `putDateTime` method to `GenericRecord` that parses string values
    with a variety of different date, time, and datetime formats
    and converts them to the appropriate Kinetica format for the column's type.
    Of the accepteble formats, the date component can be any of YMD, MDY, or
    DMY pattern with '-', '.', or '/' as the separator.  And, the time component
    (optional for both date and datetime, but required for time) must have hours
    and minutes, but can optionally have seconds, fraction of a second (up to six
    digits) and some form of a timezone identifier.


### Version 6.2.1.1 - 2019-03-30
-   Added avro shading to the package
-   Added missing types for `Type.fromDynamicSchema()`:
    --  `datetime`
    --  `geometry` (mapped to `wkt`)
-   Added method `hasProperty(String)` to `Type.Column`; provides a convenient
    functionality to check if a given column property applies to the given
    column.


### Version 6.2.0 - 2018-09-26

-   New `RecordRetriever` class to support multi-head record lookup by
    shard key
-   `BulkInserter.WorkerList` class deprecated in favor of top-level
    `WorkerList` class used by both `BulkInserter` and `RecordRetriever`
-   Added support for host manager endpoints
-   Added member dataType to the response protocol classes that return
    a dynamically generated table.  Currently, that includes:
    -   `AggregateGroupByResponse`
    -   `AggregateUniqueResponse`
    -   `AggregateUnpivotResponse`
    -   `GetRecordsByColumnResponse`



## Version 6.1.0 - 2017-10-05

-   Improved request submission logic to be faster and use less memory



## Version 6.0.0 - 2017-01-24

-   Version release



## Version 5.4.0 - 2016-11-29

-   Version release



## Version 5.2.0 - 2016-10-12

-   Record objects now support complex column names (expressions, multipart
    join names, etc.)
-   Record objects now support access via a Map interface via `getDataMap()`
-   Can now pass arbitrary additional HTTP headers to GPUdb
-   Added nullable column support



## Version 5.1.0 - 2016-05-06

-   Updated documentation generation



## Version 4.2.0 - 2016-04-11

-   Refactor generation of the APIs
-   Added an example package
