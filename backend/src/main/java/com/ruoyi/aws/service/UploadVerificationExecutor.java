package com.ruoyi.aws.service;

import jakarta.annotation.PreDestroy;
import java.util.Set;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Bounded local dispatch; rejected/unfinished work remains in the durable upload journal. */
@Component
final class UploadVerificationExecutor implements AutoCloseable {
    private final ThreadPoolExecutor workers;
    private final Set<Long> pending=ConcurrentHashMap.newKeySet();
    @Autowired
    UploadVerificationExecutor(@Value("${aws.upload.verification-workers:2}") int concurrency,
                               @Value("${aws.upload.verification-queue-size:32}") int queueSize) {
        if(concurrency<1||concurrency>8||queueSize<1||queueSize>256)throw new IllegalArgumentException("Invalid upload verification executor limits");
        workers=new ThreadPoolExecutor(concurrency,concurrency,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(queueSize),r->{
            var thread=new Thread(r,"upload-stream-verification");thread.setDaemon(true);return thread;
        },new ThreadPoolExecutor.AbortPolicy());
    }
    boolean submit(long session,Runnable action) {
        if(!pending.add(session))return false;
        try {
            workers.execute(()->{
                try{action.run();}
                catch(RuntimeException failure){org.slf4j.LoggerFactory.getLogger(UploadVerificationExecutor.class).warn("Upload verification deferred for session {} ({})",session,failure.getClass().getSimpleName());}
                finally{pending.remove(session);}
            });
            return true;
        }catch(RejectedExecutionException full){pending.remove(session);return false;}
    }
    @Override @PreDestroy public void close(){workers.shutdownNow();}
}
