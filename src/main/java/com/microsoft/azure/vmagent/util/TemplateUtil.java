package com.microsoft.azure.vmagent.util;

import com.microsoft.azure.vmagent.AzureVMAgentTemplate;
import com.microsoft.azure.vmagent.ConfidentialVM;
import com.microsoft.azure.vmagent.DataDisk;
import com.microsoft.azure.vmagent.ImageReferenceType;
import com.microsoft.azure.vmagent.initscript.InitScriptSource;
import com.microsoft.azure.vmagent.initscript.InlineInitScript;
import com.microsoft.azure.vmagent.osdisk.ManagedOSDisk;
import com.microsoft.azure.vmagent.osdisk.OSDisk;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Util;
import org.apache.commons.lang3.StringUtils;

import java.util.List;
import java.util.Objects;

public final class TemplateUtil {

    public static boolean checkSame(AzureVMAgentTemplate a, AzureVMAgentTemplate b) {
        if (a.isReplacedUbuntu2004() || b.isReplacedUbuntu2004()) {
            // an agent created with Ubuntu 20.04, which is no longer offered, is replaced
            return false;
        }
        return same(a.getTemplateName(), b.getTemplateName())
                && same(a.getLabels(), b.getLabels())
                && same(a.getAgentWorkspace(), b.getAgentWorkspace())
                && same(a.getLocation(), b.getLocation())
                && Objects.equals(a.getAvailabilityType(),
                b.getAvailabilityType())
                && same(a.getVirtualMachineSize(), b.getVirtualMachineSize())
                && same(a.getStorageAccountType(), b.getStorageAccountType())
                && same(a.getStorageAccountNameReferenceType(), b.getStorageAccountNameReferenceType())
                && same(a.getNewStorageAccountName(), b.getNewStorageAccountName())
                && same(a.getExistingStorageAccountName(), b.getExistingStorageAccountName())
                && Objects.equals(osDisk(a), osDisk(b))
                && Objects.equals(dataDisks(a), dataDisks(b))
                && sameImage(a, b)
                && same(a.getCredentialsId(), b.getCredentialsId())
                && same(a.getOsType(), b.getOsType())
                && Objects.equals(a.getLauncher(), b.getLauncher())
                && Objects.equals(initScript(a), initScript(b))
                // resource IDs are the same whatever their case
                && StringUtils.equalsIgnoreCase(Util.fixEmptyAndTrim(a.getDiskEncryptionSetId()),
                        Util.fixEmptyAndTrim(b.getDiskEncryptionSetId()))
                // which decides, with the OS disk, whether the OS disk uses the disk encryption set
                && a.isEncryptionAtHost() == b.isEncryptionAtHost()
                && same(a.getTerminateScript(), b.getTerminateScript())
                && a.getExecuteInitScriptAsRoot() == b.getExecuteInitScriptAsRoot()
                && Objects.equals(a.getOperatingSystem(), b.getOperatingSystem())
                && Objects.equals(a.getConfidentialVM(), b.getConfidentialVM())
                && a.isEnableMSI() == b.isEnableMSI()
                && a.isEnableUAMI() == b.isEnableUAMI()
                && same(a.getUamiID(), b.getUamiID())
                && same(a.getVirtualNetworkName(), b.getVirtualNetworkName())
                && same(a.getPublicIPPrefix(), b.getPublicIPPrefix())
                && same(a.getVirtualNetworkResourceGroupName(), b.getVirtualNetworkResourceGroupName())
                && same(a.getSubnetName(), b.getSubnetName())
                && a.getUsePrivateIP() == b.getUsePrivateIP()
                && same(a.getNsgName(), b.getNsgName())
                && same(a.getJvmOptions(), b.getJvmOptions())
                && a.getNoOfParallelJobs() == b.getNoOfParallelJobs()
                && a.isTemplateDisabled() == b.isTemplateDisabled()
                && a.isBootDiagnostics() == b.isBootDiagnostics()
                && Objects.equals(a.getScaleSet(), b.getScaleSet());
    }

    /**
     * Whether a stopped VM can be started again for a template: starting a VM doesn't change the settings of its
     * own resources, so those must be the template's.
     *
     * @param deployedWith the template the VM was deployed with, null if not known
     * @param template the template an agent is wanted for
     * @return whether the VM has the template's settings
     */
    public static boolean canStartAgainFor(@CheckForNull AzureVMAgentTemplate deployedWith,
                                           AzureVMAgentTemplate template) {
        String prefix = deployedWith == null ? null : deployedWith.getPublicIPPrefix();
        String encryptionSet = deployedWith == null ? null : deployedWith.getDiskEncryptionSetId();
        ConfidentialVM confidential = deployedWith == null ? null : deployedWith.getConfidentialVM();
        return same(prefix, template.getPublicIPPrefix())
                // a VM on its own is not one of a scale set's instances
                && Objects.equals(deployedWith == null ? null : deployedWith.getScaleSet(), template.getScaleSet())
                && dataDisks(deployedWith).equals(dataDisks(template))
                && StringUtils.equalsIgnoreCase(Util.fixEmptyAndTrim(encryptionSet),
                        Util.fixEmptyAndTrim(template.getDiskEncryptionSetId()))
                // which decide how its OS disk is encrypted, and which starting it doesn't change, like the disk itself
                && (deployedWith != null && deployedWith.isEncryptionAtHost()) == template.isEncryptionAtHost()
                && osDisk(deployedWith).equals(osDisk(template))
                // a managed disk without a type of its own has the one of the template's storage account
                && (deployedWith == null || template.hasEphemeralOSDisk()
                        || deployedWith.getEffectiveOsDiskStorageAccountType().equals(
                                template.getEffectiveOsDiskStorageAccountType()))
                // a VM that isn't confidential, or is less so, is not one of a template's confidential VMs
                && Objects.equals(confidential, template.getConfidentialVM());
    }

    /** A managed disk with the default settings when the template has none. */
    private static OSDisk osDisk(@CheckForNull AzureVMAgentTemplate template) {
        return template == null || template.getOsDisk() == null ? new ManagedOSDisk() : template.getOsDisk();
    }

    private static List<DataDisk> dataDisks(@CheckForNull AzureVMAgentTemplate template) {
        return template == null || template.getDataDisks() == null ? List.of() : template.getDataDisks();
    }

    /**
     * Empty and missing values are the same, as saving a template turns empty values into missing ones.
     */
    private static boolean same(String a, String b) {
        return StringUtils.equals(Util.fixEmptyAndTrim(a), Util.fixEmptyAndTrim(b));
    }

    /**
     * Only the settings of the image a template uses are compared, as a template keeps, or clears, those of the
     * images it does not use.
     */
    private static boolean sameImage(AzureVMAgentTemplate a, AzureVMAgentTemplate b) {
        boolean builtIn = a.isTopLevelType(Constants.IMAGE_TOP_LEVEL_BASIC);
        if (builtIn != b.isTopLevelType(Constants.IMAGE_TOP_LEVEL_BASIC)) {
            return false;
        }
        if (builtIn) {
            return same(a.getBuiltInImage(), b.getBuiltInImage())
                    && a.isInstallDocker() == b.isInstallDocker()
                    && a.isInstallGit() == b.isInstallGit()
                    && a.isInstallMaven() == b.isInstallMaven()
                    && a.isInstallQemu() == b.isInstallQemu();
        }
        AzureVMAgentTemplate.ImageReferenceTypeClass x = a.getImageReference();
        AzureVMAgentTemplate.ImageReferenceTypeClass y = b.getImageReference();
        if (x == null || y == null) {
            return x == y;
        }
        if (x.getType() != y.getType()) {
            return false;
        }
        ImageReferenceType type = x.getType() == null ? ImageReferenceType.UNKNOWN : x.getType();
        return switch (type) {
            case CUSTOM -> same(x.getUri(), y.getUri());
            case CUSTOM_IMAGE -> same(x.getId(), y.getId());
            case GALLERY -> same(x.getGalleryName(), y.getGalleryName())
                    && same(x.getGalleryImageDefinition(), y.getGalleryImageDefinition())
                    && same(x.getGalleryImageVersion(), y.getGalleryImageVersion())
                    && x.getGalleryImageSpecialized() == y.getGalleryImageSpecialized()
                    && same(x.getGallerySubscriptionId(), y.getGallerySubscriptionId())
                    && same(x.getGalleryResourceGroup(), y.getGalleryResourceGroup());
            default -> same(x.getPublisher(), y.getPublisher()) && same(x.getOffer(), y.getOffer())
                    && same(x.getSku(), y.getSku()) && same(x.getVersion(), y.getVersion());
        };
    }

    private TemplateUtil() {

    }

    /**
     * @return the template's script source, or null for an empty inline script, which is no script
     */
    private static InitScriptSource initScript(AzureVMAgentTemplate template) {
        InitScriptSource source = template.getInitScript();
        return source instanceof InlineInitScript && Util.fixEmptyAndTrim(source.getInlineScript()) == null
                ? null : source;
    }
}
