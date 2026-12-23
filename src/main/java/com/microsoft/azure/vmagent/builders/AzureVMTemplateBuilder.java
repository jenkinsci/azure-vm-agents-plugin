package com.microsoft.azure.vmagent.builders;

import com.microsoft.azure.vmagent.initscript.InlineInitScript;
import com.microsoft.azure.vmagent.AzureVMAgentTemplate;
import com.microsoft.azure.vmagent.AzureVMCloudBaseRetentionStrategy;
import com.microsoft.azure.vmagent.BuiltInImages;
import com.microsoft.azure.vmagent.image.AzureImage;
import com.microsoft.azure.vmagent.launcher.AzureComputerLauncher;
import com.microsoft.azure.vmagent.launcher.AzureInboundLauncher;
import com.microsoft.azure.vmagent.launcher.AzureSSHLauncher;
import com.microsoft.azure.vmagent.os.AzureOSConfiguration;
import com.microsoft.azure.vmagent.os.LinuxOSConfiguration;
import com.microsoft.azure.vmagent.os.WindowsOSConfiguration;
import com.microsoft.azure.vmagent.osdisk.EphemeralOSDisk;
import com.microsoft.azure.vmagent.osdisk.OSDisk;
import com.microsoft.azure.vmagent.resources.ExistingStorageAccount;
import com.microsoft.azure.vmagent.resources.NewStorageAccount;
import com.microsoft.azure.vmagent.util.Constants;
import java.util.Map;
import jenkins.model.Jenkins;
import org.apache.commons.lang3.math.NumberUtils;

public class AzureVMTemplateBuilder extends AzureVMTemplateFluent<AzureVMTemplateBuilder> {

    private AzureVMTemplateFluent<?> fluent;

    /**
     * The operating system settings of the template this one is copied from, if any.
     */
    private AzureOSConfiguration operatingSystem;

    public AzureVMTemplateBuilder() {
        this.fluent = this;
    }

    public AzureVMTemplateBuilder(AzureVMAgentTemplate template) {
        this.fluent = this;
        fluent.withName(template.getTemplateName());
        fluent.withDescription(template.getTemplateDesc());
        fluent.withLabels(template.getLabels());
        fluent.withLocation(template.getLocation());
        fluent.withVirtualMachineSize(template.getVirtualMachineSize());
        if (template.getStorageAccountNameReferenceType().equalsIgnoreCase("new")) {
            fluent.withNewStorageAccount(template.getNewStorageAccountName());
        } else {
            fluent.withExistingStorageAccount(template.getExistingStorageAccountName());
        }
        fluent.withStorageAccountType(template.getStorageAccountType());
        fluent.withOSDiskStorageAccountType(template.getOsDiskStorageAccountType());
        fluent.withEphemeralOSDisk(template.getEphemeralOSDisk());
        fluent.withOsDiskSize(template.getOsDiskSize());
        fluent.withRetentionStrategy((AzureVMCloudBaseRetentionStrategy) template.getRetentionStrategy());
        fluent.withUsageMode(template.getUsageMode());
        fluent.withAdminCredential(template.getCredentialsId());
        fluent.withWorkspace(template.getAgentWorkspace());
        fluent.withShutdownOnIdle(template.isShutdownOnIdle());
        fluent.withMaxVirtualMachinesLimit(template.getMaxVirtualMachinesLimit());
        fluent.withMaximumDeploymentSize(template.getMaximumDeploymentSize());

        copyImageAndOperatingSystem(template);
        fluent.withTags(template.getTags());
    }

    public AzureVMTemplateBuilder(AzureVMTemplateFluent<?> fluent) {
        this.fluent = fluent;
    }

    public AzureVMTemplateBuilder(AzureVMTemplateFluent<?> fluent, AzureVMAgentTemplate template) {
        this.fluent = fluent;
        fluent.withName(template.getTemplateName());
        fluent.withDescription(template.getTemplateDesc());
        fluent.withLabels(template.getLabels());
        fluent.withLocation(template.getLocation());
        fluent.withVirtualMachineSize(template.getVirtualMachineSize());
        if (template.getStorageAccountNameReferenceType().equalsIgnoreCase("new")) {
            fluent.withNewStorageAccount(template.getNewStorageAccountName());
        } else {
            fluent.withExistingStorageAccount(template.getExistingStorageAccountName());
        }
        fluent.withStorageAccountType(template.getStorageAccountType());
        fluent.withOSDiskStorageAccountType(template.getOsDiskStorageAccountType());
        fluent.withOsDiskSize(template.getOsDiskSize());
        fluent.withRetentionStrategy((AzureVMCloudBaseRetentionStrategy) template.getRetentionStrategy());
        fluent.withUsageMode(template.getUsageMode());
        fluent.withAdminCredential(template.getCredentialsId());
        fluent.withWorkspace(template.getAgentWorkspace());
        fluent.withShutdownOnIdle(template.isShutdownOnIdle());
        fluent.withMaxVirtualMachinesLimit(template.getMaxVirtualMachinesLimit());
        fluent.withMaximumDeploymentSize(template.getMaximumDeploymentSize());

        copyImageAndOperatingSystem(template);
        fluent.withTags(template.getTags());
    }

    /**
     * The settings shared by both image types, such as executors, JVM options and managed identity, are kept in the
     * advanced image, so they are copied for built-in images too.
     */
    private void copyImageAndOperatingSystem(AzureVMAgentTemplate template) {
        fluent.withAdvancedImage(template.getAdvancedImageInside());
        if (template.getImageTopLevelType().equalsIgnoreCase(Constants.IMAGE_TOP_LEVEL_BASIC)) {
            fluent.withBuiltInImage(template.getBuiltInImageInside());
        }
        fluent.withDisableWindowsUpdates(template.isDisableWindowsUpdates());
        // copied for each template built, see mergeOperatingSystem
        operatingSystem = template.getOperatingSystem();
    }

    public AzureVMAgentTemplate build() {
        String agentLaunchMethod = fluent.getAdvancedImage().getAgentLaunchMethod();
        AzureComputerLauncher launcher;
        if (agentLaunchMethod.equals(Constants.LAUNCH_METHOD_JNLP)) {
            launcher = new AzureInboundLauncher();
        } else {
            AzureSSHLauncher azureSSHLauncher = new AzureSSHLauncher();
            azureSSHLauncher.setSshConfig(fluent.getAdvancedImage().getSshConfig());

            launcher = azureSSHLauncher;
        }

        AdvancedImage advanced = fluent.getAdvancedImage();
        AzureVMAgentTemplate azureVMAgentTemplate = new AzureVMAgentTemplate(fluent.getName(), fluent.getLocation(),
                fluent.getVirtualMachineSize(), fluent.getCredentialsId(), buildImage());
        azureVMAgentTemplate.setTemplateDesc(fluent.getDescription());
        azureVMAgentTemplate.setLabels(fluent.getLabels());
        azureVMAgentTemplate.setStorageAccountType(fluent.getStorageAccountType());
        azureVMAgentTemplate.setStorageAccount(
                Constants.RESOURCE_GROUP_REFERENCE_TYPE_EXISTING.equals(fluent.getStorageAccountNameReferenceType())
                        ? new ExistingStorageAccount(fluent.getExistingStorageAccountName())
                        : new NewStorageAccount(fluent.getNewStorageAccountName()));
        azureVMAgentTemplate.setNoOfParallelJobs(NumberUtils.toInt(advanced.getNoOfParallelJobs(), 1));
        azureVMAgentTemplate.setUsageMode(fluent.getUsageMode());
        azureVMAgentTemplate.setLauncher(launcher);
        azureVMAgentTemplate.setInitScript(new InlineInitScript(advanced.getInitScript()));
        azureVMAgentTemplate.setTerminateScript(advanced.getTerminateScript());
        azureVMAgentTemplate.setVirtualNetworkName(advanced.getVirtualNetworkName());
        azureVMAgentTemplate.setVirtualNetworkResourceGroupName(advanced.getVirtualNetworkResourceGroupName());
        azureVMAgentTemplate.setSubnetName(advanced.getSubnetName());
        azureVMAgentTemplate.setNsgName(advanced.getNsgName());
        azureVMAgentTemplate.setAgentWorkspace(fluent.getWorkspace());
        azureVMAgentTemplate.setJvmOptions(advanced.getJvmOptions());
        azureVMAgentTemplate.setRetentionStrategy(fluent.getRetentionStrategy());
        azureVMAgentTemplate.setDoNotUseMachineIfInitFails(advanced.isDoNotUseMachineIfInitFails());
        azureVMAgentTemplate.setOperatingSystem(mergeOperatingSystem(buildOperatingSystem()));
        azureVMAgentTemplate.setShutdownOnIdle(fluent.isShutdownOnIdle());
        azureVMAgentTemplate.setOsDisk(osDisk());
        azureVMAgentTemplate.setTemplateDisabled(fluent.getAdvancedImage().isTemplateDisabled());
        azureVMAgentTemplate.setUsePrivateIP(fluent.getAdvancedImage().isUsePrivateIP());
        azureVMAgentTemplate.setEnableMSI(fluent.getAdvancedImage().isEnableMSI());
        azureVMAgentTemplate.setEnableUAMI(fluent.getAdvancedImage().isEnableUAMI());
        azureVMAgentTemplate.setUamiID(fluent.getAdvancedImage().getUamiID());
        azureVMAgentTemplate.setMaxVirtualMachinesLimit(fluent.getMaxVirtualMachinesLimit());
        azureVMAgentTemplate.setMaximumDeploymentSize(fluent.getMaximumDeploymentSize());
        azureVMAgentTemplate.setTags(fluent.getCloudTags());
        return azureVMAgentTemplate;
    }

    private AzureImage buildImage() {
        if (Constants.IMAGE_TOP_LEVEL_BASIC.equals(fluent.getImageTopLevelType())) {
            BuiltInImage builtIn = fluent.getBuiltInImage();
            var image = new com.microsoft.azure.vmagent.image.BuiltInImage(builtIn.getBuiltInImage());
            image.setInstallGit(builtIn.isInstallGit());
            image.setInstallMaven(builtIn.isInstallMaven());
            image.setInstallDocker(builtIn.isInstallDocker());
            image.setInstallQemu(builtIn.isInstallQemu());
            return image;
        }
        AdvancedImage advanced = fluent.getAdvancedImage();
        AzureVMAgentTemplate.ImageReferenceTypeClass reference = new AzureVMAgentTemplate.ImageReferenceTypeClass(
                advanced.getImage(), advanced.getImageId(), advanced.getImagePublisher(), advanced.getImageOffer(),
                advanced.getImageSku(), advanced.getImageVersion(), advanced.getGalleryName(),
                advanced.getGalleryImageDefinition(), advanced.getGalleryImageVersion(),
                advanced.getGallerySubscriptionId(), advanced.getGalleryResourceGroup());
        reference.setGalleryImageSpecialized(advanced.getGalleryImageSpecialized());
        return AzureImage.fromImageReference(reference);
    }

    /**
     * Keeps the settings of the copied template that the builder has no methods for, such as auto-logon and domain
     * join, and takes the rest from the builder so that they can be overridden after copying.
     */
    private AzureOSConfiguration mergeOperatingSystem(AzureOSConfiguration built) {
        if (operatingSystem == null || !operatingSystem.getOsType().equals(built.getOsType())) {
            return built;
        }
        // a copy for each template built, so that they do not share it
        AzureOSConfiguration merged = (AzureOSConfiguration) Jenkins.XSTREAM2.fromXML(
                Jenkins.XSTREAM2.toXML(operatingSystem));
        if (merged instanceof WindowsOSConfiguration copied && built instanceof WindowsOSConfiguration w) {
            copied.setPreInstallSsh(w.isPreInstallSsh());
            copied.setDisableWindowsUpdates(w.isDisableWindowsUpdates());
        } else if (merged instanceof LinuxOSConfiguration copied && built instanceof LinuxOSConfiguration linux) {
            copied.setExecuteInitScriptAsRoot(linux.isExecuteInitScriptAsRoot());
        }
        return merged;
    }

    private AzureOSConfiguration buildOperatingSystem() {
        String osType = fluent.getAdvancedImage().getOsType();
        if (Constants.IMAGE_TOP_LEVEL_BASIC.equals(fluent.getImageTopLevelType())) {
            Map<String, String> defaults = BuiltInImages.PROPERTIES
                    .get(fluent.getBuiltInImage().getBuiltInImage());
            if (defaults != null) {
                osType = defaults.get(Constants.DEFAULT_OS_TYPE);
            }
        }
        if (Constants.OS_TYPE_WINDOWS.equals(osType)) {
            WindowsOSConfiguration windows = new WindowsOSConfiguration();
            windows.setPreInstallSsh(fluent.getAdvancedImage().isPreInstallSsh());
            windows.setDisableWindowsUpdates(fluent.isDisableWindowsUpdates());
            return windows;
        }
        LinuxOSConfiguration linux = new LinuxOSConfiguration();
        linux.setExecuteInitScriptAsRoot(fluent.getAdvancedImage().isExecuteInitScriptAsRoot());
        return linux;
    }

    private OSDisk osDisk() {
        EphemeralOSDisk ephemeral = null;
        if (fluent.getEphemeralOSDisk() != null) {
            // a copy, as the size is set on it
            ephemeral = new EphemeralOSDisk();
            ephemeral.setPlacement(fluent.getEphemeralOSDisk().getPlacement());
        }
        return OSDisk.of(ephemeral, fluent.getOsDiskSize(), fluent.getOSDiskStorageAccountType());
    }
}
