package com.microsoft.azure.vmagent;

import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.models.BlobStorageException;
import java.util.Collections;
import org.junit.jupiter.api.Test;

class StorageBlobRemovalTest {

    @Test
    void removesTheContainerOfADeploymentOnceItIsEmpty() {
        BlobContainerClient container = mock(BlobContainerClient.class, RETURNS_DEEP_STUBS);
        when(container.listBlobs().iterator()).thenReturn(Collections.emptyIterator());

        AzureVMManagementServiceDelegate.removeContainerIfEmpty(container);

        verify(container).deleteIfExists();
    }

    @Test
    void keepsTheContainerWhileOtherDisksAreInIt() {
        BlobContainerClient container = mock(BlobContainerClient.class, RETURNS_DEEP_STUBS);
        when(container.listBlobs().iterator().hasNext()).thenReturn(true);

        AzureVMManagementServiceDelegate.removeContainerIfEmpty(container);

        verify(container, never()).deleteIfExists();
    }

    @Test
    void anotherAgentRemovingTheContainerIsNotAnError() {
        BlobContainerClient container = mock(BlobContainerClient.class, RETURNS_DEEP_STUBS);
        when(container.listBlobs().iterator()).thenReturn(Collections.emptyIterator());
        when(container.deleteIfExists()).thenThrow(mock(BlobStorageException.class));

        // doesn't throw, so removing the agent carries on
        AzureVMManagementServiceDelegate.removeContainerIfEmpty(container);
    }
}
