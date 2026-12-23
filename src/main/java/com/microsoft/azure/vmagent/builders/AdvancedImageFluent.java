package com.microsoft.azure.vmagent.builders;


import com.microsoft.azure.vmagent.image.AzureImage;
import com.microsoft.azure.vmagent.image.GalleryImage;
import com.microsoft.azure.vmagent.image.ManagedImage;
import com.microsoft.azure.vmagent.image.MarketplaceImage;
import com.microsoft.azure.vmagent.image.VhdImage;
import com.microsoft.azure.vmagent.util.Constants;

public class AdvancedImageFluent<T extends AdvancedImageFluent<T>> {

    private AzureImage image;



    private String osType;












    private String agentLaunchMethod;

    private boolean preInstallSsh;

    private String sshConfig;

    private String initScript;

    private String terminateScript;

    private boolean executeInitScriptAsRoot;

    private boolean doNotUseMachineIfInitFails;

    private boolean enableMSI;

    private boolean enableUAMI;

    private boolean disableWindowsUpdates;

    private String uamiID;

    private String virtualNetworkName;

    private String virtualNetworkResourceGroupName;

    private String subnetName;

    private boolean usePrivateIP;

    private String nsgName;

    private String jvmOptions;

    private String noOfParallelJobs;

    private boolean templateDisabled;

    private String osDiskStorageAccountType;

    public AdvancedImageFluent() {
        this.image = new MarketplaceImage(null, null, null);
        this.osType = Constants.OS_TYPE_LINUX;
        this.agentLaunchMethod = Constants.LAUNCH_METHOD_SSH;
        this.preInstallSsh = true;
        this.executeInitScriptAsRoot = true;
        this.doNotUseMachineIfInitFails = true;
        this.enableMSI = false;
        this.enableUAMI = false;
        this.uamiID = "";
        this.usePrivateIP = false;
        this.noOfParallelJobs = "1";
        this.templateDisabled = false;
    }

    //CHECKSTYLE:OFF
    /**
     * @param image the image, of which the builder keeps a copy
     */
    public T withImage(AzureImage image) {
        this.image = image == null ? null : image.copy();
        return (T) this;
    }

    public T withCustomImage(String imageUrl) {
        return withImage(new VhdImage(imageUrl));
    }

    public T withCustomManagedImage(String imageId) {
        return withImage(new ManagedImage(imageId));
    }

    public T withReferenceImage(String imagePublisher,
                                String imageOffer,
                                String imageSku,
                                String imageVersion) {
        MarketplaceImage marketplace = new MarketplaceImage(imagePublisher, imageOffer, imageSku);
        marketplace.setVersion(imageVersion);
        return withImage(marketplace);
    }

    public T withGalleryImage(String galleryName,
                              String galleryImageDefinition,
                              String galleryImageVersion,
                              boolean galleryImageSpecialized,
                              String gallerySubscriptionId,
                              String galleryResourceGroup) {
        GalleryImage gallery = new GalleryImage(galleryResourceGroup, galleryName, galleryImageDefinition);
        gallery.setVersion(galleryImageVersion);
        gallery.setSpecialized(galleryImageSpecialized);
        gallery.setSubscriptionId(gallerySubscriptionId);
        return withImage(gallery);
    }

    public T withOsType(String osType) {
        this.osType = osType;
        return (T) this;
    }

    public T withLaunchMethod(String launchMethod) {
        this.agentLaunchMethod = launchMethod;
        return (T) this;
    }

    public T withPreInstallSsh(boolean preInstallSsh) {
        this.preInstallSsh = preInstallSsh;
        return (T) this;
    }

    public T withSshConfig(String sshConfig) {
        this.sshConfig = sshConfig;
        return (T) this;
    }

    public T withInitScript(String initScript) {
        this.initScript = initScript;
        return (T) this;
    }

    public T withTerminateScript(String terminateScript) {
        this.terminateScript = terminateScript;
        return (T) this;
    }

    public T withRunScriptAsRoot(boolean executeInitScriptAsRoot) {
        this.executeInitScriptAsRoot = executeInitScriptAsRoot;
        return (T) this;
    }

    public T withDoNotUseMachineIfInitFails(boolean doNotUseMachineIfInitFails) {
        this.doNotUseMachineIfInitFails = doNotUseMachineIfInitFails;
        return (T) this;
    }

    public T withEnableMSI(boolean enableMSI) {
        this.enableMSI = enableMSI;
        return (T) this;
    }

    public T withEnableUAMI(boolean enableUAMI) {
        this.enableUAMI = enableUAMI;
        return (T) this;
    }

    public T withDisableWindowsUpdates(boolean disableWindowsUpdates) {
        this.disableWindowsUpdates = disableWindowsUpdates;
        return (T) this;
    }

    public T withGetUamiID(String uamiID) {
        this.uamiID = uamiID;
        return (T) this;
    }

    public T withVirtualNetworkName(String virtualNetworkName) {
        this.virtualNetworkName = virtualNetworkName;
        return (T) this;
    }

    public T withVirtualNetworkResourceGroupName(String virtualNetworkResourceGroupName) {
        this.virtualNetworkResourceGroupName = virtualNetworkResourceGroupName;
        return (T) this;
    }

    public T withSubnetName(String subnetName) {
        this.subnetName = subnetName;
        return (T) this;
    }

    public T withUsePrivateIP(boolean usePrivateIP) {
        this.usePrivateIP = usePrivateIP;
        return (T) this;
    }

    public T withNetworkSecurityGroupName(String nsgName) {
        this.nsgName = nsgName;
        return (T) this;
    }

    public T withJvmOptions(String jvmOptions) {
        this.jvmOptions = jvmOptions;
        return (T) this;
    }

    public T withNumberOfExecutors(String noOfParallelJobs) {
        this.noOfParallelJobs = noOfParallelJobs;
        return (T) this;
    }
    public T withDisableTemplate(boolean templateDisabled) {
        this.templateDisabled = templateDisabled;
        return (T) this;
    }

    public T withOSDiskStorageAccountType(String osDiskStorageAccountType) {
        this.osDiskStorageAccountType = osDiskStorageAccountType;
        return (T) this;
    }
    //CHECKSTYLE:ON

    public AzureImage getImage() {
        return image;
    }

    public String getOsType() {
        return osType;
    }

    public String getAgentLaunchMethod() {
        return agentLaunchMethod;
    }

    public boolean isPreInstallSsh() {
        return preInstallSsh;
    }

    public String getSshConfig() {
        return sshConfig;
    }

    public String getInitScript() {
        return initScript;
    }

    public String getTerminateScript() {
        return terminateScript;
    }

    public boolean isExecuteInitScriptAsRoot() {
        return executeInitScriptAsRoot;
    }

    public boolean isDoNotUseMachineIfInitFails() {
        return doNotUseMachineIfInitFails;
    }

    public boolean isEnableMSI() {
        return enableMSI;
    }

    public boolean isEnableUAMI() {
        return enableUAMI;
    }

    public boolean isDisableWindowsUpdates() {
        return disableWindowsUpdates;
    }

    public String getUamiID() {
        return uamiID;
    }

    public String getVirtualNetworkName() {
        return virtualNetworkName;
    }

    public String getVirtualNetworkResourceGroupName() {
        return virtualNetworkResourceGroupName;
    }

    public String getSubnetName() {
        return subnetName;
    }

    public boolean isUsePrivateIP() {
        return usePrivateIP;
    }

    public String getNsgName() {
        return nsgName;
    }

    public String getJvmOptions() {
        return jvmOptions;
    }

    public String getNoOfParallelJobs() {
        return noOfParallelJobs;
    }

    public boolean isTemplateDisabled() {
        return templateDisabled;
    }

    public String getOsDiskStorageAccountType() {
        return osDiskStorageAccountType;
    }
}
