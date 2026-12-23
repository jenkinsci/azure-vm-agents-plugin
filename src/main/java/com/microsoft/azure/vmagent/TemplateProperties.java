package com.microsoft.azure.vmagent;

import com.microsoft.azure.vmagent.launcher.AzureSSHLauncher;
import com.microsoft.azure.vmagent.util.Constants;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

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
        boolean isBasic = template.isTopLevelType(Constants.IMAGE_TOP_LEVEL_BASIC);
        Map<String, String> defaults = BuiltInImages.PROPERTIES.get(template.getBuiltInImage());
        AzureVMAgentTemplate.ImageReferenceTypeClass reference = template.getImageReference();
        putImage(properties, isBasic, defaults, "imageId", Constants.DEFAULT_IMAGE_ID,
                () -> reference.getId());
        putImage(properties, isBasic, defaults, "imagePublisher", Constants.DEFAULT_IMAGE_PUBLISHER,
                () -> reference.getPublisher());
        putImage(properties, isBasic, defaults, "imageOffer", Constants.DEFAULT_IMAGE_OFFER,
                () -> reference.getOffer());
        putImage(properties, isBasic, defaults, "imageSku", Constants.DEFAULT_IMAGE_SKU,
                () -> reference.getSku());
        putImage(properties, isBasic, defaults, "imageVersion", Constants.DEFAULT_IMAGE_VERSION,
                () -> reference.getVersion());
        putImage(properties, isBasic, defaults, "galleryName", Constants.DEFAULT_GALLERY_NAME,
                () -> reference.getGalleryName());
        putImage(properties, isBasic, defaults, "galleryImageDefinition", Constants.DEFAULT_GALLERY_IMAGE_DEFINITION,
                () -> reference.getGalleryImageDefinition());
        putImage(properties, isBasic, defaults, "galleryImageVersion", Constants.DEFAULT_GALLERY_IMAGE_VERSION,
                () -> reference.getGalleryImageVersion());
        putImage(properties, isBasic, defaults, "gallerySubscriptionId", Constants.DEFAULT_GALLERY_SUBSCRIPTION_ID,
                () -> reference.getGallerySubscriptionId());
        putImage(properties, isBasic, defaults, "galleryResourceGroup", Constants.DEFAULT_GALLERY_RESOURCE_GROUP,
                () -> reference.getGalleryResourceGroup());
        properties.put("osType", template.getOsType());
        var launcher = template.getLauncher() == null ? new AzureSSHLauncher() : template.getLauncher();
        boolean isSSH = launcher instanceof AzureSSHLauncher;
        String agentLaunchMethod = isSSH ? Constants.LAUNCH_METHOD_SSH : Constants.LAUNCH_METHOD_JNLP;
        properties.put("agentLaunchMethod",
                isBasic ? defaults.get(Constants.DEFAULT_LAUNCH_METHOD) : agentLaunchMethod);
        if (isSSH) {
            properties.put("sshConfig", isBasic ? "" : ((AzureSSHLauncher) launcher).getSshConfig());
        }
        properties.put("initScript", isBasic ? BuiltInImages.initScript(template, template.getInlineInitScript())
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
        properties.put("enableUAMI", template.isEnableUAMI());
        properties.put("ephemeralOSDisk", template.hasEphemeralOSDisk());
        properties.put("encryptionAtHost", template.isEncryptionAtHost());
        properties.put("uamiID", template.getUamiID());
        properties.put("disableWindowsUpdates", template.isDisableWindowsUpdates());
        return properties;
    }

    /** Puts a built-in image's own image setting, or the template's. */
    private static void putImage(Map<String, Object> properties, boolean isBasic, Map<String, String> builtIn,
                                 String name, String key, Supplier<String> custom) {
        properties.put(name, isBasic ? builtIn.get(key) : custom.get());
    }
}
