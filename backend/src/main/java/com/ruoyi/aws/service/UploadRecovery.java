package com.ruoyi.aws.service;

import org.slf4j.*;
import org.springframework.scheduling.annotation.*;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
class UploadRecovery {
    private static final Logger LOG=LoggerFactory.getLogger(UploadRecovery.class);
    private final UploadJournal journal;
    private final AwsMultipartUploadService service;
    private final PublicationLocations locations;
    private final com.ruoyi.aws.storage.S3ObjectGateway gateway;
    private long cursor;
    UploadRecovery(UploadJournal journal,AwsMultipartUploadService service,PublicationLocations locations,com.ruoyi.aws.storage.S3ObjectGateway gateway) {
        this.locations=locations; this.gateway=gateway;
        this.journal=journal; this.service=service;
    }
    void recover() {
        recover(java.time.Instant.now());
    }
    synchronized int recover(java.time.Instant cutoff) {
        locations.recoverLegacy(gateway);
        locations.collectSuperseded(gateway);
        for (var migration:journal.expiredUploadFreezes()) {
            try { journal.repairUploadFreeze(migration); }
            catch (RuntimeException e) { LOG.warn("Upload freeze recovery deferred for migration {} ({})",migration.id(),e.getClass().getSimpleName()); }
        }
        var due=journal.due(cursor,cutoff);
        for (long id:due) {
            cursor=id;
            try { service.recoverAsync(id); }
            catch (RuntimeException e) { LOG.warn("Upload recovery deferred for session {} ({})",id,e.getClass().getSimpleName()); }
        }
        if (due.size()<32) cursor=0;
        return due.size();
    }
}
