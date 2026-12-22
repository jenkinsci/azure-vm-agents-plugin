package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.azure.resourcemanager.storage.models.StorageAccount;
import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.models.BlobStorageException;
import java.util.Collections;
import org.junit.jupiter.api.Test;

class AgentStorageTest {

    @Test
    void blobEndpointSuffixIsTheEndpointAfterTheAccountName() {
        assertThat(AgentStorage.blobEndpointSuffix(account("https://agentstore.blob.core.windows.net/")),
                equalTo(".blob.core.windows.net/"));
        assertThat(AgentStorage.blobEndpointSuffix(account("https://agentstore.blob.core.chinacloudapi.cn")),
                equalTo(".blob.core.chinacloudapi.cn/"));
        assertThat(AgentStorage.blobEndpointSuffix(account("HTTPS://AgentStore.Blob.Core.Windows.Net/")),
                equalTo(".blob.core.windows.net/"));
    }

    private static StorageAccount account(String blobEndpoint) {
        StorageAccount account = mock(StorageAccount.class, RETURNS_DEEP_STUBS);
        when(account.endPoints().primary().blob()).thenReturn(blobEndpoint);
        return account;
    }


    @Test
    void removesTheContainerOfADeploymentOnceItIsEmpty() {
        BlobContainerClient container = mock(BlobContainerClient.class, RETURNS_DEEP_STUBS);
        when(container.listBlobs().iterator()).thenReturn(Collections.emptyIterator());

        AgentStorage.removeContainerIfEmpty(container);

        verify(container).deleteIfExists();
    }

    @Test
    void keepsTheContainerWhileOtherDisksAreInIt() {
        BlobContainerClient container = mock(BlobContainerClient.class, RETURNS_DEEP_STUBS);
        when(container.listBlobs().iterator().hasNext()).thenReturn(true);

        AgentStorage.removeContainerIfEmpty(container);

        verify(container, never()).deleteIfExists();
    }

    @Test
    void anotherAgentRemovingTheContainerIsNotAnError() {
        BlobContainerClient container = mock(BlobContainerClient.class, RETURNS_DEEP_STUBS);
        when(container.listBlobs().iterator()).thenReturn(Collections.emptyIterator());
        when(container.deleteIfExists()).thenThrow(mock(BlobStorageException.class));

        // doesn't throw, so removing the agent carries on
        AgentStorage.removeContainerIfEmpty(container);
    }
}
