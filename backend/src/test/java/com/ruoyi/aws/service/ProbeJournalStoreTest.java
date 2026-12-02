package com.ruoyi.aws.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import com.ruoyi.aws.mapper.StorageProbeMapper;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ProbeJournalStoreTest {
    private final ObjectMapper json = new ObjectMapper();
    private final StorageProbeMapper mapper = mock(StorageProbeMapper.class);
    private final ProbeJournalStore store = new ProbeJournalStore(mock(AwsStorageConfigMapper.class), mapper,
            new TransactionTemplate(mock(PlatformTransactionManager.class)), json);

    @Test
    void completedBindingReceiptForAnotherProjectIsInvalidatedForFreshVerification() throws Exception {
        var row = row("BIND", true, null);
        when(mapper.replace(eq(1L), eq(1L), eq("destination"), isNull(), eq(row.getProbeProgress()),
                eq(false), isNull(), isNull(), eq("VERIFICATION_INVALIDATED"))).thenReturn(1);

        assertThatThrownBy(() -> store.progress(row, "merchant/local-demo/project/1001"))
                .isInstanceOf(StorageFailure.class)
                .hasMessageContaining("Retry the same request");
        verify(mapper).replace(eq(1L), eq(1L), eq("destination"), isNull(), eq(row.getProbeProgress()),
                eq(false), isNull(), isNull(), eq("VERIFICATION_INVALIDATED"));
    }

    @Test
    void unfinishedBindingReceiptIsNotDiscarded() throws Exception {
        var row = row("BIND", false, null);

        assertThatThrownBy(() -> store.progress(row, "new-proof"))
                .isInstanceOf(StorageFailure.class)
                .hasMessage("Storage configuration change conflicts with its current state");
        verifyNoInteractions(mapper);
    }

    @Test
    void completedBindingReceiptWithPendingCleanupIsNotDiscarded() throws Exception {
        var row = row("BIND", true, "{}");

        assertThatThrownBy(() -> store.progress(row, "new-proof"))
                .isInstanceOf(StorageFailure.class)
                .hasMessage("Storage configuration change conflicts with its current state");
        verifyNoInteractions(mapper);
    }

    private AwsStorageConfig row(String operation, boolean done, String cleanup) throws Exception {
        var row = new AwsStorageConfig();
        row.setId(1L);
        row.setConfigVersion(1L);
        row.setDestinationFingerprint("destination");
        row.setProbeCleanup(cleanup);
        row.setProbeProgress(json.writeValueAsString(new ProbeJournalStore.Progress(1L, "destination",
                "merchant/local-demo/project/100101", operation, "user:1", "123456789012", 0, done)));
        return row;
    }
}
