package com.microsoft.azure.vmagent;

import com.microsoft.azure.vmagent.image.AzureImage;
import com.microsoft.azure.vmagent.image.BuiltInImage;
import com.microsoft.azure.vmagent.image.ManagedImage;
import com.microsoft.azure.vmagent.image.MarketplaceImage;
import com.microsoft.azure.vmagent.launcher.AzureSSHLauncher;
import com.microsoft.azure.vmagent.util.Constants;
import java.util.HashMap;
import java.util.Map;

/**
 * The settings of a template that the deployment and its agents use, with the values a built-in image gives in
 * place of the template's.
 */
public final class TemplateProperties {

    private TemplateProperties() {
    }

    /**
     * @param template the template
     * @return the settings, keyed by name, such as {@code imagePublisher}
     */
    public static Map<String, Object> of(AzureVMAgentTemplate template) {
        Map<String, Object> properties = new HashMap<>();
        AzureImage image = template.getImage();
        boolean isBasic = image instanceof BuiltInImage;
        if (image instanceof BuiltInImage builtIn) {
            // the marketplace image of a built-in image
            Map<String, String> defaults = BuiltInImages.PROPERTIES.get(builtIn.getName());
            properties.put("imagePublisher", defaults.get(Constants.DEFAULT_IMAGE_PUBLISHER));
            properties.put("imageOffer", defaults.get(Constants.DEFAULT_IMAGE_OFFER));
            properties.put("imageSku", defaults.get(Constants.DEFAULT_IMAGE_SKU));
            properties.put("imageVersion", defaults.get(Constants.DEFAULT_IMAGE_VERSION));
        } else if (image instanceof MarketplaceImage marketplace) {
            properties.put("imagePublisher", marketplace.getPublisher());
            properties.put("imageOffer", marketplace.getOffer());
            properties.put("imageSku", marketplace.getSku());
            properties.put("imageVersion", marketplace.getVersion());
        } else if (image instanceof ManagedImage managed) {
            properties.put("imageId", managed.getId());
        }
        properties.put("osType", template.getOsType());
        var launcher = template.getLauncher() == null ? new AzureSSHLauncher() : template.getLauncher();
        boolean isSSH = launcher instanceof AzureSSHLauncher;
        String agentLaunchMethod = isSSH ? Constants.LAUNCH_METHOD_SSH : Constants.LAUNCH_METHOD_JNLP;
        // a built-in image is launched over SSH
        properties.put("agentLaunchMethod", isBasic ? Constants.LAUNCH_METHOD_SSH : agentLaunchMethod);
        if (isSSH) {
            properties.put("sshConfig", isBasic ? "" : ((AzureSSHLauncher) launcher).getSshConfig());
        }
        properties.put("initScript", image instanceof BuiltInImage builtIn
                ? BuiltInImages.initScript(template, builtIn, template.getInlineInitScript())
                : template.getInlineInitScript());
        properties.put("terminateScript", template.getTerminateScript());
        properties.put("virtualNetworkName", template.getVirtualNetworkName());
        properties.put("virtualNetworkResourceGroupName", template.getVirtualNetworkResourceGroupName());
        properties.put("subnetName", template.getSubnetName());
        properties.put("usePrivateIP", template.getUsePrivateIP());
        properties.put("nsgName", template.getNsgName());
        // Settings below apply to built-in images too.
        // Templates saved before they did are migrated in readResolve to keep their behaviour.
        properties.put("jvmOptions", template.getJvmOptions());
        properties.put("noOfParallelJobs", template.getNoOfParallelJobs());
        properties.put("templateDisabled", template.isTemplateDisabled());
        properties.put("executeInitScriptAsRoot", template.getExecuteInitScriptAsRoot());
        properties.put("doNotUseMachineIfInitFails", template.getDoNotUseMachineIfInitFails());
        properties.put("enableMSI", template.isEnableMSI());
        properties.put("enableUAMI", template.getUserAssignedIdentity() != null);
        properties.put("ephemeralOSDisk", template.hasEphemeralOSDisk());
        properties.put("encryptionAtHost", template.isEncryptionAtHost());
        properties.put("uamiID", template.getUserAssignedIdentityId());
        properties.put("disableWindowsUpdates", template.isDisableWindowsUpdates());
        return properties;
    }
}
