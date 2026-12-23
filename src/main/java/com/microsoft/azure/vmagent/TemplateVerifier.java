package com.microsoft.azure.vmagent;

import com.azure.core.http.rest.PagedIterable;
import com.azure.resourcemanager.AzureResourceManager;
import com.azure.resourcemanager.compute.models.GalleryImageVersion;
import com.azure.resourcemanager.compute.models.VirtualMachineImage;
import com.azure.resourcemanager.compute.models.VirtualMachineOffer;
import com.azure.resourcemanager.compute.models.VirtualMachinePublisher;
import com.azure.resourcemanager.compute.models.VirtualMachineSku;
import com.azure.resourcemanager.network.models.Network;
import com.azure.resourcemanager.network.models.NetworkSecurityGroup;
import com.azure.resourcemanager.resources.models.GenericResource;
import com.azure.resourcemanager.storage.models.CheckNameAvailabilityResult;
import com.azure.resourcemanager.storage.models.Reason;
import com.azure.resourcemanager.storage.models.StorageAccount;
import com.cloudbees.jenkins.plugins.sshcredentials.SSHUserPrivateKey;
import com.cloudbees.plugins.credentials.common.StandardUsernameCredentials;
import com.cloudbees.plugins.credentials.common.StandardUsernamePasswordCredentials;
import com.jcraft.jsch.OpenSSHConfig;
import com.microsoft.azure.vmagent.launcher.AzureComputerLauncher;
import com.microsoft.azure.vmagent.launcher.AzureSSHLauncher;
import com.microsoft.azure.vmagent.util.AzureUtil;
import com.microsoft.azure.vmagent.util.Constants;
import com.microsoft.azure.vmagent.util.KeyDecoder;
import com.microsoft.jenkins.credentials.AzureResourceManagerCache;
import com.sshtools.common.publickey.InvalidPassphraseException;
import com.sshtools.common.ssh.SshException;
import hudson.util.Secret;
import org.apache.commons.lang3.StringUtils;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Checks the configuration of agent templates, against Azure where needed.
 */
public final class TemplateVerifier {

    private static final Logger LOGGER = Logger.getLogger(TemplateVerifier.class.getName());

    private final AzureResourceManager azureClient;

    private final String azureCredentialsId;

    TemplateVerifier(AzureResourceManager azureClient, String azureCredentialsId) {
        this.azureClient = azureClient;
        this.azureCredentialsId = azureCredentialsId;
    }

    /**
     * Validates certificate configuration.
     *
     * @param resourceGroupName Resource group name.
     * @param existingResourceGroup If the resource group already exists then skip validating it.
     * @param timeOut           Timeout of the verification.
     * @return Verification result.
     */
    public String verifyConfiguration(
            String resourceGroupName,
            boolean existingResourceGroup,
            String timeOut) {
        try {
            if (!AzureUtil.isValidTimeOut(timeOut)) {
                return "Invalid Timeout, Should be a positive number, minimum value "
                        + Constants.DEFAULT_DEPLOYMENT_TIMEOUT_SEC;
            }

            if (!existingResourceGroup && !AzureUtil.isValidResourceGroupName(resourceGroupName)) {
                return "Error: " + Messages.Azure_GC_Template_ResourceGroupName_Err();
            }
        } catch (Exception e) {
            LOGGER.log(Level.SEVERE, "Error validating profile", e);
            return Messages.Azure_GC_Template_Val_Profile_Err();
        }
        return Constants.OP_SUCCESS;
    }

    /**
     * Verifies a template's settings, making calls to Azure where needed.
     *
     * @param template the template
     * @param storageAccountName the storage account to check, which may be generated for a template that has none
     * @param retentionStrategy the retention strategy to check
     * @param resourceGroupName the resource group of the cloud
     * @param returnOnSingleError whether to stop at the first problem
     * @return the problems found
     */
    public List<String> verifyTemplate(AzureVMAgentTemplate template, String storageAccountName,
                                       AzureVMCloudBaseRetentionStrategy retentionStrategy, String resourceGroupName,
                                       boolean returnOnSingleError) {
        String templateName = template.getTemplateName();
        String noOfParallelJobs = String.valueOf(template.getNoOfParallelJobs());
        String credentialsId = template.getCredentialsId();
        String jvmOptions = template.getJvmOptions();
        AzureComputerLauncher launcher = template.getLauncher();
        String imageTopLevelType = template.getImageTopLevelType();
        AzureVMAgentTemplate.ImageReferenceTypeClass imageReferenceType = template.getImageReference();
        String builtInImage = template.getBuiltInImage();
        String osType = template.getOsType();

        List<String> errors = new ArrayList<>();

        // Load configuration
        try {
            String validationResult;

            // Verify basic info about the template
            //Verify number of parallel jobs

            validationResult = verifyTemplateName(templateName);
            addValidationResultIfFailed(validationResult, errors);
            if (returnOnSingleError && !errors.isEmpty()) {
                return errors;
            }

            validationResult = verifyNoOfExecutors(noOfParallelJobs);
            addValidationResultIfFailed(validationResult, errors);
            if (returnOnSingleError && !errors.isEmpty()) {
                return errors;
            }

            validationResult = verifyRetentionTime(retentionStrategy);
            addValidationResultIfFailed(validationResult, errors);
            if (returnOnSingleError && !errors.isEmpty()) {
                return errors;
            }

            //verify password
            String adminPassword;
            StandardUsernameCredentials creds = AzureUtil.getCredentials(credentialsId);
            if (creds instanceof StandardUsernamePasswordCredentials) {
                adminPassword = ((StandardUsernamePasswordCredentials) creds).getPassword().getPlainText();

                validationResult = verifyAdminPassword(adminPassword);
                addValidationResultIfFailed(validationResult, errors);
                if (returnOnSingleError && !errors.isEmpty()) {
                    return errors;
                }
            } else {
                SSHUserPrivateKey sshCredentials = (SSHUserPrivateKey) creds;
                validationResult = verifySSHKey(sshCredentials.getPrivateKeys(), sshCredentials.getPassphrase());
                addValidationResultIfFailed(validationResult, errors);
                if (returnOnSingleError && !errors.isEmpty()) {
                    return errors;
                }
            }

            //verify JVM Options
            validationResult = verifyJvmOptions(jvmOptions);
            addValidationResultIfFailed(validationResult, errors);
            if (returnOnSingleError && !errors.isEmpty()) {
                return errors;
            }

            //verify SSH Config
            if (launcher instanceof AzureSSHLauncher) {
                String sshConfig = ((AzureSSHLauncher) launcher).getSshConfig();
                validationResult = verifySshConfig(sshConfig);
                addValidationResultIfFailed(validationResult, errors);
                if (returnOnSingleError && !errors.isEmpty()) {
                    return errors;
                }
            }

            validationResult = verifyImageParameters(
                    imageTopLevelType,
                    imageReferenceType,
                    builtInImage,
                    osType
            );
            addValidationResultIfFailed(validationResult, errors);
            if (returnOnSingleError && !errors.isEmpty()) {
                return errors;
            }

            verifyTemplateAsync(
                    template.getLocation(),
                    imageTopLevelType,
                    imageReferenceType,
                    builtInImage,
                    storageAccountName,
                    template.getStorageAccountType(),
                    template.getVirtualNetworkName(),
                    template.getVirtualNetworkResourceGroupName(),
                    template.getSubnetName(),
                    resourceGroupName,
                    errors,
                    template.getUsePrivateIP(),
                    template.getNsgName()
            );

        } catch (Exception e) {
            LOGGER.log(Level.SEVERE, "Error validating template", e);
            errors.add("Error occurred while validating Azure Profile");
        }

        return errors;
    }

    private void verifyTemplateAsync(
            final String location,
            final String imageTopLevelType,
            final AzureVMAgentTemplate.ImageReferenceTypeClass imageReferenceType,
            final String builtInImage,
            final String storageAccountName,
            final String storageAccountType,
            final String virtualNetworkName,
            final String virtualNetworkResourceGroupName,
            final String subnetName,
            final String resourceGroupName,
            List<String> errors,
            final boolean usePrivateIP,
            final String nsgName) {

        List<Callable<String>> verificationTaskList = new ArrayList<>();

        // Callable for virtual network.
        Callable<String> callVerifyVirtualNetwork = () -> verifyVirtualNetwork(
                virtualNetworkName,
                virtualNetworkResourceGroupName,
                subnetName,
                usePrivateIP,
                resourceGroupName);
        verificationTaskList.add(callVerifyVirtualNetwork);

        // Callable for VM image.
        Callable<String> callVerifyVirtualMachineImage = () -> verifyVirtualMachineImage(
                location,
                storageAccountName,
                imageTopLevelType,
                imageReferenceType,
                builtInImage
        );
        verificationTaskList.add(callVerifyVirtualMachineImage);

        // Callable for storage account virtual network.
        Callable<String> callVerifyStorageAccountName = () -> verifyStorageAccountName(
                resourceGroupName, storageAccountName, storageAccountType);
        verificationTaskList.add(callVerifyStorageAccountName);

        // Callable for NSG.
        Callable<String> callVerifyNSG = () -> verifyNSG(resourceGroupName, nsgName);
        verificationTaskList.add(callVerifyNSG);

        try {
            for (Future<String> validationResult : AzureVMCloud.getThreadPool().invokeAll(verificationTaskList)) {
                try {
                    // Get will block until time expires or until task completes
                    final int timeoutInSeconds = 60;
                    String result = validationResult.get(timeoutInSeconds, TimeUnit.SECONDS);
                    addValidationResultIfFailed(result, errors);
                } catch (ExecutionException executionException) {
                    errors.add("Exception occurred while validating temaplate " + executionException);
                } catch (TimeoutException timeoutException) {
                    errors.add("Exception occurred while validating template " + timeoutException);
                } catch (Exception others) {
                    errors.add(others.getMessage() + others);
                }
            }
        } catch (InterruptedException interruptedException) {
            errors.add("Exception occurred while validating template " + interruptedException);
        }
    }

    private static void addValidationResultIfFailed(String validationResult, List<String> errors) {
        if (!validationResult.equalsIgnoreCase(Constants.OP_SUCCESS)) {
            errors.add(validationResult);
        }
    }

    public String verifyTemplateName(String templateName) {
        // See reserved names:
        // https://learn.microsoft.com/azure/azure-resource-manager/troubleshooting/error-reserved-resource-name
        if (StringUtils.lowerCase(templateName).contains("login")
                || StringUtils.lowerCase(templateName).contains("microsoft")
                || StringUtils.lowerCase(templateName).contains("windows")
                || StringUtils.lowerCase(templateName).contains("xbox")) {
            return Messages.Azure_GC_Template_Name_Reserved();
        }
        return Constants.OP_SUCCESS;
    }

    public static String verifyNoOfExecutors(String noOfExecutors) {
        try {
            if (StringUtils.isBlank(noOfExecutors)) {
                return Messages.Azure_GC_Template_Executors_Null_Or_Empty();
            } else {
                AzureUtil.isPositiveInteger(noOfExecutors);
                return Constants.OP_SUCCESS;
            }
        } catch (IllegalArgumentException e) {
            return Messages.Azure_GC_Template_Executors_Not_Positive();
        }
    }

    public static String verifyRetentionTime(AzureVMCloudBaseRetentionStrategy retentionStrategy) {
        return retentionStrategy == null ? Messages.Azure_GC_Template_RT_Null_Or_Empty() : Constants.OP_SUCCESS;
    }

    public String verifyVirtualNetwork(
            String virtualNetworkName,
            String virtualNetworkResourceGroupName,
            String subnetName,
            boolean usePrivateIP,
            String resourceGroupName) {
        if (StringUtils.isNotBlank(virtualNetworkName)) {
            String finalResourceGroupName = resourceGroupName;
            if (StringUtils.isNotBlank(virtualNetworkResourceGroupName)) {
                finalResourceGroupName = virtualNetworkResourceGroupName;
            }
            Network virtualNetwork = getVirtualNetwork(virtualNetworkName, finalResourceGroupName);
            if (virtualNetwork == null) {
                return Messages.Azure_GC_Template_VirtualNetwork_NotFound(virtualNetworkName, finalResourceGroupName);
            }

            if (StringUtils.isBlank(subnetName)) {
                return Messages.Azure_GC_Template_subnet_Empty();
            } else {
                if (virtualNetwork.subnets().get(subnetName) == null) {
                    return Messages.Azure_GC_Template_subnet_NotFound(subnetName);
                }
            }
        } else if (StringUtils.isNotBlank(subnetName) || usePrivateIP) {
            return Messages.Azure_GC_Template_VirtualNetwork_Null_Or_Empty();
        }
        return Constants.OP_SUCCESS;
    }

    public String verifyVirtualMachineImage(
            String locationLabel,
            String storageAccountName,
            String imageTopLevelType,
            AzureVMAgentTemplate.ImageReferenceTypeClass imageReference,
            String builtInImage
    ) {
        if (imageTopLevelType == null || imageTopLevelType.equals(Constants.IMAGE_TOP_LEVEL_BASIC)) {
            if (StringUtils.isNotBlank(builtInImage)) {
                // As imageTopLevelType have to be null before save the template,
                // so the verifyImageParameters always return success.
                return Constants.OP_SUCCESS;
            } else {
                return Messages.Azure_GC_Template_BuiltIn_Not_Valid();
            }
        } else if ((imageReference.getType() == ImageReferenceType.UNKNOWN
                && StringUtils.isNotBlank(imageReference.getUri()))
                || imageReference.getType() == ImageReferenceType.CUSTOM) {
            try {
                // Custom image verification.  We must verify that the VM image
                // storage account is the same as the target storage account.
                // The URI for the storage account should be https://<storageaccountname>.
                // Parse that out and verify against the image storageAccountName

                // Check that the image string is a URI by attempting to create
                // a URI
                final URI u;
                try {
                    u = URI.create(imageReference.getUri());
                } catch (Exception e) {
                    return Messages.Azure_GC_Template_ImageURI_Not_Valid();
                }
                String host = u.getHost();
                // storage account name is the first element of the host
                int firstDot = host.indexOf('.');
                if (firstDot == -1) {
                    // This in an unexpected URI
                    return Messages.Azure_GC_Template_ImageURI_Not_Valid();
                }
                String uriStorageAccount = host.substring(0, firstDot);
                if (!uriStorageAccount.equals(storageAccountName)) {
                    return Messages.Azure_GC_Template_ImageURI_Wrong_Storage_Account();
                }
                return Constants.OP_SUCCESS;
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Invalid virtual machine image", e);
                return Messages.Azure_GC_Template_ImageURI_Not_Valid();
            }
        } else if (imageReference.getType() == ImageReferenceType.CUSTOM_IMAGE) {
            // checkExistenceById would be better here but it returns HTTP 405
            try {
                GenericResource r = azureClient.genericResources().getById(imageReference.getId());
                if (r == null) {
                    return Messages.Azure_GC_Template_ImageID_Not_Valid();
                }
                return Constants.OP_SUCCESS;
            } catch (Exception e) {
                return Messages.Azure_GC_Template_ImageID_Not_Valid();
            }
        } else if (imageReference.getType() == ImageReferenceType.GALLERY) {
            try {
                AzureResourceManager client = AzureResourceManagerCache.get(azureCredentialsId,
                        imageReference.getGallerySubscriptionId());
                if (client == null) {
                    return null;
                }
                if (Constants.VERSION_LATEST.equals(imageReference.getGalleryImageVersion())) {
                    PagedIterable<GalleryImageVersion> galleryImageVersions = client.galleryImageVersions()
                            .listByGalleryImage(imageReference.getGalleryResourceGroup(),
                                    imageReference.getGalleryName(), imageReference.getGalleryImageDefinition());
                    if (!galleryImageVersions.iterator().hasNext()) {
                        return Messages.Azure_GC_Template_Gallery_Image_Not_Found();
                    }
                } else {
                    GalleryImageVersion galleryImage = client.galleryImageVersions()
                            .getByGalleryImage(
                                    imageReference.getGalleryResourceGroup(),
                                    imageReference.getGalleryName(),
                                    imageReference.getGalleryImageDefinition(),
                                    imageReference.getGalleryImageVersion()
                            );
                    if (galleryImage == null) {
                        return Messages.Azure_GC_Template_Gallery_Image_Not_Found();
                    }
                }
            } catch (RuntimeException ex) {
                return ex.getMessage();
            } catch (Exception e) {
                return Messages.Azure_GC_Template_Gallery_Image_Not_Found();
            }
            return Constants.OP_SUCCESS;
        } else {
            try {
                final String locationName = AzureUtil.getLocationNameByLabel(locationLabel);
                PagedIterable<VirtualMachinePublisher> publishers =
                        azureClient.virtualMachineImages().publishers().listByRegion(locationName);
                for (VirtualMachinePublisher publisher : publishers) {
                    if (!publisher.name().equalsIgnoreCase(imageReference.getPublisher())) {
                        continue;
                    }
                    for (VirtualMachineOffer offer : publisher.offers().list()) {
                        if (!offer.name().equalsIgnoreCase(imageReference.getOffer())) {
                            continue;
                        }
                        for (VirtualMachineSku sku : offer.skus().list()) {
                            if (!sku.name().equalsIgnoreCase(imageReference.getSku())) {
                                continue;
                            }
                            PagedIterable<VirtualMachineImage> images = sku.images().list();
                            if ((imageReference.getVersion().equalsIgnoreCase("latest")
                                    || StringUtils.isEmpty(imageReference.getVersion()))
                                    && images.stream().iterator().hasNext()) {
                                //the empty check is here to maintain backward compatibility
                                return Constants.OP_SUCCESS;
                            }
                            for (VirtualMachineImage vmImage : images) {
                                if (vmImage.version().equalsIgnoreCase(imageReference.getVersion())) {
                                    return Constants.OP_SUCCESS;
                                }
                            }
                            return Messages.Azure_GC_Template_ImageReference_Not_Valid("Invalid image version");
                        }
                        return Messages.Azure_GC_Template_ImageReference_Not_Valid("Invalid SKU");
                    }
                    return Messages.Azure_GC_Template_ImageReference_Not_Valid("Invalid publisher");
                }
                return Messages.Azure_GC_Template_ImageReference_Not_Valid("Invalid region");
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Invalid virtual machine image", e);
                return Messages.Azure_GC_Template_ImageReference_Not_Valid(e.getMessage());
            }
        }
    }

    public String verifyStorageAccountName(
            String resourceGroupName,
            String storageAccountName,
            String storageAccountType) {
        boolean isAvailable;
        try {
            if (StringUtils.isBlank(storageAccountType)) {
                return Messages.Azure_GC_Template_SA_Type_Null_Or_Empty();
            }

            CheckNameAvailabilityResult checkResult =
                    azureClient.storageAccounts().checkNameAvailability(storageAccountName);
            isAvailable = checkResult.isAvailable();
            if (!isAvailable && Reason.ACCOUNT_NAME_INVALID.equals(checkResult.reason())) {
                return Messages.Azure_GC_Template_SA_Not_Valid();
            } else if (!isAvailable) {
                /*if it's not available we need to check if it's already in our resource group*/
                StorageAccount checkAccount =
                        azureClient.storageAccounts().getByResourceGroup(resourceGroupName, storageAccountName);
                if (null == checkAccount) {
                    return Messages.Azure_GC_Template_SA_Already_Exists();
                } else {
                    /*if the storage account is already in out resource group, check whether they are the same type*/
                    if (checkAccount.skuType().name().toString().equalsIgnoreCase(storageAccountType)) {
                        return Constants.OP_SUCCESS;
                    } else {
                        return Messages.Azure_GC_Template_SA_Type_Not_Match(
                                storageAccountType, checkAccount.skuType().name().toString());
                    }
                }
            } else {
                return Constants.OP_SUCCESS;
            }
        } catch (Exception e) {
            LOGGER.log(Level.SEVERE, "Verification failed for storage account name", e);
            return Messages.Azure_GC_Template_SA_Already_Exists();
        }
    }

    static String verifyAdminPassword(String adminPassword) {
        if (StringUtils.isBlank(adminPassword)) {
            return Messages.Azure_GC_Template_PWD_Null_Or_Empty();
        }

        if (AzureUtil.isValidPassword(adminPassword)) {
            return Constants.OP_SUCCESS;
        } else {
            return Messages.Azure_GC_Template_PWD_Not_Valid();
        }
    }

    static String verifySSHKey(List<String> sshKeys, Secret passphrase) {
        if (sshKeys == null || sshKeys.isEmpty()) {
            return Messages.AzureVMManagementServiceDelegate_SSH_Missing_Key();
        }

        if (sshKeys.size() > 1) {
            return Messages.AzureVMManagementServiceDelegate_SSH_Multiple_Keys_Found();
        }

        String sshKey = sshKeys.get(0);
        try {
            KeyDecoder.getPublicKey(sshKey, Secret.toString(passphrase));
        } catch (IOException | InvalidPassphraseException | SshException e) {
            LOGGER.log(Level.INFO, "Failed to validate SSH key", e);
            return Messages.AzureVMManagementServiceDelegate_SSH_Invalid_Key_Format();
        }

        return Constants.OP_SUCCESS;
    }

    static String verifyJvmOptions(String jvmOptions) {
        if (StringUtils.isBlank(jvmOptions) || AzureUtil.isValidJvmOption(jvmOptions)) {
            return Constants.OP_SUCCESS;
        } else {
            return Messages.Azure_GC_JVM_Option_Err();
        }
    }

    static String verifySshConfig(String sshConfig) {
        if (StringUtils.isBlank(sshConfig)) {
            return Constants.OP_SUCCESS;
        } else {
            try {
                OpenSSHConfig.parse(sshConfig);
            } catch (IOException e) {
                return Messages.Ssh_Config_Invalid() + e.getMessage();
            }
        }
        return Constants.OP_SUCCESS;
    }

    /**
     * Verify the validity of the image parameters (does not verify actual
     * values).
     */
    private static String verifyImageParameters(
            String imageTopLevelType,
            AzureVMAgentTemplate.ImageReferenceTypeClass imageReference,
            String builtInImage,
            String osType
    ) {
        if (imageTopLevelType == null || imageTopLevelType.equals(Constants.IMAGE_TOP_LEVEL_BASIC)) {
            // As imageTopLevelType have to be null before save the template,
            // so the verifyImageParameters always return success.
            if (StringUtils.isNotBlank(builtInImage)) {
                return Constants.OP_SUCCESS;
            } else {
                return Messages.Azure_GC_Template_BuiltIn_Not_Valid();
            }
        } else {
            if ((imageReference.getType() == ImageReferenceType.UNKNOWN
                    && (StringUtils.isNotBlank(imageReference.getUri()) && StringUtils.isNotBlank(osType)))
                    || imageReference.getType() == ImageReferenceType.CUSTOM) {
                // Check that the image string is a URI by attempting to create a URI
                try {
                    URI.create(imageReference.getUri());
                } catch (Exception e) {
                    return Messages.Azure_GC_Template_ImageURI_Not_Valid();
                }
                return Constants.OP_SUCCESS;
            } else if (imageReference.getType() == ImageReferenceType.CUSTOM_IMAGE
                    && StringUtils.isNotBlank(imageReference.getId())) {
                return Constants.OP_SUCCESS;
            } else if (imageReference.getType() == ImageReferenceType.REFERENCE
                    && StringUtils.isNotBlank(imageReference.getPublisher())
                    && StringUtils.isNotBlank(imageReference.getOffer())
                    && StringUtils.isNotBlank(imageReference.getSku())
                    && StringUtils.isNotBlank(imageReference.getVersion())) {
                return Constants.OP_SUCCESS;
            } else if (imageReference.getType() == ImageReferenceType.GALLERY
                    && StringUtils.isNotBlank(imageReference.getGalleryName())
                    && StringUtils.isNotBlank(imageReference.getGalleryImageDefinition())
                    && StringUtils.isNotBlank(imageReference.getGalleryImageVersion())
                    && StringUtils.isNotBlank(imageReference.getGalleryResourceGroup())) {
                return Constants.OP_SUCCESS;
            } else {
                return Messages.Azure_GC_Template_ImageReference_Not_Valid(
                        "Image parameters should not be blank.");
            }
        }
    }

    public String verifyNSG(
            String resourceGroupName,
            String nsgName) {
        if (StringUtils.isNotBlank(nsgName)) {
            try {
                NetworkSecurityGroup nsg = azureClient.networkSecurityGroups()
                        .getByResourceGroup(resourceGroupName, nsgName);
                if (nsg == null) {
                    return Messages.Azure_GC_Template_NSG_NotFound(nsgName);
                }
            } catch (Exception e) {
                return Messages.Azure_GC_Template_NSG_NotFound(nsgName);
            }
        }
        return Constants.OP_SUCCESS;
    }

    /**
     * Returns virtual network site properties.
     *
     */
    public Network getVirtualNetwork(String virtualNetworkName, String resourceGroupName) {
        try {
            return azureClient.networks().getByResourceGroup(resourceGroupName, virtualNetworkName);
        } catch (Exception e) {
            LOGGER.log(Level.SEVERE, "Got exception while getting virtual network info: ", e);
        }
        return null;
    }
}
