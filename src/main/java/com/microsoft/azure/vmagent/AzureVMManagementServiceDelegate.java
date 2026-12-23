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
import com.azure.core.util.ExpandableStringEnum;
import com.azure.resourcemanager.AzureResourceManager;
import com.azure.resourcemanager.compute.models.GalleryImageVersion;
import com.azure.resourcemanager.compute.models.OperatingSystemTypes;
import com.azure.resourcemanager.compute.models.PowerState;
import com.azure.resourcemanager.compute.models.PurchasePlan;
import com.azure.resourcemanager.compute.models.VirtualMachine;
import com.azure.resourcemanager.compute.models.VirtualMachineCustomImage;
import com.azure.resourcemanager.compute.models.VirtualMachineImage;
import com.azure.resourcemanager.compute.models.VirtualMachineSize;
import com.azure.resourcemanager.network.models.PublicIpAddress;
import com.azure.resourcemanager.resources.models.DeploymentMode;
import com.azure.resourcemanager.storage.models.StorageAccountKey;
import com.cloudbees.jenkins.plugins.sshcredentials.SSHUserPrivateKey;
import com.cloudbees.plugins.credentials.common.StandardUsernameCredentials;
import com.cloudbees.plugins.credentials.common.StandardUsernamePasswordCredentials;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.microsoft.azure.vmagent.availability.VirtualMachineScaleSet;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.scaleset.ScaleSetInstance;
import com.microsoft.azure.vmagent.scaleset.ScaleSetInstanceRegistry;
import com.microsoft.azure.vmagent.scaleset.ScaleSetService;
import com.microsoft.azure.vmagent.util.*;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import com.microsoft.jenkins.credentials.AzureResourceManagerCache;
import com.sshtools.common.publickey.InvalidPassphraseException;
import com.sshtools.common.ssh.SshException;
import hudson.Util;
import hudson.model.Descriptor.FormException;
import hudson.util.Secret;
import jenkins.model.Jenkins;
import jenkins.slaves.JnlpAgentReceiver;
import org.apache.commons.lang3.StringUtils;
import org.jenkinsci.plugins.cloudstats.ProvisioningActivity;
import org.kohsuke.accmod.Restricted;
import org.kohsuke.accmod.restrictions.NoExternalUse;

import java.io.IOException;
import java.net.URI;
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

    /**
     * Regions offered when the regions of the cloud can't be listed.
     */
    private static final Set<String> AVAILABLE_LOCATIONS_STD = Set.of("UK South", "UK West", "East US", "West US",
            "South Central US", "Central US", "North Central US", "North Europe", "West Europe", "Southeast Asia",
            "East Asia", "Japan West", "Japan East", "Brazil South", "Australia Southeast", "Australia East",
            "Central India", "South India", "West India");

    private static final Set<String> AVAILABLE_LOCATIONS_CHINA = Set.of("China North", "China East");

    /**
     * Common VM sizes, offered when the sizes of a location can't be listed.
     */
    static final List<String> COMMON_VM_SIZES = List.of(
            // recommended by the Ubuntu image publisher
            "Standard_D2s_v3", "Standard_D4s_v3", "Standard_E2s_v3",
            // most used by Azure users
            "Standard_D2as_v4", "Standard_B2s", "Standard_B2ms", "Standard_DS2_v2", "Standard_B4ms",
            "Standard_DS3_v2");

    private static final String PRE_INSTALL_SSH_FILENAME = "sshInit.ps1";

    private final AzureResourceManager azureClient;

    private final String azureCredentialsId;

    private final AgentStorage storage;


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

            // fetched before deploying anything, so that a script that can't be fetched doesn't cost a deployment
            final String agentInitScript;
            if (InitScriptFetcher.isFetched(template)) {
                String fetched = InitScriptFetcher.templateScript(template);
                verifyFetchedScript(template, fetched);
                agentInitScript = InitScriptFetcher.forAgent(template, fetched);
            } else {
                agentInitScript = (String) properties.get("initScript");
            }

            final Date timestamp = new Date(System.currentTimeMillis());
            final String deploymentName = AzureUtil.getDeploymentName(template.getTemplateName(), timestamp);
            final String vmBaseName = AzureUtil.getVMBaseName(
                    template.getTemplateName(), deploymentName, (String) properties.get("osType"), numberOfAgents, template.getUseUppercaseComputerName());
            final String locationName = AzureUtil.getLocationNameByLabel(template.getLocation());
            final String storageAccountName = template.getStorageAccountName();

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

            DeploymentTemplate.Inputs inputs = new DeploymentTemplate.Inputs();
            inputs.vmBaseName = vmBaseName;
            inputs.count = numberOfAgents;
            inputs.location = locationName;
            inputs.deploymentTag = deploymentRegistrar.getDeploymentTag().get();
            inputs.cloudName = cloudName;
            inputs.tags = tags;
            inputs.jenkinsUrl = fixEmpty(Jenkins.get().getRootUrl());
            for (int i = 0; i < numberOfAgents; i++) {
                inputs.agentSecrets.add(JnlpAgentReceiver.SLAVE_SECRET.mac(String.format("%s%d", vmBaseName, i)));
            }
            if (!resolveImage(template, inputs)) {
                return null;
            }
            // before the init script is uploaded, which a deployment that is refused would leave behind
            DeploymentTemplate.verifyDataDisks(template);
            DeploymentTemplate.verifyConfidentialVM(template, inputs);

            // If the custom script extension starts the agents, upload the init script to the storage account
            if (DeploymentTemplate.usesCustomScriptExtension(template)) {
                if (inputs.jenkinsUrl == null) {
                    throw AzureCloudException.create("Jenkins URL must be set");
                }
                // run with PowerShell on Windows and bash on Linux
                String scriptName = deploymentName
                        + (Constants.OS_TYPE_WINDOWS.equals(template.getOsType()) ? "init.ps1" : "init.sh");
                String initScript;
                if (DeploymentTemplate.preInstallsSsh(template)) {
                    initScript = BuiltInImages.script(PRE_INSTALL_SSH_FILENAME);
                } else {
                    initScript = agentInitScript;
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

            DeploymentTemplate.Deployment deployment = DeploymentTemplate.build(template, inputs);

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
            return new AzureVMDeploymentInfo(deploymentName, vmBaseName, numberOfAgents,
                    InitScriptFetcher.isFetched(template) ? agentInitScript : null);
        } catch (RuntimeException | InvalidPassphraseException | SshException e) {
            LOGGER.log(Level.SEVERE,
            String.format("Unable to deploy %d %s",
                numberOfAgents, template.getTemplateName()),
            e);
            // Pass the info off to the template so that it can be queued for update.
            template.handleTemplateProvisioningFailure(e.getMessage(), FailureStage.PROVISIONING);
            try {
                storage.removeBlob(new URI(scriptUri), template.getResourceGroupName(),
                        template.isUseEntraIdForStorageAccount());
            } catch (Exception ex) {
                LOGGER.log(Level.WARNING, "Delete initScript failed: {0}", scriptUri);
            }
            throw AzureCloudException.create(e);
        }
    }

    /**
     * Looks up the purchase plan, data disks and gallery version of the image.
     *
     * @return false if the gallery's subscription cannot be reached
     */
    private boolean resolveImage(AzureVMAgentTemplate template, DeploymentTemplate.Inputs inputs) throws AzureCloudException {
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
                    // like a custom image's, so that they get the disk encryption set and are deleted with the VM
                    if (image.dataDiskImages() != null) {
                        inputs.imageDataDiskLuns.addAll(image.dataDiskImages().keySet());
                        inputs.dataDisksAfterImages = false;
                    }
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
    private static void resolveCredentials(AzureVMAgentTemplate template, DeploymentTemplate.Inputs inputs)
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

            storage.createIfMissing(targetStorageAccount, targetStorageAccountType, location, resourceGroupName,
                    template.getTemplateName(), tags);
        } catch (Exception e) {
            LOGGER.log(Level.SEVERE, "Got exception when checking the storage account for custom scripts", e);
        }
        return storage.uploadScript(resourceGroupName, targetStorageAccount, template.isUseEntraIdForStorageAccount(),
                targetScriptName, localInitScript);
    }

    /**
     * Refuses an empty fetched script for a template with agent service credentials, which the script sets the
     * service up with: the service would be left as the image has it.
     */
    static void verifyFetchedScript(AzureVMAgentTemplate template, @CheckForNull String fetched)
            throws AzureCloudException {
        if (template.getAgentServiceCredentialsId() != null && StringUtils.isBlank(fetched)) {
            throw AzureCloudException.create("The initialization script fetched for template "
                    + template.getTemplateName() + " is empty, and agent service credentials need a script");
        }
    }

    public String uploadCustomScript(
            AzureVMAgentTemplate template,
            String targetScriptName) throws AzureCloudException {
        // the script its agents get, fetched if it's from a URL
        return uploadCustomScript(template, targetScriptName, InitScriptFetcher.forAgent(template));
    }

    /**
     * Sets properties of virtual machine like IP and ssh port.
     *
     */
    public void setVirtualMachineDetails(
            AzureVMAgent azureAgent, AzureVMAgentTemplate template) throws AzureCloudException {
        if (azureAgent.getScaleSetInstance() != null) {
            ScaleSetAgents.setDetails(azureAgent, getScaleSets().details(azureAgent.getScaleSetInstance()));
            return;
        }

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

        if (azureAgent.getScaleSetInstance() != null) {
            throw AzureCloudException.create("A public IP cannot be attached to an agent on a scale set instance");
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
            ScaleSetInstance instance = agent.getScaleSetInstance();
            if (delegate != null && instance != null) {
                // like a VM, an error other than not found is thrown rather than taken for a deleted instance
                return delegate.getScaleSets().exists(instance);
            } else if (delegate != null) {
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
        return parseResponse(id, vmname, deploymentName, template, osType, null);
    }

    /**
     * @param fetchedInitScript the init script fetched from the template's URL for the deployment, null to fetch it
     */
    public AzureVMAgent parseResponse(
            ProvisioningActivity.Id id,
            String vmname,
            String deploymentName,
            AzureVMAgentTemplate template,
            OperatingSystemTypes osType,
            @CheckForNull String fetchedInitScript) throws AzureCloudException {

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
                    // only SSH agents run their init script after deployment: inbound agents ran theirs already
                    Constants.LAUNCH_METHOD_SSH.equalsIgnoreCase((String) properties.get("agentLaunchMethod"))
                            ? (fetchedInitScript != null ? fetchedInitScript : InitScriptFetcher.forAgent(template))
                            : (String) properties.get("initScript"),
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
            return new TreeSet<>(COMMON_VM_SIZES);
        }

        try {
            // Only a successful listing is cached, so a failure is retried on the next request
            return vmSizesByLocation.get(location, location1 -> {
                Set<String> ret = new TreeSet<>();
                for (VirtualMachineSize vmSize : azureClient.virtualMachines().sizes().listByRegion(location1)) {
                    ret.add(vmSize.name());
                }
                return ret;
            });
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Error while fetching the VM sizes of " + location
                    + ". Will return default list", e);
            return new TreeSet<>(COMMON_VM_SIZES);
        }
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
        // Change to 20 minutes. It takes around 10 minutes in A0.
        final int maxRetryCount = 120;
        ScaleSetInstance instance = agent.getScaleSetInstance();
        if (instance != null) {
            // a new instance can still be updated by its extensions, or starting
            try {
                for (int retry = 0;; retry++) {
                    ScaleSetService.InstanceState state = getScaleSets().state(instance);
                    if (state != ScaleSetService.InstanceState.CHANGING || retry == maxRetryCount) {
                        return state == ScaleSetService.InstanceState.RUNNING;
                    }
                    LOGGER.log(Level.FINE, "Scale set instance {0} is still changing, waiting", instance);
                    final int waitSeconds = 10;
                    Thread.sleep(TimeUnit.SECONDS.toMillis(waitSeconds));
                }
            } catch (RuntimeException e) {
                throw AzureCloudException.create(e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw AzureCloudException.create(e);
            }
        }
        VMStatus status = getVirtualMachineStatus(agent.getNodeName(), agent.getResourceGroupName());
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
    /**
     * Stops and deallocates the agent's VM.
     *
     * @throws AzureCloudException if it couldn't be stopped
     */
    public void shutdownVirtualMachine(AzureVMAgent agent) throws AzureCloudException {
        if (agent.getScaleSetInstance() != null) {
            LOGGER.log(Level.WARNING, "Agent {0} is on a scale set instance, which is not stopped",
                    agent.getNodeName());
            return;
        }
        LOGGER.log(Level.INFO, "shutdown called for {0}",
                agent.getNodeName());

        try {
            azureClient.virtualMachines()
                    .getByResourceGroup(agent.getResourceGroupName(), agent.getNodeName()).deallocate();
        } catch (RuntimeException e) {
            throw AzureCloudException.create("Could not shut down " + agent.getNodeName(), e);
        }
    }

    /**
     * Deletes Azure virtual machine.
     *
     */
    public static void terminateVirtualMachine(AzureVMAgent agent) throws AzureCloudException {
        AzureVMManagementServiceDelegate delegate = agent.getServiceDelegate();
        ScaleSetInstance instance = agent.getScaleSetInstance();
        if (delegate != null && instance != null) {
            // only the agent's instance is deleted, the scale set and its other instances stay
            delegate.getScaleSets().deleteInstance(instance);
            ScaleSetInstanceRegistry.get().unregister(instance);
        } else if (delegate != null) {
            delegate.terminateVirtualMachine(agent.getNodeName(), agent.getResourceGroupName());
        }
    }

    /**
     * Terminates a virtual machine.
     *
     * @param vmName            VM name
     * @param resourceGroupName Resource group containing the VM
     */
    /**
     * Terminates a virtual machine of the template, such as one that failed to provision.
     */
    public void terminateVirtualMachine(String vmName, AzureVMAgentTemplate template) throws AzureCloudException {
        terminateVirtualMachine(vmName, template.getResourceGroupName());
    }

    public void terminateVirtualMachine(final String vmName, final String resourceGroupName)
            throws AzureCloudException {
        try {
            if (virtualMachineExists(vmName, resourceGroupName)) {
                String osDiskId = azureClient.virtualMachines().getByResourceGroup(resourceGroupName, vmName)
                        .osDiskId();

                LOGGER.log(Level.INFO, "Removing virtual machine {0}", vmName);
                azureClient.virtualMachines().deleteByResourceGroup(resourceGroupName, vmName);

                LOGGER.log(Level.INFO, "Removing managed disk with id: {0}", osDiskId);
                azureClient.disks().deleteById(osDiskId);

                // A VHD image is made into a managed image for each deployment, which goes with the VM
                removeImage(azureClient, vmName, resourceGroupName);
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


    private AzureVMManagementServiceDelegate(AzureResourceManager azureClient, String azureCredentialsId) {
        this.azureClient = azureClient;
        this.azureCredentialsId = azureCredentialsId;
        this.storage = new AgentStorage(azureClient, azureCredentialsId);
    }

    /**
     * Checks the configuration of templates against this subscription.
     */
    public TemplateVerifier getVerifier() {
        return new TemplateVerifier(azureClient, azureCredentialsId);
    }

    /**
     * The instances of existing Uniform scale sets in this subscription.
     */
    public ScaleSetService getScaleSets() {
        return new ScaleSetService(azureClient);
    }

    /**
     * The storage accounts of templates in this subscription.
     */
    public AgentStorage getStorage() {
        return storage;
    }

    private static List<AzureTagPair> concat(List<AzureTagPair> cloudTags, List<AzureTagPair> templateTags) {
        return Stream.concat(cloudTags.stream(), templateTags.stream()).collect(Collectors.toList());
    }

}
