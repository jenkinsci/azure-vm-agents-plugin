package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.azure.resourcemanager.AzureResourceManager;
import com.azure.resourcemanager.storage.models.StorageAccount;
import com.azure.storage.blob.BlobServiceClient;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.jenkins.credentials.BlobServiceClientCache;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

class AgentStorageTest {

    @Test
    void entraIdStorageDoesNotNeedTheAccountKeys() throws Exception {
        AzureResourceManager azure = mock(AzureResourceManager.class, RETURNS_DEEP_STUBS);
        StorageAccount account = account("https://agentstore.blob.core.windows.net/");
        when(azure.storageAccounts().getByResourceGroup("agents-rg", "agentstore")).thenReturn(account);
        BlobServiceClient service = mock(BlobServiceClient.class, RETURNS_DEEP_STUBS);
        when(service.getBlobContainerClient("config").exists()).thenReturn(true);

        try (MockedStatic<BlobServiceClientCache> cache = mockStatic(BlobServiceClientCache.class)) {
            cache.when(() -> BlobServiceClientCache.get("azure-credentials", "https://agentstore.blob.core.windows.net/"))
                    .thenReturn(service);

            new AgentStorage(azure, "azure-credentials").container("agents-rg", "agentstore", "config", true);
        }

        verify(account, never()).getKeys();
    }

    @Test
    void sharedKeyStorageUsesTheAccountKeys() {
        AzureResourceManager azure = mock(AzureResourceManager.class, RETURNS_DEEP_STUBS);
        StorageAccount account = account("https://agentstore.blob.core.windows.net/");
        when(account.getKeys()).thenReturn(List.of());
        when(azure.storageAccounts().getByResourceGroup("agents-rg", "agentstore")).thenReturn(account);

        AgentStorage storage = new AgentStorage(azure, "azure-credentials");

        AzureCloudException e = assertThrows(AzureCloudException.class,
                () -> storage.container("agents-rg", "agentstore", "config", false));
        assertThat(e.getMessage(), containsString("storage account key"));
        verify(account).getKeys();
    }

    private static StorageAccount account(String blobEndpoint) {
        StorageAccount account = mock(StorageAccount.class, RETURNS_DEEP_STUBS);
        when(account.endPoints().primary().blob()).thenReturn(blobEndpoint);
        return account;
    }
}
