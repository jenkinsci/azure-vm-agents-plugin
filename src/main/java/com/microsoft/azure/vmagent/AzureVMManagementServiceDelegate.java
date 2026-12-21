/*
 Copyright 2016 Microsoft, Inc.

 Licensed under the Apache License, Version 2.0 (the "License");
 you may not use this file except in compliance with the License.
 You may obtain a copy of the License at

 http://www.apache.org/licenses/LICENSE-2.0

 Unless required by applicable law or agreed to in writing, software
 distributed under the License is distributed on an "AS IS" BASIS,
 WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 See the License for the specific language governing permissions and
 limitations under the License.
 */
package com.microsoft.azure.vmagent;

import com.azure.core.http.rest.PagedIterable;
import com.azure.core.management.exception.ManagementException;
import com.azure.core.util.BinaryData;
import com.azure.core.util.ExpandableStringEnum;
import com.azure.resourcemanager.AzureResourceManager;
import com.azure.resourcemanager.compute.models.DiskCreateOptionTypes;
import com.azure.resourcemanager.compute.models.DiskDeleteOptionTypes;
import com.azure.resourcemanager.compute.models.GalleryImageVersion;
import com.azure.resourcemanager.compute.models.OperatingSystemTypes;
import com.azure.resourcemanager.compute.models.PowerState;
import com.azure.resourcemanager.compute.models.PurchasePlan;
import com.azure.resourcemanager.compute.models.VirtualMachine;
import com.azure.resourcemanager.compute.models.VirtualMachineCustomImage;
import com.azure.resourcemanager.compute.models.VirtualMachineImage;
import com.azure.resourcemanager.compute.models.VirtualMachineOffer;
import com.azure.resourcemanager.compute.models.VirtualMachinePublisher;
import com.azure.resourcemanager.compute.models.VirtualMachineSize;
import com.azure.resourcemanager.compute.models.VirtualMachineSku;
import com.azure.resourcemanager.network.models.Network;
import com.azure.resourcemanager.network.models.NetworkSecurityGroup;
import com.azure.resourcemanager.network.models.PublicIpAddress;
import com.azure.resourcemanager.resources.models.DeploymentMode;
import com.azure.resourcemanager.resources.models.GenericResource;
import com.azure.resourcemanager.storage.models.CheckNameAvailabilityResult;
import com.azure.resourcemanager.storage.models.Reason;
import com.azure.resourcemanager.storage.models.SkuName;
import com.azure.resourcemanager.storage.models.StorageAccount;
import com.azure.resourcemanager.storage.models.StorageAccountKey;
import com.microsoft.azure.vmagent.availability.AvailabilityZone;
import com.microsoft.jenkins.credentials.BlobServiceClientCache;
import com.azure.resourcemanager.storage.models.StorageAccountSkuType;
import com.azure.storage.blob.BlobClient;
import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.BlobServiceClient;
import com.azure.storage.blob.BlobServiceClientBuilder;
import com.azure.storage.blob.BlobUrlParts;
import com.azure.storage.blob.models.BlobItem;
import com.azure.storage.common.StorageSharedKeyCredential;
import com.cloudbees.jenkins.plugins.sshcredentials.SSHUserPrivateKey;
import com.cloudbees.plugins.credentials.common.StandardUsernameCredentials;
import com.cloudbees.plugins.credentials.common.StandardUsernamePasswordCredentials;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.jcraft.jsch.OpenSSHConfig;
import com.microsoft.azure.vmagent.availability.AvailabilitySet;
import com.microsoft.azure.vmagent.availability.AzureAvailabilityType;
import com.microsoft.azure.vmagent.availability.VirtualMachineScaleSet;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.launcher.AzureComputerLauncher;
import com.microsoft.azure.vmagent.launcher.AzureSSHLauncher;
import com.microsoft.azure.vmagent.util.*;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import com.microsoft.jenkins.credentials.AzureResourceManagerCache;
import com.sshtools.common.publickey.InvalidPassphraseException;
import com.sshtools.common.ssh.SshException;
import hudson.Util;
import hudson.model.Descriptor.FormException;
import hudson.util.Secret;
import io.jenkins.plugins.azuresdk.HttpClientRetriever;
import jenkins.model.Jenkins;
import jenkins.slaves.JnlpAgentReceiver;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.jenkinsci.plugins.cloudstats.ProvisioningActivity;
import org.kohsuke.accmod.Restricted;
import org.kohsuke.accmod.restrictions.NoExternalUse;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static hudson.Util.fixEmpty;

/**
 * Business delegate class which handles calls to Azure management service SDK.
 *
 * @author Suresh Nallamilli (snallami@gmail.com)
 */
public final class AzureVMManagementServiceDelegate {

    private static final Logger LOGGER = Logger.getLogger(AzureVMManagementServiceDelegate.class.getName());

    private static final String EMBEDDED_TEMPLATE_FILENAME = "/referenceImageTemplate.json";

    private static final String EMBEDDED_TEMPLATE_WITH_SCRIPT_FILENAME = "/referenceImageTemplateWithScript.json";

    private static final String EMBEDDED_TEMPLATE_IMAGE_FILENAME = "/customImageTemplate.json";

    private static final String EMBEDDED_TEMPLATE_IMAGE_WITH_SCRIPT_FILENAME = "/customImageTemplateWithScript.json";

    private static final String EMBEDDED_TEMPLATE_WITH_MANAGED_FILENAME = "/referenceImageTemplateWithManagedDisk.json";

    private static final String EMBEDDED_TEMPLATE_WITH_SCRIPT_MANAGED_FILENAME =
            "/referenceImageTemplateWithScriptAndManagedDisk.json";

    private static final String EMBEDDED_TEMPLATE_IMAGE_WITH_MANAGED_FILENAME =
            "/customImageTemplateWithManagedDisk.json";

    private static final String EMBEDDED_TEMPLATE_IMAGE_WITH_SCRIPT_MANAGED_FILENAME =
            "/customImageTemplateWithScriptAndManagedDisk.json";

    private static final String EMBEDDED_TEMPLATE_IMAGE_ID_WITH_MANAGED_FILENAME =
            "/referenceImageIDTemplateWithManagedDisk.json";

    private static final String EMBEDDED_TEMPLATE_IMAGE_ID_WITH_SCRIPT_MANAGED_FILENAME =
            "/referenceImageIDTemplateWithScriptAndManagedDisk.json";

    private static final String VIRTUAL_NETWORK_TEMPLATE_FRAGMENT_FILENAME = "/virtualNetworkFragment.json";

    private static final String PUBLIC_IP_FRAGMENT_FILENAME = "/publicIPFragment.json";

    private static final Map<String, List<String>> AVAILABLE_ROLE_SIZES = getAvailableRoleSizes();

    private static final Set<String> AVAILABLE_LOCATIONS_STD = getAvailableLocationsStandard();

    private static final Set<String> AVAILABLE_LOCATIONS_CHINA = getAvailableLocationsChina();

    private static final List<String> DEFAULT_VM_SIZES = Arrays.asList(
            "Standard_A0", "Standard_A1", "Standard_A2", "Standard_A3",
            "Standard_A4", "Standard_A5", "Standard_A6", "Standard_A7",
            "Basic_A0", "Basic_A1", "Basic_A2", "Basic_A3", "Basic_A4",
            "Standard_DS1_v2", "Standard_DS2_v2", "Standard_DS3_v2", "Standard_DS4_v2", "Standard_DS5_v2",
            "Standard_DS11_v2", "Standard_DS12_v2", "Standard_DS13_v2", "Standard_DS14_v2", "Standard_DS15_v2",
            "Standard_DS1", "Standard_DS2", "Standard_DS3", "Standard_DS4",
            "Standard_DS11", "Standard_DS12", "Standard_DS13", "Standard_DS14",
            "Standard_F1s", "Standard_F2s", "Standard_F4s", "Standard_F8s", "Standard_F16s",
            "Standard_D1", "Standard_D2", "Standard_D3", "Standard_D4",
            "Standard_D11", "Standard_D12", "Standard_D13", "Standard_D14",
            "Standard_A1_v2", "Standard_A2m_v2", "Standard_A2_v2", "Standard_A4m_v2",
            "Standard_A4_v2", "Standard_A8m_v2", "Standard_A8_v2", "Standard_D1_v2",
            "Standard_D2_v2", "Standard_D3_v2", "Standard_D4_v2", "Standard_D5_v2",
            "Standard_D11_v2", "Standard_D12_v2", "Standard_D13_v2", "Standard_D14_v2",
            "Standard_D15_v2", "Standard_F1", "Standard_F2", "Standard_F4", "Standard_F8", "Standard_F16");

    public static final Map<String, Map<String, String>> DEFAULT_IMAGE_PROPERTIES = getDefaultImageProperties();

    public static final Map<String, Map<String, String>> PRE_INSTALLED_TOOLS_SCRIPT = getPreInstalledToolsScript();

    private static final String INSTALL_JNLP_WINDOWS_FILENAME = "windowsInstallJnlpScript.ps1";

    private static final String INSTALL_GIT_WINDOWS_FILENAME = "windowsInstallGitScript.ps1";

    private static final String INSTALL_JAVA_WINDOWS_FILENAME = "windowsInstallJavaScript.ps1";

    private static final String INSTALL_MAVEN_WINDOWS_FILENAME = "windowsInstallMavenScript.ps1";

    private static final String INSTALL_QEMU_WINDOWS_FILENAME = "windowsInstallQemuScript.ps1";

    private static final String INSTALL_GIT_UBUNTU_FILENAME = "ubuntuInstallGitScript.sh";

    private static final String INSTALL_JAVA_UBUNTU_FILENAME = "ubuntuInstallJavaScript.sh";

    private static final String INSTALL_MAVEN_UBUNTU_FILENAME = "ubuntuInstallMavenScript.sh";

    private static final String INSTALL_DOCKER_UBUNTU_FILENAME = "ubuntuInstallDockerScript.sh";

    private static final String INSTALL_QEMU_UBUNTU_FILENAME = "ubuntuInstallQemuScript.sh";

    private static final String PRE_INSTALL_SSH_FILENAME = "sshInit.ps1";

    private final AzureResourceManager azureClient;

    private final String azureCredentialsId;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final Cache<String, Set<String>> vmSizesByLocation = Caffeine.newBuilder()
            .expireAfterAccess(24, TimeUnit.HOURS)
            .build();

    public static AzureVMManagementServiceDelegate getInstance(AzureVMCloud cloud) {
        return cloud.getServiceDelegate();
    }

    public static AzureVMManagementServiceDelegate getInstance(AzureResourceManager azureClient, String azureCredentialsId) {
        if (azureClient == null) {
            throw new NullPointerException("the azure client is null!");
        }
        return new AzureVMManagementServiceDelegate(azureClient, azureCredentialsId);
    }

    /**
     * Creates a new deployment of VMs based on the provided template.
     *
     * @param template       Template to deploy
     * @param numberOfAgents Number of agents to create
     * @return The base name for the VMs that were created
     */
    public AzureVMDeploymentInfo createDeployment(AzureVMAgentTemplate template, int numberOfAgents)
            throws AzureCloudException, IOException {
        return createDeployment(
                template,
                numberOfAgents,
                AzureVMAgentCleanUpTask.DeploymentRegistrar.getInstance()
        );
    }

    public AzureVMDeploymentInfo createDeployment(
            AzureVMAgentTemplate template,
            int numberOfAgents,
            AzureVMAgentCleanUpTask.DeploymentRegistrar deploymentRegistrar) throws AzureCloudException, IOException {

        String scriptUri = null;
        try {
            LOGGER.log(Level.INFO, "Initializing deployment for {0} agentTemplate(s) {1}",
                    new Object[]{numberOfAgents, template.getTemplateName()});

            Map<String, Object> properties = AzureVMAgentTemplate.getTemplateProperties(template);

            final Date timestamp = new Date(System.currentTimeMillis());
            final String deploymentName = AzureUtil.getDeploymentName(template.getTemplateName(), timestamp);
            final String vmBaseName = AzureUtil.getVMBaseName(
                    template.getTemplateName(), deploymentName, (String) properties.get("osType"), numberOfAgents, template.getUseUppercaseComputerName());
            final String locationName = AzureUtil.getLocationNameByLabel(template.getLocation());
            final String storageAccountName = template.getStorageAccountName();
            final String storageAccountType = template.getStorageAccountType();

            if (
                    Constants.RESOURCE_GROUP_REFERENCE_TYPE_NEW.equals(template.getResourceGroupReferenceType()) &&
                            !template.getResourceGroupName().matches(Constants.DEFAULT_RESOURCE_GROUP_PATTERN)) {
                LOGGER.log(Level.SEVERE, "ResourceGroup Name {0} is invalid. It should be 1-64 alphanumeric characters",
                        new Object[]{template.getResourceGroupName()});
                throw new RuntimeException("ResourceGroup Name is invalid");
            }
            LOGGER.log(Level.INFO, "Creating a new deployment {0} with VM base name {1} for {2} VM(s)",
                    new Object[]{deploymentName, vmBaseName, numberOfAgents});
            final String resourceGroupName = template.getResourceGroupName();
            final String resourceGroupReferenceType = template.getResourceGroupReferenceType();

            List<AzureTagPair> cloudTags = template.retrieveAzureCloudReference().getCloudTags();
            List<AzureTagPair> templateTags = template.getTags();
            final List<AzureTagPair> tags = concat(cloudTags, templateTags);

            String cloudName = template.retrieveAzureCloudReference().getCloudName();
            if (Constants.RESOURCE_GROUP_REFERENCE_TYPE_NEW.equals(resourceGroupReferenceType)) {
                createAzureResourceGroup(azureClient, locationName, resourceGroupName, cloudName, tags);
            }

            //For blob endpoint url in arm template, it's different based on different environments
            //So create StorageAccount and get suffix
            createStorageAccount(azureClient, storageAccountType, storageAccountName, locationName, resourceGroupName, template.getTemplateName(), tags);
            StorageAccount storageAccount = getStorageAccount(azureClient, storageAccountName, resourceGroupName);

            DeploymentInputs inputs = new DeploymentInputs();
            inputs.vmBaseName = vmBaseName;
            inputs.count = numberOfAgents;
            inputs.location = locationName;
            inputs.deploymentTag = deploymentRegistrar.getDeploymentTag().get();
            inputs.cloudName = cloudName;
            inputs.tags = tags;
            inputs.properties = properties;
            inputs.blobEndpointSuffix = getBlobEndpointSuffixForTemplate(storageAccount);
            inputs.jenkinsUrl = fixEmpty(Jenkins.get().getRootUrl());
            for (int i = 0; i < numberOfAgents; i++) {
                inputs.agentSecrets.add(JnlpAgentReceiver.SLAVE_SECRET.mac(String.format("%s%d", vmBaseName, i)));
            }
            if (!resolveImage(template, inputs)) {
                return null;
            }

            DeploymentFlags flags = DeploymentFlags.of(template, properties);
            // If using the custom script extension (vs. SSH) to startup the powershell scripts,
            // upload the init script to the storage account
            if (flags.useCustomScriptExtension) {
                if (inputs.jenkinsUrl == null) {
                    throw AzureCloudException.create("Jenkins URL must be set");
                }
                String scriptName = String.format("%s%s", deploymentName, "init.ps1");
                String initScript;
                if (flags.preInstallSshInWindows) {
                    initScript = loadScript(PRE_INSTALL_SSH_FILENAME);
                } else {
                    initScript = (String) properties.get("initScript");
                }
                scriptUri = uploadCustomScript(template, scriptName, initScript);
                inputs.startupScriptUri = scriptUri;
                inputs.startupScriptName = scriptName;
                if (template.isUseEntraIdForStorageAccount()) {
                    inputs.storageIdentityClientId = azureClient.identities().getById(template.getUamiID()).clientId();
                } else {
                    List<StorageAccountKey> storageKeys = azureClient.storageAccounts()
                            .getByResourceGroup(template.getResourceGroupName(), storageAccountName)
                            .getKeys();
                    if (storageKeys.isEmpty()) {
                        throw AzureCloudException.create("Exception occurred while fetching the storage account key");
                    }
                    inputs.storageAccountKey = storageKeys.get(0).value();
                }
            }

            if (!(Boolean) properties.get("usePrivateIP")
                    && template.getAvailabilityType() instanceof VirtualMachineScaleSet scaleSet) {
                inputs.scaleSetZones = azureClient.virtualMachineScaleSets()
                        .getByResourceGroup(resourceGroupName, scaleSet.getName())
                        .availabilityZones()
                        .stream()
                        .map(ExpandableStringEnum::toString)
                        .collect(Collectors.toList());
            }

            resolveCredentials(template, inputs);

            Deployment deployment = buildDeployment(template, inputs);

            // Register the deployment for cleanup
            deploymentRegistrar.registerDeployment(
                    cloudName, template.getResourceGroupName(), deploymentName, scriptUri,
                    template.isUseEntraIdForStorageAccount());
            // Create the deployment

            String templateJson = deployment.template().toString();
            LOGGER.log(Level.FINE, templateJson);
            azureClient.deployments().define(deploymentName)
                    .withExistingResourceGroup(template.getResourceGroupName())
                    .withTemplate(templateJson)
                    .withParameters(deployment.parameters().toString())
                    .withMode(DeploymentMode.INCREMENTAL)
                    .beginCreate();
            return new AzureVMDeploymentInfo(deploymentName, vmBaseName, numberOfAgents);
        } catch (RuntimeException | InvalidPassphraseException | SshException e) {
            LOGGER.log(Level.SEVERE,
            String.format("Unable to deploy %d %s",
                numberOfAgents, template.getTemplateName()),
            e);
            // Pass the info off to the template so that it can be queued for update.
            template.handleTemplateProvisioningFailure(e.getMessage(), FailureStage.PROVISIONING);
            try {
                removeStorageBlob(
                        new URI(scriptUri),
                        template.getResourceGroupName(),
                        azureCredentialsId,
                        template.isUseEntraIdForStorageAccount()
                );
            } catch (Exception ex) {
                LOGGER.log(Level.WARNING, "Delete initScript failed: {0}", scriptUri);
            }
            throw AzureCloudException.create(e);
        }
    }

    /**
     * What a deployment needs besides the template that comes from Azure or Jenkins, resolved before the ARM template is
     * built, so that building it needs neither.
     */
    static final class DeploymentInputs {

        String vmBaseName;
        int count;
        String location;
        String deploymentTag;
        String cloudName;
        /** The cloud's tags, then the template's. */
        List<AzureTagPair> tags = new ArrayList<>();
        /** See {@link AzureVMAgentTemplate#getTemplateProperties(AzureVMAgentTemplate)}. */
        Map<String, Object> properties;
        String blobEndpointSuffix;
        /** The purchase plan of the image, from the marketplace or the tags of a managed or gallery image. */
        @CheckForNull
        PurchasePlan plan;
        /** The LUNs of the data disks of a managed or gallery image. */
        List<Integer> imageDataDiskLuns = new ArrayList<>();
        /** The id of the gallery image version to use. */
        @CheckForNull
        String galleryImageVersionId;
        @CheckForNull
        String jenkinsUrl;
        /** The secrets inbound agents connect with, one per virtual machine. */
        List<String> agentSecrets = new ArrayList<>();
        /** The init script uploaded to the storage account, for the custom script extension. */
        @CheckForNull
        String startupScriptUri;
        @CheckForNull
        String startupScriptName;
        /** The key the custom script extension reads the init script with, unless it uses a managed identity. */
        @CheckForNull
        String storageAccountKey;
        /** The client id of the user assigned identity the custom script extension reads the init script with. */
        @CheckForNull
        String storageIdentityClientId;
        /** The zones of the virtual machine scale set, for the public IP addresses. */
        List<String> scaleSetZones = new ArrayList<>();
        String adminUsername;
        /** The password of the admin user, or null if it logs in with a key. */
        @CheckForNull
        String adminPassword;
        @CheckForNull
        String adminPublicKey;
        @CheckForNull
        String domainJoinUsername;
        @CheckForNull
        String domainJoinPassword;
        @CheckForNull
        String agentServiceUsername;
        @CheckForNull
        String agentServicePassword;
    }

    /**
     * The template and parameters of a deployment.
     */
    record Deployment(ObjectNode template, ObjectNode parameters) {
    }

    /**
     * Which parts of the embedded templates a deployment uses.
     */
    static final class DeploymentFlags {
        final boolean isBasic;
        final ImageReferenceType referenceType;
        final boolean windows;
        final boolean inboundAgent;
        final boolean preInstallSshInWindows;
        final boolean useCustomScriptExtension;
        final boolean useManagedDisk;
        final boolean useCustomImage;

        private DeploymentFlags(AzureVMAgentTemplate template, Map<String, Object> properties) {
            isBasic = template.isTopLevelType(Constants.IMAGE_TOP_LEVEL_BASIC);
            referenceType = template.getImageReference().getType();
            // the launch method is checked below, a template without a launcher uses SSH
            boolean preInstallSSH = template.isPreInstallSsh();
            preInstallSshInWindows = properties.get("osType").equals(Constants.OS_TYPE_WINDOWS)
                    && properties.get("agentLaunchMethod").equals(Constants.LAUNCH_METHOD_SSH)
                    && (isBasic || referenceType == ImageReferenceType.REFERENCE
                    || preInstallSSH);
            windows = properties.get("osType").equals(Constants.OS_TYPE_WINDOWS);
            inboundAgent = properties.get("agentLaunchMethod").equals(Constants.LAUNCH_METHOD_JNLP);
            boolean customScriptExtension
                    = preInstallSshInWindows
                    || windows
                    && StringUtils.isNotBlank((String) properties.get("initScript"))
                    && inboundAgent;
            if (!customScriptExtension && !windows && inboundAgent) {
                customScriptExtension = true;
            }
            useCustomScriptExtension = customScriptExtension;
            useManagedDisk = template.getDiskType().equals(Constants.DISK_MANAGED);
            useCustomImage = !isBasic && referenceType == ImageReferenceType.CUSTOM;
        }

        static DeploymentFlags of(AzureVMAgentTemplate template, Map<String, Object> properties) {
            return new DeploymentFlags(template, properties);
        }
    }

    /**
     * Looks up the purchase plan, data disks and gallery version of the image.
     *
     * @return false if the gallery's subscription cannot be reached
     */
    private boolean resolveImage(AzureVMAgentTemplate template, DeploymentInputs inputs) throws AzureCloudException {
        if (template.isTopLevelType(Constants.IMAGE_TOP_LEVEL_BASIC)) {
            return true;
        }
        ImageReferenceType referenceType = template.getImageReference().getType();
        if (referenceType == ImageReferenceType.REFERENCE) {
            boolean isImageParameterValid = checkImageParameter(template);
            if (isImageParameterValid) {
                String imageVersion = StringUtils.isNotEmpty(template.getImageReference().getVersion())
                        ? template.getImageReference().getVersion() : "latest";
                VirtualMachineImage image = azureClient.virtualMachineImages().getImage(
                        inputs.location,
                        template.getImageReference().getPublisher(),
                        template.getImageReference().getOffer(),
                        template.getImageReference().getSku(),
                        imageVersion
                );
                if (image != null) {
                    inputs.plan = image.plan();
                } else {
                    LOGGER.log(Level.SEVERE, "Failed to find the image with publisher:{0} offer:{1} sku:{2} " +
                            "version:{3} when trying to add purchase plan to ARM template", new Object[]{
                            template.getImageReference().getPublisher(),
                            template.getImageReference().getOffer(),
                            template.getImageReference().getSku(),
                            imageVersion});
                }
            }
        } else if (referenceType == ImageReferenceType.CUSTOM_IMAGE) {
            String id = template.getImageReference().getId();
            VirtualMachineCustomImage customImage = azureClient.virtualMachineCustomImages().getById(id);
            if (customImage != null) {
                if (customImage.dataDiskImages() != null) {
                    inputs.imageDataDiskLuns.addAll(customImage.dataDiskImages().keySet());
                }
                inputs.plan = planFromTags(customImage.tags());
            }
        } else if (referenceType == ImageReferenceType.GALLERY) {
            GalleryImageVersion galleryImageVersion;
            String galleryImageVersionStr = template.getImageReference().getGalleryImageVersion();
            String galleryImageDefinition = template.getImageReference().getGalleryImageDefinition();
            String gallerySubscriptionId = template.getImageReference().getGallerySubscriptionId();
            String galleryResourceGroup = template.getImageReference().getGalleryResourceGroup();
            String galleryName = template.getImageReference().getGalleryName();
            if (StringUtils.isBlank(galleryImageVersionStr) || StringUtils.isBlank(galleryImageDefinition) ||
                    StringUtils.isBlank(galleryResourceGroup) || StringUtils.isBlank(galleryName)) {
                throw AzureCloudException.create("One of gallery name, gallery image version, image definition and image resource group "
                        + "is blank.");
            }
            AzureResourceManager client = AzureResourceManagerCache.get(azureCredentialsId, gallerySubscriptionId);
            if (client == null) {
                return false;
            }
            if (Constants.VERSION_LATEST.equals(galleryImageVersionStr)) {
                galleryImageVersion = getGalleryImageLatestVersion(galleryResourceGroup,
                        galleryName, galleryImageDefinition, client);
            } else {
                galleryImageVersion = client.galleryImageVersions()
                        .getByGalleryImage(galleryResourceGroup, galleryName,
                                galleryImageDefinition, galleryImageVersionStr);
            }
            if (galleryImageVersion == null) {
                throw AzureCloudException.create("Can not find the right version for the gallery image.");
            }
            inputs.galleryImageVersionId = galleryImageVersion.id();
            LOGGER.log(Level.INFO, "Create VM with gallery image id {0}", new Object[]{inputs.galleryImageVersionId});
            if (galleryImageVersion.storageProfile() != null
                    && galleryImageVersion.storageProfile().dataDiskImages() != null) {
                galleryImageVersion.storageProfile().dataDiskImages()
                        .forEach(disk -> inputs.imageDataDiskLuns.add(disk.lun()));
            }
            inputs.plan = planFromTags(galleryImageVersion.tags());
        }
        return true;
    }

    /**
     * @return the purchase plan that the tags of a managed or gallery image name, if any
     */
    @CheckForNull
    private static PurchasePlan planFromTags(@CheckForNull Map<String, String> imageTags) {
        if (imageTags == null) {
            return null;
        }
        String planInfo = imageTags.get("PlanInfo");
        String planProduct = imageTags.get("PlanProduct");
        String planPublisher = imageTags.get("PlanPublisher");
        if (StringUtils.isNotBlank(planInfo) && StringUtils.isNotBlank(planProduct)
                && StringUtils.isNotBlank(planPublisher)) {
            return new PurchasePlan().withName(planInfo).withPublisher(planPublisher).withProduct(planProduct);
        }
        return null;
    }

    /**
     * Reads the credentials of the admin user, of the domain join and of the agent service.
     */
    private static void resolveCredentials(AzureVMAgentTemplate template, DeploymentInputs inputs)
            throws AzureCloudException, IOException, InvalidPassphraseException, SshException {
        StandardUsernameCredentials creds = template.getVMCredentials();
        inputs.adminUsername = creds.getUsername();
        if (creds instanceof StandardUsernamePasswordCredentials passwordCredentials) {
            inputs.adminPassword = passwordCredentials.getPassword().getPlainText();
        } else if (creds instanceof SSHUserPrivateKey sshCredentials) {
            String privateKey = sshCredentials.getPrivateKeys().get(0);
            inputs.adminPublicKey = KeyDecoder.getPublicKey(
                    privateKey, Secret.toString(sshCredentials.getPassphrase()));
        }
        if (StringUtils.isNotBlank(template.getDomainName())
                && StringUtils.isNotBlank(template.getDomainJoinCredentialsId())) {
            StandardUsernameCredentials domain = AzureUtil.getCredentials(template.getDomainJoinCredentialsId());
            inputs.domainJoinUsername = domain.getUsername();
            if (domain instanceof StandardUsernamePasswordCredentials password) {
                inputs.domainJoinPassword = password.getPassword().getPlainText();
            }
        }
        if (StringUtils.isNotBlank(template.getAgentServiceCredentialsId())) {
            StandardUsernameCredentials service = AzureUtil.getCredentials(template.getAgentServiceCredentialsId());
            inputs.agentServiceUsername = service.getUsername();
            if (service instanceof StandardUsernamePasswordCredentials password) {
                inputs.agentServicePassword = password.getPassword().getPlainText();
            }
        }
    }

    /**
     * Builds the ARM template and parameters of a deployment, from the template and what was resolved for it.
     */
    static Deployment buildDeployment(AzureVMAgentTemplate template, DeploymentInputs inputs)
            throws AzureCloudException, IOException {
        Map<String, Object> properties = inputs.properties;
        DeploymentFlags flags = DeploymentFlags.of(template, properties);
        final boolean isBasic = flags.isBasic;
        final ImageReferenceType referenceType = flags.referenceType;
        final boolean windows = flags.windows;
        final boolean inboundAgent = flags.inboundAgent;
        final boolean useCustomScriptExtension = flags.useCustomScriptExtension;
        final boolean useManagedDisk = flags.useManagedDisk;
        final boolean useCustomImage = flags.useCustomImage;
        final int numberOfAgents = inputs.count;
        final String vmBaseName = inputs.vmBaseName;
        final String locationName = inputs.location;
        final String storageAccountName = template.getStorageAccountName();
        final String storageAccountType = template.getStorageAccountType();
        final String resourceGroupName = template.getResourceGroupName();
        final List<AzureTagPair> tags = inputs.tags;
        final int osDiskSize = template.getOsDiskSize();

        String msg;
        String templateLocation;
        if (useCustomScriptExtension) {
            if (useManagedDisk) {
                msg = "Use embedded deployment template (with script and managed) {0}";
                if (useCustomImage) {
                    templateLocation = EMBEDDED_TEMPLATE_IMAGE_WITH_SCRIPT_MANAGED_FILENAME;
                } else {
                    templateLocation = (referenceType == ImageReferenceType.CUSTOM_IMAGE
                            || referenceType == ImageReferenceType.GALLERY)
                            ? EMBEDDED_TEMPLATE_IMAGE_ID_WITH_SCRIPT_MANAGED_FILENAME
                            : EMBEDDED_TEMPLATE_WITH_SCRIPT_MANAGED_FILENAME;
                }
            } else {
                msg = "Use embedded deployment template (with script) {0}";
                templateLocation = useCustomImage
                        ? EMBEDDED_TEMPLATE_IMAGE_WITH_SCRIPT_FILENAME
                        : EMBEDDED_TEMPLATE_WITH_SCRIPT_FILENAME;
            }
        } else {
            if (useManagedDisk) {
                msg = "Use embedded deployment template (with managed) {0}";
                if (useCustomImage) {
                    templateLocation = EMBEDDED_TEMPLATE_IMAGE_WITH_MANAGED_FILENAME;
                } else {
                    templateLocation = (referenceType == ImageReferenceType.CUSTOM_IMAGE
                            || referenceType == ImageReferenceType.GALLERY)
                            ? EMBEDDED_TEMPLATE_IMAGE_ID_WITH_MANAGED_FILENAME
                            : EMBEDDED_TEMPLATE_WITH_MANAGED_FILENAME;
                }
            } else {
                msg = "Use embedded deployment template {0}";
                templateLocation = useCustomImage
                        ? EMBEDDED_TEMPLATE_IMAGE_FILENAME
                        : EMBEDDED_TEMPLATE_FILENAME;
            }
        }
        LOGGER.log(Level.INFO, msg, templateLocation);
        final ObjectNode tmp;
        try (InputStream embeddedTemplate = AzureVMManagementServiceDelegate.class.getResourceAsStream(
                templateLocation)) {
            tmp = (ObjectNode) MAPPER.readTree(embeddedTemplate);
        }
        // LUNs of the image's own data disks, listed so they are deleted with the VM by default
        final List<Integer> imageDataDiskLuns = inputs.imageDataDiskLuns;

        if (useCustomScriptExtension) {
            ArrayNode resources = (ArrayNode) tmp.get("resources");
            for (JsonNode resource : resources) {
                String type = resource.get("type").asText();
                if (type.contains("virtualMachine")) {
                    ArrayNode vmResources = (ArrayNode) resource.get("resources");
                    vmResources.remove(windows ? 1 : 0);
                }
            }
        }

        // Add count variable for loop....
        final ObjectNode count = MAPPER.createObjectNode();
        count.put("type", "int");
        count.put("defaultValue", numberOfAgents);
        ((ObjectNode) tmp.get("parameters")).replace("count", count);

        putVariable(tmp, "vmName", vmBaseName);
        putVariable(tmp, "location", locationName);
        putVariable(tmp, "jenkinsTag", Constants.AZURE_JENKINS_TAG_VALUE);
        putVariable(tmp, "resourceTag", inputs.deploymentTag);
        putVariable(tmp, "cloudTag", inputs.cloudName);
        putVariable(tmp, "templateTag", template.getTemplateName());
        putVariable(tmp, "osDiskStorageAccountType", template.getEffectiveOsDiskStorageAccountType());

        // add purchase plan for image if needed
        if (inputs.plan != null) {
            ArrayNode resources = (ArrayNode) tmp.get("resources");
            for (JsonNode resource : resources) {
                String type = resource.get("type").asText();
                if (type.contains("virtualMachine")) {
                    ObjectNode planNode = MAPPER.createObjectNode();
                    planNode.put("name", inputs.plan.name());
                    planNode.put("publisher", inputs.plan.publisher());
                    planNode.put("product", inputs.plan.product());
                    ((ObjectNode) resource).replace("plan", planNode);
                }
            }
        }

        boolean msiEnabled = template.isEnableMSI();
        boolean uamiEnabled = template.isEnableUAMI();

        boolean osDiskSizeChanged = osDiskSize > 0;

        final AzureAvailabilityType availabilityType = template.getAvailabilityType();
        final String availabilitySet = availabilityType instanceof AvailabilitySet ?
                ((AvailabilitySet) availabilityType).getName() : null;

        final String vmssName = availabilityType instanceof VirtualMachineScaleSet ?
                ((VirtualMachineScaleSet) availabilityType).getName() : null;

        boolean availabilitySetEnabled = availabilitySet != null;
        boolean availabilityZoneEnabled = availabilityType instanceof AvailabilityZone;
        boolean vmssEnabled = vmssName != null;
        boolean isSpecializedImage = false;
        if (template.getImageReference() != null) {
            isSpecializedImage = template.getImageReference().getGalleryImageSpecialized();
        }
        if (msiEnabled || uamiEnabled || osDiskSizeChanged || availabilitySetEnabled || isSpecializedImage || vmssEnabled || availabilityZoneEnabled) {
            ArrayNode resources = (ArrayNode) tmp.get("resources");
            for (JsonNode resource : resources) {
                String type = resource.get("type").asText();
                if (type.contains("virtualMachine")) {
                    // Determine if User assigned, System assigned or both
                    // types of identity should be requested.
                    // https://docs.microsoft.com/en-us/rest/api/compute/virtualmachines/createorupdate#resourceidentitytype
                    if (msiEnabled && uamiEnabled) {
                        String uamiID = template.getUamiID();
                        ObjectNode identityNode = MAPPER.createObjectNode();
                        identityNode.put("type", "SystemAssigned, UserAssigned");
                        ObjectNode resourceId = MAPPER.createObjectNode();
                        resourceId.replace(uamiID, MAPPER.createObjectNode());
                        identityNode.replace("userAssignedIdentities", resourceId);

                        ((ObjectNode) resource).replace("identity", identityNode);
                    } else if (msiEnabled) {
                        ObjectNode identityNode = MAPPER.createObjectNode();
                        identityNode.put("type", "systemAssigned");
                        ((ObjectNode) resource).replace("identity", identityNode);
                    } else if (uamiEnabled) {
                        String uamiID = template.getUamiID();
                        ObjectNode identityNode = MAPPER.createObjectNode();
                        identityNode.put("type", "UserAssigned");
                        ObjectNode resourceId = MAPPER.createObjectNode();
                        resourceId.replace(uamiID, MAPPER.createObjectNode());
                        identityNode.replace("userAssignedIdentities", resourceId);

                        ((ObjectNode) resource).replace("identity", identityNode);
                    }

                    if (osDiskSizeChanged) {
                        JsonNode jsonNode = resource.get("properties").get("storageProfile").get("osDisk");
                        ((ObjectNode) jsonNode).replace("diskSizeGB", new IntNode(osDiskSize));
                    }
                    if (availabilitySetEnabled) {
                        ObjectNode availabilitySetNode = MAPPER.createObjectNode();
                        availabilitySetNode.put("id", String.format(
                                "[resourceId('Microsoft.Compute/availabilitySets', '%s')]", availabilitySet));
                        JsonNode propertiesNode = resource.get("properties");
                        ((ObjectNode) propertiesNode).replace("availabilitySet",
                                availabilitySetNode);
                    }
                    if (vmssEnabled) {
                        ObjectNode vmssNode = MAPPER.createObjectNode();
                        vmssNode.put("id", String.format(
                                "[resourceId('Microsoft.Compute/virtualMachineScaleSets', '%s')]", vmssName));
                        JsonNode propertiesNode = resource.get("properties");
                        ((ObjectNode) propertiesNode).replace("virtualMachineScaleSet",
                                vmssNode);
                    }

                    if (availabilityZoneEnabled) {
                        String zone = ((AvailabilityZone) availabilityType).getZone();
                        if (StringUtils.isNotBlank(zone)) {
                            if (zone.equals(AvailabilityZone.AZURE_SELECTED)) {
                                ObjectNode placementNode = MAPPER.createObjectNode();
                                placementNode.put("zonePlacementPolicy", "Any");
                                ((ObjectNode) resource).replace("placement", placementNode);
                            } else {
                                ArrayNode zonesNode = MAPPER.createArrayNode();
                                zonesNode.add(zone);
                                ((ObjectNode) resource).replace("zones", zonesNode);
                            }
                        }
                    }

                    if (isSpecializedImage) {
                        // For specialized image remove the osProfile from the properties of the VirtualMachine resource
                        JsonNode propertiesNode = resource.get("properties");
                       ((ObjectNode) propertiesNode).remove("osProfile");
                    }
                }
            }
        }

        if (template.isDisableWindowsUpdates()) {
            addWindowsConfiguration(tmp);
        }

        ArrayNode resources = (ArrayNode) tmp.get("resources");

        for (JsonNode resource : resources) {
            injectCustomTag(resource, tags);
        }

        copyVariableIfNotBlank(tmp, properties, "imageId");
        copyVariableIfNotBlank(tmp, properties, "imagePublisher");
        copyVariableIfNotBlank(tmp, properties, "imageOffer");
        copyVariableIfNotBlank(tmp, properties, "imageSku");
        copyVariableIfNotBlank(tmp, properties, "imageVersion");
        copyVariableIfNotBlank(tmp, properties, "osType");
        putVariable(tmp, "ephemeralOSDisk", Boolean.toString(template.isEphemeralOSDisk()));
        putVariable(tmp, "encryptionAtHost", Boolean.toString(template.isEncryptionAtHost()));
        putVariableIfNotBlank(tmp, "image", template.getImageReference().getUri());

        String imageId = getImageId(properties);

        // Gallery Image is a special case for custom image, reuse the logic of custom image by replacing the imageId here
        if (inputs.galleryImageVersionId != null) {
            imageId = inputs.galleryImageVersionId;
            putVariableIfNotBlank(tmp, "imageId", imageId);
        }

        if (imageId != null) {
            addTagToVm(tmp, "JenkinsImageId", imageId);
        }

        // If using the custom script extension (vs. SSH) to startup the powershell scripts,
        // add variables for that
        if (useCustomScriptExtension) {
            putVariable(tmp, "jenkinsServerURL", inputs.jenkinsUrl);
            // The secrets are based off the machine name
            ArrayNode clientSecretsNode = ((ObjectNode) tmp.get("variables")).putArray("clientSecrets");
            inputs.agentSecrets.forEach(clientSecretsNode::add);
            putVariable(tmp, "startupScriptURI", inputs.startupScriptUri);
            putVariable(tmp, "startupScriptName", inputs.startupScriptName);

            if (template.isUseEntraIdForStorageAccount()) {
                for (JsonNode resource : resources) {
                    String type = resource.get("type").asText();
                    if (type.contains("virtualMachine")) {
                        ArrayNode vmResources = (ArrayNode) resource.get("resources");
                        JsonNode scriptExtension = vmResources.get(0);
                        ObjectNode scriptExtensionProperties = (ObjectNode) scriptExtension.get("properties");
                        ObjectNode protectedSettings = (ObjectNode) scriptExtensionProperties.get("protectedSettings");
                        protectedSettings.remove("storageAccountName");
                        protectedSettings.remove("storageAccountKey");
                        ObjectNode clientId = MAPPER.createObjectNode();
                        clientId.put("clientId", inputs.storageIdentityClientId);
                        protectedSettings.replace("managedIdentity", clientId);
                    }
                }
                ObjectNode parameters = (ObjectNode) tmp.get("parameters");
                parameters.remove("storageAccountKey");
            } else {
                final ObjectNode storageAccountKeyNode = MAPPER.createObjectNode();
                storageAccountKeyNode.put("type", "secureString");
                storageAccountKeyNode.put("defaultValue", inputs.storageAccountKey);

                // Add the storage account key
                ((ObjectNode) tmp.get("parameters")).replace("storageAccountKey", storageAccountKeyNode);
            }
        }

        putVariable(tmp, "vmSize", template.getVirtualMachineSize());

        putVariableIfNotBlank(tmp, "storageAccountName", storageAccountName);
        putVariableIfNotBlank(tmp, "storageAccountType", storageAccountType);
        putVariableIfNotBlank(tmp, "blobEndpointSuffix", inputs.blobEndpointSuffix);

        // Network properties.  If the vnet name isn't blank then
        // then subnet name can't be either (based on verification rules)
        if (StringUtils.isNotBlank((String) properties.get("virtualNetworkName"))) {
            copyVariableIfNotBlank(tmp, properties, "virtualNetworkName");
            copyVariable(tmp, properties, "subnetName");
            if (StringUtils.isNotBlank((String) properties.get("virtualNetworkResourceGroupName"))) {
                copyVariable(tmp, properties, "virtualNetworkResourceGroupName");
            } else {
                putVariable(tmp, "virtualNetworkResourceGroupName", resourceGroupName);
            }
        } else {
            addDefaultVNetResourceNode(tmp, resourceGroupName, tags);
        }

        if (template.isSpotInstance()) {
            addSpotInstance(tmp);
        }

        if (template.isTrustedLaunch()) {
            addTrustedLaunch(tmp);
        }

        if (!(Boolean) properties.get("usePrivateIP")) {
            addPublicIPResourceNode(tmp, tags, inputs.scaleSetZones);
        }

        if (template.isAcceleratedNetworking()) {
            addAcceleratedNetworking(tmp);
        }

        if (StringUtils.isNotBlank((String) properties.get("nsgName"))) {
            addNSGNode(tmp, (String) properties.get("nsgName"));
        }

        if (useManagedDisk) {
            addManagedDataDisks(tmp, template.getDataDisks(), imageDataDiskLuns);
        }

        final ObjectNode parameters = MAPPER.createObjectNode();

        defineParameter(tmp, "adminUsername", "string");
        putParameter(parameters, "adminUsername", inputs.adminUsername);

        defineParameter(tmp, "authenticationType", "string");
        defineParameter(tmp, "adminPasswordOrKey", "secureString");
        if (inputs.adminPassword != null) {
            String adminPassword = inputs.adminPassword;
            putParameter(parameters, "adminPasswordOrKey", adminPassword);
            putParameter(parameters, "authenticationType", "password");

            if (windows && template.isAutoLogonEnabled()) {
                if (isSpecializedImage) {
                    throw AzureCloudException.create("Auto-logon is not supported for specialized images");
                }
                var autoLogon = template.getAutoLogon();
                if (inputs.jenkinsUrl == null && StringUtils.isNotBlank(autoLogon.getScript())) {
                    throw AzureCloudException.create("Jenkins URL must be set");
                }
                addAutoLogonConfiguration(tmp, parameters, inputs.adminUsername, adminPassword,
                        autoLogon.getScript(), inputs.jenkinsUrl, inputs.agentSecrets);
            }
        } else {
            if (windows && template.isAutoLogonEnabled()) {
                throw AzureCloudException.create("Auto-logon requires username/password credentials");
            }
            putParameter(parameters, "adminPasswordOrKey", inputs.adminPublicKey);
            putParameter(parameters, "authenticationType", "key");
        }

        if (StringUtils.isNotBlank(template.getDomainName())
                && StringUtils.isNotBlank(template.getDomainJoinCredentialsId())) {
            if (!windows) {
                throw AzureCloudException.create("Domain join is only supported for Windows agents");
            }
            addDomainJoinExtension(tmp, template, inputs, parameters);
        }

        if (StringUtils.isNotBlank(template.getAgentServiceCredentialsId())) {
            if (!(useCustomScriptExtension && windows && inboundAgent)) {
                throw AzureCloudException.create(
                        "Agent service credentials require a Windows inbound agent with an init script");
            }
            addAgentServiceCredentials(tmp, template, inputs, parameters);
        }

        if (template.getLicenseType() != null && !Constants.NO_LICENSE_TYPE.contains(template.getLicenseType())) {
            addLicenseType(tmp, template.getLicenseType());
        }
        return new Deployment(tmp, parameters);
    }

    private static String getImageId(Map<String, Object> properties) {
        Object imageId = properties.get("imageId");
        Object imagePublisherObj = properties.get("imagePublisher");
        if (imageId == null && imagePublisherObj == null) {
            return null;
        }

        if (imagePublisherObj != null) {
            Object imageOfferObj = properties.get("imageOffer");
            Object imageSkuObj = properties.get("imageSku");
            Object imageVersionObj = properties.get("imageVersion");

            imageId = imagePublisherObj + "::" + imageOfferObj + "::" + imageSkuObj  + "::" + imageVersionObj;
        }
        return (String) imageId;
    }

    private static void addTagToVm(JsonNode template, String key, String value) {
        ArrayNode resources = (ArrayNode) template.get("resources");
        for (JsonNode resource : resources) {
            String type = resource.get("type").asText();
            if (type.contains("virtualMachine")) {
                ObjectNode tags = (ObjectNode) resource.get("tags");
                tags.put(key, StringUtils.left(value, 255));
                return;
            }
        }
    }

    private static void addSpotInstance(JsonNode template) {
        ArrayNode resources = (ArrayNode) template.get("resources");
        for (JsonNode resource : resources) {
            String type = resource.get("type").asText();
            if (type.contains("virtualMachine")) {
                ObjectNode properties = (ObjectNode) resource.get("properties");
                properties.put("priority", "Spot");
                properties.put("evictionPolicy", "Delete");
            }
        }
    }
    
    
    static void addTrustedLaunch(JsonNode template) {
    	ObjectNode parameterNode = (ObjectNode) template.get("parameters");
    	ObjectNode securityTypeNode = MAPPER.createObjectNode();
    	securityTypeNode.put("type", "string");
    	securityTypeNode.put("defaultValue", "TrustedLaunch");
    	ArrayNode allowedValuesNode = MAPPER.createArrayNode();
    	allowedValuesNode.add("Standard");
    	allowedValuesNode.add("TrustedLaunch");
    	securityTypeNode.set("allowedValues", allowedValuesNode);
    	ObjectNode metaDataNode = MAPPER.createObjectNode();
    	metaDataNode.put("description", "Security Type of the Virtual Machine.");
    	securityTypeNode.set("metadata", metaDataNode);
    	parameterNode.set("securityType", securityTypeNode);
    	
    	ObjectNode variableNode = (ObjectNode) template.get("variables");
    	ObjectNode profileNode = MAPPER.createObjectNode();    	
    	ObjectNode settingsNode = MAPPER.createObjectNode();
    	settingsNode.put("secureBootEnabled", true);
    	settingsNode.put("vTpmEnabled", true);
    	
    	profileNode.set("uefiSettings", settingsNode);
    	profileNode.put("securityType", "[parameters('securityType')]");
    	
    	variableNode.set("securityProfileJson", profileNode);
    	
    	
    	
        ArrayNode resources = (ArrayNode) template.get("resources");
        for (JsonNode resource : resources) {
            String type = resource.get("type").asText();
            if (type.contains("virtualMachine")) {
                ObjectNode properties = (ObjectNode) resource.get("properties");
                // Keep what the template already puts in the security profile, such as encryptionAtHost.
                JsonNode existingProfile = properties.get("securityProfile");
                if (existingProfile != null && existingProfile.isObject()) {
                    existingProfile.fields().forEachRemaining(field -> {
                        if (!profileNode.has(field.getKey())) {
                            profileNode.set(field.getKey(), field.getValue());
                        }
                    });
                }
                properties.put("securityProfile", "[if(equals(parameters('securityType'), 'TrustedLaunch'), variables('securityProfileJson'), null())]");                
            }
        }
    }

    private static void addAcceleratedNetworking(JsonNode template) {
        ArrayNode resources = (ArrayNode) template.get("resources");
        for (JsonNode resource : resources) {
            String type = resource.get("type").asText();
            if (type.contains("networkInterfaces")) {
                ObjectNode properties = (ObjectNode) resource.get("properties");
                properties.put("enableAcceleratedNetworking", "true");
            }
        }
    }

    private static void addDomainJoinExtension(JsonNode template, AzureVMAgentTemplate agentTemplate,
                                               DeploymentInputs inputs, ObjectNode parameters)
            throws AzureCloudException {
        if (inputs.domainJoinPassword == null) {
            throw AzureCloudException.create("Domain join credentials must be username/password credentials");
        }
        defineParameter(template, "domainJoinPassword", "secureString");
        putParameter(parameters, "domainJoinPassword", inputs.domainJoinPassword);

        ObjectNode settings = MAPPER.createObjectNode();
        settings.put("Name", agentTemplate.getDomainName());
        settings.put("User", inputs.domainJoinUsername);
        settings.put("Restart", "true");
        // 3 = NETSETUP_JOIN_DOMAIN | NETSETUP_ACCT_CREATE
        settings.put("Options", "3");
        if (StringUtils.isNotBlank(agentTemplate.getDomainOUPath())) {
            settings.put("OUPath", agentTemplate.getDomainOUPath());
        }

        ObjectNode protectedSettings = MAPPER.createObjectNode();
        protectedSettings.put("Password", "[parameters('domainJoinPassword')]");

        ObjectNode properties = MAPPER.createObjectNode();
        properties.put("publisher", "Microsoft.Compute");
        properties.put("type", "JsonADDomainExtension");
        properties.put("typeHandlerVersion", "1.3");
        properties.put("autoUpgradeMinorVersion", true);
        properties.set("settings", settings);
        properties.set("protectedSettings", protectedSettings);

        ObjectNode extension = MAPPER.createObjectNode();
        extension.put("type", "extensions");
        extension.put("name", "joinDomain");
        extension.put("apiVersion", "2020-06-01");
        extension.put("location", "[variables('location')]");
        extension.putArray("dependsOn")
                .add("[concat('Microsoft.Compute/virtualMachines/', variables('vmName'), copyIndex())]");
        extension.set("properties", properties);

        String joinDomainRef = "[concat('Microsoft.Compute/virtualMachines/', variables('vmName'), copyIndex(), "
                + "'/extensions/joinDomain')]";

        for (JsonNode resource : (ArrayNode) template.get("resources")) {
            if ("Microsoft.Compute/virtualMachines".equals(resource.get("type").asText())) {
                ArrayNode vmResources = resource.has("resources")
                        ? (ArrayNode) resource.get("resources")
                        : ((ObjectNode) resource).putArray("resources");
                // Ensure the startup script runs only after the join + reboot completes
                for (JsonNode existing : vmResources) {
                    JsonNode dependsOn = existing.get("dependsOn");
                    if (dependsOn instanceof ArrayNode) {
                        ((ArrayNode) dependsOn).add(joinDomainRef);
                    }
                }
                vmResources.add(extension);
            }
        }
    }

    private static void addAgentServiceCredentials(JsonNode template, AzureVMAgentTemplate agentTemplate,
                                                   DeploymentInputs inputs, ObjectNode parameters)
            throws AzureCloudException {
        String serviceUsername = inputs.agentServiceUsername;
        String servicePassword = inputs.agentServicePassword;
        if (serviceUsername == null || servicePassword == null) {
            throw AzureCloudException.create("Agent service credentials must be username/password credentials");
        }
        // Base64 avoids quoting problems with special characters on the command line
        Base64.Encoder b64 = Base64.getEncoder();
        defineParameter(template, "agentServiceUser", "secureString");
        defineParameter(template, "agentServicePassword", "secureString");
        putParameter(parameters, "agentServiceUser",
                b64.encodeToString(serviceUsername.getBytes(StandardCharsets.UTF_8)));
        putParameter(parameters, "agentServicePassword",
                b64.encodeToString(servicePassword.getBytes(StandardCharsets.UTF_8)));
        String workspace = Util.fixEmptyAndTrim(agentTemplate.getAgentWorkspace());
        // Base64 output contains no quotes, so it can be embedded as an ARM string literal
        String workspaceArg = workspace == null ? ""
                : ",' ', '" + b64.encodeToString(workspace.getBytes(StandardCharsets.UTF_8)) + "'";

        boolean updated = false;
        for (JsonNode resource : (ArrayNode) template.get("resources")) {
            if (!"Microsoft.Compute/virtualMachines".equals(resource.get("type").asText())
                    || !resource.has("resources")) {
                continue;
            }
            for (JsonNode ext : (ArrayNode) resource.get("resources")) {
                ObjectNode props = (ObjectNode) ext.get("properties");
                if (!"CustomScriptExtension".equals(props.path("type").asText())) {
                    continue;
                }
                ObjectNode settings = (ObjectNode) props.get("settings");
                String cmd = settings.remove("commandToExecute").asText();
                // cmd is "[concat(...)]"; append the extra arguments inside the concat
                String extended = cmd.substring(0, cmd.length() - 2)
                        + ",' ', parameters('agentServiceUser'),' ', parameters('agentServicePassword')"
                        + workspaceArg + ")]";
                ObjectNode protectedSettings = props.has("protectedSettings")
                        ? (ObjectNode) props.get("protectedSettings")
                        : props.putObject("protectedSettings");
                protectedSettings.put("commandToExecute", extended);
                updated = true;
            }
        }
        if (!updated) {
            throw AzureCloudException.create("Could not find the custom script extension to configure the agent service account");
        }
    }

    private static void addLicenseType(JsonNode template, String licenseType) {
        ArrayNode resources = (ArrayNode) template.get("resources");
        for (JsonNode resource : resources) {
            String type = resource.get("type").asText();
            if (type.contains("virtualMachine")) {
                ObjectNode properties = (ObjectNode) resource.get("properties");
                properties.put("licenseType", licenseType);
                return;
            }
        }
    }

    private static void injectCustomTag(JsonNode resource, List<AzureTagPair> tags) {
        ObjectNode tagsNode = (ObjectNode) resource.get("tags");
        if (tags != null) {
            for (AzureTagPair tag : tags) {
                tagsNode.put(tag.getName(), tag.getValue());
            }
        }
    }

    private static void addManagedDataDisks(JsonNode template, List<DataDisk> dataDisks, List<Integer> imageDataDiskLuns) {
        boolean hasTemplateDisks = dataDisks != null && !dataDisks.isEmpty();
        if (!hasTemplateDisks && imageDataDiskLuns.isEmpty()) {
            return;
        }

        ArrayNode diskNodes = MAPPER.createArrayNode();
        // All data disks, including the image's own, are deleted with the VM by default
        // (Azure would otherwise detach image data disks and leave them behind)
        for (int lun : imageDataDiskLuns) {
            ObjectNode diskNode = MAPPER.createObjectNode();
            diskNode.put("lun", lun);
            diskNode.put("createOption", DiskCreateOptionTypes.FROM_IMAGE.toString());
            diskNode.put("deleteOption", DiskDeleteOptionTypes.DELETE.toString());
            diskNodes.add(diskNode);
        }

        // Template disks go after the image's disks so their LUNs don't collide
        int nextLun = imageDataDiskLuns.isEmpty() ? 0 : Collections.max(imageDataDiskLuns) + 1;
        for (int i = 0; hasTemplateDisks && i < dataDisks.size(); i++) {
            DataDisk dataDisk = dataDisks.get(i);
            ObjectNode diskNode = MAPPER.createObjectNode();
            diskNode.put("name", String.format("[concat(variables('vmName'), copyIndex(), '_DataDisk%d')]", i + 1));
            diskNode.put("caching", dataDisk.getDiskCache());
            diskNode.put("createOption", DiskCreateOptionTypes.EMPTY.toString());
            diskNode.put("deleteOption", DiskDeleteOptionTypes.DELETE.toString());
            diskNode.put("diskSizeGB", dataDisk.getDiskSize());
            diskNode.put("lun", nextLun++);

            ObjectNode managedDiskNode = MAPPER.createObjectNode();
            managedDiskNode.put("storageAccountType", dataDisk.getStorageAccountType());
            diskNode.set("managedDisk", managedDiskNode);

            diskNodes.add(diskNode);
        }

        ArrayNode resources = (ArrayNode) template.get("resources");
        for (JsonNode resource : resources) {
            String type = resource.get("type").asText();
            if (type.contains("virtualMachine")) {
                JsonNode storageProfileNode = resource.get("properties").get("storageProfile");
                ((ObjectNode) storageProfileNode).set("dataDisks", diskNodes);
                return;
            }
        }
    }

    private boolean checkImageParameter(AzureVMAgentTemplate template) {
        if (StringUtils.isBlank(template.getImageReference().getPublisher())
                || StringUtils.isBlank(template.getImageReference().getOffer())
                || StringUtils.isBlank(template.getImageReference().getSku())) {
            LOGGER.log(Level.SEVERE, "Missing Image Reference information when trying to add purchase plan to ARM template");
            return false;
        }
        return true;
    }

    private GalleryImageVersion getGalleryImageLatestVersion(String galleryResourceGroup, String galleryName,
                                                             String galleryImageDefinition, AzureResourceManager client) throws AzureCloudException {

        PagedIterable<GalleryImageVersion> galleryImageVersions = client.galleryImageVersions().listByGalleryImage(galleryResourceGroup, galleryName, galleryImageDefinition);
        GalleryImageVersion latestVersion = null;
        for (GalleryImageVersion galleryImageVersion : galleryImageVersions) {
            if (latestVersion == null) {
                latestVersion = galleryImageVersion;
                continue;
            }

            OffsetDateTime currentPublishedDate = latestVersion.publishingProfile().publishedDate();
            if (galleryImageVersion.publishingProfile().publishedDate().compareTo(currentPublishedDate) > 0) {
                latestVersion = galleryImageVersion;
            }
        }
        return latestVersion;
    }

    private static void putVariable(JsonNode template, String name, String value) {
        ((ObjectNode) template.get("variables")).put(name, value);
    }

    private static void putParameter(ObjectNode template, String name, String value) {
        ObjectNode objectNode = MAPPER.createObjectNode();
        objectNode.put("value", value);

        template.set(name, objectNode);
    }

    private static void defineParameter(JsonNode template, String name, String value) {
        ObjectNode objectNode = MAPPER.createObjectNode();
        objectNode.put("type", value);

        ((ObjectNode) template.get("parameters")).set(name, objectNode);
    }


    private static void putVariableIfNotBlank(JsonNode template, String name, String value) {
        if (StringUtils.isNotBlank(value)) {
            putVariable(template, name, value);
        }
    }

    private static void copyVariable(JsonNode template, Map<String, Object> properties, String name) {
        putVariable(template, name, (String) properties.get(name));
    }

    private static void copyVariableIfNotBlank(JsonNode template, Map<String, Object> properties, String name) {
        putVariableIfNotBlank(template, name, (String) properties.get(name));
    }

    private static void addPublicIPResourceNode(
            JsonNode template,
            List<AzureTagPair> tags,
            List<String> availabilityZones) throws IOException {

        final String ipName = "variables('vmName'), copyIndex(), 'IPName'";
        try (InputStream fragmentStream =
                     AzureVMManagementServiceDelegate.class.getResourceAsStream(PUBLIC_IP_FRAGMENT_FILENAME)) {

            final ObjectNode publicIPFragment = (ObjectNode) MAPPER.readTree(fragmentStream);
            if (!availabilityZones.isEmpty()) {
                ArrayNode zones = MAPPER.createArrayNode();
                for (String zone : availabilityZones) {
                    zones.add(zone);
                }
                publicIPFragment.set("zones", zones);
            }

            injectCustomTag(publicIPFragment, tags);
            // Add the virtual network fragment
            ((ArrayNode) template.get("resources")).add(publicIPFragment);

            // Because we created/updated this in the template, we need to add the appropriate
            // dependsOn node to the networkInterface and the ipConfigurations properties
            // "[concat('Microsoft.Network/publicIPAddresses/', variables('vmName'), copyIndex(), 'IPName')]"
            // Find the network interfaces node
            ArrayNode resourcesNodes = (ArrayNode) template.get("resources");
            Iterator<JsonNode> resourcesNodesIter = resourcesNodes.elements();
            while (resourcesNodesIter.hasNext()) {
                JsonNode resourcesNode = resourcesNodesIter.next();
                JsonNode typeNode = resourcesNode.get("type");
                if (typeNode == null || !typeNode.asText().equals("Microsoft.Network/networkInterfaces")) {
                    continue;
                }
                // Find the dependsOn node
                ArrayNode dependsOnNode = (ArrayNode) resourcesNode.get("dependsOn");
                // Add to the depends on node.
                dependsOnNode.add("[concat('Microsoft.Network/publicIPAddresses/'," + ipName + ")]");

                //Find the ipConfigurations/ipconfig1 node
                ArrayNode ipConfigurationsNode =
                        (ArrayNode) resourcesNode.get("properties").get("ipConfigurations");
                Iterator<JsonNode> ipConfigNodeIter = ipConfigurationsNode.elements();
                while (ipConfigNodeIter.hasNext()) {
                    JsonNode ipConfigNode = ipConfigNodeIter.next();
                    JsonNode nameNode = ipConfigNode.get("name");
                    if (nameNode == null || !nameNode.asText().equals("ipconfig1")) {
                        continue;
                    }
                    //find the properties node
                    ObjectNode propertiesNode = (ObjectNode) ipConfigNode.get("properties");
                    //add the publicIPAddress node
                    ObjectNode publicIPIdNode = MAPPER.createObjectNode();
                    publicIPIdNode.put("id", "[resourceId('Microsoft.Network/publicIPAddresses', concat("
                            + ipName
                            + "))]");
                    ObjectNode ipAddressPropertiesNode = MAPPER.createObjectNode();
                    ipAddressPropertiesNode.put("deleteOption", "Delete");

                    publicIPIdNode.set("properties", ipAddressPropertiesNode);
                    propertiesNode.set("publicIPAddress", publicIPIdNode);
                    break;
                }
                break;
            }
        }
    }

    private static void addNSGNode(
            JsonNode template,
            String nsgName) {

        ((ObjectNode) template.get("variables")).put("nsgName", nsgName);

        ArrayNode resourcesNodes = (ArrayNode) template.get("resources");
        Iterator<JsonNode> resourcesNodesIter = resourcesNodes.elements();
        while (resourcesNodesIter.hasNext()) {
            JsonNode resourcesNode = resourcesNodesIter.next();
            JsonNode typeNode = resourcesNode.get("type");
            if (typeNode == null || !typeNode.asText().equals("Microsoft.Network/networkInterfaces")) {
                continue;
            }

            ObjectNode nsgNode = MAPPER.createObjectNode();
            nsgNode.put(
                    "id",
                    "[resourceId('Microsoft.Network/networkSecurityGroups', variables('nsgName'))]"
            );

            // Find the properties node
            // We will attach the provided NSG and not check if it's valid because that's done in the verification step
            ObjectNode propertiesNode = (ObjectNode) resourcesNode.get("properties");
            propertiesNode.set("networkSecurityGroup", nsgNode);
            break;
        }
    }

    private static void addDefaultVNetResourceNode(
            JsonNode template,
            String resourceGroupName,
            List<AzureTagPair> tags) throws IOException {
        InputStream fragmentStream = null;
        try {
            // Add the definition of the vnet and subnet into the template
            final String virtualNetworkName = Constants.DEFAULT_VNET_NAME;
            final String subnetName = Constants.DEFAULT_SUBNET_NAME;
            ((ObjectNode) template.get("variables")).put("virtualNetworkName", virtualNetworkName);
            ((ObjectNode) template.get("variables")).put(
                    "virtualNetworkResourceGroupName", resourceGroupName);
            ((ObjectNode) template.get("variables")).put("subnetName", subnetName);

            // Read the vnet fragment
            fragmentStream = AzureVMManagementServiceDelegate.class.getResourceAsStream(
                    VIRTUAL_NETWORK_TEMPLATE_FRAGMENT_FILENAME);

            final JsonNode virtualNetworkFragment = MAPPER.readTree(fragmentStream);
            injectCustomTag(virtualNetworkFragment, tags);
            // Add the virtual network fragment
            ((ArrayNode) template.get("resources")).add(virtualNetworkFragment);

            // Because we created/updated this in the template, we need to add the appropriate
            // dependsOn node to the networkInterface
            // Microsoft.Network/virtualNetworks/<vnet name>
            // Find the network interfaces node
            ArrayNode resourcesNodes = (ArrayNode) template.get("resources");
            Iterator<JsonNode> resourcesNodesIter = resourcesNodes.elements();
            while (resourcesNodesIter.hasNext()) {
                JsonNode resourcesNode = resourcesNodesIter.next();
                JsonNode typeNode = resourcesNode.get("type");
                if (typeNode == null || !typeNode.asText().equals("Microsoft.Network/networkInterfaces")) {
                    continue;
                }
                // Find the dependsOn node
                ArrayNode dependsOnNode = (ArrayNode) resourcesNode.get("dependsOn");
                // Add to the depends on node.
                dependsOnNode.add("[concat('Microsoft.Network/virtualNetworks/', variables('virtualNetworkName'))]");
                break;
            }
        } finally {
            if (fragmentStream != null) {
                fragmentStream.close();
            }
        }
    }

    private static void addWindowsConfiguration(JsonNode template) {
        ObjectNode windowsConfiguration = MAPPER.createObjectNode();
        windowsConfiguration.put("enableAutomaticUpdates", false);
        ObjectNode patchSettings = MAPPER.createObjectNode();
        patchSettings.put("patchMode", "Manual");
        windowsConfiguration.set("patchSettings", patchSettings);

        ArrayNode resources = (ArrayNode) template.get("resources");
        for (JsonNode resource : resources) {
            String type = resource.get("type").asText();
            if (type.contains("virtualMachine")) {
                ObjectNode properties = (ObjectNode) resource.get("properties");
                ObjectNode osProfile = (ObjectNode) properties.get("osProfile");
                osProfile.replace("windowsConfiguration", windowsConfiguration);
                return;
            }
        }
    }

    /**
     * Logs the VM on automatically as the admin user. If an auto-logon script is set, it is passed as custom data,
     * which Windows saves to C:\AzureData\CustomData.bin, and run at first logon with the same arguments as the
     * init script: Jenkins URL, agent name and secret.
     */
    static void addAutoLogonConfiguration(JsonNode template, ObjectNode parameters, String username, String password,
                                          String autoLogonScript, String jenkinsUrl, List<String> agentSecrets) {
        // Windows expects the password with "Password" appended, UTF-16LE and base64 encoded
        String encodedPassword = Base64.getEncoder()
                .encodeToString((password + "Password").getBytes(StandardCharsets.UTF_16LE));
        defineParameter(template, "windowsAutoLogonContent", "secureString");
        putParameter(parameters, "windowsAutoLogonContent", "<AutoLogon><Password><Value>" + encodedPassword
                + "</Value><PlainText>false</PlainText></Password><Enabled>true</Enabled>"
                + "<LogonCount>999</LogonCount><Username>" + Util.xmlEscape(username) + "</Username></AutoLogon>");

        ArrayNode resources = (ArrayNode) template.get("resources");
        for (JsonNode resource : resources) {
            String type = resource.get("type").asText();
            if (type.contains("virtualMachine")) {
                ObjectNode osProfile = (ObjectNode) resource.get("properties").get("osProfile");
                ArrayNode unattendContent = osProfile.withObjectProperty("windowsConfiguration")
                        .putArray("additionalUnattendContent");
                unattendContent.addObject()
                        .put("passName", "OobeSystem")
                        .put("componentName", "Microsoft-Windows-Shell-Setup")
                        .put("settingName", "AutoLogon")
                        .put("content", "[parameters('windowsAutoLogonContent')]");

                if (StringUtils.isNotBlank(autoLogonScript)) {
                    // The BOM makes Windows PowerShell read the script as UTF-8
                    osProfile.put("customData", Base64.getEncoder()
                            .encodeToString(("\uFEFF" + autoLogonScript).getBytes(StandardCharsets.UTF_8)));
                    putVariable(template, "autoLogonJenkinsServerURL", Util.xmlEscape(jenkinsUrl));
                    defineParameter(template, "autoLogonAgentSecrets", "secureObject");
                    ArrayNode secrets = parameters.putObject("autoLogonAgentSecrets").putObject("value")
                            .putArray("secrets");
                    agentSecrets.forEach(secrets::add);
                    // Copies the script out of custom data and starts it minimized, so it doesn't block the logon
                    String firstLogonCommands = """
                            [concat('<FirstLogonCommands><SynchronousCommand><CommandLine>\
                            cmd.exe /c copy /y C:\\AzureData\\CustomData.bin %PUBLIC%\\jenkins-autologon.ps1\
                             &amp;&amp; start "Jenkins agent" /min powershell.exe -NoProfile\
                             -ExecutionPolicy Bypass -File %PUBLIC%\\jenkins-autologon.ps1\
                             "', variables('autoLogonJenkinsServerURL'), '" ', variables('vmName'), copyIndex(),\
                             ' ', parameters('autoLogonAgentSecrets').secrets[copyIndex()], '\
                            </CommandLine><Description>Run Jenkins auto-logon script</Description>\
                            <Order>1</Order></SynchronousCommand></FirstLogonCommands>')]""";
                    unattendContent.addObject()
                            .put("passName", "OobeSystem")
                            .put("componentName", "Microsoft-Windows-Shell-Setup")
                            .put("settingName", "FirstLogonCommands")
                            .put("content", firstLogonCommands);
                }
                return;
            }
        }
    }


    /**
     * Uploads the custom script for a template to blob storage.
     *
     * @param template         Template containing script to upload
     * @param targetScriptName Script to upload
     * @param initScript       Specify initScript
     * @return URI of script
     * @throws AzureCloudException when uploading to blob storage fails
     */
    public String uploadCustomScript(
            AzureVMAgentTemplate template,
            String targetScriptName,
            String initScript) throws AzureCloudException {
        String localInitScript = initScript != null ? initScript : "";
        String targetStorageAccount = template.getStorageAccountName();
        String targetStorageAccountType = template.getStorageAccountType();
        String resourceGroupName = template.getResourceGroupName();
        String resourceGroupReferenceType = template.getResourceGroupReferenceType();
        String location = template.getLocation();
        List<AzureTagPair> tags = concat(template.retrieveAzureCloudReference().getCloudTags(), template.getTags());

        //make sure the resource group and storage account exist
        try {
            if (Constants.RESOURCE_GROUP_REFERENCE_TYPE_NEW.equals(resourceGroupReferenceType)) {
                AzureVMCloud azureVMCloud = template.retrieveAzureCloudReference();
                createAzureResourceGroup(azureClient, location, resourceGroupName, azureVMCloud.getCloudName(), tags);
            }

            createStorageAccount(
                    azureClient, targetStorageAccountType, targetStorageAccount, location, resourceGroupName,
                    template.getTemplateName(), tags
            );
        } catch (Exception e) {
            LOGGER.log(Level.SEVERE, "Got exception when checking the storage account for custom scripts", e);
        }

        int scriptLength = 0;
        try {
            BlobContainerClient container = getCloudBlobContainer(
                    azureClient, resourceGroupName, targetStorageAccount, Constants.CONFIG_CONTAINER_NAME,
                    template.retrieveAzureCloudReference().getAzureCredentialsId(),
                    template.isUseEntraIdForStorageAccount());
            BlobClient blob = container.getBlobClient(targetScriptName);
            scriptLength = localInitScript.getBytes(StandardCharsets.UTF_8).length;
            blob.upload(BinaryData.fromString(localInitScript).toStream(), scriptLength, true);
            return blob.getBlobUrl();
        } catch (Exception e) {
            throw AzureCloudException.create(
                    String.format("Failed to create Page Blob with script's length: %d", scriptLength), e);
        }
    }

    public String uploadCustomScript(
            AzureVMAgentTemplate template,
            String targetScriptName) throws AzureCloudException {
        return uploadCustomScript(template, targetScriptName, template.getInitScript());
    }

    /**
     * Sets properties of virtual machine like IP and ssh port.
     *
     */
    public void setVirtualMachineDetails(
            AzureVMAgent azureAgent, AzureVMAgentTemplate template) throws AzureCloudException {

        VirtualMachine vm =
                azureClient.virtualMachines().getByResourceGroup(template.getResourceGroupName(), azureAgent.getNodeName());

        // Getting the first virtual IP
        final PublicIpAddress publicIP = vm.getPrimaryPublicIPAddress();
        String publicIPStr = "";
        String privateIP = vm.getPrimaryNetworkInterface().primaryPrivateIP();
        String fqdn;
        if (publicIP == null || template.getUsePrivateIP()) {
            fqdn = privateIP;
            LOGGER.log(Level.INFO, "The Azure agent doesn't have a public IP or usePrivateIP is set. Will use the private IP");
        } else {
            fqdn = publicIP.fqdn();
            publicIPStr = publicIP.ipAddress();
        }
        azureAgent.setPublicDNSName(fqdn);
        azureAgent.setSshPort(Constants.DEFAULT_SSH_PORT);
        azureAgent.setPublicIP(publicIPStr);
        azureAgent.setPrivateIP(privateIP);

        LOGGER.log(Level.FINE, "Azure agent details:\n"
                        + "nodeName={0}\n"
                        + "adminUserName={1}\n"
                        + "shutdownOnIdle={2}\n"
                        + "retentionTimeInMin={3}\n"
                        + "labels={4}",
                new Object[]{azureAgent.getNodeName(), azureAgent.getVMCredentialsId(), azureAgent.isShutdownOnIdle(),
                        azureAgent.getRetentionTimeInMin(), azureAgent.getLabelString()});
    }

    public void attachPublicIP(AzureVMAgent azureAgent, AzureVMAgentTemplate template)
            throws AzureCloudException {

        VirtualMachine vm;
        try {
            vm = azureClient.virtualMachines().getByResourceGroup(template.getResourceGroupName(), azureAgent.getNodeName());
        } catch (Exception e) {
            throw AzureCloudException.create(e);
        }

        LOGGER.log(Level.INFO, "Trying to attach a public IP to the agent {0}", azureAgent.getNodeName());
        if (vm != null) {
            //check if the VM already has a public IP
            if (vm.getPrimaryPublicIPAddress() == null) {
                try {
                    vm.getPrimaryNetworkInterface()
                            .update()
                            .withNewPrimaryPublicIPAddress(
                                    azureClient.publicIpAddresses()
                                            .define(azureAgent.getNodeName() + "IPName")
                                            .withRegion(template.getLocation())
                                            .withExistingResourceGroup(template.getResourceGroupName())
                                            .withLeafDomainLabel(azureAgent.getNodeName())
                            ).apply();
                } catch (Exception e) {
                    throw AzureCloudException.create(e);
                }

                setVirtualMachineDetails(azureAgent, template);
            } else {
                LOGGER.log(Level.INFO, "Agent {0} already has a public IP", azureAgent.getNodeName());
            }
        } else {
            LOGGER.log(Level.WARNING, "Could not find agent {0} in Azure", azureAgent.getNodeName());
        }
    }

    /**
     * Determines whether a virtual machine exists.
     *
     * @param vmName            Name of the VM.
     * @param resourceGroupName Resource group of the VM.
     * @return If the virtual machine exists
     * @throws AzureCloudException if Azure could not be asked, rather than saying it doesn't exist
     */
    boolean virtualMachineExists(
            String vmName,
            String resourceGroupName) throws AzureCloudException {
        LOGGER.log(Level.INFO, "Checking VM exists for {0}", vmName);

        try {
            azureClient.virtualMachines().getByResourceGroup(resourceGroupName, vmName);
        } catch (ManagementException e) {
            if (e.getResponse().getStatusCode() == 404) {
                LOGGER.log(Level.INFO, "{0} doesn't exist", vmName);
                return false;
            }
            throw e;
        } catch (Exception e) {
            throw AzureCloudException.create(e);
        }

        LOGGER.log(Level.FINE, "{0} exists", vmName);
        return true;
    }

    /**
     * Determines whether a given agent exists.
     *
     * @param agent to check
     * @return True if the agent exists, false otherwise
     */
    public static boolean virtualMachineExists(AzureVMAgent agent) {
        try {
            AzureVMManagementServiceDelegate delegate = agent.getServiceDelegate();
            if (delegate != null) {
                return delegate.virtualMachineExists(agent.getNodeName(), agent.getResourceGroupName());
            } else {
                return false;
            }
        } catch (AzureCloudException e) {
            LOGGER.log(Level.WARNING, "Error while determining whether vm exists", e);
            return false;
        }
    }

    /**
     * Creates Azure agent object with necessary info.
     *
     */
    public AzureVMAgent parseResponse(
            ProvisioningActivity.Id id,
            String vmname,
            String deploymentName,
            AzureVMAgentTemplate template,
            OperatingSystemTypes osType) throws AzureCloudException {

        try {
            LOGGER.log(Level.INFO, "Deployment response: \n"
                            + "\tfound agent {0}\n"
                            + "\tOS type {1}\n"
                            + "\tnumber of executors {2}",
                    new Object[]{vmname, osType, template.getNoOfParallelJobs()});

            AzureVMCloud azureCloud = template.retrieveAzureCloudReference();

            Map<String, Object> properties = AzureVMAgentTemplate.getTemplateProperties(template);

            VirtualMachine vm =
                    azureClient.virtualMachines().getByResourceGroup(template.getResourceGroupName(), vmname);

            final PublicIpAddress publicIP = vm.getPrimaryPublicIPAddress();
            String privateIP = vm.getPrimaryNetworkInterface().primaryPrivateIP();
            String fqdn;
            if (publicIP == null) {
                fqdn = privateIP;
            } else {
                fqdn = publicIP.fqdn();
            }

            return new AzureVMAgent(
                    id,
                    vmname,
                    template.getTemplateName(),
                    template.getTemplateDesc(),
                    osType,
                    Util.fixNull(template.getAgentWorkspace()),
                    (int) properties.get("noOfParallelJobs"),
                    template.getUsageMode(),
                    template.getLabels(),
                    template.retrieveAzureCloudReference().getDisplayName(),
                    template.getCredentialsId(),
                    null,
                    null,
                    template.getAdvancedImageInside().getSshConfig(),
                    (String) properties.get("jvmOptions"),
                    template.isShutdownOnIdle(),
                    false,
                    deploymentName,
                    template.getRetentionStrategy(),
                    (String) properties.get("initScript"),
                    (String) properties.get("terminateScript"),
                    azureCloud.getAzureCredentialsId(),
                    (String) properties.get("agentLaunchMethod"),
                    CleanUpAction.DEFAULT,
                    null,
                    template.getResourceGroupName(),
                    (Boolean) properties.get("executeInitScriptAsRoot"),
                    (Boolean) properties.get("doNotUseMachineIfInitFails"),
                    (Boolean) properties.get("enableMSI"),
                    (Boolean) properties.get("enableUAMI"),
                    (Boolean) properties.get("ephemeralOSDisk"),
                    (Boolean) properties.get("encryptionAtHost"),
                    (String) properties.get("uamiID"),
                    template,
                    fqdn,
                    template.getJavaPath(),
                    template.getRemotingOptions(),
                    (Boolean) properties.get("disableWindowsUpdates"));
        } catch (FormException | IOException e) {
            throw AzureCloudException.create("Exception occurred while creating agent object", e);
        }
    }

    /**
     * Gets a map of available locations mapping display name -> name (usable in
     * template).
     *
     */
    private static Set<String> getAvailableLocationsStandard() {
        final Set<String> locations = new HashSet<>();
        locations.add("UK South");
        locations.add("UK West");
        locations.add("East US");
        locations.add("West US");
        locations.add("South Central US");
        locations.add("Central US");
        locations.add("North Central US");
        locations.add("North Europe");
        locations.add("West Europe");
        locations.add("Southeast Asia");
        locations.add("East Asia");
        locations.add("Japan West");
        locations.add("Japan East");
        locations.add("Brazil South");
        locations.add("Australia Southeast");
        locations.add("Australia East");
        locations.add("Central India");
        locations.add("South India");
        locations.add("West India");
        return locations;
    }

    private static Set<String> getAvailableLocationsChina() {
        final Set<String> locations = new HashSet<>();
        locations.add("China North");
        locations.add("China East");
        return locations;
    }

    /**
     * Creates a map containing location -> vm role size list. This is hard
     * coded and should be removed eventually once a transition to the 1.0.0 SDK
     * is made
     * <p>
     * TODO: load SKU size from Azure dynamically
     *
     * @return New map
     */
    private static Map<String, List<String>> getAvailableRoleSizes() {
        final Map<String, List<String>> sizes = new HashMap<>();
        sizes.put("East US", Arrays.asList(
                "A10", "A11", "A5", "A6", "A7", "A8", "A9",
                "Basic_A0", "Basic_A1", "Basic_A2", "Basic_A3", "Basic_A4",
                "Standard_A4", "Standard_A0", "Standard_A3", "Standard_A2", "Standard_A1", "Standard_D1",
                "Standard_D1_v2", "Standard_D11", "Standard_D11_v2", "Standard_D12", "Standard_D12_v2",
                "Standard_D13", "Standard_D13_v2", "Standard_D14", "Standard_D14_v2",
                "Standard_D2", "Standard_D2_v2", "Standard_D3", "Standard_D3_v2",
                "Standard_D4", "Standard_D4_v2", "Standard_D5_v2",
                "Standard_DS1", "Standard_DS1_v2", "Standard_DS11", "Standard_DS11_v2",
                "Standard_DS12", "Standard_DS12_v2", "Standard_DS13", "Standard_DS13_v2",
                "Standard_DS14", "Standard_DS14_v2", "Standard_DS2", "Standard_DS2_v2",
                "Standard_DS3", "Standard_DS3_v2", "Standard_DS4", "Standard_DS4_v2",
                "Standard_DS5_v2", "Standard_F1", "Standard_F16", "Standard_F16s",
                "Standard_F1s", "Standard_F2", "Standard_F2s", "Standard_F4",
                "Standard_F4s", "Standard_F8", "Standard_F8s"));
        sizes.put("West US", Arrays.asList(
                "A10", "A11", "A5", "A6", "A7", "A8", "A9",
                "Basic_A0", "Basic_A1", "Basic_A2", "Basic_A3", "Basic_A4",
                "Standard_A4", "Standard_A0", "Standard_A3", "Standard_A2", "Standard_A1",
                "Standard_D1", "Standard_D1_v2", "Standard_D11", "Standard_D11_v2",
                "Standard_D12", "Standard_D12_v2", "Standard_D13", "Standard_D13_v2",
                "Standard_D14", "Standard_D14_v2", "Standard_D2", "Standard_D2_v2",
                "Standard_D3", "Standard_D3_v2", "Standard_D4", "Standard_D4_v2",
                "Standard_D5_v2", "Standard_DS1", "Standard_DS1_v2", "Standard_DS11", "Standard_DS11_v2",
                "Standard_DS12", "Standard_DS12_v2", "Standard_DS13", "Standard_DS13_v2",
                "Standard_DS14", "Standard_DS14_v2", "Standard_DS2", "Standard_DS2_v2",
                "Standard_DS3", "Standard_DS3_v2", "Standard_DS4", "Standard_DS4_v2", "Standard_DS5_v2",
                "Standard_F1", "Standard_F16", "Standard_F16s", "Standard_F1s", "Standard_F2", "Standard_F2s",
                "Standard_F4", "Standard_F4s", "Standard_F8", "Standard_F8s",
                "Standard_G1", "Standard_G2", "Standard_G3", "Standard_G4", "Standard_G5",
                "Standard_GS1", "Standard_GS2", "Standard_GS3", "Standard_GS4", "Standard_GS5"));
        sizes.put("South Central US", Arrays.asList(
                "A10", "A11", "A5", "A6", "A7", "A8", "A9",
                "Basic_A0", "Basic_A1", "Basic_A2", "Basic_A3", "Basic_A4",
                "Standard_A4", "Standard_A0", "Standard_A3", "Standard_A2", "Standard_A1",
                "Standard_D1", "Standard_D1_v2", "Standard_D11", "Standard_D11_v2",
                "Standard_D12", "Standard_D12_v2", "Standard_D13", "Standard_D13_v2",
                "Standard_D14", "Standard_D14_v2", "Standard_D2", "Standard_D2_v2",
                "Standard_D3", "Standard_D3_v2", "Standard_D4", "Standard_D4_v2", "Standard_D5_v2",
                "Standard_DS1", "Standard_DS1_v2", "Standard_DS11", "Standard_DS11_v2",
                "Standard_DS12", "Standard_DS12_v2", "Standard_DS13", "Standard_DS13_v2",
                "Standard_DS14", "Standard_DS14_v2", "Standard_DS2", "Standard_DS2_v2",
                "Standard_DS3", "Standard_DS3_v2", "Standard_DS4", "Standard_DS4_v2",
                "Standard_DS5_v2", "Standard_F1", "Standard_F16", "Standard_F16s",
                "Standard_F1s", "Standard_F2", "Standard_F2s", "Standard_F4", "Standard_F4s",
                "Standard_F8", "Standard_F8s"));
        sizes.put("Central US", Arrays.asList(
                "A5", "A6", "A7", "Basic_A0", "Basic_A1", "Basic_A2", "Basic_A3", "Basic_A4",
                "Standard_A4", "Standard_A0", "Standard_A3", "Standard_A2", "Standard_A1",
                "Standard_D1", "Standard_D1_v2", "Standard_D11", "Standard_D11_v2",
                "Standard_D12", "Standard_D12_v2", "Standard_D13", "Standard_D13_v2",
                "Standard_D14", "Standard_D14_v2", "Standard_D2", "Standard_D2_v2", "Standard_D3", "Standard_D3_v2",
                "Standard_D4", "Standard_D4_v2", "Standard_D5_v2", "Standard_DS1", "Standard_DS1_v2",
                "Standard_DS11", "Standard_DS11_v2", "Standard_DS12", "Standard_DS12_v2",
                "Standard_DS13", "Standard_DS13_v2", "Standard_DS14", "Standard_DS14_v2",
                "Standard_DS2", "Standard_DS2_v2", "Standard_DS3", "Standard_DS3_v2", "Standard_DS4", "Standard_DS4_v2",
                "Standard_DS5_v2", "Standard_F1", "Standard_F16", "Standard_F16s",
                "Standard_F1s", "Standard_F2", "Standard_F2s", "Standard_F4", "Standard_F4s",
                "Standard_F8", "Standard_F8s"));
        sizes.put("North Central US", Arrays.asList(
                "A10", "A11", "A5", "A6", "A7", "A8", "A9",
                "Basic_A0", "Basic_A1", "Basic_A2", "Basic_A3", "Basic_A4",
                "Standard_A4", "Standard_A0", "Standard_A3", "Standard_A2", "Standard_A1",
                "Standard_D1", "Standard_D1_v2", "Standard_D11", "Standard_D11_v2", "Standard_D12", "Standard_D12_v2",
                "Standard_D13", "Standard_D13_v2", "Standard_D14", "Standard_D14_v2", "Standard_D2", "Standard_D2_v2",
                "Standard_D3", "Standard_D3_v2", "Standard_D4", "Standard_D4_v2", "Standard_D5_v2",
                "Standard_DS1_v2", "Standard_DS11_v2", "Standard_DS12_v2", "Standard_DS13_v2", "Standard_DS14_v2",
                "Standard_DS2_v2", "Standard_DS3_v2", "Standard_DS4_v2", "Standard_DS5_v2",
                "Standard_F1", "Standard_F16", "Standard_F16s", "Standard_F1s", "Standard_F2", "Standard_F2s",
                "Standard_F4", "Standard_F4s", "Standard_F8", "Standard_F8s"));
        sizes.put("East US 2", Arrays.asList(
                "A5", "A6", "A7", "Basic_A0", "Basic_A1", "Basic_A2", "Basic_A3", "Basic_A4",
                "Standard_A4", "Standard_A0", "Standard_A3", "Standard_A2", "Standard_A1",
                "Standard_D1", "Standard_D1_v2", "Standard_D11", "Standard_D11_v2", "Standard_D12", "Standard_D12_v2",
                "Standard_D13", "Standard_D13_v2", "Standard_D14", "Standard_D14_v2", "Standard_D2", "Standard_D2_v2",
                "Standard_D3", "Standard_D3_v2", "Standard_D4", "Standard_D4_v2", "Standard_D5_v2",
                "Standard_DS1", "Standard_DS1_v2", "Standard_DS11", "Standard_DS11_v2",
                "Standard_DS12", "Standard_DS12_v2", "Standard_DS13", "Standard_DS13_v2",
                "Standard_DS14", "Standard_DS14_v2", "Standard_DS2", "Standard_DS2_v2",
                "Standard_DS3", "Standard_DS3_v2", "Standard_DS4", "Standard_DS4_v2", "Standard_DS5_v2",
                "Standard_F1", "Standard_F16", "Standard_F16s", "Standard_F1s", "Standard_F2", "Standard_F2s",
                "Standard_F4", "Standard_F4s", "Standard_F8", "Standard_F8s", "Standard_G1", "Standard_G2",
                "Standard_G3", "Standard_G4", "Standard_G5", "Standard_GS1", "Standard_GS2",
                "Standard_GS3", "Standard_GS4", "Standard_GS5"));
        sizes.put("North Europe", Arrays.asList(
                "A10", "A11", "A5", "A6", "A7", "A8", "A9",
                "Basic_A0", "Basic_A1", "Basic_A2", "Basic_A3", "Basic_A4",
                "Standard_A4", "Standard_A0", "Standard_A3", "Standard_A2", "Standard_A1",
                "Standard_D1", "Standard_D1_v2", "Standard_D11", "Standard_D11_v2", "Standard_D12", "Standard_D12_v2",
                "Standard_D13", "Standard_D13_v2", "Standard_D14", "Standard_D14_v2", "Standard_D2", "Standard_D2_v2",
                "Standard_D3", "Standard_D3_v2", "Standard_D4", "Standard_D4_v2", "Standard_D5_v2",
                "Standard_DS1", "Standard_DS1_v2", "Standard_DS11", "Standard_DS11_v2",
                "Standard_DS12", "Standard_DS12_v2", "Standard_DS13", "Standard_DS13_v2",
                "Standard_DS14", "Standard_DS14_v2", "Standard_DS2", "Standard_DS2_v2",
                "Standard_DS3", "Standard_DS3_v2", "Standard_DS4", "Standard_DS4_v2", "Standard_DS5_v2",
                "Standard_F1", "Standard_F16", "Standard_F16s", "Standard_F1s", "Standard_F2", "Standard_F2s",
                "Standard_F4", "Standard_F4s", "Standard_F8", "Standard_F8s"));
        sizes.put("West Europe", Arrays.asList(
                "A10", "A11", "A5", "A6", "A7", "A8", "A9",
                "Basic_A0", "Basic_A1", "Basic_A2", "Basic_A3", "Basic_A4",
                "Standard_A4", "Standard_A0", "Standard_A3", "Standard_A2", "Standard_A1",
                "Standard_D1", "Standard_D1_v2", "Standard_D11", "Standard_D11_v2", "Standard_D12", "Standard_D12_v2",
                "Standard_D13", "Standard_D13_v2", "Standard_D14", "Standard_D14_v2", "Standard_D2", "Standard_D2_v2",
                "Standard_D3", "Standard_D3_v2", "Standard_D4", "Standard_D4_v2", "Standard_D5_v2",
                "Standard_DS1", "Standard_DS1_v2", "Standard_DS11", "Standard_DS11_v2",
                "Standard_DS12", "Standard_DS12_v2", "Standard_DS13", "Standard_DS13_v2",
                "Standard_DS14", "Standard_DS14_v2", "Standard_DS2", "Standard_DS2_v2",
                "Standard_DS3", "Standard_DS3_v2", "Standard_DS4", "Standard_DS4_v2", "Standard_DS5_v2",
                "Standard_F1", "Standard_F16", "Standard_F16s", "Standard_F1s", "Standard_F2", "Standard_F2s",
                "Standard_F4", "Standard_F4s", "Standard_F8", "Standard_F8s", "Standard_G1", "Standard_G2",
                "Standard_G3", "Standard_G4", "Standard_G5", "Standard_GS1", "Standard_GS2", "Standard_GS3",
                "Standard_GS4", "Standard_GS5"));
        sizes.put("Southeast Asia", Arrays.asList(
                "A5", "A6", "A7", "Basic_A0", "Basic_A1", "Basic_A2", "Basic_A3", "Basic_A4",
                "Standard_A4", "Standard_A0", "Standard_A3", "Standard_A2", "Standard_A1",
                "Standard_D1", "Standard_D1_v2", "Standard_D11", "Standard_D11_v2",
                "Standard_D12", "Standard_D12_v2", "Standard_D13", "Standard_D13_v2", "Standard_D14", "Standard_D14_v2",
                "Standard_D2", "Standard_D2_v2", "Standard_D3", "Standard_D3_v2", "Standard_D4", "Standard_D4_v2",
                "Standard_D5_v2", "Standard_DS1", "Standard_DS1_v2", "Standard_DS11", "Standard_DS11_v2",
                "Standard_DS12", "Standard_DS12_v2", "Standard_DS13", "Standard_DS13_v2",
                "Standard_DS14", "Standard_DS14_v2", "Standard_DS2", "Standard_DS2_v2",
                "Standard_DS3", "Standard_DS3_v2", "Standard_DS4", "Standard_DS4_v2", "Standard_DS5_v2",
                "Standard_F1", "Standard_F16", "Standard_F16s", "Standard_F1s", "Standard_F2", "Standard_F2s",
                "Standard_F4", "Standard_F4s", "Standard_F8", "Standard_F8s", "Standard_G1", "Standard_G2",
                "Standard_G3", "Standard_G4", "Standard_G5", "Standard_GS1", "Standard_GS2", "Standard_GS3",
                "Standard_GS4", "Standard_GS5"));
        sizes.put("East Asia", Arrays.asList(
                "A5", "A6", "A7", "Basic_A0", "Basic_A1", "Basic_A2", "Basic_A3", "Basic_A4",
                "Standard_A4", "Standard_A0", "Standard_A3", "Standard_A2", "Standard_A1",
                "Standard_D1", "Standard_D1_v2", "Standard_D11", "Standard_D11_v2", "Standard_D12", "Standard_D12_v2",
                "Standard_D13", "Standard_D13_v2", "Standard_D14", "Standard_D14_v2", "Standard_D2", "Standard_D2_v2",
                "Standard_D3", "Standard_D3_v2", "Standard_D4", "Standard_D4_v2", "Standard_D5_v2", "Standard_DS1",
                "Standard_DS11", "Standard_DS12", "Standard_DS13", "Standard_DS14", "Standard_DS2", "Standard_DS3",
                "Standard_DS4", "Standard_F1", "Standard_F16", "Standard_F2", "Standard_F4", "Standard_F8"));
        sizes.put("Japan West", Arrays.asList(
                "A5", "A6", "A7", "Basic_A0", "Basic_A1", "Basic_A2", "Basic_A3", "Basic_A4",
                "Standard_A4", "Standard_A0", "Standard_A3", "Standard_A2", "Standard_A1",
                "Standard_D1", "Standard_D1_v2", "Standard_D11", "Standard_D11_v2", "Standard_D12", "Standard_D12_v2",
                "Standard_D13", "Standard_D13_v2", "Standard_D14", "Standard_D14_v2", "Standard_D2", "Standard_D2_v2",
                "Standard_D3", "Standard_D3_v2", "Standard_D4", "Standard_D4_v2", "Standard_D5_v2",
                "Standard_DS1", "Standard_DS1_v2", "Standard_DS11", "Standard_DS11_v2",
                "Standard_DS12", "Standard_DS12_v2", "Standard_DS13", "Standard_DS13_v2",
                "Standard_DS14", "Standard_DS14_v2", "Standard_DS2", "Standard_DS2_v2",
                "Standard_DS3", "Standard_DS3_v2", "Standard_DS4", "Standard_DS4_v2", "Standard_DS5_v2",
                "Standard_F1", "Standard_F16", "Standard_F16s", "Standard_F1s", "Standard_F2", "Standard_F2s",
                "Standard_F4", "Standard_F4s", "Standard_F8", "Standard_F8s"));
        sizes.put("Japan East", Arrays.asList(
                "A10", "A11", "A5", "A6", "A7", "A8", "A9", "Basic_A0", "Basic_A1", "Basic_A2", "Basic_A3", "Basic_A4",
                "Standard_A4", "Standard_A0", "Standard_A3", "Standard_A2", "Standard_A1",
                "Standard_D1", "Standard_D1_v2", "Standard_D11", "Standard_D11_v2", "Standard_D12", "Standard_D12_v2",
                "Standard_D13", "Standard_D13_v2", "Standard_D14", "Standard_D14_v2", "Standard_D2", "Standard_D2_v2",
                "Standard_D3", "Standard_D3_v2", "Standard_D4", "Standard_D4_v2", "Standard_D5_v2",
                "Standard_DS1", "Standard_DS1_v2", "Standard_DS11", "Standard_DS11_v2",
                "Standard_DS12", "Standard_DS12_v2", "Standard_DS13", "Standard_DS13_v2",
                "Standard_DS14", "Standard_DS14_v2", "Standard_DS2", "Standard_DS2_v2",
                "Standard_DS3", "Standard_DS3_v2", "Standard_DS4", "Standard_DS4_v2", "Standard_DS5_v2",
                "Standard_F1", "Standard_F16", "Standard_F16s", "Standard_F1s", "Standard_F2", "Standard_F2s",
                "Standard_F4", "Standard_F4s", "Standard_F8", "Standard_F8s"));
        sizes.put("Brazil South", Arrays.asList(
                "A5", "A6", "A7", "Basic_A0", "Basic_A1", "Basic_A2", "Basic_A3", "Basic_A4",
                "Standard_A4", "Standard_A0", "Standard_A3", "Standard_A2", "Standard_A1",
                "Standard_D1", "Standard_D1_v2", "Standard_D11", "Standard_D11_v2", "Standard_D12", "Standard_D12_v2",
                "Standard_D13", "Standard_D13_v2", "Standard_D14", "Standard_D14_v2", "Standard_D2", "Standard_D2_v2",
                "Standard_D3", "Standard_D3_v2", "Standard_D4", "Standard_D4_v2", "Standard_D5_v2",
                "Standard_DS1_v2", "Standard_DS11_v2", "Standard_DS12_v2", "Standard_DS13_v2", "Standard_DS14_v2",
                "Standard_DS2_v2", "Standard_DS3_v2", "Standard_DS4_v2", "Standard_DS5_v2",
                "Standard_F1", "Standard_F16", "Standard_F16s", "Standard_F1s", "Standard_F2", "Standard_F2s",
                "Standard_F4", "Standard_F4s", "Standard_F8", "Standard_F8s"));
        sizes.put("Australia Southeast", Arrays.asList(
                "A5", "A6", "A7", "Basic_A0", "Basic_A1", "Basic_A2", "Basic_A3", "Basic_A4",
                "Standard_A4", "Standard_A0", "Standard_A3", "Standard_A2", "Standard_A1",
                "Standard_D1", "Standard_D1_v2", "Standard_D11", "Standard_D11_v2", "Standard_D12", "Standard_D12_v2",
                "Standard_D13", "Standard_D13_v2", "Standard_D14", "Standard_D14_v2", "Standard_D2", "Standard_D2_v2",
                "Standard_D3", "Standard_D3_v2", "Standard_D4", "Standard_D4_v2", "Standard_D5_v2",
                "Standard_DS1", "Standard_DS1_v2", "Standard_DS11", "Standard_DS11_v2",
                "Standard_DS12", "Standard_DS12_v2", "Standard_DS13", "Standard_DS13_v2",
                "Standard_DS14", "Standard_DS14_v2", "Standard_DS2", "Standard_DS2_v2",
                "Standard_DS3", "Standard_DS3_v2", "Standard_DS4", "Standard_DS4_v2", "Standard_DS5_v2",
                "Standard_F1", "Standard_F16", "Standard_F16s", "Standard_F1s", "Standard_F2", "Standard_F2s",
                "Standard_F4", "Standard_F4s", "Standard_F8", "Standard_F8s"));
        sizes.put("Australia East", Arrays.asList(
                "A5", "A6", "A7", "Basic_A0", "Basic_A1", "Basic_A2", "Basic_A3", "Basic_A4",
                "Standard_A4", "Standard_A0", "Standard_A3", "Standard_A2", "Standard_A1",
                "Standard_D1", "Standard_D1_v2", "Standard_D11", "Standard_D11_v2", "Standard_D12", "Standard_D12_v2",
                "Standard_D13", "Standard_D13_v2", "Standard_D14", "Standard_D14_v2", "Standard_D2", "Standard_D2_v2",
                "Standard_D3", "Standard_D3_v2", "Standard_D4", "Standard_D4_v2", "Standard_D5_v2",
                "Standard_DS1", "Standard_DS1_v2", "Standard_DS11", "Standard_DS11_v2",
                "Standard_DS12", "Standard_DS12_v2", "Standard_DS13", "Standard_DS13_v2",
                "Standard_DS14", "Standard_DS14_v2", "Standard_DS2", "Standard_DS2_v2",
                "Standard_DS3", "Standard_DS3_v2", "Standard_DS4", "Standard_DS4_v2", "Standard_DS5_v2",
                "Standard_F1", "Standard_F16", "Standard_F16s", "Standard_F1s", "Standard_F2", "Standard_F2s",
                "Standard_F4", "Standard_F4s", "Standard_F8", "Standard_F8s", "Standard_G1", "Standard_G2",
                "Standard_G3", "Standard_G4", "Standard_G5", "Standard_GS1", "Standard_GS2", "Standard_GS3",
                "Standard_GS4", "Standard_GS5"));
        sizes.put("Central India", Arrays.asList(
                "A5", "A6", "A7", "Basic_A0", "Basic_A1", "Basic_A2", "Basic_A3", "Basic_A4",
                "Standard_A4", "Standard_A0", "Standard_A3", "Standard_A2", "Standard_A1", "Standard_D1_v2",
                "Standard_D11_v2", "Standard_D12_v2", "Standard_D13_v2", "Standard_D14_v2", "Standard_D2_v2",
                "Standard_D3_v2", "Standard_D4_v2", "Standard_D5_v2", "Standard_DS1_v2", "Standard_DS11_v2",
                "Standard_DS12_v2", "Standard_DS13_v2", "Standard_DS14_v2", "Standard_DS2_v2", "Standard_DS3_v2",
                "Standard_DS4_v2", "Standard_DS5_v2", "Standard_F1", "Standard_F16", "Standard_F16s", "Standard_F1s",
                "Standard_F2", "Standard_F2s", "Standard_F4", "Standard_F4s", "Standard_F8", "Standard_F8s"));
        sizes.put("South India", Arrays.asList(
                "A5", "A6", "A7", "Basic_A0", "Basic_A1", "Basic_A2", "Basic_A3", "Basic_A4", "Standard_A4",
                "Standard_A0", "Standard_A3", "Standard_A2", "Standard_A1", "Standard_D1_v2", "Standard_D11_v2",
                "Standard_D12_v2", "Standard_D13_v2", "Standard_D14_v2", "Standard_D2_v2", "Standard_D3_v2",
                "Standard_D4_v2", "Standard_D5_v2", "Standard_DS1_v2", "Standard_DS11_v2", "Standard_DS12_v2",
                "Standard_DS13_v2", "Standard_DS14_v2", "Standard_DS2_v2", "Standard_DS3_v2", "Standard_DS4_v2",
                "Standard_DS5_v2", "Standard_F1", "Standard_F16", "Standard_F16s", "Standard_F1s", "Standard_F2",
                "Standard_F2s", "Standard_F4", "Standard_F4s", "Standard_F8", "Standard_F8s"));
        sizes.put("West India", Arrays.asList(
                "A5", "A6", "A7", "Basic_A0", "Basic_A1", "Basic_A2", "Basic_A3", "Basic_A4", "Standard_A4",
                "Standard_A0", "Standard_A3", "Standard_A2", "Standard_A1", "Standard_D1_v2", "Standard_D11_v2",
                "Standard_D12_v2", "Standard_D13_v2", "Standard_D14_v2", "Standard_D2_v2", "Standard_D3_v2",
                "Standard_D4_v2", "Standard_D5_v2", "Standard_F1", "Standard_F16", "Standard_F2", "Standard_F4",
                "Standard_F8"));

        // China sizes, may not be exact
        sizes.put("China North", Arrays.asList(
                "A5", "A6", "A7", "Basic_A0", "Basic_A1", "Basic_A2", "Basic_A3", "Basic_A4",
                "Standard_A4", "Standard_A0", "Standard_A3", "Standard_A2", "Standard_A1",
                "Standard_D1", "Standard_D1_v2", "Standard_D11", "Standard_D11_v2", "Standard_D12", "Standard_D12_v2",
                "Standard_D13", "Standard_D13_v2", "Standard_D14", "Standard_D14_v2", "Standard_D2", "Standard_D2_v2",
                "Standard_D3", "Standard_D3_v2", "Standard_D4", "Standard_D4_v2", "Standard_D5_v2",
                "Standard_DS1", "Standard_DS1_v2", "Standard_DS11", "Standard_DS11_v2",
                "Standard_DS12", "Standard_DS12_v2", "Standard_DS13", "Standard_DS13_v2",
                "Standard_DS14", "Standard_DS14_v2", "Standard_DS2", "Standard_DS2_v2",
                "Standard_DS3", "Standard_DS3_v2", "Standard_DS4", "Standard_DS4_v2", "Standard_DS5_v2",
                "Standard_F1", "Standard_F16", "Standard_F16s", "Standard_F1s", "Standard_F2", "Standard_F2s",
                "Standard_F4", "Standard_F4s", "Standard_F8", "Standard_F8s", "Standard_G1", "Standard_G2",
                "Standard_G3", "Standard_G4", "Standard_G5", "Standard_GS1", "Standard_GS2", "Standard_GS3",
                "Standard_GS4", "Standard_GS5"));
        sizes.put("China East", Arrays.asList(
                "A5", "A6", "A7", "Basic_A0", "Basic_A1", "Basic_A2", "Basic_A3", "Basic_A4",
                "Standard_A4", "Standard_A0", "Standard_A3", "Standard_A2", "Standard_A1",
                "Standard_D1", "Standard_D1_v2", "Standard_D11", "Standard_D11_v2", "Standard_D12", "Standard_D12_v2",
                "Standard_D13", "Standard_D13_v2", "Standard_D14", "Standard_D14_v2", "Standard_D2", "Standard_D2_v2",
                "Standard_D3", "Standard_D3_v2", "Standard_D4", "Standard_D4_v2", "Standard_D5_v2",
                "Standard_DS1", "Standard_DS11", "Standard_DS12", "Standard_DS13", "Standard_DS14",
                "Standard_DS2", "Standard_DS3", "Standard_DS4", "Standard_F1", "Standard_F16", "Standard_F2",
                "Standard_F4", "Standard_F8"));

        return sizes;
    }

    private static Map<String, Map<String, String>> getDefaultImageProperties() {
        final Map<String, Map<String, String>> imageProperties = new HashMap<>();
        imageProperties.put(Constants.WINDOWS_SERVER_2016,
                imageProperties("MicrosoftWindowsServer", "WindowsServer", "2016-Datacenter", "2016-Datacenter-with-Containers", Constants.OS_TYPE_WINDOWS));
        imageProperties.put(Constants.WINDOWS_SERVER_2019,
                imageProperties("MicrosoftWindowsServer", "WindowsServer", "2019-Datacenter", "2019-Datacenter-with-Containers", Constants.OS_TYPE_WINDOWS));
        imageProperties.put(Constants.WINDOWS_SERVER_2022,
                imageProperties("MicrosoftWindowsServer", "WindowsServer", "2022-datacenter-azure-edition-core", "2022-datacenter-azure-edition-core", Constants.OS_TYPE_WINDOWS));
        imageProperties.put(Constants.WINDOWS_SERVER_2025,
                imageProperties("MicrosoftWindowsServer", "WindowsServer", "2025-datacenter-azure-edition-core", "2025-datacenter-azure-edition-core", Constants.OS_TYPE_WINDOWS));
        imageProperties.put(Constants.UBUNTU_2204_LTS,
                imageProperties("canonical", "0001-com-ubuntu-server-jammy", "22_04-lts-gen2", "22_04-lts-gen2", Constants.OS_TYPE_LINUX));
        imageProperties.put(Constants.UBUNTU_2404_LTS,
                imageProperties("canonical", "ubuntu-24_04-lts", "server", "server", Constants.OS_TYPE_LINUX));
        imageProperties.put(Constants.UBUNTU_2604_LTS,
                imageProperties("canonical", "ubuntu-26_04-lts", "server", "server", Constants.OS_TYPE_LINUX));

        return imageProperties;
    }

    private static Map<String, String> imageProperties(
            String defaultImagePublisher,
            String offer,
            String sku,
            String dockerImageSku,
            String osType
    ) {
        Map<String, String> properties = new HashMap<>();
        properties.put(Constants.DEFAULT_IMAGE_PUBLISHER, defaultImagePublisher);
        properties.put(Constants.DEFAULT_IMAGE_OFFER, offer);
        properties.put(Constants.DEFAULT_IMAGE_SKU, sku);
        properties.put(Constants.DEFAULT_DOCKER_IMAGE_SKU, dockerImageSku);
        properties.put(Constants.DEFAULT_IMAGE_VERSION, "latest");
        properties.put(Constants.DEFAULT_OS_TYPE, osType);
        properties.put(Constants.DEFAULT_LAUNCH_METHOD, Constants.LAUNCH_METHOD_SSH);
        return properties;
    }

    private static Map<String, Map<String, String>> getPreInstalledToolsScript() {
        final Map<String, Map<String, String>> tools = new HashMap<>();
        tools.put(Constants.WINDOWS_SERVER_2016, new HashMap<>());
        tools.put(Constants.WINDOWS_SERVER_2019, new HashMap<>());
        tools.put(Constants.WINDOWS_SERVER_2022, new HashMap<>());
        tools.put(Constants.WINDOWS_SERVER_2025, new HashMap<>());
        tools.put(Constants.UBUNTU_2204_LTS, new HashMap<>());
        tools.put(Constants.UBUNTU_2404_LTS, new HashMap<>());
        tools.put(Constants.UBUNTU_2604_LTS, new HashMap<>());
        try {
            windows(Constants.WINDOWS_SERVER_2016, tools);
            windows(Constants.WINDOWS_SERVER_2019, tools);
            windows(Constants.WINDOWS_SERVER_2022, tools);
            windows(Constants.WINDOWS_SERVER_2025, tools);
            ubuntu(Constants.UBUNTU_2204_LTS, tools);
            ubuntu(Constants.UBUNTU_2404_LTS, tools);
            ubuntu(Constants.UBUNTU_2604_LTS, tools);

            return tools;
        } catch (IOException e) {
            LOGGER.log(Level.WARNING,
                    "Get pre-installed tools script {0} failed.",
                    e);
            return tools;
        }
    }

    private static void ubuntu(String imageName, Map<String, Map<String, String>> tools) throws IOException {
        tools.get(imageName).put(
                Constants.INSTALL_JAVA,
                loadScript(INSTALL_JAVA_UBUNTU_FILENAME));
        tools.get(imageName).put(
                Constants.INSTALL_MAVEN,
                loadScript(INSTALL_MAVEN_UBUNTU_FILENAME));
        tools.get(imageName).put(
                Constants.INSTALL_QEMU,
                loadScript(INSTALL_QEMU_UBUNTU_FILENAME));
        tools.get(imageName).put(
                Constants.INSTALL_GIT,
                loadScript(INSTALL_GIT_UBUNTU_FILENAME));
        tools.get(imageName).put(
                Constants.INSTALL_DOCKER,
                loadScript(INSTALL_DOCKER_UBUNTU_FILENAME));
    }

    private static void windows(String imageName, Map<String, Map<String, String>> tools) throws IOException {
        tools.get(imageName).put(
                Constants.INSTALL_JAVA,
                loadScript(INSTALL_JAVA_WINDOWS_FILENAME));
        tools.get(imageName).put(
                Constants.INSTALL_MAVEN,
                loadScript(INSTALL_MAVEN_WINDOWS_FILENAME));
        tools.get(imageName).put(
                Constants.INSTALL_QEMU,
                loadScript(INSTALL_QEMU_WINDOWS_FILENAME));                
        tools.get(imageName).put(
                Constants.INSTALL_GIT,
                loadScript(INSTALL_GIT_WINDOWS_FILENAME));
        tools.get(imageName).put(
                Constants.INSTALL_JNLP,
                loadScript(INSTALL_JNLP_WINDOWS_FILENAME));
    }

    /**
     * Gets map of Azure datacenter locations which supports Persistent VM role.
     * If it can't fetch the data then it will return a default hardcoded set
     * certificate based auth appears to be required.
     *
     * @return Set of available regions
     */
    public Set<String> getVirtualMachineLocations(String envNameOrUrl) {
        if (envNameOrUrl == null) {
            return null;
        }
        envNameOrUrl = envNameOrUrl.toLowerCase();
        try {
            return LocationCache.getLocation(azureClient, envNameOrUrl);
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Error while fetching the regions {0}. Will return default list ", e);
            if (envNameOrUrl.contains("china")) {
                return AVAILABLE_LOCATIONS_CHINA;
            }
            return AVAILABLE_LOCATIONS_STD;
        }
    }

    /**
     * Gets list of virtual machine sizes. If it can't fetch the data then it will return a default hardcoded list
     *
     * @param location Location to obtain VM sizes for
     * @return List of VM sizes
     */
    public Set<String> getVMSizes(String location) {
        if (location == null || location.isEmpty()) {
            //if the location is not available we'll just return a default list with some of the most common VM sizes
            return new TreeSet<>(DEFAULT_VM_SIZES);
        }

        return vmSizesByLocation.get(location, location1 -> {
            try {
                Set<String> ret = new TreeSet<>();
                for (VirtualMachineSize vmSize : azureClient.virtualMachines().sizes().listByRegion(location1)) {
                    ret.add(vmSize.name());
                }
                return ret;
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Error while fetching the VM sizes {0}. Will return default list", e);
                return new TreeSet<>(AVAILABLE_ROLE_SIZES.get(location1));
            }
        });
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

            if (!AzureUtil.isValidTimeOut(timeOut)) {
                    return Messages.Azure_GC_Template_Val_Profile_Err();
            }
        } catch (Exception e) {
            LOGGER.log(Level.SEVERE, "Error validating profile", e);
            return Messages.Azure_GC_Template_Val_Profile_Err();
        }
        return Constants.OP_SUCCESS;
    }

    public static class VMStatus extends ExpandableStringEnum<VMStatus> {
        public static final VMStatus PROVISIONING_OR_DEPROVISIONING = fromString(Constants.PROVISIONING_OR_DEPROVISIONING_VM_STATUS);
        public static final VMStatus UPDATING = fromString(Constants.UPDATING_VM_STATUS);

        public static final VMStatus RUNNING = fromString("PowerState/running");
        public static final VMStatus DEALLOCATING = fromString("PowerState/deallocating");
        public static final VMStatus DEALLOCATED = fromString("PowerState/deallocated");
        public static final VMStatus STARTING = fromString("PowerState/starting");
        public static final VMStatus STOPPED = fromString("PowerState/stopped");
        public static final VMStatus STOPPING = fromString("PowerState/stopping");
        public static final VMStatus UNKNOWN = fromString("PowerState/unknown");

        public static VMStatus fromString(String name) {
            return fromString(name, VMStatus.class);
        }

        public static VMStatus fromPowerState(PowerState powerState) {
            return fromString(powerState.toString(), VMStatus.class);
        }
    }

    /**
     * Gets current status of virtual machine.
     *
     * @param vmName            Virtual machine name.
     * @param resourceGroupName Resource group name.
     * @return Virtual machine status.
     */

    private VMStatus getVirtualMachineStatus(
            String vmName,
            String resourceGroupName) throws AzureCloudException {

        VirtualMachine vm;
        try {
            vm = azureClient.virtualMachines().getByResourceGroup(resourceGroupName, vmName);
        } catch (Exception e) {
            throw AzureCloudException.create(e);
        }

        final String provisioningState = vm.provisioningState();
        if (!provisioningState.equalsIgnoreCase("succeeded")) {
            if (provisioningState.equalsIgnoreCase("updating")) {
                return VMStatus.UPDATING;
            } else {
                return VMStatus.PROVISIONING_OR_DEPROVISIONING;
            }
        } else {
            return VMStatus.fromPowerState(vm.powerState());
        }
    }

    /**
     * Checks if VM is reachable and in a valid state to connect (or getting
     * ready to do so).
     *
     */
    public boolean isVMAliveOrHealthy(AzureVMAgent agent) throws AzureCloudException {
        VMStatus status = getVirtualMachineStatus(agent.getNodeName(), agent.getResourceGroupName());
        // Change to 20 minutes. It takes around 10 minutes in A0.
        final int maxRetryCount = 120;
        int currentRetryCount = 0;
        //When launching Windows via SSH, this function will be executed before extension done.
        //Thus status will be "Updating".
        while (status.equals(VMStatus.UPDATING) && currentRetryCount < maxRetryCount) {
            status = getVirtualMachineStatus(agent.getNodeName(), agent.getResourceGroupName());
            LOGGER.log(Level.FINE, "Status is Updating, wait for another 10 seconds");
            final int sleepInMills = 10 * 1000;
            try {
                Thread.sleep(sleepInMills);
            } catch (InterruptedException e) {
                // Ignore
            }
            currentRetryCount++;
        }
        LOGGER.log(Level.FINE, "Status {0}", status.toString());
        return !(VMStatus.PROVISIONING_OR_DEPROVISIONING.equals(status)
                || VMStatus.UPDATING.equals(status)
                || VMStatus.DEALLOCATING.equals(status)
                || VMStatus.STOPPED.equals(status)
                || VMStatus.DEALLOCATED.equals(status));
    }

    /**
     * Retrieves count of virtual machine in a azure subscription. This count is
     * based off of the VMs that the current credential set has access to.
     *
     * @return Total VM count
     */
    public int getVirtualMachineCount(String cloudName, String resourceGroupName) {
        final Map<String, Integer> countsByTemplate = getVirtualMachineCountsByTemplate(cloudName, resourceGroupName);
        int count = 0;
        for (Integer countForTemplate : countsByTemplate.values() ) {
            count += countForTemplate;
        }
        return count;
    }

    /**
     * Retrieves count of virtual machine in a azure subscription indexed by template name.
     *
     * @return {@link Map} of {@link String} template name to {@link Integer} count of VMs from that template.
     * @throws ManagementException if we get an Azure error that isn't 404.
     */
    @Restricted(NoExternalUse.class)
    Map<String, Integer> getVirtualMachineCountsByTemplate(final String cloudName, final String resourceGroupName) {
        final Map<String, Integer> result = new TreeMap<>();
        try {
            final PagedIterable<VirtualMachine> vms = azureClient.virtualMachines().listByResourceGroup(resourceGroupName);
            final AzureUtil.DeploymentTag deployTag = new AzureUtil.DeploymentTag();
            for (final VirtualMachine vm : vms) {
                final Map<String, String> tags = vm.tags();
                final String resourcesTag = tags.getOrDefault(Constants.AZURE_RESOURCES_TAG_NAME, null);
                final String cloudTag = tags.getOrDefault(Constants.AZURE_CLOUD_TAG_NAME, null);
                final String templateTag = tags.getOrDefault(Constants.AZURE_TEMPLATE_TAG_NAME, null);
                if (resourcesTag == null || cloudTag == null || !deployTag.isFromSameInstance(new AzureUtil.DeploymentTag(resourcesTag))) {
                    continue; // not a VM we created so don't count it
                }
                final String templateThisVmBelongsTo;
                if (!cloudTag.equals(cloudName)) {
                    continue; // not a VM from the cloud we're counting
                }
                templateThisVmBelongsTo = (templateTag == null) ? "" : templateTag;
                final Integer existingCountForThisTemplate = result.get(templateThisVmBelongsTo);
                final Integer newCountForThisTemplate = existingCountForThisTemplate == null ? 1 : (existingCountForThisTemplate + 1);
                result.put(templateThisVmBelongsTo, newCountForThisTemplate);
            }
        } catch (ManagementException e) {
            if (e.getResponse().getStatusCode() != 404) {
                throw e;
            }
            LOGGER.log(Level.SEVERE, "Failed to retrieve count of virtual machines from cloud '" + cloudName + "' resourceGroup '" + resourceGroupName + "'.", e);
            return Collections.emptyMap();
        } catch (Exception e) {
            LOGGER.log(Level.SEVERE, "Failed to retrieve count of virtual machines from cloud '" + cloudName + "' resourceGroup '" + resourceGroupName + "'.", e);
            return Collections.emptyMap();
        }
        return result;
    }

    /**
     * Shutdowns Azure virtual machine.
     *
     */
    public void shutdownVirtualMachine(AzureVMAgent agent) {
        LOGGER.log(Level.INFO, "shutdown called for {0}",
                agent.getNodeName());

        try {
            azureClient.virtualMachines()
                    .getByResourceGroup(agent.getResourceGroupName(), agent.getNodeName()).deallocate();
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Could not terminate or shutdown " + agent.getNodeName(), e);
        }
    }

    /**
     * Deletes Azure virtual machine.
     *
     */
    public static void terminateVirtualMachine(AzureVMAgent agent) throws AzureCloudException {
        AzureVMManagementServiceDelegate delegate = agent.getServiceDelegate();
        if (delegate != null) {
            delegate.terminateVirtualMachine(
                    agent.getNodeName(),
                    agent.getResourceGroupName(),
                    agent.getTemplate().isUseEntraIdForStorageAccount()
            );
        }
    }

    /**
     * Terminates a virtual machine.
     *
     * @param vmName            VM name
     * @param resourceGroupName Resource group containing the VM
     */
    public void terminateVirtualMachine(
            final String vmName,
            final String resourceGroupName,
            boolean isUseEntraIdForStorageAccount) throws AzureCloudException {
        try {
            if (virtualMachineExists(vmName, resourceGroupName)) {
                List<URI> diskUrisToRemove = new ArrayList<>();
                List<String> diskIdToRemove = new ArrayList<>();
                if (!azureClient.virtualMachines().getByResourceGroup(resourceGroupName, vmName).isManagedDiskEnabled()) {
                    // Mark OS disk for removal
                    diskUrisToRemove.add(new URI(
                            azureClient.virtualMachines()
                                    .getByResourceGroup(resourceGroupName, vmName)
                                    .osUnmanagedDiskVhdUri()));
                } else {
                    diskIdToRemove.add(azureClient.virtualMachines().getByResourceGroup(resourceGroupName, vmName).osDiskId());
                }

                // Remove the VM
                LOGGER.log(Level.INFO, "Removing virtual machine {0}", vmName);
                azureClient.virtualMachines().deleteByResourceGroup(resourceGroupName, vmName);

                // Now remove the disks
                for (URI diskUri : diskUrisToRemove) {
                    this.removeStorageBlob(diskUri, resourceGroupName, azureCredentialsId, isUseEntraIdForStorageAccount);
                }
                for (String id : diskIdToRemove) {
                    LOGGER.log(Level.INFO, "Removing managed disk with id: {0}", id);
                    azureClient.disks().deleteById(id);
                }

                //If used managed Disk with custom vhd, we need to delete the temporary image.
                if (!diskIdToRemove.isEmpty()) {
                    removeImage(azureClient, vmName, resourceGroupName);
                }
            }
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Exception while deleting VM", e);
            // Check if VM is already deleted: if VM is already deleted then just ignore exception.
            if (!Constants.ERROR_CODE_RESOURCE_NF.equalsIgnoreCase(e.getMessage())) {
                throw AzureCloudException.create(e);
            }
        }
    }

    public void removeImage(AzureResourceManager azureClient, String vmName, String resourceGroupName) {
        PagedIterable<VirtualMachineCustomImage> customImages =
                azureClient.virtualMachineCustomImages().listByResourceGroup(resourceGroupName);
        for (VirtualMachineCustomImage image : customImages) {
            String prefix = StringUtils.substringBefore(image.name(), "Image");
            if (StringUtils.contains(vmName, prefix)) {
                LOGGER.log(Level.INFO, "Removing image with name: {0}", image.name());
                azureClient.virtualMachineCustomImages().deleteById(image.id());
            }
        }
    }

    public void removeStorageBlob(URI blobURI, String resourceGroupName, String credentialsId, boolean isUseEntraIdForStorageAccount) throws Exception {
        // Obtain container, storage account, and blob name
        BlobUrlParts blobUrlParts = BlobUrlParts.parse(blobURI.toURL());
        String storageAccountName = blobUrlParts.getAccountName();
        String containerName = blobUrlParts.getBlobContainerName();
        String blobName = blobUrlParts.getBlobName();

        LOGGER.log(Level.INFO,
                "removeStorageBlob: Removing blob {0}, in container {1} of storage account {2}",
                new Object[]{blobName, containerName, storageAccountName});
        BlobContainerClient container =
                getCloudBlobContainer(
                        azureClient,
                        resourceGroupName,
                        storageAccountName,
                        containerName,
                        credentialsId,
                        isUseEntraIdForStorageAccount
                );
        container.getBlobClient(blobName).delete();
        if (containerName.startsWith("jnk")) {
            PagedIterable<BlobItem> blobs = container.listBlobs();
            if (blobs.iterator().hasNext()) { // the container is not empty
                return;
            }
            // the container is empty and we should delete it
            LOGGER.log(Level.INFO, "removeStorageBlob: Removing empty container ", containerName);
            container.delete();
        }
    }

    /**
     * Restarts Azure virtual machine.
     *
     */
    public void restartVirtualMachine(AzureVMAgent agent) throws AzureCloudException {
        try {
            azureClient.virtualMachines()
                    .getByResourceGroup(agent.getResourceGroupName(), agent.getNodeName()).restart();
        } catch (Exception e) {
            throw AzureCloudException.create(e);
        }
    }

    /**
     * Starts Azure virtual machine.
     *
     */
    public void startVirtualMachine(AzureVMAgent agent) throws AzureCloudException {
        LOGGER.log(Level.INFO, "Starting: {0}", agent.getNodeName());
        int retryCount = 0;
        boolean successful = false;

        while (!successful) {
            try {
                azureClient.virtualMachines().getByResourceGroup(agent.getResourceGroupName(), agent.getNodeName()).start();
                successful = true; // may be we can just return
            } catch (Exception e) {
                LOGGER.log(Level.INFO,
                        "Got exception while "
                                + "starting VM {0}. Will retry again after 30 seconds. Current retry count {1} / {2}\n",
                        new Object[]{agent.getNodeName(), retryCount, Constants.MAX_PROV_RETRIES});
                if (retryCount > Constants.MAX_PROV_RETRIES) {
                    throw AzureCloudException.create(e);
                } else {
                    retryCount++;
                    // wait for 30 seconds
                    final int sleepMillis = 30 * 1000;
                    try {
                        Thread.sleep(sleepMillis);
                    } catch (InterruptedException e1) {
                        // ignore
                    }
                }
            }
        }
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

    /**
     * Verifies template configuration by making server calls if needed.
     *
     */
    public List<String> verifyTemplate(
            String templateName,
            String labels,
            String location,
            String virtualMachineSize,
            String storageAccountName,
            String storageAccountType,
            String noOfParallelJobs,
            String imageTopLevelType,
            AzureVMAgentTemplate.ImageReferenceTypeClass imageReferenceType,
            String builtInImage,
            String osType,
            AzureComputerLauncher launcher,
            String initScript,
            String credentialsId,
            String virtualNetworkName,
            String virtualNetworkResourceGroupName,
            String subnetName,
            AzureVMCloudBaseRetentionStrategy retentionStrategy,
            String jvmOptions,
            String resourceGroupName,
            boolean returnOnSingleError,
            boolean usePrivateIP,
            String nsgName) {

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
                    location,
                    imageTopLevelType,
                    imageReferenceType,
                    builtInImage,
                    storageAccountName,
                    storageAccountType,
                    virtualNetworkName,
                    virtualNetworkResourceGroupName,
                    subnetName,
                    resourceGroupName,
                    errors,
                    usePrivateIP,
                    nsgName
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
        // See reserved name: https://docs.microsoft.com/en-us/azure/azure-resource-manager/resource-manager-reserved-resource-name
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
        try {
            if (retentionStrategy == null) {
                return Messages.Azure_GC_Template_RT_Null_Or_Empty();
            } else {
                return Constants.OP_SUCCESS;
            }
        } catch (IllegalArgumentException e) {
            return Messages.Azure_GC_Template_RT_Not_Positive();
        }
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
        } else if ((imageReference.getType() == ImageReferenceType.UNKNOWN && StringUtils.isNotBlank(imageReference.getUri()))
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
                AzureResourceManager client = AzureResourceManagerCache.get(azureCredentialsId, imageReference.getGallerySubscriptionId());
                if (client == null) {
                    return null;
                }
                if (Constants.VERSION_LATEST.equals(imageReference.getGalleryImageVersion())) {
                    PagedIterable<GalleryImageVersion> galleryImageVersions = client.galleryImageVersions()
                            .listByGalleryImage(imageReference.getGalleryResourceGroup(), imageReference.getGalleryName(), imageReference.getGalleryImageDefinition());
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
                                    || StringUtils.isEmpty(imageReference.getVersion())) && images.stream().iterator().hasNext()) {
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

    private static String verifyAdminPassword(String adminPassword) {
        if (StringUtils.isBlank(adminPassword)) {
            return Messages.Azure_GC_Template_PWD_Null_Or_Empty();
        }

        if (AzureUtil.isValidPassword(adminPassword)) {
            return Constants.OP_SUCCESS;
        } else {
            return Messages.Azure_GC_Template_PWD_Not_Valid();
        }
    }

    private static String verifySSHKey(List<String> sshKeys, Secret passphrase) throws RuntimeException {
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

    private static String verifyJvmOptions(String jvmOptions) {
        if (StringUtils.isBlank(jvmOptions) || AzureUtil.isValidJvmOption(jvmOptions)) {
            return Constants.OP_SUCCESS;
        } else {
            return Messages.Azure_GC_JVM_Option_Err();
        }
    }

    private static String verifySshConfig(String sshConfig) {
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
            } else if (imageReference.getType() == ImageReferenceType.CUSTOM_IMAGE &&
                    StringUtils.isNotBlank(imageReference.getId())) {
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
                NetworkSecurityGroup nsg = azureClient.networkSecurityGroups().getByResourceGroup(resourceGroupName, nsgName);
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
     * Create Azure resource Group.
     *
     */
    private void createAzureResourceGroup(
            AzureResourceManager azureClient, String locationName, String resourceGroupName,
            String cloudName, List<AzureTagPair> tags) throws AzureCloudException {
        try {
            Map<String, String> rgTags = new HashMap<>();
            if (tags != null) {
                for (AzureTagPair tag : tags) {
                    rgTags.put(tag.getName(), tag.getValue());
                }
            }
            rgTags.put(Constants.AZURE_JENKINS_TAG_NAME, Constants.AZURE_JENKINS_TAG_VALUE);
            rgTags.put(Constants.AZURE_CLOUD_TAG_NAME, cloudName);
            azureClient.resourceGroups()
                    .define(resourceGroupName)
                    .withRegion(locationName)
                    .withTags(rgTags)
                    .create();
        } catch (Exception e) {
            throw AzureCloudException.create(
                    String.format(
                            "Failed to create resource group with group name %s, location %s",
                            resourceGroupName, locationName),
                    e);
        }
    }

    /**
     * Create storage Account.
     *
     */
    private void createStorageAccount(
            AzureResourceManager azureClient,
            String targetStorageAccountType,
            String targetStorageAccount,
            String location,
            String resourceGroupName,
            String templateName, List<AzureTagPair> tags
    ) throws AzureCloudException {
        try {
            // Get storage account before creating.
            // Reuse existing to prevent failure.
            try {
                azureClient.storageAccounts().getByResourceGroup(resourceGroupName, targetStorageAccount);
            } catch (ManagementException e) {
                if (e.getResponse().getStatusCode() == 404) {
                    SkuName skuName = SkuName.fromString(targetStorageAccountType);
                    azureClient.storageAccounts().define(targetStorageAccount)
                            .withRegion(location)
                            .withExistingResourceGroup(resourceGroupName)
                            .withTags(getTags(templateName, tags))
                            .withSku(StorageAccountSkuType.fromSkuName(skuName))
                            .create();
                } else {
                    throw e;
                }
            }
        } catch (Exception e) {
            LOGGER.log(Level.SEVERE, e.getMessage(), e);
            throw AzureCloudException.create(
                    String.format(
                            "Failed to create storage account with account name %s, location %s, "
                                    + "resourceGroupName %s",
                            targetStorageAccount, location, resourceGroupName),
                    e);
        }
    }

    private Map<String, String> getTags(String templateName, List<AzureTagPair> tags) {
        List<AzureTagPair> tmpTags = tags;
        if (tmpTags == null) {
            tmpTags = new ArrayList<>();
        }

        // Template tags come after cloud tags in the list, so a template tag overrides a cloud tag of the same name
        Map<String, String> rawTags = tmpTags
                .stream()
                .collect(Collectors.toMap(AzureTagPair::getName, AzureTagPair::getValue,
                        (cloudValue, templateValue) -> templateValue, HashMap::new));

        rawTags.put(Constants.AZURE_JENKINS_TAG_NAME, Constants.AZURE_JENKINS_TAG_VALUE);
        rawTags.put(Constants.AZURE_TEMPLATE_TAG_NAME, templateName);
        return rawTags;
    }

    /**
     * Get StorageAccount by resourceGroup name and storageAccount name.
     *
     * @return StorageAccount object
     */
    private StorageAccount getStorageAccount(
            AzureResourceManager azureClient, String targetStorageAccount, String resourceGroupName)
            throws AzureCloudException {
        try {
            return azureClient.storageAccounts().getByResourceGroup(resourceGroupName, targetStorageAccount);
        } catch (Exception e) {
            throw AzureCloudException.create(e);
        }
    }

    /**
     * Get the blob endpoint suffix for , it's like ".blob.core.windows.net/" for public azure
     * or ".blob.core.chinacloudapi.cn" for Azure China.
     *
     */
    public static String getBlobEndpointSuffixForTemplate(StorageAccount storageAccount) {
        return getBlobEndPointSuffix(
                storageAccount, Constants.BLOB, Constants.BLOB_ENDPOINT_PREFIX, Constants.FWD_SLASH);
    }

    /**
     * Get the blob endpoint suffix for constructing CloudStorageAccount  , it's like "core.windows.net"
     * or "core.chinacloudapi.cn" for AzureChina.
     *
     */
    public static String getBlobEndpointSuffixForCloudStorageAccount(StorageAccount storageAccount) {
        return getBlobEndPointSuffix(storageAccount, Constants.BLOB_ENDPOINT_SUFFIX_STARTKEY, "", "");
    }

    /**
     * Get the blob endpoint
     *
     * @param startKey       uses to get the start position of sub string,
     *                       if it's null or empty then whole input string will be used
     * @param prefix         the prefix of substring will be added, if it's null or empty then it will not be added'
     * @param suffix         the suffix will be append to substring if substring doesn't contain it,
     *                       if it's null or empty then it will not be added
     * @return endpointSuffix
     */
    private static String getBlobEndPointSuffix(
            StorageAccount storageAccount, String startKey, String prefix, String suffix) {
        String endpointSuffix = null;
        if (storageAccount != null) {
            String blobUri = storageAccount.endPoints().primary().blob().toLowerCase();
            endpointSuffix = getSubString(blobUri, startKey, prefix, suffix);
        }

        return endpointSuffix;
    }


    /**
     * Get substring with startKey,  endSuffix and prefix.
     *
     * @param startKey startKey used to get the start position of string,
     *                 if it's null or empty then whole input string will be used
     * @param prefix   the prefix of substring will be added, if it's null or empty then it will not be added'
     * @param suffix   the suffix will be append to substring if substring doesn't contain it,
     *                 if it's null or empty then it will not be added
     */
    private static String getSubString(String uri, String startKey, String prefix, String suffix) {
        String subString = null;
        if (StringUtils.isNotBlank(uri)) {
            if (StringUtils.isNotEmpty(startKey) && uri.contains(startKey)) {
                subString = uri.substring(uri.indexOf(startKey));
            } else {
                subString = uri;
            }
            subString = StringUtils.isNotEmpty(prefix) ? prefix + subString : subString;
            if (StringUtils.isNotEmpty(suffix)
                    && subString.lastIndexOf(suffix) < subString.length() - suffix.length()) {
                subString = subString + suffix;
            }
        }
        return subString;
    }

    /**
     * Get CloudStorageAccount.
     *
     * @return CloudStorageAccount object
     */
    public static BlobServiceClient getCloudStorageAccount(StorageAccount storageAccount, String credentialsId, boolean isUseEntraIdForStorageAccount) throws AzureCloudException {
        List<StorageAccountKey> storageKeys = storageAccount.getKeys();
        if (storageKeys.isEmpty()) {
            throw AzureCloudException.create("Exception occurred while fetching the storage account key");
        }

        String blobSuffix = storageAccount.endPoints().primary().blob().toLowerCase();
        LOGGER.log(Level.FINE,
                "The suffix for construct CloudStorageCloud is {0}",
                blobSuffix);
        if (StringUtils.isEmpty(blobSuffix)) {
            throw AzureCloudException.create("Exception occurred while getting blobSuffix, it's empty'");
        }
        try {
            if (isUseEntraIdForStorageAccount) {
                return BlobServiceClientCache.get(credentialsId, blobSuffix);
            }

            String storageAccountKey = storageKeys.get(0).value();
            return new BlobServiceClientBuilder()
                    .credential(new StorageSharedKeyCredential(storageAccount.name(), storageAccountKey))
                    .endpoint(blobSuffix)
                    .httpClient(HttpClientRetriever.get())
                    .buildClient();
        } catch (Exception e) {
            LOGGER.log(Level.SEVERE,
                    String.format(
                            "Unable to get storage account %s and blob Suffix %s",
                            storageAccount.name(), blobSuffix),
                    e);
            throw AzureCloudException.create(e);
        }
    }

    /**
     * Get CloudBlobContainer.
     *
     */
    public static BlobContainerClient getCloudBlobContainer(
            BlobServiceClient account, String containerName) throws AzureCloudException {
        try {
            BlobContainerClient blobContainerClient = account.getBlobContainerClient(containerName);
            if (!blobContainerClient.exists()) {
                blobContainerClient.create();
            }
            return blobContainerClient;
        } catch (Exception e) {
            LOGGER.log(Level.SEVERE, "Unable to get container " + containerName, e);
            throw AzureCloudException.create(e);
        }
    }

    public BlobContainerClient getCloudBlobContainer(
            AzureResourceManager azureClient,
            String resourceGroupName,
            String targetStorageAccount,
            String blobContainerName,
            String credentialsId,
            boolean isUseEntraIdForStorageAccount
    )
            throws AzureCloudException {

        StorageAccount storageAccount;
        try {
            storageAccount = azureClient.storageAccounts()
                    .getByResourceGroup(resourceGroupName, targetStorageAccount);
        } catch (Exception e) {
            throw AzureCloudException.create(e);
        }

        BlobServiceClient account = getCloudStorageAccount(storageAccount, credentialsId, isUseEntraIdForStorageAccount);
        return getCloudBlobContainer(account, blobContainerName);
    }

    private AzureVMManagementServiceDelegate(AzureResourceManager azureClient, String azureCredentialsId) {
        this.azureClient = azureClient;
        this.azureCredentialsId = azureCredentialsId;
    }

    private static List<AzureTagPair> concat(List<AzureTagPair> cloudTags, List<AzureTagPair> templateTags) {
        return Stream.concat(cloudTags.stream(), templateTags.stream()).collect(Collectors.toList());
    }

    private static String loadScript(String scriptName) throws IOException {

        String scriptFolder = System.getProperty(
                "com.microsoft.azure.vmagent.AzureVMManagementServiceDelegate.scriptFolder");

        if (scriptFolder == null) {
            return loadScriptFromClassPath(scriptName);
        }

        Path script = Paths.get(scriptFolder, scriptName);
        if (Files.exists(script)) {
            return IOUtils.toString(script.toUri(), StandardCharsets.UTF_8);
        }

        return loadScriptFromClassPath(scriptName);
    }

    private static String loadScriptFromClassPath(String scriptName) throws IOException {

        String classPathResource = "/scripts/" + scriptName;

        return IOUtils.toString(AzureVMManagementServiceDelegate.class.getResourceAsStream(classPathResource),
                StandardCharsets.UTF_8);
    }
}
