package com.microsoft.azure.vmagent.builders;

import com.microsoft.azure.vmagent.AzureVMAgentTemplate;
import com.microsoft.azure.vmagent.AzureVMCloudBaseRetentionStrategy;
import com.microsoft.azure.vmagent.AzureVMManagementServiceDelegate;
import com.microsoft.azure.vmagent.launcher.AzureComputerLauncher;
import com.microsoft.azure.vmagent.launcher.AzureInboundLauncher;
import com.microsoft.azure.vmagent.launcher.AzureSSHLauncher;
import com.microsoft.azure.vmagent.os.AzureOSConfiguration;
import com.microsoft.azure.vmagent.os.LinuxOSConfiguration;
import com.microsoft.azure.vmagent.os.WindowsOSConfiguration;
import com.microsoft.azure.vmagent.util.Constants;
import java.util.Map;
import jenkins.model.Jenkins;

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
        fluent.withDiskType(template.getDiskType());
        fluent.withOSDiskStorageAccountType(template.getOsDiskStorageAccountType());
        fluent.withEphemeralOSDisk(template.isEphemeralOSDisk());
        fluent.withOsDiskSize(template.getOsDiskSize());
        fluent.withRetentionStrategy((AzureVMCloudBaseRetentionStrategy) template.getRetentionStrategy());
        fluent.withUsageMode(template.getUsageMode());
        fluent.withAdminCredential(template.getCredentialsId());
        fluent.withWorkspace(template.getAgentWorkspace());
        fluent.withShutdownOnIdle(template.isShutdownOnIdle());
        fluent.withMaxVirtualMachinesLimit(template.getMaxVirtualMachinesLimit());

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
        fluent.withDiskType(template.getDiskType());
        fluent.withOSDiskStorageAccountType(template.getOsDiskStorageAccountType());
        fluent.withOsDiskSize(template.getOsDiskSize());
        fluent.withRetentionStrategy((AzureVMCloudBaseRetentionStrategy) template.getRetentionStrategy());
        fluent.withUsageMode(template.getUsageMode());
        fluent.withAdminCredential(template.getCredentialsId());
        fluent.withWorkspace(template.getAgentWorkspace());
        fluent.withShutdownOnIdle(template.isShutdownOnIdle());
        fluent.withMaxVirtualMachinesLimit(template.getMaxVirtualMachinesLimit());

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

        AzureVMAgentTemplate azureVMAgentTemplate = new AzureVMAgentTemplate(
                fluent.getName(),
                fluent.getDescription(),
                fluent.getLabels(),
                fluent.getLocation(),
                null,
                fluent.getVirtualMachineSize(),
                fluent.getStorageAccountNameReferenceType(),
                fluent.getStorageAccountType(),
                fluent.getNewStorageAccountName(),
                fluent.getExistingStorageAccountName(),
                fluent.getDiskType(),
                fluent.getAdvancedImage().getNoOfParallelJobs(),
                fluent.getUsageMode(),
                fluent.getImageTopLevelType(),
                new AzureVMAgentTemplate.ImageReferenceTypeClass(fluent.getAdvancedImage().getImage(),
                        fluent.getAdvancedImage().getImageId(),
                        fluent.getAdvancedImage().getImagePublisher(),
                        fluent.getAdvancedImage().getImageOffer(),
                        fluent.getAdvancedImage().getImageSku(),
                        fluent.getAdvancedImage().getImageVersion(),
                        fluent.getAdvancedImage().getGalleryName(),
                        fluent.getAdvancedImage().getGalleryImageDefinition(),
                        fluent.getAdvancedImage().getGalleryImageVersion(),
                        fluent.getAdvancedImage().getGallerySubscriptionId(),
                        fluent.getAdvancedImage().getGalleryResourceGroup()),
                launcher,
                fluent.getAdvancedImage().getInitScript(),
                fluent.getAdvancedImage().getTerminateScript(),
                fluent.getCredentialsId(),
                fluent.getAdvancedImage().getVirtualNetworkName(),
                fluent.getAdvancedImage().getVirtualNetworkResourceGroupName(),
                fluent.getAdvancedImage().getSubnetName(),
                fluent.getAdvancedImage().getNsgName(),
                fluent.getWorkspace(),
                fluent.getAdvancedImage().getJvmOptions(),
                fluent.getRetentionStrategy(),
                fluent.getAdvancedImage().isDoNotUseMachineIfInitFails()
                );
        azureVMAgentTemplate.setOperatingSystem(mergeOperatingSystem(buildOperatingSystem()));
        azureVMAgentTemplate.setShutdownOnIdle(fluent.isShutdownOnIdle());
        azureVMAgentTemplate.setEphemeralOSDisk(fluent.isEphemeralOSDisk());
        azureVMAgentTemplate.setOsDiskSize(fluent.getOsDiskSize());
        azureVMAgentTemplate.setOsDiskStorageAccountType(fluent.getOSDiskStorageAccountType());
        azureVMAgentTemplate.setTemplateDisabled(fluent.getAdvancedImage().isTemplateDisabled());
        azureVMAgentTemplate.setBuiltInImage(fluent.getBuiltInImage().getBuiltInImage());
        azureVMAgentTemplate.setInstallGit(fluent.getBuiltInImage().isInstallGit());
        azureVMAgentTemplate.setInstallMaven(fluent.getBuiltInImage().isInstallMaven());
        azureVMAgentTemplate.setInstallDocker(fluent.getBuiltInImage().isInstallDocker());
        azureVMAgentTemplate.setInstallQemu(fluent.getBuiltInImage().isInstallQemu());
        azureVMAgentTemplate.setUsePrivateIP(fluent.getAdvancedImage().isUsePrivateIP());
        azureVMAgentTemplate.setEnableMSI(fluent.getAdvancedImage().isEnableMSI());
        azureVMAgentTemplate.setEnableUAMI(fluent.getAdvancedImage().isEnableUAMI());
        azureVMAgentTemplate.setUamiID(fluent.getAdvancedImage().getUamiID());
        azureVMAgentTemplate.setMaxVirtualMachinesLimit(fluent.getMaxVirtualMachinesLimit());
        azureVMAgentTemplate.setTags(fluent.getCloudTags());
        azureVMAgentTemplate.getImageReference().setGalleryImageSpecialized(
            fluent.getAdvancedImage().getGalleryImageSpecialized());
        return azureVMAgentTemplate;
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
            Map<String, String> defaults = AzureVMManagementServiceDelegate.DEFAULT_IMAGE_PROPERTIES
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
}
