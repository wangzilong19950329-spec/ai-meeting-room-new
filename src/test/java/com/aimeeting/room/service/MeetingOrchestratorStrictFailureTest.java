package com.aimeeting.room.service;

import com.aimeeting.room.config.ModelEntry;
import com.aimeeting.room.config.ModelRegistryStore;
import com.aimeeting.room.dto.ChatResult;
import com.aimeeting.room.service.ai.AiModelRouter;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A failed strict call keeps why it failed, so the meeting can retry what is passing and pause on the rest. */
class MeetingOrchestratorStrictFailureTest {

    @ParameterizedTest
    @CsvSource({
            "timeout_idle, true",
            "connection_failed, true",
            "http_503, true",
            "http_429, true",
            "timeout_ceiling, false",
            "http_402, false",
            "http_401, false",
            "blank_content, false"
    })
    void aFailedCallSaysWhetherItIsWorthAsking(String status, boolean transientFailure) {
        AiModelRouter router = mock(AiModelRouter.class);
        when(router.chatExStrict(anyString(), anyString(), anyString(), any()))
                .thenReturn(new ChatResult(null, null, null, "model_only", null, null, status, "说明"));
        MeetingOrchestratorService orchestrator = new MeetingOrchestratorService();
        ModelRegistryStore registry = mock(ModelRegistryStore.class);
        ModelEntry entry = new ModelEntry();
        entry.setEnabled(true);
        entry.setModelId("deepseek-v4-pro");
        when(registry.getByModelId("deepseek-v4-pro")).thenReturn(entry);
        ReflectionTestUtils.setField(orchestrator, "modelRegistryStore", registry);
        ReflectionTestUtils.setField(orchestrator, "aiModelRouter", router);

        ModelCallFailed failed = assertThrows(ModelCallFailed.class,
                () -> orchestrator.callModelStrict("deepseek-v4-pro", "system", "user", null));

        assertEquals(status, failed.getKind());
        assertEquals(transientFailure, failed.isTransient());
        assertEquals("meeting_selected_model_unavailable", failed.getMessage());
    }
}
