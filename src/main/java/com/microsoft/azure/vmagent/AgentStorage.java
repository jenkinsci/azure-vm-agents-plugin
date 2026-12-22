package com.microsoft.azure.vmagent;

import com.azure.core.management.exception.ManagementException;
import com.azure.core.util.BinaryData;
import com.azure.resourcemanager.AzureResourceManager;
import com.azure.resourcemanager.storage.models.SkuName;
import com.azure.resourcemanager.storage.models.StorageAccount;
import com.azure.resourcemanager.storage.models.StorageAccountKey;
import com.azure.resourcemanager.storage.models.StorageAccountSkuType;
import com.azure.storage.blob.BlobClient;
import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.BlobServiceClient;
import com.azure.storage.blob.BlobServiceClientBuilder;
import com.azure.storage.blob.BlobUrlParts;
import com.azure.storage.common.StorageSharedKeyCredential;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.util.Constants;
import com.microsoft.jenkins.credentials.BlobServiceClientCache;
import io.jenkins.plugins.azuresdk.HttpClientRetriever;
import org.apache.commons.lang3.StringUtils;

import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The storage accounts of agent templates, which hold the init scripts that the custom script extension runs.
 */
public final class AgentStorage {

    private static final Logger LOGGER = Logger.getLogger(AgentStorage.class.getName());

    private final AzureResourceManager azureClient;

    private final String credentialsId;

    AgentStorage(AzureResourceManager azureClient, String credentialsId) {
        this.azureClient = azureClient;
        this.credentialsId = credentialsId;
    }

    /**
     * Creates the storage account, unless it exists.
     */
    void createIfMissing(String name, String type, String location, String resourceGroupName,
                         String templateName, List<AzureTagPair> tags) throws AzureCloudException {
        try {
            try {
                azureClient.storageAccounts().getByResourceGroup(resourceGroupName, name);
            } catch (ManagementException e) {
                if (e.getResponse().getStatusCode() != HttpURLConnection.HTTP_NOT_FOUND) {
                    throw e;
                }
                azureClient.storageAccounts().define(name)
                        .withRegion(location)
                        .withExistingResourceGroup(resourceGroupName)
                        .withTags(tags(templateName, tags))
                        .withSku(StorageAccountSkuType.fromSkuName(SkuName.fromString(type)))
                        .create();
            }
        } catch (Exception e) {
            LOGGER.log(Level.SEVERE, e.getMessage(), e);
            throw AzureCloudException.create(String.format("Failed to create storage account with account name %s, "
                    + "location %s, resourceGroupName %s", name, location, resourceGroupName), e);
        }
    }

    private static Map<String, String> tags(String templateName, List<AzureTagPair> tags) {
        Map<String, String> result = new HashMap<>();
        if (tags != null) {
            // Template tags come after cloud tags, so a template tag overrides a cloud tag of the same name
            tags.forEach(tag -> result.put(tag.getName(), tag.getValue()));
        }
        result.put(Constants.AZURE_JENKINS_TAG_NAME, Constants.AZURE_JENKINS_TAG_VALUE);
        result.put(Constants.AZURE_TEMPLATE_TAG_NAME, templateName);
        return result;
    }

    StorageAccount get(String resourceGroupName, String name) throws AzureCloudException {
        try {
            return azureClient.storageAccounts().getByResourceGroup(resourceGroupName, name);
        } catch (Exception e) {
            throw AzureCloudException.create(e);
        }
    }

    /**
     * Uploads a script to the configuration container of the storage account.
     *
     * @return the URL of the script
     */
    String uploadScript(String resourceGroupName, String accountName, boolean useEntraId, String name,
                        String script) throws AzureCloudException {
        int length = 0;
        try {
            BlobClient blob = container(resourceGroupName, accountName, Constants.CONFIG_CONTAINER_NAME, useEntraId)
                    .getBlobClient(name);
            length = script.getBytes(StandardCharsets.UTF_8).length;
            blob.upload(BinaryData.fromString(script).toStream(), length, true);
            return blob.getBlobUrl();
        } catch (Exception e) {
            throw AzureCloudException.create(String.format("Failed to create Page Blob with script's length: %d",
                    length), e);
        }
    }

    /**
     * Removes a blob, such as the init script of a deployment.
     */
    public void removeBlob(URI blobUri, String resourceGroupName, boolean useEntraId) throws Exception {
        BlobUrlParts parts = BlobUrlParts.parse(blobUri.toURL());
        String containerName = parts.getBlobContainerName();
        LOGGER.log(Level.INFO, "Removing blob {0}, in container {1} of storage account {2}",
                new Object[]{parts.getBlobName(), containerName, parts.getAccountName()});
        BlobContainerClient container = container(resourceGroupName, parts.getAccountName(), containerName,
                useEntraId);
        container.getBlobClient(parts.getBlobName()).deleteIfExists();
    }

    /**
     * Gets a container of the storage account, creating it if it doesn't exist.
     */
    BlobContainerClient container(String resourceGroupName, String accountName, String containerName,
                                  boolean useEntraId) throws AzureCloudException {
        BlobServiceClient service = blobService(get(resourceGroupName, accountName), credentialsId, useEntraId);
        try {
            BlobContainerClient container = service.getBlobContainerClient(containerName);
            if (!container.exists()) {
                container.create();
            }
            return container;
        } catch (Exception e) {
            LOGGER.log(Level.SEVERE, "Unable to get container " + containerName, e);
            throw AzureCloudException.create(e);
        }
    }

    private static BlobServiceClient blobService(StorageAccount account, String credentialsId, boolean useEntraId)
            throws AzureCloudException {
        String endpoint = account.endPoints().primary().blob().toLowerCase(Locale.ROOT);
        if (StringUtils.isEmpty(endpoint)) {
            throw AzureCloudException.create("The storage account " + account.name() + " has no blob endpoint");
        }
        try {
            if (useEntraId) {
                return BlobServiceClientCache.get(credentialsId, endpoint);
            }
            List<StorageAccountKey> keys = account.getKeys();
            if (keys.isEmpty()) {
                throw AzureCloudException.create("Exception occurred while fetching the storage account key");
            }
            return new BlobServiceClientBuilder()
                    .credential(new StorageSharedKeyCredential(account.name(), keys.get(0).value()))
                    .endpoint(endpoint)
                    .httpClient(HttpClientRetriever.get())
                    .buildClient();
        } catch (AzureCloudException e) {
            throw e;
        } catch (Exception e) {
            LOGGER.log(Level.SEVERE, String.format("Unable to get storage account %s and blob endpoint %s",
                    account.name(), endpoint), e);
            throw AzureCloudException.create(e);
        }
    }
}
