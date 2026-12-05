package com.aimeeting.room.controller;

import com.aimeeting.room.common.ApiResponse;
import com.aimeeting.room.config.AiModelProperties;
import com.aimeeting.room.config.ModelEntry;
import com.aimeeting.room.config.ModelRegistryStore;
import com.aimeeting.room.service.NotificationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A claude-cli model's apiUrl is the path of the local claude binary. A wrong path is refused when the model is saved,
 * instead of surfacing mid-meeting as a member that cannot be reached.
 */
class ConfigControllerTest {
    @TempDir
    Path dir;

    private final ModelRegistryStore registry = mock(ModelRegistryStore.class);
    private final ConfigController controller =
            new ConfigController(mock(AiModelProperties.class), registry, mock(NotificationService.class));

    @Test
    void aClaudeCliModelWhoseBinaryIsMissingIsNotAdded() {
        String missing = dir.resolve("no-such-claude").toString();

        ApiResponse<ModelEntry> response = controller.addModel(claudeCli(missing));

        assertNotEquals(200, response.getCode());
        assertTrue(response.getMsg().contains(missing), response.getMsg());
        verify(registry, never()).add(any());
    }

    @Test
    void aClaudeCliModelWhoseBinaryRunsIsAdded() throws Exception {
        ModelEntry entry = claudeCli(executable().toString());
        when(registry.add(entry)).thenReturn(entry);

        ApiResponse<ModelEntry> response = controller.addModel(entry);

        assertEquals(200, response.getCode(), response.getMsg());
        verify(registry).add(entry);
    }

    @Test
    void aClaudeCliModelCannotBeEditedToPointAtAFileThatDoesNotRun() throws Exception {
        Path notExecutable = Files.writeString(dir.resolve("claude.txt"), "not a program");
        when(registry.getById("abc")).thenReturn(claudeCli(executable().toString()));

        ApiResponse<Void> response = controller.updateModel("abc", claudeCli(notExecutable.toString()));

        assertNotEquals(200, response.getCode());
        verify(registry, never()).update(anyString(), any());
    }

    /** The model page sends rows without the effort field (enable toggle, edit dialog); that must not reset it to medium. */
    @Test
    void anEditThatDoesNotSendTheEffortKeepsTheSavedOne() throws Exception {
        ModelEntry saved = claudeCli(executable().toString());
        saved.setEffort("high");
        when(registry.getById("abc")).thenReturn(saved);
        ModelEntry fromPage = claudeCli(executable().toString());
        fromPage.setEnabled(false);

        ApiResponse<Void> response = controller.updateModel("abc", fromPage);

        assertEquals(200, response.getCode(), response.getMsg());
        ArgumentCaptor<ModelEntry> stored = ArgumentCaptor.forClass(ModelEntry.class);
        verify(registry).update(eq("abc"), stored.capture());
        assertEquals("high", stored.getValue().getEffort());
        assertFalse(stored.getValue().isEnabled());
    }

    @Test
    void anEditThatSendsAnEmptyEffortClearsIt() throws Exception {
        ModelEntry saved = claudeCli(executable().toString());
        saved.setEffort("high");
        when(registry.getById("abc")).thenReturn(saved);
        ModelEntry fromApi = claudeCli(executable().toString());
        fromApi.setEffort("");

        controller.updateModel("abc", fromApi);

        ArgumentCaptor<ModelEntry> stored = ArgumentCaptor.forClass(ModelEntry.class);
        verify(registry).update(eq("abc"), stored.capture());
        assertEquals("", stored.getValue().getEffort());
    }

    private ModelEntry claudeCli(String binary) {
        ModelEntry entry = new ModelEntry();
        entry.setDisplayName("Claude Sonnet 5.5（本机订阅）");
        entry.setModelId("claude-sonnet-5-5");
        entry.setApiUrl(binary);
        entry.setApiFormat("claude-cli");
        entry.setEnabled(true);
        return entry;
    }

    private Path executable() throws Exception {
        Path binary = Files.writeString(dir.resolve("claude"), "#!/bin/sh\n");
        assertTrue(binary.toFile().setExecutable(true));
        return binary;
    }
}
