package com.ruoyi.aws.storage;

import org.apache.http.conn.DnsResolver;

import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.concurrent.*;

/** Bounds both caller wait time and the number of potentially stuck native DNS lookups. */
final class BoundedDnsResolver implements DnsResolver, AutoCloseable {
    private final DnsResolver delegate;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16), Thread.ofPlatform().daemon(true).name("storage-dns-", 0).factory());

    BoundedDnsResolver(DnsResolver delegate) {
        this.delegate = delegate;
        workers.allowCoreThreadTimeOut(true);
    }

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        var lookup = new FutureTask<>(() -> delegate.resolve(host));
        try {
            workers.execute(lookup);
            return lookup.get(1500, TimeUnit.MILLISECONDS);
        } catch (TimeoutException | RejectedExecutionException unavailable) {
            throw timeout();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw timeout();
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof UnknownHostException unresolved) throw unresolved;
            throw new UnknownHostException("Storage DNS resolution failed");
        } finally {
            if (lookup.cancel(true)) workers.remove(lookup);
        }
    }

    private static UnknownHostException timeout() {
        // Apache requires UnknownHostException. Preserve the timeout as the cause for the API result.
        var unresolved = new UnknownHostException("Storage DNS unavailable");
        unresolved.initCause(new SocketTimeoutException("Storage DNS deadline exceeded"));
        return unresolved;
    }

    @Override
    public void close() {
        workers.shutdownNow();
    }
}
