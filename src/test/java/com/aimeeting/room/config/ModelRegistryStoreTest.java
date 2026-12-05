package com.aimeeting.room.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;

/** The registry file keeps a model's own effort, and a file written before the field existed still loads. */
class ModelRegistryStoreTest {
    @TempDir
    Path dir;

    @Test
    void aSavedEffortIsReadBackAndOldEntriesHaveNone() throws Exception {
        Path file = dir.resolve("model-registry.json");
        Files.write(file, ("[{\"id\":\"old00001\",\"displayName\":\"Sonnet 审核\",\"modelId\":\"claude-sonnet-5-5\","
                + "\"apiUrl\":\"/bin/claude\",\"apiKey\":\"\",\"apiFormat\":\"claude-cli\",\"enabled\":true}]")
                .getBytes(StandardCharsets.UTF_8));
        ModelRegistryStore store = store(file);

        ModelEntry seat = new ModelEntry();
        seat.setDisplayName("Sonnet 席位");
        seat.setModelId("claude-sonnet-5-5");
        seat.setApiUrl("/bin/claude");
        seat.setApiFormat("claude-cli");
        seat.setEnabled(true);
        seat.setEffort("high");
        String seatId = store.add(seat).getId();

        ModelRegistryStore reloaded = store(file);
        assertEquals("high", reloaded.getById(seatId).getEffort());
        assertNull(reloaded.getById("old00001").getEffort());
        assertEquals("Sonnet 审核", reloaded.getById("old00001").getDisplayName());
        assertEquals(2, reloaded.getAll().size());
    }

    private ModelRegistryStore store(Path file) {
        ModelRegistryStore store = new ModelRegistryStore();
        ReflectionTestUtils.setField(store, "props", mock(AiModelProperties.class));
        ReflectionTestUtils.setField(store, "storeFile", file.toString());
        store.init();
        return store;
    }
}
