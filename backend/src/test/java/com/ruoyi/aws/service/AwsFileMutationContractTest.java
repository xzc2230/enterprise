package com.ruoyi.aws.service;

import java.lang.reflect.Modifier;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class AwsFileMutationContractTest {
    @Test void everyPublicRecycleAndRestoreEntryRequiresItsReplayInputs() throws Exception {
        var service = AwsFileService.class;
        var entries = Arrays.stream(service.getDeclaredMethods()).filter(m -> Modifier.isPublic(m.getModifiers()))
                .filter(m -> m.getName().startsWith("recycle") || m.getName().startsWith("restore"))
                .filter(m -> !m.getName().equals("recycleBin")).toList();
        assertThat(entries).containsExactlyInAnyOrder(service.getMethod("recycleWithKey",long.class,String.class),
                service.getMethod("restore",long.class,Long.class,Long.class,String.class));
    }
}
